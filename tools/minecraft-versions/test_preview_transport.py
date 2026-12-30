"""Independent framing tests for direct native login and terrain delivery."""
from io import BytesIO
from pathlib import Path
import struct
import tempfile
import unittest
import zipfile
import zlib

from preview_transport import archive_evidence, measure, packet
from viaproxy import encode_varint


def frame(body, threshold=None):
    if threshold is not None:
        body = (encode_varint(len(body)) + zlib.compress(body) if len(body) >= threshold
                else b'\x00' + body)
    return encode_varint(len(body)) + body


def example(threshold):
    transcript, downstream, upstream = BytesIO(), BytesIO(), BytesIO()
    active = None
    for direction, kind, body in ((b'S', 0, b'handshake'), (b'S', 0, b'login'),
                                  (b'C', 3, b'' if threshold is None else encode_varint(threshold)),
                                  (b'C', 2, b'profile'), (b'C', 0x20, b'x' * 2048),
                                  (b'S', 0, b'\x01')):
        if kind == 3 and threshold is None:
            continue
        transcript.write(struct.pack('>cII', direction, kind, len(body)) + body)
        target = upstream if direction == b'S' else downstream
        target.write(frame(encode_varint(kind) + body, active))
        if kind == 3:
            active = threshold
    return [BytesIO(value.getvalue()) for value in (transcript, downstream, upstream)]


class TransportTests(unittest.TestCase):
    def test_26_4_activation_waits_for_uncompressed_ack(self):
        def connection(*, flags=2, premature=False, missing=False, duplicate=False):
            transcript, down, up = BytesIO(), BytesIO(), BytesIO()

            def send(direction, kind, body, threshold=None):
                transcript.write(struct.pack('>cII', direction, kind, len(body)) + body)
                (up if direction == b'S' else down).write(frame(encode_varint(kind) + body, threshold))

            send(b'S', 0, encode_varint(778) + b'hello')
            send(b'S', 0, b'login')
            send(b'C', 3, b'\0')
            if duplicate:
                send(b'C', 3, b'\0')
            send(b'C', 2, b'profile' + bytes([flags]))
            if not missing:
                send(b'S', 3, b'', 0 if premature else None)
            send(b'C', 13, b'features', 0)
            send(b'S', 0, b'settings', 0)
            return (BytesIO(s.getvalue()) for s in (transcript, down, up))

        result = measure(*connection(), 0)
        self.assertEqual([side['compressed_frames'] for side in result.values()], [1, 1])
        for options in ({'flags': 0}, {'flags': 3}, {'premature': True}, {'missing': True}, {'duplicate': True}):
            self.assertRaises(ValueError, measure, *connection(**options), 0)

    def test_archive_is_explicit_bounded_and_create_only(self):
        with tempfile.TemporaryDirectory() as location:
            root = Path(location) / 'capture'
            root.mkdir()
            path, outside = root / 'result.json', root.parent / 'private'
            path.write_bytes(b'{}')
            outside.write_bytes(b'excluded')
            output = root / 'evidence.zip'
            for group in ([outside], [path, path]):
                self.assertRaises(ValueError, archive_evidence, root, group, output)
                self.assertFalse(output.exists())
            self.assertEqual(len(archive_evidence(root, [path], output)), 64)
            with zipfile.ZipFile(output) as bundle:
                self.assertEqual(bundle.namelist(), ['result.json'])
                self.assertEqual(bundle.read('result.json'), b'{}')
            self.assertRaises(FileExistsError, archive_evidence, root, [path], output)

    def test_threshold_before_login_and_both_directions(self):
        plain = measure(*example(None), None)
        for threshold, counts in [(0, (2, 1)), (8, (2, 0)), (9, (1, 0)),
                                  (256, (1, 0)), (2049, (1, 0)), (2050, (0, 0))]:
            compressed = measure(*example(threshold), threshold)
            for direction, count in zip(('clientbound', 'serverbound'), counts):
                with self.subTest(threshold=threshold, direction=direction):
                    row = compressed[direction]
                    self.assertEqual(row['compressed_frames'], count)
                    self.assertEqual(row['baseline_bytes'], plain[direction]['wire_bytes'])
                    if count and direction == 'clientbound':
                        self.assertLess(row['wire_bytes'], row['baseline_bytes'] / 10)

    def test_threshold_and_contents_must_match(self):
        for actual, expected in [(0, 1), (None, 256), (256, None)]:
            with self.assertRaises(ValueError):
                measure(*example(actual), expected)
        for index in range(3):
            streams = example(256)
            streams[index] = BytesIO(streams[index].getvalue()[:-1])
            with self.assertRaises(ValueError):
                measure(*streams, 256)

    def test_reject_trailing_duplicate_or_uncompressed_packets(self):
        body = b'abc'
        encoded = b'\x03' + zlib.compress(body)
        for raw in (frame(encoded + b'!'), frame(encoded + zlib.compress(body)),
                    frame(encoded[:-1]), frame(b'\x03' + zlib.compress(b'abd')),
                    frame(body, 4), frame(b'\x83\x00' + zlib.compress(body))):
            with self.assertRaises(ValueError):
                packet(BytesIO(raw), body, 3)
        with self.assertRaises(ValueError):
            packet(BytesIO(frame(body, 3)), body, 4)


if __name__ == '__main__':
    unittest.main()
