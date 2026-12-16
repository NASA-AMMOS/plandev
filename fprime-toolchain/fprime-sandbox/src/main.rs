//! Restricts itself, then execs one job command in its place.
//!
//!   fprime-sandbox [--max-processes N] -- PROGRAM [ARG...]
//!
//! The toolchain service spawns this as the job's leased uid/gid. It refuses to run as root (uid or gid 0),
//! with supplementary groups or with effective or permitted capabilities. It disables core dumps
//! (RLIMIT_CORE 0) and caps the job uid's processes and threads at N (RLIMIT_NPROC, default 4096), both
//! soft and hard, so the job cannot raise them. It leaves the file-size limit alone. It then execs PROGRAM,
//! an absolute path, with ARGs, the inherited environment and the inherited descriptors.
//!
//! Exit status: PROGRAM's own once exec'd. Otherwise, as env(1) and docker do, 125 if the launcher refused
//! or a restriction failed (PROGRAM never ran), 126 if PROGRAM can't be executed, 127 if it doesn't exist.
//!
//! Test it on Linux as root, so the tests can check the refusal too:
//!
//!   docker run --rm -v "$PWD:/src" -w /src rust:1.100.0-bookworm cargo test --locked
//!
//! Background for readers new to these Linux mechanisms:
//!
//! - exec replaces the running program with another one in the same process: same process id, same
//!   user, same open files. Anything set on the process before exec, such as resource limits (and, from
//!   2.8, the seccomp filter), stays in force for the new program and for every process it starts. So the
//!   launcher sets its restrictions on itself and then becomes the job command. That is why no parent
//!   process stays behind and why the job's exit status is the launcher's.
//! - Resource limits (rlimits, see `man setrlimit`) are per-process ceilings the kernel enforces, copied
//!   to every child. Each has a soft value, the one enforced, and a hard value, the most the soft value
//!   may be raised to. An unprivileged process can lower either but never raise the hard one, so setting
//!   both to the same value makes a limit permanent for the job.
//! - Capabilities (`man capabilities`) split root's powers into separate privileges, such as changing
//!   user ids or killing other users' processes. The effective set is the one the kernel checks right
//!   now. The permitted set contains the powers the process can make effective. Both must be empty.
//! - Supplementary groups are extra group ids a process holds besides its gid, each granting that group's
//!   file permissions. A job must hold none, so only its leased gid applies.
//!
//! Notes on the Rust in this file:
//!
//! - `Result<T, E>` is a value that is either `Ok(T)` or `Err(E)`; functions here return errors as
//!   `Err(message)` rather than throwing. A `?` after an expression means "if this is an error, return it
//!   from this function now", much like an early `return`. `Option<T>` is `Some(T)` or `None`;
//!   `.ok_or(msg)` turns a `None` into `Err(msg)`.
//! - `unsafe { ... }` marks calls into C (here, the C library through the `libc` crate) that the Rust
//!   compiler cannot check. Each one has a `SAFETY:` comment saying why it is fine.

// Build only on Linux: /proc, these rlimits and (from 2.8) seccomp are Linux features.
#[cfg(not(target_os = "linux"))]
compile_error!("fprime-sandbox is Linux-only: run its build and tests in Docker (see src/main.rs)");

use std::ffi::OsString;
use std::io::ErrorKind;
use std::os::unix::process::CommandExt;
use std::path::Path;
use std::process::{Command, ExitCode};

/// RLIMIT_NPROC counts every process and thread the job's uid owns. rustc runs many threads per crate and
/// Cargo compiles crates in parallel, so this needs to be generous. It stops a runaway fork loop, not a
/// normal build.
const DEFAULT_MAX_PROCESSES: libc::rlim_t = 4096;

/// What the command line asked for.
struct Job {
    max_processes: libc::rlim_t,
    // OsString, not String: Linux arguments are arbitrary bytes and need not be valid UTF-8, so they are
    // passed through to PROGRAM untouched.
    program: OsString,
    args: Vec<OsString>,
}

/// Reads the options up to `--`, then PROGRAM and its arguments. Anything unexpected is an error, so a
/// mistake in the caller stops the job instead of running it with the wrong settings.
fn parse(mut argv: impl Iterator<Item = OsString>) -> Result<Job, String> {
    let mut max_processes = DEFAULT_MAX_PROCESSES;
    loop {
        let arg = argv.next().ok_or("expected -- PROGRAM")?;
        match arg.to_str() {
            Some("--") => break,
            Some("--max-processes") => {
                // Take the next argument and parse it as a number. Any step failing (no argument, not
                // text, not a number, or zero) ends in the error message below.
                max_processes = argv
                    .next()
                    .and_then(|v| v.to_str()?.parse().ok())
                    .filter(|&n| n > 0)
                    .ok_or("--max-processes needs a positive integer")?;
            }
            _ => return Err(format!("unknown option {arg:?}")),
        }
    }
    let program = argv.next().ok_or("expected PROGRAM after --")?;
    // An absolute path means the program run is exactly the one named. A bare name like `cargo` would be
    // looked up in PATH, which depends on the environment.
    if !Path::new(&program).is_absolute() {
        return Err("PROGRAM must be an absolute path".into());
    }
    Ok(Job { max_processes, program, args: argv.collect() })
}

/// Checks `status`, the text of /proc/self/status, for no supplementary groups other than `gid` (which
/// grants nothing extra; `docker --user U:G` lists it) and no effective or permitted capabilities.
///
/// /proc/self/status is a text file the kernel generates describing the reading process, one `Name:\tvalue`
/// per line: `Groups:` lists the supplementary group ids (empty when there are none), and `CapEff:` and
/// `CapPrm:` give capability sets in hexadecimal, one bit per capability. A missing or unreadable field is
/// an error, even Groups, so the launcher refuses to run rather than assume there are none.
fn check_privileges(status: &str, gid: libc::gid_t) -> Result<(), String> {
    let field = |name: &str| {
        status
            .lines()
            .filter_map(|line| line.split_once(':'))
            .find(|(key, _)| *key == name)
            .map(|(_, value)| value.trim())
            .ok_or_else(|| format!("no {name} in /proc/self/status"))
    };
    // Node's spawn tries to clear supplementary groups when it sets a uid, but ignores a setgroups() failure.
    if field("Groups")?.split_whitespace().any(|g| g.parse() != Ok(gid)) {
        return Err("refusing to run with supplementary groups".into());
    }
    // A non-root process can still hold capabilities (inherited "ambient" ones, for instance). The supervisor
    // holds four (D1); this checks none of them leaked into the job.
    for name in ["CapEff", "CapPrm"] {
        let caps = u64::from_str_radix(field(name)?, 16).map_err(|_| format!("invalid {name} in /proc/self/status"))?;
        if caps != 0 {
            return Err(format!("refusing to run with {name} = {caps:#x}"));
        }
    }
    Ok(())
}

/// Sets both the soft and the hard value of one resource limit, which makes it permanent for this process
/// and everything it starts. `name` is only for the error message.
fn set_limit(name: &str, resource: libc::__rlimit_resource_t, value: libc::rlim_t) -> Result<(), String> {
    let limit = libc::rlimit { rlim_cur: value, rlim_max: value };
    // setrlimit returns 0 on success, and on failure -1 with the reason in errno (read by last_os_error).
    // It fails, for example, when asked to raise a hard limit, which only a privileged process may do.
    // SAFETY: setrlimit only reads the struct, which outlives the call.
    if unsafe { libc::setrlimit(resource, &limit) } != 0 {
        return Err(format!("setting {name} to {value}: {}", std::io::Error::last_os_error()));
    }
    Ok(())
}

/// Checks this process is an ordinary unprivileged user, then applies the limits. Any failure stops the
/// launcher before PROGRAM runs.
fn restrict(job: &Job) -> Result<(), String> {
    // Every process has a real user and group id (who started it) and an effective one (whose permissions
    // apply now); a setuid program is how they come to differ. Refuse if any is 0, root's id: a job running
    // as root, or in root's group, could read or change files meant only for the supervisor.
    // SAFETY: these getters cannot fail and have no side effects.
    let ids = unsafe { [libc::getuid(), libc::geteuid(), libc::getgid(), libc::getegid()] };
    if ids.contains(&0) {
        return Err("refusing to run as root (uid or gid 0)".into());
    }
    let status = std::fs::read_to_string("/proc/self/status").map_err(|e| format!("reading /proc/self/status: {e}"))?;
    // SAFETY: cannot fail, no side effects.
    check_privileges(&status, unsafe { libc::getgid() })?;
    // A core dump is a file of a crashed process's memory. Turning them off keeps a crashing compiler from
    // writing large files, possibly holding request data, into scratch.
    set_limit("RLIMIT_CORE", libc::RLIMIT_CORE, 0)?;
    set_limit("RLIMIT_NPROC", libc::RLIMIT_NPROC, job.max_processes)
}

/// Prints the reason and exits with 125: the launcher stopped before running PROGRAM.
fn refuse(reason: String) -> ExitCode {
    eprintln!("fprime-sandbox: {reason}");
    ExitCode::from(125)
}

fn main() -> ExitCode {
    // skip(1) drops argv[0], the launcher's own path.
    let job = match parse(std::env::args_os().skip(1)) {
        Ok(job) => job,
        Err(reason) => return refuse(reason),
    };
    if let Err(reason) = restrict(&job) {
        return refuse(reason);
    }
    // exec() turns this process into PROGRAM. On success it never returns: from here on the process is
    // PROGRAM, still under the limits above. It returns only if the exec failed. Rust's runtime ignores
    // SIGPIPE by default; Command puts the default back, so PROGRAM behaves as if started from a shell.
    let err = Command::new(&job.program).args(&job.args).exec();
    eprintln!("fprime-sandbox: executing {:?}: {err}", job.program);
    ExitCode::from(if err.kind() == ErrorKind::NotFound { 127 } else { 126 })
}

#[cfg(test)]
mod tests {
    use super::check_privileges;

    const CLEAN: &str = "Groups:\t\nCapPrm:\t0000000000000000\nCapEff:\t0000000000000000\n";

    #[test]
    fn requires_no_groups_and_no_effective_or_permitted_capabilities() {
        check_privileges(CLEAN, 1000).unwrap();
        check_privileges(&CLEAN.replace("Groups:\t", "Groups:\t1000 "), 1000).unwrap();
        assert!(check_privileges(&CLEAN.replace("Groups:\t", "Groups:\t1000 100 "), 1000).is_err());
        assert!(check_privileges(&CLEAN.replace("CapPrm:\t0", "CapPrm:\t1"), 1000).is_err());
        assert!(check_privileges(&CLEAN.replace("CapEff:\t0", "CapEff:\t1"), 1000).is_err());
    }

    #[test]
    fn rejects_missing_or_malformed_fields() {
        for field in ["Groups", "CapEff", "CapPrm"] {
            assert!(check_privileges(&CLEAN.replace(field, "Other"), 1000).is_err(), "{field}");
        }
        assert!(check_privileges(&CLEAN.replace("CapPrm:\t0", "CapPrm:\tx"), 1000).is_err());
    }
}
