# Optional F Prime Rust sequencing toolchain: Rust, rust-analyzer, fprime-wasm and wasm-opt at pinned
# versions. Not part of the default PlanDev stack.
#
#   docker build -t plandev-fprime-toolchain fprime-toolchain
#
#   health check:
#   docker run --rm plandev-fprime-toolchain sh -c \
#     'rustc -V && cargo -V && rust-analyzer --version && rustfmt -V && fprime-wasm --version && wasm-opt --version'
FROM rust:1.100.0-bookworm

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
