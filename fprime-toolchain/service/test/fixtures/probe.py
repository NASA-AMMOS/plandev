"""Stands in for a job entry point in test/job.test.ts.

    probe.py report [ARG...]   prints a JSON report on this process and one child it starts
    probe.py child             the child's half: prints its own report
    probe.py exit N            writes a line to each stream, then exits N
"""
import json
import os
import subprocess
import sys


def report():
    with open('/proc/self/status') as f:
        status = dict(line.split(':\t', 1) for line in f.read().splitlines() if ':\t' in line)
    with open('/proc/self/environ', 'rb') as f:
        environ = [e.decode() for e in f.read().split(b'\0') if e]
    return {
        'pid': os.getpid(),
        'pgid': os.getpgrp(),
        'sid': os.getsid(0),
        'ids': [*os.getresuid(), *os.getresgid()],
        'status': {k: status[k].strip() for k in ('Groups', 'CapEff', 'CapPrm', 'NoNewPrivs', 'Seccomp')},
        'cwd': os.getcwd(),
        'environ': environ,
    }


def is_open(fd):
    try:
        os.fstat(fd)
        return True
    except OSError:
        return False


mode = sys.argv[1]
if mode == 'report':
    result = report()
    result['argv'] = sys.argv[2:]
    result['fds'] = [fd for fd in range(1024) if is_open(fd)]
    st = os.stat('.')
    result['cwdStat'] = [st.st_mode & 0o7777, st.st_uid, st.st_gid]
    child = subprocess.run([sys.executable, '-I', '-S', __file__, 'child'], capture_output=True, check=True)
    result['child'] = json.loads(child.stdout)
    print(json.dumps(result))
elif mode == 'child':
    print(json.dumps(report()))
elif mode == 'exit':
    print('to stdout')
    print('to stderr', file=sys.stderr)
    sys.exit(int(sys.argv[2]))
