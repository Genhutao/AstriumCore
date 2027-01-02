#!/usr/bin/env python3
"""Replay a writable direct archive with the original server codecs for each release."""
import argparse
import hashlib
import json
from pathlib import Path
import re
import subprocess
import tempfile

from generate_native773 import PATCHES, PER_VERSION, VERSIONS, stock_source
from release_chest_storage import REGION, read_origin, saved_chests
from release_chunks import require
from release_containers import ChestSetup
from release_gameplay import Game, registered_session
from release_wire import offline_id, replay
from run_native773 import (EXTRA_RELEASES, NEIGHBOURS, RELEASE_PROTOCOL, ROOT, STAR_NAME, TABLES, TARGET,
                           MappedChest, captured_config, config_sections, core_offer, pack_for, profile_for, roles_for)
from run_play393_dual import sha256_file, write_json
from run_release_play import net_log, saved_position
from verify_legacy_preview import BUILD_STOCK, stock_classpath
from viaproxy import check_java, loopback_java_hosts

SOURCES = {p: ROOT / f'native/tests/protocol{773 if p <= 773 else 778}_mojang.java' for p in TABLES}
SOURCES.update({p: ROOT / 'native/tests/protocol765_mojang.java' for p in PATCHES if p <= 765})
SOURCES[774] = SOURCES[773]  # 1.21.11 control, using its own published class names
CLICK_SOURCE = ROOT / 'native/tests/protocol_compat_click.java'


def official(java, directory, release, traces, out, *, expected=None, terrain=None, box_literals=False):
    protocol = PER_VERSION.get(release) or RELEASE_PROTOCOL[release]
    require(protocol > 754 or terrain is None, 'the dedicated world always has sixteen sections')
    jar = (directory / release / 'server.jar').resolve(strict=True)
    with jar.open('rb') as stream:
        digest = hashlib.file_digest(stream, 'sha1').hexdigest()
    require((jar.stat().st_size, digest) == BUILD_STOCK[release], f'unverified {release} JAR')
    log = out / f'{release}.log'
    with tempfile.TemporaryDirectory(dir=out) as folder:
        work = Path(folder)
        classpath = stock_classpath(jar, release, protocol, work)
        # The verifier only needs the captured console stream. Vanilla's
        # default rolling file appender also tries to create a logs tree.
        logging = work / 'log4j2.xml'
        logging.write_text('<Configuration><Appenders><Console name="Console" target="SYSTEM_ERR">'
                           '<PatternLayout pattern="%msg%n"/></Console></Appenders><Loggers>'
                           '<Root level="info"><AppenderRef ref="Console"/></Root></Loggers></Configuration>',
                           encoding='utf-8')
        template = stock_source(SOURCES[protocol], protocol, work, release)
        driver = work / 'StockReplay.java'
        driver.write_text(template.read_text('utf8') + '\n' + CLICK_SOURCE.read_text('utf8'), encoding='utf8')
        driver_sha256 = sha256_file(driver)
        command = [str(java), '-Xmx224m', '-XX:ActiveProcessorCount=1', '-XX:+UseSerialGC',
                   '-Dlog4j2.configurationFile=' + logging.as_uri(),
                   '-Djava.awt.headless=true', loopback_java_hosts(work), '--class-path', classpath,
                   str(driver), release,
                   *(str(trace) for trace in traces)]
        if box_literals:
            command.insert(1, '-Dastrium.boxLiterals=true')
        if terrain is not None:
            # One character per chunk, obtained from the separately checked
            # respawn sequence. A trip can revisit the same dimension.
            require(len(traces) == 1 and isinstance(terrain, str) and 0 < len(terrain) <= 4096
                    and set(terrain) <= set('ONE'), 'invalid terrain sequence')
            command.insert(1, '-Dastrium.terrain=' + terrain)
        with log.open('xb') as stream:
            result = subprocess.run(command, cwd=work, timeout=240, stdout=stream, stderr=subprocess.STDOUT)
        require(result.returncode == 0, f'{release} stock roundtrip failed, see {log}')
    matches = re.findall(r'^PASS stock ' + re.escape(release) + r' ((?:[a-z]+=\d+ ?)+)$',
                         log.read_text('utf-8', errors='replace'), re.M)
    require(len(matches) == 1, f'missing {release} codec result')
    values = {name: int(number) for name, number in (field.split('=') for field in matches[0].split())}
    fallback = ((1, 0, 1) if release in EXTRA_RELEASES.get(protocol, ()) else
                (6, 0, 2) if protocol < 766 else (3, 3, 2))
    full, known, moves = expected or {'1.21.9': (3, 0, 1),
                                      '1.21.10': (1, 2, 1)}.get(release, fallback)
    require(values['sessions'] == len(traces) == values['joins'] == full + known and
            values['chunks'] >= 9 * len(traces) and values['movements'] == moves and
            values['full'] == full and values['known'] == known and
            values['inventories'] >= len(traces) and values['recipes'] > 0,
            'incomplete stock results')
    if terrain is None:
        height = 16 if protocol <= 754 else 24
        require(values['sections'] == height * values['chunks'], 'incomplete stock terrain decoding')
    else:
        require(values['chunks'] == len(terrain) and
                values['sections'] == 16 * len(terrain) + 8 * terrain.count('O'),
                'incomplete multi-dimension stock terrain decoding')
    require(0 <= values['reordered'] <= values['semantic'], 'invalid reorder count')
    return dict(values, jar_sha1=digest, log_sha256=sha256_file(log), driver_sha256=driver_sha256)


def check_archive(root, tables, protocol=773):
    filename, digest = TABLES[protocol]
    report = json.loads((root / 'report.json').read_text('utf-8'))
    require(report['schema'] == f'astrium.direct-{protocol}.v1' and report['pass'] and report['source_unchanged']
            and report['tables'] == digest, 'missing successful direct run')
    sections = config_sections(tables / filename, protocol)
    releases = VERSIONS if protocol == 773 else (TARGET[protocol], '1.21.11')
    releases += EXTRA_RELEASES.get(protocol, ())
    traces = {key: [] for key in releases}
    names = {}
    require([part['action'] for part in report['rounds']] == ['deposit', 'withdraw', 'check'],
            'incomplete restart sequence')
    for i, part in enumerate(report['rounds']):
        action = part['action']
        folder = root / action
        require(part == json.loads((folder / 'result.json').read_text('utf-8')), 'changed phase report')
        require(part['shutdown']['exit_code'] == 0 and part['shutdown']['stopped'], 'unclean host exit')
        if not i:
            require(set(part['rejected']) == set(map(str, NEIGHBOURS[protocol])), 'missing protocol rejection')
        log = net_log((folder / 'host.log').read_text('utf-8', errors='replace'))
        region = folder / REGION
        require(sha256_file(region) == part['region_sha256'] and
                saved_chests(read_origin(region), 1, action, expected_item=STAR_NAME) == part['chests'],
                'changed region or invalid physical chest')
        roles = roles_for(protocol, i)
        require(len(part['sessions']) == len(roles), 'wrong role count')
        for row, (role, release) in zip(part['sessions'], roles):
            profile = profile_for(tables, release)
            trace = folder / (role + '.bin.gz')
            dat = folder / (role + '.dat')
            require(row['pass'] and row['release'] == release and row['protocol'] == profile.protocol
                    and row['trace'] == trace.name and row['username'].startswith(role)
                    and row['uuid'] == str(offline_id(row['username']))
                    and names.setdefault(role, row['uuid']) == row['uuid']
                    and sha256_file(trace) == row['trace_sha256'] and sha256_file(dat) == row['player_sha256'],
                    'unexpected role, identity or capture')
            require(row['status']['advertised_protocol'] == profile.protocol
                    and row['status']['ping_sent'] == row['status']['pong_received'], 'bad status or ping')
            pack = pack_for(profile, role, i)
            require(pack == row['core'], 'unexpected resource pack')
            if profile.protocol == protocol:
                require(captured_config(trace, protocol) == sections[bool(pack)], 'bad CONFIG registry or tag frames')
                if protocol < 764:
                    require('config' not in row, 'unexpected CONFIG phase')
                else:
                    require(row['config']['known_pack_offer'] == core_offer(protocol),
                            'unexpected core pack offer')
            if role == 'Fixture':
                game = ChestSetup(profile, 1)
            elif role == 'Build':
                game = Game(profile, 0, ('place', 'break', 'check')[i])
            elif role == 'Storage':
                game = MappedChest(profile, action)
            else:
                game = None
            evidence = replay(trace, profile, row, game=game, known_core=pack)
            require(all(row.get(key) == value for key, value in json.loads(json.dumps(evidence)).items()),
                    f'{role} trace and recorded results disagree')
            if game:
                require(game.backend(log, row, dat) == row['backend'], 'changed backend or player data')
            else:
                conn, _ = registered_session(log, row)
                require(int(conn) == row['backend']['connection'] and row['backend']['accepted_moves'] > 0 and
                        saved_position(dat) == row['movement'][:3] == row['backend']['saved_position'] and
                        len(row['keepalive_ids']) == row['backend']['keepalives_answered'] >= 2,
                        'movement or heartbeat not persisted')
            traces[release].append(trace)
    counts = [3, 3, 4] if protocol == 773 else [6, 4]
    counts.extend([1] * len(EXTRA_RELEASES.get(protocol, ())))
    require([len(traces[name]) for name in releases] == counts, 'missing direct sessions')
    return traces


def run(args):
    protocol = args.protocol
    source = args.run.resolve(strict=True)
    tables = args.tables.resolve(strict=True)
    out = args.out.resolve()
    references = args.references.resolve(strict=True)
    require(not any(out.is_relative_to(path) for path in (source, references, tables)), 'output inside inputs')
    java, java_version = check_java(args.java)
    traces = check_archive(source, tables, protocol)
    out.mkdir(parents=True)
    report = {'schema': f'astrium.direct-{protocol}.replay.v1', 'source_sha256': sha256_file(source / 'report.json'),
              'adapter_sha256': sha256_file(SOURCES[protocol]), 'java': java_version,
              'wire_replays': {release: len(paths) for release, paths in traces.items()},
              'stock': {}, 'pass': False}
    try:
        for release in (r for r in traces if RELEASE_PROTOCOL[r] == protocol):
            values = official(java, references, release, traces[release], out)
            report['stock'][release] = values
            print('PASS', release, 'stock frames', values['frames'], 'chunks', values['chunks'], flush=True)
        report['pass'] = True
    finally:
        write_json(out / 'report.json', report)
    return 0


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--protocol', type=int, choices=tuple(TABLES), default=773)
    parser.add_argument('--run', type=Path, required=True)
    parser.add_argument('--tables', type=Path, required=True)
    parser.add_argument('--references', type=Path, required=True)
    parser.add_argument('--java', type=Path, required=True)
    parser.add_argument('--out', type=Path, required=True)
    raise SystemExit(run(parser.parse_args()))
