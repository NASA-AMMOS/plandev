"""Init worker boundary tests without the toolchain. The Compose smoke test runs the real generator."""
import json
import os
from pathlib import Path
import runpy
import subprocess
import sys
import tempfile
import unittest
from unittest import mock

SCRIPT = Path(__file__).with_name('fprime-project-init')
collect_files = runpy.run_path(str(SCRIPT))['collect_files']


class Init(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)

    def test_invalid_arguments_fail_before_writing_anything(self):
        for name, sequence in [('../flight', 'go'), ('/flight', 'go'), ('mission', 'go'), ('flight', 'NUL')]:
            with self.subTest(name=name, sequence=sequence):
                result = subprocess.run([sys.executable, '-I', '-S', SCRIPT, '--name', name,
                                         '--sequence', sequence], cwd=self.root, input=b'{}', capture_output=True)
                self.assertNotEqual(result.returncode, 0)
                self.assertEqual(result.stdout, b'')
                self.assertEqual(list(self.root.iterdir()), [])

    def test_rejects_links_special_files_and_reserved_names(self):
        (self.root / 'valid').touch()
        (self.root / 'link').symlink_to('valid')
        os.mkfifo(self.root / 'fifo')
        for name in ('link', 'fifo', '.git', '.seqdev', 'aux.rs', 'target', 'bad\\path'):
            with self.subTest(name=name):
                path = self.root / name
                if name not in ('link', 'fifo'):
                    path.touch()
                with self.assertRaises(SystemExit):
                    collect_files(self.root)
                path.unlink()

    def test_preserves_utf8_and_bounds_the_encoded_result(self):
        path = self.root / 'commands.json'
        text = '  {"name": "é"}\r\n'
        path.write_bytes(text.encode())
        self.assertEqual(json.loads(collect_files(self.root)), {'files': [{'path': path.name, 'content': text}]})
        with mock.patch.dict(collect_files.__globals__, OUTPUT_LIMIT=32):
            with self.assertRaises(SystemExit):
                collect_files(self.root)
        path.write_bytes(b'\xff')
        with self.assertRaises(UnicodeDecodeError):
            collect_files(self.root)
