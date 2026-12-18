// Run explicitly with fprime-toolchain/smoke-test. job.test.ts checks worker and child
// privileges. cleanup.test.ts covers cancellation, peer isolation and uid reuse.
import assert from "node:assert/strict";
import { spawnSync } from "node:child_process";
import { existsSync, readFileSync, readdirSync, statfsSync } from "node:fs";
import { it } from "node:test";
import { runJob } from "../src/job.ts";
import { LeasePool } from "../src/lease.ts";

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

it("builds MathDeployment offline, then runs a good build alongside a failing one", async (t) => {
  const pool = await LeasePool.open({ parent: "/scratch", first: 20000, count: 2 });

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
      const results = await Promise.all(modes.map((mode) => runJob(pool, "build", [mode], { script, signal })));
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
