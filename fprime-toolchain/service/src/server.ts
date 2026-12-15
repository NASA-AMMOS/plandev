import express from "express";
import { errorBody } from "./payloads.ts";

/** The internal toolchain service. Routes are added here as the Init and Build steps land. */
export function createApp(): express.Express {
  const app = express();
  app.disable("x-powered-by");
  app.get("/health", (_req, res) => {
    res.json({ status: "ok" });
  });
  app.use((_req, res) => {
    res.status(404).json(errorBody("NOT_FOUND", "no such route"));
  });
  return app;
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
