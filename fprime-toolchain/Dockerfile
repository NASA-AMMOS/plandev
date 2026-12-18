# Optional F Prime Rust sequencing toolchain: Rust, rust-analyzer, fprime-wasm and wasm-opt at pinned
# versions. Not part of the default PlanDev stack.
#
#   docker build -t plandev-fprime-toolchain fprime-toolchain
#
# The default target is `service`, the toolchain plus its internal HTTP service (service/), run as uid 1000.
# The HTTP service requires a read-only volume at /ws. Standalone commands below need no volume.
# `--target toolchain` builds the toolchain alone, as root.
#
#   health check:
#   docker run --rm plandev-fprime-toolchain sh -c \
#     'rustc -V && cargo -V && rust-analyzer --version && rustfmt -V && fprime-wasm --version && wasm-opt --version'
#
#   launcher check (no host mounts):
#   docker run --rm --read-only --network none --security-opt no-new-privileges:true plandev-fprime-toolchain sh -ec '
#     test "$(stat -c %u:%g:%a /opt/fprime/launcher.py)" = 0:0:444
#     launch() { /usr/bin/python3 -I -S /opt/fprime/launcher.py -- "$@"; }
#     launch /usr/bin/git --version
#     launch /usr/bin/python3 -I -S /usr/local/bin/fprime-project-init --help
#     launch /usr/bin/python3 -I -S /usr/local/bin/fprime-project-build --help'
FROM rust:1.100.0-bookworm AS toolchain

ARG FPRIME_WASM_VERSION=0.1.10
ARG BINARYEN_VERSION=version_132
ARG BINARYEN_SHA256_X86_64=195ddc94f9bc89f45abdabb0b9eea86023d727ba90eac8b35b80f2544fc30572
ARG BINARYEN_SHA256_AARCH64=c58562417836c5d0493d89bdefc434933bdc097db641b483df86bcfa557a107f

# rust-src: rust-analyzer reads core/alloc sources from it. rustfmt: rust-analyzer formats with it.
RUN rustup target add wasm32v1-none && rustup component add rust-analyzer rust-src rustfmt

# install fprime-wasm and remove the cargo registry to reduce image size and prove that subsequent offline steps don't rely on it.
RUN cargo install --locked fprime-wasm --version "${FPRIME_WASM_VERSION}" && rm -rf /usr/local/cargo/registry

# fprime-wasm 0.1.x doesn't bundle wasm-opt: a project's .cargo/wasm-link runs the one on the PATH for
# release links, and if there is none it only warns and leaves the .wasm unoptimised. This is the
# binaryen release that fprime-wasm 0.1.10's CI tests with (version_132). fprime-wasm 0.2 embeds its own
# (version_133, fprime-wasm#22), so remove this step when moving to 0.2.
RUN arch=$(uname -m) \
 && sha=$([ "$arch" = x86_64 ] && echo "$BINARYEN_SHA256_X86_64" || echo "$BINARYEN_SHA256_AARCH64") \
 && curl -sSfLo /tmp/binaryen.tgz "https://github.com/WebAssembly/binaryen/releases/download/${BINARYEN_VERSION}/binaryen-${BINARYEN_VERSION}-${arch}-linux.tar.gz" \
 && echo "$sha  /tmp/binaryen.tgz" | sha256sum -c - \
 && tar xzf /tmp/binaryen.tgz -C /opt && rm /tmp/binaryen.tgz \
 && ln -s "/opt/binaryen-${BINARYEN_VERSION}/bin/wasm-opt" /usr/local/bin/wasm-opt

# Projects resolve and build offline from crates vendored here at image build time: the fprime_* crates an
# `fprime-wasm init` project depends on, plus their dependencies, pinned by vendor-manifest/Cargo.lock and
# read-only. Cargo reads /.cargo/config.toml from every project directory (/ is an ancestor of all of them),
# so the source replacement and offline mode need no per-project setup.
COPY vendor-manifest /opt/fprime/vendor-manifest
RUN mkdir /.cargo \
 && cd /opt/fprime/vendor-manifest \
 && cargo vendor --locked --versioned-dirs /opt/fprime/vendor > /.cargo/config.toml \
 && printf '\n[net]\noffline = true\n' >> /.cargo/config.toml \
 && rm -rf /usr/local/cargo/registry /opt/fprime/vendor-manifest \
 && chmod -R a+rX /opt/fprime /.cargo

# fprime_macros 0.1.10 (and 0.2.0-rc.6) calls `command(..)` unqualified in generated command functions, so a
# dictionary command with an argument named `command` shadows it and fails with E0618. Every F Prime v4
# deployment has one: Svc.FileManager.ShellCommand(command, logFileName). Projects build against a patched
# copy of the vendored crate; the vendored original stays as it is. Drop this when upstream qualifies the call.
#
# host-stub: `cargo test` builds every bin for the host, and 0.1.10's #[fprime_main] only builds for wasm, so
# `init` gates each sequence behind a `[[bin]] required-features = ["wasm"]` entry. Backported from 0.2's
# #[fprime_main] (fprime-wasm#24), which gives a host build a stub entry point instead, so Cargo's own
# discovery of src/bin/*.rs is enough. The .wasm is unchanged. Drop this on moving to 0.2.
COPY fprime_macros-*.patch /opt/fprime/patches/
RUN cp -r "/opt/fprime/vendor/fprime_macros-${FPRIME_WASM_VERSION}" /opt/fprime/fprime_macros \
 && rm /opt/fprime/fprime_macros/.cargo-checksum.json \
 && patch -d /opt/fprime/fprime_macros -p1 < "/opt/fprime/patches/fprime_macros-${FPRIME_WASM_VERSION}-command-hygiene.patch" \
 && patch -d /opt/fprime/fprime_macros -p1 < "/opt/fprime/patches/fprime_macros-${FPRIME_WASM_VERSION}-host-stub.patch" \
 && printf '\n[patch.crates-io]\nfprime_macros = { path = "/opt/fprime/fprime_macros" }\n' >> /.cargo/config.toml \
 && chmod -R a+rX /opt/fprime

# Use init's release profile and wasm flags. Stub the local code before compiling so we build the
# host and target dependencies without generating bindings or linking a sequence. Let Cargo remove
# just the temporary package, keeping the dependencies and their fingerprints for private job copies.
RUN --network=none --mount=type=bind,source=empty-dictionary.json,target=/tmp/empty-dictionary.json \
    fprime-wasm init /tmp/dependency_seed --dictionary /tmp/empty-dictionary.json \
 && cd /tmp/dependency_seed \
 && printf 'fn main() { let _ = fprime_build::generate; }\n' > build.rs \
 && printf '#![no_std]\nuse fprime_core as _;\n' > src/lib.rs \
 && export CARGO_TARGET_DIR=/opt/fprime/target-seed \
 && cargo generate-lockfile --offline \
 && cargo build --frozen --lib --release --features wasm --target wasm32v1-none \
 && cargo clean --frozen --release --target wasm32v1-none -p dependency_seed \
 && chmod -R a=rX "$CARGO_TARGET_DIR" \
 && cd / && rm -rf /tmp/dependency_seed

# Restriction profiles: `#[fprime_main(<name>)]` reads profile_<name>.toml from the project root. fprime-wasm
# ships them in its example crate, not in the published crates, and `init` doesn't generate them, so they are
# fetched here, pinned by checksum, for new projects to copy.
ARG PROFILES_URL=https://raw.githubusercontent.com/fprime-community/fprime-wasm/v${FPRIME_WASM_VERSION}/crates/example
RUN mkdir -p /opt/fprime/profiles && cd /opt/fprime/profiles \
 && for p in restrict:9cb7d1668953648124421e72e48089fa052c01a58597cfdc5556a293d03c1771 \
             recommended:ad6b481f21710ff4d306b4b0957961f8d0a0c469899e0de0d848fca616565d2b \
             reference:0d6c039719646d19013bb96d255d9175ac29a2cbd7f95601001f54fe70a5cac6; do \
      curl -sSfLo "profile_${p%%:*}.toml" "${PROFILES_URL}/profile_${p%%:*}.toml" \
      && echo "${p#*:}  profile_${p%%:*}.toml" | sha256sum -c - || exit 1; done \
 && chmod -R a+rX /opt/fprime/profiles

# `fprime-project-init`: `fprime-wasm init`, adapted to this image. `fprime-project-build`: build and verify
# one sequence, keeping the last good .wasm. See the scripts.
COPY --chmod=755 fprime-project-init fprime-project-build /usr/local/bin/

FROM node:24.18.0-bookworm-slim AS service-deps

WORKDIR /app
COPY service/package.json service/package-lock.json ./
RUN npm ci --omit=dev --ignore-scripts

FROM toolchain AS service

# Node's binary only: the service needs no npm at runtime. Both stages are bookworm, so its libraries match.
COPY --from=service-deps /usr/local/bin/node /usr/local/bin/node

WORKDIR /app
COPY --from=service-deps /app/node_modules ./node_modules
COPY service/package.json ./
COPY service/src ./src
COPY --chown=0:0 --chmod=0444 launcher/launcher.py /opt/fprime/launcher.py

USER 1000:1000
CMD ["node", "src/main.ts"]
