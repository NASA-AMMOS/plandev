// Optional slow comparison: ./fprime-toolchain/smoke-test --cache
import assert from "node:assert/strict";
import { createHash } from "node:crypto";
import { readFileSync, readdirSync } from "node:fs";
import { it } from "node:test";
import { buildResult } from "../src/build.ts";
import { runJob } from "../src/job.ts";
import { LeasePool } from "../src/lease.ts";
import { Failed } from "../src/payloads.ts";
import { buildJobInput, requireReadOnlyWorkspaceMount } from "../src/workspace.ts";

it("reuses dependencies without changing verified modules or hiding local edits", async (t) => {
  await requireReadOnlyWorkspaceMount();
  const pool = await LeasePool.open({ parent: "/scratch", first: 20001, count: 2 });
  const script = `${import.meta.dirname}/fixtures/cache.py`;
  const copy = await runJob(pool, "build", ["copy"], { script, signal: AbortSignal.timeout(60_000) });
  assert.deepEqual(copy.cleanup, { released: true });
  assert.equal(copy.code, 0, copy.stderr);
  t.diagnostic(copy.stdout.toString().trim());

  async function build(mode: "cold" | "seeded", workspaceLocation: string, nested = false) {
    const sequencePath = nested ? "sequences/commissioning/src/bin/startup.rs" : "src/bin/startup.rs";
    const commit = readFileSync(`/ws/expected/${workspaceLocation}.commit`, "utf8").trim();
    const dictionary = readFileSync(`/ws/${workspaceLocation}/dictionary/commands.json`);
    const dictionaryHash = createHash("sha256").update(dictionary).digest("hex");
    const input = await buildJobInput({ workspaceLocation, sequencePath, dictionaryHash });
    const start = performance.now();
    const result = await runJob(pool, "build", [mode], { script, input, signal: AbortSignal.timeout(300_000) });
    const seconds = ((performance.now() - start) / 1000).toFixed(2);
    assert.deepEqual(result.cleanup, { released: true });
    assert.equal(result.stopped, null);
    assert.ok(!result.stderrTruncated);
    const restricted = nested && workspaceLocation === "profile";
    assert.equal(result.code, restricted ? 1 : 0, result.stderr);
    const fresh = [...result.stderr.matchAll(/^ +Fresh (\S+)/gm)].map((match) => match[1]);
    const pkg = nested ? "commissioning" : "flight-ops";
    t.diagnostic(`${workspaceLocation}/${pkg} ${mode}: ${seconds}s, ${fresh.length} fresh dependencies`);
    if (mode === "seeded") {
      for (const dep of ["fprime_build", "fprime_macros"]) assert.ok(fresh.includes(dep), `did not reuse ${dep}`);
    } else {
      assert.equal(fresh.length, 0, "cold build reused dependencies");
    }
    assert.match(result.stderr, /^ +Compiling mission /m);
    assert.match(result.stderr, nested ? /^ +Compiling commissioning /m : /^ +Compiling flight-ops /m);

    if (restricted) {
      assert.throws(() => buildResult(result), (e) => {
        assert.ok(e instanceof Failed);
        assert.equal(e.body.commit, commit);
        assert.equal(e.body.error, "BUILD_FAILED");
        assert.match(e.body.log!, /blocked by commissioning profile/);
        assert.ok(!("wasmBase64" in e.body));
        return true;
      });
      return;
    }
    const built = buildResult(result);
    assert.equal(built.commit, commit);
    return Buffer.from(built.wasmBase64, "base64");
  }

  // One independent empty-target reference per (commit, package). Every call takes a fresh lease.
  const original = await build("cold", "flight");
  let overlap = false;
  const timer = setInterval(() => { overlap ||= readdirSync("/scratch").length === 2; }, 100);
  try {
    const concurrent = await Promise.all([build("seeded", "flight"), build("seeded", "flight")]);
    assert.ok(overlap, "expected two live scratch directories for the same commit");
    for (const module of concurrent) assert.deepEqual(module, original);
  } finally {
    clearInterval(timer);
  }

  // A → B → A must pick up the edit and then reproduce the original bytes.
  const edited = await build("cold", "command");
  assert.notDeepEqual(edited, original);
  assert.deepEqual(await build("seeded", "flight"), original);
  assert.deepEqual(await build("seeded", "command"), edited);
  assert.deepEqual(await build("seeded", "flight"), original);

  for (const name of ["dictionary", "helper", "profile"]) {
    const reference = await build("cold", name);
    if (name === "profile") assert.deepEqual(reference, original);
    else assert.notDeepEqual(reference, original);
    assert.deepEqual(await build("seeded", name), reference);
  }
  await build("cold", "profile", true);
  await build("seeded", "profile", true);
  assert.deepEqual(readdirSync("/scratch"), []);
});
