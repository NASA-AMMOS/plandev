import fs from "node:fs/promises";
import path from "node:path";
import { setTimeout as sleep } from "node:timers/promises";

/** No uid/gid is free: every one is held by a job or quarantined. */
export class Busy extends Error {}

/** Released: the id is free again. Otherwise it is quarantined for the life of the process, and `reason` says why. */
export type Cleanup = { released: true } | { released: false; reason: string };

/** How long processes of a job's uid may outlive SIGKILL (reaping included) before the id is quarantined. */
export const STOP_MS = 10_000;

/** One job's identity (uid = gid = `id`) and its private directory, `<parent>/<id>`. */
export type Lease = { readonly id: number; readonly dir: string };

export type LeasePoolOptions = {
  /** Supervisor-owned, traversable by jobs and writable only by its owner: the 0711 `/scratch` tmpfs. */
  parent: string;
  /** The pool is `first` … `first + count - 1`; each id is used as both uid and gid. */
  first: number;
  count: number;
  /** Tests only: a non-root test run can't chown. */
  chown?: (dir: string, uid: number, gid: number) => Promise<void>;
};

/**
 * Hands each Init, Build or LSP session its own uid/gid and a 0700 job directory owned by it (D1).
 *
 * An id comes back only once `cleanUp` (or, for a lease nothing ran as, `release`) has removed its directory:
 * an id whose processes or directory won't go is quarantined for the life of the process. So is
 * anything uncertain: a directory already there at acquire or at startup. Scratch is a tmpfs and `init: true`
 * ends the container with Node, so a restart starts from an empty parent; a leftover entry found by `open`
 * is quarantined rather than trusted.
 */
export class LeasePool {
  readonly #parent: string;
  readonly #chown: NonNullable<LeasePoolOptions["chown"]>;
  // Released ids go to the back, so an id is reused as late as possible.
  readonly #free: number[];
  // Each acquisition has a distinct object, even when the id and directory are reused.
  readonly #held = new Set<Lease>();

  private constructor(parent: string, ids: number[], chown: LeasePoolOptions["chown"]) {
    this.#parent = parent;
    this.#free = ids;
    this.#chown = chown ?? fs.chown;
  }

  /** Checks the parent and quarantines any id that already has an entry in it. */
  static async open({ parent, first, count, chown }: LeasePoolOptions): Promise<LeasePool> {
    if (!Number.isInteger(first) || !Number.isInteger(count) || first < 1 || count < 1 || first + count > 65534) {
      throw new Error(`invalid uid pool: first ${first}, count ${count}`);
    }
    if (!path.isAbsolute(parent)) throw new Error("scratch parent must be absolute");
    const st = await fs.stat(parent);
    // Jobs must reach their own directory (o+x) but never list, create or rename in the parent.
    if (!st.isDirectory() || (st.mode & 0o777) !== 0o711 || st.uid !== process.getuid?.()) {
      throw new Error(`scratch parent ${parent} must be a 0711 directory owned by this process`);
    }
    const existing = new Set(await fs.readdir(parent));
    const ids = Array.from({ length: count }, (_, i) => first + i);
    return new LeasePool(parent, ids.filter((id) => !existing.has(String(id))), chown);
  }

  /** Leases a free id and its 0700 directory. Pass the returned object to release or quarantine exactly once. */
  async acquire(): Promise<Lease> {
    for (;;) {
      const id = this.#free.shift();
      if (id === undefined) throw new Busy("no job identity is free; retry later");
      const dir = path.join(this.#parent, String(id));
      try {
        await fs.mkdir(dir, { mode: 0o700 });
      } catch (err) {
        if ((err as NodeJS.ErrnoException).code === "EEXIST") {
          // Someone else's state: never hand it out.
          continue;
        }
        // Nothing was created.
        this.#free.unshift(id);
        throw err;
      }
      try {
        // mkdir's mode is masked by the umask; set it exactly before the job can own it.
        await fs.chmod(dir, 0o700);
        await this.#chown(dir, id, id);
      } catch (err) {
        // Still ours and empty, so removing it leaves no trace of the id.
        await this.#removeOrQuarantine(id, dir);
        throw err;
      }
      const lease = Object.freeze({ id, dir });
      this.#held.add(lease);
      return lease;
    }
  }

  /**
   * D1 cleanup, after every job however it ended: SIGKILLs every process holding the id, in the job's group or
   * not, until /proc shows none; deletes the directory's contents without following symlinks; then removes the
   * directory and frees the id. Anything it can't confirm quarantines the id instead. Like `release`, it takes
   * the lease exactly once and throws for one this pool doesn't hold; otherwise it never rejects.
   */
  async cleanUp(lease: Lease): Promise<Cleanup> {
    // Consumed before the first await: a stale or repeated call can't touch a directory leased again since.
    this.#consume(lease);
    try {
      await stopProcesses(lease.id);
      // Nothing of the job runs and no other uid can enter its 0700 directory, so the tree holds still. fs.rm
      // lstats each entry and unlinks a symlink rather than following it. DAC_OVERRIDE gets past the modes the
      // job left; FOWNER, its sticky directories.
      for (const name of await fs.readdir(lease.dir)) await fs.rm(path.join(lease.dir, name), { recursive: true });
    } catch (e) {
      return { released: false, reason: `cleanup of id ${lease.id} failed: ${(e as Error).message}` };
    }
    if (!(await this.#removeOrQuarantine(lease.id, lease.dir))) {
      return { released: false, reason: `job directory for id ${lease.id} could not be removed` };
    }
    return { released: true };
  }

  /**
   * Returns the id when its directory is already empty and nothing ever ran as it. A job's lease goes to
   * `cleanUp`. Removes the directory; if that fails the id is quarantined and the error rethrown.
   */
  async release(lease: Lease): Promise<void> {
    this.#consume(lease);
    if (!(await this.#removeOrQuarantine(lease.id, lease.dir))) {
      throw new Error(`job directory for id ${lease.id} could not be removed; id quarantined`);
    }
  }

  /** Never reuses the id in this process: cleanup failed or couldn't be confirmed. */
  quarantine(lease: Lease): void {
    this.#consume(lease);
  }

  // Consume before the first await. Only a successful rmdir can put the id back in #free.
  #consume(lease: Lease): void {
    if (!this.#held.delete(lease)) throw new Error(`id ${lease.id} is not leased to this job`);
  }

  async #removeOrQuarantine(id: number, dir: string): Promise<boolean> {
    try {
      await fs.rmdir(dir);
    } catch {
      // Leave the id out of #free until the container restarts.
      return false;
    }
    this.#free.push(id);
    return true;
  }
}

/**
 * SIGKILLs every process with `id` among its uids or gids, zombies included, until /proc shows none; a job
 * can't change its ids, so that is exactly the job's processes, wherever they are. A fork racing a scan shows up
 * in the next one. Zombies go once init (`init: true`) reaps them.
 */
// ponytail: pid-based, so a process that exits between scan and kill could in principle have its pid reused
// within those microseconds; pidfd_open would close that, but Node has no API for it.
async function stopProcesses(id: number): Promise<void> {
  const deadline = Date.now() + STOP_MS;
  for (;;) {
    const pids = await processesOf(id);
    if (pids.length === 0) return;
    if (Date.now() > deadline) throw new Error(`processes ${pids.join(", ")} of id ${id} survive SIGKILL`);
    for (const pid of pids) {
      try {
        process.kill(pid, "SIGKILL");
      } catch (e) {
        if ((e as NodeJS.ErrnoException).code !== "ESRCH") throw e;
      }
    }
    await sleep(20);
  }
}

async function processesOf(id: number): Promise<number[]> {
  const pids: number[] = [];
  for (const pid of await fs.readdir("/proc")) {
    if (!/^\d+$/.test(pid)) continue;
    let status: string;
    try {
      status = await fs.readFile(`/proc/${pid}/status`, "utf8");
    } catch (e) {
      // Only a vanished process is safe to skip. An incomplete scan must quarantine the lease.
      const code = (e as NodeJS.ErrnoException).code;
      if (code === "ENOENT" || code === "ESRCH") continue;
      throw e;
    }
    // Real, effective, saved and filesystem ids. Threads share their leader's.
    if ((status.match(/^[UG]id:.*$/gm) ?? []).some((line) => line.split(/\s+/).slice(1).includes(String(id)))) {
      pids.push(Number(pid));
    }
  }
  return pids;
}
