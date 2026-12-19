import { randomUUID } from "node:crypto";
import fs from "node:fs/promises";
import path from "node:path";
import { parseBuildRequest } from "./payloads.ts";

const WORKSPACE_ROOT = "/ws";

/** Check the service's workspace volume before listening. An ordinary directory on the
 * read-only container root would also give EROFS. Field 5 of Linux mountinfo is the mount point. */
export async function requireReadOnlyWorkspaceMount(): Promise<void> {
  const mounts = await fs.readFile("/proc/self/mountinfo", "utf8");
  if (!mounts.split("\n").some((line) => line.split(" ", 5)[4] === WORKSPACE_ROOT)) {
    throw new Error("Missing workspace mount at /ws");
  }

  // A permissions error can hide a writable mount. Only a read-only filesystem passes.
  const probe = `${WORKSPACE_ROOT}/.fprime-probe-${randomUUID()}`;
  let file;
  try {
    file = await fs.open(probe, "wx", 0o600);
  } catch (err) {
    if ((err as NodeJS.ErrnoException).code === "EROFS") return;
    throw new Error("Could not verify that /ws is read-only", { cause: err });
  }

  // Only a successful exclusive create gives us a file to remove.
  try {
    await fs.unlink(probe);
  } finally {
    await file.close();
  }
  throw new Error("Workspace mount at /ws is writable. Mount it read-only");
}

export class WorkspaceNotFound extends Error {}

/** Prepare stdin for fprime-project-build --job (D13) before taking a lease.
 * Only tests override the mount point. Python finds the project in the pinned snapshot. */
export async function buildJobInput(body: unknown, root = WORKSPACE_ROOT): Promise<string> {
  const { workspaceLocation, sequencePath, dictionaryHash } = parseBuildRequest(body);
  // The parser guarantees a single name, so only the final component needs checking.
  // lstat sees a symlink as a link even when it points to another workspace directory.
  const repo = path.join(root, workspaceLocation);
  let entry;
  try {
    entry = await fs.lstat(repo);
  } catch (err) {
    const code = (err as NodeJS.ErrnoException).code;
    if (code === "ENOENT" || code === "ENAMETOOLONG") throw new WorkspaceNotFound();
    // The original filesystem error includes the request's workspace name.
    throw new Error(`Cannot inspect workspace (${code})`);
  }
  if (!entry.isDirectory()) throw new WorkspaceNotFound();
  return JSON.stringify({ repo, sequencePath, dictionaryHash });
}
