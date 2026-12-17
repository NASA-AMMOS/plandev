"""Stands in for a misbehaving or well-behaved worker in test/job.test.ts.

    worker.py echo           copies stdin to stdout
    worker.py noisy N        N bytes of logs to stderr around one result line on stdout, then exit 0
    worker.py flood          writes to stdout forever
    worker.py sleep          sleeps; `sleep stubborn` ignores SIGTERM
    worker.py orphan         starts a sleeping child in its group holding the pipes, prints its pid, exits 0
    worker.py escape         the same, but the child leaves the group with setsid
"""
import os
import signal
import subprocess
import sys
import time

mode = sys.argv[1]
if mode == 'echo':
    sys.stdout.buffer.write(sys.stdin.buffer.read())
elif mode == 'noisy':
    n = int(sys.argv[2])
    sys.stderr.write('x' * (n // 2))
    sys.stderr.flush()
    print('{"result":"ok"}', flush=True)
    sys.stderr.write('y' * (n - n // 2))
elif mode == 'flood':
    while True:
        sys.stdout.write('z' * 65536)
elif mode == 'sleep':
    if sys.argv[2:] == ['stubborn']:
        signal.signal(signal.SIGTERM, signal.SIG_IGN)
    print('sleeping', flush=True)
    time.sleep(3600)
elif mode in ('orphan', 'escape'):
    child = subprocess.Popen(['sleep', '60'], start_new_session=mode == 'escape')
    print(child.pid, flush=True)
