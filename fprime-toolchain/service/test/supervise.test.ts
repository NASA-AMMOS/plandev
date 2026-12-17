import assert from "node:assert/strict";
import { type ChildProcessWithoutNullStreams, spawn } from "node:child_process";
import { once } from "node:events";
import { existsSync } from "node:fs";
import * as fs from "node:fs/promises";
import os from "node:os";
import path from "node:path";
import { setTimeout as sleep } from "node:timers/promises";
import { after, before, describe, it } from "node:test";
import { spawnJob, superviseJob } from "../src/job.ts";
import { type Lease, LeasePool } from "../src/lease.ts";

const WORKER = path.join(import.meta.dirname, "fixtures", "worker.py");
const inContainer = process.getuid?.() === 0 && existsSync("/opt/fprime/launcher.py");

/** The worker as its own group leader, as spawnJob starts it, without the launcher or a lease. */
function start(...args: string[]): ChildProcessWithoutNullStreams {
  return spawn("python3", ["-I", "-S", WORKER, ...args], { detached: true, stdio: ["pipe", "pipe", "pipe"] });
}

/** Gone, or a zombie nobody has reaped yet. Polls: a killed process takes a moment to be reaped. */
async function gone(pid: number): Promise<boolean> {
  for (let i = 0; i < 40; i++) {
    try {
      process.kill(pid, 0);
      if (process.platform === "linux") {
        const stat = await fs.readFile(`/proc/${pid}/stat`, "utf8");
        if (stat.split(") ")[1][0] === "Z") return true;
      }
    } catch (e) {
      // A process may disappear between the signal check and the /proc read.
      if (["ESRCH", "ENOENT"].includes((e as NodeJS.ErrnoException).code ?? "")) return true;
      throw e;
    }
    await sleep(50);
  }
  return false;
}

const quick = { graceMs: 300 };

/** The fixture prints only after installing its SIGTERM handler. Don't race Python startup. */
async function timeOutStubborn(child: ChildProcessWithoutNullStreams) {
  await once(child.stdout, "data");
  return superviseJob(child, { ...quick, signal: AbortSignal.timeout(200) });
}

describe("superviseJob", { timeout: 15_000 }, () => {
  it("writes the input, closes stdin and keeps the output", async () => {
    const r = await superviseJob(start("echo"), { input: '{"repo":"r"}' });
    assert.deepEqual(r, { code: 0, signal: null, stdout: Buffer.from('{"repo":"r"}'), stderr: "", stderrTruncated: false, stopped: null });
  });

  it("keeps a valid result through noisy logs, truncating them but draining to the end", async () => {
    // 4 MiB of logs is far past the pipe buffer: the worker would block on stderr if Node stopped reading.
    const r = await superviseJob(start("noisy", String(4 * 1024 * 1024)), { limits: { stdout: 1024, stderr: 1000 } });
    assert.equal(r.code, 0);
    assert.equal(r.stopped, null);
    assert.equal(r.stdout.toString(), '{"result":"ok"}\n');
    assert.equal(r.stderr, "x".repeat(1000));
    assert.equal(r.stderrTruncated, true);
  });

  it("stops a job whose stdout passes the limit, keeping what fit", async () => {
    const r = await superviseJob(start("flood"), { ...quick, limits: { stdout: 100_000, stderr: 1000 } });
    assert.equal(r.stopped, "stdout over limit");
    assert.equal(r.signal, "SIGTERM");
    assert.equal(r.stdout.length, 100_000);
  });

  it("terminates on abort, and kills after the grace period if SIGTERM is ignored", async () => {
    const controller = new AbortController();
    const child = start("sleep");
    child.stdout.once("data", () => controller.abort());
    const r = await superviseJob(child, { ...quick, signal: controller.signal });
    assert.deepEqual([r.stopped, r.signal], ["aborted", "SIGTERM"]);

    const stubborn = start("sleep", "stubborn");
    const begun = Date.now();
    const s = await timeOutStubborn(stubborn);
    assert.deepEqual([s.stopped, s.signal], ["aborted", "SIGKILL"]);
    assert.ok(Date.now() - begun >= 500);
  });

  it("stops a job aborted before it was supervised", async () => {
    const r = await superviseJob(start("sleep"), { ...quick, signal: AbortSignal.abort() });
    assert.deepEqual([r.stopped, r.signal], ["aborted", "SIGTERM"]);
  });

  it("kills child processes left in the group after a normal exit, without waiting out the grace period", async () => {
    const begun = Date.now();
    const r = await superviseJob(start("orphan"), { graceMs: 10_000 });
    assert.deepEqual([r.code, r.stopped], [0, null]);
    assert.ok(Date.now() - begun < 5000);
    assert.ok(await gone(Number(r.stdout)));
  });

  it("gives up on pipes held by a process outside the group", async () => {
    const r = await superviseJob(start("escape"), quick);
    assert.deepEqual([r.code, r.stopped], [0, "pipes held open"]);
    // LeasePool.cleanUp stops it by uid (cleanup.test.ts); here the test does.
    const pid = Number(r.stdout);
    process.kill(pid, "SIGKILL"); // throws if it was gone

  });

  it("leaves a concurrent job alone", async () => {
    const [flood, good] = await Promise.all([
      timeOutStubborn(start("sleep", "stubborn")),
      superviseJob(start("noisy", "200000")),
    ]);
    assert.equal(flood.signal, "SIGKILL");
    assert.deepEqual([good.code, good.stopped, good.stdout.toString()], [0, null, '{"result":"ok"}\n']);
  });
});

describe("superviseJob with the launcher", { skip: !inContainer && "needs the test container (root, D1 capabilities)" }, () => {
  let parent: string;
  let pool: LeasePool;
  let lease: Lease;

  before(async () => {
    parent = await fs.mkdtemp(path.join(os.tmpdir(), "supervise-"));
    await fs.chmod(parent, 0o711);
    pool = await LeasePool.open({ parent, first: 20100, count: 1 });
    lease = await pool.acquire();
  });
  after(async () => {
    await pool.release(lease);
    await fs.rm(parent, { recursive: true });
  });

  it("kills a job uid's leftover child and a stubborn worker with only the KILL capability", async () => {
    const r = await superviseJob(await spawnJob(lease, "build", ["orphan"], { script: WORKER }), quick);
    assert.deepEqual([r.code, r.stopped], [0, null], r.stderr);
    assert.ok(await gone(Number(r.stdout)));

    const stubborn = await spawnJob(lease, "build", ["sleep", "stubborn"], { script: WORKER });
    const s = await timeOutStubborn(stubborn);
    assert.deepEqual([s.stopped, s.signal], ["aborted", "SIGKILL"]);
  });
});
