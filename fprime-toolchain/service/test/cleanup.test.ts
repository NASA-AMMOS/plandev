import assert from "node:assert/strict";
import { existsSync } from "node:fs";
import fs from "node:fs/promises";
import os from "node:os";
import path from "node:path";
import { after, before, describe, it } from "node:test";
import { runJob, spawnJob, superviseJob } from "../src/job.ts";
import { Busy, type Lease, LeasePool } from "../src/lease.ts";

// Root under D1's capabilities with the launcher where the image puts it: the CI step "Run Lease and Job Tests
// as Root" (.github/workflows/test.yml). A restart's leftovers are lease.test.ts's.
const inContainer = process.getuid?.() === 0 && existsSync("/opt/fprime/launcher.py");
const WORKER = path.join(import.meta.dirname, "fixtures", "worker.py");
const quick = { graceMs: 300 };

/** Runs the worker fixture as `lease` to the end. */
async function job(lease: Lease, ...args: string[]) {
  return superviseJob(await spawnJob(lease, "build", args, { script: WORKER }), quick);
}

/** Starts the worker as `lease` and resolves with its pid-printing child once it is running. */
async function hang(lease: Lease, ...args: string[]) {
  const controller = new AbortController();
  const child = await spawnJob(lease, "build", args, { script: WORKER });
  const done = superviseJob(child, { ...quick, signal: controller.signal });
  const ready = new Promise<void>((resolve) => child.stdout.once("data", () => resolve()));
  const earlyExit = await Promise.race([ready, done]);
  if (earlyExit) assert.fail(`worker exited before ready: ${earlyExit.stderr}`);
  return { worker: child.pid!, stop: () => (controller.abort(), done) };
}

const alive = (pid: number) => existsSync(`/proc/${pid}`);

describe("LeasePool.cleanUp", { timeout: 30_000, skip: !inContainer && "needs the test container (root, D1 capabilities)" }, () => {
  let parent: string;
  let outside: string;

  before(async () => {
    parent = await fs.mkdtemp(path.join(os.tmpdir(), "cleanup-"));
    await fs.chmod(parent, 0o711);
    outside = await fs.mkdtemp(path.join(os.tmpdir(), "outside-"));
  });
  after(async () => {
    await fs.rm(parent, { recursive: true });
    await fs.rm(outside, { recursive: true });
  });

  it("keeps both live jobs' files and processes isolated", async (t) => {
    const pool = await LeasePool.open({ parent, first: 20240, count: 2 });
    const a = await pool.acquire();
    const b = await pool.acquire();
    assert.notEqual(a.id, b.id);
    const left = await hang(a, "hold");
    t.after(left.stop);
    const right = await hang(b, "hold");
    t.after(right.stop);

    // Both workers have created their files and stay alive while we check in each direction.
    const checks = await Promise.all([
      job(a, "check-peer", b.dir, String(right.worker)),
      job(b, "check-peer", a.dir, String(left.worker)),
    ]);
    for (const r of checks) assert.equal(r.code, 0, r.stderr);
    for (const lease of [a, b]) {
      for (const file of ["scratch", "target/dependency", "out/sequence.wasm"]) {
        assert.equal(await fs.readFile(path.join(lease.dir, file), "utf8"), String(lease.id));
      }
    }

    await Promise.all([left.stop(), right.stop()]);
    for (const lease of [a, b]) assert.deepEqual(await pool.cleanUp(lease), { released: true });
  });

  it("stops an interrupted job's survivors and empties its hostile directory, leaving other jobs alone", async (t) => {
    const pool = await LeasePool.open({ parent, first: 20200, count: 2 });
    const a = await pool.acquire();
    const b = await pool.acquire();
    // Job b is still running, with a file in its scratch.
    assert.equal((await job(b, "touch", "keep")).code, 0);
    const other = await hang(b, "sleep");
    t.after(other.stop); // also on failure: a hung job's pipes would keep the test run alive
    // A directory and file a's uid owns outside its scratch: a followed symlink could change them.
    await fs.writeFile(path.join(outside, "keep"), "unchanged");
    await fs.chown(path.join(outside, "keep"), a.id, a.id);
    await fs.chown(outside, a.id, a.id);

    const { stop } = await hang(a, "litter", b.dir, path.join(b.dir, "keep"), outside, path.join(outside, "keep"));
    const r = await stop();
    assert.equal(r.stopped, "aborted", r.stderr);
    const survivor = Number(r.stdout);
    assert.ok(alive(survivor), "the setsid child outlives the group");

    const cleanup = pool.cleanUp(a);
    await assert.rejects(pool.acquire(), Busy); // b is live and a still has a survivor
    assert.deepEqual(await cleanup, { released: true });
    assert.ok(!alive(survivor));
    assert.ok(!existsSync(a.dir));
    assert.deepEqual(await fs.readdir(outside), ["keep"]);
    assert.equal(await fs.readFile(path.join(outside, "keep"), "utf8"), "unchanged");
    assert.ok(alive(other.worker), "b's job still runs");
    assert.deepEqual(await fs.readdir(b.dir), ["keep"]);

    await other.stop();
    assert.deepEqual(await pool.cleanUp(b), { released: true });
    // The id comes back with fresh scratch.
    const again = await pool.acquire();
    assert.equal(again.id, a.id);
    assert.equal((await job(again, "ls")).stdout.toString(), "[]\n");
    assert.deepEqual(await pool.cleanUp(again), { released: true });
  });

  it("refuses a stale lease without touching the job that holds the id now", async (t) => {
    const pool = await LeasePool.open({ parent, first: 20210, count: 1 });
    const first = await pool.acquire();
    assert.deepEqual(await pool.cleanUp(first), { released: true });
    const second = await pool.acquire();
    assert.equal(second.dir, first.dir);
    assert.equal((await job(second, "touch", "keep")).code, 0);
    const running = await hang(second, "sleep");
    t.after(running.stop);

    await assert.rejects(pool.cleanUp(first), /not leased/);
    assert.ok(alive(running.worker));
    assert.deepEqual(await fs.readdir(second.dir), ["keep"]);

    await running.stop();
    assert.deepEqual(await pool.cleanUp(second), { released: true });
  });

  it("keeps a live worker's uid unavailable when the process scan fails", async (t) => {
    const pool = await LeasePool.open({ parent, first: 20250, count: 1 });
    const lease = await pool.acquire();
    const running = await hang(lease, "sleep");
    t.after(running.stop);

    const read = t.mock.method(fs, "readFile", async () => {
      throw Object.assign(new Error("process scan failed"), { code: "EIO" });
    });
    const cleanup = await pool.cleanUp(lease);
    read.mock.restore();
    assert.equal(cleanup.released, false);
    assert.ok(alive(running.worker));
    await assert.rejects(pool.acquire(), Busy);
  });

  it("quarantines an id whose cleanup can't be confirmed", async () => {
    const pool = await LeasePool.open({ parent, first: 20220, count: 1 });
    const lease = await pool.acquire();
    // Not the directory it leased: cleanup must stop, not guess.
    await fs.rmdir(lease.dir);
    await fs.writeFile(lease.dir, "not a directory");
    const r = await pool.cleanUp(lease);
    assert.equal(r.released, false);
    assert.match((r as { reason: string }).reason, /ENOTDIR/);
    assert.equal(await fs.readFile(lease.dir, "utf8"), "not a directory");
    await assert.rejects(pool.acquire(), Busy);
  });

  it("runJob cleans up after every job, and the next one starts clean", async () => {
    const pool = await LeasePool.open({ parent, first: 20230, count: 1 });
    const r = await runJob(pool, "build", ["orphan"], { script: WORKER, ...quick });
    assert.deepEqual([r.code, r.cleanup], [0, { released: true }]);
    const aborted = await runJob(pool, "build", ["sleep", "stubborn"], { script: WORKER, ...quick, signal: AbortSignal.timeout(200) });
    assert.deepEqual([aborted.stopped, aborted.cleanup], ["aborted", { released: true }]);
    const next = await runJob(pool, "build", ["ls"], { script: WORKER });
    assert.deepEqual([next.stdout.toString(), next.cleanup], ["[]\n", { released: true }]);
  });
});
