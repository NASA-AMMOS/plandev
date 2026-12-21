/**
 * The JSON contract between the trusted Init and Build Actions and this service.
 *
 * Requests carry only what the toolchain needs. Never a user token, role, workspace id, uid, command or
 * host path: the Action keeps credentials and the destination, and the supervisor picks the uid.
 * Validation here is syntax only; the filesystem checks are 2.14 (workspace) and 2.15 (project paths).
 */

export type InitRequest = {
  /** Name of the root sequence package. The shared dictionary crate is always mission. */
  crateName: string;
  sequenceName: string;
  profile?: string;
  /** The parcel's command dictionary, the exact text the Action read; staged as dictionary/commands.json. */
  dictionaryText: string;
};

export type BuildRequest = {
  /** The workspace's `disk_location`: one directory name under /ws. */
  workspaceLocation: string;
  /** The sequence source, relative to the workspace root. */
  sequencePath: string;
  /** Lowercase hex SHA-256 of the parcel dictionary the Action read, checked against the snapshot (2.18). */
  dictionaryHash: string;
};

/** Every file of a fresh project, relative to its root, as UTF-8 text. The Action writes them. */
export type InitSuccess = { files: { path: string; content: string }[] };

/**
 * The same severities as the UI's `LintSeverity` (plandev-ui `src/types/console.ts`, CodeMirror's lint
 * levels), so SeqDev shows these without another mapping. 2.25 maps rustc's levels onto them:
 * error → error, warning → warning, note → info, help → hint.
 */
export type DiagnosticSeverity = "error" | "warning" | "info" | "hint";

export type Diagnostic = {
  severity: DiagnosticSeverity;
  message: string;
  code?: string;
  /** Primary span, workspace-relative with one-based line and column; absent for a spanless message. */
  file?: string;
  line?: number;
  column?: number;
};

export type BuildSuccess = {
  /** The full object id of the commit the snapshot was built from. */
  commit: string;
  /** The verified module. */
  wasmBase64: string;
  log: string;
  diagnostics: Diagnostic[];
};

/** Stable error codes. Clients branch on these, never on `message`. */
export const ERROR_CODES = [
  "NOT_FOUND", // unknown route
  "INVALID_REQUEST", // the body is unreadable, oversized (413) or breaks this contract
  "TIMEOUT", // the request deadline passed
  "BUSY", // 503: every job identity is in use; retry later
  // Reserved for the steps that return them: 2.14–2.18 (workspace and snapshot), 2.20–2.26.
  "WORKSPACE_NOT_FOUND",
  "SEQUENCE_NOT_FOUND", // missing or invalid sequence path in the snapshot
  "SEQUENCE_TARGET_MISMATCH", // the file exists, but Cargo does not map the expected binary to it
  "NO_COMMIT",
  "SNAPSHOT_REJECTED", // the pinned commit has a link or special file, or passes the size or entry limit
  "DICTIONARY_MISMATCH", // missing or stale: run Sync Dictionary
  "INIT_FAILED",
  "BUILD_FAILED", // compile errors, see diagnostics
  "VERIFY_FAILED",
  "INTERNAL",
] as const;
export type ErrorCode = (typeof ERROR_CODES)[number];

/**
 * A failed response. It has no field for files or wasm, so a failure can never carry anything publishable.
 * `commit` is set once a build has pinned one.
 */
export type ErrorBody = {
  error: ErrorCode;
  message: string;
  commit?: string;
  diagnostics?: Diagnostic[];
  log?: string;
};

export const LIMITS = { message: 1024, log: 64 * 1024, diagnostics: 200 };

/** The last `max` characters, marked as cut: the end of a log is where the failure is. */
export function tail(text: string, max: number): string {
  return text.length <= max ? text : `[… ${text.length - max} characters cut]\n${text.slice(-max)}`;
}

export function boundDiagnostics(diagnostics: Diagnostic[]): Diagnostic[] {
  return diagnostics
    .slice(0, LIMITS.diagnostics)
    .map((d) => ({ ...d, message: d.message.slice(0, LIMITS.message) }));
}

export function errorBody(
  error: ErrorCode,
  message: string,
  extra: Pick<ErrorBody, "commit" | "diagnostics" | "log"> = {},
): ErrorBody {
  const body: ErrorBody = { error, message: message.slice(0, LIMITS.message) };
  if (extra.commit !== undefined) body.commit = extra.commit;
  if (extra.diagnostics !== undefined) body.diagnostics = boundDiagnostics(extra.diagnostics);
  if (extra.log !== undefined) body.log = tail(extra.log, LIMITS.log);
  return body;
}

/** A request that breaks the contract. The message names fields only, never their values. */
export class InvalidRequest extends Error {}

/** A job that ran and failed: the route answers `status` with exactly `body`. */
export class Failed extends Error {
  readonly status: number;
  readonly body: ErrorBody;
  constructor(status: number, body: ErrorBody) {
    super(body.message);
    this.status = status;
    this.body = body;
  }
}

// Cargo package and bin names; also the starter's file name, src/bin/<sequenceName>.rs.
const NAME = /^[A-Za-z][A-Za-z0-9_-]{0,63}$/;
// The image pins these three upstream profiles. Both names also become workspace path segments.
const PROFILE = /^(restrict|recommended|reference)$/;
export const RESERVED = /^(con|prn|aux|nul|com[1-9]|lpt[1-9])$/i;
const SHA256 = /^[0-9a-f]{64}$/;

export function parseInitRequest(body: unknown): InitRequest {
  const fields = requireObjectWithFields(body, ["crateName", "sequenceName", "dictionaryText"], ["profile"]);
  const request: InitRequest = {
    crateName: requireStringMatching(fields, "crateName", NAME),
    sequenceName: requireStringMatching(fields, "sequenceName", NAME),
    dictionaryText: requireNonemptyString(fields, "dictionaryText"),
  };
  if (request.crateName === "mission" || RESERVED.test(request.crateName)) throw new InvalidRequest("crateName is reserved");
  if (RESERVED.test(request.sequenceName)) throw new InvalidRequest("sequenceName is reserved");
  if (!request.dictionaryText.isWellFormed()) throw new InvalidRequest("dictionaryText must be valid Unicode");
  if (Object.hasOwn(fields, "profile")) request.profile = requireStringMatching(fields, "profile", PROFILE);
  return request;
}

export function parseBuildRequest(body: unknown): BuildRequest {
  const fields = requireObjectWithFields(body, ["workspaceLocation", "sequencePath", "dictionaryHash"], []);
  const workspaceLocation = requireNonemptyString(fields, "workspaceLocation");
  if (/[/\\\0]/.test(workspaceLocation) || workspaceLocation === "." || workspaceLocation === "..") {
    throw new InvalidRequest("workspaceLocation must be one directory name");
  }
  const sequencePath = requireNonemptyString(fields, "sequencePath");
  if (sequencePath.startsWith("/") || sequencePath.includes("\0")) {
    throw new InvalidRequest("sequencePath must be relative to the workspace");
  }
  return { workspaceLocation, sequencePath, dictionaryHash: requireStringMatching(fields, "dictionaryHash", SHA256) };
}

/** A plain JSON object with every required field and nothing beyond the optional ones. */
function requireObjectWithFields(body: unknown, required: string[], optional: string[]): Record<string, unknown> {
  if (typeof body !== "object" || body === null || Array.isArray(body)) {
    throw new InvalidRequest("body must be a JSON object");
  }
  const fields = body as Record<string, unknown>;
  // Own keys, so a JSON "__proto__" key is caught here too.
  const unexpected = Object.keys(fields).filter((key) => !required.includes(key) && !optional.includes(key));
  if (unexpected.length) {
    throw new InvalidRequest(`unexpected field ${JSON.stringify(unexpected[0]).slice(0, 64)}`);
  }
  const missing = required.find((key) => !Object.hasOwn(fields, key));
  if (missing) throw new InvalidRequest(`missing field ${missing}`);
  return fields;
}

function requireNonemptyString(fields: Record<string, unknown>, key: string): string {
  const value = fields[key];
  if (typeof value !== "string" || value === "") throw new InvalidRequest(`${key} must be a nonempty string`);
  return value;
}

function requireStringMatching(fields: Record<string, unknown>, key: string, pattern: RegExp): string {
  const value = requireNonemptyString(fields, key);
  if (!pattern.test(value)) throw new InvalidRequest(`${key} must match ${pattern}`);
  return value;
}
