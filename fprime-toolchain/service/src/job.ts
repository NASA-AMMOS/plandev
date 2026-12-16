import { type ChildProcessWithoutNullStreams, spawn } from "node:child_process";
import { once } from "node:events";
import path from "node:path";
import type { Lease } from "./lease.ts";

/** The image's job entry points (D13), all Python. The cleanup helper joins them in 2.11b, rust-analyzer in M3. */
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
 * Starts one job (D1, step 3): Python runs the launcher as the lease's uid/gid in a new process group, the
 * launcher checks the identity, enters the job directory and execs `entry` in place, so the child's pid is the
 * worker's. Stdin, stdout and stderr are the only descriptors it gets. Resolves once the process exists and
 * rejects if it couldn't start: Node throws some spawn errors (EPERM) and emits others (ENOENT, EAGAIN) as
 * `error`, and this gives callers one path. Reading the pipes, deadlines and cleanup are the caller's (2.11a, 2.11b).
 *
 * The spawn cwd is `/`: libuv changes directory before it drops root, and Node has no DAC_OVERRIDE for a 0700
 * job directory, so the launcher's `--cwd` enters it as the job.
 */
export async function spawnJob(
  lease: Lease,
  entry: EntryPoint,
  args: readonly string[],
  /** Tests only: a fixture in place of the entry point. */
  { script = ENTRY_POINTS[entry] }: { script?: string } = {},
): Promise<ChildProcessWithoutNullStreams> {
  const [python, ...flags] = PYTHON;
  const child = spawn(python, [...flags, LAUNCHER, "--cwd", lease.dir, "--", ...PYTHON, script, ...args], {
    cwd: "/",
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
