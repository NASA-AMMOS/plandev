// Second half of smoke-test. The production worker sees only the read-only Git store.
import assert from "node:assert/strict";
import { createHash } from "node:crypto";
import { existsSync, readFileSync, readdirSync, statfsSync } from "node:fs";
import { it } from "node:test";
import { buildResult } from "../src/build.ts";
import { runJob } from "../src/job.ts";
import { LeasePool } from "../src/lease.ts";
import { Failed } from "../src/payloads.ts";
import { buildJobInput, requireReadOnlyWorkspaceMount } from "../src/workspace.ts";

const memoryFile = existsSync("/sys/fs/cgroup/memory.current")
  ? "/sys/fs/cgroup/memory.current"
  : "/sys/fs/cgroup/memory/memory.usage_in_bytes";

it("builds the requested startup from Git even with a broken sibling and a dirty working tree", async (t) => {
  await requireReadOnlyWorkspaceMount();
  const pool = await LeasePool.open({ parent: "/scratch", first: 20001, count: 2 });
  const dictionary = readFileSync("/MathDeploymentTopologyDictionary.json", "utf8") + "\r\n";
  const dictionaryHash = createHash("sha256").update(dictionary).digest("hex");
  const expectedCommit = readFileSync("/ws/expected/commit", "utf8").trim();
  const expectedRootBinaryBytes = readFileSync("/ws/expected/flight-ops.wasm");
  const expectedNestedBinaryBytes = readFileSync("/ws/expected/commissioning.wasm");
  assert.notDeepEqual(expectedRootBinaryBytes, expectedNestedBinaryBytes);

  async function build(sequencePath: string, expected: Buffer | "broken") {
    const input = await buildJobInput({ workspaceLocation: "flight", sequencePath, dictionaryHash });
    const result = await runJob(pool, "build", [], { input, signal: AbortSignal.timeout(300_000) });
    assert.deepEqual(result.cleanup, { released: true });
    if (expected === "broken") {
      assert.throws(() => buildResult(result), (e) => {
        assert.ok(e instanceof Failed);
        assert.equal(e.body.error, "BUILD_FAILED", result.stderr);
        assert.equal(e.body.commit, expectedCommit);
        assert.ok(!("wasmBase64" in e.body));
        assert.match(e.body.log!, /intentional smoke failure/);
        return true;
      });
    } else {
      assert.equal(result.code, 0, result.stderr);
      const built = buildResult(result);
      assert.equal(built.commit, expectedCommit);
      assert.deepEqual(Buffer.from(built.wasmBase64, "base64"), expected);
    }
  }

  async function measure(...jobs: [string, Buffer | "broken"][]) {
    // Sample the whole container, including compiler children and tmpfs. Short peaks may be missed.
    const start = performance.now();
    let memory = 0, processes = 0, scratch = 0, leases = 0;
    const timer = setInterval(() => {
      memory = Math.max(memory, Number(readFileSync(memoryFile, "utf8")));
      leases = Math.max(leases, readdirSync("/scratch").length);
      processes = Math.max(processes, readdirSync("/proc").filter((name) => /^\d+$/.test(name)).length);
      const { blocks, bfree, bsize } = statfsSync("/scratch");
      scratch = Math.max(scratch, (blocks - bfree) * bsize);
    }, 100);
    try {
      await Promise.all(jobs.map(([sequence, expected]) => build(sequence, expected)));
      assert.equal(leases, jobs.length, "expected a separate live scratch directory per build");
      assert.deepEqual(readdirSync("/scratch"), []);
    } finally {
      clearInterval(timer);
      const seconds = ((performance.now() - start) / 1000).toFixed(1);
      const mib = (bytes: number) => Math.ceil(bytes / 2 ** 20);
      t.diagnostic(`${jobs.map(([path]) => path).join(" + ")} in ${seconds}s, sampled peaks: ` +
        `${mib(memory)} MiB memory, ${processes} processes, ${mib(scratch)} MiB scratch`);
    }
  }

  await measure(["src/bin/startup.rs", expectedRootBinaryBytes]);
  await measure(["sequences/commissioning/src/bin/startup.rs", expectedNestedBinaryBytes], ["src/bin/broken.rs", "broken"]);
  assert.match(readFileSync("/ws/flight/src/bin/startup.rs", "utf8"), /uncommitted change/);
});
