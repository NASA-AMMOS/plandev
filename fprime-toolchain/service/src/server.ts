import express from "express";
import { Busy } from "./lease.ts";
import { errorBody, type ErrorBody, Failed, InvalidRequest } from "./payloads.ts";
import { WorkspaceNotFound } from "./workspace.ts";

/**
 * A JSON route's work. `signal` aborts when the deadline passes or the client disconnects; the handler
 * passes it on to whatever it starts (the subprocess runner, 2.11a). Throw `InvalidRequest` for a bad body.
 */
export type JsonHandler = (body: unknown, signal: AbortSignal, progress: RequestProgress) => Promise<object>;
type RequestProgress = { getCommit?: () => string | undefined };

export type AppOptions = {
  /**
   * Mounted at POST /init and POST /build once given. No caller authentication: under D14 any process on the
   * toolchain network, a running job included, may request work (accepted for the alpha, 2.21).
   */
  init?: JsonHandler;
  build?: JsonHandler;
  /** Overrides for tests. */
  maxBodyBytes?: number;
  deadlineMs?: number;
};

// Init carries the parcel dictionary as a JSON string. MathDeployment's is 244 KB; a mission's is likely
// several MB, and escaping its quotes in the request grows it by about a fifth. Express's default is 100 KB.
const MAX_BODY_BYTES = 32 * 1024 * 1024;
// A cold Build compiles the whole dependency graph; revisit with 2.12's measurements.
const DEADLINE_MS = 15 * 60 * 1000;

/** The internal toolchain service. */
export function createApp(options: AppOptions = {}): express.Express {
  const { init, build, maxBodyBytes = MAX_BODY_BYTES, deadlineMs = DEADLINE_MS } = options;
  // Only application/json bodies are read; anything else leaves the body undefined, which the payload
  // parsers reject. No compressed bodies, so the limit counts what is parsed.
  const readJson = express.json({ limit: maxBodyBytes, inflate: false });
  const jsonRoute = (handler: JsonHandler) => [
    deadline(deadlineMs),
    readJson,
    async (req: express.Request, res: express.Response) => {
      const signal: AbortSignal = res.locals.signal;
      if (signal.aborted) return;
      const body = await handler(req.body, signal, res.locals.progress);
      if (!signal.aborted && !res.headersSent) res.json(body);
    },
  ];

  const app = express();
  app.disable("x-powered-by");
  app.get("/health", (_req, res) => {
    res.json({ status: "ok" });
  });
  if (init) app.post("/init", jsonRoute(init));
  if (build) app.post("/build", jsonRoute(build));
  app.use((_req, res) => {
    res.status(404).json(errorBody("NOT_FOUND", "no such route"));
  });
  app.use(((err, _req, res, _next) => {
    // Timed out, or the client is gone: the response is already settled.
    if (res.headersSent || res.destroyed) return;
    const [status, body] = toErrorResponse(err);
    res.status(status).json(body);
  }) satisfies express.ErrorRequestHandler);
  return app;
}

/** Starts the request's clock and gives the handler an abort signal for it. */
function deadline(ms: number): express.RequestHandler {
  return (_req, res, next) => {
    const controller = new AbortController();
    // Node's request has no abort signal, and Express passes nothing between the steps of a route except
    // req and res. res.locals is Express's per-request slot for that, so the handler reads it from there.
    res.locals.signal = controller.signal;
    const progress: RequestProgress = {};
    res.locals.progress = progress;
    const timer = setTimeout(() => {
      if (res.writableFinished || res.destroyed) return;
      controller.abort(new Error("request deadline passed"));
      // The response has started (e.g. a large body still draining to a slow client): a 504 now would throw
      // ERR_HTTP_HEADERS_SENT from this timer and take down the process. Cut the connection instead.
      if (res.headersSent) {
        res.destroy();
        return;
      }
      // Close the connection too, so a client still uploading stops.
      const commit = progress.getCommit?.();
      res.status(504).set("Connection", "close").json(errorBody("TIMEOUT", `no response within ${ms} ms`, { commit }));
    }, ms);
    // The response closing before it finished means the client went away. (The request's own "close"
    // fires as soon as its body is read, so it cannot tell.)
    res.on("close", () => {
      clearTimeout(timer);
      if (!res.writableFinished) controller.abort(new Error("client disconnected"));
    });
    next();
  };
}

/**
 * Never logs or echoes a body: a JSON parse error's message quotes the body and body-parser attaches all
 * of it, so the dictionary text or a file would leak. Handlers keep values out of their messages (2.5).
 */
function toErrorResponse(err: unknown): [number, ErrorBody] {
  if (err instanceof Failed) return [err.status, err.body];
  if (err instanceof InvalidRequest) return [400, errorBody("INVALID_REQUEST", err.message)];
  if (err instanceof WorkspaceNotFound) return [404, errorBody("WORKSPACE_NOT_FOUND", "workspace not found")];
  if (err instanceof Busy) return [503, errorBody("BUSY", err.message)];
  const e = err as { type?: unknown; status?: unknown };
  // body-parser's 4xx errors. On an oversized body it reads the rest off and discards it first.
  // ponytail: an endless chunked upload holds the connection until the deadline; close at the limit if that matters.
  if (typeof e.status === "number" && e.status >= 400 && e.status < 500) {
    const message = e.type === "entity.too.large" ? "body exceeds the size limit" : "body is not readable JSON";
    return [e.status, errorBody("INVALID_REQUEST", message)];
  }
  console.error("internal error:", err);
  return [500, errorBody("INTERNAL", "internal error")];
}

/** Parses a TCP port, defaulting when unset. Throws on anything but an integer in 1–65535. */
export function parsePort(value: string | undefined, fallback: number): number {
  if (value === undefined || value === "") return fallback;
  const port = Number(value);
  if (!/^\d+$/.test(value) || port < 1 || port > 65535) {
    throw new Error(`invalid port: ${JSON.stringify(value)}`);
  }
  return port;
}
