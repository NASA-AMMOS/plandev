import * as fs from "node:fs/promises";
import path from "node:path";

/** No uid/gid is free: every one is held by a job or quarantined. */
export class Busy extends Error {}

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
 * An id comes back only through `release`, after D1 cleanup has emptied the job directory: release removes
 * the directory, and an id whose directory won't go is quarantined for the life of the process. So is
 * anything uncertain: a directory already there at acquire or at startup. Scratch is a tmpfs and `init: true`
 * ends the container with Node, so a restart starts from an empty parent; a leftover entry found by `open`
 * is quarantined rather than trusted.
 */
export class LeasePool {
  readonly #parent: string;
  readonly #chown: NonNullable<LeasePoolOptions["chown"]>;
  // Released ids go to the back, so an id is reused as late as possible.
  readonly #free: number[];
  readonly #held = new Set<number>();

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
    const ids = Array.from({ length: count }, (_, i) => first + i);
    const pool = new LeasePool(parent, ids, chown);
    for (const name of await fs.readdir(parent)) {
      const id = Number(name);
      if (String(id) === name && ids.includes(id)) pool.#quarantine(id);
    }
    return pool;
  }

  /** Leases a free id and creates its job directory: 0700, then handed to the id. Throws `Busy` if none. */
  async acquire(): Promise<Lease> {
    for (;;) {
      const id = this.#free.shift();
      if (id === undefined) throw new Busy("no job identity is free; retry later");
      this.#held.add(id);
      const dir = path.join(this.#parent, String(id));
      try {
        await fs.mkdir(dir, { mode: 0o700 });
      } catch (err) {
        if ((err as NodeJS.ErrnoException).code === "EEXIST") {
          // Someone else's state: never hand it out.
          this.#quarantine(id);
          continue;
        }
        // Nothing was created.
        this.#held.delete(id);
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
      return { id, dir };
    }
  }

  /**
   * Returns the id once cleanup (2.11b) has stopped its processes and emptied its directory. Removes the
   * directory; if that fails the id is quarantined and the error rethrown.
   */
  async release(lease: Lease): Promise<void> {
    if (!this.#held.has(lease.id)) throw new Error(`id ${lease.id} is not leased`);
    if (!(await this.#removeOrQuarantine(lease.id, lease.dir))) {
      throw new Error(`job directory for id ${lease.id} could not be removed; id quarantined`);
    }
  }

  /** Never reuses the id in this process: cleanup failed or couldn't be confirmed. */
  quarantine(lease: Lease): void {
    if (!this.#held.has(lease.id)) throw new Error(`id ${lease.id} is not leased`);
    this.#quarantine(lease.id);
  }

  async #removeOrQuarantine(id: number, dir: string): Promise<boolean> {
    try {
      await fs.rmdir(dir);
    } catch {
      this.#quarantine(id);
      return false;
    }
    this.#held.delete(id);
    this.#free.push(id);
    return true;
  }

  #quarantine(id: number): void {
    this.#held.delete(id);
    const i = this.#free.indexOf(id);
    if (i >= 0) this.#free.splice(i, 1);
    // ponytail: a quarantined id stays out until the container restarts; add a re-check if pools run dry.
  }
}
