import type { JobResult } from "./job.ts";
import type { Cleanup } from "./lease.ts";
import { type BuildSuccess, type ErrorCode, errorBody, Failed, LIMITS, tail } from "./payloads.ts";

// Match fprime-project-build. Both records together fit superviseJob's 16 MiB stdout limit.
const WASM_BYTES = 8 * 1024 * 1024;
const BASE64_BYTES = 4 * Math.ceil(WASM_BYTES / 3);
const PIN_LINE_BYTES = 128;
const ERROR_LINE_BYTES = 8 * 1024;

const BEFORE_PIN = ["NO_COMMIT", "INTERNAL"] as const;
const AFTER_PIN = [
  "SNAPSHOT_REJECTED", "SEQUENCE_NOT_FOUND", "SEQUENCE_TARGET_MISMATCH", "DICTIONARY_MISMATCH",
  "BUILD_FAILED", "VERIFY_FAILED", "INTERNAL",
] as const;

type Invalid = (message: string) => Failed;

/** Never forward a JSON parser error: it can quote the worker's output. */
function readRecord(line: Buffer, maxBytes: number, invalid: Invalid): Record<string, unknown> {
  if (line.length > maxBytes) throw invalid(`worker record exceeds ${maxBytes} bytes`);
  let record: unknown;
  try {
    record = JSON.parse(new TextDecoder("utf-8", { fatal: true }).decode(line));
  } catch {
    throw invalid("worker returned malformed JSON");
  }
  if (!record || typeof record !== "object" || Array.isArray(record)) throw invalid("expected a JSON object from worker");
  return record as Record<string, unknown>;
}

function readModule(encoded: unknown, invalid: Invalid): string {
  if (typeof encoded !== "string" || !encoded) throw invalid("expected a nonempty wasmBase64 string");
  if (encoded.length > BASE64_BYTES) throw invalid("encoded module exceeds the base64 size limit");
  // Node's decoder silently skips invalid characters and accepts missing padding.
  const bytes = Buffer.from(encoded, "base64");
  if (bytes.length > WASM_BYTES) throw invalid(`decoded module exceeds ${WASM_BYTES} bytes`);
  if (bytes.toString("base64") !== encoded) throw invalid("worker returned invalid base64");
  return encoded;
}

function readError(record: Record<string, unknown>, allowed: readonly ErrorCode[], invalid: Invalid) {
  if (Object.hasOwn(record, "commit")) throw invalid("worker returned a second commit");
  if (Object.keys(record).length !== 2 || !Object.hasOwn(record, "error") || !Object.hasOwn(record, "message")) {
    throw invalid("expected a module or an error and message from worker");
  }
  const code = allowed.find((value) => value === record.error);
  if (!code) throw invalid("unexpected worker error code");
  const { message } = record;
  if (typeof message !== "string" || !message.trim()) throw invalid("expected a nonempty worker error message");
  return { code, message };
}

/** D13: runJob has joined the stdout chunks and finished cleanup. Keep the first complete pin
 * even when the worker was stopped or the rest of stdout is unusable. Only stderr supplies logs. */
export function buildResult(job: JobResult & { cleanup: Cleanup }): BuildSuccess {
  const { stdout, code, signal, stopped, cleanup } = job;
  const log = job.stderrTruncated ? job.stderr + "\n[… log truncated]" : job.stderr;
  let commit: string | undefined;
  const invalid = (message: string) => new Failed(500, errorBody("INTERNAL", message, { commit, log }));

  // A failure before pinning is a single error record. All other responses start with a pin.
  const end = stdout.indexOf("\n");
  const single = end === stdout.length - 1;
  const firstLimit = single ? ERROR_LINE_BYTES : PIN_LINE_BYTES;
  const first = end < 0 ? undefined : readRecord(stdout.subarray(0, end), firstLimit, invalid);
  if (first && Object.hasOwn(first, "commit")) {
    if (end > PIN_LINE_BYTES || Object.keys(first).length !== 1) throw invalid("invalid worker commit record");
    if (typeof first.commit !== "string" || !/^(?:[a-f0-9]{40}|[a-f0-9]{64})$/.test(first.commit)) {
      throw invalid("worker returned an invalid commit hash");
    }
    commit = first.commit;
  }

  if (!cleanup.released) throw invalid("build cleanup failed");
  if (stopped) throw invalid(`build stopped: ${stopped}`);
  if (signal) throw invalid(`worker terminated by ${signal}`);
  if (code === null) throw invalid("worker returned no exit status");
  if (!first) throw invalid(stdout.length ? "incomplete first worker record" : "worker returned no output");

  let result = first;
  if (commit) {
    if (single) throw invalid(`worker exited with code ${code} without a build result`);
    const last = stdout.indexOf("\n", end + 1);
    if (last < 0) throw invalid("incomplete worker result");
    if (last !== stdout.length - 1) throw invalid("extra output after worker result");
    const line = stdout.subarray(end + 1, last);
    if (code !== 0 && line.length > ERROR_LINE_BYTES) {
      throw invalid(`worker exited with code ${code} and its output exceeds the ${ERROR_LINE_BYTES}-byte error limit`);
    }
    // Allow room for the JSON wrapper and whitespace around the module.
    result = readRecord(line, BASE64_BYTES + 128, invalid);
  } else if (!single) {
    throw invalid("expected a commit before the worker result");
  }

  if (!Object.hasOwn(result, "wasmBase64")) {
    const failure = readError(result, commit ? AFTER_PIN : BEFORE_PIN, invalid);
    if (code !== 1) throw invalid(`worker reported an error but exited with code ${code}`);
    const status = failure.code === "INTERNAL" ? 500 : 422;
    throw new Failed(status, errorBody(failure.code, failure.message, { commit, log }));
  }
  if (!commit) throw invalid("worker reported success without a commit");
  if (code !== 0) throw invalid(`worker exited with code ${code} after reporting success`);
  if (Object.keys(result).length !== 1) throw invalid("unexpected fields in worker success record");
  const wasmBase64 = readModule(result.wasmBase64, invalid);
  return { commit, wasmBase64, log: tail(log, LIMITS.log), diagnostics: [] };
}
