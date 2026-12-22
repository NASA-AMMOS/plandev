# F Prime Rust Sequencing Alpha: Plan and Progress

The working plan for the F Prime Rust sequencing alpha across plandev, plandev-ui,
plandev-sequence-languages, plandev-actions and plandev-examples. It is built as small commits,
each reviewed in 10–30 minutes. Each commit leaves the build and tests green.

**Keep this file current.** After every commit or review pass, update the checklists, add any new
decisions or findings, and set "Next up". It is the hand-off between work sessions. This file is for the
alpha branches only; remove it before anything merges to `develop`.

**Next up:** 2.27. Exercise both HTTP routes in the image. The current smoke test still
runs Build directly through the runner. 2.20–2.26 built, pending review. D15 (2026-12-16) gives
Node `DAC_OVERRIDE` and `FOWNER`: it cleans job scratch itself, with no cleanup helper, and spawns in the job
directory, so the launcher's `--cwd` (2.10a) is gone.
D13 puts the build workflow in Python. D14 uses a standard-library Python launcher and
Docker's default seccomp profile for the alpha. The launcher language and the network policy
are independent decisions.
x
## Repositories and branches

`feat/fprime-rust-alpha` is the integration branch in each repo. Each milestone gets a branch off it,
`feat/fprime-rust-alpha-m<N>-<topic>`, and merges back through a PR. A milestone branch is created in a
repo only when that milestone touches the repo. Every push needs explicit approval.

| Repo | Baseline | Alpha branch | Milestone branches |
|---|---|---|---|
| plandev | `develop` `adede761f` | pushed | `…-m1-native-toolchain` (pushed, not yet merged); `…-m2-toolchain-service` (pushed, stacked on M1) |
| plandev-ui | `develop` `a77c8f22` | pushed | — |
| plandev-sequence-languages | `main` `a364c0e` | pushed | — |
| plandev-actions | `main` `32ee0b7` (1.4.0 API, F9) | planned (no worktree yet) | M2 conditional writes (planned) |
| plandev-examples | `main` `58c48a6` | pushed | — |

The reference prototype is `experimental/fprime-sequencing`: plandev `f86108deb`, ui `fd2e5f72`,
languages `965c495`. It is used for reference only and never merged.

## Milestone 1: local native toolchain (plandev `fprime-toolchain/`)

Done when a developer can, with the pinned image alone, initialize a conventional Cargo project, edit a
sequence, and build a verified `.wasm`. There is no service, workspace sync or editor code in it.

- [x] **1. Standalone toolchain image** (`e8dd69e80`)
  - [x] Rust 1.100.0, `wasm32v1-none`, rust-analyzer, rust-src, rustfmt, fprime-wasm 0.1.10, binaryen
        `version_132` wasm-opt (D9)
  - [x] Image builds, and all tools start with `--network none` (arm64)
  - [ ] Native amd64 build validated
- [x] **2. Vendor the dependencies of an initialized project** (`2354ec04d`)
  - [x] A small manifest, a generated lockfile and the regeneration command (`vendor-manifest/`; 42
        crates, +70 MB)
  - [x] `fprime-wasm init` and `cargo metadata --offline` succeed with `--network none`, as uid 1000. The
        same check fails on the Step 1 image.
- [x] **3. Command-hygiene patch** (`fprime_macros-0.1.10-command-hygiene.patch`, alone; `352cfa88b`)
  - [x] Show the unpatched error on MathDeployment: `E0618` in the generated `dictionary.rs`, the
        `command` argument
  - [x] The patched build succeeds
  - [x] The wasm is byte-identical on a control input that both versions build (MathDeployment without
        `ShellCommand`, a throwaway copy)
- [x] **4. Host-stub patch** (`fprime_macros-0.1.10-host-stub.patch`, alone; a backport of 0.2's
      `#[fprime_main]`, F2; `20719c01e`)
  - [x] Two `src/bin/*.rs` with no `[[bin]]` entries
  - [x] A host build that failed before now passes: `cargo build --bins`, `fprime-wasm test` and
        `cargo check --bins --features wasm` all fail on the Step 3 image ("unwinding panics are not
        supported without std") and pass with the patch. A host binary prints that it only runs on board and
        exits 1.
  - [x] The wasm is byte-identical (both sequences, Step 3 image vs. patched)
- [x] **5. Upstream restriction profiles in the image** (`/opt/fprime/profiles/`; `6893dc6a0`)
  - [x] Pinned to the fprime-wasm 0.1.10 release, with checksums verified. A wrong checksum fails the image
        build (the prototype's loop only failed on the last file).
  - [x] A valid restricted sequence builds
  - [x] A violating sequence fails for the expected reason ("loops are not allowed in restrict mode"); a
        missing profile fails with "no profile `nope`: expected …/profile_nope.toml"
  - [x] Profile errors come from rust-analyzer's own analysis; warnings only from `cargo check` (F16)
- [x] **6. Local init entry point over `fprime-wasm init`** (`fprime-project-init`, Python, in the image; `f115426cd`)
  - [x] Adds the profiles, removes the generated `[[bin]]`, and replaces the `todo!()` starter with one
        that compiles (under `--profile restrict` too); `build`, `verify` and `test` pass
  - [x] Generates `Cargo.lock` offline (D4); `cargo check` on the read-only project then passes
  - [x] ~~Adds `--keep-going` to `.vscode/settings.json`~~: dropped. Only the VS Code extension reads
        `.vscode/`; our rust-analyzer gets its settings from the LSP bridge (Milestone 3, F7)
  - [x] Doesn't produce `.gitignore`, which the workspace reserves (F3)
  - [x] A second run writes only missing files and leaves edited ones alone; a third writes nothing
  - [x] A second sequence needs no manifest edit
- [x] **7. Build and verify one selected sequence** (`fprime-project-build`, Python, in the image; `e92f879ee`)
  - [x] Always builds with `--bin <name>` (F7): a broken sibling doesn't block it, where a plain build fails
  - [x] Writes `out/<name>.wasm` only on success: `verify` checks a staged copy of exactly that module
        against the project's `sequencer.toml`, then it is renamed into place (atomic)
  - [x] Building two sequences shows that selection works; each is byte-identical to a plain `--bin` build
  - [x] Breaking one keeps its last good artifact, for a compile error and for a verify failure (a module
        over a tight `guest_memory`)
  - [x] Works on a read-only project with `CARGO_TARGET_DIR` and `--out` elsewhere

## Milestone 2: architecture review, service and Actions

Done when a user can initialize a project, build one saved sequence and sync a changed parcel
dictionary in SeqDev. The Build Action reports the source commit and writes only verified bytes.
Init creates a root sequence package and a shared dictionary crate (D16). Build still
selects a sequence by its workspace-relative path. Editor and LSP work stays in M3.

Each numbered item is one proposed commit, including its checks. Stop after each for pair review.
Times estimate review, not implementation or CI. Keep new code behind tests until its dependencies
are ready. If a step grows past 30 minutes, split the helper and its tests from its caller.
Work in `plandev/fprime-toolchain/` unless another location is named. Use the milestone branches
in D10. Update this checklist with the commit and evidence after review, as in Milestone 1.

D1 covers job isolation. D5 covers publication. A successful Build Action means the workspace
accepted the verified artifact. Compilation and verification alone are insufficient.

**Build ownership (D13).** One `POST /build` gets one lease, one scratch tree and one
launcher invocation for the build. Node validates the request and workspace location,
supervises the process group, validates the result and owns cleanup. The launcher checks
the job identity, applies limits and execs `fprime-project-build`. The worker runs Git,
prepares the snapshot and target, builds and verifies. Each tool inherits the job restrictions.
Node cleans up itself (D15). Init and M3 rust-analyzer use their own entry points.

Keep the 2.5 HTTP contract and D5 publication rules. The Build Action still owns the token,
output path and write precondition. Node opens job files as root only to delete them (D15). D1 traces a request.
D13 proposes the worker pipe contract.

### Review before service code

- [x] **2.1. Record the isolation walkthrough** (design agreed 2026-12-14, D1 below)
  - [x] Trace the Build request, process identities, credentials, network access, writable
        paths and cleanup. Trust deployment administrators and Action authors. Treat workspace
        code as untrusted. Prioritize integrity and allow compute-intensive builds.
  - [x] Choose a restricted container-root Node supervisor and one ephemeral uid/gid per job
        or LSP session. Record the four capabilities, remaining risks and post-alpha work.
        Implementation and runtime verification remain open in 2.7–2.12c and 2.28.
- [x] **2.2. Agree on workspace and publication semantics** (design agreed 2026-12-14)
  - [x] Build from one pinned commit (D4). Later source saves and unrelated workspace edits
        do not invalidate the snapshot or block publication. Record the source commit.
  - [x] Guard only the output path using its pre-build content ETag or create-only semantics
        (D5). A publication conflict fails the Action (D6). No automatic retry or force-write.
        Multiple successful writes are acceptable if the original content ETag still matches.
  - [x] Retain the Init partial-failure behavior in 2.35. Keep M2 HTTP internal to the
        trusted Action server. D14 revisits which local processes can also connect.

### Service and request contracts

- [x] **2.3. Start a health-only service** (`service/`, 15–20 min; reviewed, `d58c9fe0d`)
  - [x] Add a Node 24 TypeScript package, lockfile and build/test scripts following `action-server`
        (`.nvmrc` 24.18.0, `engines` 24.x, pinned `typescript`/`@types/node`). `src/server.ts` builds
        the server, `src/main.ts` listens (`PORT`, default 27191, never published) and closes on
        SIGINT/SIGTERM. Express 5 like `action-server` (its `express.json({ limit })` covers most of 2.6's
        bounded reader); a JSON 404 replaces Express's HTML default.
  - [x] `npm ci`, `npm run build` (`tsc`, type-check only) and `npm test` (`node --test`) pass. Tests
        use `supertest` and cover `GET /health`, 404 for an unknown path, a wrong method and a subpath,
        and `parsePort` (default, bounds, `0`, `65536`, `1e3`, `0x50`, whitespace). Manual: `npm start`
        answers `/health` and exits 0 on SIGTERM; `PORT=abc` exits 1.
  - Decided: Node 24's built-in type stripping, with `tsc` as a type-check only (`noEmit`,
    `erasableSyntaxOnly`, so an `enum` fails the build). No loader, no build output; the image in 2.12a
    copies `src/` and runs `node src/main.ts`. Skipped ESLint/Prettier: add if the package grows.
- [x] **2.4. Run service checks in CI** (`.github/workflows/test.yml`, 10–15 min)
  - [x] Add an independent job using the package's Node version and lockfile. Run clean install,
        build and tests. Keep the native image out of this fast job.
        `fprime-toolchain-service-tests`: `setup-node` from `.nvmrc` with the lockfile as npm cache
        key, `npm ci --ignore-scripts && npm rebuild --strict-allow-scripts` like `action-server`,
        `npm run build`, `npm test`. No `environment` or secrets needed. Like `action-server`, `npm test`
        tees the spec output to `fprime-toolchain-service-test-report.log` (gitignored, exit code kept
        via `PIPESTATUS`), and the job uploads it as an artifact even when tests fail.
  - [x] Validate the workflow and check that a test failure fails the job on a PR.
        Done locally: `actionlint` passes; clean install, build and tests pass; a temporary failing
        test makes `npm test` exit 1. Open: observe the job on the first M2 PR run.
  - Decided: keep `--strict-allow-scripts` though no current dependency has an install script, so a
    future one runs only once listed in `package.json` `allowScripts`. With no list it is a no-op
    (`npm` 11.19.0: exit 0).
- [x] **2.5. Define and validate the Action payloads** (`src/payloads.ts`, 20–30 min; reviewed, `0973a5ea6`)
  - [x] Init takes `crateName`, `sequenceName`, optional `profile` and `dictionaryText`.
        The destination stays with the Action. Build takes `workspaceLocation` (one directory
        name under `/ws`), `sequencePath` (workspace-relative) and `dictionaryHash` (SHA-256).
        Reject unexpected fields including a uid, command, username or absolute host path.
        Neither route takes a user token, role or workspace id.
        `parseInitRequest`/`parseBuildRequest` throw `InvalidRequest` on a non-object body, any extra
        own key (`__proto__` included), a missing or empty field or a bad format. Names match
        `^[A-Za-z][A-Za-z0-9_-]{0,63}$`, profile `^[a-z][a-z0-9_-]{0,63}$`, hash lowercase hex.
        `workspaceLocation` refuses `/`, `\`, NUL, `.` and `..` but allows any other character, since
        `disk_location` comes from the workspace name (spaces, parentheses). `sequencePath` refuses a
        leading `/` and NUL only; traversal and the rest wait for 2.15a. Messages name fields, never values.
  - [x] Define Init success as relative text files and Build success as `commit`, `wasmBase64`,
        `log`, `diagnostics`. Define a bounded error with a stable code, message and optional
        commit, diagnostics and log. Failed responses cannot contain publishable files or wasm.
        Test one valid and one invalid fixture per operation. Keep routes disabled.
        `InitSuccess` is `{ files: [{ path, content }] }` (no mode: 2.17 restores `.cargo/wasm-link`'s).
        `ErrorBody` is `{ error: <code>, message, commit?, diagnostics?, log? }`, the 404's shape too;
        it has no files or wasm field (a `@ts-expect-error` test holds that). `errorBody()` caps the
        message at 1 KiB, keeps the log's last 64 KiB and the first 200 diagnostics. `ERROR_CODES` lists
        the codes later steps return, so the Action client (2.34b) can be written against one list.
        No routes added. `npm run build` and `npm test` (17 tests) pass.
        `Diagnostic.severity` reuses plandev-ui's `LintSeverity` (`error | warning | info | hint`, CodeMirror's
        levels); 2.25 maps rustc's note → info and help → hint.
  - Decided: hand-written validators, no schema library (two flat objects). `dictionaryText` is not
    parsed here: the generator rejects bad JSON (2.20).
- [x] **2.6. Bound HTTP input and connect cancellation** (`src/server.ts`, 15–25 min; reviewed, `86ed16ef7`)
  - [x] Add a shared JSON reader with an enforced byte limit while streaming, a configurable request deadline
        and an abort signal for a dropped client. Map malformed JSON, oversized payloads and
        timeouts to distinct errors. Keep tokens, dictionary bodies and file contents out of logs.
        Size the default limit for Init's `dictionaryText`: real mission dictionaries are likely
        several MB, not MathDeployment's 244 KB.
        `createApp({ init, build })` mounts POST `/init` and `/build` only when given a
        `JsonHandler(body, signal)` (none yet). Each runs a deadline middleware, then
        `express.json({ limit, inflate: false })` (raw-body counts bytes as they stream; no compressed
        bodies). Constants, no env settings: 32 MiB (Express's default 100 KB would refuse MathDeployment)
        and 15 min. The deadline runs from the first byte, so it covers a slow upload. The signal, passed
        through `res.locals`, aborts on the deadline (504 `TIMEOUT`, `Connection: close`) or when the
        response closes unfinished (client gone). If the deadline passes after the response started
        (a large body still draining), it destroys the connection rather than sending a 504.
        Errors: `INVALID_REQUEST` with the reader's status (400 unreadable JSON, 413 oversized) or 400 for the handler's `InvalidRequest`; 500 `INTERNAL`
        (logged). A parse error is never logged or echoed: its message quotes the body and body-parser
        attaches all of it. `MALFORMED_JSON` and `PAYLOAD_TOO_LARGE` dropped from `ERROR_CODES`: the only
        client is our Action.
  - [x] Test chunked input over the limit, invalid JSON, disconnect before completion and a
        normal response. Use a test handler. No real toolchain subprocess yet.
        Also the timeout, and a timeout after headers were sent (connection reset); the invalid JSON test
        checks nothing is logged. `npm run build` and `npm test` (23 tests) pass.
  - Known limit: on an oversized body body-parser reads the rest off and discards it before
    answering 413, so an endless chunked upload holds the connection until the deadline.
    Memory stays bounded. Respond and close at the limit if that matters.

### Subprocesses and scratch space

- [x] **2.7. Add the Rust reference launcher and resource limits** (`fprime-sandbox/`, 20–25 min; reviewed; removed in 2.8d, see 2.12c)
  - [x] Add a small Linux Rust binary and lockfile. Refuse root, supplementary groups, or effective
        or permitted capabilities.
        Disable core dumps and set a generous configurable process limit per job uid. Leave
        the file-size limit unset by default. Fail before exec if a required restriction fails.
        `fprime-sandbox [--max-processes N] -- /abs/PROGRAM [ARG...]`, one dependency (`libc`),
        `compile_error!` off Linux. Refuses uid or gid 0 (real or
        effective), any supplementary group other than its own gid (Node's spawn ignores a failed
        `setgroups`), and a non-zero `CapEff` or `CapPrm` from `/proc/self/status` (fails closed if a field
        is missing or unreadable). Sets `RLIMIT_CORE` 0 and `RLIMIT_NPROC` N (default 4096; counts threads), soft = hard, then execs in
        place, so the job's exit status is the launcher's. Its own failures exit 125 (nothing ran),
        126 not executable, 127 not found, as env(1) does. PROGRAM must be absolute: no PATH lookup.
        No file-size option: add one if measurements call for it.
  - [x] Use a test child to inspect limits, argv and exit status. Exercise invalid settings,
        a failed limit and a missing executable. This binary is the reference for 2.8b–d.
        `tests/launcher.rs` (7 tests) plus 2 unit tests of the `/proc/self/status` check, /bin/sh as the
        child. Run as root in `rust:1.100.0-bookworm`
        (locally via `docker run`, see `src/main.rs`; CI job `fprime-sandbox-tests`): the launcher runs as
        nobody, and root and gid 0 are checked as refused. A failed limit: a lowered hard
        `RLIMIT_NPROC` the launcher can't raise. A supplementary group, set by hand before dropping to
        nobody, is refused. Also passes as non-root under `docker --user` (the root-only tests skip).
        Not tested: the capabilities refusal alone (as root, uid 0 is refused anyway; a non-root
        process with ambient capabilities is awkward to set up). Revisit in the 2.12b image tests.
- [x] **2.8a. Verify the deployment boundary** (D14, 15–25 min)
  - [x] Inspect merged Compose settings and the running container. Keep Docker's default
        seccomp profile, `no-new-privileges`, D1 capabilities and read-only mounts. Run a
        non-root test child and grandchild. Check `NoNewPrivs: 1`, `Seccomp: 2` and zero
        effective and permitted capabilities. Filter mode alone cannot identify the profile.
  - [x] Verify only the Action server shares the internal network in M2. Use controlled
        fixtures to check that peer and loopback access remain possible and that unrelated
        networks and direct internet egress are unavailable. Check host bridge exposure with
        the operator. Record the residual access and review it before accepting D14.
        Closed 2026-12-16 by `gateway_mode_ipv4: isolated` on the network (below). Deployments
        need Docker Engine 28+; an existing network must be removed and recreated to pick it up.
  - Evidence (2026-12-16, pd stack `fprime-alpha`, Docker Desktop 29.2.1, runc, linuxkit 6.12.69 arm64;
    image built from this branch's overlay). Probe: Node in the container (root, D1 caps) spawns
    `/usr/bin/python3 -I -S probe.py` as 20001:20001, cwd `/`, two-var env, detached, as 2.10b will;
    a second job 20002 listens on `0.0.0.0:40000`. Scripts and raw output kept outside the repo.
    - **Container.** `docker inspect`: `user 0:0`, `ReadonlyRootfs`, `init`, `no-new-privileges:true`,
      `cap_drop ALL` + `CHOWN KILL SETGID SETUID`, no seccomp override (daemon: `seccomp,profile=builtin`),
      `pids 8192`, `mem 8g`, `cpus 4`, `/ws` ro ext4, `/scratch` tmpfs 0711 exec, `/tmp` and `/dev/shm`
      tmpfs 1777 noexec 64m. No `docker.sock`. pd's override touches no `fprime_toolchain` setting.
    - **Job and grandchild.** Uid/gid 20001 ×4, `Groups:` empty, `CapInh/Prm/Eff/Amb` 0, `CapBnd` `e1`
      (the four D1 caps, unusable after the drop with NNP), `NoNewPrivs: 1`, `Seccomp: 2`, one filter.
    - **Profile, independent of filter mode.** Same image, same uid, `--network none`, compared with
      `seccomp=unconfined`: `keyctl` EPERM vs ENOKEY, `io_uring_setup` EPERM vs ok, `unshare(CLONE_NEWUSER)`
      EPERM vs ok. The stack job matches the default column. `ptrace(TRACEME)` is allowed in both, and the
      kernel has no Yama, so same-uid tracing is possible.
    - **Sockets.** Job can create `AF_INET`, `AF_INET6`, `AF_UNIX`, `AF_NETLINK` and listen on
      `0.0.0.0`. `AF_PACKET` and raw ICMP: EPERM (no `NET_RAW`).
    - **Reachable.** Node `127.0.0.1:27191` (`/health` 200); the other job's listener (cross-uid, 200);
      `plandev_action:27186` (`/health` 200). The network holds only the Action and the toolchain.
    - **Bridge gateway.** `172.29.0.1` answers: port 22 refused (RST), so packets reach the VM's
      bridge interface; the host-published Action port 31202 times out there. What else listens on
      that interface depends on the host: operator check.
      Confirmed with a fixture in the host's network namespace (`--network host`): a job connected
      to a listener on `0.0.0.0:40100` via `172.29.0.1`; one on `127.0.0.1:40101` was refused.
      Any host service bound to all interfaces is reachable by default, with no network membership.
    - **Fix: `gateway_mode_ipv4: isolated`** on `fprime_toolchain` (overlay, 2026-12-16). A/B on
      throwaway internal networks with the host fixture: `nat` connected, `isolated` refused, peers
      still reachable by name. Stack network recreated (toolchain got `.1`, no host address) and the
      probe rerun: Node, the other job and `plandev_action` still answer; the host fixture is
      unreachable at every candidate (`172.25.0.254` timeout; old gateway, `172.17.0.1`,
      `172.26.0.1`, `192.168.65.254` `ENETUNREACH`). Job status and syscall results unchanged.
      The Action → toolchain `/health` smoke test still passes.
    - **Not reachable.** default-network peers (postgres, workspace, its gateway `172.26.0.1`) and
      `192.168.65.254` (host): `ENETUNREACH`. `1.1.1.1:443` and UDP `8.8.8.8:53`: `ENETUNREACH`.
      DNS resolves only `plandev_action`; `plandev_postgres`, `host.docker.internal`, `example.com` fail.
    - Not covered: cross-uid signals and `process_vm_*` (2.11c), descriptors (2.10b).
  - [x] If the deployment requires jobs to have no IP sockets, keep the original 2.8
        per-job isolation objective. Changing launcher language cannot satisfy it. Record
        the review decision in D14 before depending on this profile.
        Decided 2026-12-16: not required. Jobs may keep IP sockets and reach Node, the Action
        server and each other. No per-job filter for the alpha.
- [x] **2.8b. Port the privilege checks to Python** (15–20 min)
  - [x] Add a Linux-only, standard-library `launcher.py` outside writable paths. Match 2.7's
        real and effective uid/gid checks, supplementary group rule and zero `CapEff` and
        `CapPrm`. Require inherited `NoNewPrivs: 1`. Reject missing, malformed or unreadable
        status. Use explicit failures, never Python assertions for enforcement.
  - [x] Port the status fixtures, including the primary gid alone, extra groups, nonzero
        masks and missing fields. Keep this code behind tests.
  - Done: `fprime-toolchain/launcher/launcher.py` (`check_status`, `check_process`, `Refused`) and
    `test_launcher.py` (stdlib `unittest`). No `main` or exec yet (2.8c). Differences from 2.7: also
    refuses a saved uid/gid of 0 (`getresuid`/`getresgid`); Groups must match the gid as the kernel
    prints it (text, so `020001` refuses); cap masks must be lowercase hex digits only (`int()` alone
    would take `0x0`, `+0`, `0_0`). Checked in the toolchain image (Python 3.11.2): 5 tests pass as
    65534 with `no-new-privileges`, also under `-O`, and as root (refuses `root`); without
    `no-new-privileges` `check_process` refuses, and `--user 65534:0` refuses as root.
- [x] **2.8c. Port limits and exec behavior** (20–30 min)
  - [x] Preserve the 2.7 argv contract, absolute executable, positive process limit (4096
        default), soft and hard core limit zero and soft and hard process limits equal.
        Leave file size unchanged. Apply with `resource.setrlimit` before running any tool.
  - [x] Use `os.execv` with a fixed executable and explicit argv. Keep PID and process group.
        Test signal behavior including SIGPIPE, argument boundaries and tool exit status.
        Keep launcher diagnostics on stderr. Preserve 125 for refusal or setup failure,
        126 for an unexecutable program and 127 for a missing one. Test failed limits too.
  - Done: `launcher.py` gained `parse`, `set_limit`, `original_environ` and `main`; `test_launcher.py`
    ports all 7 cases of `fprime-sandbox/tests/launcher.rs` plus pid/process group, environment and
    signal tests (15 tests). Two Python startup side effects a job would otherwise inherit, both found
    here: Python ignores SIGPIPE and SIGXFSZ (ignored signals survive exec), and in the C locale it adds
    `LC_CTYPE=C.UTF-8` to its environment (PEP 538; checked, no `-I`-compatible flag stops it, `-X utf8`
    doesn't). So the launcher resets both signals to default and uses `os.execve` with the environment
    from `/proc/self/environ` (the one it was started with) rather than `os.execv`. Removing either fix
    fails its test. Also stricter than 2.7: `--max-processes` must be plain digits (`+1` refuses), an
    over-large value refuses (125), and any unexpected exception before exec exits 125, not Python's 1.
    Diagnostics are prefixed `launcher.py: `. Checked in the toolchain image with
    `no-new-privileges`: 15 pass as root (launcher run as 65534, refusals as root, gid 0, group 100),
    also under `-O` (which then reached only the in-process checks: `-I` ignores `PYTHONOPTIMIZE`;
    the tests now pass `-O` to the launcher too); 13 pass and 2 skip as 65534.
- [x] **2.8d. Compare both launchers on Linux and run Python in CI** (15–25 min)
  - [x] Use the 2.7 integration cases against both launchers under `no-new-privileges`.
        Run the root, gid 0 and extra-group refusals as root in a disposable test container.
        Check that refusals never start the target. Verify Python also refuses a missing
        no-new-privileges flag using a status fixture.
  - [x] Run `/usr/bin/python3 -I -S` from a trusted cwd. Check with a harmless shadow module
        and a sentinel in `PYTHONPATH` that neither can affect startup.
  - Done: `test_launcher.py`'s Launcher cases ran against both launchers (via a `$LAUNCHER`
    override, since removed): the Rust one passed all 15 shared cases; only `--max-processes +1`
    differed (Rust accepts it). Then the Rust launcher was retired here (2.12c). CI job
    `fprime-launcher-tests` (was `fprime-sandbox-tests`) runs the Python tests in
    `rust:1.100.0-bookworm` (the toolchain image's base, for its `/usr/bin/python3`) as root with
    `--security-opt no-new-privileges`. Refusal cases assert empty stdout (target never ran). The missing-`NoNewPrivs` refusal is the 2.8b fixture. New startup test: `re`, `os`,
    `signal`, `resource`, `encodings`, `site`, `sitecustomize`, `usercustomize` shadows in the cwd and in
    `PYTHONPATH`, plus `PYTHONHOME`, `PYTHONSTARTUP`, `PYTHONUSERBASE`, `PYTHONINSPECT`: the launcher still
    runs `/bin/echo` cleanly; without `-I -S` it fails (checked). Locally, in that image with the checkout
    chowned to 1001 as on a runner: all 16 pass.
    [Python launcher CI passed on 67e29a8e](https://github.com/NASA-AMMOS/plandev/actions/runs/49885135379/job/153730941997).
- [x] **2.9. Lease a uid/gid and create private scratch** (20–30 min)
  - [x] Lease a distinct non-root pair from a local pool per Init, Build or later LSP session.
        Create a private job directory under a supervisor-owned parent. Set mode 0700 before
        assigning ownership. Node creates only the top directory. The job creates its private
        home and temp directories before starting tools. Python also creates source, target
        and output directories for Build. No second lease or handoff between Git and Cargo.
        Keep the supervisor-owned parent traversable by job uids (0711, as 2.28's `/scratch` is) and
        each job directory 0700. Node can't use a job directory as `spawn`'s cwd (see 2.10a).
  - [x] Test simultaneous leases for the same caller, pool exhaustion, abort and restart.
        Never share an active lease. Return a busy error if none is available. Reuse an id only
        after D1 cleanup. Keep uncertain leases unavailable, including after a Node restart.
  - Decide here: how a restart reaches a clean slate. With `init: true` a Node exit ends the
    container and its jobs. Scratch on a size-capped tmpfs makes restart clean (recommended; memory
    must cover concurrent ~100 MB+ targets). A persistent scratch volume instead needs a startup
    sweep through job-uid helpers, since Node lacks `DAC_OVERRIDE` for 0700 job directories (it has it since D15).
    2.28 now provisions the tmpfs (`/scratch`, root-owned 0711, exec, 4g default), so take that unless
    review says otherwise. Checked there: Node can create and chown job dirs, can't read or remove them;
    the job uid empties its own. Size the container memory limit for scratch plus processes.
    Decided: the tmpfs. A restart is a new container, so a new empty `/scratch` and a new pool.
  - Done: `service/src/lease.ts` (`LeasePool`, `Busy`). `LeasePool.open({ parent, first, count })` requires
    an absolute parent that is a 0711 directory owned by Node, ids in 1–65533 (uid = gid = id), and
    quarantines any id that already has an entry in the parent (the restart case, belt and braces on
    tmpfs). `acquire()` takes the next free id (released ids go to the back), `mkdir <parent>/<id>`
    0700, `chmod` 0700 (umask), then `chown id:id`; an existing directory quarantines that id and moves
    on; a failed chown removes the still-empty directory and frees the id; none free throws `Busy`.
    `release(lease)` is for after 2.11b's cleanup: Node `rmdir`s the empty directory and frees the id;
    if that fails (left non-empty, gone) the id is quarantined. `quarantine(lease)` for uncertain
    cleanup. Quarantine lasts for the process. An aborted job keeps its lease until release.
    `BUSY` (503) added to `ERROR_CODES` and mapped in `server.ts`. The job's home, temp and Build
    directories are the worker's (2.10b, 2.20, 2.23). Not wired into `main.ts` yet: the first route to
    use it (2.21) creates the pool (`/scratch`, range and size from env then). `test/lease.test.ts` (9 tests): as a normal user
    with a stub chown, and as root under D1's capabilities and `no-new-privileges` in
    `node:24.18.0-bookworm-slim` (real chown; owner and gid checked; Node gets `EACCES` writing into a
    handed-over directory). New CI step in `fprime-toolchain-service-tests` runs the latter. 33 pass.
- [x] **2.10a. Enter scratch after dropping privileges** (`launcher.py`, 10–15 min; superseded by D15 in 2.11b:
      `--cwd` and its tests were removed, and Node spawns in the job directory)
  - [x] Add `--cwd /abs/DIR` to the launcher (absolute only). It changes directory after the
        privilege checks, as the job uid, and fails closed (125) on error. Why: libuv `chdir`s
        before `setuid`, so as root without `DAC_OVERRIDE`/`DAC_READ_SEARCH` a 0700 job directory
        as `spawn`'s cwd fails with EACCES.
  - [x] Test the resulting cwd, a relative argument and a missing or inaccessible directory.
        Keep the 2.7 invocation valid when the option is omitted.
  - Done: `launcher.py [--max-processes N] [--cwd DIR] -- PROGRAM`. Options in either order; a repeat
    overrides, as `--max-processes` already did. The `chdir` runs right after `check_process`, before
    the limits; any `OSError`/`ValueError` (e.g. a NUL) refuses with 125. The environment is unchanged
    (no `PWD` update: 2.10b's allowlist leaves `PWD` out). Tests: empty, relative, missing and
    non-directory `--cwd` (and one without a value) added to the invalid-settings cases; a new case
    starts the launcher in `/` with `--cwd` to a 0700 directory owned by the job uid (`/bin/pwd` prints
    it) and then to the same directory at mode 0 (125, `Permission denied`, nothing ran). The existing
    cases run without `--cwd`. In `rust:1.100.0-bookworm` with `no-new-privileges`: 17 pass as root,
    also under `-O`; 15 pass and 2 skip as 65534. Not reproduced here: the libuv `EACCES` itself
    (the test container's root has `DAC_OVERRIDE`); 2.10b's D1-capability test covers that path.
- [x] **2.10b. Spawn one job entry point** (`service/`, 20–30 min)
  - [x] Spawn `/usr/bin/python3 -I -S /opt/fprime/launcher.py` with an argv array, leased
        uid/gid, detached process group, trusted spawn cwd `/` and `--cwd <job-dir>`.
        Pass `/usr/bin/python3 -I -S` explicitly for Python targets too. Allow only fixed image entry
        points for Init, Build and cleanup. Add rust-analyzer in M3. No Node commands for Git,
        archive extraction, cache copy, Cargo, verification or Build artifact collection.
  - [x] Allowlist the environment. Set private `HOME`, `TMPDIR` and `CARGO_TARGET_DIR` under
        the job directory and force offline mode. Keep `CARGO_HOME=/usr/local/cargo` for
        vendored crates. Pass only the required pipes. Use `shell: false`. Keep the executable,
        Python imports and tool search path independent of workspace and scratch contents.
  - [x] Test Node → launcher → Python fixture → child under D1's Compose capabilities.
        Before 2.12a, mount the trusted test scripts read-only in a test-only override.
        Assert the worker starts in its 0700 directory and its child stays in the group.
  - [x] Check the leased ids, no extra groups beyond 2.7's allowance, both capability
        masks, inherited 2.8a flags, cwd, only intended descriptors and no sentinel secret.
        Test argv boundaries, spawn failure, non-zero exit and both streams.
  - Done: `service/src/job.ts`. `spawnJob(lease, "init" | "build", args)` runs
    `/usr/bin/python3 -I -S /opt/fprime/launcher.py --cwd <dir> -- /usr/bin/python3 -I -S <entry> ARGS`
    as `lease.id:lease.id`, `detached` (new session and group), cwd `/`, `shell: false`, three pipes.
    `ENTRY_POINTS` holds the two image scripts. (Since D15 in 2.11b: no `--cwd`; the spawn cwd is the job directory.)
    The only override is a tests-only `script`. Environment, nothing of Node's: the rust image's `PATH`,
    `RUSTUP_HOME` (rustup's proxies need it) and `CARGO_HOME`, `CARGO_NET_OFFLINE=true`, and `HOME`,
    `TMPDIR`, `CARGO_TARGET_DIR` as `home`, `tmp`, `target` under the job directory (the worker creates
    them). It resolves on the child's `spawn` event and rejects on a failed start: Node throws some spawn
    errors (EPERM) and emits others (ENOENT, EAGAIN), so callers get one path. Pipes, deadlines and
    cleanup are 2.11a/b's.
    `test/job.test.ts` with `test/fixtures/probe.py` (reports itself and a child it starts). In the CI
    step, renamed "Run Lease and Job Tests as Root": `rust:1.100.0-bookworm` (the image's Python) with the
    `node:24.18.0-bookworm-slim` binary copied in, as the `service` stage does, and the launcher mounted
    read-only at `/opt/fprime/launcher.py`, D1 caps, `no-new-privileges`. Checked: argv with empty,
    spaced, `--`, `-x`, newline and non-ASCII args; resuid/resgid all the lease; `Groups` empty;
    `CapEff`/`CapPrm` 0, `NoNewPrivs` 1, `Seccomp` 2; cwd the 0700 job directory owned by the lease;
    fds exactly 0–2 while Node holds a listener and an open file; environment exactly the allowlist with
    a sentinel set in Node's; worker pid = Node's child pid = its pgid and sid (exec in place); the
    child keeps the group, ids and flags. Exit 3 with both streams. Spawning `/bin/true` with the job
    directory as `cwd` fails `EACCES` (2.10a's libuv case, now reproduced under D1). Spawn failure: as
    non-root (the fast job), `EPERM`. Each of these fails if removed: `detached`, the env allowlist (Node's
    env merged in), a fourth pipe, `--cwd`. 12 pass in the container; in the fast job 34 pass (the
    container suite skips), also as 65534 in the Node image; `actionlint` clean.
  - Deferred: creating the `LeasePool` in `main.ts` (2.9's note) moves to 2.21. Nothing uses it before a
    route does, and opening it fails outside Compose (no `/scratch`), e.g. `npm start` or a plain `docker run`.
- [x] **2.11a. Manage job output, timeouts and cancellation** (20–30 min)

  Node can now start a job. It also needs to collect the result and stop the job reliably,
  even if the worker hangs, produces excessive output or leaves children running.

  - [x] Drain both pipes concurrently. For Build, limit stdout (results) and stderr (logs)
        separately (D13). Mark truncated logs and keep draining. Reject oversized or incomplete results.
  - [x] Use one deadline for the whole job. On timeout, cancellation or disconnect, terminate
        the process group and force termination after a grace period.
  - [x] Even on normal exit, stop surviving children before waiting for pipes to close.
        Wait for cleanup and clear timers and listeners on every exit.
  - [x] Test noisy, sleeping and child-spawning workers, including cancellation and timeout.
        Check that a valid result survives noisy logs and a concurrent job stays usable.
  - Done: `superviseJob(child, { input, signal, limits, graceMs })` in `service/src/job.ts` takes
    `spawnJob`'s child to the end and never rejects. It writes `input` (D13's request) to stdin and closes it
    (EPIPE ignored), and drains both pipes as they come. Limits: stdout 16 MiB, stderr 1 MiB. Stdout past
    its limit stops the job and keeps what fit, so 2.22b can still read the pin. Stderr past its limit is
    dropped and `stderrTruncated` set, and the job runs on. The one deadline is the route's `signal` from 2.6,
    which also aborts on disconnect. On abort or stdout over limit: SIGTERM to the group, then SIGKILL after
    `GRACE_MS` (5 s). On any exit it SIGKILLs the rest of the group at once, then waits for the pipes. If a
    process outside the group (setsid) still holds them after the grace period, Node destroys its ends and
    reports `stopped: "pipes held open"`. Result: `code`, `signal`, `stdout` (Buffer), `stderr`,
    `stderrTruncated`, `stopped` (`aborted` | `stdout over limit` | `pipes held open` | null). Any `stopped`
    means stdout is incomplete; 2.22b rejects it. Timers and the abort listener are cleared on `close`.
    `test/supervise.test.ts` with `test/fixtures/worker.py` (echo, noisy, flood, sleep [stubborn], orphan,
    escape). The cases run as any user with a detached `python3`: input round trip; 4 MiB of logs around a
    result line (result kept, log cut at the limit, drained to exit 0); stdout flood stopped by SIGTERM with
    exactly the limit kept; abort → SIGTERM, ignored SIGTERM → SIGKILL after the grace period; already
    aborted; an orphan in the group killed on a normal exit without waiting out a 10 s grace period; a setsid
    escapee → "pipes held open"; a stubborn timeout beside a normal job. One container case under the
    launcher: a job uid's orphan killed, and a stubborn job SIGKILLed with only the KILL capability. These
    mutations each fail a test: no group kill on exit, no forced close after exit, no SIGKILL escalation, no
    stdout stop, stderr not kept, stdin not closed, an already-aborted signal ignored. The suite has a
    15 s timeout so a hang shows up as a failure. The CI root step gets `--init` (Compose has `init: true`,
    so killed orphans get reaped) and runs `supervise.test.ts`. 23 pass in that container locally,
    44 in `npm test` on macOS. `actionlint` is clean.
  - Notes for later steps: if `process.kill` returns anything but ESRCH (e.g. EPERM without KILL), it
    throws from an event handler and stops the service. D1 guarantees KILL. The 15-minute HTTP deadline
    is currently the job's deadline. 2.21 should give the job a shorter one so cleanup and a response fit
    before the route's 504. The fast job needs `python3` on PATH (ubuntu-latest has it).

- [x] **2.11b. Clean up before reusing a job's uid** (15–25 min)

  Every job should start with fresh scratch and a uid that no other process is using.
  Node owns cleanup even if Python crashes before setup, during extraction or mid-build.

  - [x] Run D1 cleanup on every exit. Find and stop survivors under the leased uid, including
        processes outside the group. Don't rely on Python's `finally`.
  - [x] ~~Run a separate trusted helper as the job uid to empty the directory.~~ Node empties it
        (D15). Restore owner permissions as needed without following symlinks.
  - [x] Confirm cleanup, then pass the original lease once to `release` so Node removes the
        empty directory, or to `quarantine` if cleanup is uncertain.
  - [x] Test interrupted builds, restrictive permissions, a symlink to another job,
        survivors, failed cleanup and supervisor restarts. Check for fresh scratch on
        retry, no early uid reuse and no changes to unrelated files.
  - First built with a Python helper run as the job uid (Node had no `DAC_OVERRIDE`), then replaced
    on review by D15: Node gets `DAC_OVERRIDE` and `FOWNER` (overlay and CI root step) and cleans up
    itself. That also removed 2.10a's `--cwd`: `spawnJob` now spawns with the job directory as cwd.
  - Done: `LeasePool.cleanUp(lease)` in `lease.ts`. It consumes the lease before its first await, so a
    stale or repeated call throws and can't touch a directory leased again since. Then: SIGKILL every
    process whose `/proc/<pid>/status` has the id among its real, effective, saved or fs uids or gids,
    rescanning until none is left, zombies included (init reaps them), for at most `STOP_MS` (10 s).
    Then `fs.rm(<dir>/<entry>, { recursive: true })` for each entry: paths come only from the held lease;
    `fs.rm` lstats and unlinks symlinks rather than following them; nothing of the job runs and no other
    uid can enter the 0700 directory, so the tree holds still. Then `rmdir` and free the id. Any failure
    quarantines and returns `{ released: false, reason }`; success is `{ released: true }`. `release`
    stays for a lease nothing ran as. `runJob(pool, entry, args, options)` in `job.ts` acquires, spawns,
    supervises and cleans up on every way out, a failed spawn included (rethrown after cleanup). 2.21
    uses it. Kills are by pid, so a pid reused between scan and kill could be hit (microseconds; Node has
    no pidfd), marked `ponytail:`.
    `test/cleanup.test.ts` (container only): job a is aborted while it hangs, after leaving nested
    directories and files at mode 0/0500, a mode-0 and a sticky directory, its own directory at mode 0, a
    setsid child, and symlinks to job b's directory and file and to a directory and file a's uid owns
    outside scratch. Meanwhile job b keeps running. `cleanUp(a)` releases; the survivor is gone; the outside
    files, b's process and b's scratch are untouched; the reacquired id lists empty scratch. A stale lease
    for an id now held by a running job is refused, and that job and its file are untouched. A directory
    replaced by a file quarantines (`ENOTDIR`), leaves the file, and `acquire` is `Busy`. `runJob`
    releases after a normal exit with an orphan and after a stubborn timeout; the next job sees empty
    scratch. Restart leftovers are `lease.test.ts`'s (`open` quarantines them). Each of these fails a
    test: no `FOWNER` (sticky directory), no `DAC_OVERRIDE`, no process stop, following symlinks
    (`realpath` before `rm`), consuming the lease after the work. The lease test's `EACCES` check and
    the job test's `--cwd` case went with D15. 26 pass in the root container, 44 in `npm test` on macOS,
    16 launcher tests in `rust:1.100.0-bookworm`. `actionlint` clean.
  - 2.11c closes off shared temporary directories so cleanup stays within the lease.

- [x] **2.11c. Check that concurrent jobs stay isolated** (15–25 min)

  Run two jobs side by side, then reuse a cleaned lease. Neither job should be able to
  interfere with the other or leave state that affects the next run.

  - [x] Give two fixtures distinct leases. Check neither can signal the other or modify
        its scratch, target or output. A surviving process must block uid reuse.
  - [x] Check the next job for stale state, including in `/tmp` and `/dev/shm`. A private
        `TMPDIR` only sets a default. Verify trusted code never consumes shared leftovers.
  - [x] Remove unnecessary writable mounts where compatible and record any remaining exposure.
  - Two live jobs try to change each other's files and check signal permission in both directions.
    The pool stays busy during cleanup. Only a vanished process (`ENOENT` or `ESRCH`) can be skipped
    during a uid scan. Other read errors quarantine the lease, even if scratch looks empty.
  - Compose and CI leave `/tmp` read-only and omit `/dev/shm` with `ipc: none`. Create the private
    `TMPDIR` before using temporary files. Node's test harness uses `/scratch` as its temp parent.
    Jobs still share the container's IPC namespace (including `/dev/mqueue`) and network.
    Trusted code uses neither shared queues nor shared temp files for job inputs or results.
  - Checked in a disposable Linux VM with Docker, Node 24.18.0 and Python 3.11.2 using a fixture
    image and D1/D15 settings. 44 non-root and 28 root tests passed across serial runs. Restoring
    either writable mount or ignoring scan errors failed the new tests. Separate permission probes
    for `process_vm_readv` and `process_vm_writev` returned `EPERM` across job uids. Merged Compose
    config checked. Confirm the real offline toolchain works with these mounts in 2.12b.

- [x] **2.12a. Package the launcher in the service image** (`Dockerfile`, 10–20 min)

  The service image now includes the launcher at the path Node uses to start jobs. The
  launcher check at the top of the Dockerfile runs without any host mounts.

  - The overlay work in 2.28 (`d792a1958`) added `toolchain` (M1) and `service-deps`
    (`npm ci --omit=dev` on `node:24.18.0-bookworm-slim`). The default `service` stage copies
    `node` without npm, `node_modules`, `package.json` and `src/`. `.dockerignore` excludes
    host `node_modules`. M1 Init and Build passed for the Ref dictionary’s starter as uid 1000 and root.
  - [x] Copy `/opt/fprime/launcher.py` as root, mode `0444`. Python reads it with `-I -S`,
        so it needs no execute bit or additional dependencies.
  - [x] Keep `CMD node src/main.ts` and `USER 1000:1000` for plain `docker run`.
        Only the opt-in Compose overlay sets `user: "0:0"` so Node can lease uids (D1).
  - Tested the service stage with a minimal Bookworm fixture on 2026-12-17. The launcher ran
    Git and both M1 scripts (`--help`). Node's `runJob` also ran both scripts and released the
    lease each time. Repeat the launcher check on the full toolchain image in 2.12b.

- [x] **2.12b. Smoke-test the runner before the Build worker exists** (15–20 min)

  With the root `.env` configured, run `./fprime-toolchain/smoke-test`. It builds the service
  image and runs a disposable Compose container with its own leases and scratch. The tests
  and MathDeployment dictionary mount read-only. This exercises the runner before Git or HTTP integration.

  - [x] Use `runJob` → launcher → Python fixture to initialize, build and verify offline. Run once
        alone, then alongside a job that adds a compile error after a successful build.
        Check the diagnostic, unchanged last good `.wasm` and empty scratch after cleanup.
  - [x] Check root refusal, private temp and target directories, limits, read-only mounts and
        no shared memory mount. Reuse the worker and child privilege, isolation, cancellation
        and uid reuse tests in the same container.
  - [x] Full Compose image, 2026-12-17. All 10 tests passed. One build took 3.4 s with sampled
        peaks of 697 MiB memory, 14 processes and 98 MiB scratch. Two concurrent jobs (good +
        break) took 6.2 s with 1,432 MiB memory, 37 processes and 196 MiB scratch. Repeat with
        the real worker in 2.23 and both endpoints in 2.27.

- [x] **2.12c. Retire the Rust reference launcher** (10–15 min; done early, in 2.8d, 2026-12-16)
  - [x] After comparing both launchers, remove only the 2.7 crate and its obsolete CI
        wiring. Retain Python tests, including the root-only cases. Check required CI job
        names before renaming checks. Keep the native Rust toolchain for sequence builds.
  - If 2.12b reveals a discrepancy, compare against the Rust reference at `226b2364f`.
  - Done in 2.8d, before the image tests, on review: parity was shown there, the image never shipped
    the Rust launcher, and every Rust test has a Python counterpart. Removed `fprime-sandbox/` and its
    `.dockerignore` line; the CI job runs only the Python tests. `develop` has no `fprime-sandbox-tests`
    job, so no required check changes. Image verified in 2.12b.

### Workspace access and build inputs

- [x] **2.13. Check the workspace mount before serving requests** (15–20 min)

  Before listening, Node requires a read-only volume mounted at `/ws`. A directory on the
  read-only container root would also reject writes. The M1 Build command needs no mount.

  - [x] Check for the exact mount point in `/proc/self/mountinfo`. Try an exclusive create
        with a random name and accept only `EROFS`. Remove the probe only if we created it.
  - [x] Tested the service stage in Docker with a disposable volume. Only the read-only mount
        served `/health`. Missing and writable mounts failed startup. No probe remained.

- [x] **2.14. Locate the Build workspace on disk** (`service/`, 10–20 min)

  Node turns the Action's workspace location into a directory Python can use. Project
  discovery waits until Python has a snapshot of the requested workspace.

  - [x] `buildJobInput` reuses `parseBuildRequest` and checks one directory directly under
        `/ws` with `lstat`. Missing entries, files and symlinks give `WORKSPACE_NOT_FOUND`
        (404). Traversal fails validation before lookup. Init needs no workspace.
  - [x] Checked the D13 JSON through the Python echo fixture on a read-only mount. Pass it
        to `runJob` as `input` when wiring Build (2.22c, 2.26). Python handles Git and project
        discovery. Node makes no workspace service call.

- [x] **2.15a. Find the selected sequence's project in Python** (15–20 min)

  A workspace can contain nested projects with identically named sequences. Use the
  sequence's path in the snapshot to pick the right project.

  - [x] `find_project` accepts `src/bin/<name>.rs` or `src/bin/<name>/main.rs` under the
        nearest `Cargo.toml`. Both select `--bin <name>` (2.22a). Keep Init's name rule and
        reject reserved names, absolute paths, traversal, links and helper modules.
  - [x] `python3 -B -m unittest -v test_project_build` covers nested and sibling projects,
        duplicate names, missing or shadowing manifests, invalid paths and symlink escapes.
        Call the helper after extraction in 2.17. Init file validation stays in 2.20.
  - [x] Built both layouts locally with the M1 command and a shared MathDeployment crate.
        Native verification passed for two packages' distinct `startup.wasm` files.

- [x] **2.15b. Run Python worker tests in CI** (10–15 min)

  Catch regressions in the worker on every change without compiling a Rust project.

  - [x] Renamed the 2.8d job `fprime-python-tests`. It adds a step that runs
        `test_project_build` in the same `rust:1.100.0-bookworm` container (Python 3.11.2,
        Git 2.39.5, the image's versions). No Rust compile. 2.16 adds its temporary-repo
        tests to the same module, so they run here with no CI change.
  - [x] Ran both steps locally in that container: green. With one assertion broken, the
        worker step exited 1. Still to see on a real CI run once pushed.

- [x] **2.16. Pin one commit at the start of Build** (15–20 min)

  Python should tell Node exactly which commit it will build. A save that moves `HEAD`
  after that point must leave the reported commit unchanged.

  - [x] Add an internal `--job` mode to `fprime-project-build` behind tests. Read the D13
        inputs and create private directories under the job cwd. Keep the M1 smoke command working.
  - [x] Pass Git explicit arguments and scope `-c safe.directory=<repo>` to this repo. Resolve
        `HEAD^{commit}` once and immediately flush the full object id to Node before running
        project code. Return `NO_COMMIT` for an empty repo. Defer success output to 2.22a.
  - [x] Test a temporary repo with spaces in its path, dirty files and a branch that advances
        after pinning. Cover a missing repo, malformed Git output and failed Git commands.
  - Done: `fprime-project-build --job` (exactly that argv; anything else is the M1 CLI, unchanged)
    reads at most 64 KiB of stdin, requires a JSON object with string `repo`, `sequencePath` and
    `dictionaryHash`, then makes `home`, `tmp`, `target` (0700) in its cwd. `pin_commit` runs
    `git -c safe.directory=<repo> --git-dir=<repo>/.git rev-parse --verify --quiet HEAD^{commit}`
    (stdin closed, stdout captured, stderr forwarded) and accepts only one 40- or 64-hex id. Exit 1
    with no output → `NO_COMMIT`; any other failure, bad output or bad input → `INTERNAL`, sent as
    one `{"error","message"}` line, exit 1, nothing pinned. On success it prints `{"commit":…}`,
    flushes and (until 2.17) exits 0. Messages never include the workspace path; Git's own stderr is log.
    Finding: in the image's Git 2.39.5 an explicit `--git-dir` skips the ownership check (only discovery,
    `-C`, reports "dubious ownership" as a non-owner uid), so `safe.directory` is defensive. Kept, per plan.
  - Tests: `Job` in `test_project_build.py` (5 tests, run as `-I -S` in a fresh cwd with a minimal env):
    repo with a space, dirty and untracked files, 0700 dirs, a commit after pinning; empty repo; missing
    repo; a stub `git` on `PATH` failing or printing bad ids (short, two lines, uppercase, exit 1 with
    output); bad input (empty, non-JSON, array, wrong types, invalid UTF-8, over 64 KiB) creates nothing.
    13 pass on macOS and in `rust:1.100.0-bookworm` as uid 20001. There, uid 20002 also pinned a
    root-owned repo at `/ws a` from a 0700 job dir with `env -i`. M1 CLI checked with `--help` and a
    missing sequence; the full `smoke-test` was not rerun (its code path is unchanged).

- [x] **2.17. Extract the pinned commit into scratch** (20–30 min)

  Build from a private copy of the pinned tree. Dirty edits, later saves and deletions
  in the live workspace must have no effect on that copy.

  - [x] Stream `git archive <sha>` through Python's standard archive library into a fresh
        source root. Accept only regular files and directories underneath it. Reject unsafe
        paths, links and special entries. Restore execute permission only for `.cargo/wasm-link`.
  - [x] Cap expanded bytes and entry count. Use the job deadline, drain errors concurrently
        and check both Git and extraction. Discard partial trees on failure. Never fall back
        to the working tree.
  - [x] Extract the whole workspace. Locate a nested package with 2.15a and confirm its
        shared crate and root config come from the same commit. Test live changes,
        traversal, links, both limits, a truncated archive and a failing archiver.
  - Done: after the pin, `extract_commit` makes `source/` (0700) in the job cwd and pipes
    `git -c safe.directory=<repo> --git-dir=<repo>/.git archive --format=tar <sha>` into `extract`
    (`tarfile` stream mode, `r|`). Git's stderr is inherited (Node drains it), so only stdout is read.
    `extract` takes regular files and directories only; a name that starts with `/` or has an empty, `.`
    or `..` segment, any link, device or FIFO, more than `SOURCE_ENTRIES` (20,000, directories count) or
    more than `SOURCE_BYTES` (256 MiB, summed from headers before writing) → `SNAPSHOT_REJECTED`, a new
    code in `ERROR_CODES`. Files are exclusive creates (a duplicate fails), mode 0600, except a
    `.cargo/wasm-link` at any depth (each package has its own), 0700; directories 0700. Archive modes
    and times are ignored (fresh mtimes are newer than any 2.19 cache). Git exiting non-zero, a malformed
    or truncated tar, or a write error → `INTERNAL`. On any failure Git is killed and `source/` removed.
    The deadline needs nothing here: Node stops the process group, Git included, and removes scratch.
    `find_project` then runs on the snapshot; a `ValueError` or `FileNotFoundError` →
    `SEQUENCE_NOT_FOUND` (Node's traversal check deferred to 2.15a lands here). Every post-pin error
    follows the `{"commit"}` record. Success still exits 0 with only that record until 2.22a.
    Limitation: `tarfile` treats a stream cut exactly at a header boundary as the end, so that case relies
    on Git's exit status (a real `git archive` is cut only by failing). `export-ignore`/`export-subst` in a
    committed `.gitattributes` would alter the snapshot; the workspace API reserves that name.
  - Tests: `Extract` (5, crafted archives: paths, links and special entries, modes, both limits, a
    truncated member, duplicates) and 3 more in `Job`: a nested package with a shared crate, root config
    and dictionary, extracted from the pinned commit after a later commit, a deletion and dirty edits;
    missing, unowned and traversing sequence paths; a stub `git archive` that fails, truncates, sends
    junk, unsafe entries or duplicates, each leaving no `source/`. 21 pass on macOS and in
    `rust:1.100.0-bookworm` as uid 20001. There, uid 20002 extracted a root-owned repo at `/ws a`
    with `env -i`.

- [x] **2.18. Check the snapshot dictionary against the parcel** (10–15 min)

  Every package uses the same parcel dictionary. Stop before compilation on a mismatch
  and tell the user which commit failed and how to fix it.

  - [x] After package discovery, `check_dictionary` streams the snapshot root's
        `dictionary/commands.json` through SHA-256 without parsing it. Compare the result with
        `dictionaryHash`. A missing file or mismatch emits `DICTIONARY_MISMATCH` after
        the pin and names Sync Dictionary. Other read errors return `INTERNAL`.
  - [x] Test a changed parcel, whitespace, a missing file, a matching package-local copy
        and a dirty live dictionary. Neither Cargo nor fprime-wasm runs on mismatch.
        23 worker tests pass on Python 3.11. A separate MathDeployment check advanced
        HEAD after the pin. Only the next job saw the changed dictionary.

- [x] **2.19a. Precompile external dependencies in the image** (`Dockerfile`, 20–30 min)

  Compile common dependencies once so jobs can reuse them without relying on files
  from a previous build.

  - [x] Run `fprime-wasm init` with an empty dictionary to get the release profile and wasm
        flags. Stub the build script and library, resolve offline from M1's pinned, patched
        crates and build only the library. `cargo clean -p dependency_seed` removes the
        temporary package, leaving external dependencies and fingerprints in `/opt/fprime/target-seed`.
  - [x] Add smoke checks for read-only access as the job uid, host, macro and wasm artifacts,
        and no fixture or sequence outputs. All 10 Compose smoke tests passed on review.
        Locally a private copy reused 29 dependencies and produced byte-identical verified
        MathDeployment wasm. Cargo rebuilt `fprime_core` because the project-local linker's
        absolute path changed. Keep each project's linker and measure reuse again in 2.23.

- [x] **2.19b. Give each build a private copy of the dependencies** (20–25 min)

  Two builds of the same project should be able to update their own Cargo targets
  concurrently without a shared writable cache or a per-project lock.

  - [x] After the dictionary check, `--job` copies `/opt/fprime/target-seed` into a new
        `target/` in scratch. `shutil.copytree` preserves mtimes and `chmod -R` restores owner
        write access. Node's lease cleanup removes the whole job directory on completion,
        failure or abort, including partial copies.
  - [x] Test independent concurrent copies, copy and chmod failures and an existing target.
        In a local check, two concurrent MathDeployment builds from worker copies each reused
        29 dependencies and matched the verified cold wasm byte for byte. Repeat in the image
        through the full worker in 2.23.

### Init, Build and diagnostics

- [x] **2.20. Generate the default Cargo workspace in scratch** (20–30 min)

  The root is both a Cargo workspace and the first sequence package. Add a sequence
  with just `src/bin/<name>.rs`. Nested packages are optional.

  - [x] `runInitJob` checks names and profile before leasing a uid. Reserve `mission` for
        the dictionary. Send the original dictionary on stdin to `fprime-project-init`.
        Init now creates a fresh workspace on every call. The Action checks that the destination is empty.
  - [x] Stage `commands.json` outside the project. Run the pinned generator with `--name mission`
        so the starter and test import the shared crate. Move the library and build script
        into `dictionary/`. Keep the starter, tests and profiles at the root and resolve
        the lockfile offline. Return one JSON object with relative UTF-8 files.
        Allow `.cargo` and `.vscode`, reject links, special files and reserved names.
  - [x] Bound the result to 64 files and 34 MiB (32 MiB request plus generated files).
        Test unsafe output and invalid input. The smoke test checks exact dictionary text,
        profile selection, generator failure and lease cleanup. After Init's lease is gone,
        rebuild the workspace from its JSON in each build lease. Build and verify the starter
        and a second auto-discovered bin with `restrict`. Keep the last good wasm on failure.
        The HTTP route and result checks follow in 2.21.

- [x] **2.21. Connect `POST /init` to the generator** (15–20 min; built 2026-12-21, pending review)

  A client should be able to request a buildable project without giving the service a
  workspace location. The Init Action checks the destination and writes the files.

  - [x] Before enabling either route, review D14. Decide who may request work and enforce
        that policy on both routes. Keep credentials out of jobs.
        Decided 2026-12-21: accept local callers. No token; any process on the toolchain network,
        a running job included, may call `/init` and `/build` (D14 row, `AppOptions` comment). Init reads
        no workspace, so a job calling it costs only a lease and CPU. 2.26 owns the Build consequence:
        a job can name any `workspaceLocation` and get its wasm back.
  - [x] Open `LeasePool` in `main.ts` with `/scratch` and the configured uid range and size
        (2.9). Connect 2.5–2.6 to 2.20, including generated path validation. Generate in
        scratch without reading a workspace.
        `FPRIME_JOB_UID_FIRST` (20000) and `FPRIME_JOB_SLOTS` (8), set in the overlay from `.env`;
        `LeasePool.open` rejects a bad pool, so the service fails to start. `initRoute` in `init.ts`
        gives the job its own 2-minute deadline (2.11a's note) inside the route's 15 and answers 504
        `TIMEOUT` for it. `initResult` turns the job into the response: a nonzero exit or any `stopped`
        is 422 `INIT_FAILED`, with the message only when stderr's last line is `fprime-project-init`'s
        own fixed one (tool output can quote the dictionary). Then stdout must be exactly
        `{ files: [{ path, content }] }`, at most 64, unique, string content, every segment the
        generator's name rule, not reserved, nothing under `target/`; else 500 `INIT_FAILED`. A
        quarantined lease is logged and the files still returned. `Failed(status, body)` in
        `payloads.ts` carries a job failure to `server.ts`'s error handler; 2.26 reuses it.
  - [x] Send a real MathDeployment request to the image. Write the returned files to an
        empty directory and run `cargo check --workspace --offline --locked` there.
        Check the starter's import and profile. A failure must return no partial file list.
        `smoke.ts` now posts over real HTTP (`fetch`; the image has no supertest) through
        `createApp({ init: initRoute })`: an invalid dictionary answers exactly 422
        `{ error, message }`, scratch empty; the good response's files keep 2.20's checks, then a
        separate lease writes them (`build.py check`) and runs the `cargo check`, then 2.20's builds.
        `./smoke-test` 11 pass. By hand in the image, `node src/main.ts` opens the pool and answers
        `/init` 200 with 17 files and a reserved crate name 400. `test/init.test.ts` (4 tests): exact
        files; failures on exit, stop and over-limit with no `files` key and stderr kept out; 20 bad
        stdouts; the route's status and body. Removing the target, duplicate, stopped, count or
        reserved check each fails it. `npm test` 59 pass.

- [x] **2.22a. Build and verify the selected sequence in Python** (20–25 min)

  The worker should return exactly the wasm bytes it verified for this request.
  A broken sibling sequence shouldn't prevent the selected one from building.

  - [x] Connect 2.15a–2.19b in `fprime-project-build --job`. Call the M1 Step 7 logic as a
        function from the selected package directory. Pass `--locked` to `cargo metadata`
        and the selected bin build. Keep tool output off stdout.
  - [x] Read a bounded regular file from this job's target. Reject missing files and symlinks.
        Never accept a caller's output path or reuse an old artifact. Run native `fprime-wasm verify`
        on a fresh staged copy using that package's `sequencer.toml`. Test a nondefault limit
        that rejects the module. Return the same bytes over D13 only on success.
  - [x] Distinguish `BUILD_FAILED` from `VERIFY_FAILED`. Test a broken sibling, compile error,
        stale lock, missing or oversized module and forced verification failure.
  - In `--job` and the CLI, match the manifest and bin's `src_path` in locked Cargo metadata.
    Pass `--package` and `--bin` explicitly so workspace defaults cannot select a sibling.
    Stage at most 8 MiB in memory (fits 2.11a's 16 MiB stdout after base64). Pass those bytes
    to `fprime-wasm verify --limits sequencer.toml /dev/stdin` from the selected package.
    Only the CLI publishes locally. 2.22b should enforce the same 8 MiB decoded limit.
  - Local offline MathDeployment check with Rust 1.100.0 and patched 0.1.10 crates: same-name
    root and nested bins produced different verified bytes despite a changed `default-members`.
    A redirected bin, stale lock, compile error, missing limits and a 1-byte guest memory limit
    all failed without a module. Repeat through Node in the image in 2.22c.

- [x] **2.22b. Read the worker's result in Node** (`service/`, 15–25 min)

  A worker can print a success record and still fail before it exits. Node should discard
  the wasm on any failure but keep the commit id if the worker already reported it.

  - [x] Implement the D13 reader with 2.11a's byte limits. Bound records before parsing
        and check encoded and decoded sizes. Validate the pin and final record independently.
  - [x] Require one pin, one success record, complete streams, zero exit and successful
        cleanup. Reject signals, cancellation and invalid responses.
  - [x] Test split, duplicate, truncated, oversized and out-of-order records, invalid base64,
        misleading logs and success followed by a failed exit.
  - `buildResult` reads the completed `runJob` result. It keeps the first valid pin on
    failure and treats stderr as a bounded log. Live pin reporting for HTTP timeouts
    stays in 2.26.

- [x] **2.22c. Smoke-test real builds before adding HTTP** (two 15–25 min reviews)

  Run the Node runner against a disposable read-only Git repo in the image. Python tests
  cover preparation and file handling. Use real Cargo and fprime-wasm here for selection,
  compilation and verification. Each request should pin one SHA, launch one worker,
  leave the mount unchanged and clean up. Failures must report the pin and no wasm.

  - [x] Replace the temporary build fixture with the real worker. Keep Init's offline workspace
        check and concurrent good/bad builds. Update callers and remove the standalone
        build CLI and `--job` flag. Use direct locked `fprime-wasm build` and explicit
        `verify --limits` for independent reference builds.
  - [x] Build `src/bin/startup.rs` and `sequences/commissioning/src/bin/startup.rs` with
        different commands and a shared helper. Set `default-members` to the nested package.
        Require distinct bytes matching each package's reference, even with a broken sibling.
  - First review: the setup container checks Init's files, commits the fixture and builds
    both references on a disposable volume. It leaves an uncommitted compile error in the
    root sequence. The second container mounts that volume read-only and runs the real
    worker through `buildJobInput`, `runJob` and `buildResult`. The broken sibling runs
    alongside the nested build and must return the same SHA with no module.
  - [x] Change one input per case. Redirect a bin with `[[bin]]` to
        another source or disable auto-discovery (`SEQUENCE_TARGET_MISMATCH`). Report the
        requested path, any redirected path and the manifest to check. Keep `SEQUENCE_NOT_FOUND`
        for missing or invalid paths. Break the selected sequence or supply a
        stale lockfile (`BUILD_FAILED`). Remove the nested `sequencer.toml` or set its guest memory
        to one byte while root limits still pass (`VERIFY_FAILED`).
  - [x] Change only the expected dictionary hash. Require the same SHA and
        `DICTIONARY_MISMATCH` before Cargo runs.
  - Setup clones the good commit once per file change. Each failure must report its
    own SHA, return no wasm and release the lease. Repeating the root and redirected
    requests with only the hash changed checks that dictionary validation comes first.

- [x] **2.23. Compare seeded and empty targets** (image regression test, 20–30 min)

  Copying precompiled dependencies should save work without changing the result.
  If Cargo doesn't reuse them or the outputs differ, use empty private targets while investigating.

  - [x] Build the same project concurrently with separate leases and targets. Then build
        pinned snapshots A, B and A again, each with a fresh target.
  - [x] Compare each seeded build with an independent cold build. Require identical bytes
        or the expected failure. Cover equal commit timestamps and isolated edits to a
        command, the dictionary and a shared helper. Tighten one package's restriction
        profile and confirm only that package's affected sequence fails.
  - [x] Use verbose Cargo output to identify reused dependencies and confirm local code
        recompiles. Measure copy time, total elapsed time and disk overhead separately on MathDeployment.
  - `--cache` adds six cold builds to the usual smoke test. Two local runs with the real
    worker reused 29 dependencies, rebuilt `mission` and the sequence package, and
    matched all verified bytes and expected failures. The private copy took about
    76–213 ms and 96 MiB. Jobs took 0.8–1.3 s seeded and 7.6–10.7 s cold. Confirm in the image
    before using these figures for sizing. Timings are informational.

- [x] **2.24. Capture Cargo messages from the same build** (`fprime-project-build`, 15–20 min)

  Get diagnostics from the compilation that produced the result, without running a
  second build or check.

  - [x] Pass `--message-format=json` through `fprime-wasm build --`. Stream tool
        output and verification failures to stderr. Reserve stdout for D13. Keep human-readable
        logs bounded without buffering the full compiler output.
  - [x] Save small fixtures from a real warning, compile error and verification failure.
        Include wrapper text mixed with JSON and one line split across chunks.
  - The worker forwards Cargo JSON and plain tool text directly to stderr. Node keeps
    the first 1 MiB, renders compiler messages for the log and drops Cargo bookkeeping.
    The nested warning in `service/test/fixtures/cargo` already has a workspace-relative span.

- [x] **2.25. Translate compiler diagnostics for SeqDev** (`service/`, 15–25 min)

  Show users which workspace file needs attention without exposing private scratch paths.
  Warnings alone must never fail a build.

  - [x] In Node, read `compiler-message` records incrementally from bounded stderr.
        Map severity, message, optional code and primary span to 2.5. Preserve workspace-relative
        paths. Resolve package-relative spans against the emitting package. Check errors in
        both the selected sequence and a shared helper point to the right workspace files.
  - [x] Keep a useful bounded log for spanless errors, malformed output and native
        verification. Strip scratch paths. Test 2.24's fixtures, nested projects,
        oversized records and messages without a primary span.
  - `buildLog` reads the bounded stderr one line at a time after the worker exits. Keep one
    diagnostic per compiler message and leave child notes in the rendered log. Use the
    emitting crate's manifest for package-relative spans. If the location is missing or
    outside the snapshot, keep the message without a file link. The smoke test breaks
    the shared helper and checks the nested build points to `dictionary/src/lib.rs`.

- [x] **2.26. Connect `POST /build` to the runner** (20–25 min)

  Each request should build one saved sequence and report which commit it used.
  Even a timeout should identify the commit if the worker already pinned it.

  - [x] Treat local callers as untrusted (D14). Connect 2.5–2.6, workspace resolution,
        one lease, one Python worker (2.10b), the 2.22b reader, diagnostics and cleanup.
  - [x] Return `BuildSuccess` with the recorded SHA or `errorBody()` on failure. Give 2.6's
        timeout handler the pin for a 504. Never reread `HEAD` or send a second response.
  - [x] Test the HTTP route with doubles for success, bad input, missing repo, mismatch,
        compile and verification failures, cancellation and timeouts before and after pinning.
        Check failures contain no wasm and every request cleans up its temporary tree.
  - Build uses the existing 15-minute HTTP deadline. For a 504, read only the first
    129 bytes of worker stdout (128-byte pin plus newline) with the same parser as
    the final response. Cleanup may finish after the 504. The lease stays held until
    cleanup succeeds or the id is quarantined.
  - Route tests use a Python stand-in with real pipes and scratch directories. Under
    D14, any local caller can request a build from any mounted workspace. The caller
    receives the result and the toolchain never publishes it.

- [ ] **2.27. Exercise both endpoints in the image** (20–30 min)

  Run Init and Build over HTTP without a workspace service, database, tokens or
  outbound network access.

  - [ ] Mount a disposable Git volume read-only. Have a separate fixture writer commit
        Init's files. Build a selected bin using the fixture's directory name as `workspaceLocation`.
  - [ ] Use a test barrier to advance `HEAD` after pinning. Check the original SHA and
        diagnostic paths, and compare bytes with an M1 Step 7 build of that snapshot.
  - [ ] Cancel during extraction and again during compilation. Check a clean retry after
        each. Run a failed build after success. Only the fixture writer may change the volume.
  - [ ] Document the Linux image test command and record its result separately from fast CI.

### Deployment and existing PlanDev services

- [ ] **2.28. Verify the optional Compose override in the full stack** (20–30 min)

  The overlay already runs the toolchain alongside PlanDev. Now verify an offline build
  through the service under the actual deployment settings, including concurrent jobs and cleanup.

  - [x] Keep the toolchain on a private internal network shared only with `plandev_action`.
        Publish no port. Set `PUBLIC_ACTION_FPRIME_TOOLCHAIN_URL` on the Action service.
        Explicitly retain its existing network (`default` for the root file, `plandev_net`
        for `deployment/`) so it can still reach the workspace service and Hasura.
  - [ ] Finish the deployment check with `POST /build` offline through the service (2.26–2.27).
        See the checks already run below for the mounts, health and network settings.
  - [ ] Repeat 2.8a and the 2.11b–c cleanup and concurrency tests without filesystem overrides.
        Check the leased uid, default filtering, internal network and private target.
        Expect exactly D1's six effective capabilities on Node (D15) and zero on Python, Git and Cargo.
  - [ ] Use 2.12b and 2.23 measurements to document configurable defaults and check a heavy
        build fits. Keep one Action worker for alpha (D12). Test the service directly for
        concurrency. Skip per-user quotas and request throttling.

  <details>
  <summary>Existing overlay, test stack and checks already run</summary>

  - The earlier deployment check covered merged `docker compose config`, `/health` from
    the Action service, read-only root and `workspace_file_store:/ws:ro`, bounded executable
    scratch and D1 limits. The toolchain has no workspace or DB credentials, neither route
    is exposed through the gateway and the base stack is unchanged.
  - Pulled forward so 2.8a–2.27 are built and tested against the real Compose settings
    (`fprime-toolchain/docker-compose-fprime.yml`; first cut `bb3fcf902`, `d792a1958`; full container
    policy 2026-12-15, uncommitted). `fprime_toolchain` builds the Dockerfile's default `service` target
    (2.12a). No `container_name`, so pd stacks don't collide. Needs the root `.env` (Compose interpolates
    the whole merged file).
    - **Full-stack test rig:** pd stack `fprime-alpha` (slot 11, `--empty`, project `pd-fprime-alpha`)
      on this worktree, with the overlay in its registry `extraComposeFiles`. `pd stack up fprime-alpha
      --build` rebuilds the toolchain image. Toolchain container: `pd-fprime-alpha-fprime_toolchain-1`;
      workspace volume: `pd-fprime-alpha_workspace_file_store`.
    - **Settings tested on 2026-12-15** (before D15 and 2.11c changed capabilities and mounts).
      The overlay then used `user: "0:0"`, read-only root, init,
      no-new-privileges, `cap_drop: [ALL]`, `cap_add: [SETUID, SETGID, CHOWN, KILL]`,
      `workspace_file_store:/ws:ro`; tmpfs `/scratch` (`mode=0711,exec`, `FPRIME_SCRATCH_SIZE`, default
      4g) and `/tmp` (64m; Docker mounts it noexec); `mem_limit` `FPRIME_TOOLCHAIN_MEMORY` (8g), `cpus`
      `FPRIME_TOOLCHAIN_CPUS` (4), `pids_limit` `FPRIME_TOOLCHAIN_PIDS` (8192), all from `.env`.
      `plandev_action` gets `PUBLIC_ACTION_FPRIME_TOOLCHAIN_URL=http://fprime_toolchain:27191`.
    - **Checked in the full stack (2026-12-15):** healthy; `/health` answers from `plandev_action`
      through the env URL, which still reaches the workspace service and Hasura. Gateway, workspace,
      Hasura and sequencing containers can't resolve `fprime_toolchain`. No egress. Node is uid 0 with
      `CapEff`/`CapPrm`/`CapBnd` = `0xe1` (exactly CHOWN, KILL, SETGID, SETUID) and `NoNewPrivs: 1`; a
      uid-2000 process has zero capabilities. The toolchain's env has no credentials. `/` and `/ws` are
      `EROFS` even for root. `/scratch` is `nosuid,nodev` but exec. The root `docker-compose.yml` is
      unchanged.
    - **D1 flow by hand (stand-ins for 2.9–2.11b, via `docker exec`):** root creates `/scratch/j1` 0700
      and chowns it to 2000 (CHOWN works without `DAC_OVERRIDE`). As uid 2000, MathDeployment
      `fprime-project-init` + `fprime-project-build --out` pass offline in ~11 s. Then from a committed
      repo on the volume: `git -c safe.directory=… rev-parse` / `archive <sha> | tar x` into scratch and
      a `--locked` build pass too. Root can't list, `du` or remove the job dir; uid 2001 can't read it.
      The job uid empties its own dir, then root `rmdir`s it. Root kills a uid-2000 process (KILL).
      A MathDeployment target is 98 MB of tmpfs, charged to the container's memory (376 → 277 MiB
      after deletion).
  - Action concurrency (D12, decided 2026-12-15): the alpha keeps `ACTION_WORKER_NUM` and
    `ACTION_MAX_WORKER_NUM` at 1, so the overlay leaves them alone and one build blocks every other
    Action (a known limitation). The toolchain service and the F Prime Actions are still built for
    concurrent requests. Test the service directly in 2.12b and 2.23. Use at least two Action
    workers in 2.36b via a test-only override or the pd stack's own file outside this overlay.

  </details>

- [ ] **2.29. Document the service** (`README.md`, 10–15 min)

  A developer starting from a clean checkout should be able to bring up the service,
  run a build and tear it down by following the README.

  - [ ] Give exact build, opt-in startup, smoke test and teardown commands. Include 2.22c
        and request fixtures without real tokens. Run the instructions from a clean checkout.
  - [ ] Trace Node → launcher → Python and the D13 pipes. Explain commit selection,
        workspace writes, scratch lifetime, environment, limits, logs and errors.
  - [ ] Explain the alpha's trust assumptions, D14 network access, required Docker defaults
        and when to review them.

- [ ] **2.30. Register the project file types** (`deployment/`, 15–25 min)

  Fresh and upgraded workspaces should recognize Rust sequences, project configuration
  and compiled wasm while preserving existing file associations.

  - [ ] Update `postgres-init-db/sql/tables/ui/file_extension_content_type.sql` and matching
        Hasura up/down SQL. Follow migration bookkeeping and confirm 42 is still the next
        free number on the merge base.
  - [ ] Map `.rs` to `Sequence`, `.toml` to `Text` and `.wasm` to `Binary`. Optionally map `.lock`
        and `.md` to `Text` for `Cargo.lock` and `README.md`. Preserve custom mappings or stop on conflict.
  - [ ] Test a fresh DB and an upgrade → downgrade → upgrade. Check all three types and
        an existing `.seq` file in the workspace listing.

- [ ] **2.31. Record failures returned by Actions** (`action-server`, 15–20 min)

  An Action can return a failure with useful diagnostics instead of throwing. The run
  should appear as failed and still show the user those diagnostics.

  - [ ] In `src/listeners/dbListeners.ts`, include `run?.results?.status === "FAILED"` when
        deciding which status to persist. Keep the returned data and logs.
  - [ ] Test the persisted status and payload for returned failures. Check that thrown
        errors, worker errors, cancellations and results without a status behave as before.

### Conditional workspace writes (D5)

Use the existing workspace GET and PUT routes. No workspace-server change is required.

- [ ] **2.32a. Read the artifact's ETag and preserve HTTP errors** (`plandev-actions`, 15–25 min)

  Before building, the Action needs the current artifact's exact ETag or confirmation
  that the file doesn't exist. Stop the build if the lookup can't establish either.

  - [ ] Expose numeric HTTP status on workspace errors and keep existing messages.
        Callers shouldn't need to parse error text.
  - [ ] Add a helper to GET the working file's ETag without decoding wasm as text.
        Consume or cancel the body. Keep the quoted token intact.
  - [ ] Test a quoted ETag and confirmed file-not-found. Only the latter returns an absent
        marker. Check that missing ETags, directories, access denial, transport failures
        and ambiguous responses all fail.

- [ ] **2.32b. Support conditional binary writes** (`plandev-actions`, 20–30 min)

  Let an Action upload exact wasm bytes and replace an artifact only if its ETag
  still matches the one the Action read.

  - [ ] Extend `writeFile` to take `string` or `Uint8Array`. Accept `{ ifMatch: etag }` as
        an alternative to the existing boolean argument. Keep create-only as the default.
  - [ ] Reuse `ifMatchHeaders`. Reject blank and wildcard tokens in the conditional option.
        PUT with the original ETag in `If-Match`. Never retry unconditionally.
  - [ ] Check multipart bytes including NUL and non-UTF-8 values, quoted headers, legacy
        string and boolean calls, and propagation of 409 and 412.

- [ ] **2.32c. Align the runtime and example Actions API versions** (`plandev`, 10–20 min)

  The server supplies the running Action's API instance. An example that compiles locally
  should also find the new ETag and write helpers when uploaded.

  - [ ] Choose how to distribute the reviewed version. An npm release needs maintainers.
        A tarball or Git dependency can serve the alpha. Pin it in `action-server`, update
        its lockfile and use that version in 2.33.
  - [ ] Check a clean install, build and existing Action tests. Run a small Action through
        the server that reads an ETag and performs a conditional write.

### Actions and walkthrough

Work in `plandev-examples/examples/actions/` from here. Follow `basic-action` conventions.
Use one `fprime-action` npm workspace with three independently uploadable bundles. Build and
test each new entry point in its own commit. Use the Actions API version from 2.32c.

- [ ] **2.33. Set up the example Actions and read the parcel dictionary** (15–25 min)

  Init, Build and Sync must agree on the dictionary's exact bytes. Hash the same UTF-8
  text that Init and Sync write, preserving whitespace and formatting.

  - [ ] Set up TypeScript, tests and independent bundles in `fprime-action`. Update the
        workspace lockfile and use the Actions API version from 2.32c.
  - [ ] Call `readParcel()`, `readCommandDictionary(command_dictionary_id)` and
        `readDictionaryFile(dictionary_file_path)` in order. Compute SHA-256 over the
        returned string encoded as UTF-8. Never reserialize parsed JSON.
  - [ ] Test missing parcels and dictionaries, invalid JSON and byte preservation.
        Check the package compiles and existing example tests still pass.

- [ ] **2.34a. Find the Build workspace from the Action run** (10–15 min)

  Use the workspace the Action is running in. Looking up its directory grants no
  permission to write there.

  - [ ] Call `actionsAPI.dbClient.query` with `SELECT disk_location FROM sequencing.workspace WHERE id = $1`
        and `[actionsAPI.workspaceId]`. Never accept the id or location as an Action parameter.
  - [ ] Check the Action DB role can read the column. Test the bound id, missing row,
        invalid location and query failure. On failure skip both the toolchain call and the write.

- [ ] **2.34b. Share one toolchain client between Init and Build** (15–25 min)

  Send the toolchain only the inputs it needs. Keep the caller's credentials in the
  Action for workspace API calls.

  - [ ] Send only 2.5's JSON bodies to the two fixed routes at the deployment URL.
        Reject redirects, limit wait times and logs, and validate success bodies before any write.
  - [ ] Check mocked requests for exact payloads and absence of tokens, cookies, role and
        identity headers. Test invalid responses and transport errors.

- [ ] **2.35. Ship the F Prime Init Action** (20–30 min)

  Initialize an empty SeqDev workspace at its root. If an upload fails partway through,
  tell the user exactly which files landed.

  - [ ] Accept a root package name, sequence name and optional profile. Check the root
        through the workspace API. Stop on listing errors or existing user content.
  - [ ] Send the original dictionary to `/init`. Validate every returned path before the
        first write. Use `writeFile` with overwrite false. Never delete or overwrite user
        files to recover.
  - [ ] Test a nonempty workspace, a conflicting write and a mid-upload failure. Document
        how to add a second package and refresh the shared lockfile separately (D16, 2.38).

- [ ] **2.36a. Ship the F Prime Build Action** (20–30 min)

  Build one saved sequence and publish its verified wasm. Report `SUCCESS` with the source
  SHA, output path and wasm SHA-256 only after the workspace accepts the PUT.

  - [ ] Map `src/bin/startup.rs` to `out/startup.wasm`. For a nested package, keep the
        package directory prefix on both paths so duplicate names publish separately.
        Before calling `/build`, capture the ETag or confirmed absence once (2.32a).
        Stop on lookup failure.
  - [ ] Send 2.34a's location, the workspace-relative sequence path and parcel hash.
        Validate the response. Never write after a compile, verification or decode failure.
  - [ ] Publish with the original precondition held by the Action (2.32b, D5). Test both
        create and replace. Never refresh the ETag or retry a conflict.
  - [ ] On conflict return `FAILED` with `PUBLICATION_CONFLICT`, the built SHA, output path
        and a clear message. Keep other errors distinct.
  - [ ] Test both layouts from 2.15a. For `src/bin/startup/main.rs`, read the precondition
        and publish at the package's `out/startup.wasm`. Reject sibling modules before lookup.

- [ ] **2.36b. Test two builds publishing to the same path** (15–25 min)

  If another run changes the artifact during a build, the delayed run must visibly fail
  and leave those bytes intact. Both writes may succeed if the first preserves the original bytes.

  - [ ] Use a test-only override with `ACTION_MAX_WORKER_NUM` of at least 2 (D12, 2.28).
        Pause two runs at a barrier after both read the same ETag. Avoid timing sleeps.
  - [ ] Let one publish changed bytes, then resume the other. Expect 412, a persisted
        failed run with a visible conflict message, no retry and the first output intact.
        Repeat with both seeing no artifact. Expect 409 on the second create.
  - [ ] Cover deletion after lookup, an unrelated save and a source save during compilation.
        Verify each result identifies its source commit.

- [ ] **2.37. Ship the F Prime Sync Dictionary Action** (15–25 min)

  Sync all packages with one workspace API write. An identical dictionary should
  cause no write. No toolchain call or package selection is needed.

  - [ ] Read the current parcel and the workspace root's `dictionary/commands.json` with
        the file's ETag. Report no change if identical. Otherwise replace only that file
        using `ifMatch` (2.32a–b). Return the old and new hashes.
  - [ ] Test changed and unchanged content, a missing project or dictionary and a denied
        write. A parcel with a renamed source file must still use the path in `build.rs`.

- [ ] **2.38. Provide two example sequence packages** (15–25 min)

  Run Init with `flight` at the root. Add `sequences/commissioning` by hand. Give each
  package a `src/bin/startup.rs` with a distinct effect and a shared helper.

  - [ ] Use M1's MathDeployment fixture and avoid the F14 boolean limitation. Add the
        `sequences/*` member glob alongside the first nested package. Refresh the root
        lockfile offline and check both with `cargo check --workspace --locked`.
  - [ ] Build and verify both in the pinned image. Check the artifacts differ. Document
        a reversible edit that breaks just one and confirm the other still builds.

- [ ] **2.39. Run and document the end-to-end walkthrough** (20–30 min)

  A reviewer should be able to start with an empty workspace, build both packages and
  recover from a compile error or dictionary change without losing the last good wasm.

  - [ ] Document F Prime parser setup, parcel creation, building and uploading all three
        bundles and workspace selection. Run Init once, add the second package (2.38) and
        build each. Verify separate output paths and compare both downloaded wasm hashes
        with the reported values.
  - [ ] Break one sequence. Check diagnostics and the intact artifact, then restore the source.
        Switch the parcel to a compatible changed dictionary. Confirm both builds fail
        without writing. Run Sync once, then rebuild both packages.
  - [ ] Check workspace history for the expected generated files and artifacts attributed
        to the caller. Record tested versions, source SHAs, run results and known limitations here.
  - [ ] Review all three M2 PRs. Land the library before runtime and example dependency updates.
        Enable examples only after the service, migration and D6 are in place. Leave editor
        and LSP work for M3.

## Milestone 3: adaptation and LSP

- [ ] Revisit D14 before changing the network or exposing WebSockets. Start rust-analyzer
      through the same launcher under its session uid. Recheck the isolation of Init and
      Build if the toolchain gains another network or a gateway connection.

- [ ] languages: an optional `sequenceFile {workspaceId, path}` on `PhoenixContext`; an optional or no-op
      `commandInfoMapper`
- [ ] languages: the `fprime-rust` adaptation with `@codemirror/lang-rust` highlighting, exposed as
      `getFprimeRustAdaptation({ lspUrl })`
- [ ] Service: design browser authentication, workspace access checks and id resolution for LSP
      before exposing WebSockets. Never trust a browser-supplied disk location. Keep the internal
      Init and Build routes private when adding the browser-facing endpoint.
- [ ] Service: implement the authenticated LSP WebSocket endpoint. Test one rust-analyzer
      per user and SeqDev workspace with the D16 layout. Switch between same-named sequences
      in different packages. Check command completion, macro expansion, navigation to helpers
      and diagnostics after a shared edit or dictionary sync.
- [ ] The bridge sends the root `.vscode` settings plus `check.extraArgs = ["--keep-going", "--locked"]`
      and `cargo.extraArgs = ["--locked"]` (F7, D4). Check whether `rust-analyzer.toml` can carry them.
- [ ] Service: lease a separate D1 uid/gid and private target for each rust-analyzer session.
      Benchmark a separate image cache for host checks before enabling it. Never borrow a
      build's writable target. Test session restart, lease cleanup and concurrent Build.
- [ ] Service: rust-analyzer lifecycle over the mount: `files.watcher = "server"` (inotify), access
      recheck, reload member changes and end sessions when the workspace disappears or moves
- [ ] languages: LSP client (`@codemirror/lsp-client`): completion, diagnostics, document sync, readiness
      status
- [ ] ui: pass `sequenceFile`; recreate and dispose extensions when the file switches; readiness
      indicator
- [ ] ui: let the adaptation loader accept `outputs: []` (the sequence editor already handles it)
- [ ] Examples: thin adaptation config and bundle

## Milestone 4: validation

- [ ] Concurrent-user isolation, restart behavior, cleanup on cancel and disconnect
- [ ] Regression check: SeqN and AMPCS authoring, existing Actions
- [ ] Mission dictionary validation (no dictionary available yet; MathDeployment for now)
- [ ] Re-measure rust-analyzer memory, check cost and snapshot cost with a large dictionary
- [ ] Native amd64 validation
- [ ] PR boundaries, merge order, final report

## Decisions

| # | Decision | Status |
|---|---|---|
| D1 | Integrity-first subprocess isolation. Node supervises jobs with six capabilities (four, plus two from D15). Each job or LSP session gets a distinct temporary uid/gid. | Agreed for alpha on 2026-12-14. Runtime checks pending. |
| D2 | The toolchain reads the workspace store through a read-only mount of the `workspace_file_store` volume; it never writes to it. Writes (init files, build artifacts) go through Actions and the workspace API. Supersedes "API only, never a mounted volume" (2026-12-14). | Accepted. Access-control trade-offs accepted. |
| D3 | `cargo check` diagnostics run on save, as in VS Code. Unsaved text is never written to disk in the toolchain. | Chosen |
| D4 | Each build uses a fresh snapshot of one commit and a fresh target seeded from read-only precompiled external dependencies in the image. Discard the writable copy after the build. Test one rust-analyzer per user per SeqDev workspace with a private session target (D16, M3). Keep `Cargo.lock` current and use `--locked`. | Option 1 selected for alpha. Validate Cargo reuse and cost in 2.23. UID allocation follows D1. |
| D5 | Conditional binary publication through `plandev-actions`. Match the original artifact ETag or create only. Conflicts fail the Action. | Agreed for alpha on 2026-12-14. No publication counter required. |
| D6 | action-server treats a returned `status: 'FAILED'` as a failed run | Approved |
| D7 | Milestone 1 is the 7 local steps above | Adopted |
| D8 | Parser changes only for a failing input | Adopted |
| D9 | binaryen `version_132`, matching fprime-wasm 0.1.10's CI; drop the step when moving to fprime-wasm 0.2, which embeds 133 | Approved |
| D10 | Milestone branches off `feat/fprime-rust-alpha` per repo; PRs into the alpha branch | Adopted |
| D11 | Stay on fprime-wasm 0.1.10 with two `fprime_macros` patches; move to 0.2 soon after it is final, tracking what changes in "Moving to fprime-wasm 0.2" | Approved |
| D12 | Ship the alpha with one Action worker (`ACTION_MAX_WORKER_NUM` 1). Build the toolchain service and F Prime Actions for concurrency anyway, and test them with at least 2 workers. Multi-worker Actions in general need attention outside the F Prime work. | Decided 2026-12-15 |
| D13 | Node supervises one sandboxed `fprime-project-build` worker per Build. Python owns Git through verification. | Agreed 2026-12-16. Pipe details proposed below. |
| D15 | Give the Node supervisor `DAC_OVERRIDE` and `FOWNER` so it cleans up job scratch directly and spawns in the job directory. No cleanup helper, no launcher `--cwd`. Trade-off: no defense against bugs in trusted supervisor code touching job files; workspace and image stay read-only, jobs keep zero capabilities and distinct uids. | Decided 2026-12-16 (2.11b) |
| D14 | Use a Python launcher. Retain Docker's default seccomp and defer an additional per-job filter for deployments accepting the access described below. | Accepted 2026-12-16: jobs may keep IP sockets and local reachability (2.8a). Host access closed with an isolated gateway. 2026-12-21 (2.21): no caller authentication; any process on the toolchain network, running jobs included, may request Init and Build. 2.26 must keep Build safe under that (a job can name any workspace). |
| D16 | Init makes the SeqDev workspace root both a Cargo workspace and a sequence package. Optional nested packages share the same dictionary crate and can share helpers. Keep Cargo bin discovery per package and select by `sequencePath`. | Agreed for alpha. See [the layout](#shared-dictionary-and-sequence-packages-d16) and F19. |

## Findings

- **F1. wasm-opt in fprime-wasm 0.1.10.** The project's generated `.cargo/wasm-link` runs `wasm-opt`
  from the PATH on release links. Without it, it warns and leaves the module unoptimised: 174 bytes
  instead of 145 for a two-command sequence, and the build still passes. Bundling arrived in fprime-wasm#22
  (0.2.0-rc.2+, binaryen 133), which never uses the PATH. The `wasm-opt` crate is now at 0.133.0, so the
  prototype's "crate is binaryen 116" reason is outdated.
- **F2. fprime-wasm 0.2** (rc only; 0.1.10 is the latest stable) removes the `wasm` feature gate
  (fprime-wasm#24): `#[fprime_main]` emits a host entry stub, and `init` writes no `[[bin]]` or
  `[features]` (asserted by its own tests in `src/scaffold/plan.rs`). Our host-stub patch is that macro
  change, backported. Read from the 0.2.0-rc.7 source, not built.
- **F3. What `fprime-wasm init` generates.**
  - Files: `.cargo/config.toml`, `.cargo/wasm-link` (the linker wrapper, which needs its executable bit),
    `.gitignore`, `.vscode/{extensions,settings}.json`, `Cargo.toml` (with a `[[bin]] startup` entry that
    has `required-features = ["wasm"]`), `README.md`, `build.rs`, `dictionary/<name>.json`,
    `sequencer.toml`, `src/lib.rs`, `src/bin/startup.rs` (a `todo!()` body), `tests/startup.rs`.
  - 13 files, 281 KB, 244 KB of which is the dictionary.
  - It generates no profiles and no `Cargo.lock`.
  - The workspace reserves `.gitignore`, `.gitattributes` and `.gitmodules`.
  - CLI subcommands: `init`, `add`, `build`, `test`, `verify`.
- **F4. Read-only project.** `cargo check` as an unprivileged user, with its own `CARGO_TARGET_DIR`, works
  on a read-only project and writes nothing into it if `Cargo.lock` exists. Without the lockfile it fails
  with `Permission denied`.
- **F5. Git-backed workspace (develop).**
  - `WorkspaceGitService` owns all mutations: a per-workspace lock, then a commit before success.
  - Every Action write is an ordinary commit by the invoking user.
  - Edit protection is in place: an ETag on GET, `If-Match` on save, and `412 SAVE_CONFLICT` with a
    conflict modal. Open clean files are not live-reloaded.
- **F6. Action failure status.** `ActionResult.status` is typed `'FAILED' | 'SUCCESS'`, but
  `action-server/src/listeners/dbListeners.ts:124` ignores it, so a returned FAILED shows as success.
- **F7. A broken sequence.**
  - Each `src/bin/*.rs` is its own crate. `build -- --bin c` passes while other bins are broken, but a
    plain `build` fails.
  - A crate-wide `cargo check` stops scheduling after the first failing bin, so other bins' errors can go
    missing. `--keep-going` fixes this.
  - Errors in shared code (lib, `build.rs`, `Cargo.toml`, profiles) break every dependent sequence.
- **F8. Check cost** (41 bins, 4 CPUs, MathDeployment). Unchanged bins are skipped, so a crate-wide check
  after a one-bin edit took 37 ms against 34 ms for `--bin`. After a `lib.rs` edit: 244 ms against 98 ms.
  A cold check takes about 12 s. Per-target checking isn't worth the cost to VS Code parity. Re-measure
  with a large dictionary.
- **F9. Actions API** (`plandev-actions` 1.4.0). It has `readParcel`, `readDictionaryFile` (the original
  file), `listFiles`, `readFile` (text) and `writeFile(name, contents: string, overwrite)`. A
  `Uint8Array` works at runtime. The 1.4.0 `readFileWithEtag` helper decodes the body as text.
  `writeFile` lacks an `If-Match` option and workspace HTTP errors expose status in the message.
  Steps 2.32a–c address these limitations.
- **F10. Dictionary parser.** develop's F Prime parser is selected by `DICTIONARY_PARSER_PLUGIN`. The
  prototype's parser additions (telemetry, parameters) aren't needed for Rust.
- **F11. File extensions.** develop has no `.rs`, `.toml` or `.wasm` entries. The next migration is 42.
- **F12. UI hook.** The editor already calls `adaptation.input.getEditorExtension(phoenixContext,
  resources)`. The generic additions are the file identity in the context, the lifecycle when files
  switch, and status.
- **F13. Command-hygiene bug.** Generated command functions call `command(..)` unqualified
  (`fprime_macros/src/command.rs:64`), so an argument named `command` shadows it: `E0618`. Unfixed through
  0.2.0-rc.7. Upstream's only test dictionary is a curated Ref fixture without FileManager, so it never
  triggers there. Not yet reported upstream. Renaming the argument in the dictionary also works (argument
  names aren't on the wire, the wasm is identical), but we patch the crate instead.
- **F14. `true` is sent as `0x01` in 0.1.10** (fprime-wasm#27). F Prime expects `FW_SERIALIZE_TRUE_VALUE`
  (`0xFF`) and refuses anything else with `FORMAT_ERROR`, so any command with a `true` bool argument is
  rejected on board; `false` works. Fixed in 0.2.0-rc.7 (#29, touches `fprime_core` and
  `fprime_dictionary`). Not backported: a known limitation of the alpha until we move to 0.2.
- **F15. Stock 0.1.10 projects fail rust-analyzer's host check.** `init` sets
  `rust-analyzer.cargo.features = ["wasm"]` with no target, so the `[[bin]]` gate is open on the host and
  `cargo check --bins --features wasm` fails on every sequence. The host-stub patch fixes this too. Whether
  rust-analyzer's own flycheck runs exactly that command is for Step 7 to confirm.
- **F16. Where profile findings show up.** Errors are a `compile_error!` from the macro expansion, and
  `rust-analyzer diagnostics` (its native analysis, no `cargo check`) reports them as `macro-error` at the
  offending node, reading the profile file from the project. Warnings are uses of a `#[deprecated]` const
  (stable Rust's only way for a proc macro to warn), which rust-analyzer's own analysis doesn't report:
  they come only from `cargo check`. So under D3, profile errors can show while typing, warnings only on
  save. Not yet checked: whether rust-analyzer re-expands after a profile file changes.
- **F17. The workspace store on disk** (workspace-server source). Each workspace is
  `WORKSPACE_STORE/<disk_location>`, a non-bare Git repo on `main` with `.git` inside; `disk_location` is in
  `sequencing.workspace`. Alongside user files: `.seqdev/` (temp files, recovery; git-excluded) and
  committed `.<name>.meta.seqdev` sidecars. Saves, uploads, revision restores and moves are temp + atomic
  rename; copies are in-place `Files.copy`; directory moves are `renameTo`; rollback and recovery rewrite
  many files. Every mutation commits under a per-workspace in-process lock; reads take no lock. The server
  runs as root with the default umask, so files are 0644 and readable by sandbox uids. Symlinks can't be
  created and are refused in paths, listings and the index.
- **F18. Toolchain on a read-only mount** (`:ro` named volume, uid 1000, `--network none`):
  - Pass: `cargo check`, `fprime-wasm build`/`test`/`verify`, `rust-analyzer diagnostics`, and
    `fprime-project-build --out` elsewhere, all with `CARGO_TARGET_DIR` set. Root can't write either.
  - Fail with `EROFS`: no `CARGO_TARGET_DIR` (cargo tries `<project>/target…`), and
    `fprime-project-build` with the default `out/`.
  - `Cargo.lock` missing or stale: plain cargo tries to write it and fails with `EROFS` or `Permission
    denied`; with `--locked` it refuses cleanly ("cannot update the lock file … because --locked was
    passed").
  - `git -c safe.directory=… archive HEAD` works on the read-only repo and leaves out uncommitted changes.
    Rebuilding from a fresh snapshot path took under 1 s (MathDeployment; re-measure with a large
    dictionary).
- **F19. Shared dictionary trial (D16).** With the patched 0.1.10 crates and MathDeployment,
  two packages built distinct `startup.wasm` files in separate locked, offline Cargo builds.
  Both called one shared helper. Host `cargo check --workspace` passed. Removing the root
  `FPRIME_DICTIONARY` setting broke macro expansion. Native verification and the
  `restrict` profile passed in 2.20. A follow-up built different verified modules from
  `src/bin/power.rs` and `sequences/commissioning/src/bin/power.rs` with private targets.
  Rust-analyzer remains to be tested.

## Design (for the Milestone 2 review)

### Shared dictionary and sequence packages (D16)

Init puts the starter in `src/bin/<sequenceName>.rs`. A mission can add packages by
subsystem or phase later. Build still uses the nearest manifest (2.15a) and the selected
path, regardless of package directory names or whether the root has a `[workspace]` table.

- **Root manifest.** `crateName` names the root `[package]`. In the same `Cargo.toml`, set
  `resolver = "3"` and `members = ["dictionary"]` under `[workspace]`. The root package is
  already a member. Declare `mission = { path = "dictionary" }` in `[workspace.dependencies]`.
  Keep one root `Cargo.lock`, release profile, `.cargo/` and `.vscode/`. Use `--workspace`
  to check all members since a plain `cargo check` at the root selects the root package.
- **Shared crate.** In `dictionary/`, the `mission` crate owns `commands.json`. Its `build.rs`
  calls `fprime_build::generate("commands.json")`. Keep the generated `src/lib.rs` exports
  and add `pub use fprime_core;`. Helpers can live here (`pub mod helpers;`) or in a
  separate library dependency.
- **Macro input.** The crate's build script sets the dictionary path only for its own
  compilation. In the root `.cargo/config.toml` under `[env]`, set
  `FPRIME_DICTIONARY = { value = "dictionary/commands.json", relative = true, force = true }`
  so the sequence macros read the same file from the snapshot or live LSP tree.
- **Sequence packages.** Each declares `mission.workspace = true` under `[dependencies]`
  and the 0.1.10 `wasm` feature. Sequences import `use mission::*;`. Each package keeps
  its own `sequencer.toml`, restriction profiles and tests alongside its manifest. If all
  targets move out of the root, remove its package-specific sections to leave a virtual workspace.
- **Adding packages.** When adding `sequences/commissioning/Cargo.toml`, change the root
  members to `["dictionary", "sequences/*"]`. Cargo rejects the glob if it has no matches.
  Even with unchanged dependencies, adding a member can invalidate the lockfile. Confirm
  the stale-lock failure, then run `cargo generate-lockfile --offline` at the root in a
  writable copy using the pinned image. Review and upload both manifests, the lockfile
  and the new package files. Keep Build and LSP locked. A future Action could automate the refresh.

### Subprocess isolation (D1)

#### Threat model and priorities

Deployment administrators and Action authors are trusted. Treat workspace contents as untrusted,
including `build.rs`, procedural macros, Cargo configuration and the linker wrapper. Prevent
accidental damage and interference from misbehaving code, and account for malicious contributors.

| Priority | Alpha requirement |
|---|---|
| Workspace integrity | Only the workspace service may persist workspace changes, using the caller's permissions. The entire workspace volume is intentionally readable by jobs. |
| Build integrity | Concurrent jobs must not modify each other's inputs, tools, caches or outputs. Never reuse writable project state across builds. |
| Infrastructure integrity | Keep credentials and privileged descriptors away from project code. Keep tools and the image cache read-only. Restrict network reachability at the container boundary under D14. |
| Availability | Allow heavy parallel builds. Bound runaway work at the container and job levels. Temporary contention is acceptable. |

A pinned Git archive identifies the chosen source tree. A build script can still read live files
elsewhere under `/ws`. The alpha makes no guarantee that every input came from that commit.
D5 protects publication of the output file across concurrent builds.

#### One Build, from request through cleanup

1. **Action.** Resolve the workspace location, parcel hash and output path. Capture the output
   precondition (D5), then send the three fields in 2.5 over internal HTTP. The Action retains
   the precondition, caller's token, role and database connection.
2. **Node supervisor.** Validate the request, lease a unique non-root uid/gid and create the
   job directory. Node runs as container root with the six capabilities below. Keep network
   listeners, client sockets and credentials out of child processes.
3. **Launcher.** Node starts one process group under the leased uid/gid with an allowlisted
   environment and pipes, in the job directory. The isolated Python launcher verifies
   identity and inherited protections, applies limits and execs the worker in place. No additional launcher calls between build stages.
4. **Python worker.** `fprime-project-build` pins the commit, reports its id, extracts that
   archive, finds the package and checks the shared dictionary. It seeds a private target, builds
   the selected sequence offline and verifies it. The worker streams logs and returns the
   bounded verified module. See D13 below.
5. **Cleanup on every exit.** On completion, error, timeout, abort or disconnect, stop remaining
   job processes before cleanup. Use the process group for cancellation and check for survivors
   under the leased uid. Group exit alone does not establish that the uid is idle. Once no
   process of the uid remains, Node removes the directory's contents without following
   symlinks (D15), then the directory itself. Confirm no processes or writable state remain before reuse.
   If uncertain, quarantine that lease. Restarting Node alone does not establish a clean slate.
6. **Return and publish.** Node checks the worker result and exit status, maps diagnostics
   and returns success only after teardown. Only the Action publishes through the workspace
   API with the precondition from step 1. A rejected write fails the run.

Init follows the same lifecycle with scratch-only generation. In M3, each rust-analyzer session
holds its own lease until teardown. Allocate from an in-memory pool, independent of usernames.
A new job gets its own lease even for the same caller or project. No persistent user mapping.

#### Container and launcher policy

For M2, only the Action server shares the toolchain's private internal network. The Node
supervisor handles HTTP. Publish no toolchain ports. Mount `/ws` read-only and provide bounded
writable scratch. Start the supervisor with these Compose settings.

```yaml
user: "0:0"
read_only: true
init: true
ipc: none
security_opt:
  - no-new-privileges:true
cap_drop: [ALL]
cap_add: [SETUID, SETGID, CHOWN, KILL, DAC_OVERRIDE, FOWNER]
```

| Supervisor capability | Purpose |
|---|---|
| `SETUID` | Start a child under its leased uid. |
| `SETGID` | Set its gid and clear supplementary groups. |
| `CHOWN` | Hand a newly created scratch directory to the job. |
| `KILL` | Signal jobs running under other uids for cancellation and cleanup. |
| `DAC_OVERRIDE` | Spawn in a 0700 job directory and delete what the job left, whatever modes it set (D15). |
| `FOWNER` | Delete entries in sticky directories the job created (D15). |

D15 replaced the job-uid cleanup helper: Node cleans up after the job's processes are gone, deriving
paths only from leases it holds. That gives up a defense against bugs in Node itself touching job
files; the root filesystem and `/ws` stay read-only. The worker sends results over a pipe. If
cleanup fails, quarantine the lease and report the failure.

#### Proposed alpha boundary (D14)

- **Launcher.** Run a small trusted Python script from the read-only image. Node switches
  identity before interpreter startup. `-I -S` limits startup imports. The script verifies
  the drop and limits resources. The OS enforces permissions. Keep project parsing, Git
  and compilation in the worker. M3 can exec rust-analyzer directly from the launcher.
- **Docker.** Keep Docker's default seccomp filter and `no-new-privileges:true`. Never set
  `seccomp=unconfined`. The no-new-privileges flag prevents setuid, setgid and file capability
  gains on exec. It does not revoke existing privileges. D14 adds no per-job syscall filter.
  Separate uids and capability removal carry the cross-job process checks. There is no
  blanket denial of tracing, memory calls or socket creation within a job.
- **Residual access.** Jobs share the network namespace. They can open listeners and contact
  localhost (including Node), other listening jobs and the Action service. The network's
  `isolated` gateway mode (Engine 28+) gives it no host address, so host services are out of
  reach. Cargo offline mode does not constrain user code.
  The internal network limits direct egress. It does not authenticate clients. Keep host
  control sockets out of the container. Never infer a trusted Action from a local address.
- **Review condition.** Validate all requests, keep workspace writes and credentials in the
  Action, and check reachable services independently enforce authorization for privileged
  operations. If only the Action may trigger work, authenticate that caller or isolate
  job networking before enabling the routes. If zero IP access is required, retain a
  per-job filter or equivalent isolation. Revisit on topology, trust or runtime changes.

#### Resource policy

- Make container memory and PID ceilings generous and configurable. Allow substantial CPU
  parallelism and make the CPU ceiling configurable. Size scratch for concurrent builds.
- Give builds a generous configurable timeout and set a generous process limit per job uid
  (`RLIMIT_NPROC`). Disable core dumps with `RLIMIT_CORE`. Bound captured output independently. Leave `RLIMIT_FSIZE` unset
  initially and revisit it if measurements show a need.
- Measure representative workloads before fixing deployment defaults. Skip per-user quotas,
  fairness scheduling and request rate limits for alpha. Deliberate denial-of-service
  resistance is outside scope.

#### Alternatives and limitations

- **Rejected.**
  - bubblewrap, nsjail and firejail need namespaces, which means a weaker seccomp profile or
    `CAP_SYS_ADMIN` inside Docker.
  - setpriv plus prlimit alone would still need job identity and capability validation.
  - A container per build is out of scope.
- **Limitations.** Jobs share the kernel. Unix sockets remain available. Node holds the six
  supervisor capabilities. A saturated container can delay unrelated jobs.

### Build worker pipes (D13, proposed for review)

Use the existing standard streams. No worker HTTP endpoint, extra descriptor or manifest
in job-writable scratch. The 2.5 Action payloads stay unchanged.

- **Input.** Node invokes the image's `fprime-project-build` without arguments through 2.10b. Write one
  bounded JSON object to stdin and close it. Send `repo` (the path Node resolved in 2.14),
  `sequencePath` and `dictionaryHash`. Python derives all writable paths from the fresh cwd.
- **Result.** Reserve stdout for newline-delimited JSON. After resolving Git, Python flushes
  `{"commit":"<full object id>"}` before extraction or compilation. Node validates and records
  that id once. Expect one final record, either `{"wasmBase64":"…"}` after verification or
  `{"error":"…","message":"…"}` using a known 2.5 error code. A failure before pinning sends
  just the error. A later failure cannot replace the stored id. Tool children must never
  inherit the result stream as stdout.
- **Logs.** Consume Git data privately in Python. Forward compiler output and other tool
  messages to stderr. Node drains it concurrently, translates diagnostics and bounds the
  retained log. Treat log text as data, never as a status, file path to open or source id.
- **Acceptance.** Treat worker output as untrusted. Bound records before parsing and check
  the encoded and decoded artifact sizes. Require exactly one valid pin and success record,
  complete stdout, a zero exit and successful cleanup. Discard bytes on any failure. The
  recorded id identifies the selected tree. It cannot attest to every input used by user code.

### Workspace access over a read-only mount (D2–D4)

- **The mount.** `workspace_file_store` at `/ws`, `:ro`, in the toolchain container. A workspace is
  `/ws/<disk_location>`, a normal Git repo with `.git` inside (F17). The Build Action resolves
  its run's workspace id using its existing DB connection. The toolchain validates the relative
  location, reads the repo directly and discovers the project in the pinned snapshot. Init
  works entirely in scratch. Neither M2 route calls the workspace service or connects to the DB.
  Actions use the caller's authorization for workspace writes. Browser LSP access is separate (M3).
- **What the workspace server does to the tree** (F17): content saves are temp file + atomic rename, one
  file at a time; copies are written in place; a directory move is a rename; rollback and crash recovery
  rewrite many files. Every mutation commits under a per-workspace lock, so when idle HEAD equals the
  tree, but reads take no lock: a reader can see a half-applied multi-file mutation, and a file being
  copied can be read partly written.
- **Build: from a snapshot of HEAD, not the live tree.**
  - Inside `fprime-project-build`, resolve `HEAD` once, report the id to Node and stream
    `git archive <sha>` into fresh scratch. Locate the package and check the shared dictionary there.
    Compile and verify in the same job. Node returns the recorded sha and owns cleanup (D13).
  - **Option 1 for alpha.** Compile external dependencies once when building the image. Copy
    them into each fresh target with timestamps intact. Build project code, generated dictionary
    bindings and the selected sequence locally. Never copy user output back into the image cache.
  - The old shared-target experiment took about 600 ms warm versus 4.4–5.3 s cold on MathDeployment.
    Those figures exclude copying the dependencies (previous estimate 99 MB). Measure the new
    approach before relying on that speedup.
  - Git needs `-c safe.directory=<repo>` (the store is root-owned) and reads the repo without writing.
  - The build is refused if the shared dictionary's SHA-256 differs from the parcel's. The response carries
    the wasm, log, diagnostics and commit id; the Action writes the result.
  - D1 assigns distinct uids to concurrent builds and LSP sessions. Private targets avoid
    collisions in scratch. D5 guards the shared workspace output when the Action publishes.
- **Init.** The service generates the Cargo workspace in scratch. The Action writes the files
  to an empty workspace through the workspace API.
- **Sync Dictionary.** The Action updates only the shared `dictionary/commands.json`.
- **LSP.**
  - Test sharing one rust-analyzer across packages for each user and SeqDev workspace.
    It reads the mount directly. Reuse its private target until the session ends, then delete it.
  - Unsaved text reaches it through `didOpen`/`didChange` only (D3). Saves arrive as file changes on the
    mount: `files.watcher = "server"` has rust-analyzer watch with inotify, which sees the workspace
    server's renames on a shared local volume. Verify on Docker Desktop and on Linux.
  - A check that runs during a multi-file mutation can see a mixed tree; the next change re-checks. As in
    VS Code with files changing on disk.
  - Access is re-checked with the user's token on reconnect and periodically; a 401 or 403 ends the
    session. A deleted or moved workspace ends it too.
- **Preventing writes to the mount, and what a stray one does.** The mount is `:ro`, so a write fails with
  `EROFS` instead of landing in a workspace; nothing is corrupted, the command fails (F18). Each known way
  to try is closed up front:
  - `target/`: `CARGO_TARGET_DIR` is always set, in the spawn environment allowlist. It overrides any
    `target-dir` a project's `.cargo/config.toml` sets.
  - `Cargo.lock`: Build and rust-analyzer's `check.extraArgs` and `cargo.extraArgs` use `--locked`.
    Report a missing or stale lockfile and explain how to refresh it (D16).
  - `out/`: the Python worker uses a fresh output directory in scratch.
  - Init writes only in scratch.
  - A startup probe writes to the mount and requires `EROFS`, so a deployment that mounts it read-write
    fails fast instead of risking stray writes. (Were one to land anyway, the workspace server treats
    untracked drift as external, moves it to `.seqdev/recovery` and restores HEAD on the next mutation:
    noisy, not silent.)
  - The service maps `EROFS` and the `--locked` errors to a plain message; neither is a service fault.
- **Concurrent edits.** Another user's save reaches your rust-analyzer as a file change. Your own save goes through the existing edit protection.
- **Single replica.** The workspace server's mutation lock is in-process. Keep one workspace
  server replica for the alpha.

### Publishing a verified wasm (D5)

The Build Action observes the destination **before** starting the build. The workspace server
checks the precondition under its existing mutation lock as part of the write. A second GET
immediately before publishing cannot replace that check.

| Output at the initial GET | Publish through the workspace API | Conflict |
|---|---|---|
| Existing artifact with ETag | PUT with `If-Match` set to that exact ETag | 412 if the bytes changed or the file was removed |
| Confirmed absent | PUT with `overwrite=false` and no `If-Match` | 409 if a file appeared |
| Unknown state or missing ETag on an existing file | Stop before invoking the toolchain | Report the lookup failure |

On either conflict, keep the current artifact untouched and report `FAILED` (D6). Never refresh
the ETag and retry, force an overwrite or silently report success. For example, the run could report

> Build and verification succeeded, but publication failed because the output changed during
> the build. This run did not publish `out/startup.wasm`. Review the current file and rebuild.

The ETag hashes the file bytes. Rewriting identical bytes or restoring the original bytes
leaves a matching token. The alpha accepts this and does not require a unique winner, a
publication counter or a workspace-wide HEAD check. Two builds producing the same new bytes
can still conflict if the first changed the original ETag.

## Moving to fprime-wasm 0.2

We stay on 0.1.10 until 0.2.0 is final (seven rcs from 2026-11-20 to 2026-12-09, several changing the build
output), but expect to move soon. Keep this list current: add anything a step builds that 0.2 changes.
Checked against 0.2.0-rc.7 source and release notes, not built.

- **Drop:** the host-stub patch (F2), the binaryen step (D9; 0.2 bundles `fprime-wasm-opt` 133), and any
  `[[bin]]` removal in the init entry point (Step 6; 0.2's `init` writes none).
- **Keep:** the command-hygiene patch (F13), unless upstream fixes it first.
- **Gained:** the bool fix (F14).
- **Re-vendor:** new `vendor-manifest` lock at `=0.2.x`; adds `spacewasm_tools` (0.8, an rc as of
  rc.7), `wasmparser` and the per-platform `fprime-wasm-opt-*` crates. Re-run the Step 2 and 3 checks.
- **Target F Prime version:** `init --fprime-version <X>` picks the on-board interpreter (4.4.x →
  spacewasm 0.7.1, 4.5.0+ → 0.8.0) and is stored as `[env] FPRIME_VERSION` in `.cargo/config.toml`. The
  default is the newest it knows (4.5.0), which is unreleased as of 2026-12-10 (latest F Prime is 4.4.2), so
  we must pass it explicitly, from the deployment or the dictionary's `frameworkVersion`.
- **Generated project:** no `.cargo/wasm-link` (Cargo's linker is `fprime-wasm` itself, so no executable bit
  to preserve, F3); no `[features] wasm`, so the `.vscode` `rust-analyzer.cargo.features` setting likely
  goes too; F3's file list needs redoing.
- **Build output:** release links write a `<seq>.sym` beside each `.wasm` (debug info, keyed by a hash of
  the code section), and the flight `.wasm` gets a CRC custom section (fprime-wasm#28). Anything that
  collects or hashes build outputs must expect both.
- **CLI:** `symbolize` is renamed `backtrace`; new `transform` and `link` subcommands.
- **`fprime-project-init` (Step 6):** update the manifest split (0.2 no longer generates `[[bin]]`),
  pass `--fprime-version`, and re-check the `todo!()` starter and `.gitignore` handling against 0.2's
  templates.
- **`fprime-project-build` (Step 7):** return `<name>.sym` alongside the verified module,
  and re-check `verify`'s arguments and exit status. The CRC section changes every artifact's bytes, so
  re-take any recorded hashes.
- **Build response (D13 and Step 2.5):** the worker result and `BuildSuccess` will need `symBase64` beside
  `wasmBase64`, and the Build Action writes both.
- **Restriction profiles (Step 5):** change the tag in `PROFILES_URL`. The three files at `v0.2.0-rc.7` are
  byte-identical to 0.1.10's, so the checksums stay.

## To revisit

- [ ] Workspace store on a remote or network filesystem: inotify across hosts doesn't work, so
      rust-analyzer would need polling or a client-side watcher (D2)
- [ ] D14 — revisit per-job network and process filtering before expanding service access
      or using a different container runtime. Check the deployed profile and exposed peers.
- [ ] Post-alpha (D1) — evaluate moving privileged operations out of the HTTP-facing Node
      service into a smaller supervisor. Revisit stronger process containment and isolation of
      builds from live workspace reads if stricter reproducibility is needed.
- [ ] Post-alpha (D1) — review resource measurements before adding file-size limits, per-user
      fairness controls or stronger denial-of-service protection.
- [ ] Move to fprime-wasm 0.2 (see "Moving to fprime-wasm 0.2")
- [ ] Parser selection: an env var vs. auto-detecting F Prime and AMPCS (decide at deployment)
- [ ] Pin the base image by digest instead of tag?
- [ ] Action server concurrency in general, outside the F Prime work: what needs fixing before
      PlanDev runs more than one Action worker. Then raise the alpha's limit of 1 (D12).
