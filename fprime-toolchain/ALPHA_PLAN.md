# F Prime Rust Sequencing Alpha: Plan and Progress

The working plan for the F Prime Rust sequencing alpha across plandev, plandev-ui,
plandev-sequence-languages and plandev-examples. It is built as small commits, each reviewed in 10–30
minutes. Each commit leaves the build and tests green.

**Keep this file current.** After every commit or review pass, update the checklists, add any new
decisions or findings, and set "Next up". It is the hand-off between work sessions. This file is for the
alpha branches only; remove it before anything merges to `develop`.

**Next up:** Review the D2/D4 rework (read-only mount), then Milestone 1 review and PR into `feat/fprime-rust-alpha`, then the Milestone 2 review gate.

## Repositories and branches

`feat/fprime-rust-alpha` is the integration branch in each repo. Each milestone gets a branch off it,
`feat/fprime-rust-alpha-m<N>-<topic>`, and merges back through a PR. A milestone branch is created in a
repo only when that milestone touches the repo. Every push needs explicit approval.

| Repo | Baseline | Alpha branch | Milestone branches |
|---|---|---|---|
| plandev | `develop` `adede761f` | pushed | `…-m1-native-toolchain` (pushed at baseline) |
| plandev-ui | `develop` `a77c8f22` | pushed | — |
| plandev-sequence-languages | `main` `a364c0e` | pushed | — |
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
- [x] **7. Build and verify one selected sequence** (`fprime-project-build`, Python, in the image)
  - [x] Always builds with `--bin <name>` (F7): a broken sibling doesn't block it, where a plain build fails
  - [x] Writes `out/<name>.wasm` only on success: `verify` checks a staged copy of exactly that module
        against the project's `sequencer.toml`, then it is renamed into place (atomic)
  - [x] Building two sequences shows that selection works; each is byte-identical to a plain `--bin` build
  - [x] Breaking one keeps its last good artifact, for a compile error and for a verify failure (a module
        over a tight `guest_memory`)
  - [x] Works on a read-only project with `CARGO_TARGET_DIR` and `--out` elsewhere

## Milestone 2: architecture review, service and Actions

- [ ] **Review gate:** walk through the isolation design and the workspace-access design below before
      any service code
- [ ] Node service skeleton: Node 24, TypeScript, `node --test`, matching action-server; `/health`; a CI
      job in `test.yml`
- [ ] `fprime-sandbox` launcher: seccomp and rlimits; tests that it blocks TCP, blocks ptrace, applies
      rlimits and changes uid
- [ ] Process runner and per-user homes: kills the process group on timeout, abort or disconnect; caps
      output
- [ ] Workspace mount and auth: the `workspace_file_store` volume read-only at `/ws`; a startup probe that
      fails if it is writable; token and role access check; `workspaceId` → `disk_location`; Cargo project
      discovery; path validation
- [ ] Build snapshot per request from `git archive HEAD`, a target dir per (user, project), and an
      in-process mutex per (user, project) around build and copy-out; `POST /init`
      (scratch directory, files returned)
- [ ] `POST /build`: dictionary-hash refusal, wasm and bounded log; tests for a valid build, a mismatch,
      a timeout, and no wasm on failure
- [ ] Build diagnostics (cargo JSON to file, line and severity) and native `verify`
- [ ] Optional Compose override and a service README
- [ ] Migration 42: `.rs` (Sequence), `.toml` (Text), `.wasm` (Binary)
- [ ] action-server: a returned `status: 'FAILED'` marks the run failed (D6)
- [ ] Examples: the F Prime Init, Build and Sync Dictionary Actions (binary output by cast, D5)
- [ ] Example sequences and walkthrough, run end to end: Init → Build → change dictionary → Build
      refused → Sync → Build

## Milestone 3: adaptation and LSP

- [ ] languages: an optional `sequenceFile {workspaceId, path}` on `PhoenixContext`; an optional or no-op
      `commandInfoMapper`
- [ ] languages: the `fprime-rust` adaptation with `@codemirror/lang-rust` highlighting, exposed as
      `getFprimeRustAdaptation({ lspUrl })`
- [ ] Service: LSP WebSocket endpoint (auth, one rust-analyzer per user and project, settings from the
      project's `.vscode`). The bridge is rust-analyzer's client, so it sends the settings: always
      `check.extraArgs = ["--keep-going", "--locked"]` and `cargo.extraArgs = ["--locked"]` (F7, D4), which the project's `.vscode` doesn't have. Check whether
      rust-analyzer's own `rust-analyzer.toml` could carry it instead.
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
| D1 | Subprocess isolation design (below) | Approved provisionally. The deeper walkthrough is deferred until after the alpha. |
| D2 | The toolchain reads the workspace store through a read-only mount of the `workspace_file_store` volume; it never writes to it. Writes (init files, build artifacts) go through Actions and the workspace API. Supersedes "API only, never a mounted volume" (2026-12-14). | Accepted. Access-control trade-offs accepted. |
| D3 | `cargo check` diagnostics run on save, as in VS Code. Unsaved text is never written to disk in the toolchain. | Chosen |
| D4 | rust-analyzer reads the project live from the mount; builds use a fresh per-request snapshot of the last commit and a shared target dir per (user, project). One rust-analyzer per user per project. Needs a current `Cargo.lock` in the workspace; every cargo run uses `--locked`. | Proposed (revised 2026-12-14 for D2; was approved for the copy design) |
| D5 | Binary `.wasm` through `writeFile`: cast in the example now; widen the type in `plandev-actions` later | Approved |
| D6 | action-server treats a returned `status: 'FAILED'` as a failed run | Approved |
| D7 | Milestone 1 is the 7 local steps above | Adopted |
| D8 | Parser changes only for a failing input | Adopted |
| D9 | binaryen `version_132`, matching fprime-wasm 0.1.10's CI; drop the step when moving to fprime-wasm 0.2, which embeds 133 | Approved |
| D10 | Milestone branches off `feat/fprime-rust-alpha` per repo; PRs into the alpha branch | Adopted |
| D11 | Stay on fprime-wasm 0.1.10 with two `fprime_macros` patches; move to 0.2 soon after it is final, tracking what changes in "Moving to fprime-wasm 0.2" | Approved |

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
  `Uint8Array` works at runtime.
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

- **Who writes where.** Inside user-writable directories, filesystem work runs as that user's uid. The
  service creates and `chown`s fresh directories, and removes trees only after that uid's processes are
  killed. The workspace mount is read-only at the kernel level (`EROFS`), so no process, root included, can
  write to it, whatever its uid or capabilities.
- **Spawning.** Node `spawn` with `{uid, gid, detached, env}`: supplementary groups are dropped, the
  environment is an allowlist, and no secrets are passed.
- **`fprime-sandbox` launcher** (about 100 lines of Rust, `seccompiler`).
  - rlimits: NPROC, CORE, FSIZE.
  - seccomp denies `socket(AF_INET/INET6/NETLINK/PACKET)`, `ptrace`, `process_vm_*` and `io_uring_*`.
  - Unix sockets stay allowed, because cargo and rust-analyzer use them.
- **Container.** Read-only rootfs; `cap_drop: ALL` plus CHOWN, DAC_OVERRIDE, FOWNER, KILL, SETUID and
  SETGID; `no-new-privileges`; `init`; memory, CPU and pids limits; its own network shared only with the
  workspace and action servers.
- **Executable bits.** Restored only on an allowlist (the fprime-wasm linker wrapper).
- **Rejected.**
  - bubblewrap, nsjail and firejail need namespaces, which means a weaker seccomp profile or
    `CAP_SYS_ADMIN` inside Docker.
  - setpriv plus prlimit alone gives no network block.
  - A container per build is out of scope.
- **Limitations.**
  - Users share the kernel.
  - Unix sockets are allowed.
  - Limits are per process and per container, not per user.

### Workspace access over a read-only mount (D2–D4)

- **The mount.** `workspace_file_store` at `/ws`, `:ro`, in the toolchain container. A workspace is
  `/ws/<disk_location>`, a normal Git repo with `.git` inside (F17). The service resolves `workspaceId` to
  `disk_location` (workspace API or DB), checks the caller's access with their token and role, finds the
  nearest `Cargo.toml`, and validates paths. The Actions send only `{workspaceId, path}`.
- **What the workspace server does to the tree** (F17): content saves are temp file + atomic rename, one
  file at a time; copies are written in place; a directory move is a rename; rollback and crash recovery
  rewrite many files. Every mutation commits under a per-workspace lock, so when idle HEAD equals the
  tree, but reads take no lock: a reader can see a half-applied multi-file mutation, and a file being
  copied can be read partly written.
- **Build: from a snapshot of HEAD, not the live tree.**
  - `git archive HEAD` from the mount into a new temporary directory per request, then
    `fprime-project-build <snapshot> <name> --out <scratch>`; the directory is deleted afterwards. A commit
    is always a consistent state, a save in progress can't mix into the build, the artifact is tied to a
    commit id, and files deleted since an earlier build can't linger (extracting over a reused directory
    would leave them).
  - The target dir (Cargo's cache: the compiled dependencies, the generated dictionary code, the project
    library) is shared per (user, project). A fresh source path doesn't grow it or invalidate the
    dependencies: a rebuild from a new snapshot took ~600 ms against 4.4–5.3 s cold (MathDeployment).
  - Two builds of the same sequence write the same `target/…/<name>.wasm`, so an in-process mutex per
    (user, project) covers the build and copying the `.wasm` out: a second click can't swap the module
    under the first. Extraction runs outside it. No `flock` in `fprime-project-build`: the service is
    the only caller, and a nested `flock` from the spawned script would deadlock against one the service
    held.
  - Git needs `-c safe.directory=<repo>` (the store is root-owned) and reads the repo without writing.
  - The build is refused if the project dictionary's sha256 differs from the parcel's. The response carries
    the wasm, log, diagnostics and commit id; the Action writes the result.
  - Different users: separate uids, snapshots and target dirs. They share only CPU and memory.
  - **Known alpha limitation: cross-project cache poisoning.** The target dir holds code later builds
    trust: the build-script binary, the proc-macro `.so` files (also loaded by rust-analyzer's proc-macro
    server), the generated dictionary code and the project rlib. It is writable by the user's uid, and so
    by any `build.rs` or proc macro that uid runs, from any project the user builds or merely opens in
    the editor (rust-analyzer runs them on open). A collaborator's `build.rs` in workspace A can therefore
    rewrite that user's cache for project B, and the user's next build of B yields a modified `.wasm` that
    still passes `verify`. Sharing within one project adds nothing (its writers can already edit its
    sources); the exposure is across projects through one uid. Accepted for the alpha; fix before anything
    flies (see "To revisit").
- **Init.** In a scratch directory; the service returns the files, the Action refuses a non-empty folder
  and writes them. The service never writes to the workspace.
- **Sync Dictionary.** Done in the Action alone.
- **LSP.**
  - One rust-analyzer per user per project, as that user's uid, directly on the mounted project, with its
    own target dir (separate from builds', so checks and builds don't queue on cargo's lock).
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
- **Concurrent edits.** Another user's save reaches your rust-analyzer as a file change, including files
  you have open. Your own save goes through the existing edit protection.
- **Single replica.** The workspace server's lock is in-process and assumes one replica; so does the
  build mutex here. Fine for the alpha.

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
- **Restriction profiles (Step 5):** change the tag in `PROFILES_URL`. The three files at `v0.2.0-rc.7` are
  byte-identical to 0.1.10's, so the checksums stay.

## To revisit

- [ ] **Post-alpha, before anything flies: no persistent writable build cache.** Compile the dependencies
      once at image build time into a read-only, service-owned cache; copy it into a fresh target dir per
      build (and once per rust-analyzer session). Nothing one build writes survives to the next, which
      ends the cross-project poisoning and makes the build mutex unnecessary. Measure first: whether Cargo
      treats the copied dependencies as up to date (timestamps kept, same vendored paths; if not, every
      build pays the 5–12 s cold compile), and the copy cost (~99 MB, mostly host-side). The alternative
      is a uid per (user, project) instead of per user.

- [ ] Workspace store on a remote or network filesystem: inotify across hosts doesn't work, so
      rust-analyzer would need polling or a client-side watcher (D2)
- [ ] Deeper isolation walkthrough (D1), after the alpha
- [ ] Widen `writeFile` in `plandev-actions` and drop the cast (D5)
- [ ] Move to fprime-wasm 0.2 (see "Moving to fprime-wasm 0.2")
- [ ] Parser selection: an env var vs. auto-detecting F Prime and AMPCS (decide at deployment)
- [ ] Pin the base image by digest instead of tag?
