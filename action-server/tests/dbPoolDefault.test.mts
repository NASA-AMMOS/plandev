import assert from "assert";
import { mock, test } from "node:test";

// With PLANDEV_DB_SSL_MODE and PLANDEV_DB_SSL_ROOT_CERT unset, the pools must not get an `ssl` key at all.
// Passing `ssl: false` would override node-postgres' own default (which honours PGSSLMODE).
delete process.env.PLANDEV_DB_SSL_MODE;
delete process.env.PLANDEV_DB_SSL_ROOT_CERT;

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

test("pools omit the ssl option when the TLS variables are unset", async () => {
  ActionsDbManager.getDb();
  await runAction({ actionJS: "", action_run_id: "1", parameters: {}, settings: {}, workspaceId: 1, message_port: null });
  assert.strictEqual(poolOptions.length, 2);
  for (const options of poolOptions) {
    assert.ok(!("ssl" in options), "ssl key must be omitted when unset");
  }
});
