"""Host PID counters and native hold ticks from a single survival stage."""

from __future__ import annotations

import csv
import hashlib
import json
import math
import time

from process_metrics import metrics_for


TICKS = 'survival-ticks.csv'
REPORT = 'survival-metrics.json'
PHASES = ('store', 'blocks', 'flush', 'plugins', 'java', 'net', 'tail')


def tick_summary(path):
    with path.open(encoding='ascii', newline='') as raw:
        rows = [{key: int(n) for key, n in row.items()} for row in csv.DictReader(raw)]
    if not rows:
        raise ValueError('empty native hold tick sample')
    for i, row in enumerate(rows):
        phases = [row[phase + '_ns'] for phase in PHASES]
        if (row['work_ns'] < 0 or min(phases) < 0 or sum(phases) != row['work_ns'] or
                i and (row['tick'] != rows[i-1]['tick'] + 1 or row['start_ns'] < rows[i-1]['start_ns'])):
            raise ValueError(f'invalid hold tick sample {row}')
    samples = sorted(row['work_ns'] for row in rows)
    worst = max(rows, key=lambda r: r['work_ns'])
    with path.open('rb') as stream:
        digest = hashlib.file_digest(stream, 'sha256').hexdigest()
    return dict(csv_sha256=digest, count=len(rows), over_50ms=sum(t > 50_000_000 for t in samples),
                p95_ms=samples[math.ceil(len(rows)*.95)-1]/1e6,
                p99_ms=samples[math.ceil(len(rows)*.99)-1]/1e6,
                max_ms=worst['work_ns']/1e6, max_tick=worst['tick'],
                max_parts_ms={name: worst[name + '_ns']/1e6 for name in PHASES})


def validate(root, result):
    """Verify timer counters and phase sums against the retained samples."""
    path = root / REPORT
    tick_file = root / TICKS
    if 'performance' not in result:
        if path.exists() or tick_file.exists():
            raise ValueError('unreported timing data')
        return
    metrics = json.loads(path.read_text(encoding='utf8'))
    if metrics != result['performance'] or metrics['hold'] != tick_summary(tick_file):
        raise ValueError('timing data does not match the saved stage')
    cpu = metrics['cpu']
    if (type(cpu['pid']) is not int or cpu['pid'] <= 0 or
            any(not math.isfinite(cpu[key]) or cpu[key] < 0 for key in
                ('wall_s', 'user_s', 'kernel_s', 'cores')) or
            cpu['wall_s'] <= 0 or cpu['cores'] != (cpu['user_s'] + cpu['kernel_s']) / cpu['wall_s']):
        raise ValueError('invalid CPU sample')


class ExpeditionMetrics:
    """CPU spans player login to disconnect. Tick CSV covers the entire hold loop."""

    def __init__(self, out, env):
        self.path = out / TICKS
        env.update(MCCHAJIAN_HOLD_TICK_CSV=str(self.path), MCCHAJIAN_HOLD_PHASES='1')
        self.start = None
        self.cpu = None

    @staticmethod
    def sample(pid):
        process = metrics_for(pid)
        try:
            sample = process.sample()
            return time.monotonic(), sample['user_cpu_s'], sample['kernel_cpu_s']
        finally:
            process.close()

    def begin(self, pid):
        self.start = self.sample(pid)

    def end(self, pid):
        t0, u0, k0 = self.start
        t1, u1, k1 = self.sample(pid)
        wall, user, kernel = t1 - t0, u1 - u0, k1 - k0
        if wall <= 0 or min(user, kernel) < 0:
            raise ValueError('PID counters reset')
        self.cpu = dict(pid=pid, wall_s=wall, user_s=user, kernel_s=kernel, cores=(user + kernel)/wall)

    def save(self):
        ticks = tick_summary(self.path)
        with self.path.with_name(REPORT).open('x', encoding='utf8') as out:
            json.dump(dict(cpu=self.cpu, hold=ticks), out, indent=2)
            out.write('\n')
        print(f"METRICS cores={self.cpu['cores']:.4f} wall={self.cpu['wall_s']:.2f}s "
              f"ticks={ticks['count']} work_p95={ticks['p95_ms']:.3f}ms "
              f"max={ticks['max_ms']:.3f}ms over50={ticks['over_50ms']}", flush=True)
