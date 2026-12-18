import assert from "node:assert/strict";
import http from "node:http";
import type { AddressInfo } from "node:net";
import { describe, it } from "node:test";
import request from "supertest";
import { Busy } from "../src/lease.ts";
import { createApp, type JsonHandler, parsePort } from "../src/server.ts";
import { WorkspaceNotFound } from "../src/workspace.ts";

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

describe("JSON routes", () => {
  // A stand-in for Init and Build: echoes the body, or waits on the signal for `{ wait: true }`.
  let aborted: Promise<unknown> = Promise.resolve();
  let started = () => {};
  const echo: JsonHandler = async (body, signal) => {
    // If we were not passed wait option, just return the body
    if (!(body as { wait?: boolean }).wait) return { echo: body };
    // Otherwise if we were passed wait and we will wait until the passed signal is aborted to return
    aborted = new Promise((resolve) => signal.addEventListener("abort", () => resolve(signal.reason)));
    started();
    await aborted;
    return { late: true };
  };
  const app = createApp({ init: echo, maxBodyBytes: 1024 });

  it("answers a valid body", async () => {
    const res = await request(app).post("/init").send({ a: [1, "x"] });
    assert.equal(res.status, 200);
    assert.deepEqual(res.body, { echo: { a: [1, "x"] } });
  });

  it("answers 404 for a missing workspace without exposing the path", async () => {
    const missing = createApp({ build: async () => { throw new WorkspaceNotFound("/ws/private"); } });
    const res = await request(missing).post("/build").send({});
    assert.equal(res.status, 404);
    assert.deepEqual(res.body, { error: "WORKSPACE_NOT_FOUND", message: "workspace not found" });
  });

  it("answers 503 BUSY when no job identity is free", async () => {
    const busy = createApp({ build: async () => { throw new Busy("no job identity is free; retry later"); } });
    const res = await request(busy).post("/build").send({});
    assert.equal(res.status, 503);
    assert.equal(res.body.error, "BUSY");
  });

  it("rejects invalid JSON without echoing or logging it", async (t) => {
    const log = t.mock.method(console, "error", () => {});
    const res = await request(app).post("/init").type("json").send('{"dictionaryText": "SECRET');
    assert.equal(res.status, 400);
    assert.deepEqual(res.body, { error: "INVALID_REQUEST", message: "body is not readable JSON" });
    assert.equal(log.mock.callCount(), 0);
  });

  it("rejects a chunked body over the limit", async () => {
    const server = app.listen(0);
    try {
      const { port } = server.address() as AddressInfo;
      const res = await new Promise<{ status?: number; body: string }>((resolve, reject) => {
        const req = http.request({ port, method: "POST", path: "/init", headers: { "content-type": "application/json" } });
        req.on("response", (r) => {
          let body = "";
          r.setEncoding("utf8").on("data", (d) => (body += d)).on("end", () => resolve({ status: r.statusCode, body }));
        });
        req.on("error", reject);
        // No content-length: chunked, so the limit can only be enforced while reading.
        req.write('{"a":"');
        for (let i = 0; i < 4; i++) req.write("x".repeat(512));
        req.end('"}');
      });
      assert.equal(res.status, 413);
      assert.equal(JSON.parse(res.body).error, "INVALID_REQUEST");
    } finally {
      server.close();
    }
  });

  it("aborts the handler's signal when the client disconnects", async () => {
    const server = app.listen(0);
    try {
      const { port } = server.address() as AddressInfo;
      const running = new Promise<void>((resolve) => (started = resolve));
      const req = http.request({ port, method: "POST", path: "/init", headers: { "content-type": "application/json" } });
      req.on("error", () => {});
      req.end('{"wait":true}');
      await running;
      req.destroy();
      assert.match(String(await aborted), /client disconnected/);
    } finally {
      server.close();
    }
  });

  it("times out with TIMEOUT and aborts the handler's signal", async () => {
    const fast = createApp({ init: echo, deadlineMs: 50 });
    const res = await request(fast).post("/init").send({ wait: true });
    assert.equal(res.status, 504);
    assert.equal(res.body.error, "TIMEOUT");
    assert.match(String(await aborted), /deadline/);
  });

  it("closes a partial response if the deadline passes after headers were sent", async () => {
    const fast = createApp({ init: echo, deadlineMs: 50 });
    // Start a response and leave it open, without relying on a large payload or a slow client.
    const server = http.createServer((req, res) => {
      res.write("partial");
      fast(req, res);
    });
    await assert.rejects(request(server).post("/init").send({ wait: true }).timeout(2000), { code: "ECONNRESET" });
    assert.match(String(await aborted), /deadline/);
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
