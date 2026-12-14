"""ARM64 Linux only: require an existing restricted cgroup v2; never change host policy."""
import json
import os
from pathlib import Path
import platform
import shutil
import subprocess
import sys


def check_limits(root, cpus):
    maximum = (root/'memory.max').read_text().strip()
    swap = (root/'memory.swap.max').read_text().strip()
    if maximum == 'max' or not 0 < int(maximum) <= 2**30 or swap != '0':
        raise RuntimeError('Require memory.max <= 1 GiB and memory.swap.max = 0')
    if not 1 <= len(cpus) <= 4:
        raise RuntimeError('Limit the process to at most four logical CPUs first')
    return dict(cgroup_limit_bytes=int(maximum), swap_max=0, cpus=sorted(cpus))


def main():
    if sys.platform != 'linux' or platform.machine().lower() not in ('aarch64', 'arm64'):
        raise SystemExit('Requires Linux on ARM64')
    if len(sys.argv) != 3:
        raise SystemExit('Usage: arm64_lite.py HOST REGION')
    host, region = (Path(v).resolve(strict=True) for v in sys.argv[1:])
    group = next(line[3:] for line in Path('/proc/self/cgroup').read_text().splitlines() if line.startswith('0::'))
    base = Path('/sys/fs/cgroup').resolve()
    root = (base/group.lstrip('/')).resolve(strict=True)
    if not root.is_relative_to(base):
        raise RuntimeError('Unexpected cgroup path')
    info = check_limits(root, os.sched_getaffinity(0))
    info.update(kernel=platform.release(), machine=platform.machine(),
                filesystem_bytes=shutil.disk_usage(Path(__file__).resolve().parents[2]).total,
                scope='host and local load generators together')
    print(json.dumps(info), flush=True)
    cmd = [sys.executable, '-B', str(Path(__file__).with_name('mixed_tick.py')),
           '--host',str(host),'--region',str(region),'--seconds','303','--players','20',
           '--sync','--phases','--mobs','20','--drops','128','--lanes','60']
    subprocess.run(cmd,check=True,env=os.environ|{'ASTRIUM_LITE':'1'})


if __name__ == '__main__':
    main()
