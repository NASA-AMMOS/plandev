import assert from "node:assert/strict";
import { describe, it } from "node:test";
import request from "supertest";
import { createApp, parsePort } from "../src/server.ts";

describe("app", () => {
  const app = createApp();

  it("answers GET /health", async () => {
    const res = await request(app).get("/health");
    assert.equal(res.status, 200);
    assert.deepEqual(res.body, { status: "ok" });
  });

  it("returns 404 for unknown routes and methods", async () => {
    for (const [method, path] of [["get", "/nope"], ["post", "/health"], ["get", "/health/x"]] as const) {
      const res = await request(app)[method](path);
      assert.equal(res.status, 404, `${method} ${path}`);
      assert.deepEqual(res.body, { error: "NOT_FOUND", message: "no such route" });
    }
  });
});

describe("parsePort", () => {
  it("defaults when unset or empty", () => {
    assert.equal(parsePort(undefined, 27191), 27191);
    assert.equal(parsePort("", 27191), 27191);
  });

  it("accepts 1–65535", () => {
    assert.equal(parsePort("1", 0), 1);
    assert.equal(parsePort("65535", 0), 65535);
  });

  it("rejects anything else", () => {
    for (const value of ["0", "65536", "-1", "80.5", "1e3", " 80", "0x50", "abc"]) {
      assert.throws(() => parsePort(value, 1), /invalid port/, value);
    }
  });
});
