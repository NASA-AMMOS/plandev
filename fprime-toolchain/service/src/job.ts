import { type ChildProcessWithoutNullStreams, spawn } from "node:child_process";
import { once } from "node:events";
import path from "node:path";
import type { Cleanup, Lease, LeasePool } from "./lease.ts";

/** The image's job entry points (D13), all Python. rust-analyzer joins them in M3. */
export const ENTRY_POINTS = {
  init: "/usr/local/bin/fprime-project-init",
  build: "/usr/local/bin/fprime-project-build",
} as const;
export type EntryPoint = keyof typeof ENTRY_POINTS;

// Root-owned in the image (2.12a). `-I -S`: only the image's standard library, whatever the job's environment
// and cwd hold. The same interpreter and flags run the entry point, rather than its #! line.
const PYTHON = ["/usr/bin/python3", "-I", "-S"];
const LAUNCHER = "/opt/fprime/launcher.py";

/**
 * Starts one job (D1, step 3): Python runs the launcher as the lease's uid/gid in a new process group, in the
 * job directory, and the launcher checks the identity and execs `entry` in place, so the child's pid is the
 * worker's. Stdin, stdout and stderr are the only descriptors it gets. Resolves once the process exists and
 * rejects if it couldn't start: Node throws some spawn errors (EPERM) and emits others (ENOENT, EAGAIN) as
 * `error`, and this gives callers one path. `superviseJob` takes it from there, `LeasePool.cleanUp` after it.
 */
export async function spawnJob(
  lease: Lease,
  entry: EntryPoint,
  args: readonly string[],
  /** Tests only: a fixture in place of the entry point. */
  { script = ENTRY_POINTS[entry] }: { script?: string } = {},
): Promise<ChildProcessWithoutNullStreams> {
  const [python, ...flags] = PYTHON;
  const child = spawn(python, [...flags, LAUNCHER, "--", ...PYTHON, script, ...args], {
    // libuv enters it before dropping root, which needs DAC_OVERRIDE for a 0700 directory owned by the job.
    cwd: lease.dir,
    uid: lease.id,
    gid: lease.id,
    detached: true,
    shell: false,
    stdio: ["pipe", "pipe", "pipe"],
    env: jobEnv(lease.dir),
  });
  await once(child, "spawn");
  return child;
}

/** Nothing of Node's environment: tool locations from the image, everything writable under the job directory. */
function jobEnv(dir: string): NodeJS.ProcessEnv {
  return {
    // The rust image's own PATH and rustup/Cargo homes. Cargo's home stays the image's, for the vendored crates.
    PATH: "/usr/local/cargo/bin:/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin",
    RUSTUP_HOME: "/usr/local/rustup",
    CARGO_HOME: "/usr/local/cargo",
    CARGO_NET_OFFLINE: "true",
    // Created by the worker before it starts any tool (2.20, 2.22a).
    HOME: path.join(dir, "home"),
    TMPDIR: path.join(dir, "tmp"),
    CARGO_TARGET_DIR: path.join(dir, "target"),
  };
}

/**
 * Retained bytes per stream. Stdout carries the D13 records (the base64 module is the big one), stderr the logs
 * Node translates into diagnostics (the response keeps only a 64 KiB tail, payloads.ts).
 */
export const OUTPUT_LIMITS = { stdout: 16 * 1024 * 1024, stderr: 1024 * 1024 };
/** From SIGTERM to SIGKILL, and from the worker's exit to giving up on its pipes. */
export const GRACE_MS = 5000;

export type StopReason = "aborted" | "stdout over limit" | "pipes held open";

export interface JobResult {
  code: number | null;
  signal: NodeJS.Signals | null;
  /** Retain the start of stdout even on overflow so buildResult can still recover the commit. */
  stdout: Buffer;
  stderr: string;
  stderrTruncated: boolean;
  /** Why Node stopped the job, if it did. Any reason means stdout is incomplete or untrusted. */
  stopped: StopReason | null;
}

/**
 * Supervises a job from `spawnJob` to the end: writes `input` to stdin and closes it, drains both pipes
 * concurrently, and stops the process group when `signal` aborts (the route's one deadline, which also fires
 * when the client goes away) or stdout passes its limit: SIGTERM, then SIGKILL after `graceMs`. Stderr past its
 * limit is dropped and marked, and the job keeps running. On any exit the rest of the group is killed so the
 * pipes can close; if something outside the group still holds them after `graceMs`, Node closes its ends and
 * reports "pipes held open". Survivors outside the group are `LeasePool.cleanUp`'s (by uid). Resolves once
 * the pipes have closed, with every timer and listener cleared; never rejects.
 */
export function superviseJob(
  child: ChildProcessWithoutNullStreams,
  {
    input = "",
    signal,
    limits = OUTPUT_LIMITS,
    graceMs = GRACE_MS,
    stdoutPrefix,
  }: {
    input?: string | Buffer;
    signal?: AbortSignal;
    limits?: typeof OUTPUT_LIMITS;
    graceMs?: number;
    /** Fill this small buffer as stdout arrives, so a deadline can report the build's pin. */
    stdoutPrefix?: Buffer;
  } = {},
): Promise<JobResult> {
  const pgid = child.pid!;
  const stdout: Buffer[] = [];
  const stderr: Buffer[] = [];
  let stdoutBytes = 0;
  let stderrBytes = 0;
  let stderrTruncated = false;
  let stopped: StopReason | null = null;
  let exited = false;
  let timer: NodeJS.Timeout | undefined;

  // The group outlives its leader while any member does, and its id can't be reused until then: ESRCH means
  // nobody is left.
  const killGroup = (sig: NodeJS.Signals) => {
    try {
      process.kill(-pgid, sig);
    } catch (e) {
      if ((e as NodeJS.ErrnoException).code !== "ESRCH") throw e;
    }
  };
  const forceClose = () => {
    child.stdout.destroy();
    child.stderr.destroy();
  };
  const stop = (reason: StopReason) => {
    if (stopped) return;
    stopped = reason;
    // After the exit the group is already dead, and whatever holds the pipes is outside it: stop waiting.
    if (exited) return forceClose();
    killGroup("SIGTERM");
    timer = setTimeout(() => killGroup("SIGKILL"), graceMs);
  };
  const onAbort = () => stop("aborted");

  // Keep reading past both limits: a writer blocked on a full pipe would never exit.
  child.stdout.on("data", (chunk: Buffer) => {
    if (stdoutPrefix && stdoutBytes < stdoutPrefix.length) chunk.copy(stdoutPrefix, stdoutBytes);
    const room = limits.stdout - stdoutBytes;
    if (room > 0) stdout.push(chunk.subarray(0, room));
    stdoutBytes += chunk.length;
    if (stdoutBytes > limits.stdout) stop("stdout over limit");
  });
  child.stderr.on("data", (chunk: Buffer) => {
    const room = limits.stderr - stderrBytes;
    if (room > 0) stderr.push(chunk.subarray(0, room));
    stderrBytes += chunk.length;
    if (stderrBytes > limits.stderr) stderrTruncated = true;
  });
  // EPIPE when the worker exits without reading its input: the exit status tells the story.
  child.stdin.on("error", () => {});
  child.stdin.end(input);

  return new Promise((resolve) => {
    child.on("exit", () => {
      exited = true;
      clearTimeout(timer);
      // Whatever the group left behind still holds the pipes' write ends. Nothing in it gets a grace period.
      killGroup("SIGKILL");
      timer = setTimeout(() => {
        stopped ??= "pipes held open";
        forceClose();
      }, graceMs);
    });
    child.on("close", (code, sig) => {
      clearTimeout(timer);
      signal?.removeEventListener("abort", onAbort);
      resolve({
        code,
        signal: sig,
        stdout: Buffer.concat(stdout),
        stderr: Buffer.concat(stderr).toString("utf8"),
        stderrTruncated,
        stopped,
      });
    });
    if (signal?.aborted) onAbort();
    else signal?.addEventListener("abort", onAbort, { once: true });
  });
}

/**
 * One job from lease to cleanup: acquires a lease, spawns and supervises `entry`, and runs D1 cleanup
 * (`LeasePool.cleanUp`) on every way out, a failed spawn included. Throws `Busy` with no lease free, and
 * rethrows a spawn failure.
 */
export async function runJob(
  pool: LeasePool,
  entry: EntryPoint,
  args: readonly string[],
  { script, spawn = spawnJob, ...options }: Parameters<typeof superviseJob>[1] & {
    script?: string;
    spawn?: typeof spawnJob; // Tests can run a fixture without changing uid.
  } = {},
): Promise<JobResult & { cleanup: Cleanup }> {
  const lease = await pool.acquire();
  let result: JobResult;
  try {
    options.signal?.throwIfAborted();
    result = await superviseJob(await spawn(lease, entry, args, { script }), options);
  } catch (e) {
    // The launcher may have started, so clean up all the same.
    await pool.cleanUp(lease);
    throw e;
  }
  return { ...result, cleanup: await pool.cleanUp(lease) };
}
