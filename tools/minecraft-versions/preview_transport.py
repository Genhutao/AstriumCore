"""Record and verify both Minecraft byte streams for native preview sessions."""
from contextlib import contextmanager
import gzip
from pathlib import Path
import struct
import zipfile
import zlib

from release_chunks import require
from run_play393_dual import sha256_file
from viaproxy import MAX_FRAME, Payload, encode_varint, read_varint


class Capture:
    """Preserve the TCP payload, including framing and compression, in each direction."""

    def __init__(self, sock, received, sent):
        self.sock, self.received, self.sent = sock, received, sent

    def settimeout(self, timeout):
        self.sock.settimeout(timeout)

    def recv(self, size):
        part = self.sock.recv(size)
        self.received.write(part)
        return part

    def sendall(self, part):
        self.sock.sendall(part)
        self.sent.write(part)


def paths(root: Path, case: str):
    return root / (case + '.received.gz'), root / (case + '.sent.gz')


@contextmanager
def capture(sock, root, case):
    received, sent = paths(root, case)
    with gzip.open(received, 'xb', compresslevel=1) as downstream, \
            gzip.open(sent, 'xb', compresslevel=1) as upstream:
        yield Capture(sock, downstream, upstream)


def exact(stream, size):
    result = stream.read(size)
    require(len(result) == size, 'truncated transport evidence')
    return result


def packet(stream, expected, threshold):
    """Validate a frame independently of the online client and its deflater."""
    prefix = bytearray()

    def read(size):
        part = exact(stream, size)
        prefix.extend(part)
        return part

    length = read_varint(read)
    require(0 < length <= MAX_FRAME and prefix == encode_varint(length), 'bad frame length')
    data = Payload(exact(stream, length))
    compressed = False
    if threshold is not None:
        expanded = data.varint()
        require(data.offset == len(encode_varint(expanded)), 'noncanonical data length')
        compressed = len(expected) >= threshold
        require(expanded == (len(expected) if compressed else 0), 'wrong compression threshold')
    body = data.data[data.offset:]
    if compressed:
        inflater = zlib.decompressobj()
        body = inflater.decompress(body, len(expected) + 1)
        require(inflater.eof and not inflater.unused_data and not inflater.unconsumed_tail,
                'incomplete or concatenated zlib stream')
    require(body == expected, 'wire bytes do not match packet transcript')
    return length + len(prefix), int(compressed)


def measure(transcript, received, sent, expected_threshold):
    total = {direction: dict(frames=0, compressed_frames=0, wire_bytes=0, baseline_bytes=0)
             for direction in ('clientbound', 'serverbound')}
    active = None
    login = True
    deferred = offered = awaiting_ack = False
    while header := transcript.read(9):
        require(len(header) == 9, 'short packet transcript header')
        direction, kind, size = struct.unpack('>cII', header)
        require(direction in (b'S', b'C') and size <= MAX_FRAME, 'bad transport transcript')
        clientbound = direction == b'C'
        stats = total['clientbound' if clientbound else 'serverbound']
        body = exact(transcript, size)
        if not clientbound and not stats['frames']:
            deferred = kind == 0 and body.startswith(encode_varint(778))
        expected = encode_varint(kind) + body
        size, compressed = packet(received if clientbound else sent, expected, active)
        stats['frames'] += 1
        stats['compressed_frames'] += compressed
        stats['wire_bytes'] += size
        if awaiting_ack:
            require(not clientbound and kind == 3 and not body, 'expected 26.4 Login Acknowledged')
            active = expected_threshold
            awaiting_ack = False
        if clientbound and login and kind == 3:
            require(not offered and expected_threshold is not None and
                    body == encode_varint(expected_threshold), 'unexpected Set Compression')
            offered = True
            if not deferred:
                active = expected_threshold
        else:
            # The uncompressed equivalent does not send Set Compression.
            stats['baseline_bytes'] += len(expected) + len(encode_varint(len(expected)))
        if clientbound and login and kind == 2:
            require(offered == (expected_threshold is not None), 'missing Set Compression before Login Success')
            if deferred:
                # The 26.4 client installs outbound compression only after
                # writing its Login Acknowledged in the previous framing.
                require(body and body[-1] == (2 if offered else 0), 'wrong 26.4 Login Success options')
                awaiting_ack = True
            login = False
    require(not login and not awaiting_ack and not received.read(1) and not sent.read(1),
            'incomplete transport replay')
    return total


def verify(root, case, threshold):
    received, sent = paths(root, case)
    expected = threshold if threshold is not None and threshold >= 0 else None
    with gzip.open(root / (case + '.bin.gz'), 'rb') as transcript, \
            gzip.open(received, 'rb') as downstream, gzip.open(sent, 'rb') as upstream:
        stats = measure(transcript, downstream, upstream, expected)
    stats['threshold'] = expected
    stats['received_sha256'] = sha256_file(received)
    stats['sent_sha256'] = sha256_file(sent)
    return stats


def archive_evidence(root, files, output):
    """Package the explicit set of locally verified logs and captures once."""
    base = root.resolve(strict=True)
    members = []
    for file in files:
        target = file.resolve(strict=True)
        require(target.is_file() and target.is_relative_to(base), 'evidence outside result directory')
        members.append((target, target.relative_to(base).as_posix()))
    require(len(set(name for _, name in members)) == len(members), 'duplicate evidence path')
    with zipfile.ZipFile(output, 'x') as bundle:
        for file, name in members:
            codec = zipfile.ZIP_STORED if file.suffix == '.gz' else zipfile.ZIP_DEFLATED
            bundle.write(file, name, compress_type=codec)
    with zipfile.ZipFile(output) as saved:
        require(saved.testzip() is None, 'invalid archived file')
    return sha256_file(output)
