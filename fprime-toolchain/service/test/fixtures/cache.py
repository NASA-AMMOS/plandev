"""Run the real worker with verbose Cargo output and a seeded or empty private target."""
import os
from pathlib import Path
import runpy
import subprocess
import sys
from time import perf_counter

worker = runpy.run_path('/usr/local/bin/fprime-project-build')
mode, = sys.argv[1:]
if mode == 'copy':
    # Measure the worker's exact copy + chmod separately, without running Cargo.
    start = perf_counter()
    worker['seed_target'](Path('/opt/fprime/target-seed'), Path('target'))
    elapsed = perf_counter() - start
    kib = int(subprocess.check_output(['du', '-sk', 'target']).split()[0])
    print(f'Private seed copy: {elapsed * 1000:.0f} ms, {kib / 1024:.1f} MiB')
else:
    assert mode in ('cold', 'seeded')
    if mode == 'cold':
        empty = Path.cwd() / 'empty'
        empty.mkdir()
        os.environ['FPRIME_TARGET_SEED'] = str(empty)
    os.environ['CARGO_TERM_VERBOSE'] = 'true'
    worker['job']()
