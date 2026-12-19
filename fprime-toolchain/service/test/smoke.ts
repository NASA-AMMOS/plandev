// Run explicitly with fprime-toolchain/smoke-test. job.test.ts checks worker and child
// privileges. cleanup.test.ts covers cancellation, peer isolation and uid reuse.
import assert from "node:assert/strict";
import { spawnSync } from "node:child_process";
import { existsSync, readFileSync, readdirSync, statfsSync } from "node:fs";
import { it } from "node:test";
import { runInitJob } from "../src/init.ts";
import { runJob } from "../src/job.ts";
import { LeasePool } from "../src/lease.ts";
import type { InitSuccess } from "../src/payloads.ts";

const script = `${import.meta.dirname}/fixtures/build.py`;
const memoryFile = existsSync("/sys/fs/cgroup/memory.current")
  ? "/sys/fs/cgroup/memory.current"
  : "/sys/fs/cgroup/memory/memory.usage_in_bytes";

it("refuses to run Git as the Compose root supervisor", () => {
  assert.equal(process.getuid?.(), 0);
  const result = spawnSync("/usr/bin/python3", ["-I", "-S", "/opt/fprime/launcher.py", "--", "/usr/bin/git", "--version"]);
  assert.equal(result.status, 125);
  assert.match(result.stderr.toString(), /refusing to run as root/);
  assert.equal(result.stdout.length, 0);
});

function initRequest() {
  const dictionaryText = readFileSync("/MathDeploymentTopologyDictionary.json", "utf8") + "\r\n";
  return { crateName: "flight-ops", sequenceName: "power", profile: "restrict", dictionaryText };
}

it("generates a shared dictionary and a root sequence package, cleaning up even on failure", async () => {
  const pool = await LeasePool.open({ parent: "/scratch", first: 20000, count: 1 });
  const request = initRequest();
  const signal = AbortSignal.timeout(60_000);
  const bad = await runInitJob(pool, { ...request, dictionaryText: "invalid" }, signal);
  assert.equal(bad.code, 1);
  assert.equal(bad.stdout.length, 0);
  assert.deepEqual(bad.cleanup, { released: true });

  const good = await runInitJob(pool, request, signal);
  assert.equal(good.code, 0, good.stderr);
  assert.deepEqual(good.cleanup, { released: true });
  const { files }: InitSuccess = JSON.parse(good.stdout.toString());
  const contents = new Map(files.map(({ path, content }) => [path, content]));
  assert.equal(contents.get("dictionary/commands.json"), request.dictionaryText);
  assert.match(contents.get("Cargo.toml")!, /\[package\]\s+name = "flight-ops"/);
  assert.match(contents.get("Cargo.toml")!, /\[workspace\]/);
  assert.ok(!contents.has("build.rs"));
  assert.match(contents.get("src/bin/power.rs")!, /use mission::\*;\s+#\[fprime_main\(restrict\)\]/);
  for (const name of [
    "Cargo.lock", ".cargo/wasm-link", ".vscode/settings.json", "profile_restrict.toml", "sequencer.toml",
    "tests/power.rs", "dictionary/build.rs", "dictionary/src/lib.rs",
  ]) {
    assert.ok(contents.has(name), name);
  }
  assert.deepEqual(readdirSync("/scratch"), []);
});

it("builds the returned MathDeployment workspace offline, then runs good and failing builds together", async (t) => {
  const pool = await LeasePool.open({ parent: "/scratch", first: 20000, count: 2 });
  const init = await runInitJob(pool, initRequest(), AbortSignal.timeout(60_000));
  assert.equal(init.code, 0, init.stderr);
  assert.deepEqual(init.cleanup, { released: true });
  // Init's lease is gone. Each build gets only the files the Action would receive.
  const input = init.stdout;

  async function builds(...modes: ("good" | "break")[]) {
    // Sample the whole container, including compiler children and tmpfs. Short peaks may be missed.
    const start = performance.now();
    let memory = 0, processes = 0, scratch = 0, leases = 0;
    const timer = setInterval(() => {
      memory = Math.max(memory, Number(readFileSync(memoryFile, "utf8")));
      leases = Math.max(leases, readdirSync("/scratch").length);
      processes = Math.max(processes, readdirSync("/proc").filter((name) => /^\d+$/.test(name)).length);
      const { blocks, bfree, bsize } = statfsSync("/scratch");
      scratch = Math.max(scratch, (blocks - bfree) * bsize);
    }, 100);
    try {
      const signal = AbortSignal.timeout(300_000);
      const results = await Promise.all(modes.map((mode) => runJob(pool, "build", [mode], { script, signal, input })));
      for (const [i, result] of results.entries()) {
        const log = result.stdout.toString() + result.stderr;
        assert.deepEqual(result.cleanup, { released: true });
        assert.equal(result.stopped, null, log);
        assert.equal(result.code, modes[i] === "good" ? 0 : 1, log);
        if (modes[i] === "break") {
          assert.match(result.stderr, /error: intentional smoke failure/, log);
          assert.match(result.stdout.toString(), /last good module preserved/, log);
        }
      }
      assert.equal(leases, modes.length, "expected a separate live scratch directory per build");
      assert.deepEqual(readdirSync("/scratch"), []);
    } finally {
      clearInterval(timer);
      const seconds = ((performance.now() - start) / 1000).toFixed(1);
      const mib = (bytes: number) => Math.ceil(bytes / 2 ** 20);
      t.diagnostic(`${modes.join(" + ")} in ${seconds}s, sampled peaks: ` +
        `${mib(memory)} MiB memory, ${processes} processes, ${mib(scratch)} MiB scratch`);
    }
  }

  await builds("good");
  await builds("good", "break");
});
