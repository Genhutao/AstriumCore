"""Offline loopback wire client for the translated release matrix.

PLAY evidence is gathered from each connection separately. The runner then
checks the owning host's per-connection movement, keepalive and save logs.
"""
from collections import Counter
import gzip
import hashlib
import json
import math
import socket
import struct
import time
import uuid
import zlib

from play393 import MAX_NBT_TAGS, _read_join_game, _skip_nbt_payload
from release_chunks import boolean, bounded, compound, read_chunk, require
from viaproxy import LOOPBACK, MAX_FRAME, Payload, Wire, encode_string, encode_varint


def offline_id(username):
    raw = hashlib.md5(('OfflinePlayer:' + username).encode(), usedforsecurity=False).digest()
    return uuid.UUID(bytes=raw, version=3)


class RecordedWire(Wire):
    """Store the two directions after framing/decompression for independent replay."""
    def __init__(self, sock, deadline, trace):
        super().__init__(sock, deadline)
        self.trace = trace

    def record(self, direction, packet_id, body):
        self.trace.write(struct.pack('>cII', direction, packet_id, len(body)))
        self.trace.write(body)

    def receive(self):
        packet_id, data = super().receive()
        self.record(b'C', packet_id, data.data[data.offset:])
        return packet_id, data

    def send(self, packet_id, body=b''):
        super().send(packet_id, body)
        self.record(b'S', packet_id, body)


class ReplayWire:
    def __init__(self, trace):
        self.trace = trace
        self.threshold = None

    def record(self, expected):
        direction, packet_id, size = struct.unpack('>cII', self.trace.read(9))
        require(direction == expected and size <= MAX_FRAME, 'bad trace direction or size')
        body = self.trace.read(size)
        require(len(body) == size, 'truncated trace body')
        return packet_id, body

    def receive(self):
        kind, body = self.record(b'C')
        return kind, Payload(body)

    def send(self, packet_id, body=b''):
        require(self.record(b'S') == (packet_id, body), f'replay send mismatch at {packet_id:#x}')


def login_start(protocol, username, claimed_id=None):
    hello = encode_string(username)
    if 759 <= protocol <= 760:
        hello += b'\x00'  # no signing key
    if 760 <= protocol <= 763:
        if claimed_id is None:
            return hello + b'\x00'
        require(len(claimed_id) == 16, 'bad optional UUID')
        return hello + b'\x01' + claimed_id
    require(claimed_id is None, 'optional UUID not supported by this Login Start')
    if protocol >= 764:
        hello += offline_id(username).bytes
    return hello


def login(wire, port, profile, username, *, claimed_id=None, defer_ack=False):
    protocol = profile.protocol
    pending_threshold = None

    def acknowledge_options(packet, flags):
        # 26.4 defers compression until Apply Options or Login Finished.
        # The acknowledgement itself is still in the *previous* framing mode.
        require(flags in (0, 2), f'unexpected offline connection flags {flags:#x}')
        if flags & 2:
            require(pending_threshold is not None and wire.threshold is None,
                    'missing or duplicate compression negotiation')
        wire.send(packet)
        if flags & 2:
            wire.threshold = pending_threshold

    wire.send(0, encode_varint(protocol) + encode_string(LOOPBACK) + struct.pack('>HB', port, 2))
    wire.send(0, login_start(protocol, username, claimed_id))
    for _ in range(64):
        kind, data = wire.receive()
        if kind == 0:
            raise ValueError(f'login disconnect: {data.string()[:240]}')
        if kind == 1:
            raise ValueError('unexpected encryption request from offline fixture')
        if kind == 3:
            require(pending_threshold is None, 'duplicate compression request')
            pending_threshold = bounded(data, MAX_FRAME, 'compression threshold')
            data.finish()
            if protocol < 778:
                wire.threshold = pending_threshold
            continue
        if kind == 4 and protocol >= 393:
            request_id = data.varint()
            data.string()
            wire.send(2, encode_varint(request_id) + b'\x00')
            continue
        if kind == 5 and protocol >= 766:
            wire.send(4, encode_string(data.string()) + b'\x00')
            data.finish()
            continue
        if kind == 6 and protocol >= 778:
            (flags,) = data.unpack('>B')
            data.finish()
            acknowledge_options(5, flags)
            continue
        require(kind == 2, f'unexpected login packet {kind:#x}')
        player_id = (uuid.UUID(data.string()) if protocol < 735 else
                     uuid.UUID(bytes=bytes(data.read(16))))
        returned = data.string()
        require(returned == username, f'wrong login name {returned!r}')
        require(player_id == offline_id(username), 'login returned a different offline UUID')
        if protocol >= 759:
            for _ in range(bounded(data, 1024, 'profile properties')):
                data.string()
                data.string()
                if boolean(data):
                    data.string()
        if 766 <= protocol <= 767:
            boolean(data)  # strict errors
        if protocol >= 776:
            wire.server_session_id = uuid.UUID(bytes=bytes(data.read(16)))
        flags = data.unpack('>B')[0] if protocol >= 778 else 0
        data.finish()
        if defer_ack:
            require(764 <= protocol < 778, 'deferring Login Acknowledged is unsupported here')
        elif protocol >= 764:
            acknowledge_options(3, flags)
        return str(player_id)
    raise ValueError('login packet budget exhausted')


def settings(protocol, view=4, locale='en_us'):
    # locale, view distance, chat mode, colours, skin parts, dominant hand
    body = encode_string(locale) + bytes((view, 0, 1, 0x7f, 1))
    if protocol >= 755:
        body += b'\x00'  # no filtering
    if protocol >= 757:
        body += b'\x01'  # permit listing
    if protocol >= 768:
        body += b'\x00'  # all particles
    return body


def configure(wire, profile, *, initial_info=None, late_info=None, known_core=None):
    cb, sb = profile.config_cb, profile.config_sb
    info = settings(profile.protocol) if initial_info is None else initial_info
    if info:
        wire.send(sb['CLIENT_INFORMATION'], info)
    registries = {}
    known = None
    for _ in range(2048):
        kind, data = wire.receive()
        if kind == cb['DISCONNECT']:
            raise ValueError(f'config disconnect: {bytes(data.data[data.offset:])[:180]!r}')
        if kind == cb.get('SELECT_KNOWN_PACKS'):
            require(known is None, 'duplicate known packs')
            known = [[data.string() for _ in range(3)]
                     for _ in range(bounded(data, 1024, 'known packs'))]
            data.finish()
            # Request complete registries by default. The optional direct
            # 773 test replays an exact offer against that JAR's built-in pack.
            if known_core is None:
                wire.send(sb['SELECT_KNOWN_PACKS'], b'\x00')
            else:
                require(known == [['minecraft', 'core', known_core]], 'unexpected known-pack offer')
                wire.send(sb['SELECT_KNOWN_PACKS'], b'\x01' + b''.join(map(encode_string, known[0])))
        elif kind == cb.get('COOKIE_REQUEST'):
            wire.send(sb['COOKIE_RESPONSE'], encode_string(data.string()) + b'\x00')
            data.finish()
        elif kind == cb['REGISTRY_DATA']:
            if profile.protocol < 766:
                compound(data, named=False)
                registries['combined'] = 1
            else:
                key = data.string()
                require(key not in registries, 'duplicate registry ' + key)
                count = bounded(data, 65536, 'registry size')
                budget = [MAX_NBT_TAGS]
                for _ in range(count):
                    data.string()
                    if boolean(data):
                        # Registry data is network NBT. A 26.3+ block_transformer
                        # entry is a list, unlike compound-valued biome entries.
                        (tag,) = data.unpack('>B')
                        require(1 <= tag <= 12, 'invalid registry data tag')
                        _skip_nbt_payload(data, tag, 0, budget)
                registries[key] = count
            data.finish()
        elif kind == cb['KEEP_ALIVE']:
            wire.send(sb['KEEP_ALIVE'], bytes(data.read(8)))
            data.finish()
        elif kind == cb.get('PING'):
            wire.send(sb['PONG'], bytes(data.read(4)))
            data.finish()
        elif kind == cb['FINISH_CONFIGURATION']:
            data.finish()
            require(registries, 'configuration missing registries')
            if profile.protocol >= 766:
                require(registries.get('minecraft:dimension_type', 0) > 0 and
                        registries.get('minecraft:worldgen/biome', 0) > 0,
                        'configuration missing dimensions or biomes')
            if late_info is not None:
                wire.send(sb['CLIENT_INFORMATION'], late_info)
            wire.send(sb['FINISH_CONFIGURATION'])
            return {'registries': registries, 'known_pack_offer': known}
    raise ValueError('configuration packet budget exhausted')


def read_join(data, protocol):
    if protocol <= 404:
        join = _read_join_game(data)
        require(join['dimension'] == 0, 'expected overworld')
        return join
    (entity,) = data.unpack('>i')
    if protocol < 735:
        mode, dim = data.unpack('>Bi')
        require(dim == 0, 'expected overworld')
        if protocol >= 573:
            data.read(8)  # seed
        (maximum,) = data.unpack('>B')
        require(data.string(), 'missing level type')
        view = data.varint()
        boolean(data)  # reduced debug
        if protocol >= 573:
            boolean(data)  # respawn screen
        dimension = 'minecraft:overworld'
    else:
        if protocol >= 751:
            boolean(data)  # hardcore
        if protocol < 764:
            mode, _ = data.unpack('>Bb')
        dimensions = [data.string() for _ in range(bounded(data, 1024, 'dimensions'))]
        require('minecraft:overworld' in dimensions, 'overworld missing in Join Game')
        if protocol < 764:
            compound(data, named=True)  # dimension codec and other registries
        else:
            maximum, view = data.varint(), data.varint()
            data.varint()  # simulation distance
            boolean(data)
            boolean(data)
            boolean(data)  # limited crafting
        if 751 <= protocol <= 758:
            compound(data, named=True)
        elif protocol < 766:
            data.string()
        else:
            data.varint()  # dimension type id
        dimension = data.string()
        require(dimension == 'minecraft:overworld', f'unexpected spawn dimension {dimension}')
        if protocol < 778:
            data.read(8)  # hashed seed
        if protocol < 764:
            maximum = data.varint() if protocol >= 751 else data.unpack('>B')[0]
            view = data.varint()
            if protocol >= 757:
                data.varint()
            boolean(data)
            boolean(data)
        else:
            mode, _ = data.unpack('>Bb')
        if protocol < 778:
            boolean(data)  # debug
        boolean(data)  # flat
        if protocol >= 759 and boolean(data):
            data.string()
            data.read(8)
        if protocol >= 763:
            data.varint()  # portal cooldown
        if protocol >= 768:
            data.varint()  # sea level
        if protocol >= 776:
            boolean(data)  # online mode
        if protocol >= 766:
            boolean(data)  # secure chat
    require((mode & ~8) <= 3 and 0 < view <= 64, 'invalid game mode or view distance')
    data.finish()
    return {'entity_id': entity, 'game_mode': mode, 'dimension': dimension,
            'max_players': maximum, 'view_distance': view}


def read_position(data, protocol, previous):
    if protocol >= 768:
        teleport_id = data.varint()
        x, y, z, dx, dy, dz, yaw, pitch, flags = data.unpack('>ddddddffI')
        require(flags <= 0x1ff and all(map(math.isfinite, (dx, dy, dz))), 'invalid velocity')
    else:
        x, y, z, yaw, pitch, flags = data.unpack('>dddffB')
        require(flags <= 31, 'invalid position flags')
        teleport_id = data.varint()
        if 755 <= protocol <= 761:
            boolean(data)  # dismount
    data.finish()
    base = previous or (0.0,) * 5
    position = [value + base[i] if flags & (1 << i) else value
                for i, value in enumerate((x, y, z, yaw, pitch))]
    lower, upper = (-64, 320) if protocol >= 755 else (0, 256)
    require(all(map(math.isfinite, position)) and lower <= position[1] < upper,
            f'invalid position {position}')
    return position, teleport_id


def teleport_ack(protocol, teleport_id, position):
    result = encode_varint(teleport_id)
    if protocol >= 777:  # 26.3 sends the applied pose with the ID
        result += struct.pack('>dddff', *position)
    return result


def unsigned_command(profile, timestamp, command):
    protocol = profile.protocol
    if protocol < 759:
        return profile.sb['CHAT'], encode_string('/' + command)
    body = encode_string(command)
    if protocol < 766:
        body += struct.pack('>qqB', timestamp, 0, 0)  # unsigned, no signable arguments
        if protocol <= 760:
            body += b'\x00'  # signed preview
        if protocol == 760:
            body += b'\x00\x00'  # previous messages and last received
        elif protocol >= 761:
            body += bytes(4)  # offset 0 and 20-bit acknowledgement set
    return profile.sb['CHAT_COMMAND'], body


def list_command(profile, timestamp):
    return unsigned_command(profile, timestamp, 'list')


def modified_utf(raw):
    """Decode the Java DataOutput.writeUTF spelling used by network NBT."""
    require(0 not in raw and all(byte < 0xf0 for byte in raw), 'non-Java UTF-8 in NBT')
    units = raw.replace(b'\xc0\x80', b'\x00').decode('utf-8', errors='surrogatepass')
    return units.encode('utf-16-be', errors='surrogatepass').decode('utf-16-be')


def literal_component(data):
    """Extract the root text of the literal system components emitted by this fixture."""
    def string():
        (size,) = data.unpack('>H')
        return modified_utf(bytes(data.read(size)))

    (tag,) = data.unpack('>B')
    require(tag in (8, 9, 10), 'bad system component')
    if tag == 8:
        return string()
    budget = [MAX_NBT_TAGS]
    if tag == 9:
        _skip_nbt_payload(data, tag, 0, budget)
        return ''
    text = None
    while True:
        (child,) = data.unpack('>B')
        if not child:
            return text or ''
        if string() == 'text':
            require(child == 8 and text is None, 'invalid component text')
            text = string()
        else:
            _skip_nbt_payload(data, child, 1, budget)


def system_text(data, protocol):
    if protocol < 765:
        component = json.loads(data.string())
        text = component.get('text', '') if isinstance(component, dict) else component
        if not isinstance(text, str):
            text = ''
    else:
        text = literal_component(data)
    if protocol < 759:
        data.read(1)
        if protocol >= 735:
            data.read(16)
    elif protocol == 759:
        data.varint()
    else:
        boolean(data)
    data.finish()
    return text


def is_list_response(text, username):
    return text == f'There are 1 of a max of 1 players online: {username}'


def play(wire, profile, username, timestamp, report, *, local_control=False, game=None):
    protocol, cb, sb = profile.protocol, profile.cb, profile.sb
    chunk_id = cb.get('LEVEL_CHUNK_WITH_LIGHT', cb.get('LEVEL_CHUNK'))
    message_id = cb.get('SYSTEM_CHAT', cb.get('CHAT'))
    position = None
    spawn = None
    join = None
    movement = None
    echoed = []
    confirmed = []
    reply = None
    post_move = None
    chunks = {}
    batch = None
    batches = []
    loaded = False
    received = Counter()
    report.update(keepalive_ids=echoed, teleport_ids=confirmed, batches=batches, packets=received)
    for _ in range(8192):
        kind, data = wire.receive()
        received[str(kind)] += 1
        report['last_packet'] = hex(kind)
        if kind == cb['DISCONNECT']:
            raise ValueError(f'play disconnect: {bytes(data.data[data.offset:])[:240]!r}')
        if kind == cb['LOGIN']:
            require(join is None, 'duplicate join')
            join = report['join'] = read_join(data, protocol)
            if protocol < 764:
                wire.send(sb['CLIENT_INFORMATION'], settings(protocol))
        elif kind == cb['PLAYER_POSITION']:
            require(join is not None, 'position before join')
            position, teleport_id = read_position(data, protocol, position)
            wire.send(sb['ACCEPT_TELEPORTATION'], teleport_ack(protocol, teleport_id, position))
            confirmed.append(teleport_id)
            report['position'] = position
            require(movement is None, 'server reset position after movement')
            spawn = math.floor(position[0] / 16), math.floor(position[2] / 16)
        elif kind == cb.get('CHUNK_BATCH_START'):
            data.finish()
            require(batch is None, 'nested chunk batch')
            batch = 0
        elif kind == cb.get('CHUNK_BATCH_FINISHED'):
            size = data.varint()
            data.finish()
            require(batch == size, f'chunk batch count {size} != {batch}')
            wire.send(sb['CHUNK_BATCH_RECEIVED'], struct.pack('>f', 20.0))
            batches.append(size)
            batch = None
        elif kind == chunk_id:
            require(join is not None, 'chunk before join')
            require(protocol < 764 or batch is not None, 'chunk outside batch')
            chunk = read_chunk(data, protocol, sample_at=game.target if game else None)
            if batch is not None:
                batch += 1
            if chunk['full']:
                chunks[chunk['x'], chunk['z']] = chunk
            report['unique_chunks'] = len(chunks)
        elif kind == cb['KEEP_ALIVE']:
            require(join is not None, 'keepalive before join')
            (value,) = data.unpack('>q')
            data.finish()
            wire.send(sb['KEEP_ALIVE'], struct.pack('>q', value))
            echoed.append(value)
            if movement is not None and post_move is None and value not in echoed[:-1]:
                post_move = report['post_move_keepalive'] = value
                # Require the host's response to a command sent after the final
                # echo. Closing immediately can drop a queued ViaProxy write.
                wire.send(*list_command(profile, timestamp))
        elif kind == cb.get('PING'):
            wire.send(sb['PONG'], bytes(data.read(4)))
            data.finish()
        elif kind == cb.get('COOKIE_REQUEST'):
            wire.send(sb['COOKIE_RESPONSE'], encode_string(data.string()) + b'\x00')
            data.finish()
        elif kind == message_id:
            text = system_text(data, protocol)
            if (post_move is not None or (game and game.awaiting_list)) and is_list_response(text, username):
                reply = report['list_reply'] = text
        elif game is not None:
            game.observe(kind, data, report)
        if not loaded and spawn in chunks and (protocol < 764 or batches):
            if 'PLAYER_LOADED' in sb:
                wire.send(sb['PLAYER_LOADED'])
            loaded = True
            if local_control:
                # The matrix runner provisions this account only in its own
                # isolated copy, and only connects it directly to its 774 host.
                wire.send(sb['CHAT_COMMAND'], encode_string('stop'))
                return
        if game is not None:
            if loaded and batch is None:
                if reply is not None:
                    return
                game.step(wire, chunks[spawn], report, timestamp)
            continue
        if loaded and movement is None and echoed:
            cx, cz = spawn
            area = [(cx + dx, cz + dz) for dx in range(-1, 2) for dz in range(-1, 2)]
            if not all(point in chunks for point in area):
                continue
            require(all(chunks[point]['nonzero_blocks'] and chunks[point]['biome_entries']
                        for point in area), 'empty terrain in spawn 3x3')
            report['spawn_chunk'] = chunks[spawn]
            report['populated_3x3'] = True
            movement = report['movement'] = [position[0] + 0.25, *position[1:]]
            wire.send(sb['MOVE_PLAYER_POS_ROT'], struct.pack('>dddffB', *movement, 1))
        if post_move is not None and reply is not None and batch is None:
            return
    raise ValueError('PLAY packet budget exhausted')


def exchange(wire, port, profile, username, timestamp, report, *, local_control=False, game=None, known_core=None):
    report['phase'] = 'login'
    report['uuid'] = login(wire, port, profile, username)
    report['compression'] = wire.threshold
    if profile.protocol >= 764:
        report['phase'] = 'config'
        report['config'] = configure(wire, profile, known_core=known_core)
    report['phase'] = 'play'
    play(wire, profile, username, timestamp, report, local_control=local_control, game=game)
    report['phase'] = 'complete'


def player_loaded_marker(row):
    # 1.21.2/3 have no Player Loaded packet. A translated client still
    # uses the 774 ViaProxy backend and must satisfy the existing yes check.
    direct = row.get('enums', {}).get('source') == 'official server report'
    return 'player_loaded=no' if direct and row['protocol'] < 769 else 'player_loaded=yes'


def probe(port, profile, username, timeout, trace_path, *, game=None, known_core=None):
    stamp = time.time_ns() // 1000000
    start = time.monotonic()
    report = {'release': profile.release, 'protocol': profile.protocol, 'enums': profile.enums,
              'username': username, 'port': port, 'timestamp': stamp, 'trace': trace_path.name,
              'wire_pass': False}
    try:
        with gzip.open(trace_path, 'xb', compresslevel=1) as trace, \
                socket.create_connection((LOOPBACK, port), timeout=timeout) as sock:
            exchange(RecordedWire(sock, start + timeout, trace), port, profile, username,
                     stamp, report, game=game, known_core=known_core)
            if game is not None:
                # Let the proxy observe a FIN after the final command reply.
                # Closing with unread telemetry can otherwise produce a TCP
                # reset on Windows even after the application has completed.
                sock.shutdown(socket.SHUT_WR)
                drained = 0
                until = min(start + timeout, time.monotonic() + 4)
                while True:
                    sock.settimeout(max(.001, until - time.monotonic()))
                    extra = sock.recv(8192)
                    if not extra:
                        break
                    drained += len(extra)
                    require(drained <= MAX_FRAME and time.monotonic() <= until,
                            'excess data after final gameplay reply')
                report['closing_bytes'] = drained
        report['wire_pass'] = True
    except (ValueError, OSError, EOFError, zlib.error, struct.error) as error:
        report['error'] = f'{type(error).__name__}: {error}'
    report['elapsed_s'] = round(time.monotonic() - start, 3)
    return report


def replay(trace_path, profile, report, *, game=None, known_core=None):
    evidence = {}
    with gzip.open(trace_path, 'rb') as trace:
        exchange(ReplayWire(trace), report['port'], profile, report['username'],
                 report['timestamp'], evidence, game=game, known_core=known_core)
        require(not trace.read(1), 'trailing trace data')
    return evidence
