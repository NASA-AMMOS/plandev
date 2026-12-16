import assert from "node:assert/strict";
import { type ChildProcess, spawn } from "node:child_process";
import { existsSync } from "node:fs";
import * as fs from "node:fs/promises";
import net from "node:net";
import os from "node:os";
import path from "node:path";
import { after, before, describe, it } from "node:test";
import { spawnJob } from "../src/job.ts";
import { type Lease, LeasePool } from "../src/lease.ts";

// The real path needs root under D1's capabilities and no-new-privileges, with the launcher where the image
// puts it: the CI step "Run Lease and Job Tests as Root" (see .github/workflows/test.yml) sets that up.
const inContainer = process.getuid?.() === 0 && existsSync("/opt/fprime/launcher.py");
const PROBE = path.join(import.meta.dirname, "fixtures", "probe.py");

/** Waits for exit, keeping both streams. */
function run(child: ChildProcess): Promise<{ code: number | null; stdout: string; stderr: string }> {
  let stdout = "";
  let stderr = "";
  child.stdout!.setEncoding("utf8").on("data", (s: string) => (stdout += s));
  child.stderr!.setEncoding("utf8").on("data", (s: string) => (stderr += s));
  return new Promise((resolve, reject) => {
    child.on("error", reject);
    child.on("close", (code) => resolve({ code, stdout, stderr }));
  });
}

describe("spawnJob", { skip: !inContainer && "needs the test container (root, D1 capabilities)" }, () => {
  let parent: string;
  let pool: LeasePool;
  let lease: Lease;

  before(async () => {
    parent = await fs.mkdtemp(path.join(os.tmpdir(), "job-"));
    await fs.chmod(parent, 0o711);
    pool = await LeasePool.open({ parent, first: 20000, count: 2 });
    lease = await pool.acquire();
  });
  // The probe leaves the job directory empty, so release can remove it.
  after(async () => {
    await pool.release(lease);
    await fs.rm(parent, { recursive: true });
  });

  it("runs the entry point as the lease, in its 0700 directory and its own process group", async () => {
    // Descriptors and a secret Node holds must not reach the job.
    process.env.FPRIME_TEST_SECRET = "sentinel";
    const listener = net.createServer().listen(0);
    const file = await fs.open(PROBE);
    const args = ["", "two words", "--", "-x", "line\nbreak", "ünïcode"];
    let result;
    try {
      result = await run(await spawnJob(lease, "build", ["report", ...args], { script: PROBE }));
    } finally {
      delete process.env.FPRIME_TEST_SECRET;
      listener.close();
      await file.close();
    }
    assert.equal(result.code, 0, result.stderr);
    const r = JSON.parse(result.stdout);
    const id = lease.id;

    assert.deepEqual(r.argv, args);
    assert.deepEqual(r.ids, [id, id, id, id, id, id]);
    // 2.7's allowance: no supplementary group, or only the job's own gid. Then 2.8a's flags.
    assert.ok(["", String(id)].includes(r.status.Groups), r.status.Groups);
    const { Groups: _, ...flags } = r.status;
    assert.deepEqual(flags, { CapEff: "0000000000000000", CapPrm: "0000000000000000", NoNewPrivs: "1", Seccomp: "2" });
    assert.equal(r.cwd, lease.dir);
    assert.deepEqual(r.cwdStat, [0o700, id, id]);
    assert.deepEqual(r.fds, [0, 1, 2]);
    assert.deepEqual(r.environ.sort(), [
      "CARGO_HOME=/usr/local/cargo",
      "CARGO_NET_OFFLINE=true",
      `CARGO_TARGET_DIR=${lease.dir}/target`,
      `HOME=${lease.dir}/home`,
      "PATH=/usr/local/cargo/bin:/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin",
      "RUSTUP_HOME=/usr/local/rustup",
      `TMPDIR=${lease.dir}/tmp`,
    ]);
    // The launcher exec'd in place: Node's child is the worker, leading a new session and group.
    assert.equal(r.pgid, r.pid);
    assert.equal(r.sid, r.pid);
    // Its child keeps the group, the identity and the flags.
    assert.equal(r.child.pgid, r.pid);
    assert.deepEqual(r.child.ids, r.ids);
    assert.deepEqual(r.child.status, r.status);
    assert.ok(!r.child.environ.some((e: string) => e.includes("sentinel")));
  });

  it("keeps both streams and a non-zero exit", async () => {
    const result = await run(await spawnJob(lease, "build", ["exit", "3"], { script: PROBE }));
    assert.deepEqual(result, { code: 3, stdout: "to stdout\n", stderr: "to stderr\n" });
  });

  it("needs the launcher's --cwd: Node can't spawn in a job directory itself", async () => {
    // Why spawnJob uses cwd "/": libuv changes directory before it drops root, and D1 gives Node no DAC_OVERRIDE.
    const child = spawn("/bin/true", [], { cwd: lease.dir, uid: lease.id, gid: lease.id });
    await assert.rejects(run(child), { code: "EACCES" });
  });
});

describe("spawnJob outside the container", { skip: process.getuid?.() === 0 && "runs as non-root" }, () => {
  it("rejects when the process can't start", async () => {
    // A non-root Node can't take on another uid, so the spawn itself fails; nothing runs.
    await assert.rejects(spawnJob({ id: 20000, dir: "/nonexistent" }, "build", [], { script: PROBE }), { code: "EPERM" });
  });
});
