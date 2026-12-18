import assert from "assert";
import { join } from "node:path";
import { mock, test } from "node:test";

// Checks that the TLS settings reach both node-postgres pools: the shared action-server pool (db.ts)
// and the per-action worker pool (threads/worker.ts). pg is mocked, so no database is needed.
// Settings are read when the modules load, so the environment is set before importing them.
process.env.PLANDEV_DB_SSL_MODE = "verify-full";
process.env.PLANDEV_DB_SSL_ROOT_CERT = join(import.meta.dirname, "fixtures", "db-ssl", "ca.pem");

const poolOptions: Record<string, unknown>[] = [];

class FakePool {
  constructor(options: Record<string, unknown>) {
    poolOptions.push(options);
  }
  on() {}
  async connect() {
    return { query: async () => ({ rows: [] }), release: () => {} };
  }
  async end() {}
}

mock.module("pg", { defaultExport: { Pool: FakePool } });
mock.module("../src/utils/codeRunner", {
  namedExports: { jsExecute: async () => ({ results: null, console: [], errors: null }) },
});

const { ActionsDbManager } = await import("../src/db.ts");
const { runAction } = await import("../src/threads/worker.ts");

test("action-server pool receives the TLS settings", () => {
  ActionsDbManager.getDb();
  const ssl = poolOptions.at(-1)?.ssl as { ca: string[]; rejectUnauthorized: boolean };
  assert.ok(ssl, "ssl option missing from the action-server pool");
  assert.strictEqual(ssl.rejectUnauthorized, true);
  assert.strictEqual(ssl.ca.length, 1);
});

test("action worker pool receives the TLS settings", async () => {
  const before = poolOptions.length;
  await runAction({ actionJS: "", action_run_id: "1", parameters: {}, settings: {}, workspaceId: 1, message_port: null });
  assert.strictEqual(poolOptions.length, before + 1, "worker did not create its own pool");
  const ssl = poolOptions.at(-1)?.ssl as { ca: string[]; rejectUnauthorized: boolean };
  assert.ok(ssl, "ssl option missing from the worker pool");
  assert.strictEqual(ssl.rejectUnauthorized, true);
  assert.strictEqual(ssl.ca.length, 1);
});
