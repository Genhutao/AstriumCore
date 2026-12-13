#!/usr/bin/env python3
"""Store and validate the original Minecraft protocol frames of a capture."""
from __future__ import annotations

import argparse
import hashlib
import ipaddress
import json
from pathlib import Path
import zlib

RAW_FRAME_FILE = "raw-frames.bin"
RAW_FRAME_FORMAT = "minecraft-frame-v1"


def loopback_host(host: str) -> str:
    if host.lower() == "localhost":
        return "127.0.0.1"
    address = ipaddress.ip_address(host)
    if not address.is_loopback:
        raise ValueError("expected a loopback address")
    return str(address)


def read_varint(buf: bytes, pos: int):
    start = pos
    value = 0
    for shift in range(0, 35, 7):
        if pos >= len(buf):
            raise ValueError("truncated VarInt")
        byte = buf[pos]
        pos += 1
        value |= (byte & 0x7F) << shift
        if not byte & 0x80:
            return value, pos - start, pos
    raise ValueError("VarInt exceeds 5 bytes")


def store_raw_frame(output, frame: bytes) -> dict:
    metadata = {"raw_frame_off": output.tell(), "raw_frame_len": len(frame),
                "raw_frame_sha256": hashlib.sha256(frame).hexdigest()}
    output.write(frame)
    return metadata


def _span(row, offset_key, length_key, source):
    offset, length = row.get(offset_key), row.get(length_key)
    if type(offset) is not int or offset != source.tell():
        raise ValueError(f"non-contiguous {offset_key}")
    if type(length) is not int or not 0 <= length <= 64 * 1024 * 1024 + 5:
        raise ValueError(f"invalid {length_key}")
    data = source.read(length)
    if len(data) != length:
        raise ValueError(f"truncated {length_key} span")
    return data


def _check_payload(row, frame_data, payload):
    compressed, data_len = row.get("compressed"), row.get("data_len")
    active = row.get("compression_active")
    if type(compressed) is not bool or type(active) is not bool or compressed != active:
        raise ValueError("parsed frame disagrees with negotiated compression mode")
    if compressed:
        length, _, prefix_end = read_varint(frame_data, 0)
        if type(data_len) is not int or data_len != length:
            raise ValueError("Data Length disagrees with parsed record")
        body = frame_data[prefix_end:]
        if length:
            decoder = zlib.decompressobj()
            body = decoder.decompress(body, len(payload) + 1)
            if not decoder.eof or decoder.unused_data or len(body) != length:
                raise ValueError("zlib stream does not match Data Length")
    else:
        if data_len is not None:
            raise ValueError("unexpected Data Length")
        body = frame_data
    if body != payload:
        raise ValueError("raw frame payload differs from wire.bin")


def validate_capture(directory: Path) -> int:
    """Validate index coverage, frame hashes and parsed payload spans. Return frame count."""
    meta = json.loads((directory / "meta.json").read_text(encoding="utf-8"))
    if meta.get("raw_frame_format") != RAW_FRAME_FORMAT or meta.get("raw_frame_file") != RAW_FRAME_FILE:
        raise ValueError("missing original frame metadata")
    if meta.get("errors") != []:
        raise ValueError("proxy did not complete the capture without errors")
    counts = {"C2S": 0, "S2C": 0, "decode_fail": 0}
    frame_count = 0
    with ((directory / "capture.jsonl").open(encoding="utf-8") as records,
          (directory / RAW_FRAME_FILE).open("rb") as raw,
          (directory / "wire.bin").open("rb") as wire):
        for number, line in enumerate(records, 1):
            try:
                row = json.loads(line)
                if not isinstance(row, dict) or type(row.get("seq")) is not int or row["seq"] != frame_count:
                    raise ValueError("invalid sequence number")
                direction = row.get("dir")
                if direction not in ("C2S", "S2C") or type(row.get("decoded")) is not bool:
                    raise ValueError("invalid direction or decoded flag")
                frame = _span(row, "raw_frame_off", "raw_frame_len", raw)
                if row.get("frame_len") != len(frame) or row.get("raw_frame_sha256") != hashlib.sha256(frame).hexdigest():
                    raise ValueError("frame length or checksum mismatch")
                length, _, prefix_end = read_varint(frame, 0)
                frame_data = frame[prefix_end:]
                if length <= 0 or length != len(frame_data):
                    raise ValueError("Packet Length disagrees with raw frame span")
                payload = _span(row, "wire_off", "wire_len", wire)
                if row.get("len") != len(payload):
                    raise ValueError("parsed payload length mismatch")
                if row.get("deframe_ok") is True:
                    _check_payload(row, frame_data, payload)
                elif row.get("deframe_ok") is not False or row["decoded"] or payload != frame_data:
                    raise ValueError("invalid failed-deframe payload record")
                counts[direction] += 1
                counts["decode_fail"] += not row["decoded"]
                frame_count += 1
            except (TypeError, ValueError, zlib.error) as exc:
                raise ValueError(f"capture.jsonl:{number}: {exc}") from exc
        if not frame_count:
            raise ValueError("capture contains no frames")
        if wire.read(1) or raw.read(1):
            raise ValueError("unindexed bytes at end of capture")
        if meta.get("wire_bytes") != wire.tell() or meta.get("raw_frame_bytes") != raw.tell():
            raise ValueError("capture byte totals disagree with metadata")
        if meta.get("raw_frame_count") != frame_count or meta["packets"].get("total_bytes") != raw.tell():
            raise ValueError("frame totals disagree with metadata")
        if any(meta["packets"].get(k) != count for k, count in counts.items()):
            raise ValueError("direction or decode totals disagree with metadata")
    return frame_count


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("connection", type=Path, help="connection directory containing capture.jsonl")
    args = parser.parse_args()
    try:
        count = validate_capture(args.connection)
    except (KeyError, OSError, TypeError, ValueError, AttributeError) as exc:
        parser.exit(1, f"[traffic-capture] FAIL: {exc}\n")
    print(f"[traffic-capture] PASS ({count} frames)")


if __name__ == "__main__":
    main()
