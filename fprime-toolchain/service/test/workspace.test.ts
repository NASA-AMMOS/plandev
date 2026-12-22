import assert from "node:assert/strict";
import fs from "node:fs/promises";
import os from "node:os";
import path from "node:path";
import { it } from "node:test";
import { InvalidRequest } from "../src/payloads.ts";
import { buildJobInput, requireReadOnlyWorkspaceMount, WorkspaceNotFound } from "../src/workspace.ts";

const mount = "48 25 8:1 /store /ws ro,relatime - ext4 /dev/sda1 rw\n";

it("requires /ws itself to be mounted before attempting a probe", async (t) => {
  t.mock.method(fs, "readFile", async () => "48 25 8:1 /ws /ws/other ro - ext4 /dev/sda1 rw\n");
  const open = t.mock.method(fs, "open", assert.fail);
  await assert.rejects(requireReadOnlyWorkspaceMount(), /Missing workspace mount/);
  assert.equal(open.mock.callCount(), 0);
});

for (const code of ["EROFS", "EACCES", "EEXIST"]) {
  it(`accepts only EROFS and removes nothing on a failed create (${code})`, async (t) => {
    t.mock.method(fs, "readFile", async () => mount);
    t.mock.method(fs, "open", async () => { throw Object.assign(new Error(code), { code }); });
    const unlink = t.mock.method(fs, "unlink", assert.fail);
    if (code === "EROFS") await requireReadOnlyWorkspaceMount();
    else await assert.rejects(requireReadOnlyWorkspaceMount(), /Could not verify/);
    assert.equal(unlink.mock.callCount(), 0);
  });
}

it("removes its own probe and rejects a writable mount", async (t) => {
  t.mock.method(fs, "readFile", async () => mount.replace("ro,", "rw,"));
  const close = t.mock.fn(async () => {});
  const open = t.mock.method(fs, "open", async () => ({ close }));
  const unlink = t.mock.method(fs, "unlink", async () => {});
  await assert.rejects(requireReadOnlyWorkspaceMount(), /is writable/);
  const [probe, flags] = open.mock.calls[0].arguments;
  assert.match(String(probe), /^\/ws\/\.fprime-probe-[\da-f-]+$/);
  assert.equal(flags, "wx");
  assert.deepEqual(unlink.mock.calls.map((call) => call.arguments), [[probe]]);
  assert.equal(close.mock.callCount(), 1);
});

const build = { sequencePath: "nested/src/bin/startup.rs", dictionaryHash: "a".repeat(64) };

it("prepares Python's input without looking for a project in the live tree", async (t) => {
  const root = await fs.mkdtemp(path.join(os.tmpdir(), "workspaces-"));
  t.after(() => fs.rm(root, { recursive: true }));
  const workspaceLocation = "My Workspace(1)";
  const repo = path.join(root, workspaceLocation);
  await fs.mkdir(repo);
  const input = await buildJobInput({ ...build, workspaceLocation }, root);
  assert.deepEqual(JSON.parse(input), { repo, ...build });
});

it("rejects traversal and caller-supplied repo paths before touching disk", async (t) => {
  const lookup = t.mock.method(fs, "lstat", assert.fail);
  await assert.rejects(buildJobInput({ ...build, workspaceLocation: "../other" }), InvalidRequest);
  await assert.rejects(buildJobInput({ ...build, workspaceLocation: "a", repo: "/other" }), InvalidRequest);
  assert.equal(lookup.mock.callCount(), 0);
});

it("rejects missing workspaces, files and links, even links to a directory inside the mount", async (t) => {
  const root = await fs.mkdtemp(path.join(os.tmpdir(), "workspaces-"));
  t.after(() => fs.rm(root, { recursive: true }));
  await fs.writeFile(path.join(root, "file"), "");
  await fs.mkdir(path.join(root, "other"));
  await fs.symlink("other", path.join(root, "link"), "dir");
  for (const workspaceLocation of ["missing", "file", "link"]) {
    await assert.rejects(buildJobInput({ ...build, workspaceLocation }, root), WorkspaceNotFound);
  }
});

it("keeps unexpected filesystem failures distinct and drops the host path", async (t) => {
  t.mock.method(fs, "lstat", async () => {
    throw Object.assign(new Error("EIO: /ws/private"), { code: "EIO" });
  });
  await assert.rejects(buildJobInput({ ...build, workspaceLocation: "private" }), {
    message: "Cannot inspect workspace (EIO)",
  });
});
