#!/usr/bin/env python3
"""Read-only Anvil region scanner + saved-world content assertions.

Used by heavy_join_probe's optional target ``world_assert`` (round 96/97) to
verify real mod world writes against the staged source world instead of
trusting a command reply. Also runnable as a CLI for audits:

    python -B -X utf8 tools/server-bench/world_region_scan.py \
        --source fixtures/world-20261209/region \
        --saved build/heavy-join/roguelikedungeons/world/region \
        [--assert-json '{...}']

Design (round 97): a full overworld region can hold ~66M blocks, too large for
a Python dict. Chunks whose raw region payload bytes are byte-identical to the
source are skipped; only changed chunks are decoded (both sides) and diffed in
blocks. Memory stays bounded by one chunk pair at a time.

Anvil section ``Y`` is a section coordinate: world y = Y*16 + ly. The paletted
container order is index = (ly*16 + lz)*16 + lx (4096 entries per section);
single-entry palettes carry no data array. (An earlier revision mislabeled Y as
world y and only kept one layer per section; fixed round 97.)

This is a verification helper, not a world writer; it never mutates any file.
"""
from __future__ import annotations

import argparse
import collections
import json
import struct
import sys
import zlib
from pathlib import Path


def _read_nbt(buf: bytes, pos: int = 0):
    def rd_str(p: int):
        n = struct.unpack_from('>H', buf, p)[0]
        p += 2
        return buf[p:p + n].decode('utf-8', 'replace'), p + n

    def rd_payload(tag: int, p: int):
        if tag == 1:
            return struct.unpack_from('>b', buf, p)[0], p + 1
        if tag == 2:
            return struct.unpack_from('>h', buf, p)[0], p + 2
        if tag == 3:
            return struct.unpack_from('>i', buf, p)[0], p + 4
        if tag == 4:
            return struct.unpack_from('>q', buf, p)[0], p + 8
        if tag == 5:
            return struct.unpack_from('>f', buf, p)[0], p + 4
        if tag == 6:
            return struct.unpack_from('>d', buf, p)[0], p + 8
        if tag == 7:
            n = struct.unpack_from('>i', buf, p)[0]
            p += 4
            return buf[p:p + n], p + n
        if tag == 8:
            return rd_str(p)
        if tag == 9:
            et = buf[p]
            n = struct.unpack_from('>i', buf, p + 1)[0]
            p += 5
            out = []
            for _ in range(n):
                v, p = rd_payload(et, p)
                out.append(v)
            return out, p
        if tag == 10:
            out = {}
            while True:
                t = buf[p]
                p += 1
                if t == 0:
                    return out, p
                name, p = rd_str(p)
                v, p = rd_payload(t, p)
                out[name] = v
        if tag == 11:
            n = struct.unpack_from('>i', buf, p)[0]
            p += 4
            return list(struct.unpack_from('>%di' % n, buf, p)), p + 4 * n
        if tag == 12:
            n = struct.unpack_from('>i', buf, p)[0]
            p += 4
            return list(struct.unpack_from('>%dq' % n, buf, p)), p + 8 * n
        raise ValueError('nbt tag %d at %d' % (tag, p))

    t = buf[pos]
    pos += 1
    _name, pos = rd_str(pos)
    v, pos = rd_payload(t, pos)
    return v, pos


def _decompress_payload(payload: bytes) -> bytes:
    ct = payload[0]
    if ct in (1, 2):
        return zlib.decompress(payload[1:])
    if ct == 3:
        return payload[1:]
    if ct == 4:
        return zlib.decompress(payload[1:], 16 + zlib.MAX_WBITS)
    raise ValueError('unknown region compression %d' % ct)


def _chunk_nbt_from_payload(payload: bytes):
    return _read_nbt(_decompress_payload(payload))[0]


def read_region_payloads(path: Path):
    """Return {(chunk_x, chunk_z): raw compressed payload bytes} for one .mca."""
    b = Path(path).read_bytes()
    parts = Path(path).stem.split('.')
    rx, rz = int(parts[1]), int(parts[2])
    out = {}
    for i in range(1024):
        off = struct.unpack_from('>I', b, i * 4)[0]
        if off == 0:
            continue
        so = (off >> 8) * 4096
        if so + 5 > len(b):
            continue
        ln = struct.unpack_from('>I', b, so)[0]
        if ln < 1:
            continue
        raw = b[so + 4:so + 4 + ln]
        cx = rx * 32 + (i % 32)
        cz = rz * 32 + (i // 32)
        out[(cx, cz)] = raw
    return out


def _region_payload_map(region_dir):
    """{(cx, cz): (region_path, payload)} across all r.*.mca in a directory."""
    out = {}
    for rp in sorted(Path(region_dir).glob('r.*.mca')):
        for key, raw in read_region_payloads(rp).items():
            out[key] = raw
    return out


def chunk_blocks(nbt):
    """Decode block_states of one chunk -> {(lx, world_y, lz): serialized_name}."""
    out = {}
    for sec in nbt.get('sections') or []:
        sy = sec.get('Y')
        bs = sec.get('block_states')
        if bs is None or sy is None:
            continue
        pal = bs.get('palette') or []
        if not pal:
            continue
        names = []
        for p in pal:
            n = p.get('Name', '?')
            props = p.get('Properties')
            if props:
                n += '[' + ','.join('%s=%s' % (k, props[k]) for k in sorted(props)) + ']'
            names.append(n)
        base_y = int(sy) * 16
        if len(names) == 1:
            for i in range(4096):
                out[(i & 15, base_y + ((i >> 8) & 15), (i >> 4) & 15)] = names[0]
            continue
        data = bs.get('data') or []
        bits = max(4, (len(names) - 1).bit_length())
        per = 64 // bits
        mask = (1 << bits) - 1
        for i in range(4096):
            li = i // per
            if li >= len(data):
                break
            v = (data[li] >> ((i % per) * bits)) & mask
            out[(i & 15, base_y + ((i >> 8) & 15), (i >> 4) & 15)] = (
                names[v] if v < len(names) else '?')
    return out


def diff_world_regions(source_region_dir, saved_region_dir, max_changed_chunks=None):
    """Stream-diff source vs saved world; return ({pos: (before, after)}, meta).

    Only chunks whose raw payload bytes differ are decoded, so an overworld
    fixture with millions of unchanged blocks stays cheap. Positions use world
    coordinates (x, y, z).
    """
    src = _region_payload_map(source_region_dir)
    sav = _region_payload_map(saved_region_dir)
    diff = {}
    changed_chunks = []
    decoded = 0
    keys = set(src) | set(sav)
    for key in sorted(keys):
        sraw = src.get(key)
        araw = sav.get(key)
        if sraw == araw:
            continue
        changed_chunks.append(key)
        if max_changed_chunks is not None and len(changed_chunks) > max_changed_chunks:
            raise RuntimeError('too many changed chunks (>%d)' % max_changed_chunks)
        decoded += 1
        sb = chunk_blocks(_chunk_nbt_from_payload(sraw)) if sraw is not None else {}
        ab = chunk_blocks(_chunk_nbt_from_payload(araw)) if araw is not None else {}
        cx, cz = key
        ox, oz = cx * 16, cz * 16
        for k in set(sb) | set(ab):
            bv, av = sb.get(k), ab.get(k)
            if bv != av:
                diff[(ox + k[0], k[1], oz + k[2])] = (bv, av)
    meta = {
        'source_chunks': len(src),
        'saved_chunks': len(sav),
        'changed_chunks': len(changed_chunks),
        'changed_chunk_coords': [list(c) for c in changed_chunks[:32]],
        'decoded_chunks': decoded,
        'diff_total': len(diff),
    }
    return diff, meta


def plain_block(serialized: str | None) -> str:
    if not serialized:
        return 'minecraft:air'
    i = serialized.find('[')
    return serialized if i < 0 else serialized[:i]


def summarize_diff(diff, top_n: int = 30):
    """Counts by after plain block id (new non-air content), bbox and per-y."""
    plain_counts = collections.Counter()
    serialized_counts = collections.Counter()
    ys = collections.Counter()
    for (_x, y, _z), (_bv, av) in diff.items():
        if av is None:
            continue
        pid = plain_block(av)
        plain_counts[pid] += 1
        serialized_counts[av] += 1
        ys[y] += 1
    return {
        'diff_total': len(diff),
        'plain_counts': dict(plain_counts.most_common(top_n)),
        'serialized_top': dict(serialized_counts.most_common(top_n)),
        'non_air_diff': sum(v for k, v in plain_counts.items() if k != 'minecraft:air'),
        'y_min': min(ys) if ys else None,
        'y_max': max(ys) if ys else None,
    }


def verify_world_assert(source_region_dir, saved_region_dir, spec):
    """Evaluate a target's ``world_assert`` spec against the saved-world diff.

    Spec keys:
      - ``blocks``: {plain_block_id: minimum count among diff positions whose
        after plain id matches}.
      - ``deep``: {plain_block_id: {'y_max': int, 'min': int}} minimum count of
        matching diff positions at y <= y_max (proves low-y content, e.g. ground
        farm / underground fill).
      - ``high``: {plain_block_id: {'y_min': int, 'min': int}} minimum count of
        matching diff positions at y >= y_min (proves tall tower / upper rooms).
      - ``y_span``: {'blocks': [ids], 'min_le': int, 'max_ge': int}: observed
        min y <= min_le and max y >= max_ge across those ids.
      - ``bbox``: {'blocks': [ids] (default all assertion ids), 'x': [lo,hi],
        'y': [lo,hi], 'z': [lo,hi]} all diff positions of those ids must fall
        inside the given inclusive box.
    Returns a JSON-friendly evidence dict with ``verified`` and per-check flags.
    """
    diff, meta = diff_world_regions(source_region_dir, saved_region_dir)
    plain_counts = collections.Counter()
    plain_ys = collections.defaultdict(list)
    plain_pos = collections.defaultdict(list)
    for (x, y, z), (_bv, av) in diff.items():
        if av is None:
            continue
        pid = plain_block(av)
        plain_counts[pid] += 1
        plain_ys[pid].append(y)
        plain_pos[pid].append((x, y, z))

    checks = {}
    details = {}
    blocks_spec = spec.get('blocks') or {}
    for bid, want in blocks_spec.items():
        got = plain_counts.get(bid, 0)
        checks['blocks:' + bid] = got >= int(want)
        details['blocks:' + bid] = {'want_min': int(want), 'got': got}
    deep_spec = spec.get('deep') or {}
    for bid, rule in deep_spec.items():
        y_max = int(rule.get('y_max', -10))
        want = int(rule.get('min', 1))
        got = sum(1 for y in plain_ys.get(bid, []) if y <= y_max)
        checks['deep:' + bid] = got >= want
        details['deep:' + bid] = {'y_max': y_max, 'want_min': want, 'got': got}
    high_spec = spec.get('high') or {}
    for bid, rule in high_spec.items():
        y_min = int(rule.get('y_min', 90))
        want = int(rule.get('min', 1))
        got = sum(1 for y in plain_ys.get(bid, []) if y >= y_min)
        checks['high:' + bid] = got >= want
        details['high:' + bid] = {'y_min': y_min, 'want_min': want, 'got': got}
    span_spec = spec.get('y_span') or {}
    if span_spec:
        ids = span_spec.get('blocks') or sorted(set(blocks_spec) | set(deep_spec))
        vals = [y for bid in ids for y in plain_ys.get(bid, [])]
        if vals:
            if 'min_le' in span_spec:
                ok = min(vals) <= int(span_spec['min_le'])
                checks['y_span:min'] = ok
                details['y_span:min'] = {'min_le': int(span_spec['min_le']),
                                         'got_min': min(vals), 'ok': ok}
            if 'max_ge' in span_spec:
                ok = max(vals) >= int(span_spec['max_ge'])
                checks['y_span:max'] = ok
                details['y_span:max'] = {'max_ge': int(span_spec['max_ge']),
                                         'got_max': max(vals), 'ok': ok}
        else:
            if 'min_le' in span_spec:
                checks['y_span:min'] = False
                details['y_span:min'] = {'error': 'no blocks'}
            if 'max_ge' in span_spec:
                checks['y_span:max'] = False
                details['y_span:max'] = {'error': 'no blocks'}
    bbox = spec.get('bbox')
    if bbox:
        ids = bbox.get('blocks')
        if not ids:
            ids = sorted(set(blocks_spec) | set(deep_spec))
        axis_checks = {}
        for axis, idx in (('x', 0), ('y', 1), ('z', 2)):
            rng = bbox.get(axis)
            if not rng:
                continue
            lo, hi = int(rng[0]), int(rng[1])
            vals = [p[idx] for bid in ids for p in plain_pos.get(bid, [])]
            if vals:
                ok = min(vals) >= lo and max(vals) <= hi
                axis_checks[axis] = {'range': [lo, hi], 'min': min(vals),
                                     'max': max(vals), 'ok': ok}
            else:
                axis_checks[axis] = {'range': [lo, hi], 'min': None,
                                     'max': None, 'ok': False}
            checks['bbox:' + axis] = bool(axis_checks[axis]['ok'])
        details['bbox'] = axis_checks

    summary = summarize_diff(diff)
    verified = bool(checks) and all(checks.values())
    out = {
        'verified': verified,
        'checks': checks,
        'details': details,
        'plain_counts': summary['plain_counts'],
        'serialized_top': summary['serialized_top'],
        'diff_total': summary['diff_total'],
        'non_air_diff': summary['non_air_diff'],
        'y_min': summary['y_min'],
        'y_max': summary['y_max'],
    }
    out.update(meta)
    return out


def main() -> int:
    ap = argparse.ArgumentParser(description=__doc__)
    ap.add_argument('--source', required=True, help='source/fixture region dir')
    ap.add_argument('--saved', required=True, help='saved/run region dir')
    ap.add_argument('--assert-json', default=None,
                    help='optional world_assert JSON to evaluate')
    ap.add_argument('--top', type=int, default=40)
    args = ap.parse_args()
    if args.assert_json:
        spec = json.loads(args.assert_json)
        res = verify_world_assert(args.source, args.saved, spec)
    else:
        diff, meta = diff_world_regions(args.source, args.saved)
        res = summarize_diff(diff, top_n=args.top)
        res.update(meta)
    print(json.dumps(res, ensure_ascii=False, indent=2, sort_keys=True))
    return 0 if (not args.assert_json or res.get('verified')) else 1


if __name__ == '__main__':
    sys.exit(main())
