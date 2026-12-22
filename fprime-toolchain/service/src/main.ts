import { buildRoute } from "./build.ts";
import { initRoute } from "./init.ts";
import { LeasePool } from "./lease.ts";
import { createApp, parsePort } from "./server.ts";
import { requireReadOnlyWorkspaceMount } from "./workspace.ts";

const port = parsePort(process.env.PORT, 27191);
await requireReadOnlyWorkspaceMount();
// One uid/gid per concurrent job. LeasePool.open rejects a non-integer or out-of-range pool.
const pool = await LeasePool.open({
  parent: "/scratch",
  first: Number(process.env.FPRIME_JOB_UID_FIRST || 20000),
  count: Number(process.env.FPRIME_JOB_SLOTS || 8),
});

const server = createApp({
  init: (body, signal) => initRoute(pool, body, signal),
  build: buildRoute(pool),
}).listen(port, () => console.log(`fprime-toolchain service listening on ${port}`));

for (const signal of ["SIGINT", "SIGTERM"] as const) {
  process.once(signal, () => {
    console.log(`${signal}: closing`);
    server.close((err) => process.exit(err ? 1 : 0));
    server.closeIdleConnections();
  });
}
