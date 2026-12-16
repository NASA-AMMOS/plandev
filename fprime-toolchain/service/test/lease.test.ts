import assert from "node:assert/strict";
import * as fs from "node:fs/promises";
import os from "node:os";
import path from "node:path";
import { afterEach, beforeEach, describe, it } from "node:test";
import { Busy, LeasePool, type LeasePoolOptions } from "../src/lease.ts";

// As root (the Linux CI container) the real chown runs; otherwise a stub records what it would have done.
const root = process.getuid?.() === 0;
const FIRST = 20000;

describe("LeasePool", () => {
  let parent: string;
  let chowned: [string, number, number][];
  let failChown: boolean;
  const open = (count: number, extra: Partial<LeasePoolOptions> = {}) =>
    LeasePool.open({
      parent,
      first: FIRST,
      count,
      chown: async (dir, uid, gid) => {
        if (failChown) throw Object.assign(new Error("chown failed"), { code: "EPERM" });
        chowned.push([dir, uid, gid]);
        if (root) await fs.chown(dir, uid, gid);
      },
      ...extra,
    });

  beforeEach(async () => {
    parent = await fs.mkdtemp(path.join(os.tmpdir(), "lease-"));
    await fs.chmod(parent, 0o711);
    chowned = [];
    failChown = false;
  });
  afterEach(() => fs.rm(parent, { recursive: true, force: true }));

  it("gives simultaneous leases distinct ids and 0700 directories owned by them", async () => {
    const pool = await open(3);
    const leases = await Promise.all([pool.acquire(), pool.acquire(), pool.acquire()]);
    assert.deepEqual(leases.map((l) => l.id).sort(), [FIRST, FIRST + 1, FIRST + 2]);
    for (const { id, dir } of leases) {
      assert.equal(dir, path.join(parent, String(id)));
      const st = await fs.stat(dir);
      assert.equal(st.mode & 0o777, 0o700);
      if (root) {
        assert.deepEqual([st.uid, st.gid], [id, id]);
        // Under D1 (no DAC_OVERRIDE) Node can't write into a job's directory once it is handed over.
        await assert.rejects(fs.writeFile(path.join(dir, "x"), ""), { code: "EACCES" });
      }
    }
    assert.deepEqual(chowned.map(([, uid, gid]) => [uid, gid]).sort(), leases.map((l) => [l.id, l.id]).sort());
  });

  it("refuses with Busy when exhausted, and reuses a released id last", async () => {
    const pool = await open(2);
    const a = await pool.acquire();
    const b = await pool.acquire();
    await assert.rejects(pool.acquire(), Busy);
    await pool.release(a);
    await assert.rejects(fs.stat(a.dir), { code: "ENOENT" });
    const c = await pool.acquire();
    assert.equal(c.id, a.id);
    await pool.release(b);
    await pool.release(c);
    // b went back first, so it comes out first.
    assert.equal((await pool.acquire()).id, b.id);
  });

  it("keeps an aborted job's id held until release", async () => {
    const pool = await open(1);
    const lease = await pool.acquire();
    // An abort stops the job (2.11a) but leaves the lease to cleanup; nothing else may get the id meanwhile.
    await assert.rejects(pool.acquire(), Busy);
    await pool.release(lease);
    assert.equal((await pool.acquire()).id, lease.id);
  });

  it("rejects stale release and quarantine after the id is leased again", async () => {
    const pool = await open(1);
    const old = await pool.acquire();
    await pool.release(old);
    const current = await pool.acquire();

    await assert.rejects(pool.release(old), /not leased/);
    assert.throws(() => pool.quarantine(old), /not leased/);
    assert.ok((await fs.stat(current.dir)).isDirectory());
    await assert.rejects(pool.acquire(), Busy);
    await pool.release(current);
  });

  it("rejects a second release and keeps the id unavailable while removal is pending", async () => {
    const pool = await open(1);
    const lease = await pool.acquire();
    const releasing = pool.release(lease);
    await Promise.all([
      releasing,
      assert.rejects(pool.release(lease), /not leased/),
      assert.rejects(pool.acquire(), Busy),
    ]);
    assert.equal((await pool.acquire()).id, lease.id);
  });

  it("quarantines an id whose directory cleanup left non-empty", async () => {
    const pool = await open(1);
    const lease = await pool.acquire();
    // A file the job left behind. As root, take the directory back first so this test can write into it.
    if (root) await fs.chown(lease.dir, process.getuid!(), process.getgid!());
    await fs.writeFile(path.join(lease.dir, "leftover"), "");
    await assert.rejects(pool.release(lease), /quarantined/);
    await assert.rejects(pool.acquire(), Busy);
    await assert.rejects(pool.release(lease), /not leased/);
  });

  it("quarantines on request and refuses ids it never leased", async () => {
    const pool = await open(1);
    const lease = await pool.acquire();
    pool.quarantine(lease);
    await assert.rejects(pool.acquire(), Busy);
    assert.throws(() => pool.quarantine(lease), /not leased/);
    await assert.rejects(pool.release({ id: FIRST + 5, dir: path.join(parent, "x") }), /not leased/);
  });

  it("removes the directory and returns the id when chown fails", async () => {
    const pool = await open(1);
    failChown = true;
    await assert.rejects(pool.acquire(), /chown failed/);
    assert.deepEqual(await fs.readdir(parent), []);
    failChown = false;
    assert.equal((await pool.acquire()).id, FIRST);
  });

  it("skips and quarantines an id whose directory appears before acquire", async () => {
    const pool = await open(2);
    await fs.mkdir(path.join(parent, String(FIRST)));
    assert.equal((await pool.acquire()).id, FIRST + 1);
    await assert.rejects(pool.acquire(), Busy);
  });

  it("after a restart, keeps ids with leftover entries unavailable", async () => {
    await fs.mkdir(path.join(parent, String(FIRST)));
    await fs.writeFile(path.join(parent, String(FIRST + 2)), "");
    await fs.mkdir(path.join(parent, "unrelated"));
    const pool = await open(3);
    assert.equal((await pool.acquire()).id, FIRST + 1);
    await assert.rejects(pool.acquire(), Busy);
  });

  it("refuses a parent that jobs could write to or not traverse, and bad ranges", async () => {
    for (const mode of [0o755, 0o700, 0o731, 0o1777]) {
      await fs.chmod(parent, mode);
      await assert.rejects(open(1), /0711/, mode.toString(8));
    }
    await fs.chmod(parent, 0o711);
    await assert.rejects(open(1, { parent: "relative" }), /absolute/);
    for (const [first, count] of [[0, 1], [1, 0], [65533, 2], [1.5, 1]]) {
      await assert.rejects(open(count, { first }), /invalid uid pool/, `${first} ${count}`);
    }
  });
});
