import { type JobResult, OUTPUT_LIMITS, runJob } from "./job.ts";
import type { LeasePool } from "./lease.ts";
import { errorBody, Failed, type InitSuccess, parseInitRequest, RESERVED } from "./payloads.ts";

/** Init's own deadline, well inside the route's 15 minutes so cleanup and the response still fit. */
export const INIT_TIMEOUT_MS = 2 * 60 * 1000;
// fprime-project-init's own limits: 64 files and 34 MiB of JSON.
const MAX_FILES = 64;
const INIT_STDOUT_LIMIT = 34 * 1024 * 1024;
// The same names fprime-project-init allows, checked again here: Node trusts nothing the job prints.
const SEGMENT = /^(?:[A-Za-z0-9_-]+(?:\.[A-Za-z0-9_-]+)*|\.cargo|\.vscode)$/;

/** Generate in a fresh lease. The dictionary goes over stdin exactly as received, never on argv. */
export function runInitJob(pool: LeasePool, body: unknown, signal: AbortSignal) {
  const { crateName, sequenceName, profile, dictionaryText } = parseInitRequest(body);
  const args = ["--name", crateName, "--sequence", sequenceName];
  if (profile) args.push("--profile", profile);

  // The 32 MiB request can come back in full, plus the generated files (fprime-project-init).
  return runJob(pool, "init", args, {
    input: dictionaryText,
    signal,
    limits: { ...OUTPUT_LIMITS, stdout: INIT_STDOUT_LIMIT },
  });
}

/** POST /init: the whole file list, or `Failed` with none of it. */
export async function initRoute(pool: LeasePool, body: unknown, signal: AbortSignal): Promise<InitSuccess> {
  const timeout = AbortSignal.timeout(INIT_TIMEOUT_MS);
  const result = await runInitJob(pool, body, AbortSignal.any([signal, timeout]));
  // The files are already out of the lease, so a quarantined id costs capacity, not this response.
  if (!result.cleanup.released) console.error(result.cleanup.reason);
  if (timeout.aborted && !signal.aborted) {
    throw new Failed(504, errorBody("TIMEOUT", `init did not finish within ${INIT_TIMEOUT_MS} ms`));
  }
  return initResult(result);
}

/** Checks the worker's stdout against the InitSuccess contract. Any doubt fails the whole response. */
export function initResult({ code, stopped, stdout, stderr }: JobResult): InitSuccess {
  if (code !== 0 || stopped) {
    // fprime-project-init's own last line is a fixed message; anything else (a tool's output) stays out.
    const last = stderr.trimEnd().split("\n").at(-1) ?? "";
    const message = last.startsWith("fprime-project-init: ") ? last : "could not generate the workspace";
    throw new Failed(422, errorBody("INIT_FAILED", message));
  }
  const invalid = () => new Failed(500, errorBody("INIT_FAILED", "generator returned an invalid file list"));
  let parsed: unknown;
  try {
    parsed = JSON.parse(stdout.toString("utf8"));
  } catch {
    throw invalid();
  }
  const files = (parsed as { files?: unknown })?.files;
  if (Object.keys(parsed ?? {}).join() !== "files" || !Array.isArray(files) || files.length > MAX_FILES) {
    throw invalid();
  }
  const seen = new Set<string>();
  for (const file of files) {
    if (typeof file !== "object" || file === null || Object.keys(file).sort().join() !== "content,path") throw invalid();
    const { path, content } = file as Record<string, unknown>;
    if (typeof path !== "string" || typeof content !== "string" || seen.has(path)) throw invalid();
    const segments = path.split("/");
    if (segments[0] === "target" || !segments.every((s) => SEGMENT.test(s) && !RESERVED.test(s.split(".")[0]))) {
      throw invalid();
    }
    seen.add(path);
  }
  return { files: files as InitSuccess["files"] };
}
