#!/usr/bin/env python3
"""Negative startup cases for the optional direct adapters. No world or JVM needed."""
import argparse
import json
from pathlib import Path
import shutil
import subprocess

from release_chunks import require
from run_native773 import TABLES, free_ports
from run_play393_dual import sha256_file, write_json
from viaproxy import LOOPBACK


def guard(host, tables, folder, protocol=773):
    filename, digest = TABLES[protocol]
    source = tables / filename
    require(sha256_file(source) == digest, 'expected pinned table data')
    require(not folder.is_relative_to(tables.resolve()) and
            not folder.is_relative_to(host.parent.resolve()), 'output inside inputs')
    folder.mkdir(parents=True)
    for path in (host, host.with_name('mcchajian_bridge.dll')):
        shutil.copy2(path, folder / path.name)
    host = folder / host.name
    changed = bytearray(source.read_bytes())
    changed[-1] ^= 1
    for name, blob in [('wrong', changed), ('short', changed[:-1]), ('extra', changed + b'\0')]:
        (folder / name).mkdir()
        (folder / name / filename).write_bytes(blob)
    endpoint = ['--net-port', str(free_ports()[0]), '--bind-ip', LOOPBACK]
    flag = f'--compat-{protocol}'
    option = [flag, str(tables)]
    results = []
    cases = [
        ('missing-value', endpoint + [flag], 'requires one directory'),
        ('duplicate', endpoint + option + option, 'requires one directory'),
        ('missing', endpoint + [flag, 'missing'], 'expected ' + filename),
        ('truncated', endpoint + [flag, 'short'], 'expected ' + filename),
        ('trailing', endpoint + [flag, 'extra'], 'expected ' + filename),
        ('bad-digest', endpoint + [flag, 'wrong'], 'SHA-256 mismatch'),
        ('bind-mismatch', endpoint[:-1] + ['127.0.0.2'] + option, 'requires the regular listener'),
        ('zero-port', ['--net-port', '0', '--bind-ip', LOOPBACK] + option, 'requires the regular listener'),
        ('no-port', ['--bind-ip', LOOPBACK] + option, 'requires the regular listener'),
        ('old-preview', endpoint + option + ['--legacy-world', 'missing'], 'requires the regular listener'),
        ('new-preview', endpoint + option + ['--modern-world', 'missing'], 'requires the regular listener'),
    ]
    if protocol != 773:
        (folder / 'online.properties').write_bytes(b'online-mode=true\n')
        cases.append(('online', endpoint + option + ['--server-properties', 'online.properties'],
                      'requires a local offline fixture'))
    for name, args, reason in cases:
        path = folder / (name + '.log')
        with path.open('xb') as log:
            result = subprocess.run([str(host), '1', *args], cwd=folder, timeout=12,
                                    stdout=log, stderr=subprocess.STDOUT)
        text = path.read_text('utf-8', errors='replace')
        require(result.returncode != 0 and reason in text and '[host] holding for' not in text and
                '[net] listening' not in text, f'unexpected {name} result: {text[-400:]}')
        results.append({'case': name, 'exit_code': result.returncode, 'reason': reason,
                        'log_sha256': sha256_file(path)})
    require(sha256_file(source) == digest, 'changed input data')
    report = {'pass': True, 'startup_cases': results, 'tables': digest, 'host': sha256_file(host),
              'bridge': sha256_file(host.with_name('mcchajian_bridge.dll'))}
    write_json(folder / 'report.json', report)
    return report


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--protocol', type=int, choices=tuple(TABLES), default=773)
    parser.add_argument('--host', type=Path, required=True)
    parser.add_argument('--tables', type=Path, required=True)
    parser.add_argument('--out', type=Path, required=True)
    args = parser.parse_args()
    result = guard(args.host.resolve(strict=True), args.tables.resolve(strict=True), args.out.resolve(), args.protocol)
    print(json.dumps({'pass': result['pass'], 'startup_cases': len(result['startup_cases'])}))
