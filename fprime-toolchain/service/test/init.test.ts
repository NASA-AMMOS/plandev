import assert from "node:assert/strict";
import { describe, it } from "node:test";
import request from "supertest";
import { initResult } from "../src/init.ts";
import type { JobResult } from "../src/job.ts";
import { createApp } from "../src/server.ts";

const files = [
  { path: "Cargo.toml", content: "[package]\n" },
  { path: ".cargo/wasm-link", content: "#!/bin/sh\n" },
  { path: "dictionary/commands.json", content: "{\"é\":1}\r\n" },
];

function job(overrides: Partial<JobResult> = {}): JobResult {
  const stdout = Buffer.from(JSON.stringify({ files }));
  return { code: 0, signal: null, stdout, stderr: "", stderrTruncated: false, stopped: null, ...overrides };
}

function fails(result: JobResult, status: number, message: RegExp) {
  assert.throws(
    () => initResult(result),
    (e: { status?: number; body?: object }) => {
      assert.equal(e.status, status);
      assert.deepEqual(Object.keys(e.body!).sort(), ["error", "message"]);
      assert.equal((e.body as { error: string }).error, "INIT_FAILED");
      assert.match((e.body as { message: string }).message, message);
      return true;
    },
  );
}

describe("initResult", () => {
  it("returns the worker's files exactly", () => {
    assert.deepEqual(initResult(job()), { files });
  });

  it("fails with no files on a nonzero exit or a stopped job, even with valid stdout", () => {
    fails(job({ code: 1, stderr: "cargo noise\nfprime-project-init: invalid profile\n" }), 422, /^fprime-project-init: invalid profile$/);
    fails(job({ code: 1, stderr: "secret dictionary text" }), 422, /^could not generate the workspace$/);
    fails(job({ code: null, signal: "SIGKILL", stopped: "aborted" }), 422, /could not generate/);
    fails(job({ stopped: "stdout over limit" }), 422, /could not generate/);
  });

  it("rejects any stdout outside the contract", () => {
    const bad: unknown[] = [
      "not json",
      null,
      [],
      { files, extra: 1 },
      { files: "x" },
      { files: Array.from({ length: 65 }, (_, i) => ({ path: `f${i}`, content: "" })) },
      ...[
        "../escape", "/abs", "a//b", "a/./b", "", "target/x", "src/con.rs", "src/COM1", ".git/config",
        "a\\b", "space here", "a/", "nul", "é.rs",
      ].map((path) => ({ files: [{ path, content: "" }] })),
      { files: [{ path: "a", content: "" }, { path: "a", content: "" }] },
      { files: [{ path: "a", content: 1 }] },
      { files: [{ path: "a", content: "", mode: 0o755 }] },
      { files: [null] },
    ];
    for (const value of bad) {
      const stdout = Buffer.from(typeof value === "string" ? value : JSON.stringify(value));
      fails(job({ stdout }), 500, /invalid file list/);
    }
  });

  it("answers the route with the failure's status and body only", async () => {
    const app = createApp({ init: async () => initResult(job({ code: 1 })) });
    const res = await request(app).post("/init").send({});
    assert.equal(res.status, 422);
    assert.deepEqual(res.body, { error: "INIT_FAILED", message: "could not generate the workspace" });
  });
});
