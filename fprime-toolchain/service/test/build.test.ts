import assert from "node:assert/strict";
import { spawn } from "node:child_process";
import { once } from "node:events";
import { readFileSync } from "node:fs";
import { describe, it } from "node:test";
import { buildResult } from "../src/build.ts";
import { superviseJob } from "../src/job.ts";
import { Failed, LIMITS } from "../src/payloads.ts";

const commit = "a".repeat(40);
const pin = JSON.stringify({ commit }) + "\n";
const wasmBase64 = "AGFzbQEAAAA=";
const success = JSON.stringify({ wasmBase64 }) + "\n";
const failure = '{"error":"BUILD_FAILED","message":"compile error"}\n';

type Job = Parameters<typeof buildResult>[0];
function job(stdout: string, overrides: Partial<Job> = {}): Job {
  return {
    stdout: Buffer.from(stdout), code: 0, signal: null, stopped: null, cleanup: { released: true },
    stderr: "", stderrTruncated: false, ...overrides,
  };
}

function rejects(result: Job, expectedCommit: string | undefined, error = "INTERNAL", message?: string) {
  assert.throws(() => buildResult(result), (e) => {
    assert.ok(e instanceof Failed);
    assert.equal(e.body.error, error);
    assert.equal(e.body.commit, expectedCommit);
    if (message) assert.equal(e.body.message, message);
    assert.ok(!("wasmBase64" in e.body));
    return true;
  });
}

describe("buildResult", () => {
  it("reads a module split across pipe chunks through the full 8 MiB limit", async () => {
    const encoded = Buffer.alloc(8 * 1024 * 1024).toString("base64");
    const sha = "b".repeat(64);
    const child = spawn("cat", [], { detached: true });
    const result = await superviseJob(child, {
      input: `{"commit": "${sha}"}\n{"wasmBase64": "${encoded}"}\n`,
    });
    const build = buildResult({ ...result, cleanup: { released: true } });
    assert.equal(build.commit, sha);
    assert.ok(build.wasmBase64 === encoded);
  });

  it("accepts JSON whitespace and checks the parsed fields and types", () => {
    const build = buildResult(job(`{ "commit" : "${commit}" }\n{ "wasmBase64" : "${wasmBase64}" }\n`));
    assert.equal(build.commit, commit);
    assert.equal(build.wasmBase64, wasmBase64);
    rejects(job(`{"commit":"${commit}","extra":true}\n` + success), undefined);
    rejects(job(pin + `{"wasmBase64":"${wasmBase64}","extra":true}\n`), commit);
    rejects(job(pin + '{"wasmBase64":1234}\n'), commit);
    rejects(job(pin + '{"wasmBase64":""}\n'), commit);
  });

  it("keeps logs bounded and never takes a pin, module or error from stderr", () => {
    const stderr = "x".repeat(LIMITS.log * 2) + failure;
    const build = buildResult(job(pin + success, { stderr, stderrTruncated: true }));
    assert.equal(build.wasmBase64, wasmBase64);
    assert.ok(build.log.length < stderr.length && build.log.includes(failure));
    rejects(job("", { stderr: pin + success }), undefined);
  });

  // Excerpts from the real smoke builds, with unrelated Cargo dependency records omitted.
  function fixture(name: string) {
    return readFileSync(`${import.meta.dirname}/fixtures/cargo/${name}.stderr`, "utf8");
  }

  it("keeps plain text around malformed or oversized Cargo records", () => {
    const stderr = 'before\n{"partial"\n{' + "x".repeat(LIMITS.log) + "\nafter";
    const built = buildResult(job(pin + success, { stderr }));
    assert.deepEqual(built.diagnostics, []);
    assert.equal(built.log, 'before\n{"partial"\n[… oversized Cargo record]\nafter');
  });

  it("keeps a warning split across stderr chunks and returns the verified module", async () => {
    const warning = fixture("warning");
    const split = warning.indexOf("unused import");
    assert.ok(split > 0);
    // Queue the first half of the JSON line before sending the rest through the same pipe.
    const child = spawn("sh", ["-c", 'cat >&2; printf "%s" "$1"', "replay", pin + success], { detached: true });
    child.stdin.write(warning.slice(0, split));
    await once(child.stderr, "readable");
    let chunks = 0;
    child.stderr.on("data", () => chunks++);
    const result = await superviseJob(child, { input: warning.slice(split) });
    assert.ok(chunks >= 2);
    const built = buildResult({ ...result, cleanup: { released: true } });
    assert.equal(built.wasmBase64, wasmBase64);
    assert.deepEqual(built.diagnostics, [{
      severity: "warning", message: "unused import: `core::mem`", code: "unused_imports",
      file: "sequences/commissioning/src/bin/startup.rs", line: 7, column: 5,
    }]);
    assert.match(built.log, /Running `cargo build/);
    assert.match(built.log, /warning: unused import/);
    assert.match(built.log, /The module fits/);
    assert.doesNotMatch(built.log, /compiler-message|build-finished/);
  });

  it("keeps compiler and verifier errors readable, even when Cargo reported success", () => {
    for (const [name, error, expected] of [
      ["error", "BUILD_FAILED", /error: intentional smoke failure/],
      ["verify", "VERIFY_FAILED", /guestMemorySize needs .*configured for 1/],
    ] as const) {
      const stdout = pin + JSON.stringify({ error, message: "failed" }) + "\n";
      assert.throws(() => buildResult(job(stdout, { code: 1, stderr: fixture(name) })), (e) => {
        assert.ok(e instanceof Failed);
        assert.equal(e.body.error, error);
        assert.match(e.body.log!, expected);
        assert.deepEqual(e.body.diagnostics, name === "verify" ? [] : [{
          severity: "error", message: "intentional smoke failure", file: "src/bin/broken.rs", line: 16, column: 1,
        }]);
        assert.doesNotMatch(e.body.log!, /compiler-message|build-finished/);
        return true;
      });
    }
  });

  it("resolves the primary span (region of code causing the message) against the emitting package and hides scratch paths", () => {
    const source = "/scratch/20001/source/";
    const manifest_path = source + "dictionary/Cargo.toml";
    const record = (file_name: string) => JSON.stringify({
      reason: "compiler-message", manifest_path,
      message: { level: "note", message: `see ${source}dictionary/src/lib.rs`, spans: [
        { is_primary: false, file_name: "other.rs", line_start: 1, column_start: 2 },
        { is_primary: true, file_name, line_start: 3, column_start: 4 },
      ] },
    });
    const stderr = [record("src/lib.rs"), record(source + "dictionary/src/lib.rs"), record("../outside.rs"),
      record("/scratch/20001/target/generated.rs"), "failed in /scratch/20001/tmp"].join("\n");
    const built = buildResult(job(pin + success, { stderr }));
    const note = { severity: "info", message: "see dictionary/src/lib.rs" };
    const located = { ...note, file: "dictionary/src/lib.rs", line: 3, column: 4 };
    assert.deepEqual(built.diagnostics, [located, located, note, note]);
    assert.doesNotMatch(built.log, /\/scratch\//);
    assert.match(built.log, /failed in/);
  });

  it("keeps spanless messages and continues logging after the diagnostics limit", () => {
    const message = (level: string, text: string) => JSON.stringify({
      reason: "compiler-message", message: { level, message: text, spans: [] },
    }) + "\n";
    const stderr = message("help", "check the manifest") +
      message("warning", "x".repeat(LIMITS.message + 1)).repeat(LIMITS.diagnostics) +
      message("note", "still in the log");
    const built = buildResult(job(pin + success, { stderr }));
    assert.deepEqual(built.diagnostics[0], { severity: "hint", message: "check the manifest" });
    assert.equal(built.diagnostics.length, LIMITS.diagnostics);
    assert.equal(built.diagnostics[1].message.length, LIMITS.message);
    assert.match(built.log, /still in the log/);
  });

  it("passes through worker errors before and after pinning", () => {
    rejects(job('{"error":"NO_COMMIT","message":"empty repo"}\n', { code: 1 }), undefined, "NO_COMMIT");
    rejects(job(pin + failure, { code: 1 }), commit, "BUILD_FAILED");
    rejects(job(pin + failure.replace("BUILD_FAILED", "BUSY"), { code: 1 }), commit);
    rejects(job(pin + failure + success, { code: 1 }), commit);
    rejects(job(pin + failure.replace("compile error", "x".repeat(8192)), { code: 1 }), commit);
  });

  it("requires one full pin first and exactly one complete result after it", () => {
    for (const first of ["", success, pin.replace(commit, commit.toUpperCase()), pin.replace(commit, "abc"), "noise\n"]) {
      rejects(job(first + success), undefined);
    }
    for (const rest of ["", pin + success, success + success, success.trimEnd(), success + "\n", "oops\n"]) {
      rejects(job(pin + rest), commit);
    }
    rejects(job(success + pin), undefined);
    rejects(job(pin + pin.replace(commit, "c".repeat(40)) + success), commit);
  });

  it("explains invalid results without quoting worker output", () => {
    rejects(job(pin.replace(commit, "bad-hash") + success), undefined, "INTERNAL", "worker returned an invalid commit hash");
    rejects(job(pin + "private output\n"), commit, "INTERNAL", "worker returned malformed JSON");
    rejects(job(pin + success.trimEnd()), commit, "INTERNAL", "incomplete worker result");
    rejects(job(pin + pin), commit, "INTERNAL", "worker returned a second commit");
    rejects(job(pin + success, { code: 1 }), commit, "INTERNAL", "worker exited with code 1 after reporting success");
    rejects(job(pin + failure), commit, "INTERNAL", "worker reported an error but exited with code 0");
  });

  it("rejects malformed base64 and checks both sizes even when padding hides an extra byte", () => {
    for (const value of [wasmBase64 + "!", wasmBase64.slice(0, -1), "AB=="]) {
      rejects(job(pin + JSON.stringify({ wasmBase64: value }) + "\n"), commit, "INTERNAL", "worker returned invalid base64");
    }
    for (const [extra, message] of [
      [1, "decoded module exceeds 8388608 bytes"],
      [2, "encoded module exceeds the base64 size limit"],
    ] as const) {
      const encoded = Buffer.alloc(8 * 1024 * 1024 + extra).toString("base64");
      rejects(job(pin + JSON.stringify({ wasmBase64: encoded }) + "\n"), commit, "INTERNAL", message);
    }
  });

  it("discards a complete module on failed exit, interruption or failed cleanup", () => {
    const failures: Partial<Job>[] = [
      { code: 1 }, { code: null, signal: "SIGTERM" }, { stopped: "aborted" },
      { stopped: "stdout over limit" }, { stopped: "pipes held open" },
      { cleanup: { released: false, reason: "directory left behind" } },
    ];
    for (const result of failures) rejects(job(pin + success, result), commit);
  });
});
