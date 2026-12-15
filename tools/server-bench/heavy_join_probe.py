#!/usr/bin/env python3
"""Heavy-mod real-join probe (offline login -> config -> PLAY -> in-game content checks).

For heavy Fabric roots that complete strict onInitialize (the-graveyard-fabric,
streams-reflowing, prefab, friends-and-foes single-root, decocraft, roadweaver,
roguelikedungeons), this probe:

  1. prepares a single-root ``mods`` directory (same closure/hash logic as
     ``screen_heavy.py``) from ``build/heavy-pack/screened.json`` + jars,
  2. starts the heavy host in *real server* mode (listener + disposable world copy
     + ``--mods``/``--classes``/``--mc-version``), under the optional 1 GiB / 4-core
     Windows Job Object (``limited_host.LimitedHost``),
  3. drives the existing pure-Python protocol-774 Play client
     (``functional_probe.Bot`` subclass) through offline login / configuration /
     PLAY with the real 1.21.11 known-pack selection (``minecraft:core:1.21.11``),
  4. asserts: target root ``[mod] init id=<mod>``; target root not in
     ``[mod] FAILED``; host clean shutdown / no crash markers; Login Success /
     Config Registry Data / Update Tags / Join Game / Sync Position / chunks;
  5. probes mod-registered content: config Registry Data entries (mod namespaces?),
     the PLAY command tree (mod command names?), and in-game
     ``/setblock``/``/give``/``/summon`` plus the mods' own commands, with bogus
     control probes to prove the failure text is the vanilla "unknown" path.

Outputs ``build/heavy-join/<slug>/result.json`` + ``host.log`` + ``wire.json`` and
prints a compact per-slug conclusion.  Runtime stays inside the repo: no native/,
java/, tools/codegen/ or build/fabric-intermediary/ files are modified.

Usage (repo root):
  python -B tools/server-bench/heavy_join_probe.py                       # all targets
  python -B tools/server-bench/heavy_join_probe.py --slug the-graveyard-fabric
  python -B tools/server-bench/heavy_join_probe.py --slug prefab --known-packs none
"""
from __future__ import annotations

import argparse
import hashlib
import json
import os
import re
import shutil
import struct
import subprocess
import sys
import time
import uuid
import zlib
from pathlib import Path

HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[1]
sys.path.insert(0, str(HERE))
import functional_probe as fp  # noqa: E402

PROTOCOL = 774
BOT_NAME = 'HeavyProbe'

# ---------------------------------------------------------------------------
# Target table.  Content ids were extracted from each mod jar:
#   - block/item/entity names from assets/<modid>/lang/en_us.json keys
#     (block.<modid>.* / item.<modid>.* / entity.<modid>.*);
#   - commands from the mods' CommandRegistrationCallback registrations
#     (javap of ChronicleCommand/SpawnHordeCommand, RoguelikeCommand*,
#      MapAccessCommand).
# Each probe uses the full namespaced id (the mods' real registry ids).
# `controls` are bogus analogues used to prove the "unknown" failure text is the
# same vanilla path (so a modded-id failure is attributable to the missing entry).
# ---------------------------------------------------------------------------
TARGETS = {
    'the-graveyard-fabric': {
        'modid': 'graveyard',
        'archive': 'QivVPB8W-graveyard-FABRIC-4.0.0+mc1.21.11.jar',
        'blocks': ['graveyard:altar', 'graveyard:acacia_coffin'],
        'items': ['graveyard:bone_dagger', 'graveyard:ghoul_spawn_egg'],
        'entities': ['graveyard:ghoul', 'graveyard:reaper'],
        'commands': ['chronicle reset', 'horde trigger'],
        'command_tokens': ['chronicle', 'horde'],
        'javadoc': 'blocks=167 items=40 entities=19; commands /chronicle ... /horde trigger',
    },
    'streams-reflowing': {
        'modid': 'streamsreflowing',
        'archive': 'oLS8HdJ1-StreamsReflowing-1.21.11-fabric-2.17.5.jar',
        'blocks': ['streamsreflowing:stream'],
        'items': [],
        'entities': [],
        'commands': ['streams reflow cancel'],
        'command_tokens': ['streams'],
        'javadoc': 'blocks=1 (stream) items=0 entities=0; /streams reflow ... (root literal /streams)',
    },
    'prefab': {
        'modid': 'prefab',
        'archive': 'pTJ1ZloG-prefab-fabric-6.3.0.jar',
        'blocks': ['prefab:block_boundary', 'prefab:block_compressed_stone'],
        'items': ['prefab:item_basic_structure', 'prefab:item_bulldozer'],
        'entities': [],
        'commands': [],
        'command_tokens': [],
        'javadoc': 'blocks=47 items=62 entities=0',
    },
    'friends-and-foes': {
        'modid': 'friendsandfoes',
        'archive': 'POQ2i9zu-friendsandfoes-fabric-5.0.7+mc1.21.11.jar',
        'blocks': ['friendsandfoes:buttercup', 'friendsandfoes:copper_button'],
        'items': ['friendsandfoes:crab_claw', 'friendsandfoes:copper_golem_spawn_egg'],
        'entities': ['friendsandfoes:copper_golem', 'friendsandfoes:penguin'],
        'commands': [],
        'command_tokens': [],
        'javadoc': 'blocks=31 items=50 entities=14',
    },
    'decocraft': {
        'modid': 'decocraft',
        'archive': 'IZJSgKZe-decocraft-3.0.9-1.21.11-fabric.jar',
        'blocks': ['decocraft:000_dpop_razz', 'decocraft:001_dpop_profmobius'],
        'items': ['decocraft:000_dpop_razz', 'decocraft:001_dpop_profmobius'],
        'entities': [],
        'commands': [],
        'command_tokens': [],
        'javadoc': 'blocks=3502 items=3505 entities=0',
    },
    'roadweaver': {
        'modid': 'roadweaver',
        'archive': '6jk8Pote-roadweaver-fabric-2.2.0-1.21.11.jar',
        'blocks': [],
        'items': [],
        'entities': [],
        'commands': ['roadweaver mapaccess info'],
        'command_tokens': ['roadweaver'],
        'javadoc': 'blocks=0 items=0 entities=0; command /roadweaver mapaccess ...',
    },
    'roguelikedungeons': {
        'modid': 'roguelike',
        'archive': 'MFpvbNGE-roguelike-dungeons-fabric-2.1.2+mc1.21.11.jar',
        'blocks': [],
        'items': [],
        'entities': [],
        'commands': ['roguelike config reload'],
        'command_tokens': ['roguelike'],
        'javadoc': 'blocks=0 items=0 entities=0; command /roguelike config reload|dungeon here',
    },
}
DEFAULT_SLUGS = ['the-graveyard-fabric', 'streams-reflowing', 'prefab']
ALL_SLUGS = list(TARGETS)

# Config probe packets / play packets (protocol 774; same ids as native/src/net).
PID_CONFIG_REGISTRY_DATA = 0x07
PID_CONFIG_UPDATE_TAGS = 0x0D
PID_CONFIG_SELECT_KNOWN_PACKS = 0x0E
PID_PLAY_JOIN_GAME = 0x30
PID_PLAY_SYNC_POSITION = 0x46
PID_PLAY_CHUNK_DATA = 0x2C
PID_PLAY_DECLARE_COMMANDS = 0x10
PID_PLAY_ADD_ENTITY = 0x01
PID_PLAY_BLOCK_UPDATE = 0x08
PID_PLAY_DISCONNECT = 0x20

TEXT_PIDS = (0x77, 0x3F, 0x21)
# Identifiers for token scans in config / join / command packets.
ID_RE = re.compile(rb'(?<![a-z0-9_])([a-z][a-z0-9_.-]{1,32}):([a-z0-9_./-]{1,80})')


# ---------------------------------------------------------------------------
# small protocol helpers (same shapes as command_probe.py)
# ---------------------------------------------------------------------------
def read_mcstr(data: bytes, off: int = 0):
    n, off = fp.read_vi(data, off)
    return data[off:off + n].decode('utf8', 'replace'), off + n


def _clean_texts(body: bytes):
    """Parsed text components without fp.nbt_texts' raw-binary printable fallback."""
    raw = fp.nbt_texts(body)
    clean = []
    for t in raw:
        t = t.strip()
        if not t:
            continue
        if any(ord(c) < 0x20 and c not in '\n\t' for c in t):
            continue  # raw fallback dump of the NBT frame
        if t not in clean:
            clean.append(t)
    return clean if clean else [t.strip() for t in raw if t.strip()][:1]


def texts_since(bot, start: int) -> str:
    texts = []
    for p in bot.packets[start:]:
        if p[0] in TEXT_PIDS:
            texts.extend(_clean_texts(p[1]))
    out = []
    for t in texts:
        t = t.strip()
        if t and t not in out:
            out.append(t)
    return ' | '.join(out)


def classify_command(reply: str) -> str:
    low = reply.lower()
    if not reply.strip():
        return 'no_reply'
    if 'unknown command' in low or 'unknown or incomplete command' in low:
        return 'unknown_command'
    if 'do not have permission' in low or 'permission' in low:
        return 'permission_denied'
    if 'incorrect argument' in low or 'expected ' in low or 'invalid' in low:
        return 'registered_syntax_or_arg_error'
    if 'unknown block type' in low or 'unknown item' in low or 'unknown entity' in low:
        return 'unknown_registry_entry'
    return 'responded'


# ---------------------------------------------------------------------------
# HeavyBot: functional_probe.Bot subclass that also records login/config frames
# and parses the real 1.21.11 configuration exchange.
# ---------------------------------------------------------------------------
class HeavyBot(fp.Bot):
    def __init__(self, port: int, index: int, name: str, log: list,
                 known_packs: str = 'core'):
        super().__init__(port, index, name, log)
        self.known_packs = known_packs
        self.wire = []              # [(state, pid, len(body))]
        self.login_pids = []
        self.config_pids = []
        self.play_pids = []
        self.registry_frames = []   # raw 0x07 bodies (config)
        self.tags_frames = []       # raw 0x0D bodies (config)
        self.join_game_body = None
        self.command_tree_body = None
        self.sync_positions = []
        self.server_disconnect = None
        self.cfg_known_packs_reply = None

    # -- packet pump (mirrors fp.Bot.handle_frame with extra capture) --------
    def handle_frame(self, raw: bytes):
        declared = 0
        off = 0
        if self.threshold is not None:
            declared, off = fp.read_vi(raw)
        if declared:
            data = zlib.decompress(raw[off:])
            if len(data) != declared:
                raise ValueError('compressed length')
            payload = data
        else:
            payload = raw[off:] if self.threshold is not None else raw
        pid, poff = fp.read_vi(payload)
        body = payload[poff:]
        self.trace.append((self.state, pid, len(body)))
        self.wire.append((self.state, pid, len(body)))

        if self.state == 'login':
            self.login_pids.append(pid)
            if pid == 3:  # Set Compression
                self.threshold, _ = fp.read_vi(body)
            elif pid == 2:  # Login Success -> Login Acknowledged(0x03)
                self.send(3)
                self.state = 'config'
            elif pid == 0:  # Login Disconnect
                self.error = 'login disconnect: ' + body[:200].decode('utf8', 'replace')
                self.stop_evt.set()
            return

        if self.state == 'config':
            self.config_pids.append(pid)
            if pid == PID_CONFIG_SELECT_KNOWN_PACKS:
                if self.known_packs == 'core':
                    # 1 pack: minecraft:core:1.21.11 (real client behaviour; server
                    # answers ID-only Registry Data).
                    reply = (fp.vi(1) + fp.mcstr('minecraft') + fp.mcstr('core')
                             + fp.mcstr('1.21.11'))
                    self.cfg_known_packs_reply = ['minecraft:core:1.21.11']
                else:
                    reply = fp.vi(0)
                    self.cfg_known_packs_reply = []
                self.send(0x07, reply)
            elif pid == PID_CONFIG_REGISTRY_DATA:
                self.registry_frames.append(body)
            elif pid == PID_CONFIG_UPDATE_TAGS:
                self.tags_frames.append(body)
            elif pid == 3:  # Finish Configuration -> ack, enter PLAY
                self.send(3)
                self.state = 'play'
            elif pid == 4:  # Keep Alive
                self.send(4, body)
            return

        # ---- PLAY -----------------------------------------------------------
        self.play_pids.append(pid)
        rid = fp.read_vi(body)[0] if pid == PID_PLAY_SYNC_POSITION else -1
        self.packets.append((pid, body, rid))
        if pid == PID_PLAY_SYNC_POSITION:
            self.send(0, fp.vi(rid))
            self.pos = struct.unpack('>ddd', body[1:25])
            self.sync_positions.append(self.pos)
            self.ready.set()
        elif pid == 0x2B:  # Keep Alive
            self.send(0x1B, body)
        elif pid == 0x0B:  # Chunk Batch Finished
            self.send(0x0A, struct.pack('>f', 10.0))
        elif pid == PID_PLAY_JOIN_GAME:
            self.entity_id = struct.unpack('>i', body[:4])[0]
            self.join_game_body = body
        elif pid == PID_PLAY_DECLARE_COMMANDS:
            self.command_tree_body = body
        elif pid == PID_PLAY_CHUNK_DATA:
            self.chunks += 1
        elif pid == PID_PLAY_DISCONNECT:
            self.kicked = True
            self.server_disconnect = body[:200].decode('utf8', 'replace')
            self.stop_evt.set()
            try:
                self.sock.close()
            except OSError:
                pass


# ---------------------------------------------------------------------------
# Registry data / command tree / token scanning
# ---------------------------------------------------------------------------
def parse_registry_id_only(body: bytes):
    """Parse a config Registry Data (0x07) frame in the ID-only (core pack) form."""
    info = {'bytes': len(body), 'ok': False, 'registry': None, 'count': 0,
            'entries': [], 'error': None}
    try:
        rid, off = read_mcstr(body, 0)
        info['registry'] = rid
        count, off = fp.read_vi(body, off)
        info['count'] = count
        entries = []
        for _ in range(count):
            name, off = read_mcstr(body, off)
            if off >= len(body):
                raise ValueError('missing has_data byte')
            has_data = body[off]
            off += 1
            if has_data not in (0, 1):
                raise ValueError('bad has_data byte %r' % has_data)
            if has_data:
                raise ValueError('entry carries NBT (full-registry path, not ID-only)')
            entries.append(name)
        if off != len(body):
            raise ValueError('trailing bytes: %d' % (len(body) - off))
        info['entries'] = entries
        info['ok'] = True
    except Exception as exc:  # noqa: BLE001
        info['error'] = repr(exc)
    return info


def token_namespaces(body: bytes):
    """Best-effort namespace tally of ``ns:path`` tokens in a binary payload."""
    counts = {}
    for m in ID_RE.finditer(body):
        ns = m.group(1).decode('ascii', 'ignore')
        if ns in ('minecraft',):
            counts[ns] = counts.get(ns, 0) + 1
            continue
        # Filter binary noise: namespace must look like a mod/registry namespace
        # and the resource path must be mostly alnum/_./- (already enforced by ID_RE).
        if re.fullmatch(r'[a-z][a-z0-9_.-]{1,32}', ns):
            counts[ns] = counts.get(ns, 0) + 1
    return counts


def summarize_registry_data(frames, mod_namespaces):
    registries = []
    namespaces = {}
    non_minecraft = []
    mod_entries = []
    raw_mod_tokens = set()
    total_entries = 0
    all_ok = True
    for body in frames:
        for ns in mod_namespaces:
            if (ns + ':').encode() in body:
                raw_mod_tokens.add(ns)
        r = parse_registry_id_only(body)
        if not r['ok']:
            all_ok = False
        total_entries += r['count']
        for e in r['entries']:
            ns = e.split(':', 1)[0] if ':' in e else ''
            namespaces[ns] = namespaces.get(ns, 0) + 1
            if ns != 'minecraft':
                non_minecraft.append(e)
                if ns in mod_namespaces:
                    mod_entries.append(e)
        registries.append({
            'registry': r['registry'], 'count': r['count'], 'bytes': r['bytes'],
            'id_only_ok': r['ok'], 'error': r['error'],
            'namespaces': sorted({e.split(':', 1)[0] for e in r['entries'] if ':' in e}),
        })
    return {
        'frame_count': len(frames),
        'all_id_only_parsed': all_ok,
        'registry_count': len(registries),
        'total_entries': total_entries,
        'namespaces': dict(sorted(namespaces.items())),
        'non_minecraft_entries': non_minecraft[:100],
        'non_minecraft_entry_count': len(non_minecraft),
        'mod_namespace_entries': mod_entries[:100],
        'mod_namespace_entry_count': len(mod_entries),
        # raw byte scan over every 0x07 body: works for both the ID-only (core)
        # and the full-NBT (--known-packs none) paths.
        'raw_mod_namespace_tokens': sorted(raw_mod_tokens),
        'registries': registries,
    }


# ---------------------------------------------------------------------------
# Fixture / mod prep
# ---------------------------------------------------------------------------
def load_rows(pinned: bool = True):
    base = ROOT / 'build/heavy-pack'
    rows = json.loads((base / ('screened.json' if pinned else 'manifest.json')).read_text(encoding='utf8'))['rows']
    return base, rows


def closure(rows, keys):
    """Same dependency closure as screen_heavy.py (modrinth deps + requires)."""
    by_mod = {m['mod']: k for k, m in rows.items()}
    todo = list(keys)
    seen = set()
    ids = set()
    while todo:
        k = todo.pop()
        if k in seen:
            continue
        if k not in rows or rows[k]['mod'] in ids:
            raise ValueError('bad closure key %r' % (k,))
        seen.add(k)
        ids.add(rows[k]['mod'])
        todo.extend(rows[k]['deps'])
        for dep in rows[k]['depends']:
            required = 'fabric-api' if dep == 'fabric' else dep
            if required in by_mod and by_mod[required] != k:
                todo.append(by_mod[required])
    return sorted(seen)


def prepare_mods(pack_base: Path, rows, slug: str, out: Path):
    """Copy the strict closure jars for `slug` into out/mods (sha512-checked)."""
    root_keys = [k for k, m in rows.items() if m['slug'] == slug]
    if len(root_keys) != 1:
        raise SystemExit('slug not uniquely present in screened rows: ' + slug)
    root_key = root_keys[0]
    keys = closure(rows, [root_key])
    mods = out / 'mods'
    mods.mkdir(parents=True, exist_ok=True)
    wanted = {}
    for k in keys:
        m = rows[k]
        src = pack_base / 'jars' / m['file']
        if not src.is_file():
            raise SystemExit('missing jar: ' + str(src))
        digest = hashlib.sha512(src.read_bytes()).hexdigest()
        if digest != m['sha512']:
            raise SystemExit('sha512 mismatch: ' + str(src))
        wanted[src.name] = (src, digest, m)
    # prune stale entries so the directory matches the closure exactly
    for old in mods.iterdir():
        if old.is_file() and old.name not in wanted:
            old.unlink()
    jars = []
    for name in sorted(wanted):
        src, digest, m = wanted[name]
        dst = mods / name
        if not dst.is_file() or dst.stat().st_size != src.stat().st_size or \
                hashlib.sha512(dst.read_bytes()).hexdigest() != digest:
            shutil.copy2(src, dst)
        jars.append({'file': name, 'mod': m['mod'], 'sha512': digest,
                     'bytes': dst.stat().st_size})
    return mods, keys, jars


def write_deps_cp(out: Path):
    """tools/codegen/deps-cp.txt under the run cwd: repo deps + real server libs (as screen_heavy)."""
    deps = (ROOT / 'tools/codegen/deps-cp.txt').read_text(encoding='utf-8').strip().strip('"')
    lib_root = Path(os.environ.get('ASTRIUM_MC_LIBRARIES', 'J:/MC-chajian/_testserver/libraries'))
    extra = []
    # Same 9 groups as screen_heavy.py (real Fabric/Paper server runtime libs),
    # plus commons-io/commons-codec/commons-lang: the real Paper 1.21.11 server
    # ships them, and mods use them in config/IO paths.  Concretely,
    # roguelike-dungeons' ConfigFile.getFileContents uses
    # org.apache.commons.io.IOUtils when config/roguelike-dungeons.json already
    # exists (second boot in the same cwd) -> ClassNotFoundException without it.
    for group in ('com/mojang/datafixerupper', 'com/mojang/logging', 'com/mojang/authlib',
                  'com/mojang/brigadier', 'io/netty', 'com/google/guava',
                  'com/google/code/gson', 'org/slf4j', 'it/unimi/dsi/fastutil',
                  'commons-io', 'commons-codec', 'commons-lang'):
        extra.extend(sorted(str(p) for p in (lib_root / group).glob('**/*.jar')))
    if extra:
        deps = deps + ';' + ';'.join(extra)
    d = out / 'tools/codegen'
    d.mkdir(parents=True, exist_ok=True)
    (d / 'deps-cp.txt').write_text(deps, encoding='utf-8')
    return len([x for x in deps.split(';') if x.strip()]), len(extra)


def resolve_world(explicit: str | None):
    cands = []
    if explicit:
        cands.append(Path(explicit))
    cands += [
        ROOT / 'fixtures/world-20261209',
        Path('J:/MC-chajian/fixtures/world-20261209'),
        ROOT / 'build/functional-probe-listener/world',
    ]
    for c in cands:
        region = c / 'region'
        if region.is_dir() and list(region.glob('*.mca')):
            return c.resolve()
    raise SystemExit('no readable world fixture with region/*.mca found (tried: %s)'
                     % ', '.join(str(c) for c in cands))


def stage_world(src: Path, world: Path):
    if world.exists():
        shutil.rmtree(world)
    world.mkdir(parents=True, exist_ok=True)
    shutil.copytree(src / 'region', world / 'region')
    for name in ('level.dat', 'data'):
        s = src / name
        if s.is_dir():
            shutil.copytree(s, world / name)
        elif s.exists():
            (world / name).write_bytes(s.read_bytes())


# ---------------------------------------------------------------------------
# Process handle: LimitedHost (1 GiB / 4 cores Job Object) or plain Popen
# ---------------------------------------------------------------------------
class HostProc:
    def __init__(self, cmd, cwd: Path, env: dict, log_path: Path,
                 limit: bool, memory: int = 1024, cores: int = 4):
        self.log_path = log_path
        self.limited = None
        self.plain = None
        self._logf = log_path.open('wb')
        if limit:
            try:
                from limited_host import LimitedHost
                self.limited = LimitedHost(cmd, cwd=str(cwd), env=env,
                                           stdout=self._logf, stderr=subprocess.STDOUT,
                                           memory=memory, cores=cores)
            except Exception as exc:  # noqa: BLE001 - fall back, recorded
                print('[heavy-join] LimitedHost unavailable (%r); using plain Popen' % (exc,),
                      flush=True)
                self.limited = None
        if self.limited is None:
            self.plain = subprocess.Popen(cmd, cwd=str(cwd), env=env,
                                          stdout=self._logf, stderr=subprocess.STDOUT)

    def poll(self):
        if self.limited is not None:
            return self.limited.poll()
        return self.plain.poll()

    def kill(self):
        if self.limited is not None:
            self.limited.kill()
        else:
            self.plain.kill()

    def wait_exit(self, timeout: float):
        """Return exit code or None if still running after timeout."""
        end = time.monotonic() + timeout
        while time.monotonic() < end:
            rc = self.poll()
            if rc is not None:
                return rc
            time.sleep(0.1)
        return None

    def finish(self, kill: bool, wait_timeout: float = 8.0):
        rc = self.poll()
        killed = False
        if rc is None and kill:
            self.kill()
            killed = True
            rc = self.wait_exit(wait_timeout)
        elif rc is None:
            rc = self.wait_exit(wait_timeout)
        peak = None
        if self.limited is not None:
            # LimitedHost sets .peak and closes its Job/handle only in __exit__.
            try:
                self.limited.__exit__(None, None, None)
                if self.limited.returncode is not None:
                    rc = self.limited.returncode
                peak = int(self.limited.peak)
            except Exception:  # noqa: BLE001
                peak = None
        self._logf.close()
        return rc, killed, peak


# ---------------------------------------------------------------------------
# Host log parsing
# ---------------------------------------------------------------------------
SUMMARY_RE = re.compile(
    r'\[mod\] summary discovered=(\d+) skipped=(\d+) loaded=(\d+) initialized=(\d+) '
    r'failed=(\d+) jar-errors=(\d+) mixin-targets=(\d+)')
INIT_RE = re.compile(r'\[mod\] init id=(\S+) entry=(\S*) method=(\S*)')
FAILED_RE = re.compile(r'\[mod\] FAILED id=(\S+) reason=(.*)$')
FABRIC_SURFACE_RE = re.compile(r'\[mod\] fabric-api surface=([^\r\n]+)')
CRASH_MARKERS = [
    'FATAL ERROR', 'Access violation', 'Unhandled exception', 'terminate called',
    'Assertion failed', 'EXCEPTION_ACCESS_VIOLATION', 'hs_err_pid', 'SIGSEGV',
]
# fabric-api / loader-internal modules that currently fail in single-root packs;
# they are part of the closure but are NOT the target root mod.
FABRIC_PREFIXES = ('fabric-', 'fabric_', 'fabricloader')


def parse_host_log(text: str, target_modid: str, modids_in_closure):
    summary = None
    m = SUMMARY_RE.search(text)
    if m:
        keys = ['discovered', 'skipped', 'loaded', 'initialized', 'failed',
                'jar_errors', 'mixin_targets']
        summary = {'line': m.group(0),
                   **{k: int(v) for k, v in zip(keys, m.groups())}}
    inits = {}
    init_lines = []
    for mm in INIT_RE.finditer(text):
        inits.setdefault(mm.group(1), []).append(mm.group(0))
        init_lines.append(mm.group(0))
    failed = []
    for line in text.splitlines():
        if not line.startswith('[mod] FAILED id='):
            continue
        mm = FAILED_RE.match(line)
        if not mm:
            continue
        failed.append({'id': mm.group(1),
                       'reason': mm.group(2)[:400]})
    # full-pack style failure lines are single-line; keep only those that parse.
    root_failed = [f for f in failed if f['id'] == target_modid]
    root_init_lines = inits.get(target_modid, [])
    fabric_failed = [f for f in failed
                     if f['id'].startswith(FABRIC_PREFIXES)
                     and f['id'] not in modids_in_closure]
    other_failed = [f for f in failed
                    if f['id'] != target_modid
                    and f not in fabric_failed]
    crash_markers = [mk for mk in CRASH_MARKERS if mk in text]
    # [mod] ERROR lines (e.g. the known Windows nested-jar-cache cleanup lock error
    # at shutdown: "清理嵌套 jar 缓存失败 ... 另一个程序正在使用此文件").  Recorded
    # separately from FAILED: they do not fail mod init and do not change exit code.
    mod_error_lines = [ln[:300] for ln in text.splitlines() if ln.startswith('[mod] ERROR')]
    return {
        'mod_error_lines': mod_error_lines,
        'summary': summary,
        'root_init_lines': root_init_lines,
        'root_initialized': bool(root_init_lines) and not root_failed,
        'root_failed': root_failed,
        'failed_all': failed,
        'failed_root': root_failed,
        'failed_fabric_api_modules': fabric_failed,
        'failed_other': other_failed,
        'init_ids': sorted(inits),
        'fabric_api_surface': (FABRIC_SURFACE_RE.search(text).group(1)
                               if FABRIC_SURFACE_RE.search(text) else None),
        'crash_markers': crash_markers,
        'has_g1_ok': 'G1-OK' in text,
        'has_mod_shutdown': '[mod] shutdown' in text,
    }


def _mtime(path: Path):
    try:
        return time.strftime('%Y-%m-%d %H:%M:%S', time.localtime(path.stat().st_mtime))
    except OSError:
        return None


def read_log(path: Path) -> str:
    try:
        return path.read_text(encoding='utf8', errors='replace')
    except OSError:
        return ''


# ---------------------------------------------------------------------------
# Client / command helpers
# ---------------------------------------------------------------------------
def wait_text(bot, start: int, text: str | None = None, timeout: float = 4.0,
              settle: float = 0.22):
    """Wait for command reply text; with text=None wait for any text then settle."""
    t0 = time.monotonic()
    end = t0 + timeout
    last_change = t0
    prev = ''
    joined = ''
    while time.monotonic() < end:
        joined = texts_since(bot, start)
        if text is not None:
            if text in joined:
                time.sleep(0.1)
                return texts_since(bot, start)
        else:
            if joined and joined != prev:
                prev = joined
                last_change = time.monotonic()
            elif joined and time.monotonic() - last_change >= settle:
                return joined
        time.sleep(0.04)
    return joined


def parse_add_entity(body: bytes):
    """Add Entity (0x01): entity id VarInt, UUID 16 bytes, type VarInt, x/y/z doubles."""
    try:
        eid, off = fp.read_vi(body, 0)
        off += 16
        etype, off = fp.read_vi(body, off)
        x, y, z = struct.unpack('>ddd', body[off:off + 24])
        return {'id': eid, 'type': etype, 'x': round(x, 2), 'y': round(y, 2),
                'z': round(z, 2)}
    except Exception:  # noqa: BLE001
        return None


def run_cmd(bot, cmd: str, text: str | None = None, timeout: float = 4.0):
    start = len(bot.packets)
    t0 = time.monotonic()
    bot.command(cmd)
    reply = wait_text(bot, start, text=text, timeout=timeout)
    newpkts = bot.packets[start:]
    return {
        'cmd': cmd,
        'reply': reply[:1200],
        'reply_texts': [t for t in reply.split(' | ') if t][:10],
        'elapsed_ms': round((time.monotonic() - t0) * 1000, 1),
        'pids_after': [p[0] for p in newpkts][:40],
        'block_updates': [
            list(fp.unpack_block_pos(struct.unpack('>q', p[1][:8])[0])) +
            [fp.read_vi(p[1], 8)[0]] for p in newpkts if p[0] == PID_PLAY_BLOCK_UPDATE
        ][:10],
        'add_entities': [a for a in (parse_add_entity(p[1]) for p in newpkts
                                     if p[0] == PID_PLAY_ADD_ENTITY) if a][:10],
    }


def wait_summon_add_entity(bot, start: int, network_id, timeout: float = 1.5):
    """Wait for the Add Entity (0x01) that matches the /summon reply's network id."""
    end = time.monotonic() + timeout
    while time.monotonic() < end:
        for p in bot.packets[start:]:
            if p[0] != PID_PLAY_ADD_ENTITY:
                continue
            ae = parse_add_entity(p[1])
            if ae and (network_id is None or ae['id'] == network_id):
                return ae
        time.sleep(0.05)
    return None


def parse_join_game(body: bytes):
    """Best-effort Join Game header (entity id + hardcore/dimension count etc.);
    the full 1.21.11 Join Game payload is validated by the real client, here we
    record the fields the probe client needs plus a mod-token scan."""
    out = {'bytes': len(body), 'entity_id': struct.unpack('>i', body[:4])[0] if len(body) >= 4 else None}
    return out


# ---------------------------------------------------------------------------
# One slug
# ---------------------------------------------------------------------------
def run_slug(slug: str, args) -> dict:
    t_start = time.monotonic()
    tgt = TARGETS[slug]
    modid = tgt['modid']
    out_name = getattr(args, 'out_name', None) or slug
    out = (ROOT / 'build/heavy-join' / out_name).resolve()
    out.mkdir(parents=True, exist_ok=True)
    host_log = out / 'host.log'
    for stale in ('host.log', 'wire.json', 'result.json'):
        try:
            (out / stale).unlink()
        except FileNotFoundError:
            pass

    print('\n===== [heavy-join] %s (modid=%s) =====' % (slug, modid), flush=True)
    if getattr(args, 'clean_config', False) and (out / 'config').is_dir():
        shutil.rmtree(out / 'config')
    config_pre = sorted(p.name for p in (out / 'config').glob('*')) if (out / 'config').is_dir() else []
    base, rows = load_rows(pinned=not args.manifest)
    root_key = [k for k, m in rows.items() if m['slug'] == slug][0]
    keys = closure(rows, [root_key])
    if args.mods_dir:
        mods = Path(args.mods_dir).resolve()
        if not mods.is_dir():
            raise SystemExit('--mods-dir not a directory: ' + str(mods))
        jars = [{'file': p.name, 'bytes': p.stat().st_size}
                for p in sorted(mods.glob('*.jar'))]
    else:
        mods, keys, jars = prepare_mods(base, rows, slug, out)
    modids_in_closure = {rows[k]['mod'] for k in keys}
    dep_count, extra_count = write_deps_cp(out)
    world_src = resolve_world(args.world_dir)
    world = out / 'world'
    stage_world(world_src, world)
    print('[heavy-join] mods=%d jars closure=%s deps_cp=%d(+%d) world_src=%s'
          % (len(jars), sorted(rows[k]['mod'] for k in keys), dep_count, extra_count,
             world_src), flush=True)

    port = fp.free_port()
    ops = [{'uuid': str(uuid.UUID(bytes=fp.offline_uuid(BOT_NAME))), 'name': BOT_NAME,
            'level': 4, 'bypassesPlayerLimit': False}]
    ops_path = out / 'ops.json'
    ops_path.write_text(json.dumps(ops), encoding='utf8')
    for stale in ('banned-players.json', 'banned-ips.json', 'whitelist.json'):
        try:
            (out / stale).unlink()
        except FileNotFoundError:
            pass

    shadow = Path(args.shadow).resolve()
    inter = Path(args.intermediary_shadow or args.shadow).resolve()
    named = Path(args.named_shadow).resolve()
    host = Path(args.host).resolve()
    classes = str(ROOT / 'java/rt/build/classes') + ';' + str(ROOT / 'java/demo/build/classes')
    if not host.is_file():
        raise SystemExit('host not found: ' + str(host))
    if not shadow.is_dir():
        raise SystemExit('shadow tree not found: ' + str(shadow))

    # Same environment shape as screen_heavy.py: only OS basics + explicit
    # mod/shadow variables; TEMP/APPDATA redirected into the run dir so mods'
    # config/cache writes never escape build/heavy-join/<slug>.
    env = {k: v for k, v in os.environ.items()
           if k.upper() in ('SYSTEMROOT', 'PATH', 'JAVA_HOME', 'WINDIR', 'COMSPEC',
                            'PATHEXT', 'NUMBER_OF_PROCESSORS', 'PROCESSOR_ARCHITECTURE')}
    env.update(ASTRIUM_LITE='1',
               MCCHAJIAN_SHADOW_CLASSES=str(shadow),
               MCCHAJIAN_SHADOW_DIR_INTERMEDIARY=str(inter),
               MCCHAJIAN_SHADOW_DIR=str(named),
               MCCHAJIAN_OPS_JSON=str(ops_path),
               TEMP=str(out), TMP=str(out), USERPROFILE=str(out),
               APPDATA=str(out), LOCALAPPDATA=str(out))
    cmd = [str(host), '40', '--fast', '--no-probe',
           '--net-port', str(port), '--bind-ip', '127.0.0.1',
           '--store-attach', str(world / 'region'), '--store-area', '4',
           '--hold-seconds', str(args.hold_seconds),
           '--classes', classes, '--max-players', '8', '--motd', 'HeavyJoin',
           '--world-time', '6000',
           '--mods', str(mods), '--mc-version', '1.21.11']
    print('[heavy-join] host=%s port=%d hold=%ds limit=%s'
          % (host.name, port, args.hold_seconds, 'off' if args.no_limit else '1024MiB/4cores'),
          flush=True)
    hp = HostProc(cmd, out, env, host_log, limit=not args.no_limit)

    result = {
        'slug': slug,
        'out_name': out_name,
        'modid': modid,
        'target': tgt,
        'started_at': time.strftime('%Y-%m-%d %H:%M:%S'),
        'host': {'path': str(host), 'port': port, 'cmd': cmd,
                 'limited': 'off' if args.no_limit else '1024MiB/4cores',
                 'shadow': str(shadow), 'named_shadow': str(named),
                 'classes': classes, 'world_src': str(world_src), 'os_env': env,
                 # Snapshot metadata: the shared worktree is rebuilt concurrently by
                 # other tasks, so every result records the artifact mtimes it ran on.
                 'snapshot': {
                     'host_mtime': _mtime(host),
                     'shadow_mtime': _mtime(shadow),
                     'java_classes_mtime': _mtime(ROOT / 'java/rt/build/classes'),
                 }},
        'mods': {'dir': str(mods), 'jars': jars,
                 'closure_mods': sorted(rows[k]['mod'] for k in keys),
                 'closure_keys': keys,
                 # files already present in <cwd>/config before this boot: a
                 # non-empty list means the run exercises the mods' "existing
                 # config" read path (e.g. roguelike-dungeons -> commons-io).
                 'config_pre_existing': config_pre},
        'checks': {},
        'evidence': {},
        'failed_checks': [],
    }

    def check(name: str, ok: bool, detail=''):
        ok = bool(ok)
        result['checks'][name] = ok
        if not ok:
            result['failed_checks'].append(name)
        print(('PASS ' if ok else 'FAIL ') + name + ('' if ok else ' :: ' + str(detail)[:220]),
              flush=True)
        return ok

    bot = None
    startup = {'t0': t_start, 'listener_up_s': None, 'mod_summary_s': None,
               'login_attempts': 0, 'joined_s': None, 'first_sync_s': None,
               'first_chunk_s': None}
    status = None
    try:
        # ---- 1. wait for listener + mod init ----
        st_deadline = time.monotonic() + args.startup_timeout
        # status query works as soon as the listener is bound (before login_ready).
        while time.monotonic() < st_deadline:
            try:
                status = fp.status_query(port)
                break
            except OSError:
                pass
            if hp.poll() is not None:
                break
            time.sleep(0.1)
        if status is not None:
            startup['listener_up_s'] = round(time.monotonic() - t_start, 2)
            check('server.listener_up', True)
            check('server.status_protocol_774',
                  status.get('version', {}).get('protocol') == PROTOCOL,
                  status.get('version'))
        else:
            check('server.listener_up', False,
                  'no listener/status within %ss; host_rc=%r' % (args.startup_timeout, hp.poll()))
            raise RuntimeError('host listener did not start')

        # wait until the mod summary is printed (host still finishing bootstrap)
        while time.monotonic() < st_deadline:
            text = read_log(host_log)
            if SUMMARY_RE.search(text):
                startup['mod_summary_s'] = round(time.monotonic() - t_start, 2)
                break
            if hp.poll() is not None:
                break
            time.sleep(0.2)
        text = read_log(host_log)
        if SUMMARY_RE.search(text):
            check('server.mod_summary_printed', True)
        else:
            check('server.mod_summary_printed', False, 'no [mod] summary line')
            # not fatal by itself: the join attempt below is still informative.

        # ---- 2. offline login -> config -> PLAY (retry while "server starting") ----
        known_packs = args.known_packs
        deadline = time.monotonic() + args.startup_timeout
        last_err = None
        attempts = 0
        while time.monotonic() < deadline:
            if hp.poll() is not None:
                last_err = 'host exited rc=%r before join' % (hp.poll(),)
                break
            attempts += 1
            startup['login_attempts'] = attempts
            cand = HeavyBot(port, 1, BOT_NAME, result, known_packs=known_packs)
            cand.name = BOT_NAME
            cand.start()
            attempt_end = time.monotonic() + args.login_timeout
            while time.monotonic() < attempt_end:
                if cand.ready.is_set() or cand.error is not None or not cand.is_alive():
                    break
                time.sleep(0.05)
            ok = (cand.error is None and cand.state == 'play'
                  and cand.entity_id is not None)
            if ok:
                bot = cand
                startup['joined_s'] = round(time.monotonic() - t_start, 2)
                break
            last_err = cand.error or ('state=%s ready=%s' % (cand.state, cand.ready.is_set()))
            try:
                cand.close()
            except Exception:  # noqa: BLE001
                pass
            if '正在启动' in str(last_err) or 'server starting' in str(last_err):
                time.sleep(0.5)
                continue
            # Other transient login errors (listener reset during bootstrap) also retry.
            time.sleep(0.6)

        if bot is None:
            check('client.reached_play', False, last_err)
            raise RuntimeError('client did not reach PLAY: %s' % last_err)

        check('client.reached_play', True)
        check('client.login_success', 2 in bot.login_pids, 'login_pids=%s' % bot.login_pids)
        result['evidence']['login'] = {
            'login_pids': ['0x%02X' % p for p in bot.login_pids],
            'config_pids': ['0x%02X' % p for p in bot.config_pids],
            'play_pids_head': ['0x%02X' % p for p in bot.play_pids[:40]],
            'known_packs_reply': bot.cfg_known_packs_reply,
            'server_disconnect': bot.server_disconnect,
        }
        check('client.config_registry_data_received', len(bot.registry_frames) > 0,
              'frames=%d' % len(bot.registry_frames))
        check('client.config_update_tags_received', len(bot.tags_frames) > 0,
              'frames=%d' % len(bot.tags_frames))
        check('client.join_game_received', bot.join_game_body is not None)
        check('client.sync_position_received', len(bot.sync_positions) > 0)
        first_sync_t = time.monotonic()
        # wait for initial chunks
        chunk_deadline = time.monotonic() + args.chunk_timeout
        while time.monotonic() < chunk_deadline:
            if bot.chunks >= args.min_chunks:
                break
            time.sleep(0.1)
        startup['first_chunk_s'] = round(time.monotonic() - t_start, 2)
        result['evidence']['client_flow'] = {
            'login_pids': ['0x%02X' % p for p in bot.login_pids],
            'config_pids': ['0x%02X' % p for p in bot.config_pids],
            'play_pids_head': ['0x%02X' % p for p in bot.play_pids[:40]],
            'known_packs_reply': bot.cfg_known_packs_reply,
            'join_game_bytes': len(bot.join_game_body or b''),
            'entity_id': bot.entity_id,
            'sync_positions': [list(p) for p in bot.sync_positions],
            'chunks_received': bot.chunks,
            'server_disconnect': bot.server_disconnect,
        }
        check('client.chunks_received', bot.chunks >= args.min_chunks,
              'chunks=%d (want >=%d)' % (bot.chunks, args.min_chunks))
        check('client.teleport_confirmed', bot.pos is not None and bot.sync_positions,
              bot.sync_positions[:1])
        time.sleep(0.6)  # let the initial packet burst settle

        # ---- 3. content visibility: wire-level (config registries / command tree) ----
        all_mod_ns = {TARGETS[s]['modid'] for s in ALL_SLUGS}
        reg = summarize_registry_data(bot.registry_frames, all_mod_ns)
        result['evidence']['registry_data'] = reg
        tags_ns = {}
        tags_mod_tokens = []
        for body in bot.tags_frames:
            for ns, c in token_namespaces(body).items():
                tags_ns[ns] = tags_ns.get(ns, 0) + c
            for ns in all_mod_ns:
                if (ns + ':').encode() in body and ns not in tags_mod_tokens:
                    tags_mod_tokens.append(ns)
        # sanity: vanilla namespace must be present in tags (proves scan works)
        tags_sanity = tags_ns.get('minecraft', 0)
        result['evidence']['update_tags'] = {
            'frame_count': len(bot.tags_frames),
            'bytes': sum(len(b) for b in bot.tags_frames),
            'namespace_counts': dict(sorted(tags_ns.items(), key=lambda kv: -kv[1])[:25]),
            'minecraft_tokens': tags_sanity,
            'mod_namespace_tokens': tags_mod_tokens,
        }
        # ID-only parsing applies to the core known-pack path (the real client);
        # --known-packs none sends full-NBT entries (N/A here; raw token scan below).
        check('config.registry_data_all_id_only_parsed',
              reg['all_id_only_parsed'] if known_packs == 'core' else True,
              'frames=%d path=%s' % (reg['frame_count'], known_packs))
        # 1.21.11 config Registry Data only carries the 23 *dynamic* registries
        # (biome/chat_type/trim_*/dimension_type/damage_type/...); block/item/
        # entity_type are static and come from the client core pack.  The C++
        # table yields 23 registries / 371 entries.
        check('config.registry_data_has_vanilla_entries',
              reg['registry_count'] >= 20 and reg['total_entries'] >= 300,
              'registries=%d total_entries=%d' % (reg['registry_count'],
                                                  reg['total_entries']))
        check('content.registry_data_has_mod_namespace_entries',
              reg['mod_namespace_entry_count'] > 0 or bool(reg['raw_mod_namespace_tokens']),
              'non_minecraft=%d mod_entries=%d raw_mod_tokens=%s' % (
                  reg['non_minecraft_entry_count'], reg['mod_namespace_entry_count'],
                  reg['raw_mod_namespace_tokens']))
        check('content.update_tags_has_mod_namespace', bool(tags_mod_tokens),
              'mod_tokens=%s minecraft_tokens=%d' % (tags_mod_tokens, tags_sanity))

        # command tree packet (0x10): vanilla roots present, mod command tokens?
        tree = bot.command_tree_body
        expected_cmd_tokens = tgt.get('command_tokens', [])
        tree_info = {'present': tree is not None,
                     'bytes': len(tree) if tree is not None else 0,
                     'vanilla_controls': {},
                     'mod_tokens': {},
                     'expected_mod_tokens': expected_cmd_tokens,
                     'expected_mod_token_visible': False}
        if tree is not None:
            for ctrl in ('gamemode', 'give', 'setblock', 'help', 'stop'):
                tree_info['vanilla_controls'][ctrl] = ctrl.encode() in tree
            for cmd in sorted(set(expected_cmd_tokens) |
                              {'chronicle', 'horde', 'roguelike', 'roadweaver', 'streams'}):
                tree_info['mod_tokens'][cmd] = cmd.encode() in tree
            tree_info['expected_mod_token_visible'] = any(
                tree_info['mod_tokens'].get(t, False) for t in expected_cmd_tokens)
        result['evidence']['command_tree'] = tree_info
        check('client.command_tree_received', tree_info['present'])
        check('client.command_tree_has_vanilla_commands',
              all(tree_info['vanilla_controls'].values()),
              tree_info['vanilla_controls'])
        # N/A (pass) for mods known not to register any command: only the target's
        # own expected command tokens count, not other mods' names.
        check('content.command_tree_has_mod_commands',
              tree_info['expected_mod_token_visible'] if expected_cmd_tokens else True,
              tree_info['mod_tokens'])

        # join game body scan for mod tokens + registration
        jg = bot.join_game_body or b''
        join_info = parse_join_game(jg) if jg else {}
        join_info['mod_tokens'] = sorted({ns for ns in all_mod_ns
                                          if (ns + ':').encode() in jg})
        result['evidence']['join_game'] = join_info

        # ---- 4. in-game content probes (commands) ----
        baseline = {}
        # 4a. bogus controls first (prove the error text is the vanilla unknown path)
        controls = {
            'unknown_command': run_cmd(bot, 'definitely-not-a-command'),
            'unknown_block': run_cmd(bot, '/setblock 11 100 11 bogus_control:block'),
            'unknown_item': run_cmd(bot, '/give %s bogus_control:item' % BOT_NAME),
            'unknown_entity': run_cmd(bot, '/summon bogus_control:entity 18 100 16'),
        }
        # 4b. vanilla sanity: the same command paths work for vanilla content
        baseline['setblock_vanilla'] = run_cmd(bot, '/setblock 10 100 10 stone',
                                               'Changed the block at 10, 100, 10')
        baseline['give_vanilla'] = run_cmd(bot, '/give %s stone 1' % BOT_NAME,
                                           'Gave 1 stone to')
        st_sum = len(bot.packets)
        baseline['summon_vanilla'] = run_cmd(bot, '/summon zombie 20 100 16',
                                             'Summoned new')
        m_id = re.search(r'network entity id (\d+)', baseline['summon_vanilla']['reply'])
        baseline['summon_vanilla']['network_id'] = int(m_id.group(1)) if m_id else None
        baseline['summon_vanilla']['add_entity_matched'] = wait_summon_add_entity(
            bot, st_sum, baseline['summon_vanilla']['network_id'])
        baseline['help'] = run_cmd(bot, '/help')
        baseline['unknown_command_control'] = controls['unknown_command']
        check('game.setblock_vanilla_works',
              'Changed the block at 10, 100, 10' in baseline['setblock_vanilla']['reply'],
              baseline['setblock_vanilla']['reply'])
        check('game.setblock_vanilla_block_update_0x08',
              any(bu[:3] == [10, 100, 10] for bu in baseline['setblock_vanilla']['block_updates']),
              baseline['setblock_vanilla']['block_updates'])
        check('game.give_vanilla_works',
              'Gave 1 stone to' in baseline['give_vanilla']['reply'],
              baseline['give_vanilla']['reply'])
        check('game.summon_vanilla_works',
              'Summoned new' in baseline['summon_vanilla']['reply'],
              baseline['summon_vanilla']['reply'][:160])
        check('game.summon_vanilla_add_entity_0x01',
              baseline['summon_vanilla']['add_entity_matched'] is not None,
              baseline['summon_vanilla']['add_entity_matched'])
        result['evidence']['baseline'] = baseline
        # bogus-control texts define the expected "unknown" wording
        control_texts = {k: v['reply'] for k, v in controls.items()}
        result['evidence']['controls'] = control_texts

        # 4c. mod blocks: /setblock <modid>:<name>
        mod_blocks = []
        for i, bid in enumerate(tgt['blocks']):
            r = run_cmd(bot, '/setblock %d 100 11 %s' % (12 + i, bid))
            r['id'] = bid
            r['changed'] = ('Changed the block at' in r['reply'])
            r['unknown'] = ('Unknown block type' in r['reply'])
            r['block_update_at_pos'] = any(
                bu[0] == 12 + i and bu[1] == 100 and bu[2] == 11
                for bu in r['block_updates'])
            r['classification'] = ('changed' if r['changed']
                                   else ('unknown_block' if r['unknown'] else classify_command(r['reply'])))
            mod_blocks.append(r)
        # 4d. mod items: /give <bot> <modid>:<name>
        mod_items = []
        for iid in tgt['items']:
            r = run_cmd(bot, '/give %s %s' % (BOT_NAME, iid))
            r['id'] = iid
            r['gave'] = ('Gave ' in r['reply'] and 'Unknown item' not in r['reply'])
            r['unknown'] = ('Unknown item' in r['reply'])
            r['classification'] = ('gave' if r['gave']
                                   else ('unknown_item' if r['unknown'] else classify_command(r['reply'])))
            mod_items.append(r)
        # 4e. mod entities: /summon <modid>:<name>
        # Success is judged ONLY from the server reply ("Summoned new ..."), never
        # from a stray Add Entity (0x01) in the window: an earlier vanilla /summon
        # zombie or a world-entity spawn can arrive late and would be misattributed.
        mod_entities = []
        for ent in tgt['entities']:
            st_ent = len(bot.packets)
            r = run_cmd(bot, '/summon %s 22 100 18' % ent)
            r['id'] = ent
            r['summoned'] = ('Summoned new' in r['reply'])
            r['unknown'] = ('Unknown entity type' in r['reply'])
            r['network_id'] = None
            r['add_entity_matched'] = None
            if r['summoned']:
                mm = re.search(r'network entity id (\d+)', r['reply'])
                r['network_id'] = int(mm.group(1)) if mm else None
                r['add_entity_matched'] = wait_summon_add_entity(bot, st_ent,
                                                                 r['network_id'])
            r['classification'] = ('summoned' if r['summoned']
                                   else ('unknown_entity' if r['unknown'] else classify_command(r['reply'])))
            mod_entities.append(r)
        # 4f. mod commands
        mod_commands = []
        for cmd in tgt['commands']:
            r = run_cmd(bot, '/' + cmd)
            r['classification'] = classify_command(r['reply'])
            mod_commands.append(r)

        content = {
            'mod_blocks': mod_blocks,
            'mod_items': mod_items,
            'mod_entities': mod_entities,
            'mod_commands': mod_commands,
        }
        result['evidence']['content'] = content

        visible_blocks = sum(1 for b in mod_blocks if b['changed'])
        visible_items = sum(1 for it in mod_items if it['gave'])
        visible_entities = sum(1 for e in mod_entities if e['summoned'])
        visible_commands = sum(1 for c in mod_commands if c['classification'] not in
                               ('unknown_command', 'no_reply'))
        result['evidence']['content_summary'] = {
            'blocks_total': len(mod_blocks), 'blocks_visible': visible_blocks,
            'items_total': len(mod_items), 'items_visible': visible_items,
            'entities_total': len(mod_entities), 'entities_visible': visible_entities,
            'commands_total': len(mod_commands), 'commands_registered': visible_commands,
            'applicable': {'blocks': bool(mod_blocks), 'items': bool(mod_items),
                           'entities': bool(mod_entities),
                           'commands': bool(mod_commands),
                           'command_tree': bool(expected_cmd_tokens)},
            'registry_data_mod_entries': reg['mod_namespace_entry_count'],
            'update_tags_mod_namespaces': tags_mod_tokens,
            'command_tree_mod_tokens': tree_info['mod_tokens'],
        }
        # N/A probes (mod registers no such content kind) pass instead of failing.
        check('content.mod_blocks_visible',
              visible_blocks > 0 if mod_blocks else True,
              '%d/%d' % (visible_blocks, len(mod_blocks)))
        check('content.mod_items_visible',
              visible_items > 0 if mod_items else True,
              '%d/%d' % (visible_items, len(mod_items)))
        check('content.mod_entities_visible',
              visible_entities > 0 if mod_entities else True,
              '%d/%d' % (visible_entities, len(mod_entities)))
        check('content.mod_commands_registered',
              visible_commands > 0 if mod_commands else True,
              '%d/%d' % (visible_commands, len(mod_commands)))

        # ---- 5. clean shutdown via /stop (OP), fall back to job kill ----
        stop_reply = None
        if bot is not None and bot.state == 'play' and not bot.kicked:
            try:
                stop_reply = run_cmd(bot, '/stop', 'Stopping the server', timeout=3.0)['reply']
            except Exception as exc:  # noqa: BLE001
                stop_reply = 'stop command failed: %r' % (exc,)
        result['evidence']['stop_reply'] = stop_reply
        rc = hp.wait_exit(args.shutdown_timeout)
        killed = False
        if rc is None:
            rc = hp.poll()
        if rc is None:
            hp.kill()
            killed = True
            rc = hp.wait_exit(8.0)
        result['host']['exit_code'] = rc
        result['host']['killed_by_probe'] = killed
    except Exception as exc:  # noqa: BLE001
        result['error'] = repr(exc)
        print('[heavy-join] ERROR: %r' % (exc,), flush=True)
        rc = hp.wait_exit(2.0)
        killed = False
        if rc is None:
            hp.kill()
            killed = True
            rc = hp.wait_exit(8.0)
        result['host']['exit_code'] = rc
        result['host']['killed_by_probe'] = killed
    finally:
        if bot is not None:
            try:
                bot.close()
            except Exception:  # noqa: BLE001
                pass
        # If anything above left the process running (e.g. exception before hp.finish),
        # make sure it is dead: this is a one-shot run.
        fin_rc, fin_killed, peak = hp.finish(kill=hp.poll() is None
                                             if 'exit_code' not in result['host']
                                             else False)
        result['host']['exit_code'] = result['host'].get('exit_code', fin_rc)
        result['host']['peak_mib'] = (peak // 1048576) if peak else None
        if fin_killed:
            result['host']['killed_by_probe'] = True

    # ---- 6. host log analysis ----
    text = read_log(host_log)
    log = parse_host_log(text, modid, modids_in_closure)
    result['evidence']['host_log'] = log
    result['mod_summary'] = log['summary']
    result['root'] = {
        'modid': modid,
        'init_lines': log['root_init_lines'],
        'initialized': log['root_initialized'],
        'failed': log['root_failed'],
    }
    check('mod.root_initialized', log['root_initialized'],
          'init_lines=%s failed=%s' % (log['root_init_lines'][:1],
                                       [f['id'] for f in log['root_failed']]))
    check('mod.root_not_failed', not log['root_failed'],
          [f['reason'][:160] for f in log['root_failed']])
    check('host.no_crash_markers', not log['crash_markers'], log['crash_markers'])
    exit_code = result['host'].get('exit_code')
    killed_by_probe = result['host'].get('killed_by_probe', False)
    clean_exit = (exit_code == 0 and not killed_by_probe)
    check('host.clean_exit', clean_exit,
          'exit_code=%r killed=%r g1_ok=%r' % (exit_code, killed_by_probe, log['has_g1_ok']))
    check('host.g1_ok_or_mod_shutdown', log['has_g1_ok'] or log['has_mod_shutdown'],
          'g1_ok=%r mod_shutdown=%r' % (log['has_g1_ok'], log['has_mod_shutdown']))

    # ---- 7. verdict ----
    join_ok = all(result['checks'].get(k, False) for k in (
        'client.reached_play', 'client.login_success',
        'client.config_registry_data_received', 'client.join_game_received',
        'client.sync_position_received', 'client.chunks_received',
        'config.registry_data_has_vanilla_entries'))
    content_visible = any([
        reg['mod_namespace_entry_count'] > 0,
        bool(reg['raw_mod_namespace_tokens']),
        bool(tags_mod_tokens),
        tree_info['expected_mod_token_visible'],
        visible_blocks > 0 if mod_blocks else False,
        visible_items > 0 if mod_items else False,
        visible_entities > 0 if mod_entities else False,
        visible_commands > 0 if mod_commands else False,
    ])
    root_ok = log['root_initialized']
    content_reason = []
    if not root_ok:
        content_reason.append('目标根未完成 init')
    if reg['mod_namespace_entry_count'] == 0 and not reg['raw_mod_namespace_tokens']:
        content_reason.append('Config Registry Data(0x07) 无 mod 命名空间条目（仅 C++ 生成表）')
    if expected_cmd_tokens and not tree_info['expected_mod_token_visible']:
        content_reason.append('PLAY 命令树(0x10) 无目标 mod 命令名 %s' % expected_cmd_tokens)
    if visible_blocks == 0 and mod_blocks:
        content_reason.append('/setblock 拒绝 mod 方块 id（C++ 方块注册表无 mod 内容）')
    if visible_items == 0 and mod_items:
        content_reason.append('/give 拒绝 mod 物品 id（Material/ItemRegistryIds 无 mod 内容）')
    if visible_entities == 0 and mod_entities:
        content_reason.append('/summon 拒绝 mod 实体 id（EntityType/C++ 实体池无 mod 内容）')
    if visible_commands == 0 and mod_commands:
        content_reason.append('mod 命令未注册（Unknown command；CommandRegistrationCallback 未派发）')
    result['verdict'] = {
        'root_initialized': root_ok,
        'join_ok': join_ok,
        'content_visible_in_runtime': content_visible,
        'content_not_visible_reasons': content_reason,
        'summary': ('JOIN_OK; root init; mod content NOT in runtime (real gaps)'
                    if join_ok and root_ok and not content_visible
                    else ('JOIN_OK; root init; some mod content visible'
                          if join_ok and root_ok and content_visible
                          else 'JOIN_OR_ROOT_FAILED')),
        'failed_checks': result['failed_checks'],
    }
    result['duration_s'] = round(time.monotonic() - t_start, 1)
    result['startup'] = startup

    # ---- 8. write evidence ----
    wire = [{'state': s, 'pid': '0x%02X' % p, 'bytes': n} for s, p, n in
            (bot.wire if bot is not None else [])]
    (out / 'wire.json').write_text(json.dumps(wire, indent=1), encoding='utf8')
    (out / 'result.json').write_text(json.dumps(result, indent=2, ensure_ascii=False),
                                     encoding='utf8')
    print('[heavy-join] %s -> %s | %s | failed_checks=%s | %.1fs'
          % (slug, result['verdict']['summary'],
             'root_init=%s join=%s content=%s' % (root_ok, join_ok, content_visible),
             result['failed_checks'], result['duration_s']), flush=True)
    return result


def main() -> int:
    ap = argparse.ArgumentParser(description=__doc__,
                                 formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument('--slug', action='append', default=None,
                    help='target slug (repeatable; default: the 3 required roots)')
    ap.add_argument('--all', action='store_true', help='run all 7 targets')
    ap.add_argument('--host', default='build/lite-host/heavy-r5/final/mcchajian_host.exe')
    ap.add_argument('--shadow', default='build/fabric-intermediary/classes-real-intermediary')
    ap.add_argument('--intermediary-shadow', default=None)
    ap.add_argument('--named-shadow',
                    default='J:/MC-chajian/tools/codegen/gen-nms/classes-real-named')
    ap.add_argument('--world-dir', default=None,
                    help='source world dir containing region/ + level.dat (read-only; copied)')
    ap.add_argument('--mods-dir', default=None,
                    help='explicit mods dir instead of preparing the single-root closure')
    ap.add_argument('--manifest', action='store_true',
                    help='use manifest.json instead of screened.json for the closure')
    ap.add_argument('--hold-seconds', type=int, default=300,
                    help='host --hold-seconds (probe sends /stop; kill fallback)')
    ap.add_argument('--startup-timeout', type=float, default=240.0)
    ap.add_argument('--login-timeout', type=float, default=5.0)
    ap.add_argument('--chunk-timeout', type=float, default=30.0)
    ap.add_argument('--min-chunks', type=int, default=16)
    ap.add_argument('--shutdown-timeout', type=float, default=35.0)
    ap.add_argument('--known-packs', choices=['core', 'none'], default='core',
                    help="client's Select Known Packs reply: core = real 1.21.11 client "
                         "(ID-only registry data, default); none = full NBT path")
    ap.add_argument('--no-limit', action='store_true',
                    help='skip LimitedHost (1 GiB / 4 core Job Object)')
    ap.add_argument('--out-root', default='build/heavy-join')
    ap.add_argument('--out-name', default=None,
                    help='output directory name under build/heavy-join/ (default: slug); '
                         'used for extra comparison runs such as --known-packs none')
    ap.add_argument('--clean-config', action='store_true',
                    help="remove <out>/config before the run (fresh first-boot instead of "
                         "the mods' existing-config read path)")
    args = ap.parse_args()

    slugs = args.slug if args.slug else (ALL_SLUGS if args.all else DEFAULT_SLUGS)
    bad = [s for s in slugs if s not in TARGETS]
    if bad:
        raise SystemExit('unknown slug(s): %s (known: %s)' % (bad, ', '.join(TARGETS)))
    if args.out_root != 'build/heavy-join':
        # out-root is fixed to build/heavy-join/<slug> by contract; accept only that.
        raise SystemExit('--out-root is fixed to build/heavy-join for this task')
    results = []
    for slug in slugs:
        try:
            results.append(run_slug(slug, args))
        except SystemExit:
            raise
        except Exception as exc:  # noqa: BLE001
            print('[heavy-join] %s crashed: %r' % (slug, exc), flush=True)
            results.append({'slug': slug, 'error': repr(exc)})
    print('\n================ heavy-join summary ================')
    for r in results:
        if 'verdict' in r:
            print('%-24s %-22s %s' % (r['slug'], r['verdict']['summary'],
                                      'failed=' + str(r['verdict']['failed_checks'])))
        else:
            print('%-24s ERROR %s' % (r.get('slug'), r.get('error')))
    return 0 if all('verdict' in r and r['verdict']['join_ok']
                    and r['verdict']['root_initialized'] for r in results) else 1


if __name__ == '__main__':
    sys.exit(main())
