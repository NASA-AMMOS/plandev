"""Temporary 2.12b worker. Check or build from Init's response in a separate lease."""
import json
import os
from pathlib import Path
import resource
import shutil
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

# Recreate the returned files as the snapshot worker would, including the linker mode.
for file in json.load(sys.stdin.buffer)['files']:
    relative = Path(file['path'])
    assert not relative.is_absolute() and '..' not in relative.parts
    path = Path('project') / relative
    path.parent.mkdir(parents=True, exist_ok=True)
    with path.open('xb') as out:
        out.write(file['content'].encode('utf-8'))
    if relative == Path('.cargo/wasm-link'):
        path.chmod(0o700)

package = Path('project')
if sys.argv[1] == 'check':
    # 2.21: the files alone resolve and type-check against the image's crates, lockfile unchanged.
    subprocess.run(['cargo', 'check', '--workspace', '--offline', '--locked'], cwd=package, check=True)
    sys.exit(0)
build = [*python, '/usr/local/bin/fprime-project-build', package, 'power']
subprocess.run(build, check=True)
artifact = package / 'out/power.wasm'
good = artifact.read_bytes()
assert good.startswith(b'\0asm')

if sys.argv[1] == 'break':
    # A new sequence needs no manifest edit. Breaking the starter must preserve its verified wasm.
    bins = package / 'src/bin'
    shutil.copyfile(bins / 'power.rs', bins / 'second.rs')
    subprocess.run([*build[:-1], 'second'], check=True)
    assert (package / 'out/second.wasm').read_bytes().startswith(b'\0asm')
    with (bins / 'power.rs').open('a') as source:
        source.write('\ncore::compile_error!("intentional smoke failure");\n')
    failed = subprocess.run(build)
    assert failed.returncode != 0
    assert artifact.read_bytes() == good, 'failed build replaced the verified module'
    print('last good module preserved')
    sys.exit(failed.returncode)
