"""Restricts itself, then execs one job command in its place.

    /usr/bin/python3 -I -S launcher.py [--max-processes N] [--cwd DIR] -- PROGRAM [ARG...]

It replaced 2.7's Rust launcher, fprime-sandbox (D14). The service will start it as a job's leased
uid/gid from /opt/fprime/launcher.py. -I ignores PYTHON* variables, the user site directory and
the script's directory; -S skips `site`. So only the image's standard library is imported, whatever the
job's environment or cwd holds.

It refuses to run as root (any uid or gid 0), with supplementary groups, with effective or permitted
capabilities or without no_new_privs, which the Compose policy sets (`no-new-privileges:true`). With
no_new_privs, exec never grants privileges (no setuid binaries, no file capabilities), so these checks
stay true for everything the job starts. With --cwd it then changes to DIR, an absolute path, as the
job's uid: Node can't make a 0700 job directory spawn's cwd, since libuv changes directory before it
drops root, and the service's root has no DAC_OVERRIDE. It sets RLIMIT_CORE to 0 and RLIMIT_NPROC to N
(default 4096), soft and hard, and leaves the file-size limit alone. It then execs PROGRAM, an absolute path, with ARGs,
the environment it was started with and the inherited descriptors, keeping its pid and process group.

Python changes two things at startup that a job must not inherit, so this undoes them before exec: it
ignores SIGPIPE and SIGXFSZ (ignored signals survive exec), and in the C locale it adds LC_CTYPE=C.UTF-8
to its environment (PEP 538; no flag that -I honors turns that off). So PROGRAM gets default signal
handling and the environment from /proc/self/environ, the one this process was started with.

Exit status: PROGRAM's own once exec'd. Otherwise 125 if the launcher refused or a setup step failed
(PROGRAM never ran), 126 if PROGRAM can't be executed, 127 if it doesn't exist. Diagnostics go to stderr.

Enforcement raises Refused, never `assert`: python3 -O would strip asserts.

Background for readers new to these Linux mechanisms:

- exec replaces the running program with another in the same process: same pid, user and open files.
  Resource limits set before exec stay in force for the new program and everything it starts, so the
  launcher restricts itself and then becomes the job. No parent stays behind, and the job's exit status
  is the launcher's.
- Resource limits (`man setrlimit`) have a soft value, the one enforced, and a hard value, the most the
  soft value may be raised to. An unprivileged process can lower either but never raise the hard one, so
  setting both to one value makes it permanent for the job. RLIMIT_NPROC counts every process and thread
  the job's uid owns; RLIMIT_CORE 0 keeps a crashing compiler from dumping memory into scratch.
- Capabilities (`man capabilities`) split root's powers into separate privileges. The effective set is
  what the kernel checks now; the permitted set is what the process can make effective. Both must be
  empty.
- Supplementary groups are extra group ids a process holds besides its gid, each granting that group's
  file permissions. A job must hold none, so only its leased gid applies.
- Every process has real, effective and saved user and group ids. A non-root process can switch back to
  its saved id, so all three must be non-zero.
"""
import os
import re
import resource
import signal
import sys

STATUS = '/proc/self/status'
DEFAULT_MAX_PROCESSES = 4096  # rustc and Cargo run many threads; this stops fork loops, not builds


class Refused(Exception):
    """The launcher must stop before running anything. The caller prints it and exits 125."""


def check_status(status, gid):
    """Checks `status`, the text of /proc/self/status, for no supplementary groups other than `gid`, no
    effective or permitted capabilities, and no_new_privs set. A missing or malformed field refuses."""
    fields = {}
    for line in status.splitlines():
        key, sep, value = line.partition(':')
        if sep:
            fields.setdefault(key, value.strip())

    def field(name):
        if name not in fields:
            raise Refused(f'no {name} in {STATUS}')
        return fields[name]

    # Node's spawn tries to clear supplementary groups when it sets a uid, but ignores a setgroups() failure.
    # The kernel prints plain decimal, so comparing text refuses anything unexpected.
    if any(g != str(gid) for g in field('Groups').split()):
        raise Refused('refusing to run with supplementary groups')
    for name in ('CapEff', 'CapPrm'):
        caps = field(name)
        if not re.fullmatch('[0-9a-f]+', caps):
            raise Refused(f'invalid {name} in {STATUS}')
        if int(caps, 16):
            raise Refused(f'refusing to run with {name} = 0x{caps}')
    if field('NoNewPrivs') != '1':
        raise Refused('refusing to run without no_new_privs (Docker: no-new-privileges)')


def check_process():
    """Refuses root ids (real, effective or saved; uid or gid) and anything check_status refuses."""
    if sys.platform != 'linux':
        raise Refused('Linux only')
    ids = (*os.getresuid(), *os.getresgid())
    if 0 in ids:
        raise Refused('refusing to run as root (uid or gid 0)')
    try:
        with open(STATUS, encoding='ascii') as f:
            status = f.read()
    except (OSError, ValueError) as e:
        raise Refused(f'reading {STATUS}: {e}') from None
    check_status(status, os.getgid())


def parse(argv):
    """Returns (max_processes, cwd or None, program, args) from the arguments after the script name."""
    max_processes = DEFAULT_MAX_PROCESSES
    cwd = None
    argv = iter(argv)
    while (arg := next(argv, None)) != '--':
        if arg is None:
            raise Refused('expected -- PROGRAM')
        value = next(argv, '')
        if arg == '--cwd':
            if not value.startswith('/'):
                raise Refused('--cwd needs an absolute path')
            cwd = value
            continue
        if arg != '--max-processes':
            raise Refused(f'unknown option {arg!r}')
        if not re.fullmatch('[0-9]+', value) or int(value) == 0:
            raise Refused('--max-processes needs a positive integer')
        max_processes = int(value)
    program = next(argv, None)
    if program is None:
        raise Refused('expected PROGRAM after --')
    if not program.startswith('/'):
        raise Refused('PROGRAM must be an absolute path')
    return max_processes, cwd, program, list(argv)


def set_limit(name, resource_id, value):
    """Sets the soft and hard value, so the job can't raise it."""
    try:
        resource.setrlimit(resource_id, (value, value))
    except (OSError, ValueError, OverflowError) as e:
        raise Refused(f'setting {name} to {value}: {e}') from None


def original_environ():
    """The environment this process was started with, before Python's locale coercion changed it."""
    try:
        with open('/proc/self/environ', 'rb') as f:
            entries = f.read().split(b'\0')
    except OSError as e:
        raise Refused(f'reading /proc/self/environ: {e}') from None
    return dict(entry.partition(b'=')[::2] for entry in entries if entry.find(b'=') > 0)


def main(argv):
    try:
        max_processes, cwd, program, args = parse(argv)
        check_process()
        if cwd is not None:
            try:
                os.chdir(cwd)
            except (OSError, ValueError) as e:
                raise Refused(f'changing to {cwd!r}: {e}') from None
        env = original_environ()
        set_limit('RLIMIT_CORE', resource.RLIMIT_CORE, 0)
        set_limit('RLIMIT_NPROC', resource.RLIMIT_NPROC, max_processes)
        signal.signal(signal.SIGPIPE, signal.SIG_DFL)
        signal.signal(signal.SIGXFSZ, signal.SIG_DFL)
    except Refused as e:
        print(f'launcher.py: {e}', file=sys.stderr)
        return 125
    try:
        os.execve(program, [program, *args], env)
    except FileNotFoundError as e:
        print(f'launcher.py: executing {program!r}: {e}', file=sys.stderr)
        return 127
    except OSError as e:
        print(f'launcher.py: executing {program!r}: {e}', file=sys.stderr)
        return 126


if __name__ == '__main__':
    try:
        sys.exit(main(sys.argv[1:]))
    except Exception as e:  # a bug, not a refusal: still exit 125, since PROGRAM never ran
        print(f'launcher.py: {e!r}', file=sys.stderr)
        sys.exit(125)
