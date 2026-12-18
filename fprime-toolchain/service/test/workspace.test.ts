import assert from "node:assert/strict";
import fs from "node:fs/promises";
import { it } from "node:test";
import { requireReadOnlyWorkspaceMount } from "../src/workspace.ts";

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
