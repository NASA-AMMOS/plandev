"""Tests for launcher.py. Standard library only; run on Linux from this directory:

    docker run --rm -v "$PWD:/l:ro" -w /l --user 65534:65534 --security-opt no-new-privileges \
      <toolchain image> /usr/bin/python3 -B -m unittest -v

check_process's refusals (root, gid 0, extra groups) need a process started that way: 2.8d.
"""
import os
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


if __name__ == '__main__':
    unittest.main()
