"""Tests for launcher.py. Standard library only; run on Linux, as root, from this directory:

    docker run --rm -v "$PWD:/l:ro" -w /l --user 0:0 --security-opt no-new-privileges \
      <toolchain image> /usr/bin/python3 -B -m unittest -v

The Launcher tests started as 2.7's Rust launcher tests. As root they start the launcher as nobody, as
the service will start it as a leased uid, and also check the root, gid 0 and extra-group refusals. As
another user they still pass and skip those. The launcher needs no-new-privileges either way.
"""
import os
import signal
import subprocess
import sys
import tempfile
import unittest

from launcher import Refused, check_process, check_status

# The fields check_status reads, formatted as the kernel prints them, plus neighbours it must ignore.
CLEAN = (
    'Name:\tpython3\nUid:\t20001\t20001\t20001\t20001\nGid:\t20001\t20001\t20001\t20001\n'
    'Groups:\t\nCapInh:\t0000000000000000\nCapPrm:\t0000000000000000\nCapEff:\t0000000000000000\n'
    'CapBnd:\t00000000000000e1\nNoNewPrivs:\t1\nSeccomp:\t2\n'
)


class CheckStatus(unittest.TestCase):
    def test_accepts_no_groups_or_the_primary_gid_alone(self):
        check_status(CLEAN, 20001)
        check_status(CLEAN.replace('Groups:\t', 'Groups:\t20001 '), 20001)

    def test_refuses(self):
        for old, new in [
            ('Groups:\t', 'Groups:\t20001 100 '),  # an extra group
            ('Groups:\t', 'Groups:\t100 '),  # a group other than the gid
            ('Groups:\t', 'Groups:\t020001 '),  # not as the kernel prints it
            ('CapPrm:\t0000000000000000', 'CapPrm:\t0000000000000001'),
            ('CapEff:\t0000000000000000', 'CapEff:\t00000000000000c0'),
            ('NoNewPrivs:\t1', 'NoNewPrivs:\t0'),
        ]:
            with self.subTest(new), self.assertRaises(Refused):
                check_status(CLEAN.replace(old, new), 20001)

    def test_refuses_missing_or_malformed_fields(self):
        for name in ('Groups', 'CapEff', 'CapPrm', 'NoNewPrivs'):
            with self.subTest(name), self.assertRaises(Refused):
                check_status(CLEAN.replace(f'\n{name}:', '\nOther:'), 20001)
        for bad in ('', 'x', '0x0', '-0', '+0', '0_0', ' 0 0'):
            with self.subTest(bad), self.assertRaises(Refused):
                check_status(CLEAN.replace('CapEff:\t0000000000000000', f'CapEff:\t{bad}'), 20001)
        for bad in ('', 'Groups', 'garbage'):
            with self.subTest(bad), self.assertRaises(Refused):
                check_status(bad, 20001)

    def test_the_first_of_duplicate_fields_counts(self):
        with self.assertRaises(Refused):
            check_status(CLEAN.replace('Groups:\t\n', 'Groups:\t100\nGroups:\t\n'), 20001)


class CheckProcess(unittest.TestCase):
    """Against this process. Root and the clean case can't both run in one process, so it checks whichever
    this is: run as root it must refuse, run as the docstring says it must pass."""

    def test_this_process(self):
        if 0 in (*os.getresuid(), *os.getresgid()):
            with self.assertRaisesRegex(Refused, 'root'):
                check_process()
        else:
            check_process()


# -I ignores PYTHONOPTIMIZE, so pass the test runner's -O explicitly to the launcher.
LAUNCHER = ['/usr/bin/python3', '-I', '-S']
if sys.flags.optimize:
    LAUNCHER.append('-O')
LAUNCHER.append(os.path.abspath('launcher.py'))
NOBODY = 65534
ROOT = os.geteuid() == 0
AS_NOBODY = {'user': NOBODY, 'group': NOBODY, 'extra_groups': []} if ROOT else {}
# The test child: prints its limits, then its arguments one per line in brackets (so empty arguments and
# spaces show), then exits 7. The trailing "sh" becomes the script's $0; the arguments after it are "$@".
CHILD = ['/bin/sh', '-c', r'cat /proc/self/limits; printf "[%s]\n" "$@"; exit 7', 'sh']


def launch(args, as_root=False, **kwargs):
    """Runs the launcher with `args` to completion, as nobody unless `as_root` or not root; returns
    (exit code, stdout bytes, stderr text)."""
    if not as_root:
        kwargs = {**AS_NOBODY, **kwargs}
    p = subprocess.run(LAUNCHER + args, capture_output=True, **kwargs)
    return p.returncode, p.stdout, p.stderr.decode()


def limit(limits, name):
    """(soft, hard) for `name` in a /proc/<pid>/limits listing."""
    line = next(line for line in limits.splitlines() if line.startswith(name))
    return tuple(line[len(name):].split()[:2])


class Launcher(unittest.TestCase):
    def test_restricts_then_execs_with_argv_and_exit_status(self):
        args = ['a b', '', '--max-processes', '*', b'\xff']  # b'\xff' isn't UTF-8: passed as bytes
        code, out, err = launch(['--max-processes', '300', '--', *CHILD, *args])
        self.assertEqual((code, err), (7, ''))
        out = out.decode(errors='surrogateescape')
        self.assertEqual(limit(out, 'Max core file size'), ('0', '0'))
        self.assertEqual(limit(out, 'Max processes'), ('300', '300'))
        with open('/proc/self/limits') as f:
            self.assertEqual(limit(out, 'Max file size'), limit(f.read(), 'Max file size'))
        self.assertTrue(out.endswith('[a b]\n[]\n[--max-processes]\n[*]\n[\udcff]\n'), out)

    def test_defaults_to_4096_processes(self):
        code, out, _ = launch(['--', *CHILD])
        self.assertEqual(code, 7)
        self.assertEqual(limit(out.decode(), 'Max processes'), ('4096', '4096'))

    def test_rejects_invalid_settings_without_running(self):
        for args in [
            [],  # nothing at all
            ['/bin/echo', 'ran'],  # no --
            ['--'],  # no PROGRAM
            ['--max-processes'],  # option without a value
            ['--max-processes', '0', '--', '/bin/echo', 'ran'],  # zero
            ['--max-processes', '-1', '--', '/bin/echo', 'ran'],  # negative
            ['--max-processes', 'lots', '--', '/bin/echo', 'ran'],  # not a number
            ['--max-processes', '9' * 30, '--', '/bin/echo', 'ran'],  # too big for setrlimit
            ['--max-procs', '10', '--', '/bin/echo', 'ran'],  # unknown option
            ['--', 'echo', 'ran'],  # relative PROGRAM
            ['--max-processes', '+1', '--', '/bin/echo', 'ran'],  # not plain digits
            ['--cwd'],  # option without a value
            ['--cwd', '', '--', '/bin/echo', 'ran'],  # empty
            ['--cwd', 'tmp', '--', '/bin/echo', 'ran'],  # relative
            ['--cwd', '/no/such/dir', '--', '/bin/echo', 'ran'],  # missing
            ['--cwd', '/etc/hostname', '--', '/bin/echo', 'ran'],  # not a directory
        ]:
            with self.subTest(args):
                code, out, err = launch(args)
                self.assertEqual((code, out), (125, b''), err)
                self.assertTrue(err.startswith('launcher.py: '), err)

    def test_fails_before_exec_when_a_limit_cannot_be_set(self):
        # Start the launcher with a hard process limit of 100; unprivileged, it can't raise it to 1000.
        import resource
        lower = lambda: resource.setrlimit(resource.RLIMIT_NPROC, (100, 100))
        code, out, err = launch(['--max-processes', '1000', '--', '/bin/echo', 'ran'], preexec_fn=lower)
        self.assertEqual((code, out), (125, b''), err)
        self.assertIn('RLIMIT_NPROC', err)

    def test_reports_a_missing_or_unexecutable_program(self):
        self.assertEqual(launch(['--', '/no/such/program'])[0], 127)
        self.assertEqual(launch(['--', '/etc/hostname'])[0], 126)

    def test_keeps_pid_and_process_group(self):
        script = 'read -r stat < /proc/$$/stat; set -- $stat; echo $1 $5'
        p = subprocess.Popen(LAUNCHER + ['--', '/bin/sh', '-c', script], stdout=subprocess.PIPE,
                             start_new_session=True, **AS_NOBODY)
        self.assertEqual((p.communicate()[0], p.returncode), (f'{p.pid} {p.pid}\n'.encode(), 0))

    def test_passes_the_environment_unchanged(self):
        # No locale variables: the C locale, where Python adds LC_CTYPE=C.UTF-8 to its own environment.
        code, out, _ = launch(['--', '/usr/bin/env'], env={'PATH': '/usr/bin:/bin', 'A': 'x=y'})
        self.assertEqual((code, out), (0, b'PATH=/usr/bin:/bin\nA=x=y\n'))

    def test_restores_default_signal_handling(self):
        code, out, err = launch(['--', '/bin/grep', '^SigIgn', '/proc/self/status'])
        self.assertEqual(code, 0, err)
        # The caller may already ignore unrelated signals.
        ignored = int(out.split()[1], 16)
        for sig in (signal.SIGPIPE, signal.SIGXFSZ):
            self.assertEqual(ignored & (1 << (sig - 1)), 0, sig.name)
        # A job writing to a closed pipe dies of SIGPIPE, as from a shell, instead of looping on EPIPE.
        p = subprocess.Popen(LAUNCHER + ['--', '/usr/bin/yes'], stdout=subprocess.PIPE,
                             **AS_NOBODY)
        p.stdout.readline()
        p.stdout.close()
        self.assertEqual(p.wait(timeout=10), -signal.SIGPIPE)

    def test_changes_to_a_private_directory_as_the_job(self):
        # As the service will: a 0700 directory only the job's uid can enter, the launcher started in /.
        with tempfile.TemporaryDirectory() as parent:
            os.chmod(parent, 0o755)
            job = os.path.realpath(os.path.join(parent, 'job'))
            os.mkdir(job, 0o700)
            if ROOT:
                os.chown(job, NOBODY, NOBODY)
            code, out, err = launch(['--cwd', job, '--', '/bin/pwd'], cwd='/')
            self.assertEqual((code, out, err), (0, f'{job}\n'.encode(), ''))
            # One the job's uid can't enter: refused, nothing runs.
            os.chmod(job, 0)
            code, out, err = launch(['--cwd', job, '--', '/bin/echo', 'ran'], cwd='/')
            self.assertEqual((code, out), (125, b''), err)
            self.assertIn('Permission denied', err)

    @unittest.skipUnless(ROOT, 'needs root')
    def test_refuses_root_and_gid_0(self):
        for kwargs in ({}, {'user': NOBODY, 'group': 0, 'extra_groups': []}):
            with self.subTest(kwargs):
                code, out, err = launch(['--', '/bin/echo', 'ran'], as_root=True, **kwargs)
                self.assertEqual((code, out), (125, b''), err)
                self.assertIn('root', err)

    @unittest.skipUnless(ROOT, 'needs root')
    def test_refuses_supplementary_groups(self):
        code, out, err = launch(['--', '/bin/echo', 'ran'], extra_groups=[100])
        self.assertEqual((code, out), (125, b''), err)
        self.assertIn('supplementary groups', err)


    def test_job_controlled_paths_and_variables_cannot_affect_startup(self):
        # Modules the launcher imports, and the hooks Python would run at startup, each exiting 99 if
        # imported. They sit in the cwd and in PYTHONPATH; -I -S must ignore both and every PYTHON* variable.
        with tempfile.TemporaryDirectory() as shadow:
            os.chmod(shadow, 0o755)
            for name in ('re', 'resource', 'signal', 'os', 'encodings', 'site', 'sitecustomize', 'usercustomize'):
                with open(os.path.join(shadow, f'{name}.py'), 'w') as f:
                    f.write('raise SystemExit(99)\n')
            with open(os.path.join(shadow, 'startup.py'), 'w') as f:
                f.write('raise SystemExit(99)\n')
            env = {'PATH': '/usr/bin:/bin', 'PYTHONPATH': shadow, 'PYTHONSTARTUP': f'{shadow}/startup.py',
                   'PYTHONHOME': shadow, 'PYTHONUSERBASE': shadow, 'PYTHONINSPECT': '1', 'PYTHONSAFEPATH': ''}
            code, out, err = launch(['--', '/bin/echo', 'ran'], cwd=shadow, env=env)
        self.assertEqual((code, out, err), (0, b'ran\n', ''))


if __name__ == '__main__':
    unittest.main()
