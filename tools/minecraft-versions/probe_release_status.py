#!/usr/bin/env python3
"""Audit release protocol mappings and probe an already-running loopback ViaProxy frontend."""

import argparse
from collections import defaultdict
import hashlib
import json
from pathlib import Path
import secrets
import socket
import struct
import subprocess
import tempfile
import time

from viaproxy import (BACKEND_VERSION, JDK21_WINDOWS, LOOPBACK, SHA256, TAG, Wire,
                      encode_string, encode_varint, loopback_port, require_distinct_ports)


EARLY_PROTOCOLS = {'1.12.2': 340, '1.13': 393, '1.13.1': 401, '1.13.2': 404}
BACKEND_PROTOCOL = 774
MAPPING_CLASS = '''\
import com.viaversion.viaversion.api.protocol.version.ProtocolVersion;
import java.util.ArrayList;
import java.util.Collections;

class ViaReleaseMapping {
    public static void main(String[] args) {
        for (String release : args) {
            var protocol = ProtocolVersion.getClosest(release);
            if (protocol == null || !protocol.isKnown()) {
                throw new IllegalArgumentException("Via has no registered protocol for " + release);
            }
            var included = new ArrayList<>(protocol.getIncludedVersions());
            Collections.sort(included);
            System.out.println(release + "\\t" + protocol.getOriginalVersion() + "\\t"
                + protocol.getName() + "\\t" + String.join(",", included));
        }
    }
}
'''


def load_json(path):
    return json.loads(path.read_text(encoding='utf-8'))


def sha256(path):
    with path.open('rb') as stream:
        return hashlib.file_digest(stream, 'sha256').hexdigest()


def artifact_protocols(java, jar, releases):
    jar = jar.resolve(strict=True)
    if sha256(jar) != SHA256:
        raise ValueError('ViaProxy JAR differs from the pinned official artifact')
    with tempfile.TemporaryDirectory() as scratch:
        source = Path(scratch) / 'ViaReleaseMapping.java'
        source.write_text(MAPPING_CLASS, encoding='utf-8')
        cmd = [str(java.resolve(strict=True)), '--class-path', str(jar), str(source), *releases]
        result = subprocess.run(cmd, cwd=scratch, check=True, text=True, capture_output=True, timeout=25)
    mappings = {}
    for line in result.stdout.splitlines():
        release, protocol, label, included = line.split('\t')
        names = included.split(',') if included else [label]
        if release in mappings or release not in names:
            raise ValueError(f'expected an exact ViaVersion release mapping for {release}')
        mappings[release] = {'protocol': int(protocol), 'artifact_label': label,
                             'artifact_included_releases': names}
    if set(mappings) != set(releases):
        raise ValueError('ViaVersion artifact omitted requested releases')
    return mappings


def prepare(catalog, verified, java, via_jar):
    releases = [row['id'] for row in catalog['entries']]
    if (len(releases) != catalog['release_count'] or len(set(releases)) != len(releases) or
            not releases or releases[0] != '1.12.2' or releases[-1] != catalog['latest_release']):
        raise ValueError('expected the full chronological Mojang release catalog')
    official_rows = {row['id']: row for row in verified['entries']}
    if (verified['releases'] != len(releases) or len(verified['entries']) != len(releases) or
            verified['reference_jars'] != 2 * len(releases) or set(official_rows) != set(releases)):
        raise ValueError('Mojang JAR verification does not cover the full release catalog')
    artifact_rows = artifact_protocols(java, via_jar, releases)
    groups = defaultdict(list)
    metadata = {}
    for row in catalog['entries']:
        release = row['id']
        official_row = official_rows[release]
        for side in ('client', 'server'):
            if any(row['downloads'][side][key] != official_row['references'][side][key]
                   for key in ('sha1', 'size')):
                raise ValueError(f'verified Mojang {side} identity differs for {release}')
        embedded = official_row['embedded_version']
        if embedded is None:
            if release not in EARLY_PROTOCOLS:
                raise ValueError(f'no official protocol evidence for {release}')
            protocol, source = EARLY_PROTOCOLS[release], 'Mojang server handshake bytecode audit'
        else:
            protocol, source = embedded['protocol_version'], 'Mojang JAR version.json'
        if protocol != artifact_rows[release]['protocol']:
            raise ValueError(f'Mojang and ViaVersion protocol IDs differ for {release}')
        groups[protocol].append(release)
        metadata[release] = {'id': release, **artifact_rows[release], 'protocol_source': source}
    if metadata[BACKEND_VERSION]['protocol'] != BACKEND_PROTOCOL:
        raise ValueError('the known Astrium backend release does not map to 774')
    return {'evidence_scope': 'status query and ping only', 'via_release': TAG, 'via_sha256': SHA256,
            'backend_release': BACKEND_VERSION, 'backend_protocol': BACKEND_PROTOCOL,
            'release_count': len(metadata), 'distinct_wire_protocols': len(groups),
            'protocol_groups': [{'protocol': protocol, 'releases': ids}
                                for protocol, ids in groups.items()],
            'releases': list(metadata.values())}


def query(port, protocol, timeout):
    deadline = time.monotonic() + timeout
    evidence = {'advertised_protocol': None, 'ping_sent': None, 'pong_received': None}
    try:
        with socket.create_connection((LOOPBACK, port), timeout=timeout) as conn:
            wire = Wire(conn, deadline)
            wire.send(0, encode_varint(protocol) + encode_string(LOOPBACK) + struct.pack('>HB', port, 1))
            wire.send(0)
            packet_id, payload = wire.receive()
            if packet_id != 0:
                raise ValueError(f'expected STATUS response id 0, received {packet_id}')
            raw = payload.string()
            evidence['response_json'] = raw
            payload.finish()
            status = json.loads(raw)
            if not isinstance(status, dict):
                raise ValueError('STATUS response root is not an object')
            version = status.get('version')
            if not isinstance(version, dict) or type(version.get('protocol')) is not int:
                raise ValueError('STATUS version.protocol is absent or non-integer')
            evidence['advertised_protocol'] = version['protocol']
            evidence['status'] = status
            token = secrets.token_bytes(8)
            evidence['ping_sent'] = token.hex()
            wire.send(1, token)
            packet_id, pong = wire.receive()
            echo = bytes(pong.read(8))
            pong.finish()
            evidence['pong_received'] = echo.hex()
            if packet_id != 1 or echo != token:
                raise ValueError('STATUS pong packet ID or nonce did not match')
    except (ValueError, OSError, EOFError) as error:
        evidence['error'] = str(error)
    evidence['status_and_ping'] = 'error' not in evidence
    return evidence


def sweep(plan, backend_port, frontend_port, expected_motd, timeout):
    require_distinct_ports(backend_port, frontend_port)
    control = query(backend_port, BACKEND_PROTOCOL, timeout)
    baseline = control.get('status', {})
    if (not control['status_and_ping'] or control['advertised_protocol'] != BACKEND_PROTOCOL or
            baseline.get('description') != {'text': expected_motd} or
            not baseline['version'].get('name')):
        return {**plan, 'backend_control': control, 'pass': False,
                'error': 'backend control did not identify the expected Astrium status endpoint'}
    probes = {}
    for row in plan['protocol_groups']:
        protocol = row['protocol']
        observed = query(frontend_port, protocol, timeout)
        status = observed.get('status', {})
        # ViaVersion rewrites the advertised number for clients with a translation path.
        # The backend's brand, description and player counts should survive the relay.
        observed['frontend_protocol_matches'] = observed['advertised_protocol'] == protocol
        observed['backend_content_preserved'] = (
            status.get('version', {}).get('name') == baseline['version']['name'] and
            status.get('description') == baseline['description'] and
            status.get('players') == baseline.get('players'))
        observed['pass'] = all(observed[key] for key in (
            'status_and_ping', 'frontend_protocol_matches', 'backend_content_preserved'))
        probes[protocol] = {'offered_protocol': protocol, 'equivalent_releases': row['releases'],
                            **observed}
    return {**plan, 'frontend_endpoint': f'{LOOPBACK}:{frontend_port}',
            'backend_endpoint': f'{LOOPBACK}:{backend_port}', 'backend_control': control,
            'probes': list(probes.values()),
            'release_status': [{'id': row['id'], 'protocol': row['protocol'],
                                'pass': probes[row['protocol']]['pass']} for row in plan['releases']],
            'pass': all(probe['pass'] for probe in probes.values())}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--catalog', type=Path, required=True)
    parser.add_argument('--verified', type=Path, required=True, help='verify_references.py output')
    parser.add_argument('--via-jar', type=Path, required=True)
    parser.add_argument('--java', type=Path, default=JDK21_WINDOWS)
    parser.add_argument('--output', type=Path, required=True, help='new JSON evidence path')
    parser.add_argument('--frontend-port', type=loopback_port)
    parser.add_argument('--backend-port', type=loopback_port)
    parser.add_argument('--motd', help='unique backend plain-text MOTD for live verification')
    parser.add_argument('--timeout', type=int, choices=range(1, 6), metavar='1–5', default=2)
    args = parser.parse_args()
    live_args = (args.frontend_port, args.backend_port, args.motd)
    if any(value is not None for value in live_args) and not all(live_args):
        parser.error('live sweep requires --frontend-port, --backend-port and --motd together')
    if args.output.exists():
        parser.error('output already exists')
    try:
        report = prepare(load_json(args.catalog), load_json(args.verified), args.java, args.via_jar)
        if args.frontend_port is not None:
            report = sweep(report, args.backend_port, args.frontend_port, args.motd, args.timeout)
        with args.output.open('x', encoding='utf-8') as output:
            json.dump(report, output, indent=2)
            output.write('\n')
        print(f"{report['release_count']} release IDs, {report['distinct_wire_protocols']} wire protocol IDs")
        if 'pass' in report:
            passed = sum(row['pass'] for row in report.get('release_status', ()))
            print(f"{passed}/{report['release_count']} release IDs passed status and pong checks")
        return 0 if report.get('pass', True) else 1
    except (ValueError, OSError, subprocess.SubprocessError) as error:
        if isinstance(error, subprocess.CalledProcessError) and error.stderr:
            print(error.stderr, end='')
        parser.exit(1, f'{error}\n')


if __name__ == '__main__':
    raise SystemExit(main())
