import { OUTPUT_LIMITS, runJob } from "./job.ts";
import type { LeasePool } from "./lease.ts";
import { parseInitRequest } from "./payloads.ts";

/** Generate in a fresh lease. The dictionary goes over stdin exactly as received, never on argv. */
export function runInitJob(pool: LeasePool, body: unknown, signal: AbortSignal) {
  const { crateName, sequenceName, profile, dictionaryText } = parseInitRequest(body);
  const args = ["--name", crateName, "--sequence", sequenceName];
  if (profile) args.push("--profile", profile);

  // The 32 MiB request can come back in full, plus the generated files (fprime-project-init).
  return runJob(pool, "init", args, {
    input: dictionaryText,
    signal,
    limits: { ...OUTPUT_LIMITS, stdout: 34 * 1024 * 1024 },
  });
}
