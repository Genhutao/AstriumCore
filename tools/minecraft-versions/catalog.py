#!/usr/bin/env python3
"""List official Minecraft releases and stage hash-verified reference JARs."""

import argparse
from concurrent.futures import ThreadPoolExecutor
from datetime import datetime, timezone
import hashlib
import json
from pathlib import Path
import re
import tempfile
from urllib.parse import urlsplit
from urllib.request import urlopen


MANIFEST = 'https://piston-meta.mojang.com/mc/game/version_manifest_v2.json'
OFFICIAL_HOSTS = {'piston-meta.mojang.com', 'piston-data.mojang.com',
                  'launchermeta.mojang.com', 'launcher.mojang.com'}
FIRST_RELEASE = '1.12.2'
SIDES = ('server', 'client')


def checked_url(url):
    parts = urlsplit(url)
    if parts.scheme != 'https' or parts.netloc not in OFFICIAL_HOSTS:
        raise ValueError(f'unexpected Mojang download URL: {url}')
    return url


def read_json(url, sha1=None):
    with urlopen(checked_url(url), timeout=30) as response:
        checked_url(response.url)
        data = response.read()
    if sha1 is not None and hashlib.sha1(data).hexdigest() != sha1:
        raise ValueError(f'launcher metadata SHA-1 mismatch: {url}')
    return json.loads(data)


def releases(manifest):
    records = {row['id']: row for row in manifest['versions'] if row['type'] == 'release'}
    latest = manifest['latest']['release']
    start = records[FIRST_RELEASE]['releaseTime']
    end = records[latest]['releaseTime']
    selected = [row for row in records.values() if start <= row['releaseTime'] <= end]
    return latest, sorted(selected, key=lambda row: row['releaseTime'])


def catalog_entry(row):
    version = row['id']
    if not re.fullmatch(r'[0-9]+(?:\.[0-9]+){1,2}', version):
        raise ValueError(f'unexpected release ID: {version}')
    meta = read_json(row['url'], row['sha1'])
    if meta['id'] != version or meta['type'] != 'release':
        raise ValueError(f'metadata identity mismatch: {version}')
    downloads = {}
    for name in (*SIDES, 'server_mappings', 'client_mappings'):
        if name in meta['downloads']:
            item = meta['downloads'][name]
            downloads[name] = {'url': checked_url(item['url']), 'sha1': item['sha1'], 'size': item['size']}
    if any(side not in downloads for side in SIDES):
        raise ValueError(f'official client or server JAR unavailable: {version}')
    return {'id': version, 'released_utc': row['releaseTime'], 'launcher_metadata': {
        'url': row['url'], 'sha1': row['sha1']}, 'java': meta.get('javaVersion'),
        'main_class': meta['mainClass'], 'downloads': downloads}


def file_matches(path, item):
    if not path.is_file() or path.stat().st_size != item['size']:
        return False
    with path.open('rb') as content:
        return hashlib.file_digest(content, 'sha1').hexdigest() == item['sha1']


def stage(root, entry, side):
    item = entry['downloads'][side]
    directory = root / entry['id']
    directory.mkdir(parents=True, exist_ok=True)
    target = directory / f'{side}.jar'
    if target.exists():
        if not file_matches(target, item):
            raise ValueError(f'existing file differs from the Mojang pin: {target}')
        return target
    with tempfile.NamedTemporaryFile(dir=directory, delete=False) as content:
        temporary = Path(content.name)
        try:
            with urlopen(checked_url(item['url']), timeout=60) as response:
                checked_url(response.url)
                digest = hashlib.sha1()
                size = 0
                while chunk := response.read(1024 * 1024):
                    size += len(chunk)
                    if size > item['size']:
                        raise ValueError(f'oversized download: {item["url"]}')
                    digest.update(chunk)
                    content.write(chunk)
            if size != item['size'] or digest.hexdigest() != item['sha1']:
                raise ValueError(f'JAR verification failed: {item["url"]}')
            content.close()
            temporary.replace(target)
        finally:
            content.close()
            temporary.unlink(missing_ok=True)
    return target


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    selection = parser.add_mutually_exclusive_group()
    selection.add_argument('--version', action='append', help='select a release, repeat for more')
    selection.add_argument('--all', action='store_true', help='select every official release in the supported range')
    parser.add_argument('--output', type=Path, required=True, help='new JSON catalog path')
    parser.add_argument('--stage', type=Path, help='reference JAR download directory')
    parser.add_argument('--side', choices=SIDES, action='append', help='sides to download, default both')
    args = parser.parse_args()
    if args.stage is not None and not (args.version or args.all):
        parser.error('--stage requires --version selections or --all')
    if args.side and args.stage is None:
        parser.error('--side requires --stage')
    if args.output.exists():
        parser.error('--output already exists')
    latest, all_rows = releases(read_json(MANIFEST))
    wanted = set(args.version or ())
    known = {row['id'] for row in all_rows}
    if wanted - known:
        parser.error(f'outside the official release range: {", ".join(sorted(wanted - known))}')
    rows = [row for row in all_rows if not wanted or row['id'] in wanted]
    with ThreadPoolExecutor(max_workers=6) as pool:
        entries = list(pool.map(catalog_entry, rows))
    if args.stage is not None:
        for entry in entries:
            for side in dict.fromkeys(args.side or SIDES):
                print(stage(args.stage, entry, side), flush=True)
    result = {'source': MANIFEST, 'retrieved_utc': datetime.now(timezone.utc).isoformat(),
              'first_release': FIRST_RELEASE, 'latest_release': latest,
              'release_count': len(all_rows), 'entries': entries}
    args.output.parent.mkdir(parents=True, exist_ok=True)
    with args.output.open('x', encoding='utf-8') as content:
        json.dump(result, content, indent=2)
        content.write('\n')
    print(f'{len(entries)}/{len(all_rows)} releases from {FIRST_RELEASE} to {latest}')


if __name__ == '__main__':
    main()
