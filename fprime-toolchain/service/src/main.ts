import { createApp, parsePort } from "./server.ts";
import { requireReadOnlyWorkspaceMount } from "./workspace.ts";

const port = parsePort(process.env.PORT, 27191);
await requireReadOnlyWorkspaceMount();

const server = createApp().listen(port, () => console.log(`fprime-toolchain service listening on ${port}`));

for (const signal of ["SIGINT", "SIGTERM"] as const) {
  process.once(signal, () => {
    console.log(`${signal}: closing`);
    server.close((err) => process.exit(err ? 1 : 0));
    server.closeIdleConnections();
  });
}
