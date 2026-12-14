"""Local protocol 774 observers for the disposable mixed-tick host."""
import collections
import hashlib
import io
import socket
import struct
import threading
import time
import uuid
import zlib


def vi(n):
    out = bytearray()
    while n >= 128:
        out.append(128 | (n & 127))
        n >>= 7
    out.append(n)
    return bytes(out)


def read_vi(f):
    value = 0
    for shift in range(0, 35, 7):
        b = f.read(1)
        if not b:
            raise EOFError
        value |= (b[0] & 127) << shift
        if b[0] < 128:
            return value
    raise ValueError('invalid varint')


class Observer(threading.Thread):
    def __init__(self, port, index, proc, fixed_moves=0, move_stride=24, move_offset=0):
        super().__init__(daemon=True)
        self.fixed_moves = fixed_moves
        self.move_stride = move_stride
        self.move_offset = move_offset
        self.port, self.index, self.proc = port, index, proc
        self.error = None
        self.stats = collections.Counter()
        self.blocks = collections.Counter()
        self.ready = None
        self.stream = hashlib.sha256()
        self.light_frames = []
        self.move_counts = collections.Counter()
        self.entity_id = None

    def run(self):
        try:
            deadline = time.monotonic() + 15
            retry = threading.Event()
            while True:
                try:
                    self.observe()
                    break
                except ValueError as exc:
                    if str(exc) != 'starting' or time.monotonic() >= deadline:
                        raise
                    retry.wait(.15)
        except (OSError, EOFError, ValueError, zlib.error, struct.error) as exc:
            if not self.ready or isinstance(exc, (ValueError, struct.error, zlib.error, TimeoutError)):
                self.error = repr(exc)
        finally:
            self.end = time.monotonic()

    def observe(self):
        deadline = time.monotonic()+20
        while self.proc.poll() is None and time.monotonic() < deadline:
            try:
                sock = socket.create_connection(('127.0.0.1', self.port), timeout=1)
                break
            except (ConnectionRefusedError, TimeoutError):
                continue
        else:
            raise ValueError('host not ready')
        with sock, sock.makefile('rb') as f:
            sock.settimeout(10)
            threshold = None
            self.stats.clear()

            def send(pid, body=b''):
                frame = vi(pid)+body
                if threshold is not None:
                    frame = (vi(len(frame))+zlib.compress(frame) if len(frame) >= threshold
                             else b'\0'+frame)
                sock.sendall(vi(len(frame))+frame)

            name = f'Mix{self.index}'.encode()
            send(0, vi(774)+b'\x09localhost'+struct.pack('>HB', self.port, 2))
            send(0, vi(len(name))+name+uuid.UUID(int=self.index+1).bytes)
            state = 'login'
            last_delta = {}
            self.move_counts.clear()
            pos = None
            next_move = 0
            while True:
                size = read_vi(f)
                if not 0 < size <= 8388608:
                    raise ValueError('frame size')
                raw = f.read(size)
                if len(raw) != size:
                    raise EOFError
                frame = io.BytesIO(raw)
                declared = read_vi(frame) if threshold is not None else 0
                if declared:
                    if not threshold <= declared <= 8388608:
                        raise ValueError('compressed length outside negotiated range')
                    decoder = zlib.decompressobj()
                    data = decoder.decompress(frame.read(), declared + 1)
                    if len(data) != declared or not decoder.eof or decoder.unused_data:
                        raise ValueError('invalid compressed frame')
                    frame = io.BytesIO(data)
                    self.stats['inflated_frames'] += 1
                elif threshold is not None and len(raw)-frame.tell() >= threshold:
                    raise ValueError('uncompressed frame at or above threshold')
                pid = read_vi(frame)
                body = frame.read()
                if state == 'login':
                    if pid == 3:
                        negotiation = io.BytesIO(body)
                        if threshold is not None:
                            raise ValueError('duplicate compression negotiation')
                        threshold = read_vi(negotiation)
                        if negotiation.read() or threshold > 0x7fffffff:
                            raise ValueError('invalid compression negotiation')
                        self.stats['compression_threshold'] = threshold
                    elif pid == 2:
                        send(3)
                        state = 'config'
                    elif pid == 0 and '服务器正在启动'.encode() in body:
                        raise ValueError('starting')
                    else:
                        raise ValueError(f'login {pid}: {body[:120]!r}')
                elif state == 'config':
                    if pid == 0x0e:
                        send(7, b'\0')
                    elif pid == 3:
                        send(3)
                        state = 'play'
                    elif pid == 4:
                        send(4, body)
                else:
                    if pid == 0x46:
                        data = io.BytesIO(body)
                        send(0, vi(read_vi(data)))
                        pos = struct.unpack('>ddd', data.read(24))
                        if not self.ready:
                            self.ready = time.monotonic()
                    elif pid == 0x2b:
                        send(0x1b, body)
                    elif pid == 0x0b:
                        send(10, struct.pack('>f', 10.0))
                    elif pid in (8, 0x52):
                        self.stats['blocks'] += 1
                        self.stats['compressed_blocks' if declared else 'plain_blocks'] += 1
                        digest = hashlib.sha256(bytes([pid])+body).digest()
                        self.blocks[digest.hex()] += 1
                        self.stream.update(digest)
                    elif pid == 0x2f:
                        coords = io.BytesIO(body)
                        x, z = (read_vi(coords) for _ in range(2))
                        if max(x, z) > 0xffffffff:
                            raise ValueError('Invalid light chunk coordinate')
                        self.light_frames.append([x if x < 2**31 else x-2**32,
                                                  z if z < 2**31 else z-2**32,
                                                  len(body), declared, hashlib.sha256(body).hexdigest(),
                                                  hashlib.sha256(raw).hexdigest()])
                    elif pid == 0x30:
                        self.entity_id, = struct.unpack('>i', body[:4])
                    elif pid == 0x23:
                        last_delta.pop(read_vi(io.BytesIO(body)), None)
                        self.stats['absolute_sync'] += 1
                    elif pid in (0x33, 0x34):
                        movement = io.BytesIO(body)
                        subject = read_vi(movement)
                        dx, dy, dz = struct.unpack('>hhh', movement.read(6))
                        flags = movement.read()
                        if self.entity_id is None or subject == self.entity_id or not subject:
                            raise ValueError(f'invalid movement subject {subject} for {self.entity_id}')
                        if len(flags) != (1 if pid == 0x33 else 3) or flags[-1] > 1:
                            raise ValueError('bad movement packet length or ground flag')
                        # This fixture alternates between two X coordinates one eighth of a block apart.
                        if self.fixed_moves and dx != (-512 if self.move_counts[subject] % 2 else 512):
                            raise ValueError(f'wrong signed fixed move: {subject} {dx}')
                        if abs(dx) != 512 or dy or dz or last_delta.get(subject) == dx:
                            raise ValueError(f'unexpected delta {subject} {(dx,dy,dz)} after {last_delta.get(subject)}')
                        last_delta[subject] = dx
                        self.move_counts[subject] += 1
                        self.stats['move_packets'] += 1
                    now = time.monotonic()
                    # Drive deterministic input by the ordered block stream, not wall-clock speed.
                    due = (self.stats['moves'] < self.fixed_moves and
                           self.stats['blocks'] >= self.move_offset + (self.stats['moves']+1)*self.move_stride
                           if self.fixed_moves else now >= next_move)
                    if pos and due:
                        x,y,z = pos
                        dx = 0.125 if (self.stats['moves'] + bool(self.fixed_moves)) % 2 else 0.0
                        send(0x1d, struct.pack('>dddB', x+dx, y, z, 1))
                        self.stats['moves'] += 1
                        next_move = now + .048
