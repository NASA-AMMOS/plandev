"""Checks that it runs as an ordinary unprivileged job, then (from 2.8c) restricts itself and execs the job.

The Python port of fprime-sandbox (D14). The service will start it as a job's leased uid/gid with

    /usr/bin/python3 -I -S /opt/fprime/launcher.py ...

-I ignores PYTHON* variables, the user site directory and the script's directory; -S skips `site`. So
only the image's standard library is imported, whatever the job's environment or cwd holds.

So far this file holds the privilege checks only. fprime-sandbox/src/main.rs explains the mechanisms
(uids, supplementary groups, capabilities). One addition: the job must inherit no_new_privs, which the
Compose policy sets (`no-new-privileges:true`). With it, exec never grants privileges (no setuid binaries,
no file capabilities), so the checks below stay true for everything the job starts.

Enforcement raises Refused, never `assert`: python3 -O would strip asserts.
"""
import os
import re
import sys

STATUS = '/proc/self/status'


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
