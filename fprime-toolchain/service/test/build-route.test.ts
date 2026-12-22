import assert from "node:assert/strict";
import { spawn } from "node:child_process";
import fs from "node:fs/promises";
import type { AddressInfo } from "node:net";
import os from "node:os";
import path from "node:path";
import { describe, it, type TestContext } from "node:test";
import request from "supertest";
import { buildRoute } from "../src/build.ts";
import { LeasePool } from "../src/lease.ts";
import { createApp } from "../src/server.ts";

const body = { workspaceLocation: "flight", sequencePath: "src/bin/startup.rs", dictionaryHash: "d".repeat(64) };
const commit = "a".repeat(40);
const pin = JSON.stringify({ commit }) + "\n";
const wasmBase64 = "AGFzbQEAAAA=";
const success = pin + JSON.stringify({ wasmBase64 }) + "\n";

// Use the real route, pipes and lease cleanup. Only the worker and uid isolation need doubles.
async function setup(t: TestContext, output: string, exit: "0" | "1" | "wait") {
  const root = await fs.mkdtemp(path.join(os.tmpdir(), "build-route-"));
  const repo = path.join(root, body.workspaceLocation);
  const parent = path.join(root, "scratch");
  await fs.mkdir(repo);
  await fs.mkdir(parent);
  await fs.chmod(parent, 0o711);
  const pool = await LeasePool.open({ parent, first: 20000, count: 1, chown: async () => {} });
  // No uid switch here. Never scan or signal other processes on the developer's machine.
  const readdir = fs.readdir;
  t.mock.method(fs, "readdir", (dir: string) => dir === "/proc" ? [] : readdir(dir));

  const ready = Promise.withResolvers<void>();
  const done = Promise.withResolvers<void>();
  const { sequencePath, dictionaryHash } = body;
  const input = JSON.stringify({ repo, sequencePath, dictionaryHash });
  const build = buildRoute(pool, {
    root,
    spawn: async (lease, entry, args) => {
      assert.equal(entry, "build");
      assert.deepEqual(args, []);
      const worker = path.join(import.meta.dirname, "fixtures/worker.py");
      const child = spawn("python3", ["-I", "-S", worker, "build", input, output, exit], {
        cwd: lease.dir, detached: true,
      });
      child.stdout.once("data", () => ready.resolve());
      return child;
    },
  });
  const app = createApp({
    deadlineMs: 5000,
    build: (...args) => build(...args).finally(done.resolve),
  });
  t.after(async () => {
    try {
      // A 504 or disconnect can precede the end of cleanup.
      if (exit === "wait") await done.promise;
      assert.deepEqual(await readdir(parent), []);
    } finally {
      await fs.rm(root, { recursive: true, force: true });
    }
  });
  return { app, ready: ready.promise };
}

describe("POST /build", { timeout: 10_000 }, () => {
  it("returns the verified module and its commit", async (t) => {
    const { app } = await setup(t, success, "0");
    const response = await request(app).post("/build").send(body).expect(200);
    assert.deepEqual(response.body, { commit, wasmBase64, log: "", diagnostics: [] });
  });

  it("rejects caller-supplied paths and missing workspaces before leasing", async (t) => {
    const acquire = t.mock.method(LeasePool.prototype, "acquire", assert.fail);
    const { app } = await setup(t, success, "0");
    await request(app).post("/build").send({ ...body, repo: "/other" }).expect(400);
    await request(app).post("/build").send({ ...body, workspaceLocation: "missing" }).expect(404);
    await request(app).post("/build").send({ ...body, sequencePath: "x".repeat(65536) }).expect(413);
    assert.equal(acquire.mock.callCount(), 0);
  });

  for (const error of ["DICTIONARY_MISMATCH", "SEQUENCE_TARGET_MISMATCH", "BUILD_FAILED", "VERIFY_FAILED"]) {
    it(`returns the pin and no module for ${error}`, async (t) => {
      const { app } = await setup(t, pin + JSON.stringify({ error, message: "failed" }) + "\n", "1");
      const response = await request(app).post("/build").send(body).expect(422);
      assert.deepEqual(response.body, { commit, error, message: "failed", log: "", diagnostics: [] });
    });
  }

  for (const [name, output, expected] of [
    ["before a complete pin", pin.trimEnd(), {}],
    ["with a malformed pin", "bad pin\n", {}],
    ["after a complete pin", pin, { commit }],
  ] as const) {
    it(`times out ${name}`, async (t) => {
      t.mock.timers.enable({ apis: ["setTimeout"] });
      const { app, ready } = await setup(t, output, "wait");
      const response = request(app).post("/build").send(body).expect(504).then((r) => r.body);
      await ready;
      t.mock.timers.tick(5000);
      assert.deepEqual(await response, {
        error: "TIMEOUT", message: "no response within 5000 ms", ...expected,
      });
    });
  }

  it("stops the worker and cleans scratch on disconnect", async (t) => {
    const { app, ready } = await setup(t, pin, "wait");
    const server = app.listen(0);
    t.after(() => server.close());
    const { port } = server.address() as AddressInfo;
    const controller = new AbortController();
    const response = fetch(`http://127.0.0.1:${port}/build`, {
      method: "POST", signal: controller.signal, headers: { "content-type": "application/json" }, body: JSON.stringify(body),
    });
    await ready;
    controller.abort();
    await assert.rejects(response, { name: "AbortError" });
  });
});
