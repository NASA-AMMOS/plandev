# F Prime Rust Sequencing Alpha: Plan and Progress

The working plan for the F Prime Rust sequencing alpha across plandev, plandev-ui,
plandev-sequence-languages, plandev-actions and plandev-examples. It is built as small commits,
each reviewed in 10–30 minutes. Each commit leaves the build and tests green.

**Keep this file current.** After every commit or review pass, update the checklists, add any new
decisions or findings, and set "Next up". It is the hand-off between work sessions. This file is for the
alpha branches only; remove it before anything merges to `develop`.

**Next up:** 2.11a. 2.10b (`spawnJob`) built 2026-12-16, uncommitted.
D13 puts the build workflow in Python. D14 uses a standard-library Python launcher and
Docker's default seccomp profile for the alpha. The launcher language and the network policy
are independent decisions. The Compose smoke test in 2.12b is still required.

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
No editor or LSP work here (Milestone 3).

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
A cleanup helper may still run separately. Init and M3 rust-analyzer use their own entry points.

Keep the 2.5 HTTP contract and D5 publication rules. The Build Action still owns the token,
output path and write precondition. Node never opens job files as root. D1 traces a request.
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
    sweep through job-uid helpers, since Node lacks `DAC_OVERRIDE` for 0700 job directories.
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
- [x] **2.10a. Enter scratch after dropping privileges** (`launcher.py`, 10–15 min)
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
    `ENTRY_POINTS` holds the two image scripts; the cleanup helper joins in 2.11b (it doesn't exist yet).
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
- [ ] **2.11a. Cap output and stop cancelled processes** (20–30 min)
  - [ ] Drain both pipes concurrently. For Build, cap machine-readable stdout separately from
        stderr logs (D13). Truncate logs with a marker and keep draining. Reject oversized or
        incomplete results, never truncate them into success. Test a valid result after noisy logs.
  - [ ] One deadline covers the whole job. On timeout, abort or disconnect, stop the group,
        escalate after a grace period and wait for cleanup. Do not wait for pipe EOF before
        stopping surviving children. Clear timers and listeners on every exit.
  - [ ] Exercise noisy, sleeping and child-spawning fixtures. A concurrent job must remain
        usable. Test cancellation, timeout and normal exit with a descendant still running.
- [ ] **2.11b. Clean up before releasing the lease** (15–25 min)
  - [ ] Node runs D1 cleanup even if Python fails before setup or dies mid-archive or during
        compilation. Stop survivors before the separate job-uid cleanup helper runs. Never
        rely on Python's `finally` for lease safety. Test restrictive modes, a symlink to a sibling job,
        a leftover process and failed cleanup. Confirm no unrelated file changes, no early uid
        reuse and no dependency on filesystem permission overrides.
  - [ ] Verify a clean retry gets fresh scratch. Check an interrupted supervisor cannot hand
        a surviving job's identity to a new request.
- [ ] **2.11c. Check concurrent jobs and uid reuse** (15–25 min)
  - [ ] Run two fixtures with distinct leases. Verify neither can modify the other's
        scratch, target or output, or signal the other job. Check that any survivor blocks
        uid reuse. Run a later job on a cleaned lease and check for stale state.
  - [ ] Audit shared writable locations including `/tmp` and `/dev/shm`. A private `TMPDIR`
        is a default, not access control. Remove unnecessary writable mounts where compatible.
        Verify no trusted step consumes shared leftovers. Record remaining exposure.
- [ ] **2.12a. Package the runtime** (`Dockerfile`, 10–20 min)
  - Started with the smoke-test overlay in 2.28 (`d792a1958`): the M1 stage is now `toolchain`; `service-deps` runs `npm ci
    --omit=dev` on `node:24.18.0-bookworm-slim`, and the default `service` stage copies in its `node`
    binary (no npm), `node_modules`, `package.json` and `src/`, runs as `1000:1000`, `CMD node src/main.ts`.
    `.dockerignore` keeps the host `node_modules` out. Checked: M1 init + build of the Ref dictionary's
    starter still pass in the `service` image as uid 1000 and as root. Still open: the launcher, the
    rest below.
    The image keeps `USER 1000:1000` for a plain `docker run`; the Compose overlay sets D1's
    `user: "0:0"`, which is what Node needs to lease uids (2.28).
  - [ ] Copy the root-owned launcher to `/opt/fprime/launcher.py` in the service stage.
        Test the exact interpreter and flags with the image's standard library, Git and M1
        scripts. No new Rust build stage or pip dependency. Keep the opt-in overlay.
- [ ] **2.12b. Smoke-test the runner before the Build worker exists** (15–20 min)
  - [ ] Under the Compose policy, run a fixed test fixture through Node → launcher → Python.
        Have it create private directories, run the M1 MathDeployment init and build offline,
        and report a compile failure too. No Git integration or HTTP Build route needed yet.
  - [ ] Repeat concurrently. Check privilege refusal, 2.8a's deployment assumptions in the
        worker and child, private scratch, read-only mounts, limits, cancellation and cleanup.
        Record peak memory, processes, elapsed time and scratch use. Repeat with the real
        worker at 2.23 and both endpoints at 2.27.
- [x] **2.12c. Retire the Rust reference launcher** (10–15 min; done early, in 2.8d, 2026-12-16)
  - [x] After comparing both launchers, remove only the 2.7 crate and its obsolete CI
        wiring. Retain Python tests, including the root-only cases. Check required CI job
        names before renaming checks. Keep the native Rust toolchain for sequence builds.
  - If 2.12b reveals a discrepancy, compare against the Rust reference at `226b2364f`.
  - Done in 2.8d, before the image tests, on review: parity was shown there, the image never shipped
    the Rust launcher, and every Rust test has a Python counterpart. Removed `fprime-sandbox/` and its
    `.dockerignore` line; the CI job runs only the Python tests. `develop` has no `fprime-sandbox-tests`
    job, so no required check changes. Image verification remains open in 2.12b.

### Workspace access and build inputs

- [ ] **2.13. Check the workspace mount before serving requests** (15–20 min)
  - [ ] At service startup check `/ws` is a mount and try exclusive creation of a unique probe file.
        Require `EROFS`. If creation succeeds, remove only that file and fail startup. Reject
        a missing mount or ambiguous permissions. Keep local M1 commands independent.
  - [ ] Start the image against a disposable volume mounted read-only, writable and absent.
        Only the read-only case may start. Check no probe file remains.
- [ ] **2.14. Resolve the Build workspace on the mount** (`service/`, 10–20 min)
  - [ ] Reuse 2.5's single-name validation. Node checks that the direct child of `/ws` exists
        and is a directory, rejecting symlinks. Pass that resolved path to Python. Do not
        inspect the working tree for the project, run Git in Node or call another service.
  - [ ] Test a valid location, missing directory, file, traversal and symlink. Reject invalid
        locations before running Git. Init needs no workspace location.
- [ ] **2.15a. Find the selected project in Python** (15–20 min)
  - [ ] Add a Python helper that takes a snapshot root and `sequencePath`. Reject absolute
        paths, traversal, reserved segments, symlinks and escapes. Find the nearest ancestor
        `Cargo.toml` within the snapshot and require `src/bin/<name>.rs` relative to it.
  - [ ] Test temporary trees with nested projects, duplicate names, a missing manifest, a
        sibling directory and invalid names. Keep Init file validation with 2.20.
- [ ] **2.15b. Run Python worker tests in CI** (10–15 min)
  - [ ] Extend 2.8d's Python tests with temporary repos and test commands. Use Git and
        the image's Python minor version. Keep native compilation out of this job.
        Check that a failing worker test fails CI.
- [ ] **2.16. Pin one commit in the Python worker** (15–20 min)
  - [ ] Add an internal `--job` entry to `fprime-project-build` behind tests. Read the fixed
        inputs in D13. Set up the private directories under the job cwd. Use explicit
        Git argv with `safe.directory` scoped to the selected repo. Resolve `HEAD^{commit}`
        once and flush the full object id to Node immediately, before any project code runs.
        Fail with `NO_COMMIT` for an empty repo. No success result until 2.22a.
  - [ ] Test a temporary repo, spaces in the location, a dirty tree, missing repo, malformed
        Git output and failed Git commands. Advance the branch after pinning and keep the
        original id. Keep the M1 smoke command working as these helpers land.
- [ ] **2.17. Extract the pinned tree in Python** (20–30 min)
  - [ ] Stream `git archive <sha>` into a standard archive library in the worker. Extract
        only regular files and directories below a fresh source root. Reject unsafe paths,
        links and special entries. Restore execute permission only for `.cargo/wasm-link`.
        Cap expanded bytes and entry count. Use the job deadline. Drain errors without
        blocking, check both Git and extraction, and abandon partial trees on failure.
  - [ ] Find the project with 2.15a in that tree. Test a nested project, traversal, links,
        limits, truncation and a failing archiver. Prove a dirty edit, later save or deletion
        cannot change the snapshot. No fallback to the working tree.
- [ ] **2.18. Check the snapshot dictionary in Python** (10–15 min)
  - [ ] Hash the exact bytes of the selected project's `dictionary/commands.json` with SHA-256.
        Compare to the Action's `dictionaryHash` before starting Cargo. A missing or different
        dictionary returns `DICTIONARY_MISMATCH` naming Sync Dictionary, with the pinned id.
  - [ ] Test whitespace changes, changed parcel, missing dictionary and a later live edit.
        Use a test command to prove a mismatch stops the build before compilation.
- [ ] **2.19a. Precompile external dependencies in the image** (`Dockerfile`, 20–30 min)
  - [ ] Use a trusted dependency-only fixture matching the generated manifest, lockfile, Cargo
        config, features and release target. Build offline with M1's pinned tools, vendor paths
        and patches. Include host build dependencies and proc macros alongside wasm dependencies.
  - [ ] Store the required outputs and Cargo fingerprints in a read-only image directory.
        Check the fixture contributes no reusable project code, generated mission dictionary
        or sequence wasm. Confirm the unprivileged runner cannot change the image copy.
- [ ] **2.19b. Seed a private target in Python** (20–25 min)
  - [ ] Have the worker copy the image cache into its new writable `CARGO_TARGET_DIR` in
        scratch. Preserve timestamps and allow writes to the private copy. Never hard-link
        files to the shared cache. Remove partial copies on error.
  - [ ] Seed two targets concurrently. Modify one and check the other and the image remain
        unchanged. Discard both targets on completion or abort.
        No per-project mutex or shared writable cache. Exercise concurrent real builds in 2.23.

### Init, Build and diagnostics

- [ ] **2.20. Run Init in scratch** (20–25 min)
  - [ ] Use the separate Init entry point as the job uid. Stage the supplied original JSON
        as `commands.json` outside the generated tree. Node validates names and profile
        before spawning. Pass the dictionary on stdin to `fprime-project-init` in job mode.
        Supply explicit crate and sequence names, plus the selected profile if present.
  - [ ] Validate generated paths in the Init job. Allow `.cargo` and `.vscode`, reject absolute
        names, traversal, links and reserved paths. Return bounded relative UTF-8 files over
        a pipe. Include `Cargo.lock`, `.cargo/wasm-link` and profiles. Exclude scratch, target
        and Git internals.
        Test invalid input, generator failure, unsupported file type and successful cleanup.
        Confirm `fprime-wasm init` names `dictionary/<file>` after the input's basename, not the
        crate, so 2.18's fixed `dictionary/commands.json` holds.
- [ ] **2.21. Wire `POST /init`** (15–20 min)
  - [ ] Review D14 before enabling either endpoint. Confirm whether reachable callers may
        request work and enforce that decision for both routes. Keep credentials out of jobs.
  - [ ] Connect 2.5–2.6, generated path validation and 2.20. Generate in scratch without
        reading a workspace. The Init Action checks the destination and writes the files.
  - [ ] Send a real MathDeployment request to the image. Reconstruct the returned project in
        a test directory and check it offline. A failure returns no partial file list.
- [ ] **2.22a. Run the build and verification from Python** (20–25 min)
  - [ ] Connect 2.15a–2.19b in `fprime-project-build --job`. Reuse Step 7 as a function
        on the snapshot. Pass `--locked` to both the selected bin build and `cargo metadata`.
        Remove the stale mutex note. Keep tool output off the worker's result stream.
        Report compile and verify errors separately as `BUILD_FAILED` and `VERIFY_FAILED`.
  - [ ] Read a bounded, regular file from this request's target. Reject links or missing
        output. Run native `fprime-wasm verify` on a fresh staged copy of those bytes.
        Return the same bytes via D13 only after success. Never collect a previous artifact
        or accept an output path from the request. Test a broken sibling, compile error,
        stale lock, missing or oversized module and forced verification failure.
- [ ] **2.22b. Collect the worker result in Node** (`service/`, 15–25 min)
  - [ ] Implement the D13 reader with 2.11a's byte caps. Validate the pin and terminal record
        independently. Retain the pin on subsequent failure. Wait for exit and stream completion.
        A signal, cancellation, invalid response or nonzero exit cannot yield wasm.
  - [ ] Feed split, duplicated, truncated, oversized and out-of-order records, invalid base64,
        misleading tool logs and success followed by a failed exit.
- [ ] **2.22c. Smoke-test one real worker before HTTP** (10–15 min)
  - [ ] Replace the 2.12b test fixture for this check with the Python worker and a disposable
        read-only Git repo. Run the Node runner directly. Check one Build launch, one pinned
        sha, verified bytes, no changes to the mount and clean teardown.
  - [ ] Change only the expected hash and confirm failure before Cargo with the same sha and
        no artifact. Keep this check runnable without an Action server or database.
- [ ] **2.23. Compare copied targets with empty targets** (image regression test, 20–30 min)
  - [ ] Exercise the worker on the same project concurrently with separate leases and targets.
        Then use fresh targets to build A, B, A again from pinned archives.
        Compare each seeded build with an independent cold build, including equal commit
        timestamps, a command edit, a dictionary-only edit and a profile-only rejection.
  - [ ] Require matching bytes or the expected failure. Inspect Cargo's verbose output to
        identify reused dependencies and confirm local project code builds afresh. Measure
        copy time, total elapsed time and disk overhead separately on MathDeployment.
        If reuse fails or outputs differ, use empty private targets while investigating.
- [ ] **2.24. Capture Cargo messages from the same build** (`fprime-project-build`, 15–20 min)
  - [ ] In job mode request Cargo's `--message-format=json` through `fprime-wasm build --`.
        Route tool output to the log pipe (stderr), including verification failures. Keep
        stdout for D13. No second compile or check. Avoid buffering the full compiler output.
  - [ ] Keep human-readable logs bounded when streaming JSON.
        Capture a real warning, compile error and verify failure as small fixtures. Include
        plain-text wrapper output interleaved with JSON and one line split across chunks.
- [ ] **2.25. Translate compiler diagnostics** (`service/`, 15–25 min)
  - [ ] In Node, parse the bounded stderr stream incrementally for `compiler-message` records.
        Map severity, message, optional code and primary span to the 2.5 shape. Use the selected
        sequence path to map project-relative paths back to workspace-relative paths. Preserve a
        useful bounded log for spanless errors, malformed output and native verification.
  - [ ] Test the fixtures from 2.24, nested project paths, oversized records and a message
        without a primary span. Strip private scratch paths. Warnings alone do not fail Build.
- [ ] **2.26. Wire `POST /build`** (20–25 min)
  - [ ] Compose 2.5–2.6, mount resolution, a lease, one Python worker via 2.10b, the 2.22b
        result reader, diagnostics and cleanup. Return 2.5's `BuildSuccess` with the recorded
        sha. Treat local callers as untrusted under D14. Use `errorBody()` for failures.
        Give 2.6's timeout handler the recorded id for a 504 after pinning. Never re-read `HEAD`.
        Test deadlines before and after the pin without sending a second response.
  - [ ] Exercise the HTTP route with test doubles. Cover bad input, missing repo, mismatch,
        compile and verify failure, timeout, cancellation and success. Assert no failed response
        contains wasm and no request leaves its temporary tree behind.
- [ ] **2.27. Exercise both endpoints in the image** (20–30 min)
  - [ ] Test without workspace service, database, tokens or outbound network access. Use a
        disposable read-only Git volume. Run Init, have a fixture writer commit the returned
        files and build a selected bin using the fixture's directory name. Compare the
        response with a Step 7 build of that snapshot. Advance `HEAD` after pinning using a test
        barrier. Check the original sha, bytes and diagnostic paths. Cancel once during Git
        extraction and once during compilation. Check a clean retry in both cases.
  - [ ] Run a failed build after success. Check that only the fixture writer changed the
        mount. Document the Linux image test command and record its result separately
        from the fast unit CI job.

### Deployment and existing PlanDev services

- [ ] **2.28. Add an optional Compose override** (20–30 min)
  - Pulled forward so 2.8a–2.27 are built and tested against the real Compose settings
    (`fprime-toolchain/docker-compose-fprime.yml`; first cut `bb3fcf902`, `d792a1958`; full container
    policy 2026-12-15, uncommitted). `fprime_toolchain` builds the Dockerfile's default `service` target
    (2.12a). No `container_name`, so pd stacks don't collide. Needs the root `.env` (Compose interpolates
    the whole merged file).
    - **Full-stack test rig:** pd stack `fprime-alpha` (slot 11, `--empty`, project `pd-fprime-alpha`)
      on this worktree, with the overlay in its registry `extraComposeFiles`. `pd stack up fprime-alpha
      --build` rebuilds the toolchain image. Toolchain container: `pd-fprime-alpha-fprime_toolchain-1`;
      workspace volume: `pd-fprime-alpha_workspace_file_store`.
    - **Settings now in the overlay:** D1's block verbatim (`user: "0:0"`, read-only root, init,
      no-new-privileges, `cap_drop: [ALL]`, `cap_add: [SETUID, SETGID, CHOWN, KILL]`);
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
  - [x] Attach the toolchain only to a private internal network shared with `plandev_action`.
        Keep the Action server's existing connections, including the workspace service. Set
        `PUBLIC_ACTION_FPRIME_TOOLCHAIN_URL` on the Action service. Publish no toolchain port.
        Name the target Compose file: the root one uses the implicit `default` network and
        `deployment/` uses `plandev_net`. Adding a network drops the implicit `default`, so list
        the existing one explicitly on `plandev_action`.
        Targets the root file; its header says to list `plandev_net` for `deployment/`.
  - [ ] Mount `workspace_file_store:/ws:ro`, provision bounded writable scratch that supports
        build executables, and apply D1's read-only root, capabilities, no-new-privileges, init
        and resource limits. Test merged `docker compose config`, health from the Action service,
        and an offline build. Verify the toolchain has no workspace or DB credentials and
        neither route is exposed through the gateway. Check the base stack stays unchanged.
        All done and checked above except the offline build *through the service*, which waits
        for `POST /build` (2.26/2.27).
  - [ ] Inspect the running supervisor and child under the actual Compose settings. Require
        exactly D1's four effective capabilities on Node and zero on job processes. Run the
        cleanup tests without filesystem overrides. Document configurable defaults and confirm
        a representative heavy build fits. Avoid per-user quotas and request throttling.
        Recheck 2.8a with the actual Node runner, Python worker and Git and Cargo children.
        Test 2.11b–c cleanup and concurrency in the stack. Confirm the leased uid, default
        filtering, internal network and private target. Use 2.12b and 2.23 measurements
        for final defaults.
  - Action concurrency (D12, decided 2026-12-15): the alpha keeps `ACTION_WORKER_NUM` and
    `ACTION_MAX_WORKER_NUM` at 1, so the overlay leaves them alone and one build blocks every other
    Action (a known limitation). The toolchain service and the F Prime Actions are still built for
    concurrent requests. Test the service directly in 2.12b and 2.23. Use at least two Action
    workers in 2.36b via a test-only override or the pd stack's own file outside this overlay.
- [ ] **2.29. Document the service** (`README.md`, 10–15 min)
  - [ ] Give exact build, opt-in startup, smoke test and teardown commands. Document request
        fixtures, environment, limits, logs, scratch lifetime, commit selection and errors.
        Show where writes occur and what the alpha trusts. No real tokens in examples.
  - [ ] Document the Node → launcher → Python workflow, D13 pipes and the 2.22c smoke test.
        Describe D14's remaining network access, required Docker defaults and review triggers.
        Follow the commands from a clean checkout. The M1 CLI is a useful fixture, with no
        separate compatibility commitment.
- [ ] **2.30. Register the file types** (`deployment/`, 15–25 min)
  - [ ] Update `postgres-init-db/sql/tables/ui/file_extension_content_type.sql` and add matching
        Hasura up/down SQL for migration 42 (recheck the next free number on the merge base).
        Map `.rs` to `Sequence`, `.toml` to `Text`, and `.wasm` to `Binary`. Optionally map `.lock`
        and `.md` to `Text` so `Cargo.lock` and `README.md` are viewable instead of Unknown.
  - [ ] Follow the migration bookkeeping convention. Check a fresh DB and upgrade, downgrade,
        upgrade. Preserve existing custom mappings or stop on conflicts. Check all three types
        and an existing `.seq` file in the workspace listing.
- [ ] **2.31. Honor returned Action failures** (`action-server`, 15–20 min)
  - [ ] In `src/listeners/dbListeners.ts`, include `run?.results?.status === "FAILED"` in the
        persisted failure decision. Keep returned data and logs. Preserve thrown errors,
        worker errors, cancellation behavior and existing results without a status.
  - [ ] Test the persisted status and result payload for each path. A returned failure with
        diagnostics must appear as a failed run with those diagnostics still available.

### Conditional workspace writes (D5)

Use the existing workspace GET and PUT routes. No workspace-server change is required.

- [ ] **2.32a. Read an artifact ETag and preserve HTTP errors** (`plandev-actions`, 15–25 min)
  - [ ] Preserve the numeric HTTP status on workspace errors while retaining existing messages.
        Add a helper to read a working file's ETag via GET without decoding wasm as text.
        Consume or cancel the body. Preserve the quoted token exactly.
  - [ ] Return an absent marker only for a confirmed file-not-found response. Fail on missing
        ETag, directory, access denial, transport failure or any other ambiguous result. Test
        each case. Callers must not parse status codes out of error strings.
- [ ] **2.32b. Support conditional binary writes** (`plandev-actions`, 20–30 min)
  - [ ] Extend `writeFile` to accept `string` or `Uint8Array` and an `{ ifMatch: etag }`
        option alongside the existing boolean argument. Keep the default create-only behavior
        and existing boolean calls intact. Reuse `ifMatchHeaders` and reject blank or wildcard
        tokens in the conditional option. Send the original ETag in `If-Match` on the PUT.
  - [ ] Test the multipart bytes including NUL and non-UTF-8 values, quoted headers, legacy
        string calls, and propagation of 409 and 412. Never fall back to an unconditional PUT.
- [ ] **2.32c. Use the same Actions API at runtime and in examples** (`plandev`, 10–20 min)
  - [ ] Pin the reviewed library version in `action-server` and update its lockfile. Use the
        same version in the examples in 2.33. The server supplies the runtime API instance.
  - [ ] Check a clean install, build and existing Action tests. Run a small Action through
        the server to confirm the ETag helper and conditional write are available at runtime.
  - Decide here: how the reviewed library reaches `action-server` and the examples: an npm
    release (outward-facing, needs maintainers) or a tarball or git dependency for the alpha.

### Actions and walkthrough

Work in `plandev-examples/examples/actions/` from here. Follow `basic-action` conventions.
Use one `fprime-action` npm workspace with three independently uploadable bundles. Build and
test each new entry point in its own commit. Use the Actions API version from 2.32c.

- [ ] **2.33. Add the example package and parcel reader** (15–25 min)
  - [ ] Add TypeScript and test setup and update the workspace lockfile. Read `readParcel()`,
        then `readCommandDictionary(command_dictionary_id)` and
        `readDictionaryFile(dictionary_file_path)`. It returns a UTF-8-decoded string; compute
        SHA-256 over that string's UTF-8 encoding, the same bytes Init and Sync write. Never
        reserialize parsed JSON. Configure the bundle build once so each subsequent
        entry point can be uploaded independently.
  - [ ] Test missing parcel, missing dictionary, invalid JSON and byte preservation. Verify the
        package compiles and existing example tests still run.
- [ ] **2.34a. Resolve the Build workspace in the Action** (10–15 min)
  - [ ] Use `actionsAPI.dbClient.query` with `SELECT disk_location FROM sequencing.workspace WHERE id = $1`
        and `[actionsAPI.workspaceId]`. Bind the run's workspace id. Never take an id or location
        from Action parameters. This lookup locates the repo and grants no write permission.
  - [ ] Check the Action DB role can read the column. Test the bound id, missing row, invalid
        location and query failure. On failure, skip the toolchain request and workspace write.
- [ ] **2.34b. Add the shared toolchain client** (15–25 min)
  - [ ] Send only the 2.5 JSON bodies to the two fixed routes at the deployment URL. Keep the
        caller's credentials in the Action for workspace API calls. Reject redirects, bound waits
        and validate success bodies before allowing a write.
  - [ ] Inspect mocked requests for exact payloads and absence of tokens, cookies, role and
        identity headers. Test invalid responses and transport errors. Keep logs bounded.
- [ ] **2.35. Ship the F Prime Init Action** (20–30 min)
  - [ ] Add an uploadable entry point for project folder, crate, starter and optional profile.
        Accept a missing or empty folder. Refuse existing contents and propagate listing errors
        other than a confirmed missing destination. Send the original dictionary to `/init`.
  - [ ] Validate every returned path before writing any file. Use `writeFile` with overwrite
        false. Test a nonempty folder, a conflicting write and a mid-upload failure. Report
        exactly which files landed. Never delete or overwrite user files to recover.
- [ ] **2.36a. Ship the F Prime Build Action** (20–30 min)
  - [ ] Accept one saved sequence path. Derive `<project>/out/<name>.wasm` from it. Before
        calling `/build`, capture the artifact ETag or confirmed absence once via 2.32a.
        Stop on a failed lookup. Keep the precondition in the Action throughout the build.
  - [ ] Send the location from 2.34a, workspace-relative sequence path and parcel hash to
        `/build`. Validate the response. Publish the verified bytes with the saved precondition
        via 2.32b. Follow the D5 table below. No write on compile, verification or decode failure.
  - [ ] Return `SUCCESS` only after a successful PUT. Report source sha, output path and wasm
        SHA-256. On conflict return `FAILED` with code `PUBLICATION_CONFLICT`, the built sha,
        output path and a clear message. Keep other errors distinct. Test both write paths.
- [ ] **2.36b. Reproduce concurrent publication** (15–25 min)
  - [ ] Pause two runs after both capture the same original ETag. Publish changed bytes from
        one, then release the delayed run. Assert 412, a persisted failed run with a visible
        conflict message, no retry and the first publisher's bytes intact. Repeat with both
        observing no artifact and expect 409 on the second create.
  - [ ] Cover deletion after lookup, an unrelated save and a source save during compilation.
        If the first PUT preserves the original bytes, the second PUT may also succeed.
        Use a controlled barrier, never sleeps. Verify each result identifies its source commit.
        Two runs need `ACTION_MAX_WORKER_NUM` of at least 2 in the test setup (D12, see 2.28).
- [ ] **2.37. Ship the F Prime Sync Dictionary Action** (15–25 min)
  - [ ] Take an initialized project folder. Read the current parcel and existing
        `dictionary/commands.json`. Report no change if identical, otherwise replace only that
        file through the workspace API. Return the old and new hashes. No toolchain request.
        Read it with its ETag and replace with that `ifMatch` (2.32a–b), not an unconditional
        overwrite.
  - [ ] Test unchanged, changed, missing project, missing dictionary and denied write.
        Check a parcel whose original filename changed still uses the path in `build.rs`.
- [ ] **2.38. Provide two example sequences** (10–20 min)
  - [ ] Use the MathDeployment fixture from M1. Add two small sequences with different command
        effects and a documented, reversible edit that produces a compile error. Avoid the
        known F14 boolean limitation. Keep invalid source out of the default examples.
  - [ ] Build and verify each with the pinned image. Confirm distinct artifacts and that a
        broken sibling does not prevent building the selected sequence.
- [ ] **2.39. Run and document the end-to-end walkthrough** (20–30 min)
  - [ ] Document how to configure the F Prime parser, create the parcel, build and upload
        the three bundles and select a workspace. Start with an empty destination. Run Init,
        build both examples and compare downloaded wasm hashes to the reported values.
  - [ ] Break one sequence and check failure diagnostics and the intact last good artifact.
        Restore it. Switch the parcel to a compatible changed dictionary, observe mismatch
        with no write, run Sync, then rebuild. Verify the workspace history attributes
        generated files and artifacts to the caller and records the expected changes.
  - [ ] Record the tested versions, source shas, run results and known limitations here.
        Review the three M2 PRs. Land the library changes before the runtime and example
        dependency updates. Enable the examples after the service, migration and D6 are in place.
        Leave the LSP and editor work for M3.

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
- [ ] Service: LSP WebSocket endpoint (auth, one rust-analyzer per user and project, settings from the
      project's `.vscode`). The bridge is rust-analyzer's client, so it sends the settings: always
      `check.extraArgs = ["--keep-going", "--locked"]` and `cargo.extraArgs = ["--locked"]` (F7, D4), which the project's `.vscode` doesn't have. Check whether
      rust-analyzer's own `rust-analyzer.toml` could carry it instead.
- [ ] Service: lease a separate D1 uid/gid and private target for each rust-analyzer session.
      Benchmark a separate image cache for host checks before enabling it. Never borrow a
      build's writable target. Test session restart, lease cleanup and concurrent Build.
- [ ] Service: rust-analyzer lifecycle over the mount: `files.watcher = "server"` (inotify), access
      recheck, end sessions when the project or workspace disappears or moves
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
| D1 | Integrity-first subprocess isolation. Node supervises jobs with four capabilities. Each job or LSP session gets a distinct temporary uid/gid. | Agreed for alpha on 2026-12-14. Runtime checks pending. |
| D2 | The toolchain reads the workspace store through a read-only mount of the `workspace_file_store` volume; it never writes to it. Writes (init files, build artifacts) go through Actions and the workspace API. Supersedes "API only, never a mounted volume" (2026-12-14). | Accepted. Access-control trade-offs accepted. |
| D3 | `cargo check` diagnostics run on save, as in VS Code. Unsaved text is never written to disk in the toolchain. | Chosen |
| D4 | Each build uses a fresh snapshot of one commit and a fresh target seeded from read-only precompiled external dependencies in the image. Discard the writable copy after the build. One rust-analyzer per user per project reads live files with a separate session target. Keep `Cargo.lock` current and use `--locked`. | Option 1 selected for alpha. Validate Cargo reuse and cost in 2.23. UID allocation follows D1. |
| D5 | Conditional binary publication through `plandev-actions`. Match the original artifact ETag or create only. Conflicts fail the Action. | Agreed for alpha on 2026-12-14. No publication counter required. |
| D6 | action-server treats a returned `status: 'FAILED'` as a failed run | Approved |
| D7 | Milestone 1 is the 7 local steps above | Adopted |
| D8 | Parser changes only for a failing input | Adopted |
| D9 | binaryen `version_132`, matching fprime-wasm 0.1.10's CI; drop the step when moving to fprime-wasm 0.2, which embeds 133 | Approved |
| D10 | Milestone branches off `feat/fprime-rust-alpha` per repo; PRs into the alpha branch | Adopted |
| D11 | Stay on fprime-wasm 0.1.10 with two `fprime_macros` patches; move to 0.2 soon after it is final, tracking what changes in "Moving to fprime-wasm 0.2" | Approved |
| D12 | Ship the alpha with one Action worker (`ACTION_MAX_WORKER_NUM` 1). Build the toolchain service and F Prime Actions for concurrency anyway, and test them with at least 2 workers. Multi-worker Actions in general need attention outside the F Prime work. | Decided 2026-12-15 |
| D13 | Node supervises one sandboxed `fprime-project-build` worker per Build. Python owns Git through verification. | Agreed 2026-12-16. Pipe details proposed below. |
| D14 | Use a Python launcher. Retain Docker's default seccomp and defer an additional per-job filter for deployments accepting the access described below. | Accepted 2026-12-16: jobs may keep IP sockets and local reachability (2.8a). Host access closed with an isolated gateway. |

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

## Design (for the Milestone 2 review)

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
   job directory. Node runs as container root with the four capabilities below. Keep network
   listeners, client sockets and credentials out of child processes.
3. **Launcher.** Node starts one process group under the leased uid/gid with an allowlisted
   environment, pipes and a fixed trusted spawn cwd. The isolated Python launcher verifies
   identity and inherited protections, applies limits, enters scratch as the job uid and
   execs the worker in place. No additional launcher calls between build stages.
4. **Python worker.** `fprime-project-build` pins the commit, reports its id, extracts that
   archive, finds the project and checks its dictionary. It seeds a private target, builds
   the selected sequence offline and verifies it. The worker streams logs and returns the
   bounded verified module. See D13 below.
5. **Cleanup on every exit.** On completion, error, timeout, abort or disconnect, stop remaining
   job processes before cleanup. Use the process group for cancellation and check for survivors
   under the leased uid. Group exit alone does not establish that the uid is idle. A trusted
   helper under the job uid removes contents without following symlinks, restoring owner
   permissions if necessary. Node removes the empty top-level directory from its own parent.
   Wait for the helper to exit and confirm no processes or writable state remain before reuse.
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
security_opt:
  - no-new-privileges:true
cap_drop: [ALL]
cap_add: [SETUID, SETGID, CHOWN, KILL]
```

| Supervisor capability | Purpose |
|---|---|
| `SETUID` | Start a child under its leased uid. |
| `SETGID` | Set its gid and clear supplementary groups. |
| `CHOWN` | Hand a newly created scratch directory to the job. |
| `KILL` | Signal jobs running under other uids for cancellation and cleanup. |

Leave `DAC_OVERRIDE` and `FOWNER` out. Only processes running as the leased uid work inside
job directories. The worker sends results over a pipe. Keep a separate cleanup helper so
teardown also works after a crash. If cleanup fails, retain the lease and report the failure.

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
- **Limitations.** Jobs share the kernel. Unix sockets remain available. Node holds the four
  supervisor capabilities. A saturated container can delay unrelated jobs.

### Build worker pipes (D13, proposed for review)

Use the existing standard streams. No worker HTTP endpoint, extra descriptor or manifest
in job-writable scratch. The 2.5 Action payloads stay unchanged.

- **Input.** Node invokes the image's `fprime-project-build --job` through 2.10b. Write one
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
    `git archive <sha>` into fresh scratch. Discover the project and check its dictionary there.
    Compile and verify in the same job. Node returns the recorded sha and owns cleanup (D13).
  - **Option 1 for alpha.** Compile external dependencies once when building the image. Copy
    them into each fresh target with timestamps intact. Build project code, generated dictionary
    bindings and the selected sequence locally. Never copy user output back into the image cache.
  - The old shared-target experiment took about 600 ms warm versus 4.4–5.3 s cold on MathDeployment.
    Those figures exclude copying the dependencies (previous estimate 99 MB). Measure the new
    approach before relying on that speedup.
  - Git needs `-c safe.directory=<repo>` (the store is root-owned) and reads the repo without writing.
  - The build is refused if the project dictionary's sha256 differs from the parcel's. The response carries
    the wasm, log, diagnostics and commit id; the Action writes the result.
  - D1 assigns distinct uids to concurrent builds and LSP sessions. Private targets avoid
    collisions in scratch. D5 guards the shared workspace output when the Action publishes.
- **Init.** In a scratch directory; the service returns the files, the Action refuses a non-empty folder
  and writes them. The service never writes to the workspace.
- **Sync Dictionary.** Done in the Action alone.
- **LSP.**
  - One rust-analyzer per user per project reads the mount directly with a private session
    target. Reuse it across checks in the same session, then delete it when the session ends.
  - Unsaved text reaches it through `didOpen`/`didChange` only (D3). Saves arrive as file changes on the
    mount: `files.watcher = "server"` has rust-analyzer watch with inotify, which sees the workspace
    server's renames on a shared local volume. Verify on Docker Desktop and on Linux.
  - A check that runs during a multi-file mutation can see a mixed tree; the next change re-checks. As in
    VS Code with files changing on disk.
  - Access is re-checked with the user's token on reconnect and periodically; a 401 or 403 ends the
    session. A deleted or moved project or workspace ends it too.
- **Preventing writes to the mount, and what a stray one does.** The mount is `:ro`, so a write fails with
  `EROFS` instead of landing in a workspace; nothing is corrupted, the command fails (F18). Each known way
  to try is closed up front:
  - `target/`: `CARGO_TARGET_DIR` is always set, in the spawn environment allowlist. It overrides any
    `target-dir` a project's `.cargo/config.toml` sets.
  - `Cargo.lock`: every cargo run passes `--locked` (build, and rust-analyzer's `check.extraArgs` and
    `cargo.extraArgs`), so a missing or stale lock is a clear "lock file needs to be updated" error instead
    of an attempted write. A stale lock is fixed in the workspace (regenerate through an Action).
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
- **`fprime-project-init` (Step 6):** drop the `[[bin]]` removal (it fails loudly if the entry is missing),
  pass `--fprime-version`, and re-check the `todo!()` starter and `.gitignore` handling against 0.2's
  templates.
- **`fprime-project-build` (Step 7):** publish `<name>.sym` beside `<name>.wasm` (same verify-then-rename),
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
