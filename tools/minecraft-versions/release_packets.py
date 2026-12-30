"""Release-to-wire bindings for the local ViaProxy PLAY matrix."""
from dataclasses import dataclass
from pathlib import Path
import subprocess
import tempfile

from play393 import verify_viaproxy_jar


def version_tuple(version):
    return tuple(int(field) for field in version.split('.'))


def read_packet_tables(java, via_jar):
    verify_viaproxy_jar(via_jar)
    source = Path(__file__).with_name('ViaPacketCatalog.java').resolve(strict=True)
    jar = via_jar.resolve(strict=True)
    command = [str(java.resolve(strict=True)), '-Xmx128m', '-XX:ActiveProcessorCount=2',
               '--class-path', str(jar), str(source), str(jar)]
    with tempfile.TemporaryDirectory() as scratch:
        result = subprocess.run(command, check=True, capture_output=True, timeout=120,
                                cwd=scratch, text=True, encoding='utf-8')
    tables = {}
    for line in result.stdout.splitlines():
        direction, state, version, *fields = line.split('\t')
        key = (state, direction)
        versions = tables.setdefault(key, {})
        ids = {name: int(number) for name, number in (field.split('=') for field in fields)}
        if (version in versions or len(ids) != len(fields) or
                len(set(ids.values())) != len(fields) or any(v < 0 for v in ids.values())):
            raise ValueError(f'invalid {key} packet enum for {version}')
        versions[version] = ids
    return tables


@dataclass(frozen=True)
class Profile:
    release: str
    protocol: int
    enums: dict
    cb: dict
    sb: dict
    config_cb: dict
    config_sb: dict


def profile_for(release, protocol, tables):
    """Each enum extends through the patch preceding the next enum of that direction."""
    target = version_tuple(release)
    enums = {}

    def select(state, direction, required):
        if state == 'config' and protocol < 764:
            return {}
        versions = tables[state, direction]
        candidates = [version for version in versions if version_tuple(version) <= target]
        if not candidates:
            raise ValueError(f'no packet enum for {release} {state} {direction}')
        version = max(candidates, key=version_tuple)
        enums[state + '_' + direction] = version
        ids = versions[version]
        missing = set(required) - ids.keys()
        if missing:
            raise ValueError(f'missing {state} {direction} packets for {release}: {sorted(missing)}')
        return ids

    cb = ['LOGIN', 'PLAYER_POSITION', 'DISCONNECT', 'KEEP_ALIVE',
          'LEVEL_CHUNK_WITH_LIGHT' if protocol >= 757 else 'LEVEL_CHUNK',
          'SYSTEM_CHAT' if protocol >= 759 else 'CHAT']
    sb = ['ACCEPT_TELEPORTATION', 'CLIENT_INFORMATION', 'KEEP_ALIVE', 'MOVE_PLAYER_POS_ROT',
          'CHAT_COMMAND' if protocol >= 759 else 'CHAT']
    if protocol >= 764:
        cb.extend(['CHUNK_BATCH_START', 'CHUNK_BATCH_FINISHED'])
        sb.append('CHUNK_BATCH_RECEIVED')
    if protocol >= 769:
        sb.append('PLAYER_LOADED')
    config = ['FINISH_CONFIGURATION', 'KEEP_ALIVE']
    if protocol >= 766:
        config.append('SELECT_KNOWN_PACKS')
    return Profile(release, protocol, enums,
                   select('play', 'Clientbound', cb), select('play', 'Serverbound', sb),
                   select('config', 'Clientbound', config + ['DISCONNECT', 'REGISTRY_DATA']),
                   select('config', 'Serverbound', config + ['CLIENT_INFORMATION']))
