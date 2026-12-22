// Second half of smoke-test. The production worker sees only the read-only Git store.
import assert from "node:assert/strict";
import { createHash } from "node:crypto";
import { existsSync, readFileSync, readdirSync, statfsSync } from "node:fs";
import { it } from "node:test";
import { buildResult } from "../src/build.ts";
import { runJob } from "../src/job.ts";
import { LeasePool } from "../src/lease.ts";
import { type BuildRequest, type Diagnostic, type ErrorCode, Failed } from "../src/payloads.ts";
import { buildJobInput, requireReadOnlyWorkspaceMount } from "../src/workspace.ts";

const memoryFile = existsSync("/sys/fs/cgroup/memory.current")
  ? "/sys/fs/cgroup/memory.current"
  : "/sys/fs/cgroup/memory/memory.usage_in_bytes";

it("builds the requested Git snapshot and preserves its commit on failure", async (t) => {
  await requireReadOnlyWorkspaceMount();
  const pool = await LeasePool.open({ parent: "/scratch", first: 20001, count: 2 });
  const dictionary = readFileSync("/MathDeploymentTopologyDictionary.json", "utf8") + "\r\n";
  const dictionaryHash = createHash("sha256").update(dictionary).digest("hex");
  const rootRequest = { workspaceLocation: "flight", sequencePath: "src/bin/startup.rs", dictionaryHash };
  const nestedRequest = { ...rootRequest, sequencePath: "sequences/commissioning/src/bin/startup.rs" };
  const redirected = { ...rootRequest, workspaceLocation: "redirect" };
  const expectedRootBinaryBytes = readFileSync("/ws/expected/flight-ops.wasm");
  const expectedNestedBinaryBytes = readFileSync("/ws/expected/commissioning.wasm");
  assert.notDeepEqual(expectedRootBinaryBytes, expectedNestedBinaryBytes);

  async function build(
    request: BuildRequest,
    expected: Buffer | ErrorCode,
    { log, message, diagnostic }: {
      log?: RegExp;
      message?: string;
      diagnostic?: Pick<Diagnostic, "severity" | "message" | "file">;
    } = {},
  ) {
    const expectedCommit = readFileSync(`/ws/expected/${request.workspaceLocation}.commit`, "utf8").trim();
    const input = await buildJobInput(request);
    const result = await runJob(pool, "build", [], { input, signal: AbortSignal.timeout(300_000) });
    assert.deepEqual(result.cleanup, { released: true });
    function checkOutput(body: { log?: string; diagnostics?: Diagnostic[] }) {
      if (log) assert.match(body.log!, log);
      assert.doesNotMatch(body.log ?? "", /\/scratch\//);
      if (diagnostic) {
        assert.ok(body.diagnostics?.some((d) => d.severity === diagnostic.severity &&
          d.message === diagnostic.message && d.file === diagnostic.file), JSON.stringify(body.diagnostics));
      }
    }
    if (typeof expected === "string") {
      assert.throws(() => buildResult(result), (e) => {
        assert.ok(e instanceof Failed);
        assert.equal(e.body.error, expected, result.stderr);
        assert.equal(e.body.commit, expectedCommit);
        assert.ok(!("wasmBase64" in e.body));
        checkOutput(e.body);
        if (message) assert.equal(e.body.message, message);
        return true;
      });
    } else {
      assert.equal(result.code, 0, result.stderr);
      const built = buildResult(result);
      assert.equal(built.commit, expectedCommit);
      checkOutput(built);
      assert.deepEqual(Buffer.from(built.wasmBase64, "base64"), expected);
    }
  }

  async function measure(...jobs: Parameters<typeof build>[]) {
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
      await Promise.all(jobs.map((job) => build(...job)));
      assert.equal(leases, jobs.length, "expected a separate live scratch directory per build");
      assert.deepEqual(readdirSync("/scratch"), []);
    } finally {
      clearInterval(timer);
      const seconds = ((performance.now() - start) / 1000).toFixed(1);
      const mib = (bytes: number) => Math.ceil(bytes / 2 ** 20);
      t.diagnostic(`${jobs.map(([request]) => request.sequencePath).join(" + ")} in ${seconds}s, sampled peaks: ` +
        `${mib(memory)} MiB memory, ${processes} processes, ${mib(scratch)} MiB scratch`);
    }
  }

  await measure([rootRequest, expectedRootBinaryBytes]);
  await measure(
    [nestedRequest, expectedNestedBinaryBytes, {
      diagnostic: { severity: "warning", message: "unused import: `core::mem`", file: nestedRequest.sequencePath },
      log: /warning: unused import/,
    }],
    [{ ...rootRequest, sequencePath: "src/bin/broken.rs" }, "BUILD_FAILED", {
      diagnostic: { severity: "error", message: "intentional smoke failure", file: "src/bin/broken.rs" },
      log: /error: intentional smoke failure/,
    }],
  );
  assert.match(readFileSync("/ws/flight/src/bin/startup.rs", "utf8"), /uncommitted change/);

  await t.test("points a nested build at the broken shared helper", async () => {
    await build({ ...nestedRequest, workspaceLocation: "broken-helper" }, "BUILD_FAILED", {
      diagnostic: { severity: "error", message: "broken shared helper", file: "dictionary/src/lib.rs" },
    });
  });

  await t.test("distinguishes a missing file from a Cargo target mismatch", async () => {
    await build({ ...rootRequest, sequencePath: "src/bin/missing.rs" }, "SEQUENCE_NOT_FOUND", {
      message: "Sequence 'src/bin/missing.rs' was not found in the selected commit.",
    });
  });

  await t.test("rejects a bin redirected to the other startup.rs", async () => {
    await build(redirected, "SEQUENCE_TARGET_MISMATCH", {
      message: "Requested 'src/bin/startup.rs', but Cargo maps the 'startup' binary to " +
        "'sequences/commissioning/src/bin/startup.rs'. Check [[bin]] in 'Cargo.toml'.",
    });
  });

  await t.test("explains why an existing sequence has no binary when autobins is disabled", async () => {
    await build({ ...rootRequest, workspaceLocation: "no-autobins" }, "SEQUENCE_TARGET_MISMATCH", {
      message: "'src/bin/startup.rs' exists, but Cargo lists no binary named 'startup' for this package. " +
        "Check autobins and [[bin]] in 'Cargo.toml'.",
    });
  });

  await t.test("refuses to update a stale lockfile", async () => {
    await build({ ...rootRequest, workspaceLocation: "stale-lock" }, "BUILD_FAILED", { log: /cannot update the lock file/ });
  });

  await t.test("does not fall back to root limits when nested limits are missing", async () => {
    await build({ ...nestedRequest, workspaceLocation: "missing-limits" }, "VERIFY_FAILED", { log: /could not read sequencer\.toml/ });
  });

  await t.test("respects a one-byte nested memory limit even though root limits pass", async () => {
    await build({ ...nestedRequest, workspaceLocation: "tight-limits" }, "VERIFY_FAILED", { log: /guestMemorySize .*configured for 1\b/ });
  });

  await t.test("checks the parcel dictionary before Cargo target selection", async () => {
    const wrongHash = "0".repeat(64);
    await build({ ...rootRequest, dictionaryHash: wrongHash }, "DICTIONARY_MISMATCH");
    // With the same commit and path, the mismatch must also win over the bin redirect above.
    await build({ ...redirected, dictionaryHash: wrongHash }, "DICTIONARY_MISMATCH");
  });
  assert.deepEqual(readdirSync("/scratch"), []);
});
