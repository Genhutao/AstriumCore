#!/usr/bin/env python3
"""Round-trip native flat-world projections with each pinned Mojang packet codec."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import tempfile
import zipfile

import preview_transport
from release_chunks import require
from run_play393_dual import sha256_file, write_json
from run_preview_navigation import RELEASES, VERSIONS
from viaproxy import check_java, loopback_java_hosts

ADAPTER = Path(__file__).resolve().parents[2] / 'native/tests/legacy_preview_mojang.java'
PINNED = {
    340: (30222121, '886945bfb2b978778c3a0288fd7fab09d315b25f'),
    393: (32649675, 'd0caafb8438ebd206f99930cfaecfa6c9a13dca0'),
    401: (33832589, 'fe123682e9cb30031eae351764f653500b7396c9'),
    404: (33835116, '3737db93722a9e39eeada7c27e7aca28b144ffa7'),
    477: (35914001, 'f1a0073671057f01aa843443fef34330281333ce'),
    480: (35927691, 'ed76d597a44c5266be2a7fcd77a8270f1f0bc118'),
    485: (35932967, '808be3869e2ca6b62378f9f4b33c946621620019'),
    490: (35952401, 'd0d0fe2b1dc6ab4c65554cb734270872b72dadd6'),
    498: (35958734, '3dc3d84a581f14691199cf6831b71ed1296a9fdf'),
    573: (36164465, 'e9f105b3c5c7e85c7b445249a93362a22f62442d'),
    575: (36164938, '4d1826eebac84847c71a77f9349cc22afd0cf0a1'),
    578: (36175593, 'bb2b6b1aefcd70dfd1892149ac3a215f6c636b07'),
    735: (37968865, 'a0d03225615ba897619220e256a266cb33a44b6b'),
    736: (37968964, 'a412fd69db1f81db3f511c1463fd304675244077'),
    751: (37942337, 'c5f6fb23c3876461d46ec380421e42b289789530'),
    753: (37942656, 'f02f4473dbf152c23d7d484952121db0b36698cb'),
    754: (37962360, '1b557e7b033b583cd9f66746b7a9ab1ec1673ced'),
    755: (43621201, '0a269b5f2c5b93b1712d0f5dc43b6182b9ab254e'),
    756: (43626592, 'a16d67e5807f57fc4e550299cf20226194497dc2'),
    757: (46324407, '125e5adf40c659fd3bce3e66e67a16bb49ecc1b9'),
    758: (46592587, 'c8f83c5655308435b3dcf03c06d9fe8740a77469'),
    759: (45538778, 'e00c4052dac1d59a1188b2aa9d5a87113aaf1122'),
    760: (45609512, 'f69c284232d7c7580bd89a5a4931c3581eae1378'),
    761: (47162712, 'c9df48efed58511cdd0213c56b9013a7b5c9ac1f'),
    762: (47515675, '8f3112a1049751cc472ec13e397eade5336ca7ae'),
    763: (47791053, '84194a2f286ef7c14ed7ce0090dba59902951553'),
    764: (48285806, '5b868151bd02b41319f54c8d4061b8cae84e665c'),
    765: (49150256, '8dd1a28015f51b1803213892b50b7b4fc76e594d'),
    766: (51420480, '145ff0858209bcfc164859ba735d4199aafa1eea'),
    767: (51627615, '59353fb40c36d304f2035d51e7d6e6baa98dc05c'),
    768: (56122038, '45810d238246d90e811d896f87b14695b7fb6839'),
    769: (56880250, '4707d00eb834b446575d89a61a11b5d548d8c001'),
    770: (57269758, 'e6ec2f64e6080b9b5d9b471b291c33cc7f509733'),
    771: (57554576, '6e64dcabba3c01a7271b4fa6bd898483b794c59b'),
    772: (57555044, '6bce4ef400e4efaa63a13d5e6f6b500be969ef81'),
    773: (58642415, '95495a7f485eedd84ce928cef5e223b757d2f764'),
    774: (56327581, '64bb6d763bed0a9f1d632ec347938594144943ed'),
    775: (60417480, '97ccd4c0ed3f81bbb7bfacddd1090b0c56f9bc51'),
    776: (60894273, '823e2250d24b3ddac457a60c92a6a941943fcd6a'),
    777: (62294556, '33680f5f2ac32864d6d7cf5e56a705fdb3e05f4c'),
}
STOCK = {VERSIONS[p]: item for p, item in PINNED.items()}
STOCK['1.16.4'] = (37961464, '35139deedbd5182953cf1caa23835da59ca3d7cd')
STOCK['1.18'] = (46323386, '3cf24a8694aca6267883b17d934efacc5e44440d')
STOCK['1.19.1'] = (45609936, '8399e1211e95faa421c1507b322dbeae86d604df')
STOCK['1.20'] = (47787288, '15c777e2cfe0556eef19aab534b186c0c6f277e1')
STOCK['1.20.3'] = (49152320, '4fb536bfd4a83d61cdbaf684b8d311e66e7d4c49')
STOCK['1.20.5'] = (51424012, '79493072f65e17243fd36a699c9a96b4381feb91')
STOCK['1.21'] = (51623779, '450698d1863ab5180c25d7c804ef0fe6369dd1ba')
STOCK['1.21.2'] = (56120171, '7bf95409b0d9b5388bfea3704ec92012d273c14c')
STOCK['1.21.7'] = (57556704, '05e4b48fbc01f0385adb74bcff9751d34552486c')
STOCK['1.21.9'] = (58638725, '11e54c2081420a4d49db3007e66c80a22579ff2a')
STOCK['26.1'] = (60417588, '3872a7f07a1a595e651aef8b058dfc2bb3772f46')
STOCK['26.1.1'] = (60417481, '49c8195703ad0ba4f0a4efbccfd85a4a8ca57431')
BUILD_STOCK = STOCK | {'26.4': (64185881, '61082a6d523bb729ae1e775a0c3c74bdee576c27')}


def stock_classpath(jar, version, protocol, directory):
    """Use only the pinned JAR and its own digest-checked bundled dependencies."""
    if protocol < 757:
        return str(jar)
    entries = []
    with zipfile.ZipFile(jar) as bundle:
        for section in ('versions', 'libraries'):
            rows = bundle.read(f'META-INF/{section}.list').decode('utf-8').splitlines()
            require(rows and (section != 'versions' or len(rows) == 1), 'wrong server bundle layout')
            for row in rows:
                digest, label, name = row.split('\t')
                if section == 'versions':
                    require(label == version, 'wrong nested server release')
                # Never use a path from the archive as a filesystem destination.
                target = directory / f'{len(entries):03}.jar'
                source = bundle.getinfo(f'META-INF/{section}/{name}')
                require(0 < source.file_size <= (128 << 20), 'invalid nested JAR size')
                with bundle.open(source) as input_file, target.open('xb') as output:
                    shutil.copyfileobj(input_file, output)
                require(sha256_file(target) == digest, f'{version}: wrong bundled digest for {label}')
                entries.append(str(target))
    return os.pathsep.join(entries)


def verify(java, root, protocol, row, version, references, out, adapter, timeout=120,
           *, building=False, shared=False):
    jar = (references / version / 'server.jar').resolve(strict=True)
    with jar.open('rb') as stream:
        sha1 = hashlib.file_digest(stream, 'sha1').hexdigest()
    pinned = BUILD_STOCK if building else STOCK
    require((jar.stat().st_size, sha1) == pinned[version], f'incorrect Mojang {version} server JAR')
    require(row['source_unchanged'] and row['copy_unchanged'] and row['process']['exit_code'] == 0,
            f'{version}: live preview violated the read-only contract or crashed')
    events = row['events']
    cases = ['build', 'other', 'reconnect'] if building else ['outbound', 'separate', 'reconnect', 'cleared']
    if shared:
        require(building, 'shared replay requires the build codecs')
        cases = ['anchor', 'shared'] if protocol == 340 else ['shared']
    require([item['case'] for item in events] == cases,
            'missing or reordered sessions')
    paths = []
    for item in events:
        path = root / str(protocol) / (item['case'] + '.bin.gz')
        require(item['protocol'] == protocol and sha256_file(path) == item['transcript_sha256'],
                f'{version}: changed native capture {path}')
        if 'compression_threshold' in row:
            measured = preview_transport.verify(path.parent, item['case'], row['compression_threshold'])
            require(measured == item['transport'], f'{version}: changed transport bytes')
        paths.append(path)

    directory = out / version
    directory.mkdir()
    log = directory / 'stock.log'
    hand_ids = []
    if building and any('inventory' in event for event in events):
        from run_legacy_build import CATALOG, checked_layouts
        layout = checked_layouts(json.loads(CATALOG.read_text('utf8')))[protocol]
        hand_ids = [f'-Dastrium.preview.dig={layout.dig}', f'-Dastrium.preview.use={layout.use}']
    if shared:
        from compat_chest import OLD, expected_clicks, stock_counts
        from legacy_chest import LAYOUT
        if any(expected_clicks(events)):
            table = OLD if protocol < 756 else LAYOUT
            hand_ids.append(f'-Dastrium.preview.click={table[protocol][1]}')
    with tempfile.TemporaryDirectory(dir=directory) as scratch, log.open('xb') as output:
        classpath = stock_classpath(jar, version, protocol, Path(scratch))
        # Keep stock warnings and loader errors in the evidence log. Disable
        # the bundled rolling appender, which assumes a writable game folder.
        logging = Path(scratch) / 'console.xml'
        logging.write_text('<Configuration><Appenders><Console name="Evidence" target="SYSTEM_ERR">'
                           '<PatternLayout pattern="[%level] %msg%n"/></Console></Appenders>'
                           '<Loggers><Root level="info"><AppenderRef ref="Evidence"/>'
                           '</Root></Loggers></Configuration>', encoding='ascii')
        command = [str(java), '-Xmx192m' if building else '-Xmx128m', '-XX:ActiveProcessorCount=1',
                   '-XX:+UseSerialGC', '-Djava.awt.headless=true', f'-Dastrium.preview.build={str(building).lower()}',
                   '-Dlog4j2.formatMsgNoLookups=true', f'-Dastrium.release={version}', *hand_ids,
                   f'-Dlog4j.configurationFile={logging.as_uri()}',
                   loopback_java_hosts(directory),
                   '--class-path', classpath, str(adapter), str(protocol), *map(str, paths)]
        try:
            result = subprocess.run(command, cwd=directory, stdout=output, stderr=subprocess.STDOUT,
                                    timeout=timeout)
        except subprocess.TimeoutExpired:
            raise TimeoutError(f'{version}: stock JVM timed out after {timeout}s, see {log}') from None
    lines = log.read_text(encoding='utf-8', errors='replace').splitlines()
    summary = next((line for line in lines if line.startswith(f'PASS stock {protocol} ')), None)
    require(result.returncode == 0 and summary, f'{version}: stock comparison failed, see {log}')
    if hand_ids:
        uses = [d for event in events for d in event['decisions']]
        changes = [c[0] for event in events for c in event['inventory']]
        digs = sum(not d['place'] for d in uses)
        off = sum(bool(d.get('offhand')) for d in uses)
        main = len(uses) - off - digs
        expected = (f"verified items swaps={changes.count('swap')} drops={changes.count('drop_rejected')} "
                    f"main={main} off={off} digs={digs}")
        require(expected in lines, f'{version}: wrong hand or action semantics, expected {expected}')
    counts = dict((k, int(v)) for k, v in re.findall(r'(\w+)=(\d+)', summary))
    if shared:
        counts.update(stock_counts(protocol, events, lines))
    chunks = sum(len(step.get('added', ())) for event in events for step in event['events'])
    heartbeats = sum(len(event['keepalives']) for event in events)
    require(counts['logins'] == len(events) and counts['chunks'] == chunks and
            counts['heartbeats'] == heartbeats and counts['lights'] == (chunks if 477 <= protocol < 757 else 0),
            f'{version}: stock packet counts disagree with live navigation')
    if 'compression_threshold' in row:
        frames = sum(event['transport'][direction]['frames'] for event in events
                     for direction in ('clientbound', 'serverbound'))
        require(counts['frames'] == frames, f'{version}: stock decoder missed captured frames')
    print(version, summary, flush=True)
    return {'protocol': protocol, 'version': version, 'server_sha1': sha1,
            'input': str(root), 'input_sha256': sha256_file(root / 'result.json'),
            'counts': counts, 'stock_summary': summary, 'stock_log_sha256': sha256_file(log)}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--run', action='append', required=True, type=Path,
                        help='a passing run_preview_navigation.py output directory, repeatable')
    parser.add_argument('--all', action='store_true', help='require all supported projection releases')
    parser.add_argument('--references', type=Path, required=True)
    parser.add_argument('--java', type=Path, required=True)
    parser.add_argument('--java25', type=Path,
                        help='separate Java 25 launcher for 26.1 and later, defaults to --java')
    parser.add_argument('--jvm-timeout', type=int, default=120, metavar='SECONDS',
                        help='time limit per stock server JVM, including startup (default 120)')
    parser.add_argument('--out', type=Path, required=True)
    args = parser.parse_args()
    if args.jvm_timeout < 1:
        parser.error('--jvm-timeout must be positive')
    if args.all and len(args.run) != len(RELEASES):
        parser.error('incomplete release matrix')
    compare(args.run, args.out, args.references, args.java, args.java25, args.jvm_timeout, args.all)


def compare(sources, out, references, java, java25, timeout, full):
    """Consume completed runs in order, keeping at most one stock JVM alive."""
    java, version = check_java(java)
    modern = modern_version = None
    out = out.resolve()
    out.mkdir(parents=True)
    adapter = out / ADAPTER.name
    shutil.copy2(ADAPTER, adapter)
    adapter_sha256 = sha256_file(adapter)
    runs = {}
    captures = set()
    builds = set()
    for source in sources:
        root = source.resolve(strict=True)
        report = json.loads((root / 'result.json').read_text(encoding='utf-8'))
        require(report['schema'] == 'astrium.preview-navigation.v1' and report['passed'],
                f'{root}: native navigation test did not pass')
        legacy = [(int(k), row) for k, row in report['previews'].items() if int(k) in PINNED]
        require(len(legacy) == 1, 'expected one legacy protocol per run')
        protocol, row = legacy[0]
        label = row.get('release', VERSIONS[protocol])
        require(RELEASES.get(label) == protocol and label not in runs,
                'duplicate or mismatched release label')
        # Shared wire numbers require separate runs. Do not count one trace twice.
        first_trace = row['events'][0]['transcript_sha256']
        require(first_trace not in captures, 'reused a live capture for another release')
        captures.add(first_trace)
        builds.add((report['host_sha256'], report['bridge_sha256']))
        if full:
            require(len(builds) == 1, 'the complete preview matrix requires a single host and bridge build')
        if protocol >= 775 and modern is None:
            modern, modern_version = check_java(java25) if java25 else (java, version)
            require(int(re.search(r'\bversion "(\d+)', modern_version)[1]) >= 25,
                    '26.1 or later requires Java 25 or newer, use --java25')
        require(sha256_file(adapter) == adapter_sha256, 'stock adapter changed during comparison')
        runs[label] = verify(modern if protocol >= 775 else java, root, protocol, row, label,
                             references, out, adapter, timeout)
    if full:
        require(runs.keys() == STOCK.keys() == RELEASES.keys(), 'incomplete release matrix')
    require(runs and sha256_file(adapter) == adapter_sha256, 'no captures or adapter changed')
    result = {'passed': True, 'java': version, 'java25': modern_version, 'checks': runs,
              'scope': 'offline stock registry and packet-body round-trips of live native captures',
              'releases': len(runs), 'protocols': len({r['protocol'] for r in runs.values()}),
              'counts': {k: sum(row['counts'][k] for row in runs.values())
                         for k in ('logins', 'frames', 'chunks', 'lights', 'heartbeats')},
              'adapter_sha256': adapter_sha256}
    write_json(out / 'result.json', result)
    return result


if __name__ == '__main__':
    main()
