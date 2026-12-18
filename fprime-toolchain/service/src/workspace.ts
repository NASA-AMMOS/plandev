import { randomUUID } from "node:crypto";
import fs from "node:fs/promises";

/** Check the service's workspace volume before listening. An ordinary directory on the
 * read-only container root would also give EROFS. Field 5 of Linux mountinfo is the mount point. */
export async function requireReadOnlyWorkspaceMount(): Promise<void> {
  const mounts = await fs.readFile("/proc/self/mountinfo", "utf8");
  if (!mounts.split("\n").some((line) => line.split(" ", 5)[4] === "/ws")) {
    throw new Error("Missing workspace mount at /ws");
  }

  // A permissions error can hide a writable mount. Only a read-only filesystem passes.
  const probe = `/ws/.fprime-probe-${randomUUID()}`;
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
