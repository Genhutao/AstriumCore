#!/usr/bin/env python3
"""Audit staged Mojang releases and extract protocol and world versions from the pinned JARs."""

import argparse
import json
from pathlib import Path
import zipfile

from catalog import FIRST_RELEASE, SIDES, file_matches


def embedded_version(jar, release):
    with zipfile.ZipFile(jar) as archive:
        try:
            record = json.loads(archive.read('version.json'))
        except KeyError:
            return None
    if record.get('name') != release:
        raise ValueError(f'version.json name mismatch: {jar}')
    for key in ('protocol_version', 'world_version'):
        if type(record.get(key)) is not int or record[key] < 0:
            raise ValueError(f'invalid version.json {key}: {jar}')
    return record


def verify(catalog, references):
    entries = catalog['entries']
    versions = [entry['id'] for entry in entries]
    if (not versions or len(set(versions)) != catalog['release_count'] or
            len(versions) != catalog['release_count'] or
            versions[0] != FIRST_RELEASE or versions[-1] != catalog['latest_release']):
        raise ValueError('expected one entry per official release in the full catalog')
    matrix = []
    total_bytes = 0
    for entry in entries:
        release = entry['id']
        row = {'id': release, 'released_utc': entry['released_utc'], 'java': entry['java'], 'references': {}}
        pinned_values = None
        for side in SIDES:
            item = entry['downloads'][side]
            jar = references / release / f'{side}.jar'
            if not file_matches(jar, item):
                raise ValueError(f'Mojang input hash or size mismatch: {jar}')
            total_bytes += item['size']
            row['references'][side] = {'size': item['size'], 'sha1': item['sha1']}
            metadata = embedded_version(jar, release)
            if metadata is None:
                continue
            values = {key: metadata[key] for key in ('protocol_version', 'world_version')}
            if pinned_values is not None and pinned_values != values:
                raise ValueError(f'embedded client/server protocol or world version differs: {release}')
            pinned_values = values
        row['embedded_version'] = pinned_values
        matrix.append(row)
    return {'source': catalog['source'], 'releases': len(matrix),
            'reference_jars': len(matrix) * len(SIDES), 'verified_bytes': total_bytes, 'entries': matrix}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--catalog', type=Path, required=True)
    parser.add_argument('--references', type=Path, required=True)
    parser.add_argument('--output', type=Path, required=True)
    args = parser.parse_args()
    if args.output.exists():
        parser.error('--output already exists')
    result = verify(json.loads(args.catalog.read_text(encoding='utf-8')), args.references)
    with args.output.open('x', encoding='utf-8') as output:
        json.dump(result, output, indent=2)
        output.write('\n')
    print(f"Verified {result['reference_jars']} JARs, {result['verified_bytes']:,} bytes")


if __name__ == '__main__':
    main()
