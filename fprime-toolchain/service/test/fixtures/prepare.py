"""Prepare the disposable Git repo and independent reference modules before the read-only run."""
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
for mount in ('/', '/tmp'):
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

repo = Path('/ws/flight')
expected = Path('/ws/expected')
os.umask(0o022)  # Other job uids must be able to read Git's objects.


def run(*args, cwd=repo):
    subprocess.run(args, cwd=cwd, check=True)


# The read-only build container needs one repo per revision.
def clone(name):
    workspace = repo.parent / name
    run('git', 'clone', '-q', '--no-hardlinks', repo, workspace)
    return workspace


def commit(workspace):
    run('git', 'add', '-A', cwd=workspace)
    run('git', '-c', 'user.name=Smoke', '-c', 'user.email=smoke@example.com',
        'commit', '-qm', workspace.name, cwd=workspace)
    sha = subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=workspace)
    (expected / f'{workspace.name}.commit').write_bytes(sha)


# Each case changes one input from the same commit. Preserve the dictionary's CRLF.
def edit(name, path, old, new):
    workspace = clone(name)
    file = workspace / path
    data = file.read_bytes()
    assert data.count(old) == 1, path
    file.write_bytes(data.replace(old, new))
    commit(workspace)


# Recreate the returned files from the init step as the snapshot worker would, including the linker mode.
for file in json.load(sys.stdin.buffer)['files']:
    relative = Path(file['path'])
    assert not relative.is_absolute() and '..' not in relative.parts
    path = repo / relative
    path.parent.mkdir(parents=True, exist_ok=True)
    with path.open('xb') as out:
        out.write(file['content'].encode('utf-8'))
    if relative == Path('.cargo/wasm-link'):
        path.chmod(0o700)

# First check the unmodified Init response with its own lockfile.
run('cargo', 'check', '--workspace', '--offline', '--locked')
original_lock = (repo / 'Cargo.lock').read_bytes()

# Same bin name, different packages. The default package deliberately disagrees with the root request.
nested = repo / 'sequences/commissioning'
(nested / 'src/bin').mkdir(parents=True)
for name in ('sequencer.toml', 'profile_restrict.toml'):
    shutil.copyfile(repo / name, nested / name)
(nested / 'Cargo.toml').write_text('''[package]
name = "commissioning"
edition = "2024"

[features]
wasm = []

[dependencies]
mission.workspace = true
''')
manifest = repo / 'Cargo.toml'
manifest.write_text(manifest.read_text().replace(
    'members = ["dictionary"]',
    'members = ["dictionary", "sequences/commissioning"]\ndefault-members = ["sequences/commissioning"]'))
with (repo / 'dictionary/src/lib.rs').open('a') as lib:
    lib.write('\npub fn prepare() { CdhCore.cmdDisp.CMD_NO_OP(); }\n')

starter = (repo / 'src/bin/startup.rs').read_text()
for project, command in ((repo, 'CMD_NO_OP()'), (nested, 'CMD_NO_OP_STRING("commissioning")')):
    (project / 'src/bin/startup.rs').write_text(starter.replace(
        'set_fail_mode(FailMode::Checked);',
        f'set_fail_mode(FailMode::Checked);\n    prepare();\n    CdhCore.cmdDisp.{command};'))
# Exercise a real warning and one intentional error in otherwise valid no_std sequences.
warning = nested / 'src/bin/startup.rs'
warning.write_text(warning.read_text().replace('use mission::*;', 'use mission::*;\nuse core::mem;'))
(repo / 'src/bin/broken.rs').write_text(starter + '\ncore::compile_error!("intentional smoke failure");\n')
run('cargo', 'generate-lockfile', '--offline')

# Cache tests must distinguish revisions even when Git timestamps are identical.
os.environ['GIT_AUTHOR_DATE'] = os.environ['GIT_COMMITTER_DATE'] = '2026-01-01T00:00:00Z'
run('git', 'init', '-q')
commit(repo)

# Name each package directly, without using the worker's source selection or snapshot logic.
# This will be the ground truth for these builds that the smoke test can check against
for project, package in ((repo, 'flight-ops'), (nested, 'commissioning')):
    run('fprime-wasm', 'build', '--', '--package', package, '--bin', 'startup', '--locked', cwd=project)
    module = Path(os.environ['CARGO_TARGET_DIR']) / 'wasm32v1-none/release/startup.wasm'
    run('fprime-wasm', 'verify', '--limits', 'sequencer.toml', module, cwd=project)
    shutil.move(module, expected / f'{package}.wasm')

redirect = clone('redirect')
with (redirect / 'Cargo.toml').open('a') as manifest:
    manifest.write('\n[[bin]]\nname = "startup"\npath = "sequences/commissioning/src/bin/startup.rs"\n')
commit(redirect)

manual = clone('no-autobins')
manifest = manual / 'Cargo.toml'
manifest.write_text(manifest.read_text().replace('[package]', '[package]\nautobins = false'))
commit(manual)

stale = clone('stale-lock')
(stale / 'Cargo.lock').write_bytes(original_lock)  # Predates the commissioning package.
commit(stale)

limits = Path('sequences/commissioning/sequencer.toml')
missing = clone('missing-limits')
(missing / limits).unlink()
commit(missing)

tight = clone('tight-limits')
(tight / limits).write_text((repo / limits).read_text().replace('guest_memory = 8192', 'guest_memory = 1'))
commit(tight)

edit('broken-helper', 'dictionary/src/lib.rs', b'CdhCore.cmdDisp.CMD_NO_OP();',
     b'core::compile_error!("broken shared helper");')

if '--cache' in sys.argv:
    edit('command', 'src/bin/startup.rs', b'CMD_NO_OP();', b'CMD_NO_OP_STRING("edited sequence");')
    edit('dictionary', 'dictionary/commands.json', b'"opcode" : 16777216,', b'"opcode" : 16777471,')
    edit('helper', 'dictionary/src/lib.rs', b'CMD_NO_OP();', b'CMD_NO_OP_STRING("edited helper");')
    edit('profile', 'sequences/commissioning/profile_restrict.toml',
         b'[expressions.method_call.commands]\ndefault = "Allow"',
         b'[expressions.method_call.commands]\ndefault = { Error = { message = "blocked by commissioning profile" } }')

# Building from the working tree instead of the pinned commit must fail.
(repo / 'src/bin/startup.rs').write_text('compile_error!("uncommitted change");\n')
