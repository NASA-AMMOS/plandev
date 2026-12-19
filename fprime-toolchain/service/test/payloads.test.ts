import assert from "node:assert/strict";
import { describe, it } from "node:test";
import {
  type BuildSuccess,
  type ErrorBody,
  errorBody,
  InvalidRequest,
  LIMITS,
  parseBuildRequest,
  parseInitRequest,
} from "../src/payloads.ts";

const validInit = {
  crateName: "math_sequences",
  sequenceName: "startup",
  profile: "restrict",
  dictionaryText: '{"metadata":{}}',
};

const validBuild = {
  workspaceLocation: "My Workspace(1)",
  sequencePath: "math/src/bin/startup.rs",
  dictionaryHash: "a".repeat(64),
};

// Every field a client might try to slip in: identity, credentials, process control.
const forbidden = ["uid", "gid", "command", "argv", "username", "token", "role", "workspaceId", "__proto__"];

function rejects(parse: (body: unknown) => unknown, body: unknown, pattern: RegExp) {
  assert.throws(() => parse(body), (err) => err instanceof InvalidRequest && pattern.test(err.message), JSON.stringify(body));
}

describe("parseInitRequest", () => {
  it("accepts a valid request, with or without a profile", () => {
    assert.deepEqual(parseInitRequest(validInit), validInit);
    const { profile: _, ...withoutProfile } = validInit;
    assert.deepEqual(parseInitRequest(withoutProfile), withoutProfile);
  });

  it("rejects a body that is not an object", () => {
    for (const body of [null, [], "x", 1]) rejects(parseInitRequest, body, /JSON object/);
  });

  it("rejects unexpected fields", () => {
    for (const key of forbidden) rejects(parseInitRequest, JSON.parse(`{${JSON.stringify(key)}:1}`), /unexpected field/);
    rejects(parseInitRequest, { ...validInit, destination: "/ws/x" }, /unexpected field "destination"/);
  });

  it("rejects missing, empty and malformed fields", () => {
    rejects(parseInitRequest, { ...validInit, dictionaryText: undefined }, /dictionaryText must be/);
    const { crateName: _, ...noCrate } = validInit;
    rejects(parseInitRequest, noCrate, /missing field crateName/);
    for (const name of ["", "1abc", "a/b", "../x", "a b", "a".repeat(65)]) {
      rejects(parseInitRequest, { ...validInit, sequenceName: name }, /sequenceName must/);
    }
    rejects(parseInitRequest, { ...validInit, profile: "../profile_restrict" }, /profile must match/);
    rejects(parseInitRequest, { ...validInit, dictionaryText: {} }, /dictionaryText must be/);
  });

  it("reserves the shared crate name and rejects unavailable profiles and invalid workspace names", () => {
    for (const crateName of ["mission", "NUL"]) rejects(parseInitRequest, { ...validInit, crateName }, /crateName/);
    rejects(parseInitRequest, { ...validInit, sequenceName: "con" }, /sequenceName/);
    rejects(parseInitRequest, { ...validInit, profile: "unknown" }, /profile/);
    rejects(parseInitRequest, { ...validInit, dictionaryText: "\ud800" }, /dictionaryText/);
  });

  it("never echoes a field's value", () => {
    const secret = "s3cret-dictionary";
    assert.throws(() => parseInitRequest({ ...validInit, crateName: secret + "/" }), (err: Error) => !err.message.includes(secret));
  });
});

describe("parseBuildRequest", () => {
  it("accepts a valid request", () => {
    assert.deepEqual(parseBuildRequest(validBuild), validBuild);
  });

  it("rejects unexpected fields", () => {
    for (const key of forbidden) rejects(parseBuildRequest, { ...validBuild, [key]: 1 }, /unexpected field/);
    // A JSON "__proto__" key is an own property after JSON.parse.
    rejects(parseBuildRequest, JSON.parse(`{"__proto__":{},"workspaceLocation":"w"}`), /unexpected field/);
  });

  it("rejects host paths and anything but one directory name", () => {
    for (const location of ["", "/ws/a", "a/b", "..", ".", "a\\b", "a\0"]) {
      rejects(parseBuildRequest, { ...validBuild, workspaceLocation: location }, /workspaceLocation must/);
    }
    for (const path of ["", "/etc/passwd", "a\0b"]) {
      rejects(parseBuildRequest, { ...validBuild, sequencePath: path }, /sequencePath must/);
    }
  });

  it("requires a lowercase hex SHA-256", () => {
    for (const hash of ["A".repeat(64), "a".repeat(63), "g".repeat(64), 42]) {
      rejects(parseBuildRequest, { ...validBuild, dictionaryHash: hash }, /dictionaryHash must/);
    }
  });
});

describe("errorBody", () => {
  it("bounds the message, log and diagnostics", () => {
    const body = errorBody("BUILD_FAILED", "m".repeat(5000), {
      commit: "c".repeat(40),
      log: "start\n" + "x".repeat(LIMITS.log) + "\nerror at the end",
      diagnostics: Array.from({ length: 500 }, () => ({ severity: "error" as const, message: "d".repeat(5000) })),
    });
    assert.equal(body.message.length, LIMITS.message);
    assert.equal(body.commit, "c".repeat(40));
    assert.ok(body.log!.endsWith("error at the end") && !body.log!.includes("start"));
    assert.ok(body.log!.length < LIMITS.log + 100);
    assert.equal(body.diagnostics!.length, LIMITS.diagnostics);
    assert.equal(body.diagnostics![0].message.length, LIMITS.message);
  });

  it("omits what was not given", () => {
    assert.deepEqual(errorBody("INVALID_REQUEST", "bad"), { error: "INVALID_REQUEST", message: "bad" });
  });

  // Compile-time only: tsc (`npm run build`) fails if a `@ts-expect-error` line stops being an error. So
  // if someone adds `wasmBase64` or `files` to ErrorBody, letting a failed response carry something the
  // Action could publish, the build breaks here. The runtime assert just uses the variables.
  it("has no field for publishable output", () => {
    // @ts-expect-error a failure cannot carry wasm
    const withWasm: ErrorBody = { error: "BUILD_FAILED", message: "x", wasmBase64: "AA==" };
    // @ts-expect-error a failure cannot carry files
    const withFiles: ErrorBody = { error: "INIT_FAILED", message: "x", files: [] };
    // @ts-expect-error a success needs a commit
    const noCommit: BuildSuccess = { wasmBase64: "AA==", log: "", diagnostics: [] };
    assert.ok(withWasm && withFiles && noCommit);
  });
});
