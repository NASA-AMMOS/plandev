# F Prime sequencing for SeqDev (experimental)

> **Experimental.** This is a prototype for team evaluation, kept on `experimental/fprime-sequencing`
> branches. It is not intended to merge into `develop` or `main` in this form: after evaluation,
> individual capabilities will be refined and integrated separately.

Author, check, build, test and verify [F Prime](https://github.com/nasa/fprime) sequences in SeqDev
against one F Prime JSON dictionary, in two languages:

| Language | Editor | Build (Action "F Prime compile") |
|---|---|---|
| `.seq` (`fprime-seqgen` syntax) | highlighting, dictionary completion/hover/lint, command panel | dictionary check, then `fprime-seqgen` → `.bin` next to the source |
| Rust/WASM `src/bin/<name>.rs` ([fprime-wasm](https://github.com/fprime-community/fprime-wasm)) | rust-analyzer: completion, hover, go-to-definition, formatting, profile diagnostics | `fprime-wasm build` (profile enforced) + `verify` → `<project>/out/<name>.wasm` |

For PlanDev developers: assumes you know how to run a PlanDev development stack and the UI.

## Branches and checkout

All three repositories use the branch `experimental/fprime-sequencing`:

| Repository | Branch |
|---|---|
| [NASA-AMMOS/plandev](https://github.com/NASA-AMMOS/plandev/tree/experimental/fprime-sequencing) (this one) | `experimental/fprime-sequencing` |
| [NASA-AMMOS/plandev-ui](https://github.com/NASA-AMMOS/plandev-ui/tree/experimental/fprime-sequencing) | `experimental/fprime-sequencing` |
| [NASA-AMMOS/plandev-sequence-languages](https://github.com/NASA-AMMOS/plandev-sequence-languages/tree/experimental/fprime-sequencing) | `experimental/fprime-sequencing` at `965c49564170c201a81503f6408302e4fb9c9d61` |

You only check out the first two. The UI and `seqdev/` both depend on the languages package by exact
commit over HTTPS (`git+https://github.com/NASA-AMMOS/plandev-sequence-languages.git#965c49564170c201a81503f6408302e4fb9c9d61`),
so `npm ci` fetches and builds it; no SSH key, npm token or published package is needed.

```sh
git clone -b experimental/fprime-sequencing https://github.com/NASA-AMMOS/plandev.git
git clone -b experimental/fprime-sequencing https://github.com/NASA-AMMOS/plandev-ui.git
```

Run the backend steps below from the `plandev` checkout. The UI is run as usual
(`npm ci && npm run dev` in `plandev-ui`, http://localhost:3000 for the default ports).

Node 22+ (the languages package is built by its `prepare` script on `npm ci`), Python 3.9+
(standard library only), JDK 21, Docker with Compose v2.

Toolchain image (`toolchain/`): Rust 1.100.0 with rust-analyzer and rustfmt, fprime-wasm 0.1.10 with
two local `fprime_macros` patches (see [Patches](#patches)), binaryen 133, fprime-gds 4.4.1.

## 1. Add the toolchain to your stack

```sh
docker build -t plandev-fprime-toolchain:dev deployment/fprime/toolchain   # a few minutes
./gradlew assemble
```

`docker-compose-fprime.yml` adds the `fprime_toolchain` service and puts the action server and
workspace service on its network. **Every** compose command must include it, or a recreated
`plandev_action`/`plandev_workspace` loses that network and builds fail with *The F Prime toolchain
service is unreachable*. Put it in `.env` once so plain `docker compose` always includes it:

```sh
echo 'COMPOSE_FILE=docker-compose.yml:deployment/fprime/docker-compose-fprime.yml' >> .env
docker compose up -d --build
```

If you pass `-f` files yourself (or a tool does it for you), add this file there: Compose ignores
`COMPOSE_FILE` when `-f` is given. For a second stack on one machine, also override
`fprime_toolchain`'s `container_name` and published port in an extra file.

Data (database, workspace files, toolchain build caches) is in volumes: `down`, restarts and image
rebuilds keep it. Restarting the toolchain fails running builds (rerun them) and the editor
reconnects on its own.

## 2. Build and install the adaptation and Actions

```sh
(cd deployment/fprime/seqdev && npm ci && npm run build && npm test)
python3 deployment/fprime/setup.py --name "F Prime Sequencing Lab" \
  --dictionary sequencing-server/plugins/fprime-dictionary-parser/test/dictionary/MathDeploymentTopologyDictionary.json
```

`setup.py` uploads the dictionary (persisted), creates or updates the adaptation, parcel, workspace
and the six Actions. It is safe to rerun: it changes only what differs (adaptation when the bundle
changed, Actions when their bundle changed, keeping their settings) and refuses, without changing
anything, when an existing parcel of that name uses another command dictionary or adaptation
(`--update` re-points it).
Defaults are the development stack's ports and `test`/`test`; pass `--gateway --hasura --workspace`
(and `--username/--password`, or `PLANDEV_USERNAME/PLANDEV_PASSWORD`) otherwise.

After editing `seqdev/adaptation.js` or the Actions: `npm run build`, rerun `setup.py`; open editors
reload the adaptation.

## 3. Seed and use the demo workspace

```sh
python3 deployment/fprime/lab/seed_lab.py     # same URL flags as setup.py, plus --action
```

It scaffolds two Cargo projects with the Actions, writes the lab's sequences, runs builds and checks
each expected outcome (successes, the profile violation, stale and up-to-date provenance, a
plan-generated sequence from banananation), and exits non-zero on any failure. Rerunning keeps files
you changed (`--restore-examples` puts the lab versions back). Without
`examples/banananation/build/libs/banananation.jar` the plan example is reported MISSING and skipped.

Open **Workspaces → F Prime Sequencing Lab**. Its `README.md` (from `lab/files/README.md`) is the
walkthrough: completion and go-to-definition into the generated API, Mission Reference, compile and
build provenance, stale builds and *Compare with build*, the profile violation, tests, verify and WAT,
`.seq` builds, and the plan ↔ sequence link.

## 4. Another mission dictionary

Any F Prime **v4** topology dictionary (`<Deployment>TopologyDictionary.json`):

```sh
python3 deployment/fprime/setup.py --dictionary <file> --name "<Mission>"
```

A new version of a dictionary: rerun with the new file and `--update` (re-points the parcel; the
same mission and version needs `--update-dictionary`, which replaces the stored upload in place).
Nothing in the workspace is rewritten. `.seq` files are checked against the new dictionary on their
next open or build. Each Cargo project keeps its dictionary copy (`dictionary/`) until **F Prime
project check** with **apply** replaces it; until then its builds and tests refuse to run and name
the project check. Build provenance records the dictionary upload each artifact used, and the Builds
panel says when the parcel now uses another.

Mission editor rules (`lint` in `seqdev/adaptation.js`) are advisory: the editor flags them, builds
do not. Enforce rules in builds with restriction profiles: `#[fprime_main(<profile>)]` checks the
sequence against `profile_<profile>.toml` in the project (new projects get fprime-wasm's `restrict`,
`recommended` and `reference`; edit or add your own). `restrict` allows calls to helper functions in
`src/lib.rs`; `recommended` does not.

## 5. Exported projects in VS Code

A Rust sequence project is an ordinary Cargo project. Download the folder from the workspace, then:

```sh
cd <project> && chmod +x .cargo/wasm-link        # downloads drop file modes
# build/verify/test with exactly the Actions' toolchain (offline, patched):
docker run --rm -v "$PWD":/p -w /p -e HOME=/tmp -e CARGO_TARGET_DIR=/tmp/target plandev-fprime-toolchain:dev \
  sh -c 'fprime-wasm build && fprime-wasm verify --no-build && fprime-wasm test'
```

Upload changed files back with Import; SeqDev reads whatever is saved. Artifacts built outside SeqDev
carry no provenance (shown as such); rebuild with **F Prime compile** to record it.

rust-analyzer in VS Code with stock fprime-wasm 0.1.10 reports `E0618` in the generated API for any
v4 dictionary. Point Cargo at a patched copy of the macros crate, as the image does:

```sh
cp -r ~/.cargo/registry/src/*/fprime_macros-0.1.10 ~/fprime_macros && rm ~/fprime_macros/.cargo-checksum.json
patch -d ~/fprime_macros -p1 < deployment/fprime/toolchain/fprime_macros-0.1.10-command-hygiene.patch
patch -d ~/fprime_macros -p1 < deployment/fprime/toolchain/fprime_macros-0.1.10-host-stub.patch
# ~/.cargo/config.toml (not the project's, which is managed):
#   [patch.crates-io]
#   fprime_macros = { path = "/Users/<you>/fprime_macros" }
```

Local builds also need `rustup target add wasm32v1-none` and binaryen's `wasm-opt` on the PATH. The
image route is verified; the local-patch recipe follows the image's steps but has not been run.

## Browser connectivity and shared deployments

Browsers connect to rust-analyzer directly over WebSockets; builds go from the action server to the
internal build port.

| Port | | |
|---|---|---|
| 9257 | rust-analyzer over WebSockets (`/lsp`) | browsers; `FPRIME_LSP_PORT` |
| 9258 | builds, tests, verify | action server only; never publish it |

The editor connects to `FPRIME_LSP_URL` if set when building `seqdev/`, else
`ws(s)://<host the SeqDev page came from>:9257/lsp`. The connection carries the SeqDev cookies and
the service authorizes every request with them against the workspace service, so the LSP must be
served under the **same host name** as SeqDev, and over `wss://` when SeqDev is on HTTPS. Locally
nothing needs configuring. For other people's browsers, every `PUBLIC_*_CLIENT_URL` of the UI and
`ORIGIN` must use the server's name instead of `localhost`.

**HTTPS reverse proxy** (one name, TLS terminated at the proxy; not yet validated): route `/` to the
UI and give each service its own path or port. Build `seqdev/` with
`FPRIME_LSP_URL=wss://seqdev.example.org/lsp`, rerun `setup.py`, and proxy `/lsp` with WebSocket
upgrade:

```nginx
location /lsp {
  proxy_pass http://fprime_toolchain:9257/lsp;
  proxy_http_version 1.1;
  proxy_set_header Upgrade $http_upgrade;
  proxy_set_header Connection "upgrade";
  proxy_read_timeout 1h;
}
```

Validated so far: localhost, and a second host name (the machine's LAN address) with the UI
container. Not validated: a browser on another machine, HTTPS.

## Resources and configuration

The toolchain container is limited to 6 GB / 4 CPUs (`FPRIME_TOOLCHAIN_MEMORY`, `_CPUS`); give Docker
8 GB or more for the stack plus the toolchain, and ~15 GB disk for images. Size memory as sessions ×
~1 GB + builds × ~0.5 GB.

| Variable (`docker-compose-fprime.yml`) | Default | |
|---|---|---|
| `FPRIME_MAX_SESSIONS` / `_PER_USER` | 5 / 3 | rust-analyzer sessions (one per open Cargo project per user, ~0.9 GB each) |
| `FPRIME_IDLE_SECONDS` | 900 | idle sessions are closed; the editor resumes on the next edit |
| `FPRIME_MAX_BUILDS` | 2 | concurrent builds; more wait, then fail as busy |
| `FPRIME_BUILD_TIMEOUT_SECONDS` | 600 | a build and everything it started is killed after this |
| `FPRIME_PROCESS_MAX_DATA_BYTES` | 0 (off) | per-process heap limit for user processes |
| `FPRIME_MAX_WAT_BYTES` | 524288 | "F Prime view WAT" output cap |
| `FPRIME_CACHE_DAYS` | 14 | per-user build caches (~0.4 GB) unused this long are deleted at startup |
| `FPRIME_TOOLCHAIN_IMAGE` | `plandev-fprime-toolchain:dev` | |

Action settings (kept across `setup.py` reruns): `toolchainUrl` (default
`http://fprime_toolchain:9258`); for F Prime compile, `seqTimeBase` (passed to `fprime-seqgen --timebase`).

**Security.** Builds and rust-analyzer run project code (build scripts, proc macros) only in the
toolchain container, on a network shared only with the workspace service and action server. Every
request is authorized with the user's own token and role; each PlanDev user gets their own uid;
user processes cannot open network sockets (seccomp); the container has a read-only root
filesystem, almost all capabilities dropped, and memory/CPU/pids limits; crates come only from the
image (vendored, offline). It is not a hardened multi-tenant sandbox: no per-user memory or disk
quotas, uids plus seccomp in one container. Run it under gVisor or similar if that matters.

## Known limitations

- **amd64 is unverified.** The image is built and tested on linux/arm64 (Apple silicon). The
  Dockerfile pins checksums for amd64 too, but rustc crashes under Docker Desktop's x86 emulation, so
  it needs native amd64 hardware to check.
- **F Prime v4 dictionaries only** for Rust (fprime-wasm 0.1.10 fails on v3 with *missing field
  `constants`*); `.seq` works with both.
- **A successful build is not operational validation**: it compiles, satisfies its profile and loads
  within `sequencer.toml` limits. Argument ranges and command effects are not checked. `fprime-seqgen`
  itself accepts missing/extra arguments; the compile Action's dictionary check catches them first.
- **Provenance is editable metadata**, not proof of origin. Freshness compares saved files and the
  recorded dictionary upload / adaptation version, not the toolchain version. Renamed sources are not
  followed; *Compare with build* searches the recorded version, then the 50 newest of that path.
- **Managed files** (`user.managedBy` metadata) are a maintenance hint, not access control; they are
  hidden by default and left out of Find in workspace unless asked for.
- **Templates** produce one Rust sequence per activity; no multi-activity composition, no source map
  back to the template. Absolute times need an explicit epoch (`{{rust-epoch-us startTime epoch=".."}}`);
  examples in `seqdev/examples/`.
- Only crates vendored in the image are available to builds. To add one: add it to
  `toolchain/vendor-manifest/Cargo.toml`, `cargo generate-lockfile` there, rebuild the image, run
  `toolchain/test/run.sh`.
- rust-analyzer can answer *content modified* to Go to definition mid-edit (retry works).
  `fprime-wasm test` takes one name filter; a run with no tests reports SUCCESS.

## Patches

Two local patches to `fprime_macros` 0.1.10, applied in the image and recorded in each build's
provenance; not reported upstream.

- `command-hygiene`: generated command functions call `command(..)` unhygienically, so any dictionary
  command with an argument named `command` fails with `E0618`; every v4 deployment has one.
- `host-stub`: `#[fprime_main]` built for the host is an empty program, so `cargo test` works with
  Cargo's own `src/bin/*.rs` discovery and no per-sequence `[[bin]]` entries.

`toolchain/test/run.sh [image]` runs the smoke test (reproduces the first bug against the unpatched
release, checks both patches leave modules byte-identical where the release builds, profiles,
`fprime-seqgen`) and the service's unit tests, offline. To move to another fprime-wasm release:
update `vendor-manifest/` and the Dockerfile ARG, update or drop the patches and the profile
checksums, rebuild, run `run.sh`.

## Troubleshooting

| Symptom | Fix |
|---|---|
| Builds fail: *toolchain service is unreachable* | A service was recreated without `docker-compose-fprime.yml`. Add `COMPOSE_FILE` to `.env` (section 1) and `docker compose up -d`. |
| Rust files get only highlighting, "Code help unavailable" | The browser cannot reach `ws://<SeqDev host>:9257/lsp`: is `fprime_toolchain` up, is the port published? |
| Builds refused: *project's dictionary … differs from the parcel dictionary* | Intended after a dictionary change: run **F Prime project check**, then again with **apply**. |
| `setup.py`: *parcel … uses another command dictionary or adaptation* | Nothing was changed. `--update` to re-point it, or another `--name`. |
| `npm ci` fails building the languages package | Node < 22, or `--ignore-scripts`. |
| Download-built project: *could not exec the linker … Permission denied* | `chmod +x .cargo/wasm-link`. |

## Layout

| Path | |
|---|---|
| `toolchain/` | image and service (`server.py`): rust-analyzer over WebSockets, builds; `test/` |
| `docker-compose-fprime.yml` | adds the service to a stack |
| `seqdev/` | the SeqDev adaptation and Action bundles (`npm test`) |
| `setup.py` | installs dictionary, adaptation, parcel, workspace, Actions |
| `lab/` | the Sequencing Lab files and `seed_lab.py` |

The editor languages are in `plandev-sequence-languages`; the dictionary parser
(`sequencing-server/plugins/fprime-dictionary-parser`) and the Rust template helpers
(`sequencing-server/src/lib/mustache/util/rust.ts`) are in this repository.
