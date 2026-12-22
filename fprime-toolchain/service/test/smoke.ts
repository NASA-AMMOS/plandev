// First half of smoke-test. Prepare a disposable workspace for smoke-build.ts.
import assert from "node:assert/strict";
import { spawnSync } from "node:child_process";
import { chownSync, mkdirSync, readFileSync, readdirSync } from "node:fs";
import { it } from "node:test";
import type { AddressInfo } from "node:net";
import { initRoute } from "../src/init.ts";
import { runJob } from "../src/job.ts";
import { LeasePool } from "../src/lease.ts";
import type { ErrorBody, InitSuccess } from "../src/payloads.ts";
import { createApp } from "../src/server.ts";

it("refuses to run Git as the Compose root supervisor", () => {
  assert.equal(process.getuid?.(), 0);
  const result = spawnSync("/usr/bin/python3", ["-I", "-S", "/opt/fprime/launcher.py", "--", "/usr/bin/git", "--version"]);
  assert.equal(result.status, 125);
  assert.match(result.stderr.toString(), /refusing to run as root/);
  assert.equal(result.stdout.length, 0);
});

function initRequest() {
  const dictionaryText = readFileSync("/MathDeploymentTopologyDictionary.json", "utf8") + "\r\n";
  return { crateName: "flight-ops", sequenceName: "startup", profile: "restrict", dictionaryText };
}

/** POST /init over real HTTP as the Action sends it, through main.ts's wiring. The image has no supertest. */
async function postInit(pool: LeasePool, body: object) {
  const server = createApp({ init: (b, signal) => initRoute(pool, b, signal) }).listen(0);
  try {
    const { port } = server.address() as AddressInfo;
    const res = await fetch(`http://127.0.0.1:${port}/init`, {
      method: "POST",
      headers: { "content-type": "application/json" },
      body: JSON.stringify(body),
    });
    return { status: res.status, body: (await res.json()) as InitSuccess & ErrorBody };
  } finally {
    server.close();
  }
}

it("generates a shared dictionary and a root sequence package over HTTP, cleaning up even on failure", async () => {
  const uid = 20000;
  const pool = await LeasePool.open({ parent: "/scratch", first: uid, count: 1 });
  const body = initRequest();
  const bad = await postInit(pool, { ...body, dictionaryText: "invalid" });
  assert.equal(bad.status, 422);
  assert.deepEqual(bad.body, { error: "INIT_FAILED", message: "fprime-project-init: could not generate the workspace" });
  assert.deepEqual(readdirSync("/scratch"), []);

  const good = await postInit(pool, body);
  assert.equal(good.status, 200, JSON.stringify(good.body));
  const { files }: InitSuccess = good.body;
  const contents = new Map(files.map(({ path, content }) => [path, content]));
  assert.equal(contents.get("dictionary/commands.json"), body.dictionaryText);
  assert.match(contents.get("Cargo.toml")!, /\[package\]\s+name = "flight-ops"/);
  assert.match(contents.get("Cargo.toml")!, /\[workspace\]/);
  assert.ok(!contents.has("build.rs"));
  assert.match(contents.get("src/bin/startup.rs")!, /use mission::\*;\s+#\[fprime_main\(restrict\)\]/);
  for (const name of [
    "Cargo.lock", ".cargo/wasm-link", ".vscode/settings.json", "profile_restrict.toml", "sequencer.toml",
    "tests/startup.rs", "dictionary/build.rs", "dictionary/src/lib.rs",
  ]) {
    assert.ok(contents.has(name), name);
  }
  assert.deepEqual(readdirSync("/scratch"), []);

  // The setup job runs Git and the reference builds as the pool's only uid.
  // The next container mounts this disposable volume read-only for the real worker.
  const cache = process.env.SMOKE_CACHE === "true";
  const directories = [
    "expected", "flight", "redirect", "no-autobins", "stale-lock", "missing-limits", "tight-limits", "broken-helper",
  ];
  if (cache) directories.push("command", "dictionary", "helper", "profile");
  for (const name of directories) {
    const dir = `/ws/${name}`;
    mkdirSync(dir, { mode: 0o755 });
    chownSync(dir, uid, uid);
  }
  const setup = await runJob(pool, "build", cache ? ["--cache"] : [], {
    script: `${import.meta.dirname}/fixtures/prepare.py`,
    input: JSON.stringify(good.body),
    signal: AbortSignal.timeout(300_000),
  });
  assert.equal(setup.code, 0, setup.stdout.toString() + setup.stderr);
  assert.equal(setup.stopped, null);
  assert.deepEqual(setup.cleanup, { released: true });
  assert.deepEqual(readdirSync("/scratch"), []);
});
