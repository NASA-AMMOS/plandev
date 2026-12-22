"""Run from fprime-toolchain with python3 -B -m unittest -v test_project_build."""
from concurrent.futures import ThreadPoolExecutor
import hashlib
import io
import json
import os
from pathlib import Path
import runpy
import shutil
import stat
import subprocess
import sys
import tarfile
import tempfile
import unittest
from unittest import mock

# Load the extensionless worker without starting a job.
SCRIPT = Path(__file__).with_name('fprime-project-build')
WORKER = runpy.run_path(str(SCRIPT))
find_project, pin_commit = WORKER['find_project'], WORKER['pin_commit']
extract, extract_commit, JobError = WORKER['extract'], WORKER['extract_commit'], WORKER['JobError']


def tar(*members):
    """A tar stream of (TarInfo, data) pairs."""
    data = io.BytesIO()
    with tarfile.open(fileobj=data, mode='w', format=tarfile.PAX_FORMAT) as archive:
        for info, content in members:
            info.size = len(content)
            archive.addfile(info, io.BytesIO(content))
    return data.getvalue()


def entry(name, kind=tarfile.REGTYPE, content=b'', linkname=''):
    info = tarfile.TarInfo(name)
    info.type, info.linkname, info.mode = kind, linkname, 0o755
    return info, content


class FindProject(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name) / 'snapshot'
        self.root.mkdir()

    def project(self, path):
        (path / 'src/bin').mkdir(parents=True)
        (path / 'Cargo.toml').touch()
        (path / 'src/bin/Run_1-a.rs').touch()

    def test_selects_by_path_even_when_names_match(self):
        nested = self.root / 'Flight plans' / 'math'
        self.project(self.root)
        self.project(nested)
        for project in (self.root, nested):
            sequence = (project / 'src/bin/Run_1-a.rs').relative_to(self.root)
            self.assertEqual(find_project(self.root, sequence.as_posix()), (project, 'Run_1-a'))

    def test_directory_bin_uses_its_folder_name(self):
        nested = self.root / 'flight'
        self.project(self.root)
        self.project(nested)
        (self.root / 'src/bin/main.rs').touch()
        self.assertEqual(find_project(self.root, 'src/bin/main.rs'), (self.root, 'main'))
        for project in (self.root, nested):
            source = project / 'src/bin/Start_1-a/main.rs'
            source.parent.mkdir()
            source.touch()
            path = source.relative_to(self.root).as_posix()
            self.assertEqual(find_project(self.root, path), (project, 'Start_1-a'))
            (source.parent / 'Cargo.toml').touch()
            with self.assertRaises(ValueError):
                find_project(self.root, path)

    def test_only_main_rs_is_a_directory_entry_point(self):
        self.project(self.root)
        folder = self.root / 'src/bin/startup'
        (folder / 'nested').mkdir(parents=True)
        for file in ('helpers.rs', 'nested/main.rs'):
            (folder / file).touch()
            with self.subTest(file=file), self.assertRaises(ValueError):
                find_project(self.root, 'src/bin/startup/' + file)
        (folder / 'main.rs').symlink_to(folder / 'helpers.rs')
        with self.assertRaises(ValueError):
            find_project(self.root, 'src/bin/startup/main.rs')

    def test_nearest_manifest_must_own_the_bin(self):
        self.project(self.root)
        for directory in ('src', 'src/bin'):
            with self.subTest(directory=directory):
                manifest = self.root / directory / 'Cargo.toml'
                manifest.touch()
                with self.assertRaises(ValueError):
                    find_project(self.root, 'src/bin/Run_1-a.rs')
                manifest.unlink()

    def test_no_fallback_to_other_projects_or_outside_the_snapshot(self):
        self.project(self.root)
        self.project(self.root / 'sibling')
        (self.root / 'nested/src/bin').mkdir(parents=True)
        (self.root / 'nested/src/bin/Run_1-a.rs').touch()
        with self.assertRaises(FileNotFoundError):
            find_project(self.root, 'nested/src/bin/Run_1-a.rs')
        (self.root / 'Cargo.toml').unlink()
        (self.root.parent / 'Cargo.toml').touch()
        with self.assertRaises(FileNotFoundError):
            find_project(self.root, 'src/bin/Run_1-a.rs')
        with self.assertRaises(FileNotFoundError):
            find_project(self.root, 'sibling/src/bin/missing.rs')

    def test_rejects_invalid_segments_and_bin_names(self):
        for prefix in ('/', './', '../', 'a/../', 'a//', 'C:/', 'a\\b/', 'x\0/', '.Git/', 'a/.seqdev/',
                       '.gitignore/', '.gitmodules/', '.gitattributes/', 'COM1.txt/', 'bad./', 'bad /', 'bad#/'):
            with self.subTest(prefix=prefix), self.assertRaises(ValueError):
                find_project(self.root, prefix + 'src/bin/run.rs')
        for name in ('.rs', '-x.rs', '1.rs', 'a.b.rs', 'a' * 65 + '.rs', 'NUL.rs', 'run.RS', 'run.rs/sub.rs',
                     '1/main.rs', 'a.b/main.rs', 'a' * 65 + '/main.rs', 'NUL/main.rs', 'run/Main.rs'):
            with self.subTest(name=name), self.assertRaises(ValueError):
                find_project(self.root, 'src/bin/' + name)

    def test_rejects_directory_links_inside_and_outside_the_snapshot(self):
        self.project(self.root)
        sibling = self.root.parent / 'snapshot-other'
        self.project(sibling)
        for alias, target in [('inside', self.root), ('outside', sibling)]:
            (self.root / alias).symlink_to(target, target_is_directory=True)
            with self.subTest(alias=alias), self.assertRaises(ValueError):
                find_project(self.root, f'{alias}/src/bin/Run_1-a.rs')

    def test_requires_regular_source_and_manifest(self):
        self.project(self.root)
        for name in ('src/bin/Run_1-a.rs', 'Cargo.toml'):
            with self.subTest(name=name):
                project = self.root / Path(name).stem
                self.project(project)
                entry = project / name
                sequence = f'{project.name}/src/bin/Run_1-a.rs'
                entry.unlink()
                entry.symlink_to(self.root / name)
                with self.assertRaises(ValueError):
                    find_project(self.root, sequence)
                entry.unlink()
                entry.mkdir()
                with self.assertRaises(ValueError):
                    find_project(self.root, sequence)


class Extract(unittest.TestCase):
    """extract on crafted archives (2.17). extract_commit and real Git are covered under Job."""

    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.temp = Path(temp.name)

    def extract(self, data):
        source = Path(tempfile.mkdtemp(dir=self.temp))
        extract(io.BytesIO(data), str(source))
        return source

    def assertRejected(self, data, code='SNAPSHOT_REJECTED'):
        with self.assertRaises(JobError) as caught:
            self.extract(data)
        self.assertEqual(caught.exception.code, code)

    def test_rejects_unsafe_paths_links_and_special_entries(self):
        for name in ('../x', '/x', 'a/../../x', './x', 'a//x', 'a/.'):
            with self.subTest(name=name):
                self.assertRejected(tar(entry(name, content=b'x')))
        for kind, link in ((tarfile.SYMTYPE, '/etc'), (tarfile.SYMTYPE, 'a'), (tarfile.LNKTYPE, 'a'),
                           (tarfile.FIFOTYPE, ''), (tarfile.CHRTYPE, ''), (tarfile.BLKTYPE, '')):
            with self.subTest(kind=kind, link=link):
                self.assertRejected(tar(entry('a', content=b'x'), entry('l', kind, linkname=link)))
        self.assertFalse((self.temp / 'x').exists())

    def test_modes_ignore_the_archive_except_wasm_link(self):
        source = self.extract(tar(entry('p', tarfile.DIRTYPE), entry('p/.cargo', tarfile.DIRTYPE), entry('p/.cargo/wasm-link', content=b'#!'),
                                  entry('p/run.sh', content=b'#!'), entry('wasm-link', content=b'')))
        modes = {path.relative_to(source).as_posix(): stat.S_IMODE(path.stat().st_mode)
                 for path in source.rglob('*')}
        self.assertEqual(modes, {'p': 0o700, 'p/.cargo': 0o700, 'p/.cargo/wasm-link': 0o700,
                                 'p/run.sh': 0o600, 'wasm-link': 0o600})

    def test_limits_count_entries_and_bytes(self):
        with mock.patch.dict(extract.__globals__, SOURCE_ENTRIES=2, SOURCE_BYTES=10):
            self.extract(tar(entry('d', tarfile.DIRTYPE), entry('d/a', content=b'x' * 10)))
            self.assertRejected(tar(entry('d', tarfile.DIRTYPE), entry('d/a'), entry('d/b')))
            self.assertRejected(tar(entry('a', content=b'x' * 6), entry('b', content=b'x' * 5)))

    def test_truncated_archive(self):
        data = tar(entry('a', content=b'x' * 4096))
        with self.assertRaises(tarfile.ReadError):
            self.extract(data[:2048])

    def test_duplicates_do_not_overwrite(self):
        with self.assertRaises(FileExistsError):
            self.extract(tar(entry('a', content=b'one'), entry('a', content=b'two')))


class Job(unittest.TestCase):
    """Test job preparation with real Git and files. Leave compilation to the image tests."""

    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.temp = Path(temp.name)
        self.seed = self.temp / 'seed'
        self.seed.mkdir()
        self.repo = self.temp / 'work space'
        self.repo.mkdir()
        self.git('init', '-q')

    def git(self, *args):
        return subprocess.run(['git', '-c', 'user.name=t', '-c', 'user.email=t@t', '-c', 'commit.gpgsign=false',
                               *args], cwd=self.repo, check=True, capture_output=True, text=True).stdout.strip()

    def commit(self, name, text):
        (self.repo / name).write_text(text)
        self.git('add', name)
        self.git('commit', '-q', '-m', name)
        return self.git('rev-parse', 'HEAD')

    def request(self, sequence='flight/src/bin/run.rs', dictionary=b'{}'):
        return {'repo': str(self.repo), 'sequencePath': sequence,
                'dictionaryHash': hashlib.sha256(dictionary).hexdigest()}

    def run_job(self, data=None, path=os.environ['PATH'], **inputs):
        job = Path(tempfile.mkdtemp(dir=self.temp, prefix='job-'))
        if data is None:
            data = json.dumps(self.request(**inputs))
        result = subprocess.run([sys.executable, '-I', '-S', str(SCRIPT)], cwd=job,
                                input=data if isinstance(data, bytes) else data.encode(), capture_output=True,
                                env={'PATH': path, 'HOME': str(job / 'home'), 'TMPDIR': str(job / 'tmp'),
                                     'CARGO_TARGET_DIR': str(job.resolve() / 'target'),
                                     'FPRIME_TARGET_SEED': str(self.seed)})
        self.assertTrue(result.stdout, result.stderr.decode(errors='replace'))
        lines = result.stdout.decode().splitlines()
        return result.returncode, [json.loads(line) for line in lines], job

    # A root workspace with a shared crate and dictionary, and a nested package with its own Cargo config.
    WORKSPACE = {'Cargo.toml': '[workspace]', 'dictionary/commands.json': '{}', 'mission/Cargo.toml': 'm',
                 'mission/src/lib.rs': 'one', 'flight/Cargo.toml': 'f', 'flight/.cargo/config.toml': 'c',
                 'flight/.cargo/wasm-link': '#!/bin/sh', 'flight/src/bin/run.rs': 'r'}

    def commit_workspace(self):
        for name, text in self.WORKSPACE.items():
            (self.repo / name).parent.mkdir(parents=True, exist_ok=True)
            (self.repo / name).write_text(text)
        self.git('add', '.')
        self.git('commit', '-q', '-m', 'workspace')
        return self.git('rev-parse', 'HEAD')

    def tree(self, root):
        return {path.relative_to(root).as_posix(): path.read_text() for path in root.rglob('*') if path.is_file()}

    def stub_git(self, archive, status=0):
        """A git on PATH that prints `archive` for `git archive` and runs the real one otherwise."""
        bin = self.temp / 'bin'
        bin.mkdir(exist_ok=True)
        (self.temp / 'archive.tar').write_bytes(archive)
        (bin / 'git').write_text(f'#!/bin/sh\ncase "$*" in *" archive "*) cat "{self.temp}/archive.tar"; '
                                 f'exit {status};; esac\nexec "{shutil.which("git")}" "$@"\n')
        (bin / 'git').chmod(0o755)
        return f'{bin}:{os.environ["PATH"]}'

    def test_rejects_a_module_already_in_the_seed(self):
        pinned = self.commit_workspace()
        output = self.seed / 'wasm32v1-none/release/run.wasm'
        output.parent.mkdir(parents=True)
        output.write_bytes(b'stale')
        code, records, _ = self.run_job()
        pin, error = records
        self.assertEqual((code, pin, error['error']), (1, {'commit': pinned}, 'BUILD_FAILED'))
        self.assertIn('existing module', error['message'])

    def test_rejects_missing_oversized_or_redirected_output(self):
        release = self.temp / 'wasm32v1-none/release'
        release.mkdir(parents=True)
        with (release / 'large.wasm').open('wb') as f:
            f.truncate(WORKER['WASM_BYTES'] + 1)
        (release / 'empty.wasm').touch()
        (release / 'directory.wasm').mkdir()
        (release / 'real.wasm').write_bytes(b'good')
        self.assertEqual(WORKER['read_module'](self.temp, 'real'), b'good')
        (release / 'link.wasm').symlink_to('real.wasm')
        for name in ('missing', 'large', 'empty', 'directory', 'link'):
            with self.subTest(name=name), self.assertRaises(JobError) as err:
                WORKER['read_module'](self.temp, name)
            self.assertEqual(err.exception.code, 'BUILD_FAILED')
        release.rename(self.temp / 'other')
        release.symlink_to(self.temp / 'other', target_is_directory=True)
        with self.assertRaises(JobError):
            WORKER['read_module'](self.temp, 'real')

    def test_prepares_committed_files_despite_dirty_tree(self):
        first = self.commit_workspace()
        (self.repo / 'mission/src/lib.rs').write_text('dirty')
        (self.repo / 'new.rs').write_text('untracked')
        (self.repo / 'dictionary/commands.json').write_text('{"later":true}')
        pinned = pin_commit(str(self.repo))
        self.assertEqual(pinned, first)
        # Another save before preparation must not change the selected revision.
        self.assertNotEqual(self.commit('later.rs', 'two'), pinned)

        job = self.temp / 'job'
        job.mkdir()
        project, sequence, source, target = WORKER['prepare_build'](self.request(), pinned, job, self.seed)
        self.assertEqual(project, job / 'source/flight')
        self.assertEqual(sequence, 'run')
        self.assertEqual(source, project / 'src/bin/run.rs')
        self.assertEqual(target, job / 'target')
        self.assertEqual(self.tree(job / 'source'), self.WORKSPACE)
        for directory in (job / 'source', target):
            self.assertEqual(stat.S_IMODE(directory.stat().st_mode), 0o700)

    def test_snapshot_ignores_live_changes_after_pinning(self):
        pinned = self.commit_workspace()
        self.assertEqual(pin_commit(str(self.repo)), pinned)
        # Saves after the pin: the shared crate changes, root config is deleted, a new file appears.
        (self.repo / 'mission/src/lib.rs').write_text('two')
        (self.repo / 'Cargo.toml').unlink()
        (self.repo / 'flight/src/bin/new.rs').write_text('n')
        self.git('add', '-A')
        self.git('commit', '-q', '-m', 'later')
        (self.repo / 'flight/.cargo/config.toml').write_text('dirty')

        source = self.temp / 'source'
        extract_commit(str(self.repo), pinned, str(source))
        self.assertEqual(self.tree(source), self.WORKSPACE)
        self.assertEqual(find_project(source, 'flight/src/bin/run.rs'), (source / 'flight', 'run'))
        self.assertEqual(stat.S_IMODE((source / 'flight/.cargo/wasm-link').stat().st_mode), 0o700)
        self.assertEqual(stat.S_IMODE((source / 'flight/.cargo/config.toml').stat().st_mode), 0o600)

    def test_missing_or_different_dictionary_stops_before_build(self):
        self.commit_workspace()
        # A matching package-local dictionary must not hide a stale or missing shared one.
        (self.repo / 'flight/dictionary').mkdir()
        pinned = self.commit('flight/dictionary/commands.json', '{}')

        def expect_mismatch(commit, parcel):
            code, records, job = self.run_job(dictionary=parcel)
            pin, error = records
            self.assertEqual((code, pin, error['error']), (1, {'commit': commit}, 'DICTIONARY_MISMATCH'))
            self.assertIn('Sync Dictionary', error['message'])
            self.assertFalse((job / 'target').exists())
            for name in ('home', 'tmp'):
                self.assertEqual(stat.S_IMODE((job / name).stat().st_mode), 0o700)

        expect_mismatch(pinned, b'{"later":true}')
        expect_mismatch(self.commit('dictionary/commands.json', '{}\n'), b'{}')
        self.git('rm', 'dictionary/commands.json')
        self.git('commit', '-q', '-m', 'remove shared dictionary')
        expect_mismatch(self.git('rev-parse', 'HEAD'), b'{}')

    def test_concurrent_jobs_get_independent_writable_targets(self):
        release = self.seed / 'release'
        release.mkdir()
        for name, mode in (('build-script', 0o555), ('.fingerprint', 0o444)):
            path = release / name
            path.write_bytes(b'original')
            path.chmod(mode)
            os.utime(path, (1234567890, 1234567890))
        release.chmod(0o555)
        self.addCleanup(release.chmod, 0o700)

        directories = [self.temp / 'target-a', self.temp / 'target-b']
        with ThreadPoolExecutor(2) as pool:
            jobs = [pool.submit(WORKER['seed_target'], self.seed, target) for target in directories]
            for job in jobs:
                job.result()
        targets = [target / 'release' for target in directories]
        for copy in targets:
            self.assertEqual(self.tree(copy), self.tree(release))
            for name, mode in (('.', 0o700), ('build-script', 0o700), ('.fingerprint', 0o600)):
                path = copy / name
                self.assertEqual(stat.S_IMODE(path.stat().st_mode), mode)
                self.assertEqual(path.stat().st_mtime_ns, (release / name).stat().st_mtime_ns)
                self.assertFalse(path.samefile(release / name))

        (targets[0] / '.fingerprint').write_bytes(b'changed')
        (targets[0] / 'build-script').unlink()
        for other in (targets[1], release):
            self.assertEqual((other / '.fingerprint').read_bytes(), b'original')
            self.assertTrue((other / 'build-script').exists())

    def test_copy_or_chmod_failure_stops_the_job_after_pinning(self):
        pinned = self.commit_workspace()
        self.seed.rmdir()
        code, records, _ = self.run_job()
        pin, error = records
        self.assertEqual((code, pin, error['error']), (1, {'commit': pinned}, 'INTERNAL'))

        self.seed.mkdir()
        chmod = self.temp / 'chmod'
        chmod.write_text('#!/bin/sh\nexit 1\n')
        chmod.chmod(0o755)
        code, records, _ = self.run_job(path=f'{self.temp}:{os.environ["PATH"]}')
        pin, error = records
        self.assertEqual((code, pin, error['error']), (1, {'commit': pinned}, 'INTERNAL'))

    def test_never_reuses_an_existing_target(self):
        target = self.temp / 'target'
        target.mkdir()
        (target / 'existing').touch()
        with self.assertRaises(JobError):
            WORKER['seed_target'](self.seed, target)
        self.assertTrue((target / 'existing').exists())

    def test_missing_sequence_after_pinning(self):
        pinned = self.commit_workspace()
        for sequence in ('flight/src/bin/gone.rs', 'mission/src/bin/run.rs', '../flight/src/bin/run.rs'):
            with self.subTest(sequence=sequence):
                code, records, _ = self.run_job(sequence=sequence)
                self.assertEqual((code, records[0], [r.get('error') for r in records]),
                                 (1, {'commit': pinned}, [None, 'SEQUENCE_NOT_FOUND']))

    def test_bad_archives_leave_no_source(self):
        pinned = self.commit_workspace()
        good = tar(entry('a', content=b'x' * 4096))
        for archive, status, error in ((good, 1, 'INTERNAL'), (good[:2048], 0, 'INTERNAL'),
                                       (b'not a tar' * 100, 0, 'INTERNAL'),
                                       (tar(entry('a'), entry('a/../../x')), 0, 'SNAPSHOT_REJECTED'),
                                       (tar(entry('a'), entry('l', tarfile.SYMTYPE, linkname='/')), 0,
                                        'SNAPSHOT_REJECTED'),
                                       (tar(entry('a'), entry('a')), 0, 'INTERNAL')):
            with self.subTest(archive=archive[:16], status=status):
                code, records, job = self.run_job(path=self.stub_git(archive, status))
                self.assertEqual((code, records[0], [r.get('error') for r in records]),
                                 (1, {'commit': pinned}, [None, error]))
                self.assertFalse((job / 'source').exists())

    def test_empty_repo_has_no_commit(self):
        code, records, _ = self.run_job()
        self.assertEqual((code, [r['error'] for r in records]), (1, ['NO_COMMIT']))

    def test_missing_repo_is_internal(self):
        self.repo = self.temp / 'missing'
        code, records, _ = self.run_job()
        self.assertEqual((code, [r['error'] for r in records]), (1, ['INTERNAL']))

    def test_failed_or_malformed_git_pins_nothing(self):
        self.commit('a.rs', 'one')
        bin = self.temp / 'bin'
        bin.mkdir()
        for script in ('echo broken >&2; exit 2', 'echo 0123; exit 1', 'echo HEAD', 'echo 0123456789abcdef',
                       f'echo {"a" * 40}; echo {"b" * 40}', f'printf {"A" * 40}'):
            with self.subTest(script=script):
                (bin / 'git').write_text('#!/bin/sh\n' + script + '\n')
                (bin / 'git').chmod(0o755)
                code, records, _ = self.run_job(path=f'{bin}:{os.environ["PATH"]}')
                self.assertEqual((code, [r['error'] for r in records]), (1, ['INTERNAL']))

    def test_rejects_bad_input_before_touching_disk(self):
        self.commit('a.rs', 'one')
        for data in ('', 'not json', '[]', '{"repo": 1}', b'\xff', json.dumps({'repo': 'x' * 70000})):
            with self.subTest(data=data[:20]):
                code, records, job = self.run_job(data)
                self.assertEqual((code, [r['error'] for r in records]), (1, ['INTERNAL']))
                self.assertEqual(list(job.iterdir()), [])
