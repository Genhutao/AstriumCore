"""Measure a fresh non-OP survival login through gathering wood and crafting a pickaxe."""

import json
from pathlib import Path
from statistics import median
import tempfile
import time

from paper_probe_host import arguments
from survival_route_metrics import REPORT, validate
from survival_route_probe import Route, terrain, world


def run(args):
    args.out.mkdir(parents=True, exist_ok=True)
    args.metrics = True
    registry = terrain.Bridge(args.host.resolve().with_name('mcchajian_bridge.dll'))
    root = Path(tempfile.mkdtemp(prefix='survival-start-', dir=args.out.resolve()))
    print('Cold start results', root, flush=True)
    current = args.classes
    variants = {'current': current}
    if args.baseline_classes:
        variants['baseline'] = args.baseline_classes

    reports = {key: [] for key in variants}
    for index in range(args.runs):
        # Alternate to avoid always giving the second build warmer filesystem caches.
        for label in (reversed(variants) if index % 2 else variants):
            args.classes = variants[label]
            out = root / f'{label}-{index:02}'
            out.mkdir()
            start = time.perf_counter()
            with world(args, out) as player:
                joined = time.perf_counter()
                Route(player, registry, False, False).start()
            metrics = json.loads((out / REPORT).read_text('utf8'))
            validate(out, {'performance': metrics})
            hold = metrics['hold']
            reports[label].append(dict(path=out.name, join_ms=(joined-start)*1000,
                                       max_ms=hold['max_ms'], p99_ms=hold['p99_ms'],
                                       cores=metrics['cpu']['cores'], over_50ms=hold['over_50ms'],
                                       ticks=hold['count']))

    result = dict(host=str(args.host.resolve()), demo=str(args.demo.resolve()), variants={})
    for label, rows in reports.items():
        stats = {k: median(r[k] for r in rows) for k in ('join_ms', 'max_ms', 'p99_ms', 'cores')}
        entry = dict(classes=str(variants[label].resolve()), median=stats,
                     ticks=sum(r['ticks'] for r in rows), over_50ms=sum(r['over_50ms'] for r in rows),
                     samples=rows)
        result['variants'][label] = entry
        print(label, stats, 'over_50ms', entry['over_50ms'], 'ticks', entry['ticks'])
    (root / 'summary.json').write_text(json.dumps(result, indent=2) + '\n', encoding='utf8')


if __name__ == '__main__':
    parser = arguments(__doc__)
    parser.add_argument('--runs', type=int, default=4, help='Independent server processes per variant')
    parser.add_argument('--baseline-classes', type=Path, help='Compare another JVM build on the same native host')
    options = parser.parse_args()
    if options.runs <= 0:
        parser.error('--runs must be positive')
    run(options)
