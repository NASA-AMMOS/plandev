"""Temporary 2.12b worker. Build the M1 starter in the lease, optionally breaking it after a good build."""
import os
from pathlib import Path
import resource
import subprocess
import sys

assert os.environ['CARGO_NET_OFFLINE'] == 'true'
assert resource.getrlimit(resource.RLIMIT_CORE) == (0, 0)
assert resource.getrlimit(resource.RLIMIT_NPROC) == (4096, 4096)
for mount in ('/', '/ws', '/tmp'):
    assert os.statvfs(mount).f_flag & os.ST_RDONLY, f'{mount} is writable'
assert not os.path.ismount('/dev/shm')

seed = Path('/opt/fprime/target-seed')
for path in (seed, *seed.rglob('*')):
    assert not os.access(path, os.W_OK), f'{path} is writable'
    assert 'dependency_seed' not in path.name and path.suffix != '.wasm', path
assert any((seed / 'release').rglob('libfprime_build-*.rlib'))
assert any((seed / 'release').rglob('libfprime_macros-*.so'))
assert any((seed / 'wasm32v1-none/release').rglob('libfprime_core-*.rlib'))

for name in ('HOME', 'TMPDIR', 'CARGO_TARGET_DIR'):
    directory = Path(os.environ[name])
    assert directory.parent == Path.cwd()
    directory.mkdir(mode=0o700)

python = [sys.executable, '-I', '-S']
subprocess.run(['/usr/bin/git', '--version'], check=True)
subprocess.run([*python, '/usr/local/bin/fprime-project-init', 'project',
                '--dictionary', '/MathDeploymentTopologyDictionary.json'], check=True)
build = [*python, '/usr/local/bin/fprime-project-build', 'project', 'startup']
subprocess.run(build, check=True)
artifact = Path('project/out/startup.wasm')
good = artifact.read_bytes()
assert good.startswith(b'\0asm')

if sys.argv[1] == 'break':
    with Path('project/src/bin/startup.rs').open('a') as source:
        source.write('\ncore::compile_error!("intentional smoke failure");\n')
    failed = subprocess.run(build)
    assert failed.returncode != 0
    assert artifact.read_bytes() == good, 'failed build replaced the verified module'
    print('last good module preserved')
    sys.exit(failed.returncode)
