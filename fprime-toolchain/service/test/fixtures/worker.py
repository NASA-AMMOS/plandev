"""Stands in for a misbehaving or well-behaved worker in test/supervise.test.ts and test/cleanup.test.ts.

    worker.py build INPUT OUTPUT EXIT  checks stdin, leaves scratch, then replies or waits for cancellation
    worker.py echo           copies stdin to stdout
    worker.py noisy N        N bytes of logs to stderr around one result line on stdout, then exit 0
    worker.py flood          writes to stdout forever
    worker.py sleep          sleeps; `sleep stubborn` ignores SIGTERM
    worker.py orphan         starts a sleeping child in its group holding the pipes, prints its pid, exits 0
    worker.py escape         the same, but the child leaves the group with setsid
    worker.py hold           creates private job files and waits for the other job's checks
    worker.py check-peer DIR PID  checks write and signal permissions against a live peer
    worker.py litter LINK... leaves a mess in its directory (see below) and a setsid child, prints its pid, sleeps
    worker.py touch NAME     creates NAME in its directory
    worker.py ls             prints its directory's entries as JSON
"""
import errno
import json
import os
import signal
import subprocess
import sys
import tempfile
import time

FILES = ('scratch', 'target/dependency', 'out/sequence.wasm')

mode = sys.argv[1]
if mode == 'echo':
    sys.stdout.buffer.write(sys.stdin.buffer.read())
elif mode == 'build':
    expected, output, status = sys.argv[2:]
    assert json.load(sys.stdin) == json.loads(expected)
    os.mkdir('source')
    print(output, end='', flush=True)
    if status == 'wait':
        signal.pause()
    sys.exit(int(status))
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
elif mode == 'hold':
    os.mkdir('target')
    os.mkdir('out')
    for name in FILES:
        with open(name, 'x') as f:
            f.write(str(os.getuid()))
        os.chmod(name, 0o666)  # Only the private job directory should prevent a peer's write.
    print('ready', flush=True)
    time.sleep(60)
elif mode == 'check-peer':
    peer, pid = sys.argv[2:]
    for name in FILES:
        try:
            with open(os.path.join(peer, name), 'w') as f:
                f.write('changed')
        except PermissionError:
            continue
        raise RuntimeError(f'could write peer file {name}')
    try:
        os.kill(int(pid), 0)  # Check permission without actually delivering a signal.
    except PermissionError:
        pass
    else:
        raise RuntimeError('could signal peer')

    os.mkdir(os.environ['TMPDIR'])
    with tempfile.NamedTemporaryFile() as f:
        if os.path.dirname(f.name) != os.environ['TMPDIR']:
            raise RuntimeError('temporary file outside job TMPDIR')
    for directory in ('/tmp', '/dev/shm'):
        try:
            with tempfile.NamedTemporaryFile(dir=directory):
                raise RuntimeError(f'shared {directory} is writable')
        except OSError as err:
            if err.errno not in (errno.EROFS, errno.ENOENT, errno.EACCES):
                raise
elif mode == 'litter':
    # Directories and files it can't read, write or search, a sticky directory, symlinks out of its
    # directory, and that directory itself left with no permissions.
    os.makedirs('a/b/c')
    with open('a/b/c/f', 'w') as f:
        f.write('x')
    os.chmod('a/b/c/f', 0)
    os.chmod('a/b/c', 0)
    os.chmod('a/b', 0o500)
    os.mkdir('locked', 0)
    os.mkdir('sticky')
    open('sticky/f', 'w').close()
    os.chmod('sticky', 0o1700)
    for i, target in enumerate(sys.argv[2:]):
        os.symlink(target, f'link{i}')
    child = subprocess.Popen(['sleep', '60'], start_new_session=True)
    os.chmod('.', 0)
    print(child.pid, flush=True)
    time.sleep(3600)
elif mode == 'touch':
    open(sys.argv[2], 'x').close()
elif mode == 'ls':
    print(json.dumps(sorted(os.listdir('.'))))
