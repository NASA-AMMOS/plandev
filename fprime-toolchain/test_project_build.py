"""Run from fprime-toolchain with python3 -B -m unittest -v test_project_build."""
import json
import os
from pathlib import Path
import runpy
import stat
import subprocess
import sys
import tempfile
import unittest

# Load the extensionless CLI without running main().
SCRIPT = Path(__file__).with_name('fprime-project-build')
CLI = runpy.run_path(str(SCRIPT))
find_project, pin_commit = CLI['find_project'], CLI['pin_commit']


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


class Job(unittest.TestCase):
    """--job up to the pinned commit (2.16), run as Node runs it: -I -S, fresh cwd, nothing on stdin but the request."""

    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.temp = Path(temp.name)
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

    def run_job(self, data=None, path=os.environ['PATH']):
        job = Path(tempfile.mkdtemp(dir=self.temp, prefix='job-'))
        if data is None:
            data = json.dumps({'repo': str(self.repo), 'sequencePath': 'src/bin/run.rs', 'dictionaryHash': 'x'})
        result = subprocess.run([sys.executable, '-I', '-S', str(SCRIPT), '--job'], cwd=job,
                                input=data if isinstance(data, bytes) else data.encode(), capture_output=True,
                                env={'PATH': path, 'HOME': str(job / 'home'), 'TMPDIR': str(job / 'tmp')})
        lines = result.stdout.decode().splitlines()
        return result.returncode, [json.loads(line) for line in lines], job

    def test_pins_head_once_with_dirty_files(self):
        first = self.commit('a.rs', 'one')
        (self.repo / 'a.rs').write_text('dirty')
        (self.repo / 'new.rs').write_text('untracked')
        code, records, job = self.run_job()
        self.assertEqual((code, records), (0, [{'commit': first}]))
        for name in ('home', 'tmp', 'target'):
            self.assertEqual(stat.S_IMODE((job / name).stat().st_mode), 0o700)

        # A later save moves HEAD, not an id already pinned.
        pinned = pin_commit(str(self.repo))
        self.assertNotEqual(self.commit('a.rs', 'two'), pinned)
        self.assertEqual(pinned, first)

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
