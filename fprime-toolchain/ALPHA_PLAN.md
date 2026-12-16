# F Prime Rust Sequencing Alpha: Plan and Progress

The working plan for the F Prime Rust sequencing alpha across plandev, plandev-ui,
plandev-sequence-languages, plandev-actions and plandev-examples. It is built as small commits,
each reviewed in 10–30 minutes. Each commit leaves the build and tests green.

**Keep this file current.** After every commit or review pass, update the checklists, add any new
decisions or findings, and set "Next up". It is the hand-off between work sessions. This file is for the
alpha branches only; remove it before anything merges to `develop`.

**Next up:** 2.8. Test 2.8 onward in the full-stack rig too (pd stack `fprime-alpha`, see 2.28). 2.4's PR check (a failing
test fails the job) waits for the first push of the M2 branch. The M2 branch
`feat/fprime-rust-alpha-m2-toolchain-service` is stacked on the M1 tip (`cbb046890` and earlier), so its
PR waits for M1 to merge into `feat/fprime-rust-alpha`.

## Repositories and branches

`feat/fprime-rust-alpha` is the integration branch in each repo. Each milestone gets a branch off it,
`feat/fprime-rust-alpha-m<N>-<topic>`, and merges back through a PR. A milestone branch is created in a
repo only when that milestone touches the repo. Every push needs explicit approval.

| Repo | Baseline | Alpha branch | Milestone branches |
|---|---|---|---|
| plandev | `develop` `adede761f` | pushed | `…-m1-native-toolchain` (pushed, not yet merged); `…-m2-toolchain-service` (local, stacked on M1) |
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

### Review before service code

- [x] **2.1. Record the isolation walkthrough** (design agreed 2026-12-14, D1 below)
  - [x] Trace the Build request, process identities, credentials, network access, writable
        paths and cleanup. Trust deployment administrators and Action authors. Treat workspace
        code as untrusted. Prioritize integrity and allow compute-intensive builds.
  - [x] Choose a restricted container-root Node supervisor and one ephemeral uid/gid per job
        or LSP session. Record the four capabilities, remaining risks and post-alpha work.
        Implementation and runtime verification remain open in 2.7–2.12 and 2.28.
- [x] **2.2. Agree on workspace and publication semantics** (design agreed 2026-12-14)
  - [x] Build from one pinned commit (D4). Later source saves and unrelated workspace edits
        do not invalidate the snapshot or block publication. Record the source commit.
  - [x] Guard only the output path using its pre-build content ETag or create-only semantics
        (D5). A publication conflict fails the Action (D6). No automatic retry or force-write.
        Multiple successful writes are acceptable if the original content ETag still matches.
  - [x] Retain the Init partial-failure behavior in 2.35. Keep M2 HTTP internal to the
        trusted Action server. Implementation and tests remain in the steps below.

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
    `erasableSyntaxOnly`, so an `enum` fails the build). No loader, no build output; the image in 2.12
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
        leading `/` and NUL only; traversal and the rest wait for 2.15. Messages name fields, never values.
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

- [x] **2.7. Add the launcher and resource limits** (`fprime-sandbox/`, 20–25 min; reviewed)
  - [x] Add a small Linux Rust binary and lockfile. Refuse root, supplementary groups, or effective
        or permitted capabilities.
        Disable core dumps and set a generous configurable process limit per job uid. Leave
        the file-size limit unset by default. Fail before exec if a required restriction fails.
        `fprime-sandbox [--max-processes N] -- /abs/PROGRAM [ARG...]`, one dependency (`libc`;
        2.8's `seccompiler` uses it too), `compile_error!` off Linux. Refuses uid or gid 0 (real or
        effective), any supplementary group other than its own gid (Node's spawn ignores a failed
        `setgroups`), and a non-zero `CapEff` or `CapPrm` from `/proc/self/status` (fails closed if a field
        is missing or unreadable). Sets `RLIMIT_CORE` 0 and `RLIMIT_NPROC` N (default 4096; counts threads), soft = hard, then execs in
        place, so the job's exit status is the launcher's. Its own failures exit 125 (nothing ran),
        126 not executable, 127 not found, as env(1) does. PROGRAM must be absolute: no PATH lookup.
        No file-size option: add one if measurements call for it.
  - [x] Use a test child to inspect limits, argv and exit status. Exercise invalid settings,
        a failed limit and a missing executable. Keep it out of the service until 2.8.
        `tests/launcher.rs` (7 tests) plus 2 unit tests of the `/proc/self/status` check, /bin/sh as the
        child. Run as root in `rust:1.100.0-bookworm`
        (locally via `docker run`, see `src/main.rs`; CI job `fprime-sandbox-tests`): the launcher runs as
        nobody, and root and gid 0 are checked as refused. A failed limit: a lowered hard
        `RLIMIT_NPROC` the launcher can't raise. A supplementary group, set by hand before dropping to
        nobody, is refused. Also passes as non-root under `docker --user` (the root-only tests skip).
        Not tested: the capabilities refusal alone (as root, uid 0 is refused anyway; a non-root
        process with ambient capabilities is awkward to set up). Revisit in the 2.12 image tests.
- [ ] **2.8. Cut jobs off from the network and from other processes** (D1 syscall policy, 20–30 min)
  - Outcome: nothing a job runs can reach the network, tamper with another process or gain
    privileges, whatever its code does. This includes a malicious build script or proc macro, and
    any process it starts.
    - **No network.** A job cannot open an IPv4 or IPv6 connection or listener, so it can't download
      anything, send data out or reach other containers, the Action server included. Without
      netlink and packet sockets it also can't read or change network settings, or capture
      traffic. This is the job-level block: the container's internal network (2.28) still lets Node
      reach the Action server, so it doesn't stop jobs on its own.
    - **No reaching into other processes.** A job can't attach a debugger to another process or read
      or write its memory, including Node's or another job's.
    - **No side door.** io_uring is blocked, because it can open sockets without the system call the
      filter checks.
    - **No privilege gain.** Even running a setuid program or a file with capabilities gives a job no
      more privileges than it started with.
    - **Still works.** Pipes, Unix sockets (Cargo's jobserver and rust-analyzer use them) and
      ordinary files in its own scratch.
    - **Not covered here.** Sockets a job inherits already open. Seccomp blocks creating sockets,
      not using inherited ones, so the runner must pass none (checked in 2.10).
  - [ ] Add `seccompiler` to the launcher. Apply no-new-privileges and D1 before exec.
        Deny the listed socket families, tracing, cross-process memory calls and io_uring.
        Retain local pipes and Unix sockets.
  - [ ] Run the policy tests on Linux with a control that distinguishes launcher denials from
        Docker defaults. Check a child inherits the policy. Verify Unix sockets still work.
- [ ] **2.9. Lease a uid/gid and create private scratch** (20–30 min)
  - [ ] Lease a distinct non-root pair from a local pool per Init, Build or later LSP session.
        Create a private job directory under a supervisor-owned parent. Set mode 0700 before
        assigning ownership. Create the home, temp, source, target and output inside as the job.
        Keep the supervisor-owned parent traversable by job uids (0711, as 2.28's `/scratch` is) and
        each job directory 0700. Node can't use a job directory as `spawn`'s cwd (see 2.10).
  - [ ] Test simultaneous leases for the same caller, pool exhaustion, abort and restart.
        Never share an active lease. Return a busy error if none is available. Reuse an id only
        after D1 cleanup. Keep uncertain leases unavailable, including after a Node restart.
  - Decide here: how a restart reaches a clean slate. With `init: true` a Node exit ends the
    container and its jobs. Scratch on a size-capped tmpfs makes restart clean (recommended; memory
    must cover concurrent ~100 MB+ targets). A persistent scratch volume instead needs a startup
    sweep through job-uid helpers, since Node lacks `DAC_OVERRIDE` for 0700 job directories.
    2.28 now provisions the tmpfs (`/scratch`, root-owned 0711, exec, 4g default), so take that unless
    review says otherwise. Checked there: Node can create and chown job dirs, can't read or remove them;
    the job uid empties its own. Size the container memory limit for scratch plus processes.
- [ ] **2.10. Run a fixed command as the assigned uid** (20–30 min)
  - [ ] Add a Node runner using `spawn` with an absolute launcher path, argv array, uid/gid,
        detached process group, a fixed trusted cwd (e.g. `/`) and an environment allowlist. Set private `HOME`,
        `TMPDIR`, Cargo paths and offline mode. Use a closed list of commands.
        Use this runner for filesystem work inside user directories, including copy-out.
        From 2.28's run: `HOME`, `TMPDIR` and `CARGO_TARGET_DIR` must be in the job dir (`/` is
        read-only, `/tmp` is noexec and 64m). `CARGO_HOME` can stay `/usr/local/cargo`: offline
        vendored builds never write to it.
  - [ ] Add `--cwd /abs/DIR` to the launcher (absolute only). It changes directory after the
        privilege checks, as the job uid, and fails closed (125) on error. Why: libuv `chdir`s
        before `setuid`, so as root without `DAC_OVERRIDE`/`DAC_READ_SEARCH` a 0700 job directory
        as `spawn`'s cwd fails with EACCES.
  - [ ] Test the real Node → launcher → child chain under D1's Compose capabilities and check the
        child's working directory.
  - [ ] Inspect a launched child and grandchild. Check the leased uid/gid, no supplementary
        groups, zero effective capabilities, expected cwd, only intended descriptors and no
        sentinel secret. Test argv boundaries, spawn failure, non-zero exit and both streams.
- [ ] **2.11a. Cap output and stop cancelled processes** (20–30 min)
  - [ ] Drain stdout and stderr with a shared byte budget and a truncation marker. On timeout,
        abort or disconnect, terminate the group, escalate after a grace period and wait for
        cleanup. Clear timers and listeners on every exit.
  - [ ] Exercise noisy, sleeping and child-spawning fixtures. A concurrent job must remain
        usable. Test cancellation, timeout and normal exit with a descendant still running.
- [ ] **2.11b. Clean up before releasing the lease** (15–25 min)
  - [ ] Apply D1 cleanup on every exit. Test restrictive modes, a symlink to a sibling job,
        a leftover process and failed cleanup. Confirm no unrelated file changes, no early uid
        reuse and no dependency on filesystem permission overrides.
  - [ ] Verify a clean retry gets fresh scratch. Check an interrupted supervisor cannot hand
        a surviving job's identity to a new request.
- [ ] **2.12. Package and smoke-test the runtime** (`Dockerfile`, 20–30 min)
  - Started with the smoke-test overlay in 2.28 (`d792a1958`): the M1 stage is now `toolchain`; `service-deps` runs `npm ci
    --omit=dev` on `node:24.18.0-bookworm-slim`, and the default `service` stage copies in its `node`
    binary (no npm), `node_modules`, `package.json` and `src/`, runs as `1000:1000`, `CMD node src/main.ts`.
    `.dockerignore` keeps the host `node_modules` out. Checked: M1 init + build of the Ref dictionary's
    starter still pass in the `service` image as uid 1000 and as root. Still open: the launcher, the
    rest below.
    The image keeps `USER 1000:1000` for a plain `docker run`; the Compose overlay sets D1's
    `user: "0:0"`, which is what Node needs to lease uids (2.28).
  - [ ] Build the launcher and service in stages. Add Node 24, the launcher and compiled service
        to the M1 image. Retain the local init and build commands. Check Git and archive tools are
        present. Leave deployment opt-in.
  - [ ] Add a Linux image test command for 2.7–2.11b. Through the runner, initialize MathDeployment
        and build its starter offline as a non-root process with writable scratch only. Confirm
        verification succeeds and the runner can still report a compile failure.
  - [ ] Repeat with concurrent jobs. Confirm neither can modify the other's scratch, the
        workspace or the image cache. Measure peak memory, processes, scratch and elapsed
        time for a cold build. Repeat with the seeded target in 2.23.

### Workspace access and build inputs

- [ ] **2.13. Check the workspace mount before serving requests** (15–20 min)
  - [ ] At service startup check `/ws` is a mount and try exclusive creation of a unique probe file.
        Require `EROFS`. If creation succeeds, remove only that file and fail startup. Reject
        a missing mount or ambiguous permissions. Keep local M1 commands independent.
  - [ ] Start the image against a disposable volume mounted read-only, writable and absent.
        Only the read-only case may start. Check no probe file remains.
- [ ] **2.14. Resolve the Build workspace on the mount** (`service/`, 10–20 min)
  - [ ] Validate `workspaceLocation` as a single nonempty directory name. Reject absolute
        paths, separators, dot segments and symlinks. Require an existing directory directly
        under `/ws`. Use the mounted repo without any HTTP or database lookup.
  - [ ] Test a valid location, missing directory, file, traversal and symlink. Reject invalid
        locations before running Git. Init needs no workspace location.
- [ ] **2.15. Validate project paths** (15–25 min)
  - [ ] Validate `sequencePath` and relative names returned by Init. Reject absolute paths,
        traversal, reserved segments, symlinks and escapes. Allow generated `.cargo` and `.vscode`.
  - [ ] Given a root and a sequence path, walk up to the nearest `Cargo.toml` within that root.
        Require `src/bin/<name>.rs` relative to it. Test a nested project, duplicate names,
        a missing manifest, a sibling directory and an invalid starter name.
- [ ] **2.16. Pin one commit per build** (15–20 min)
  - [ ] Resolve `HEAD^{commit}` once in the selected repo. Scope `safe.directory` to that
        repo. Use an explicit Git argv, a bounded runner and the request uid. Keep the full
        object id on the job. Fail clearly if there is no commit.
  - [ ] Use a temporary Git repo. Advance its branch after resolution and show the job still
        holds the original id. Cover a dirty tree, a missing repo and failed Git commands.
- [ ] **2.17. Extract a fresh source snapshot** (20–30 min)
  - [ ] Stream `git archive <sha>` into empty per-request scratch as the request uid. Bound
        expanded bytes, entry count and time. Accept regular files and directories only,
        validate paths and restore execute permission only for the expected `.cargo/wasm-link`.
        Check both archive and extraction status and discard partial results. Use a library
        that supports safe extraction. Do not write a tar parser.
  - [ ] Run 2.15 discovery on the snapshot. Test that dirty edits, a later save and a deleted
        file cannot change the selected tree. Check a nested project and a truncated archive.
        Never fall back to the live checkout.
- [ ] **2.18. Check the snapshot dictionary** (15–20 min)
  - [ ] For M2 Init projects, use a fixed `dictionary/commands.json` path. Init supplies that
        basename to the generator so `build.rs` references it. Hash the exact snapshot bytes
        and compare to the SHA-256 supplied by the trusted Build Action.
  - [ ] Return a distinct missing/mismatch error naming Sync Dictionary before invoking Cargo.
        Test changed whitespace, a changed parcel, and a live edit after snapshot creation.
        The hash checks consistency with the Action's input at request time.
- [ ] **2.19a. Precompile external dependencies in the image** (`Dockerfile`, 20–30 min)
  - [ ] Use a trusted dependency-only fixture matching the generated manifest, lockfile, Cargo
        config, features and release target. Build offline with M1's pinned tools, vendor paths
        and patches. Include host build dependencies and proc macros alongside wasm dependencies.
  - [ ] Store the required outputs and Cargo fingerprints in a read-only image directory.
        Check the fixture contributes no reusable project code, generated mission dictionary
        or sequence wasm. Confirm the unprivileged runner cannot change the image copy.
- [ ] **2.19b. Copy dependencies into a new target for every build** (20–25 min)
  - [ ] As the job uid, copy the image cache into a new writable `CARGO_TARGET_DIR` in
        scratch. Preserve timestamps and allow writes to the private copy. Never hard-link
        files to the shared cache. Remove partial copies on error.
  - [ ] Build the same sequence concurrently in distinct targets. Modify one copy and verify
        the other copy and image remain unchanged. Discard both targets on completion or abort.
        No per-project build mutex or writable cache survives between builds.

### Init, Build and diagnostics

- [ ] **2.20. Run Init in scratch** (20–25 min)
  - [ ] Stage the supplied original JSON as `commands.json`. Run `fprime-project-init` with
        explicit crate and sequence names, and the selected profile if supplied. Validate names
        and profile before spawning. Keep the input outside the generated tree.
  - [ ] Return bounded, relative UTF-8 files from the fresh tree as the request uid. Include
        `Cargo.lock`, `.cargo/wasm-link` and profiles. Exclude scratch, target and Git internals.
        Test invalid input, generator failure, unsupported file type and successful cleanup.
        Confirm `fprime-wasm init` names `dictionary/<file>` after the input's basename, not the
        crate, so 2.18's fixed `dictionary/commands.json` holds.
- [ ] **2.21. Wire `POST /init`** (15–20 min)
  - [ ] Connect 2.5–2.6, generated path validation and 2.20. Generate in scratch without
        reading a workspace. The Init Action checks the destination and writes the files.
  - [ ] Send a real MathDeployment request to the image. Reconstruct the returned project in
        a test directory and check it offline. A failure returns no partial file list.
- [ ] **2.22. Run Step 7 on a snapshot** (20–25 min)
  - [ ] Invoke `fprime-project-build <snapshot-project> <name> --out <fresh-output>` through
        the runner with 2.19b's private target. Keep Step 7's single-bin selection, `--locked` and native
        `fprime-wasm verify` on the staged module. Pass `--locked` to its metadata query too.
        Update its docstring: the "mutex per user and project" note predates D4's fresh targets.
  - [ ] Read only a bounded regular `<name>.wasm` from this request's output as the user after
        exit zero. Test a broken sibling, compile error, missing output, stale lock and forced
        verify failure. Never pick up a previous module from the target directory after failure.
- [ ] **2.23. Compare copied targets with empty targets** (image regression test, 20–30 min)
  - [ ] For each run, start with a new target. Build A, B, A again from pinned archives.
        Compare each seeded build with an independent cold build, including equal commit
        timestamps, a command edit, a dictionary-only edit and a profile-only rejection.
  - [ ] Require matching bytes or the expected failure. Inspect Cargo's verbose output to
        identify reused dependencies and confirm local project code builds afresh. Measure
        copy time, total elapsed time and disk overhead separately on MathDeployment.
        If reuse fails or outputs differ, use empty private targets while investigating.
- [ ] **2.24. Capture Cargo messages from the same build** (`fprime-project-build`, 15–20 min)
  - [ ] Add optional machine-readable output using Cargo's `--message-format=json` through
        `fprime-wasm build --`. Preserve the current local CLI default, readable stderr,
        verification output and exit codes. Avoid a second compile or check.
  - [ ] Keep human-readable logs bounded when streaming JSON.
        Capture a real warning, compile error and verify failure as small fixtures. Include
        plain-text wrapper output interleaved with JSON and one line split across chunks.
- [ ] **2.25. Translate compiler diagnostics** (`service/`, 15–25 min)
  - [ ] Parse bounded `compiler-message` records into severity, message, optional code and
        primary span with workspace-relative file, one-based line and column. Preserve a
        useful bounded log for spanless errors, malformed output and native verification.
  - [ ] Test the fixtures from 2.24, nested project paths, oversized records and a message
        without a primary span. Strip private scratch paths. Warnings alone do not fail Build.
- [ ] **2.26. Wire `POST /build`** (20–25 min)
  - [ ] Compose mount resolution, pinned snapshot, project and dictionary checks, locked build,
        diagnostics and cleanup. Return the pinned source sha with the verified bytes on success.
        Carry it through errors after resolution. Never re-read `HEAD` to label the result.
  - [ ] Exercise the HTTP route with test doubles. Cover bad input, missing repo, mismatch,
        compile and verify failure, timeout, cancellation and success. Assert no failed response
        contains wasm and no request leaves its temporary tree behind.
- [ ] **2.27. Exercise both endpoints in the image** (20–30 min)
  - [ ] Test without workspace service, database, tokens or outbound network access. Use a
        disposable read-only Git volume. Run Init, have a fixture writer commit the returned
        files and build a selected bin using the fixture's directory name. Compare the
        response with a local Step 7 build and check the source commit and diagnostic paths.
  - [ ] Run a failed build after success and a second request after cancellation. Check the
        mounted tree is unchanged by the service. Document the Linux image test command and
        record its result separately from the fast unit CI job.

### Deployment and existing PlanDev services

- [ ] **2.28. Add an optional Compose override** (20–30 min)
  - Pulled forward so 2.8–2.27 are built and tested against the real Compose settings
    (`fprime-toolchain/docker-compose-fprime.yml`; first cut `bb3fcf902`, `d792a1958`; full container
    policy 2026-12-15, uncommitted). `fprime_toolchain` builds the Dockerfile's default `service` target
    (2.12). No `container_name`, so pd stacks don't collide. Needs the root `.env` (Compose interpolates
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
        Node's four capabilities: checked. Children launched by the real runner (2.10), the
        launcher's seccomp policy (2.8) and the cleanup tests (2.11b) are rechecked here once built.
        A heavy build and final defaults wait for 2.12's measurements.
  - Action concurrency (D12, decided 2026-12-15): the alpha keeps `ACTION_WORKER_NUM` and
    `ACTION_MAX_WORKER_NUM` at 1, so the overlay leaves them alone and one build blocks every other
    Action (a known limitation). The toolchain service and the F Prime Actions are still built for
    concurrent requests and tested with at least 2 workers (2.12, 2.19b, 2.36b): set them in a
    test-only override or the pd stack's own file, not in this overlay.
- [ ] **2.29. Document the service** (`README.md`, 10–15 min)
  - [ ] Give exact build, opt-in startup, smoke test and teardown commands. Document request
        fixtures, environment, limits, logs, scratch lifetime, commit selection and errors.
        Show where writes occur and what the alpha trusts. No real tokens in examples.
  - [ ] Follow the commands from a clean checkout. Confirm the original M1 CLI still works.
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
| Infrastructure integrity | Keep credentials, privileged descriptors and network access away from project code. Keep the toolchain and precompiled dependencies read-only. |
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
3. **Launcher and Git.** For each command, Node uses `spawn` with a fixed executable, argv,
   leased uid/gid, detached process group and allowlisted environment. Clear supplementary
   groups. Pass only required standard streams over pipes or close them. Use private `HOME`,
   `TMPDIR` and Cargo paths. The launcher applies the policy below before exec. Run Git as
   the job, pin one commit, extract in scratch and validate the snapshot dictionary.
4. **Cargo and verification.** Copy the immutable dependency cache into the job's fresh target.
   Run Step 7 under the same restrictions. Build scripts, proc macros, the linker and their
   children must have zero effective capabilities. Restore executable permission in the
   snapshot only for the expected `.cargo/wasm-link`. Only job scratch is writable.
5. **Return and publish.** After successful verification, use a helper running as the job uid
   to read the bounded regular output file and send its bytes over a pipe. Node returns bytes,
   commit id and bounded diagnostics to the Action. The Action publishes through the workspace
   API with the precondition from step 1. A rejected write fails the run even after verification.
6. **Cleanup on every exit.** On completion, error, timeout, abort or disconnect, stop remaining
   job processes before cleanup. Use the process group for cancellation and check for survivors
   under the leased uid. Group exit alone does not establish that the uid is idle. A trusted
   helper under the job uid removes contents without following symlinks, restoring owner
   permissions if necessary. Node removes the empty top-level directory from its own parent.
   Wait for the helper to exit and confirm no processes or writable state remain before reuse.
   If uncertain, quarantine that lease. Restarting Node alone does not establish a clean slate.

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

Leave `DAC_OVERRIDE` and `FOWNER` out. Use job-uid helpers for work inside job-owned paths,
including copy-out and deletion. If cleanup fails, retain the lease and report the failure
instead of silently broadening permissions.

The Rust `fprime-sandbox` launcher uses `seccompiler` before exec. Deny creation of `AF_INET`,
`AF_INET6`, `AF_NETLINK` and `AF_PACKET` sockets, `ptrace`, `process_vm_*` and `io_uring_*`.
Keep local pipes and Unix sockets for Cargo and rust-analyzer. Do not mount host control sockets.
Verify restrictions in the running image, including descendants.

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
  - setpriv plus prlimit alone gives no network block.
  - A container per build is out of scope.
- **Limitations.** Jobs share the kernel. Unix sockets remain available. Node holds the four
  supervisor capabilities. A saturated container can delay unrelated jobs.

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
  - Resolve `HEAD` once and run `git archive <sha>` into a new directory. Discover the project
    and check its dictionary there. Run `fprime-project-build` with private target and output
    directories. Return the same sha, then clean up even on failure or cancellation.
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
  - `out/`: the service always passes `--out` outside the mount.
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
- **Build response (Step 2.5):** with the `.sym` published, `BuildSuccess` needs a `symBase64` beside
  `wasmBase64`, and the Build Action writes both.
- **Restriction profiles (Step 5):** change the tag in `PROFILES_URL`. The three files at `v0.2.0-rc.7` are
  byte-identical to 0.1.10's, so the checksums stay.

## To revisit

- [ ] Workspace store on a remote or network filesystem: inotify across hosts doesn't work, so
      rust-analyzer would need polling or a client-side watcher (D2)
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
