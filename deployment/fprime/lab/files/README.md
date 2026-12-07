# F Prime Sequencing Lab

Sequences for the MathDeployment example (dictionary `MathProject.MathDeployment.20260706T1030`
v4.2.0), built with the real F Prime toolchain. Seeded by `deployment/fprime/lab/seed_lab.py`, which
checks every outcome below; rerunning it never overwrites your edits.

## What is here

| Path | What it shows |
|---|---|
| `rust/` | The healthy Cargo project (conventional layout; managed files hidden unless "Show managed files" is on). |
| `rust/src/bin/restricted_checkout.rs` | `#[fprime_main(restrict)]`: a list of steps. Built and verified, unchanged since (**up to date**). |
| `rust/src/bin/recommended_math.rs` | `#[fprime_main(recommended)]`: `if` on a parameter, a `message` event. **Edited after its build** (the wait went from 2 s to 3 s), so its `.wasm` is out of date. |
| `rust/src/bin/unrestricted_sweep.rs` | `#[fprime_main]`, no profile: a `for` loop that restrict and recommended both reject. |
| `rust/src/bin/factor_campaign.rs` + `rust/src/helpers.rs` | A restrict sequence calling reusable helpers from the project's library (`pub mod helpers;` in `src/lib.rs`), each helper itself checked with `#[fprime(restrict)]`. |
| `rust/src/bin/bake_bread_from_plan.rs` | Generated from a plan by sequence template expansion; the banner links back to the plan and activity. |
| `rust/tests/behavior.rs` | Behaviour tests: `factor_campaign` sets FACTOR then runs two operations; `recommended_math` resets FACTOR only when it is not 1.0. |
| `rust/out/*.wasm` | Build outputs. Each records its source, saved version, input hashes, dictionary, toolchain and verify result. |
| `failing/` | A **separate** Cargo project for the intentional Rust failure, so it can't break `rust/`'s builds, tests or code help. |
| `failing/src/bin/profile_violation.rs` | `#[fprime_main(recommended)]` with a `for` loop: the build fails with the profile's message. |
| `sequences/startup.seq` → `startup.bin` | A valid F Prime `.seq`, compiled by `fprime-seqgen`. |
| `sequences/invalid.seq` | Three commands with wrong arguments: the editor and the build both report them against the dictionary. |

## Walkthrough (5–10 minutes)

1. **Open a restricted Rust sequence.** Open `rust/src/bin/restricted_checkout.rs`. The status bar
   shows "Preparing code help…" for a few seconds, then nothing (ready).
2. **Code help.** On a new line in `main`, type `CdhCore.cmdDisp.` — completion lists the dispatcher's
   commands from the dictionary. Hover `CMD_TEST_CMD_1` for its arguments. Put the cursor on it and
   press F12 (Go to definition): the generated API opens read-only below the editor. In
   `factor_campaign.rs`, F12 on `set_factor` opens `src/helpers.rs`; **Back** returns.
3. **Mission Reference.** In the right panel, search `DO_MATH`: its arguments (`val1: F32`,
   `op: MathOp`, `val2: F32`) and the MathOp values. **Insert** puts a call at the cursor.
   Undo the change (or don't save it) to keep the example as it is.
4. **Compile and inspect.** Run **F Prime compile** (Actions) on `restricted_checkout.rs`. The run
   report lists the stages and the written `rust/out/restricted_checkout.wasm`. In the source's
   **Metadata** tab, **Builds** lists it as up to date; open it: its **Build** section shows the
   source and saved version, dictionary, toolchain and patches, size and *verified*, with a link
   back to the source.
5. **A stale output.** Open `rust/src/bin/recommended_math.rs`: **Builds** says the saved source
   changed since this build (the artifact is still the valid record of what was built). **Compare
   with build** shows the edit (`2_000_000` → `3_000_000`). Type something without saving: the
   unsaved edits are reported separately.
6. **A restriction-profile failure.** Open `failing/src/bin/profile_violation.rs`: the editor marks
   the `for` loop. Its earlier **F Prime compile** run (Actions → run history) failed at the
   *profile* stage with the same message and wrote no `.wasm`.
7. **Behaviour tests.** Run **F Prime test** on any file in `rust/`: the tests in
   `rust/tests/behavior.rs` run against the sequences and pass.
8. **Verify an existing module.** Run **F Prime verify** on `rust/out/factor_campaign.wasm`: it is
   loaded and checked against `rust/sequencer.toml` without rebuilding. **F Prime view WAT** shows
   it as WebAssembly text.
9. **Standard `.seq`.** Open `sequences/startup.seq`, run **F Prime compile** → `sequences/startup.bin`.
   `sequences/invalid.seq` is underlined in the editor; compiling it fails at the *dictionary*
   stage with the three located errors, and no `.bin` is written.
10. **Plan ↔ sequence.** Open `rust/src/bin/bake_bread_from_plan.rs`: the banner "Generated from plan
    F Prime Lab plan" opens the plan with its BakeBananaBread activity selected; from the plan, the
    activity's sequence opens this file again. (Only when the seed found the banananation model; it
    says so otherwise.)

A successful build means the sequence compiles, satisfies its profile and loads within the
sequencer limits. It is not a check of operational validity.
