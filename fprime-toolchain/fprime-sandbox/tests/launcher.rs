// Tests for the launcher, run against the built binary as a separate process.
//
// The "test child" is /bin/sh: the launcher execs a short shell script that prints what it sees (its
// resource limits and its arguments) and exits with a known status, and each test checks that output.
//
// Run these as root (see src/main.rs). The launcher refuses root, so the tests start it as `nobody`, as the
// service will start it as a job's leased user, and `refuses_root` also checks the refusal itself. As a
// normal user they still pass, and `refuses_root` is skipped.
//
// Rust notes: each `#[test]` function is one test, and `cargo test` runs them all in parallel. `assert_eq!(a,
// b, msg)` fails the test if a != b and prints both; `assert!(cond, msg)` fails if cond is false. Comparing
// tuples like `(code, out)` checks several values in one assertion. `unwrap()` means "this can't fail here;
// if it does, fail the test".

use std::os::unix::process::CommandExt;
use std::process::{Command, Output};

// Cargo builds the launcher before the tests and gives its path in this variable.
const SANDBOX: &str = env!("CARGO_BIN_EXE_fprime-sandbox");
// The user and group id of `nobody`, an unprivileged account present in Debian images.
const NOBODY: u32 = 65534;

fn is_root() -> bool {
    // SAFETY: cannot fail, no side effects.
    unsafe { libc::geteuid() == 0 }
}

/// The launcher with `args`, as a non-root job.
fn sandbox(args: &[&str]) -> Command {
    let mut command = Command::new(SANDBOX);
    command.args(args);
    if is_root() {
        // Start it as nobody. Switching from root to another user also drops all of root's capabilities
        // and supplementary groups, so the launcher starts as an ordinary user.
        command.uid(NOBODY).gid(NOBODY);
    }
    command
}

/// Runs `command` to completion and returns its exit code, stdout and stderr.
fn run(command: &mut Command) -> (i32, String, String) {
    let Output { status, stdout, stderr } = command.output().unwrap();
    (status.code().expect("exited by signal"), String::from_utf8(stdout).unwrap(), String::from_utf8(stderr).unwrap())
}

/// (soft, hard) for `name` in a /proc/<pid>/limits listing.
///
/// /proc/self/limits is a table the kernel generates for the reading process, one limit per line:
///
///   Limit                     Soft Limit           Hard Limit           Units
///   Max processes             300                  300                  processes
///   Max core file size        0                    0                    bytes
fn limit<'a>(limits: &'a str, name: &str) -> (&'a str, &'a str) {
    let line = limits.lines().find_map(|line| line.strip_prefix(name)).unwrap_or_else(|| panic!("no {name}"));
    let mut values = line.split_whitespace();
    (values.next().unwrap(), values.next().unwrap())
}

/// The test child: prints its limits, then its arguments one per line in brackets (so empty arguments and
/// spaces show), then exits 7. The trailing "sh" becomes the script's $0; the arguments after it are "$@".
const CHILD: &[&str] = &["/bin/sh", "-c", r#"cat /proc/self/limits; printf '[%s]\n' "$@"; exit 7"#, "sh"];

/// The normal path: the limits are applied, the arguments reach PROGRAM unchanged (even ones that look
/// like launcher options or shell patterns), and PROGRAM's exit status comes back as the launcher's.
#[test]
fn restricts_then_execs_with_argv_and_exit_status() {
    let args = [&["--max-processes", "300", "--"], CHILD, &["a b", "", "--max-processes", "*"]].concat();
    let (code, out, err) = run(&mut sandbox(&args));
    assert_eq!((code, err.as_str()), (7, ""));
    assert_eq!(limit(&out, "Max core file size"), ("0", "0"));
    assert_eq!(limit(&out, "Max processes"), ("300", "300"));
    // The launcher must not touch the file-size limit: the child sees the same value as this test process.
    let ours = std::fs::read_to_string("/proc/self/limits").unwrap();
    assert_eq!(limit(&out, "Max file size"), limit(&ours, "Max file size"), "file size limit changed");
    assert!(out.ends_with("[a b]\n[]\n[--max-processes]\n[*]\n"), "argv: {out}");
}

#[test]
fn defaults_to_4096_processes() {
    let (code, out, _) = run(&mut sandbox(&[&["--"], CHILD].concat()));
    assert_eq!(code, 7);
    assert_eq!(limit(&out, "Max processes"), ("4096", "4096"));
}

/// Each bad command line exits 125 with a message, and PROGRAM (`echo ran`) never runs: stdout stays empty.
#[test]
fn rejects_invalid_settings_without_running() {
    for args in [
        &[][..],                                                // nothing at all
        &["/bin/echo", "ran"],                                  // no `--`
        &["--"],                                                // no PROGRAM
        &["--max-processes"],                                   // option without a value
        &["--max-processes", "0", "--", "/bin/echo", "ran"],    // zero
        &["--max-processes", "-1", "--", "/bin/echo", "ran"],   // negative
        &["--max-processes", "lots", "--", "/bin/echo", "ran"], // not a number
        &["--max-procs", "10", "--", "/bin/echo", "ran"],       // unknown option
        &["--", "echo", "ran"],                                 // relative PROGRAM
    ] {
        let (code, out, err) = run(&mut sandbox(args));
        assert_eq!((code, out.as_str()), (125, ""), "{args:?}");
        assert!(err.starts_with("fprime-sandbox: "), "{args:?}: {err}");
    }
}

/// If a limit can't be set, the launcher stops instead of running PROGRAM without it.
#[test]
fn fails_before_exec_when_a_limit_cannot_be_set() {
    let mut command = sandbox(&["--max-processes", "1000", "--", "/bin/echo", "ran"]);
    // To make setrlimit fail, start the launcher with a hard process limit of 100. As an unprivileged user
    // it can't raise that to the 1000 requested. pre_exec runs this code in the new process just before the
    // launcher starts (after the switch to nobody). It is `unsafe` because only a few simple system calls
    // are allowed at that point, and setrlimit is one of them.
    // SAFETY: only async-signal-safe calls between fork and exec.
    unsafe {
        command.pre_exec(|| {
            let limit = libc::rlimit { rlim_cur: 100, rlim_max: 100 };
            if libc::setrlimit(libc::RLIMIT_NPROC, &limit) != 0 {
                return Err(std::io::Error::last_os_error());
            }
            Ok(())
        });
    }
    let (code, out, err) = run(&mut command);
    assert_eq!((code, out.as_str()), (125, ""));
    assert!(err.contains("RLIMIT_NPROC"), "{err}");
}

/// A missing PROGRAM exits 127; one that exists but can't be run (a text file) exits 126.
#[test]
fn reports_a_missing_or_unexecutable_program() {
    let (code, _, err) = run(&mut sandbox(&["--", "/no/such/program"]));
    assert_eq!(code, 127, "{err}");
    let (code, _, err) = run(&mut sandbox(&["--", "/etc/hostname"]));
    assert_eq!(code, 126, "{err}");
}

/// Started as root, or as a normal user in root's group, the launcher refuses and PROGRAM never runs.
#[test]
fn refuses_root() {
    if !is_root() {
        eprintln!("skipped: needs root");
        return;
    }
    // Command::new(SANDBOX) directly rather than sandbox(), so it runs as root.
    let (code, out, err) = run(Command::new(SANDBOX).args(["--", "/bin/echo", "ran"]));
    assert_eq!((code, out.as_str()), (125, ""), "{err}");
    // Root's group alone is refused too, though switching to nobody has dropped every capability, so the
    // capability check would not catch this case.
    let (code, out, err) = run(Command::new(SANDBOX).args(["--", "/bin/echo", "ran"]).uid(NOBODY).gid(0));
    assert_eq!((code, out.as_str()), (125, ""), "{err}");
    assert!(err.contains("root"), "{err}");
}

/// A non-root job still holding a supplementary group is refused, and PROGRAM never runs.
#[test]
fn refuses_supplementary_groups() {
    if !is_root() {
        eprintln!("skipped: needs root");
        return;
    }
    // Not sandbox(): Command's uid() clears supplementary groups. Switch to nobody by hand instead, keeping
    // one extra group (100, `users`). The order matters: only root may set groups and its gid.
    let mut command = Command::new(SANDBOX);
    command.args(["--", "/bin/echo", "ran"]);
    // SAFETY: only async-signal-safe calls between fork and exec.
    unsafe {
        command.pre_exec(|| {
            let groups = [100 as libc::gid_t];
            if libc::setgroups(1, groups.as_ptr()) != 0 || libc::setgid(NOBODY) != 0 || libc::setuid(NOBODY) != 0 {
                return Err(std::io::Error::last_os_error());
            }
            Ok(())
        });
    }
    let (code, out, err) = run(&mut command);
    assert_eq!((code, out.as_str()), (125, ""), "{err}");
    assert!(err.contains("supplementary groups"), "{err}");
}
