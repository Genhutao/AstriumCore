#!/usr/bin/env python3
"""Heavy-mod real-join probe (offline login -> config -> PLAY -> in-game content checks).

For the heavy Fabric roots listed in TARGETS (including roots with known failures),
this probe:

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
import gzip
import hashlib
import math
import re as _re
import json
import os
import re
import shutil
import socket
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
from persistence_probe import parse_inventory as _parse_window_content  # noqa: E402
from worldgen_probe import parse_chunk_payload, decode_indices  # noqa: E402
from world_region_scan import verify_world_assert  # noqa: E402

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
    'cc-tweaked': {
        'modid': 'computercraft',
        'archive': 'gu7yAYhd-cc-tweaked-1.21.11-fabric-1.117.1.jar',
        'blocks': ['computercraft:computer_normal', 'computercraft:disk_drive'],
        'items': ['computercraft:disk', 'computercraft:pocket_computer_normal'],
        'entities': [],
        'commands': ['computercraft dump'],
        'command_expect': {'computercraft dump': 'usable'},
        'command_tokens': ['computercraft'],
        'javadoc': 'CommandComputerCraft.register; normal computer, drive, disk and pocket computer',
    },
    'artifacts': {
        'modid': 'artifacts',
        'sync_expect': {
            'registry_entries': [],
            'tags': [
                {'registry': 'minecraft:damage_type', 'tag': 'artifacts:is_hot_floor',
                 'entries': ['minecraft:hot_floor']},
            ],
        },
        'archive': 'P0Mu4wcQ-artifacts-fabric-14.0.3.jar',
        'blocks': [],
        'items': ['artifacts:anglers_hat', 'artifacts:bunny_hoppers'],
        'entities': ['artifacts:mimic'],
        'commands': [], 'command_expect': {}, 'command_tokens': [],
        'javadoc': 'Artifacts 14.0.3: accessory items and mimic entity',
    },
    'farmers-delight-refabricated': {
        'modid': 'farmersdelight',
        'archive': '7vxePowz-FarmersDelight-1.21.11-3.6.16+refabricated.jar',
        'blocks': ['farmersdelight:stove', 'farmersdelight:cooking_pot'],
        'items': ['farmersdelight:tomato', 'farmersdelight:cabbage'],
        'entities': ['farmersdelight:rotten_tomato'],
        'commands': [], 'command_expect': {}, 'command_tokens': [],
        'javadoc': 'Farmer’s Delight: kitchen blocks, crops and rotten tomato',
    },
    'magic-vibe-decorations': {
        'modid': 'magic_vibe_decorations',
        'archive': 'MPAgKQOE-magic-vibe-decorations-2.3.3-fabric-1.21.11.jar',
        'blocks': [],
        'items': ['magic_vibe_decorations:quartz_columns', 'magic_vibe_decorations:citrine_druze'],
        'entities': [], 'commands': [], 'command_expect': {}, 'command_tokens': [],
        'javadoc': 'Magic Vibe Decorations: two decorative items',
    },
    'the-graveyard-fabric': {
        'modid': 'graveyard',
        'archive': 'QivVPB8W-graveyard-FABRIC-4.0.0+mc1.21.11.jar',
        'blocks': ['graveyard:altar', 'graveyard:acacia_coffin'],
        'items': ['graveyard:bone_dagger', 'graveyard:ghoul_spawn_egg'],
        'entities': ['graveyard:ghoul', 'graveyard:reaper'],
        'sync_expect': {
            'registry_entries': [('minecraft:jukebox_song', 'graveyard:incarnated_evil')],
            'tags': [
                {'registry': 'minecraft:worldgen/biome', 'tag': 'graveyard:has_structure/altar',
                 'entries': ['minecraft:snowy_plains', 'minecraft:ice_spikes']},
                {'registry': 'minecraft:worldgen/biome', 'tag': 'graveyard:acolyte_spawns',
                 'entries': ['minecraft:plains', 'minecraft:forest']},
            ],
        },
        'commands': ['chronicle reset', 'horde trigger'],
        'command_expect': {'chronicle reset': 'usable', 'horde trigger': 'usable'},
        'command_tokens': ['chronicle', 'horde'],
        'javadoc': 'blocks=167 items=40 entities=19; commands /chronicle ... /horde trigger',
    },
    'streams-reflowing': {
        'modid': 'streamsreflowing',
        'archive': 'oLS8HdJ1-StreamsReflowing-1.21.11-fabric-2.17.5.jar',
        # Round 62: `streamsreflowing:stream` is a FLUID (`minecraft:fluid`), not a block.
        # The jar ships assets/blockstates/stream.json only as a fluid render model and
        # data/minecraft/tags/fluid/water.json; no block id is registered, so /setblock on it
        # is an invalid probe target (the old expectation produced a false negative).
        # Streams registers 8 worldgen features + the /streams command; keep blocks empty (N/A).
        'blocks': [],
        'items': [],
        'entities': [],
        'commands': ['streams reflow cancel'],
        'command_expect': {'streams reflow cancel': 'registered'},
        'command_tokens': ['streams'],
        'javadoc': 'blocks=0 (stream is a fluid: fluid registry only, blockstates json is a render model); worldgen/feature x8; /streams command',
    },
    'prefab': {
        'modid': 'prefab',
        'archive': 'pTJ1ZloG-prefab-fabric-6.3.0.jar',
        'blocks': ['prefab:block_boundary', 'prefab:block_compressed_stone'],
        # Round 55: prefab 6.3.0 no longer registers item_basic_structure (lang-only leftover;
        # no item asset / /give unknown). Use two items that are really registered.
        'items': ['prefab:item_bulldozer', 'prefab:item_logo'],
        'entities': [],
        'commands': [],
        'command_expect': {},
        'command_tokens': [],
        'javadoc': 'blocks=47 items=62 entities=0',
    },
    'friends-and-foes': {
        'modid': 'friendsandfoes',
        'archive': 'POQ2i9zu-friendsandfoes-fabric-5.0.7+mc1.21.11.jar',
        'blocks': ['friendsandfoes:buttercup', 'friendsandfoes:copper_button'],
        'items': ['friendsandfoes:crab_claw', 'friendsandfoes:penguin_spawn_egg'],
        'entities': ['friendsandfoes:moobloom', 'friendsandfoes:penguin'],
        'sync_expect': {
            'registry_entries': [
                ('minecraft:jukebox_song', 'friendsandfoes:around_the_corner')],
            'tags': [
                {'registry': 'minecraft:worldgen/biome',
                 'tag': 'friendsandfoes:collections/snowy',
                 'entries': ['minecraft:snowy_taiga', 'minecraft:snowy_slopes',
                             'minecraft:snowy_plains']},
            ],
        },
        'commands': [],
        'command_expect': {},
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
        'command_expect': {},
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
        'command_expect': {'roadweaver mapaccess info': 'registered_failure'},
        'command_tokens': ['roadweaver'],
        'javadoc': 'blocks=0 items=0 entities=0; command /roadweaver mapaccess ...',
    },
    'roguelikedungeons': {
        'modid': 'roguelike',
        'archive': 'MFpvbNGE-roguelike-dungeons-fabric-2.1.2+mc1.21.11.jar',
        'blocks': [],
        'items': [],
        'entities': [],
        'commands': ['roguelike config reload', 'roguelike dungeon here'],
        'command_expect': {'roguelike config reload': 'usable',
                           'roguelike dungeon here': 'registered'},
        'command_tokens': ['roguelike'],
        # round 96: prepare solid stone terrain below the void fixture's bedrock so
        # roguelike's real Fill.SUPPORTED (FallingBlock.isFree) predicate lets the
        # entrance/underground floors generate; saved-world region diff then proves
        # the writes (content.world_content_verified).
        'pre_commands': [
            'forceload add -1 -2',
            'forceload add 0 -2',
            'forceload add -1 -1',
            'forceload add 0 -1',
            'forceload add -1 0',
            'forceload add 0 0',
            'fill -10 -36 -24 10 -5 8 minecraft:stone',
        ],
        'world_assert': {
            # Calibrated against the real run (round 97): stone fill 22,176; tower
            # x -6..6 y -4..115 z -6..6; upper treasure rooms y~100 x 34..54 z 8..20
            # (diamond/emerald/gold/lapis + iron bars + oak); ground farm y -60..-58
            # at x 49..54 z 55..59 (dirt + wheat/potatoes/carrots); 22,237 stone total.
            # Thresholds carry margin; the exact counts are saved in evidence.
            'blocks': {
                'minecraft:stone': 20000,
                'minecraft:stone_bricks': 700,
                'minecraft:stone_brick_stairs': 150,
                'minecraft:cracked_stone_bricks': 240,
                'minecraft:cobblestone': 180,
                'minecraft:mossy_stone_bricks': 150,
                'minecraft:mossy_stone_brick_stairs': 40,
                'minecraft:cobblestone_stairs': 30,
                'minecraft:mossy_cobblestone_stairs': 15,
                'minecraft:gravel': 60,
                'minecraft:torch': 10,
                'minecraft:iron_bars': 5,
                'minecraft:diamond_block': 3,
                'minecraft:emerald_block': 2,
                'minecraft:gold_block': 4,
                'minecraft:lapis_block': 1,
                'minecraft:wheat': 6,
                'minecraft:potatoes': 2,
                'minecraft:carrots': 1,
                'minecraft:oak_log': 4,
                'minecraft:oak_stairs': 8,
                'minecraft:dirt': 100,
            },
            'deep': {
                # fill y -36..-5 (32 layers x 693 cols = 22,176); rows <= -10 are 27
                # layers = 18,711 blocks, so >= 18,000 with margin.
                'minecraft:stone': {'y_max': -10, 'min': 18000},
                'minecraft:dirt': {'y_max': -10, 'min': 100},
                'minecraft:wheat': {'y_max': -10, 'min': 6},
            },
            'high': {
                'minecraft:stone_brick_stairs': {'y_min': 100, 'min': 30},
                'minecraft:diamond_block': {'y_min': 90, 'min': 3},
                'minecraft:emerald_block': {'y_min': 90, 'min': 2},
                'minecraft:gold_block': {'y_min': 90, 'min': 4},
                'minecraft:iron_bars': {'y_min': 100, 'min': 5},
                'minecraft:torch': {'y_min': 110, 'min': 8},
            },
            'y_span': {
                'blocks': ['minecraft:stone_bricks', 'minecraft:dirt',
                           'minecraft:torch', 'minecraft:wheat'],
                'min_le': -58, 'max_ge': 115,
            },
            'bbox': {
                'blocks': ['minecraft:stone_bricks', 'minecraft:stone_brick_stairs',
                           'minecraft:cracked_stone_bricks', 'minecraft:cobblestone',
                           'minecraft:mossy_stone_bricks', 'minecraft:gravel',
                           'minecraft:torch', 'minecraft:iron_bars',
                           'minecraft:diamond_block', 'minecraft:emerald_block',
                           'minecraft:gold_block', 'minecraft:lapis_block',
                           'minecraft:wheat', 'minecraft:potatoes', 'minecraft:carrots',
                           'minecraft:oak_log', 'minecraft:oak_stairs',
                           'minecraft:dirt', 'minecraft:stone'],
                'x': [-12, 62], 'y': [-62, 120], 'z': [-26, 62],
            },
        },
        'javadoc': 'blocks=0 items=0 entities=0; command /roguelike config reload|dungeon here + world content verified',
    },
    'big-globe': {
        'modid': 'bigglobe',
        'sync_expect': {
            'registry_entries': [
                ('minecraft:worldgen/biome', 'bigglobe:ashen_wastes'),
                ('minecraft:dimension_type', 'bigglobe:end')],
            'tags': [
                {'registry': 'minecraft:worldgen/biome', 'tag': 'bigglobe:beach',
                 'entries': ['bigglobe:beach', 'bigglobe:overgrown_beach']},
            ],
        },
        'archive': 'xsng1aJf-Big Globe-5.3.2-MC1.21.11.jar',
        'blocks': ['bigglobe:charred_door', 'bigglobe:ashen_netherrack'],
        'items': ['bigglobe:charred_door', 'bigglobe:ball_of_string'],
        'entities': [],
        'commands': [],
        'command_expect': {},
        'command_tokens': [],
        'javadoc': 'worldgen mod: blocks/items registered via AutoCodec-driven init',
    },
    'fish-of-thieves': {
        'modid': 'fishofthieves',
        'sync_expect': {
            'registry_entries': [
                ('minecraft:pondie_variant', 'fishofthieves:bright'),
                ('minecraft:fish_plaque_interaction', 'fishofthieves:alexsmobs/cosmic_cod'),
                ('minecraft:worldgen/biome', 'fishofthieves:tropical_island'),
                ('minecraft:damage_type', 'fishofthieves:mango'),
                ('minecraft:timeline', 'fishofthieves:day')],
            'tags': [
                {'registry': 'minecraft:worldgen/biome',
                 'tag': 'fishofthieves:always_drop_leeches',
                 'entries': ['minecraft:mangrove_swamp']},
                {'registry': 'minecraft:damage_type', 'tag': 'fishofthieves:is_mango',
                 'entries': ['fishofthieves:mango']},
            ],
        },
        'archive': 'BzOTnuqM-fish_of_thieves-mc1.21.11-v21.11.2.3-fabric.jar',
        'blocks': ['fishofthieves:banana_leaves', 'fishofthieves:banana_shoots'],
        'items': ['fishofthieves:banana', 'fishofthieves:coconut'],
        'hand_blocks': ['fishofthieves:coconut_door'],
        'entities': ['fishofthieves:pondie', 'fishofthieves:devilfish'],
        'commands': [],
        'command_expect': {},
        'command_tokens': [],
        'javadoc': 'Fabric-ASM enum extension + dynamic registries + fish/content registrations',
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


# --- round2 tri-state helpers (Unknown / Java-only registered / truly usable) ---
MOD_CMD_TOKENS = sorted({token for target in TARGETS.values() for token in target['command_tokens']})
# Replies emitted by the ModContentBridge world-boundary layer (design in
# docs/audits/2026-12-15-heavy-content-round2.md §4.3): a mod id that is in the
# Java registry but cannot be placed/given/summoned in the vanilla-only world layer.
JAVA_ONLY_MARKERS = (
    'registered by mod in the java registry',
    'in the java registry',
    'cannot place', 'cannot give', 'cannot summon',
)
# Wording that marks a registered mod command as an explicit, honest failure
# (missing ServerPlayer/Level/server instance, permission denial, ...), NOT a fake success.
EXPLICIT_FAIL_MARKERS = (
    'cannot ', 'can not', 'unable ', 'not available', 'unavailable', 'not possible',
    'failed', 'failure', 'unsupported', 'not supported', 'requires ', 'required ',
    'no server', 'server not', 'server instance', 'no world', 'world not', 'no level',
    'level not', 'no player', 'player not', 'not running', 'not bound', 'not implemented',
    'only be ', 'only available', 'only works', 'no such', 'missing ', 'not loaded',
    'no instance', 'in-game only', 'player only',
)


def classify_content_entry(reply: str, kind: str) -> str:
    """Tri-state for /setblock|/give|/summon on a mod id.

    usable    = server actually accepted it (Changed the block / Gave / Summoned new)
    java_only = mod id is registered in the Java registry, but the world layer
                refuses it with an explicit boundary reply (cannot place/give/summon)
    unknown   = vanilla "Unknown block/item/entity" (mod id not registered at all)
    other     = anything else (recorded verbatim)
    """
    low = reply.lower()
    if kind == 'block' and 'changed the block at' in low:
        return 'usable'
    if kind == 'item' and 'gave ' in low and 'unknown item' not in low:
        return 'usable'
    if kind == 'entity' and 'summoned new' in low:
        return 'usable'
    if ('unknown block type' in low or 'unknown item' in low
            or 'unknown entity type' in low):
        return 'unknown'
    if any(mk in low for mk in JAVA_ONLY_MARKERS):
        return 'java_only'
    return 'other'


def classify_mod_command(reply: str, expected: str = 'registered',
                         allow_silent_side_effect: bool = False):
    """Classify a mod command reply into a tri-state.

    usable              = command really executed (expected success text, e.g.
                          "Configurations reloaded" for /roguelike config reload)
    registered_failure  = command exists in the command table and ran, but
                          explicitly failed (missing ServerPlayer/Level/server/
                          permission, ...); honest failure, not a fake success
    registered_other    = command exists but reply has no failure marker
    unknown             = "Unknown command" (command not registered / not in tree)
    """
    cls = classify_command(reply)
    low = reply.lower()
    if cls == 'no_reply':
        # 第 110 轮：成功但无聊天回执的命令（如 graveyard /chronicle reset：只同步 payload）。
        # 仅当 expected=usable 且调用方已实测到对应侧效 payload 时才可视为 usable；
        # 其它 no_reply 仍按 unknown 处理（不把静默当成功）。
        if expected == 'usable' and allow_silent_side_effect:
            return 'usable', 'executed_no_reply'
        return 'unknown', cls
    if cls == 'unknown_command':
        return 'unknown', cls
    # A reply that first prints a success line and then "Command failed: ..." is a
    # partial failure, not a clean success (e.g. graveyard `/horde trigger` prints
    # "Spawned a graveyard horde." then NPEs in class_3218.method_8409).  Treat the
    # explicit failure as authoritative and record the partial-success text.
    if 'command failed:' in low or 'command failed' in low:
        return 'registered_failure', cls
    # Round 62: ComputerCraft `/computercraft dump` success is a table (header
    # "Computer | On | Position"); it executes against the real ServerContext now.
    for ok_text in ('configurations reloaded', 'spawned a graveyard horde',
                    'computer | on | position'):
        if ok_text in low:
            return 'usable', cls
    if cls in ('registered_syntax_or_arg_error', 'permission_denied', 'unknown_registry_entry'):
        return 'registered_failure', cls
    if any(mk in low for mk in EXPLICIT_FAIL_MARKERS):
        return 'registered_failure', cls
    return 'registered_other', cls


# ---------------------------------------------------------------------------
# HeavyBot: functional_probe.Bot subclass that also records login/config frames
# and parses the real 1.21.11 configuration exchange.
# ---------------------------------------------------------------------------
CUSTOM_PAYLOAD_EVIDENCE = []  # 本次运行所有 HeavyBot 收到的 0x18 custom_payload 证据


class HeavyBot(fp.Bot):
    def __init__(self, port: int, index: int, name: str, log: list,
                 known_packs: str = 'core'):
        super().__init__(port, index, name, log)
        self.known_packs = known_packs
        self.wire = []              # [(state, pid, len(body))]
        self.login_pids = []
        self.config_pids = []
        self.play_pids = []
        self.custom_payloads = []   # Clientbound Custom Payload (0x18) channels/bytes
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
        sync = fp.parse_sync_pos(body) if pid == PID_PLAY_SYNC_POSITION else None
        rid = sync[0] if sync else -1
        self.packets.append((pid, body, rid))
        if pid == PID_PLAY_SYNC_POSITION:
            self.send(0, fp.vi(rid))
            self.pos = sync[1:]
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
        elif pid == 0x18:  # Clientbound Custom Payload (Fabric S2C / plugin message)
            try:
                ch, off2 = read_mcstr(body, 0)
                rec = {'channel': ch, 'bytes': len(body) - off2}
                self.custom_payloads.append(rec)
                CUSTOM_PAYLOAD_EVIDENCE.append(rec)
            except Exception as err:  # noqa: BLE001 - evidence only, never fail the bot
                self.custom_payloads.append({'channel': None, 'error': str(err), 'bytes': len(body)})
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


def parse_update_tags_body(body: bytes):
    """Parse a config Update Tags(0x0D) payload -> {registry: {tag: [entry ids]}}."""
    try:
        n, off = fp.read_vi(body, 0)
        out = {}
        for _ in range(n):
            reg, off = read_mcstr(body, off)
            nt, off = fp.read_vi(body, off)
            tags = {}
            for _ in range(nt):
                tag, off = read_mcstr(body, off)
                ne, off = fp.read_vi(body, off)
                ids = []
                for _ in range(ne):
                    v, off = fp.read_vi(body, off)
                    ids.append(v)
                tags[tag] = ids
            out[reg] = tags
        return out if off == len(body) else None
    except Exception:  # noqa: BLE001
        return None


def registry_entries_map(frames):
    """{registry: [entries]} from config Registry Data ID-only frames."""
    out = {}
    for body in frames:
        r = parse_registry_id_only(body)
        if r['ok']:
            out[r['registry']] = r['entries']
    return out


def update_tags_map(frames):
    """{registry: {tag: [ids]}} merged over all config Update Tags frames."""
    out = {}
    for body in frames:
        parsed = parse_update_tags_body(body)
        if not parsed:
            continue
        for reg, tags in parsed.items():
            out.setdefault(reg, {}).update(tags)
    return out


def biome_wire_ids_from_registry(frames):
    """biome key -> wire id from the config Registry Data (minecraft:worldgen/biome order)."""
    ids = {}
    for body in frames:
        r = parse_registry_id_only(body)
        if r['ok'] and r['registry'] == 'minecraft:worldgen/biome':
            for idx, name in enumerate(r['entries']):
                ids[name] = idx
            break
    return ids


def _chunk_sections_only(data):
    """Parse heightmaps + 24 sections (incl. biome cells) and STOP before block entities.

    worldgen_probe.parse_chunk_payload raises on chunks that contain block entities
    (e.g. a smoker/furnace placed in chunk (0,0)); biome sampling does not need the
    BE/light tail, so skip it here.
    """
    off = 8
    hm_count, off = fp.read_vi(data, off)
    for _ in range(hm_count):
        _, off = fp.read_vi(data, off)
        nlongs, off = fp.read_vi(data, off)
        off += nlongs * 8
    data_len, off = fp.read_vi(data, off)
    data_end = off + data_len
    sections = []
    for _si in range(24):
        off += 2  # block_count
        bits = data[off]
        off += 1
        if bits == 0:
            _, off = fp.read_vi(data, off)
        elif bits <= 8:
            plen, off = fp.read_vi(data, off)
            for _ in range(plen):
                _, off = fp.read_vi(data, off)
            per = 64 // bits
            nlongs = (4096 + per - 1) // per
            off += nlongs * 8
        elif bits == 15:
            per = 64 // 15
            nlongs = (4096 + per - 1) // per
            off += nlongs * 8
        else:
            raise ValueError(f'section bits {bits}')
        bbits = data[off]
        off += 1
        if bbits == 0:
            bid, off = fp.read_vi(data, off)
            bcells, bpalette = [bid] * 64, [bid]
        elif bbits in (1, 2, 3):
            plen, off = fp.read_vi(data, off)
            bpalette = []
            for _ in range(plen):
                v, off = fp.read_vi(data, off)
                bpalette.append(v)
            per = 64 // bbits
            nlongs = (64 + per - 1) // per
            longs = struct.unpack_from('>%dQ' % nlongs, data, off)
            off += nlongs * 8
            bcells = decode_indices(longs, bbits, per, 64, bpalette)
        elif bbits == 7:
            per = 64 // 7
            nlongs = (64 + per - 1) // per
            longs = struct.unpack_from('>%dQ' % nlongs, data, off)
            off += nlongs * 8
            bcells = decode_indices(longs, 7, per, 64, None)
            bpalette = None
        else:
            raise ValueError(f'biome bits {bbits}')
        sections.append({'biomes': bcells, 'biome_palette': bpalette})
    if off > data_end:
        raise ValueError('section data overruns chunk data')
    return {'sections': sections}


def decode_chunk_biomes(packets, cx, cz):
    """Decode the LAST Level Chunk With Light(0x2C) payload for chunk (cx,cz).
    Returns {'sections': [...]} or None (block entities / light tail not needed)."""
    found = None
    for pkt in packets:
        if pkt[0] != 0x2C or len(pkt[1]) < 8:
            continue
        if struct.unpack_from('>ii', pkt[1], 0) != (cx, cz):
            continue
        try:
            found = _chunk_sections_only(pkt[1])
        except Exception:  # noqa: BLE001
            continue
    return found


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


def write_place_template_pack(world: Path) -> None:
    """Stage world/datapacks/r19place with place_test + place_bad structure templates."""
    import base64
    pack = world / 'datapacks' / 'r19place'
    (pack / 'data' / 'r19place' / 'structure').mkdir(parents=True, exist_ok=True)
    (pack / 'pack.mcmeta').write_text(
        '{"pack":{"pack_format":71,"description":"r34 place template probe datapack"}}\n',
        encoding='utf8', newline='\n')
    (pack / 'data' / 'r19place' / 'structure' / 'place_test.nbt').write_bytes(
        base64.b64decode(PLACE_TEST_B64))
    (pack / 'data' / 'r19place' / 'structure' / 'place_bad.nbt').write_bytes(
        base64.b64decode(PLACE_BAD_B64))
    # Round 37 jigsaw fixtures (r19place:jig_*): 4 small templates + 4 template pools +
    # 2 jigsaw structure JSONs (anchored with start_jigsaw_name / plain origin).
    struct_dir = pack / 'data' / 'r19place' / 'structure'
    for name, const in (('jig_start', 'JIG_START_B64'), ('jig_start_east', 'JIG_START_EAST_B64'),
                        ('jig_child', 'JIG_CHILD_B64'), ('jig_child_east', 'JIG_CHILD_EAST_B64')):
        (struct_dir / (name + '.nbt')).write_bytes(base64.b64decode(globals()[const]))
    pool_dir = pack / 'data' / 'r19place' / 'worldgen' / 'template_pool'
    pool_dir.mkdir(parents=True, exist_ok=True)

    def pool(name, location):
        pool_dir.joinpath(name + '.json').write_text(
            '{"name":"r19place:%s","fallback":"minecraft:empty","elements":[{"weight":1,'
            '"element":{"element_type":"minecraft:single_pool_element","location":"r19place:%s",'
            '"processors":"minecraft:empty","projection":"rigid"}}]}\n' % (name, location),
            encoding='utf8', newline='\n')

    pool('jig_start_pool', 'jig_start')
    pool('jig_start_east_pool', 'jig_start_east')
    pool('jig_child_pool', 'jig_child')
    pool('jig_child_east_pool', 'jig_child_east')
    wgen_struct = pack / 'data' / 'r19place' / 'worldgen' / 'structure'
    wgen_struct.mkdir(parents=True, exist_ok=True)
    wgen_struct.joinpath('jig_struct.json').write_text(
        '{"type":"minecraft:jigsaw","start_pool":"r19place:jig_start_pool","size":1,'
        '"start_jigsaw_name":"r19place:start","biomes":"#minecraft:is_overworld"}\n',
        encoding='utf8', newline='\n')
    wgen_struct.joinpath('jig_struct_plain.json').write_text(
        '{"type":"minecraft:jigsaw","start_pool":"r19place:jig_start_pool","size":1,'
        '"biomes":"#minecraft:is_overworld"}\n', encoding='utf8', newline='\n')


def write_probe_function_pack(world: Path, mod_item: str | None = None) -> None:
    """Stage a real datapack (world/datapacks/r19probe) for /function //datapack /loot tests."""
    pack = world / 'datapacks' / 'r19probe' / 'data'

    def put(rel: str, text: str) -> None:
        file = pack / rel
        file.parent.mkdir(parents=True, exist_ok=True)
        file.write_text(text, encoding='utf8', newline='\n')

    put('r19probe/function/hello.mcfunction',
        'say r19-function-hello\nsetblock 15 100 12 stone\n')
    put('r19probe/function/returner.mcfunction',
        'say r19-before-return\nreturn 7\nsay r19-after-return-should-not-run\n')
    put('r19probe/function/nested.mcfunction',
        'say r19-nested-outer\nfunction r19probe:hello\nsay r19-nested-after\n')
    put('r19probe/function/scheduled.mcfunction', 'say r19-scheduled-ran\n')
    put('r19probe/function/on_load.mcfunction', 'setblock 0 100 0 gold_block\n')
    put('r19probe/function/on_tick.mcfunction', 'setblock 1 100 0 gold_block\n')
    put('minecraft/tags/function/load.json', '{"values":["r19probe:on_load"]}\n')
    put('minecraft/tags/function/tick.json', '{"values":["r19probe:on_tick"]}\n')
    (world / 'datapacks' / 'r19probe' / 'pack.mcmeta').write_text(
        '{"pack":{"pack_format":71,"description":"r19 probe datapack"}}\n',
        encoding='utf8', newline='\n')
    # loot tables: vanilla items (diamond x2) and a mod item (fishofthieves:banana).
    put('r19probe/loot_table/loot_test.json',
        '{"pools":[{"rolls":1,"entries":[{"type":"minecraft:item","name":"minecraft:diamond",'
        '"functions":[{"function":"minecraft:set_count","count":2}]}]}]}\n')
    # Block loot table override (round 36): diamond_block -> diamond x2 + emerald (2 pools)
    # so /loot give yields 2 stacks / 3 items and /setblock ... destroy spawns >=2 item
    # entities (own-item fallback would spawn 1 diamond_block).
    put('minecraft/loot_table/blocks/diamond_block.json',
        '{"type":"minecraft:block","pools":['
        '{"rolls":1,"entries":[{"type":"minecraft:item","name":"minecraft:diamond",'
        '"functions":[{"function":"minecraft:set_count","count":2}]}]},'
        '{"rolls":1,"entries":[{"type":"minecraft:item","name":"minecraft:emerald"}]}]}\n')
    # minecraft:block entry test table (round 36): two block entries -> their item forms
    # (emerald_block + gold_block), exercising the block-entry resolver in /loot.
    put('r19probe/loot_table/blocks/block_entry_test.json',
        '{"type":"minecraft:block","pools":['
        '{"rolls":1,"entries":[{"type":"minecraft:block","name":"minecraft:emerald_block"}]},'
        '{"rolls":1,"entries":[{"type":"minecraft:block","name":"minecraft:gold_block"}]}]}\n')
    if mod_item:
        put('r19probe/loot_table/loot_mod.json',
            '{"pools":[{"rolls":1,"entries":[{"type":"minecraft:item",'
            '"name":"%s"}]}]}\n' % mod_item)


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
    return texts_since(bot, start)


def _sign_extend_bits(value: int, bits: int) -> int:
    return value - (1 << bits) if (value & (1 << (bits - 1))) else value


def decode_block_updates(packets) -> list:
    """Decode Block Update(0x08) and Section Blocks Update(0x52) into {pid,pos,state}."""
    out = []
    for pkt in packets:
        pid, body = pkt[0], pkt[1] if len(pkt) > 1 else b''
        if pid == 0x08 and len(body) > 8:
            bx, by, bz = fp.unpack_block_pos(struct.unpack('>q', body[:8])[0])
            st, _ = fp.read_vi(body, 8)
            out.append({'pid': 0x08, 'pos': [bx, by, bz], 'state': st})
        elif pid == 0x52 and len(body) > 9:
            sec = struct.unpack('>q', body[:8])[0]
            cnt, off = fp.read_vi(body, 8)
            sx = _sign_extend_bits((sec >> 42) & 0x3FFFFF, 22)
            sy = _sign_extend_bits(sec & 0xFFFFF, 20)
            sz = _sign_extend_bits((sec >> 20) & 0x3FFFFF, 22)
            for _ in range(min(cnt, 4096)):
                if off >= len(body):
                    break
                v = 0
                shift = 0
                while off < len(body) and shift <= 63:
                    c = body[off]
                    off += 1
                    v |= (c & 0x7F) << shift
                    if not (c & 0x80):
                        break
                    shift += 7
                local = v & 0xFFF
                out.append({'pid': 0x52,
                            'pos': [sx * 16 + ((local >> 8) & 15),
                                    sy * 16 + (local & 15),
                                    sz * 16 + ((local >> 4) & 15)],
                            'state': v >> 12})
    return out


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


def decode_remove_entities(body: bytes):
    """Remove Entities (0x4B): VarInt count + VarInt entity ids."""
    try:
        n, off = fp.read_vi(body, 0)
        ids = []
        for _ in range(n):
            v, off = fp.read_vi(body, off)
            ids.append(v)
        return ids
    except Exception:  # noqa: BLE001
        return []


def parse_item_entity_data(body: bytes):
    """Set Entity Data (0x61) item entry: entity id, index(8), serializer(7), count, item id.

    Returns None for any other metadata entry (e.g. player health index 9 / float)."""
    try:
        eid, off = fp.read_vi(body, 0)
        idx, off = fp.read_vi(body, off)
        ser, off = fp.read_vi(body, off)
        if idx != 8 or ser != 7:
            return None
        count, off = fp.read_vi(body, off)
        item_id, off = fp.read_vi(body, off)
        return {'id': eid, 'count': count, 'item_id': item_id}
    except Exception:  # noqa: BLE001
        return None


# ---- mod item runtime ids (protocol 774 slots) -------------------------------------
# Vanilla item registry ids are 1..1504; mod items get runtime ids starting at 1505
# (Java ModItemRegistry, deterministic sorted order of the mod item ids).
MOD_ITEM_ID_FLOOR = 1505

# Vanilla 1.21.11 entity_type registry has 157 entries (ids 0..156); runtime mod entity types
# get network ids from 157 upward (native mc_mobs_register_runtime_type).
VANILLA_ENTITY_TYPE_COUNT = 157

# ---- /place template test fixtures (gzip NBT, 1.21.11 template format) --------------
# r19place:place_test — size [3,2,2]; palette 0 stone, 1 oak_stairs[facing=north],
# 2 oak_log[axis=x], 3 oak_stairs[facing=east]; 9 blocks (see PLACE_BLOCKS).
PLACE_TEST_B64 = ('H4sIAAAAAAACCp2QQW/CMAyFX9oAbThMm/g1XLhwRpy4IlMZFlGSKvYB7dePbioIFgk0Sz5Y/p5fXhxQw4r/4hLA0EXfNSYdtazK7jLaCnZFJ8bbyQduEu11LhoDY1jMbotIx60o+SQObp1ix0k9S4XxnhofDhiFmPQTV+37vbaNhwehpbMXmDP+ZWeZRPuk410bm6P0geoaZRdliHytEqPLLeWf4Z4xGcY8MEWGKfDXy7zg9YwpMkyJfC7zQi7zxCvHVBzU97/tfh8yXZLShpP4GICPBb4B7wc3/mICAAA=')
# r19place:place_bad — size [2,1,1]; palette stone + minecraft:no_such_block; 2 blocks.
PLACE_BAD_B64 = ('H4sIAAAAAAACCm2NwQrCMBBEp6ZqUw+CF//FixfPHr2WNawYbJPSXS9+vUmgiuDCwO7OY6YFLGrxLzYAshZJVZbFeqSeVbnN7wb1mQbGdvCB3UQ3PYjGwJiN/dcIsZOnu3fXPrpHKliVRUqOhRmjzG2fMViKknI5fpnqD1MlpuGgXj2X3GRuTqR04Ul8DMDuiDeEma5g3QAAAA==')
JIG_START_B64 = ('H4sIAAAAAAACCm2QTU/DMAyG3Y+NtJUYmpD2OzjChQtnxIlr5XZem5HGVWKExK8n2WgrUCNZSvL643ldAhSQe/1NGQBMkcYo4GZEQyJUxm8F+SsOBLtBW2odnuTJC1uCSbhbhLPuPH6VUL45HsmJJq+gYqfJCopmC8qyk77+HGGuPyz1R40D22PdGG4/AuD2cvGRIy8gG9lPpPPJYONDb7o8/uYkKzlJCZltJMwemQ0c3MPjaLCliF63vTbHOgoKtoKuI4HdnIEi2Pah0kbq2/k/tHahYXXSFk19HXS/eOrY/BpSsDmztgLKsTHYGPpPnK4QpyuukhXnKuxYx42XV7F6QcF3cj6uHfbP8AMifRSe8wEAAA==')
JIG_START_EAST_B64 = ('H4sIAAAAAAACCm2QTUvEMBCGpx+7pl1wZRG8+Cc86sWLZ/HktUzb2TZrminJiOCvN9m1LUoDA0ne+XjeKQEKyL3+pgwApkhjFHA1oiERKuO3gvwVB4L9oC01Do/y5IUtwSTcLMJJdx6/SijfHI/kRJNXsGOnyQqKZgvKspO++hxhrr9b6luNA9u2qg03HwFwe774yJEXkI3sJ9L5ZLDxoTedH39zkpWcpITM1hJmj8wG7t3D42iwoYheNb02bUXopYqqgq2g60hgP6ehCDZ9KLcR/Xr+D/1d6Lo7aoumuky7XYx1bH5dKdicWFsB5dgYrA39x05XsNMVa8mKfRUWrePay4u4e0HBd3I+7h4Oz/ADkPe0JPgBAAA=')
JIG_CHILD_B64 = ('H4sIAAAAAAACCo1Ry07DMBDcvFrHFQL1wndwpBcunBEnrtE23aZbHNuyt0Lw9SQpaYMUJCxZ9mpm7NlZDVBCHvmLMgAYd9qfJSw9GhIh3ZcK8hdsCW5btlQH3MsmirMEI3B3BY7cRPzQoF+D8xSEKSpYucBkBYWdBRXdSQ7VycNFf3/VU0sBza7aGle/dwYXwyX2PooSMu/i6PSyMihi9zYNxW9O+g9O8kNJJpz0D0464SQaMruVrgfvnJmGQ62XTwULwdCQzCC5HeIMD4/eYE0bFMH60OW0Z4umOv9wc5UhBwXF0bEVWKLhxtJuro1kplXVBc/9GPQZXD2j4BuF2M8C1k/wDc6UE2kIAgAA')
JIG_CHILD_EAST_B64 = ('H4sIAAAAAAACCpVRQU7DMBCcNEmTuEIgJB7CkV64cEacuEbbsA0ujm3ZixC8niRVmhL1gqWVLM/semZWARWyqH84BTDVaqgKhSfDIqyG5xLZM3WM605bbgLtZRvFWcYE3MzAQbeRvhTUS3Ceg2iOJTYuaLZCop1FwRSl/vQ4td/N7Ya8jvXOuOajV7ceL3EQkVdIvYuTzNNJkcd+MI/S/3KSCxwsOKt/cJIzTqKQ2p30Drxz5jwZ7rx8l1gLhZblApLZMctw/+ANNbwlEWre+5D22pKpjz9czW2kQ4n84LQVFGR0a/ltKRGT3YWNsk9dDztQR3DzREKvHOKwCNw+4hcNZ5tMBQIAAA==')
PLACE_PALETTE = ['minecraft:stone', 'minecraft:oak_stairs[facing=north]',
                 'minecraft:oak_log[axis=x]', 'minecraft:oak_stairs[facing=east]']
PLACE_BLOCKS = [(0, 0, 0, 0), (1, 0, 0, 1), (2, 0, 0, 2), (0, 1, 0, 0), (1, 1, 0, 0),
                (2, 1, 0, 3), (0, 0, 1, 0), (1, 0, 1, 0), (2, 0, 1, 0)]


def place_transform(sx, sy, sz, x, y, z, rotation, mirror):
    """Mirror of PlaceCommand.transformPos (mirror first, then rotation, bbox normalised)."""
    mx, mz = x, z
    if mirror == 'left_right':
        mz = sz - 1 - z
    elif mirror == 'front_back':
        mx = sx - 1 - x
    if rotation == 'clockwise_90':
        return (sz - 1 - mz, y, mx)
    if rotation == '180':
        return (sx - 1 - mx, y, sz - 1 - mz)
    if rotation == 'counterclockwise_90':
        return (mz, y, sx - 1 - mx)
    return (mx, y, mz)


def place_token(token, rotation, mirror):
    """Expected block token after rotation/mirror (facing/axis props only; matches PlaceCommand)."""
    if '[' not in token:
        return token
    name, rest = token.split('[', 1)
    props = dict(kv.split('=') for kv in rest[:-1].split(','))
    if 'facing' in props:
        f = props['facing']
        if mirror == 'left_right':
            f = {'north': 'south', 'south': 'north'}.get(f, f)
        elif mirror == 'front_back':
            f = {'east': 'west', 'west': 'east'}.get(f, f)
        if rotation == 'clockwise_90':
            f = {'north': 'east', 'east': 'south', 'south': 'west', 'west': 'north'}[f]
        elif rotation == '180':
            f = {'north': 'south', 'south': 'north', 'east': 'west', 'west': 'east'}[f]
        elif rotation == 'counterclockwise_90':
            f = {'north': 'west', 'west': 'south', 'south': 'east', 'east': 'north'}[f]
        props['facing'] = f
    if 'axis' in props and rotation in ('clockwise_90', 'counterclockwise_90') \
            and props['axis'] != 'y':
        props['axis'] = 'z' if props['axis'] == 'x' else 'x'
    return name + '[' + ','.join(k + '=' + v for k, v in props.items()) + ']'


def java_random_floats(seed, count):
    """java.util.Random(seed).nextFloat() sequence (48-bit LCG)."""
    s = (seed ^ 0x5DEECE66D) & ((1 << 48) - 1)
    out = []
    for _ in range(count):
        s = (s * 0x5DEECE66D + 0xB) & ((1 << 48) - 1)
        out.append((s >> 24) / float(1 << 24))
    return out


def _read_vi(data: bytes, off: int):
    result = 0
    shift = 0
    while off < len(data):
        byte = data[off]
        off += 1
        result |= (byte & 0x7F) << shift
        if not (byte & 0x80):
            return result, off
        shift += 7
        if shift > 35:
            break
    raise ValueError('bad varint')


def decode_inventory_sync(packets, max_slots: int = 64):
    """Decode slot/item ids from inventory sync frames (simple stacks only).

    * 0x14 Set Container Slot: windowId VarInt, stateId VarInt, slot u16, ItemStack
    * 0x6A Set Player Inventory: slot VarInt, ItemStack
    * 0x12 Container Set Content: windowId, stateId, count VarInt, ItemStack x count, carried
    ItemStack (count>0) = count VarInt, itemId VarInt, addedCount VarInt, removedCount VarInt.
    A frame whose component count is non-zero aborts that frame (components are not decoded).
    """
    out = []
    for pid, body, _rid in packets:
        try:
            if pid == 0x14:
                _wid, off = _read_vi(body, 0)
                _state, off = _read_vi(body, off)
                if off + 2 > len(body):
                    continue
                slot = struct.unpack_from('>H', body, off)[0]
                off += 2
                count, off = _read_vi(body, off)
                item_id = 0
                added = 0
                if count > 0:
                    item_id, off = _read_vi(body, off)
                    added, off = _read_vi(body, off)
                out.append({'pid': 0x14, 'slot': slot, 'count': count,
                            'item_id': item_id, 'added': added,
                            'mod_id': item_id >= MOD_ITEM_ID_FLOOR})
            elif pid == 0x6A:
                slot, off = _read_vi(body, 0)
                count, off = _read_vi(body, off)
                item_id = 0
                added = 0
                if count > 0:
                    item_id, off = _read_vi(body, off)
                    added, off = _read_vi(body, off)
                out.append({'pid': 0x6A, 'slot': slot, 'count': count,
                            'item_id': item_id, 'added': added,
                            'mod_id': item_id >= MOD_ITEM_ID_FLOOR})
            elif pid == 0x12:
                _wid, off = _read_vi(body, 0)
                _state, off = _read_vi(body, off)
                n, off = _read_vi(body, off)
                for slot in range(min(n, max_slots)):
                    count, off = _read_vi(body, off)
                    item_id = 0
                    added = 0
                    if count > 0:
                        item_id, off = _read_vi(body, off)
                        added, off = _read_vi(body, off)
                        if added != 0:
                            break  # component payload not decoded; stop this frame
                        _removed, off = _read_vi(body, off)
                    if count > 0:
                        out.append({'pid': 0x12, 'slot': slot, 'count': count,
                                    'item_id': item_id, 'added': added,
                                    'mod_id': item_id >= MOD_ITEM_ID_FLOOR})
        except Exception:  # noqa: BLE001
            continue
    return out


def wait_block_drop(bot, start, pos, item, count, timeout=12.0):
    """Match a nearby item spawn to its own metadata after a specific block break."""
    began = time.monotonic()
    nearby, metadata = {}, []
    air = False
    x, y, z = pos
    while True:
        packets = bot.packets[start:]
        start += len(packets)
        for packet in packets:
            pid, body = packet[:2]
            if pid in (0x08, 0x52):
                for update in decode_block_updates([packet]):
                    if update['pos'] == [x, y, z]:
                        air = update['state'] == 0
            elif pid == PID_PLAY_ADD_ENTITY:
                entity = parse_add_entity(body)
                if entity and entity['type'] == 71 and all(
                        abs(entity[axis] - (block + 0.5)) <= 1.25
                        for axis, block in zip('xyz', pos)):
                    nearby[entity['id']] = entity
            elif pid == 0x61:
                entry = parse_item_entity_data(body)
                if entry and entry['id'] in nearby:
                    metadata.append(entry)
        elapsed = time.monotonic() - began
        found = air and any(m['item_id'] == item and m['count'] == count for m in metadata)
        if found or elapsed >= timeout:
            return list(nearby.values()), metadata, found, round(elapsed * 1000, 1)
        time.sleep(0.04)


def mine_mod_block(bot, pos, sequence):
    """Mine once with the held item and complete the accepted START.

    Runtime blocks here take 30 ticks by hand. A premature STOP aborts the
    active dig, and replaying STOP cannot start a new one. Count from the
    server acknowledgement so time spent in the send queue is excluded.
    """
    start = len(bot.packets)
    bot.player_action(0, *pos, 1, sequence)
    ack = bot.wait_packet(lambda p: p[0] == 0x04 and fp.read_vi(p[1])[0] == sequence, 6, start)
    if not ack:
        raise AssertionError(('missing mod dig acknowledgement', pos, sequence))
    until = time.monotonic() + 1.85
    cursor = start
    while time.monotonic() < until:
        batch = bot.packets[cursor:]
        cursor += len(batch)
        if any(tuple(u['pos']) == pos and u['state'] == 0 for u in decode_block_updates(batch)):
            return  # Instant harvest was already completed on START.
        time.sleep(.05)
    bot.player_action(2, *pos, 1, sequence + 1)


def wait_hand_pickup(bot, start, pos, expected, *, require_drop=False, timeout=12.0):
    """Observe one dig through its asynchronous confirmation and inventory sync.

    Wall-clock delays include the plugin callback, the tick-side drop queue, the
    pickup cooldown and the per-connection flush. Consume only the packet slice
    already copied. An append while decoding must be read on the next iteration.
    """
    t0 = time.monotonic()
    broken, drops, syncs = {}, [], []
    picked = False
    # The item cooldown is measured in game ticks. A modded world can
    # stall after acknowledging the dig. Allow a bounded extension only
    # for confirmed air and fewer than two subsequent time samples.
    time_samples = 0
    x, y, z = pos
    while True:
        packets = bot.packets[start:]
        start += len(packets)
        for upd in decode_block_updates(packets):
            if upd['pos'] == [x, y, z]:
                broken = {'x': x, 'y': y, 'z': z, 'state': upd['state'], 'pid': upd['pid']}
        for pkt in packets:
            if pkt[0] == 0x6F and broken.get('state') == 0:
                time_samples += 1
            if pkt[0] == PID_PLAY_ADD_ENTITY:
                ae = parse_add_entity(pkt[1])
                if (ae and ae['type'] == 71 and abs(ae['x'] - (x + 0.5)) <= 3.0
                        and abs(ae['z'] - (z + 0.5)) <= 3.0):
                    drops.append(ae)
        updates = decode_inventory_sync(packets)
        syncs.extend(updates)
        picked |= any(expected(w) for w in updates)
        elapsed = time.monotonic() - t0
        confirmed = broken.get('state') == 0
        limit = timeout * 3 if confirmed and time_samples < 2 else timeout
        if (confirmed and picked and (drops or not require_drop)) or elapsed >= limit:
            return broken, drops, syncs, picked, round(1000 * elapsed, 1)
        time.sleep(0.04)


def wait_play_settled(bot, timeout: float = 8.0) -> bool:
    """第 158 轮（round 114）：等待新进服 bot 收到服务端 PLAY 收尾标记（Declare Commands
    0x10 + Chunk Batch Finished 0x0B），确保宿主 N4 init / play_slots_add 已完成——否则
    /transfer、/spectate 等按目标玩家 entity_id 发包的命令可能命中"槽尚未建立"窗口，
    报 "Player is not connected"。"""
    end = time.monotonic() + timeout
    while time.monotonic() < end:
        pids = {p[0] for p in bot.packets}
        if 0x10 in pids and 0x0B in pids:
            time.sleep(0.25)
            return True
        if bot.error is not None or not bot.is_alive():
            break
        time.sleep(0.05)
    time.sleep(0.25)
    return False


def run_cmd(bot, cmd: str, text: str | None = None, timeout: float = 4.0, retries: int = 2):
    # A pending command can be claimed for 3 s and finish up to 6 s later.
    # An empty window never proves the command was cancelled. Only the bridge's
    # explicit NOT EXECUTED reply permits resubmission, even for an expected text.
    if text is not None:
        timeout = max(timeout, 10.0)
    attempts = 0
    for attempt in range(retries + 1):
        attempts = attempt + 1
        start = len(bot.packets)
        t0 = time.monotonic()
        bot.command(cmd)
        reply = wait_text(bot, start, text=text, timeout=timeout)
        transient = 'NOT EXECUTED' in reply or '命令未执行' in reply
        if not transient or attempt >= retries:
            break
        time.sleep(0.6)
    newpkts = bot.packets[start:]
    return {
        'cmd': cmd,
        'attempts': attempts,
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
        'lines': [ln.strip() for part in reply.split(' | ') for ln in part.split('\n')
                  if ln.strip()][:80],
    }


def run_mod_content(bot, arg: str = '', timeout: float = 5.0, settle: float = 0.5):
    """Run /mod-content [kind] and collect all report lines (banner / kind groups /
    entries / tags).  Never fabricates: if the command is absent the reply is the
    vanilla Unknown command text and has_banner=False."""
    cmd = '/mod-content' + ((' ' + arg) if arg else '')
    start = len(bot.packets)
    t0 = time.monotonic()
    bot.command(cmd)
    end = t0 + timeout
    prev = ''
    last = t0
    joined = ''
    while time.monotonic() < end:
        joined = texts_since(bot, start)
        if joined != prev:
            prev = joined
            last = time.monotonic()
        elif joined and time.monotonic() - last >= settle:
            break
        time.sleep(0.04)
    all_lines = [ln.strip() for part in joined.split(' | ') for ln in part.split('\n')
                 if ln.strip()]
    lines = all_lines[:120]
    low = joined.lower()
    sections = []
    entries = []
    for ln in all_lines:
        # kinds can contain a slash (e.g. "worldgen/feature (8):")
        m = re.match(r'^([a-z_/]+) \((\d+)\):$', ln)
        if m:
            sections.append({'kind': m.group(1), 'count': int(m.group(2))})
        elif ' [' in ln and '] ' in ln:
            entries.append(ln[:240])
    return {
        'cmd': cmd,
        'reply': joined[:12000],
        'reply_chars': len(joined),
        'lines': lines,
        'line_count': len(lines),
        'has_banner': 'mod content registered in java registry' in low,
        'unknown_command': 'unknown command' in low,
        'sections': sections,
        'entries_count': len(entries),
        'entries_sample': entries[:12],
        'tags_line': next((ln for ln in lines if ln.startswith('tags (')), None),
        'elapsed_ms': round((time.monotonic() - t0) * 1000, 1),
        'pids_after': [p[0] for p in bot.packets[start:]][:40],
    }


def move_observer(bot, point):
    """Wait for the wire position, not just the command acknowledgement."""
    start = len(bot.packets)
    reply = run_cmd(bot, '/tp ' + BOT_NAME + ' ' + ' '.join(map(str, point)), 'Teleported')
    frame = bot.wait_packet(lambda pkt: pkt[0] == PID_PLAY_SYNC_POSITION
                            and fp.parse_sync_pos(pkt[1])[1:] == point, start=start, timeout=10)
    if not frame or 'Teleported' not in reply['reply']:
        raise AssertionError(('observer teleport failed', point, reply['reply'], bot.error))
    bot.move(*point)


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
def prior_item_pickups(bot, start):
    """Identify items already spawned before combat by their wire entity ids."""
    known = {}
    for pid, body, _ in bot.packets[:start]:
        if pid == 0x61:
            meta = parse_item_entity_data(body)
            if meta:
                known[meta['id']] = meta
        elif pid == 0x4B:
            for entity in decode_remove_entities(body):
                known.pop(entity, None)
    result = []
    for pid, body, _ in bot.packets[start:]:
        if pid == 0x01:
            spawn = parse_add_entity(body)
            if spawn:
                known.pop(spawn['id'], None)
        elif pid == 0x7A:
            entity, off = fp.read_vi(body)
            collector, off = fp.read_vi(body, off)
            count, end = fp.read_vi(body, off)
            if entity in known and collector == bot.entity_id and 0 < count <= known[entity]['count'] and end == len(body):
                result.append({**known.pop(entity), 'taken': count})
    return result


def observed_mob_hits(bot, start, target_wires, stop=None):
    """Correlate a 774 Damage Event with the same victim's Hurt and health loss."""
    hp = next((struct.unpack_from('>f', body)[0] for pid, body, _ in reversed(bot.packets[:start])
               if pid == 0x66), 20.0)
    hits = []
    actor = None
    hurt = False
    for pid, body, _ in bot.packets[start:stop]:
        if pid == 0x19:
            target, offset = fp.read_vi(body)
            if target != bot.entity_id:
                continue
            damage_type, offset = fp.read_vi(body, offset)
            cause, offset = fp.read_vi(body, offset)
            direct, _ = fp.read_vi(body, offset)
            actor = (direct - 1 if damage_type == 28 and cause == direct and direct - 1 in target_wires
                     else None)
            hurt = False
        elif pid == 0x29 and fp.read_vi(body)[0] == bot.entity_id:
            hurt = True
        elif pid == 0x66:
            after = struct.unpack_from('>f', body)[0]
            if actor is not None and hurt and 0 < after < hp:
                hits.append({'entity': actor, 'before': hp, 'after': after, 'loss': hp - after})
            hp, actor, hurt = after, None, False
    return hits


def strike_visible_mob(bot, start: int, entity: int | None, position: list) -> dict:
    """Track the actual moving target. Count accepted hurts, not swing attempts."""
    result = {'net_id': entity, 'removed': False, 'hits': 0, 'attempts': 0, 'moves': []}
    if entity is None:
        return result
    cursor = start
    target = None
    entity_bytes = struct.pack('>i', entity)
    for attempt in range(16):
        # Targets may swim away or be knocked back between hits. The initial
        # observation window is over before we move (preserve AI checks).
        batch = bot.packets[cursor:]
        cursor += len(batch)
        for pid, body, _ in batch:
            if pid == 0x01:
                spawn = parse_add_entity(body)
                if spawn and spawn['id'] == entity:
                    target = (spawn['x'], spawn['y'], spawn['z'])
            elif pid == 0x23:
                eid, off = fp.read_vi(body)
                if eid == entity:
                    target = struct.unpack_from('>ddd', body, off)
            elif pid == 0x4B and entity in decode_remove_entities(body):
                result['removed'] = True
        if result['removed'] or target is None:
            break
        x, y, z = target
        if not all(math.isfinite(value) for value in target) or abs(y - position[1]) > 8:
            break
        distance = math.dist(position, target)
        if distance > 1.65:
            # Walk to one block from the target on the flat test floor.
            # Use bounded steps even when switching between independent fish.
            ratio = max(0, 1 - 1.0 / distance)
            destination = [position[i] + (target[i] - position[i]) * ratio for i in range(3)]
            steps = max(1, math.ceil(math.dist(position, destination) / 2.0))
            if steps > 32:
                break
            for left in range(steps, 0, -1):
                for i in range(3):
                    position[i] += (destination[i] - position[i]) / left
                bot.send(0x1D, struct.pack('>dddB', *position, 1))
                time.sleep(.06)
            result['moves'].append([round(v, 2) for v in position])
        bot.send(0x19, fp.vi(entity) + fp.vi(1) + b'\x00')
        result['attempts'] = attempt + 1
        time.sleep(.72)
        if any(p[0] == 0x4B and entity in decode_remove_entities(p[1]) for p in bot.packets[cursor:]):
            result['removed'] = True
            break
    result['hits'] = sum(1 for pid, body, _ in bot.packets[start:] if pid == 0x22
                         and body[:4] == entity_bytes and body[4:] in (b'\x02', b'\x03'))
    return result


def run_slug(slug: str, args) -> dict:
    CUSTOM_PAYLOAD_EVIDENCE.clear()  # 每根独立：--all 同进程运行时证据不串根
    t_start = time.monotonic()
    tgt = TARGETS[slug]
    modid = tgt['modid']
    out_name = getattr(args, 'out_name', None) or slug
    base = (ROOT / 'build/heavy-join').resolve()
    out = (base / out_name).resolve()
    if args.out_name and args.multi_target:
        # Keep the full evidence for every root, not just the last one.
        out = (out / slug).resolve()
    if not out.is_relative_to(base) or out == base:
        raise ValueError('out-name must select a directory under build/heavy-join')
    out_name = out.relative_to(base).as_posix()
    out.mkdir(parents=True, exist_ok=True)
    host_log = out / 'host.log'
    for stale in ('host.log', 'host2.log', 'wire.json', 'result.json'):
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
    first_mod_item = (TARGETS.get(slug) or {}).get('items') or []
    write_probe_function_pack(world, first_mod_item[0] if first_mod_item else None)
    write_place_template_pack(world)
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
    runtime = Path(args.classes).resolve()
    demo = Path(args.demo).resolve()
    if not runtime.is_dir() or not demo.is_dir():
        raise SystemExit('Missing Java runtime or demo classes')
    classes = os.pathsep.join(map(str, (runtime, demo)))
    if not host.is_file():
        raise SystemExit('host not found: ' + str(host))
    if not shadow.is_dir():
        raise SystemExit('shadow tree not found: ' + str(shadow))

    # Same environment shape as screen_heavy.py: only OS basics + explicit
    # mod/shadow variables; TEMP/APPDATA redirected into the run dir so mods'
    # config/cache writes never escape build/heavy-join/<slug>.
    env = {k: v for k, v in os.environ.items()
           if k.upper() in ('SYSTEMROOT', 'PATH', 'JAVA_HOME', 'WINDIR', 'COMSPEC',
                            'PATHEXT', 'NUMBER_OF_PROCESSORS', 'PROCESSOR_ARCHITECTURE',
                            'MCCHAJIAN_MOBS_DIAG', 'MCCHAJIAN_BLOCK_STATES_DIAG',
                            'MCCHAJIAN_CMD_DEBUG', 'MCCHAJIAN_SHADOW_TRACE')}
    if slug in ('the-graveyard-fabric', 'artifacts', 'fish-of-thieves'):
        # Capture actual AI attack attempts, including those rejected by i-frames.
        env['MCCHAJIAN_MOBS_DIAG'] = '1'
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

    fill_state = {}
    data_state = {}
    recipe_state = {}
    place_state = {}
    entity_state = {}
    result = {
        'probe_version': 'round2',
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
                     'java_classes_mtime': _mtime(runtime),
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
    # Even a failed login needs a serializable verdict preserving the
    # original startup error, with no inferred registry or wire coverage.
    bot_for_wire = None
    reg = {'mod_namespace_entry_count': 0, 'raw_mod_namespace_tokens': []}
    tags_mod_tokens = []
    expected_cmd_tokens = tgt.get('command_tokens', [])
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
            # 第 161 轮（round 115）：并发/慢启动下 [mod] summary 可能在 startup_timeout
            # 之后才刷出（host 实际正常完成）；延后到 verdict 前用完整日志补判。
            result['pending_summary_check'] = True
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
                bot_for_wire = cand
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
            'custom_payloads': bot.custom_payloads[:20],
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
            'custom_payloads': bot.custom_payloads[:20],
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
        # 第 145 轮（round 108）：命令树包（Declare Commands 0x10）在重负载/大量模组命令
        # 注册时可能晚于 0.6s 到达；旧实现立即断言 present -> 偶发 client.command_tree_received
        # 误报（round 101 magic-vibe / 106 big-globe / 107 farmers-delight 同型）。改为轮询
        # 等待最多 6s（正常即到即过；真缺失仍会失败）。
        tree_deadline = time.time() + 6.0
        while time.time() < tree_deadline and bot.command_tree_body is None:
            time.sleep(0.05)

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
        # Round 55: Update Tags carries non-minecraft (mod + common c:/fabric:) tags even for
        # mods that declare no tags of their own (decocraft/roguelike) or only fabric:* tags
        # (magic-vibe). The old check required one of the 13 target modids as a raw token,
        # which mis-failed those three. Record both the parsed non-minecraft tag namespaces
        # and the target-mod token scan (kept for evidence).
        tags_map = update_tags_map(bot.tags_frames)
        tags_non_mc = sorted({t for tags in tags_map.values() for t in tags
                              if not t.startswith('minecraft:')})
        tags_ns_non_mc = sorted({t.split(':', 1)[0] for t in tags_non_mc})
        tags_own_ns = sorted({ns for ns in tags_ns_non_mc if ns in all_mod_ns})
        result['evidence']['update_tags'] = {
            'frame_count': len(bot.tags_frames),
            'bytes': sum(len(b) for b in bot.tags_frames),
            'namespace_counts': dict(sorted(tags_ns.items(), key=lambda kv: -kv[1])[:25]),
            'minecraft_tokens': tags_sanity,
            'mod_namespace_tokens': tags_mod_tokens,
            'non_minecraft_tag_count': len(tags_non_mc),
            'non_minecraft_tag_namespaces': tags_ns_non_mc,
            'non_minecraft_tags_sample': tags_non_mc[:12],
            'target_mod_tag_namespaces': tags_own_ns,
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
        dynamic_expected = bool(
            (tgt.get('sync_expect') or {}).get('registry_entries'))
        check('content.registry_data_has_mod_namespace_entries',
              (reg['mod_namespace_entry_count'] > 0
               or bool(reg['raw_mod_namespace_tokens'])) if dynamic_expected else True,
              'non_minecraft=%d mod_entries=%d raw_mod_tokens=%s dynamic_expected=%s' % (
                  reg['non_minecraft_entry_count'], reg['mod_namespace_entry_count'],
                  reg['raw_mod_namespace_tokens'], dynamic_expected))
        check('content.update_tags_has_mod_namespace', bool(tags_non_mc),
              'non_mc_tags=%d namespaces=%s sample=%s minecraft_tokens=%d' % (
                  len(tags_non_mc), tags_ns_non_mc, tags_non_mc[:6], tags_sanity))

        # ---- Round 32: mod-namespace Registry Data / Update Tags sync details ----
        rs = {'attempted': True}
        reg_entries = registry_entries_map(bot.registry_frames)
        tag_map = update_tags_map(bot.tags_frames)
        rs['custom_registries'] = sorted(
            k for k in reg_entries
            if not k.startswith('minecraft:')
            or any(not e.startswith('minecraft:') for e in reg_entries[k]))
        rs['mod_entries'] = {
            reg: [e for e in ents if not e.startswith('minecraft:')]
            for reg, ents in reg_entries.items()
            if any(not e.startswith('minecraft:') for e in ents)}
        rs['mod_tag_registries'] = sorted(
            reg for reg, tags in tag_map.items()
            if any(not t.startswith('minecraft:') for t in tags))
        rs['mod_tags_sample'] = {
            reg: [t for t in tags if not t.startswith('minecraft:')][:8]
            for reg, tags in tag_map.items()
            if any(not t.startswith('minecraft:') for t in tags)}
        spec = tgt.get('sync_expect') or {}
        entry_checks = {}
        for exp_reg, exp_entry in spec.get('registry_entries', []):
            entry_checks['entry:%s|%s' % (exp_reg, exp_entry)] = (
                exp_entry in reg_entries.get(exp_reg, []))
        tag_checks = {}
        tag_ids = {}
        for spec_t in spec.get('tags', []):
            treg = spec_t['registry']
            tag = spec_t['tag']
            ids = tag_map.get(treg, {}).get(tag)
            ok = ids is not None
            if ok and 'entries' in spec_t:
                want = set()
                for e in spec_t['entries']:
                    if e in reg_entries.get(treg, []):
                        want.add(reg_entries[treg].index(e))
                ok = bool(want) and want.issubset(set(ids))
            tag_checks['tag:%s|%s' % (treg, tag)] = ok
            tag_ids['%s|%s' % (treg, tag)] = ids[:10] if ids is not None else None
        rs['entry_checks'] = entry_checks
        rs['tag_checks'] = tag_checks
        rs['tag_ids'] = tag_ids
        result['evidence']['registry_sync'] = rs
        entry_expected = bool(spec.get('registry_entries'))
        check('content.registry_mod_dynamic_sync',
              (not entry_expected or bool(rs['mod_entries']) or bool(rs['custom_registries']))
              and all(entry_checks.values()),
              {'mod_entries': {k: v[:5] for k, v in rs['mod_entries'].items()},
               'custom_registries': rs['custom_registries'][:12],
               'entry_checks': entry_checks})
        check('content.update_tags_mod_tag_sync',
              bool(rs['mod_tag_registries']) and all(tag_checks.values()),
              {'mod_tag_registries': rs['mod_tag_registries'],
               'tag_checks': tag_checks, 'tag_ids': tag_ids,
               'mod_tags_sample': rs['mod_tags_sample']})

        # command tree packet (0x10): vanilla roots present, mod command tokens?
        tree = bot.command_tree_body
        tree_info = {'present': tree is not None,
                     'bytes': len(tree) if tree is not None else 0,
                     'vanilla_controls': {},
                     'mod_tokens': {},
                     'expected_mod_tokens': expected_cmd_tokens,
                     'expected_mod_token_visible': False}
        if tree is not None:
            for ctrl in ('gamemode', 'give', 'setblock', 'help', 'stop'):
                tree_info['vanilla_controls'][ctrl] = ctrl.encode() in tree
            for cmd in sorted(set(expected_cmd_tokens) | set(MOD_CMD_TOKENS)):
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
        # Passive cow (a hostile zombie from the baseline would walk to spawn and kill the
        # probe player on slow/heavy runs; far-away summon is rejected: chunk not loaded).
        baseline['summon_vanilla'] = run_cmd(bot, '/summon cow 20 100 16',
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

        # 4b-bis. server diagnostics/performance commands (real executors in this runtime):
        # /timings (wall-clock tick sampler), /perf start|stop (JFR + tick report in debug/),
        # /jfr start|stop (real .jfr with FLR magic in debug/).
        diag = {}
        r_tim = run_cmd(bot, '/timings', timeout=8.0, retries=2)
        diag['timings'] = {'reply': r_tim['reply'][:320],
                           'report': ('Timings report' in r_tim['reply']
                                      or 'No tick timing samples yet' in r_tim['reply'])}
        # round 129: /perf start may take >4s on a slow host (observed 4.59s in decocraft
        # r190-standalone: JFR init); the old 4s window read an empty reply though the
        # command executed. Wait up to 15s for the real reply, and 12s for /perf stop.
        r_perf_start = run_cmd(bot, '/perf start', 'Profiling started', timeout=15.0, retries=1)
        time.sleep(0.35)
        r_perf_stop = run_cmd(bot, '/perf stop', 'Profiling stopped', timeout=12.0, retries=1)
        diag['perf'] = {'start': r_perf_start['reply'][:240],
                        'stop': r_perf_stop['reply'][:320],
                        'started': 'Profiling started' in r_perf_start['reply'],
                        'stopped': 'Profiling stopped' in r_perf_stop['reply']}
        r_jfr_start = run_cmd(bot, '/jfr start diag diag.jfr')
        time.sleep(0.3)
        r_jfr_stop = run_cmd(bot, '/jfr stop diag', 'Stopped JFR recording', timeout=8.0)
        diag['jfr'] = {'start': r_jfr_start['reply'][:240],
                       'stop': r_jfr_stop['reply'][:320],
                       'started': 'Started JFR recording' in r_jfr_start['reply'],
                       'stopped': 'Stopped JFR recording' in r_jfr_stop['reply']}
        dbg_dir = out / 'debug'
        perf_txts = sorted(dbg_dir.glob('perf-*.txt')) if dbg_dir.is_dir() else []
        perf_jfrs = sorted(dbg_dir.glob('perf-*.jfr')) if dbg_dir.is_dir() else []
        perf_txt = perf_txts[-1].read_text(encoding='utf-8') if perf_txts else ''
        perf_jfr_magic = bool(perf_jfrs) and perf_jfrs[-1].stat().st_size > 0 \
            and perf_jfrs[-1].read_bytes()[:4] == b'FLR\x00'
        diag_jfr = dbg_dir / 'diag.jfr'
        diag_jfr_magic = (diag_jfr.is_file() and diag_jfr.stat().st_size > 0
                          and diag_jfr.read_bytes()[:4] == b'FLR\x00')
        diag['files'] = {
            'debug_dir': str(dbg_dir),
            'perf_txt': perf_txts[-1].name if perf_txts else None,
            'perf_jfr': perf_jfrs[-1].name if perf_jfrs else None,
            'perf_jfr_magic_ok': perf_jfr_magic,
            'diag_jfr_magic_ok': diag_jfr_magic,
        }
        diag['perf_report_has_real_data'] = bool(
            perf_txt and 'TPS ' in perf_txt and 'tick wall-clock interval' in perf_txt
            and 'AstriumCore perf report' in perf_txt)
        result['evidence']['server_diag'] = diag
        check('server.timings_report', bool(diag['timings']['report']),
              diag['timings']['reply'])
        check('server.perf_report',
              bool(diag['perf']['started'] and diag['perf']['stopped']
                   and diag['perf_report_has_real_data'] and perf_jfr_magic),
              'perf=%s files=%s' % (diag['perf'], diag['files']))
        check('server.jfr_recording',
              bool(diag['jfr']['started'] and diag['jfr']['stopped'] and diag_jfr_magic),
              'jfr=%s files=%s' % (diag['jfr'], diag['files']))

        # 4b-ter. datapack functions: /function /return /schedule + #minecraft:load/tick tags.
        # The probe stages world/datapacks/r19probe before host start (write_probe_function_pack).
        fn = {}
        r_hello = run_cmd(bot, '/function r19probe:hello', 'r19-function-hello', timeout=5.0)
        fn['hello'] = {
            'reply': r_hello['reply'][:400],
            'ran_say': 'r19-function-hello' in r_hello['reply'],
            'ran_setblock': any(bu[:3] == [15, 100, 12] for bu in r_hello['block_updates']),
            'counts_ok': 'Executed function r19probe:hello (2 commands, 0 nested function calls)'
                         in r_hello['reply'],
        }
        r_ret = run_cmd(bot, '/function r19probe:returner', 'returned 7', timeout=5.0)
        fn['returner'] = {
            'reply': r_ret['reply'][:400],
            'before': 'r19-before-return' in r_ret['reply'],
            'returned_7': 'returned 7' in r_ret['reply'],
            'after_skipped': 'r19-after-return-should-not-run' not in r_ret['reply'],
        }
        r_nest = run_cmd(bot, '/function r19probe:nested', 'r19-nested-after', timeout=5.0)
        fn['nested'] = {
            'reply': r_nest['reply'][:400],
            'outer': 'r19-nested-outer' in r_nest['reply'],
            'child': 'r19-function-hello' in r_nest['reply'],
            'after': 'r19-nested-after' in r_nest['reply'],
            'counts_ok': 'Executed function r19probe:nested (5 commands, 1 nested function calls)'
                         in r_nest['reply'],
        }
        r_ret_out = run_cmd(bot, '/return 5')
        fn['return_outside'] = {'reply': r_ret_out['reply'][:240],
                                'rejected': 'inside a function' in r_ret_out['reply']}
        r_load = run_cmd(bot, '/execute if block 0 100 0 gold_block run say r19-load-observed',
                         'r19-load-observed', timeout=5.0)
        r_tick = run_cmd(bot, '/execute if block 1 100 0 gold_block run say r19-tick-observed',
                         'r19-tick-observed', timeout=5.0)
        fn['tags'] = {
            'load_observed': 'r19-load-observed' in r_load['reply'],
            'tick_observed': 'r19-tick-observed' in r_tick['reply'],
            'load_reply': r_load['reply'][:240],
            'tick_reply': r_tick['reply'][:240],
        }
        st_sched = len(bot.packets)
        r_sched = run_cmd(bot, '/schedule function r19probe:scheduled 6t')
        time.sleep(0.95)
        sched_texts = texts_since(bot, st_sched)
        r_sched2 = run_cmd(bot, '/schedule function r19probe:scheduled 40t')
        r_clear = run_cmd(bot, '/schedule clear r19probe:scheduled')
        fn['schedule'] = {
            'sched_reply': r_sched['reply'][:280],
            'ran': 'r19-scheduled-ran' in sched_texts,
            'ran_texts_tail': sched_texts[-200:],
            'resched_reply': r_sched2['reply'][:200],
            'clear_reply': r_clear['reply'][:280],
            'cleared': 'Cleared 1 scheduled function(s)' in r_clear['reply'],
        }
        result['evidence']['server_functions'] = fn
        check('server.function_command',
              bool(fn['hello']['ran_say'] and fn['hello']['ran_setblock']
                   and fn['hello']['counts_ok']),
              fn['hello'])
        check('server.return_control',
              bool(fn['returner']['before'] and fn['returner']['returned_7']
                   and fn['returner']['after_skipped']
                   and fn['return_outside']['rejected']
                   and fn['nested']['outer'] and fn['nested']['child']
                   and fn['nested']['after'] and fn['nested']['counts_ok']),
              {'returner': fn['returner'], 'nested': fn['nested'],
               'outside': fn['return_outside']})
        check('server.schedule_command',
              bool(fn['schedule']['ran'] and fn['schedule']['cleared']),
              fn['schedule'])
        check('server.function_load_tick_tags',
              bool(fn['tags']['load_observed'] and fn['tags']['tick_observed']),
              fn['tags'])

        # 4b-quinquies. /datapack: enable/disable changes the real function/tag lookup.
        dp = {}
        r_en0 = run_cmd(bot, '/datapack list enabled')
        r_av0 = run_cmd(bot, '/datapack list available')
        r_dis = run_cmd(bot, '/datapack disable r19probe', 'Disabled data pack', timeout=5.0)
        r_fn_off = run_cmd(bot, '/function r19probe:hello')
        r_en1 = run_cmd(bot, '/datapack list enabled')
        r_av1 = run_cmd(bot, '/datapack list available')
        r_en2 = run_cmd(bot, '/datapack enable r19probe', 'Enabled data pack', timeout=5.0)
        r_fn_on = run_cmd(bot, '/function r19probe:hello', 'r19-function-hello', timeout=5.0)
        r_unk = run_cmd(bot, '/datapack disable nope')
        dp = {
            'list_enabled_before': r_en0['reply'][:320],
            'list_available_before': r_av0['reply'][:240],
            'disable': r_dis['reply'][:260],
            'function_after_disable': r_fn_off['reply'][:260],
            'list_enabled_after_disable': r_en1['reply'][:280],
            'list_available_after_disable': r_av1['reply'][:280],
            'enable': r_en2['reply'][:260],
            'function_after_enable': r_fn_on['reply'][:340],
            'unknown': r_unk['reply'][:220],
        }
        dp['checks'] = {
            'listed_enabled_before': ('r19probe' in r_en0['reply']
                                      and 'r19 probe datapack' in r_en0['reply']),
            'listed_available_before_empty': 'No disabled data packs' in r_av0['reply'],
            'disabled': 'Disabled data pack r19probe' in r_dis['reply'],
            'function_blocked': 'Unknown function: r19probe:hello' in r_fn_off['reply'],
            'removed_from_enabled': 'r19probe' not in r_en1['reply'],
            'listed_available_after_disable': 'r19probe' in r_av1['reply'],
            'enabled': 'Enabled data pack r19probe' in r_en2['reply'],
            'function_restored': 'r19-function-hello' in r_fn_on['reply'],
            'unknown_rejected': 'Unknown data pack: nope' in r_unk['reply'],
        }
        result['evidence']['server_datapack'] = dp
        check('server.datapack_command', all(dp['checks'].values()), dp)

        # 4b-septies. /transfer: second bot joins; OP runs /transfer 127.0.0.1 <port>
        # HeavyProbe2; verify reply, real ClientboundTransfer(0x7F) payload (host + port),
        # Disconnect(0x20), and that HeavyProbe2 can rejoin afterwards (not a ban).
        tf = {'attempted': True}
        b2 = HeavyBot(port, 2, 'HeavyProbe2', result, known_packs=known_packs)
        b2.name = 'HeavyProbe2'
        b2.start()
        end = time.monotonic() + 20
        while time.monotonic() < end:
            if b2.ready.is_set() or b2.error is not None or not b2.is_alive():
                break
            time.sleep(0.05)
        tf['bot2_joined'] = bool(b2.error is None and b2.state == 'play')
        if tf['bot2_joined']:
            # 第 158 轮（round 114）：等 bot2 首屏/命令树收尾（宿主 PLAY 槽建立）后再
            # /transfer；"Player is not connected" = 未写出 Transfer 包，安全重试。
            tf['bot2_settled'] = wait_play_settled(b2)
            time.sleep(0.3)
            st_tf = len(b2.packets)
            r_tf = None
            tf['transfer_attempts'] = 0
            for _tf_try in range(5):
                tf['transfer_attempts'] += 1
                st_tf = len(b2.packets)
                r_tf = run_cmd(bot, '/transfer 127.0.0.1 %d HeavyProbe2' % port,
                               'Transferred HeavyProbe2 to', timeout=6.0)
                if 'is not connected' not in (r_tf['reply'] or ''):
                    break
                time.sleep(0.6)
            time.sleep(1.3)
            tf['reply'] = r_tf['reply'][:240]
            xfer = None
            disc = None
            for pkt in b2.packets[st_tf:]:
                if pkt[0] == 0x7F and xfer is None:
                    body = pkt[1]
                    xfer_host, off = read_mcstr(body, 0)
                    port_v, _off2 = fp.read_vi(body, off)
                    xfer = {'host': xfer_host, 'port': port_v, 'raw_len': len(body)}
                if pkt[0] == 0x20 and disc is None:
                    disc = len(pkt[1])
            tf['transfer_packet'] = xfer
            tf['disconnect_0x20_seen'] = disc is not None
            tf['bot2_kicked'] = bool(b2.kicked)
            tf['server_disconnect'] = (b2.server_disconnect or '')[:160]
            tf['bot2_closed'] = not b2.is_alive()
            try:
                b2.close()
            except Exception:  # noqa: BLE001
                pass
            time.sleep(0.6)
            # Reconnect the same name: /transfer is not a ban; playerdata saved on leave.
            b3 = None
            for attempt in range(6):
                cand = HeavyBot(port, 2, 'HeavyProbe2', result, known_packs=known_packs)
                cand.name = 'HeavyProbe2'
                cand.start()
                end = time.monotonic() + 15
                while time.monotonic() < end:
                    if cand.ready.is_set() or cand.error is not None or not cand.is_alive():
                        break
                    time.sleep(0.05)
                if (cand.error is None and cand.state == 'play'
                        and cand.entity_id is not None):
                    wait_play_settled(cand)
                    b3 = cand
                    break
                try:
                    cand.close()
                except Exception:  # noqa: BLE001
                    pass
                time.sleep(0.5)
            tf['rejoin_ok'] = b3 is not None
            if b3 is not None:
                try:
                    b3.close()
                except Exception:  # noqa: BLE001
                    pass
            tf['checks'] = {
                'reply_ok': ('Transferred HeavyProbe2 to 127.0.0.1:%d' % port) in r_tf['reply'],
                'transfer_0x7f_payload': bool(
                    xfer and xfer['host'] == '127.0.0.1' and xfer['port'] == port),
                'disconnect_0x20': disc is not None,
                'bot2_closed': bool(tf['bot2_closed']),
                'rejoin_ok': bool(tf['rejoin_ok']),
            }
        else:
            tf['error'] = b2.error or ('state=%s' % b2.state)
        result['evidence']['server_transfer'] = tf
        check('server.transfer_command',
              bool(tf.get('bot2_joined') and tf.get('checks')
                   and all(tf['checks'].values())),
              tf)

        # 4b-octies. /spectate: HeavyProbe2 rejoins, bot1 sets it to spectator mode, then
        # /spectate HeavyProbe HeavyProbe2 -> real Set Camera(0x5B) with bot1's entity id;
        # self / not-spectator / unknown / @e selector errors; reply "Now spectating ...".
        sp = {'attempted': True}
        b4 = None
        for attempt in range(6):
            cand = HeavyBot(port, 2, 'HeavyProbe2', result, known_packs=known_packs)
            cand.name = 'HeavyProbe2'
            cand.start()
            end = time.monotonic() + 15
            while time.monotonic() < end:
                if cand.ready.is_set() or cand.error is not None or not cand.is_alive():
                    break
                time.sleep(0.05)
            if cand.error is None and cand.state == 'play' and cand.entity_id is not None:
                wait_play_settled(cand)
                b4 = cand
                break
            try:
                cand.close()
            except Exception:  # noqa: BLE001
                pass
            time.sleep(0.5)
        sp['bot2_joined'] = b4 is not None
        if b4 is not None:
            time.sleep(0.4)
            r_gm = run_cmd(bot, '/gamemode spectator HeavyProbe2',
                           "Set HeavyProbe2's game mode to Spectator mode", timeout=6.0)
            sp['gamemode_reply'] = r_gm['reply'][:180]
            st_sp = len(b4.packets)
            r_sp = run_cmd(bot, '/spectate HeavyProbe HeavyProbe2', 'Now spectating', timeout=6.0)
            time.sleep(0.8)
            sp['reply'] = r_sp['reply'][:240]
            cam = None
            for pkt in b4.packets[st_sp:]:
                if pkt[0] == 0x5B:
                    cam_id, _ = fp.read_vi(pkt[1], 0)
                    cam = {'camera_entity_id': cam_id, 'raw_len': len(pkt[1])}
                    break
            sp['set_camera'] = cam
            sp['bot1_entity_id'] = bot.entity_id
            r_self = run_cmd(bot, '/spectate HeavyProbe2 HeavyProbe2')
            sp['self_error'] = r_self['reply'][:200]
            r_not = run_cmd(bot, '/spectate HeavyProbe2 HeavyProbe')
            sp['not_spectator_error'] = r_not['reply'][:220]
            r_none = run_cmd(bot, '/spectate Nobody')
            sp['not_found_error'] = r_none['reply'][:200]
            r_sel = run_cmd(bot, '/spectate @e HeavyProbe2')
            sp['selector_error'] = r_sel['reply'][:220]
            sp['checks'] = {
                'gamemode_set': "Set HeavyProbe2's game mode to Spectator mode" in r_gm['reply'],
                'reply_ok': 'Now spectating HeavyProbe' in r_sp['reply'],
                'set_camera_0x5b': bool(cam and cam['camera_entity_id'] == bot.entity_id),
                'self_rejected': 'Cannot spectate yourself' in r_self['reply'],
                'not_spectator_rejected': 'is not in spectator mode' in r_not['reply'],
                'not_found': 'Player not found: Nobody' in r_none['reply'],
                'selector_rejected': ('selector' in r_sel['reply']
                                      or 'No players matched' in r_sel['reply']),
            }
            try:
                b4.close()
            except Exception:  # noqa: BLE001
                pass
            time.sleep(0.4)
        else:
            sp['error'] = 'HeavyProbe2 could not rejoin'
        result['evidence']['server_spectate'] = sp
        check('server.spectate_command',
              bool(sp.get('bot2_joined') and sp.get('checks')
                   and all(sp['checks'].values())),
              sp)

        # 4b-quater. /tick control: freeze pauses the world tick, step advances exactly N,
        # unfreeze resumes, rate changes target period, sprint rushes ticks.
        def tick_query():
            # round 129: host command channel times out at 1s; a ~2s tick-thread stall made
            # the initial /tick query fail twice (decocraft r190). Retry only the explicit
            # "not executed" marker (read-only query; state-changing /tick cmds retry too).
            return run_cmd(bot, '/tick query', timeout=5.0, retries=4)

        def tick_cmd(cmd, text=None):
            return run_cmd(bot, cmd, text, timeout=5.0, retries=2)

        def tick_number(reply):
            m = re.search(r'current tick (\d+)', reply)
            return int(m.group(1)) if m else None

        tk = {}
        q0 = tick_query()
        t0 = tick_number(q0['reply'])
        for _ in range(2):
            if t0 is not None:
                break
            time.sleep(0.4)
            q0 = tick_query()
            t0 = tick_number(q0['reply'])
        tk['query_initial'] = q0['reply'][:360]
        r_freeze = tick_cmd('/tick freeze', 'Froze the game')
        time.sleep(0.25)
        q1 = tick_query()
        t1 = tick_number(q1['reply'])
        time.sleep(0.7)
        q2 = tick_query()
        t2 = tick_number(q2['reply'])
        r_step = tick_cmd('/tick step 3', 'Stepping 3 tick')
        time.sleep(0.5)
        q3 = tick_query()
        t3 = tick_number(q3['reply'])
        tk['query_frozen'] = q2['reply'][:360]
        tk['query_stepped'] = q3['reply'][:360]
        r_unfreeze = tick_cmd('/tick unfreeze', 'Unfroze the game')
        time.sleep(0.45)
        q4 = tick_query()
        t4 = tick_number(q4['reply'])
        r_rate40 = tick_cmd('/tick rate 40', 'Set target tick rate to 40')
        time.sleep(0.35)
        q5 = tick_query()
        t5 = tick_number(q5['reply'])
        r_rate20 = tick_cmd('/tick rate 20', 'Set target tick rate to 20')
        r_sprint = tick_cmd('/tick sprint 10t', 'Sprinting for 10 tick')
        time.sleep(0.55)
        q6 = tick_query()
        t6 = tick_number(q6['reply'])
        tk.update({
            'ticks': [t0, t1, t2, t3, t4, t5, t6],
            'freeze': r_freeze['reply'][:200],
            'step': r_step['reply'][:200],
            'unfreeze': r_unfreeze['reply'][:200],
            'rate40': r_rate40['reply'][:200],
            'rate20': r_rate20['reply'][:200],
            'sprint': r_sprint['reply'][:200],
            'query_after': q6['reply'][:360],
        })
        result['evidence']['server_tick'] = tk
        frozen_ok = bool(t1 is not None and t2 is not None and t2 == t1
                         and t0 is not None and t1 >= t0
                         and 'Froze the game' in r_freeze['reply'])
        step_ok = bool(t3 is not None and t1 is not None and t3 == t1 + 3
                       and 'Stepping 3 tick' in r_step['reply'])
        unfreeze_ok = bool(t4 is not None and t3 is not None and t4 > t3
                           and 'Unfroze the game' in r_unfreeze['reply'])
        rate_ok = ('Set target tick rate to 40' in r_rate40['reply']
                   and 'Set target tick rate to 20' in r_rate20['reply']
                   and t5 is not None and t4 is not None and t5 > t4 + 4)
        sprint_ok = bool(t6 is not None and t5 is not None and t6 >= t5 + 8
                         and 'Sprinting for 10 tick' in r_sprint['reply'])
        check('server.tick_control',
              frozen_ok and step_ok and unfreeze_ok and rate_ok and sprint_ok,
              {'frozen': frozen_ok, 'step': step_ok, 'unfreeze': unfreeze_ok,
               'rate': rate_ok, 'sprint': sprint_ok, 'ticks': tk['ticks'],
               'replies': {k: tk[k] for k in
                           ('freeze', 'step', 'unfreeze', 'rate40', 'rate20', 'sprint')}})

        # 4c. mod blocks: /setblock <modid>:<name>  (tri-state: usable / java_only / unknown)
        mod_blocks = []
        for i, bid in enumerate(tgt['blocks']):
            r = run_cmd(bot, '/setblock %d 100 11 %s' % (12 + i, bid))
            r['id'] = bid
            r['usable'] = ('Changed the block at' in r['reply'])
            r['unknown'] = ('Unknown block type' in r['reply'])
            r['state'] = classify_content_entry(r['reply'], 'block')
            r['java_only'] = (r['state'] == 'java_only')
            r['changed'] = r['usable']  # round1 alias
            r['block_update_at_pos'] = any(
                bu[0] == 12 + i and bu[1] == 100 and bu[2] == 11
                for bu in r['block_updates'])
            r['classification'] = ('changed' if r['usable']
                                   else ('unknown_block' if r['unknown']
                                         else ('java_only_registered' if r['java_only']
                                               else classify_command(r['reply']))))
            mod_blocks.append(r)
        # 4d. mod items: /give <bot> <modid>:<name>
        mod_items = []
        for iid in tgt['items']:
            st_wire = len(bot.packets)
            r = run_cmd(bot, '/give %s %s' % (BOT_NAME, iid))
            r['id'] = iid
            r['usable'] = ('Gave ' in r['reply'] and 'Unknown item' not in r['reply'])
            r['unknown'] = ('Unknown item' in r['reply'])
            r['state'] = classify_content_entry(r['reply'], 'item')
            r['java_only'] = (r['state'] == 'java_only')
            r['gave'] = r['usable']  # round1 alias
            wire = decode_inventory_sync(bot.packets[st_wire:])
            mod_hits = [w for w in wire if w['mod_id']]
            r['wire'] = wire
            r['wire_item_id'] = mod_hits[0]['item_id'] if mod_hits else None
            r['wire_slot'] = mod_hits[0]['slot'] if mod_hits else None
            r['wire_ok'] = bool(mod_hits and mod_hits[0]['item_id'] >= MOD_ITEM_ID_FLOOR
                                and mod_hits[0]['count'] == 1)
            r['classification'] = ('gave' if r['usable']
                                   else ('unknown_item' if r['unknown']
                                         else ('java_only_registered' if r['java_only']
                                               else classify_command(r['reply']))))
            mod_items.append(r)
        # 4e. mod entities: /summon <modid>:<name>
        # Success is judged ONLY from the server reply ("Summoned new ..."), never
        # from a stray Add Entity (0x01) in the window: an earlier vanilla /summon
        # zombie or a world-entity spawn can arrive late and would be misattributed.
        # This fixture starts at the superflat floor (-59), while the mod
        # summon and horde arena is built at Y=100. Leave the production
        # 128-block hostile despawn rule enabled and observe from the arena.
        grave_home = bot.pos if slug == 'the-graveyard-fabric' else None
        if grave_home:
            move_observer(bot, (grave_home[0], 101., grave_home[2]))
        mod_entities = []
        for ent in tgt['entities']:
            st_ent = len(bot.packets)
            r = run_cmd(bot, '/summon %s 22 100 18' % ent)
            r['id'] = ent
            r['usable'] = ('Summoned new' in r['reply'])
            r['unknown'] = ('Unknown entity type' in r['reply'])
            r['state'] = classify_content_entry(r['reply'], 'entity')
            r['java_only'] = (r['state'] == 'java_only')
            r['summoned'] = r['usable']  # round1 alias
            r['network_id'] = None
            r['add_entity_matched'] = None
            r['add_entity_type'] = None
            r['runtime_type_ok'] = False
            if r['usable']:
                mm = re.search(r'network entity id (\d+)', r['reply'])
                r['network_id'] = int(mm.group(1)) if mm else None
                r['add_entity_matched'] = wait_summon_add_entity(bot, st_ent,
                                                                 r['network_id'])
                if r['add_entity_matched']:
                    r['add_entity_type'] = r['add_entity_matched'].get('type')
                    r['runtime_type_ok'] = (
                        r['add_entity_type'] is not None
                        and r['add_entity_type'] >= VANILLA_ENTITY_TYPE_COUNT)
                    r['matched'] = r['add_entity_matched']
            r['classification'] = ('summoned' if r['usable']
                                   else ('unknown_entity' if r['unknown']
                                         else ('java_only_registered' if r['java_only']
                                               else classify_command(r['reply']))))
            mod_entities.append(r)
        if grave_home:
            move_observer(bot, grave_home)

        # 4b-sexies. /loot: real loot-table evaluation -> give (vanilla + mod item) / spawn
        # (item entity via World.dropItemNaturally) / insert (round 138: real container slots
        # + /data get block readback) / unknown table.
        lt = {}
        dia_id = fp.item_id('DIAMOND')
        st_loot = len(bot.packets)
        r_lg = run_cmd(bot, '/loot give %s r19probe:loot_test' % BOT_NAME,
                       'loot table r19probe:loot_test', timeout=5.0)
        time.sleep(0.3)
        loot_wire = decode_inventory_sync(bot.packets[st_loot:])
        dia_hits = [w for w in loot_wire if w['item_id'] == dia_id]
        lt['give_vanilla'] = {'reply': r_lg['reply'][:280], 'wire': dia_hits[:4]}
        mod_first = tgt['items'][0] if tgt['items'] else None
        lt['mod_item'] = mod_first
        lmod_wire = []
        r_lm = {'reply': ''}
        if mod_first:
            st_lmod = len(bot.packets)
            r_lm = run_cmd(bot, '/loot give %s r19probe:loot_mod' % BOT_NAME,
                           'loot table r19probe:loot_mod', timeout=5.0)
            time.sleep(0.3)
            lmod_wire = [w for w in decode_inventory_sync(bot.packets[st_lmod:])
                         if w['mod_id'] and w['count'] >= 2]
        lt['give_mod'] = {'reply': r_lm['reply'][:280], 'wire': lmod_wire[:4]}
        st_sp = len(bot.packets)
        r_sp = run_cmd(bot, '/loot spawn 2 -59 1 r19probe:loot_test',
                       'Dropped 1 item stack', timeout=5.0)
        time.sleep(0.9)
        sp_adds = []
        for pkt in bot.packets[st_sp:]:
            if pkt[0] == 0x01:
                ae = parse_add_entity(pkt[1])
                if ae:
                    sp_adds.append(ae)
        lt['spawn'] = {'reply': r_sp['reply'][:280], 'add_entities': sp_adds[:4]}
        r_setc = run_cmd(bot, '/setblock 2 -59 1 chest',
                         'Changed the block at 2, -59, 1', timeout=5.0)
        r_ins = run_cmd(bot, '/loot insert 2 -59 1 r19probe:loot_test',
                        'Inserted 1 item stack(s) (2 item(s)) from loot table'
                        ' r19probe:loot_test into 2, -59, 1', timeout=5.0)
        r_ins_get = run_cmd(bot, '/data get block 2 -59 1 Items',
                            'has the following block data:', timeout=5.0)
        lt['insert'] = r_ins['reply'][:260]
        lt['insert_container'] = r_ins_get['reply'][:260]
        r_unk = run_cmd(bot, '/loot give %s r19probe:nope' % BOT_NAME)
        lt['unknown'] = r_unk['reply'][:200]
        lt['checks'] = {
            'give_reply': ('Gave 1 item stack(s) (2 item(s)) from loot table r19probe:loot_test'
                           in r_lg['reply']),
            'give_diamond_x2': any(w['count'] == 2 for w in dia_hits),
            'give_mod_reply': (not mod_first) or ('loot table r19probe:loot_mod' in r_lm['reply']),
            'give_mod_item_merged': (not mod_first) or bool(lmod_wire),
            'spawn_reply': 'Dropped 1 item stack(s) from loot table r19probe:loot_test' in r_sp['reply'],
            'spawn_item_entity': bool(sp_adds),
            'insert_set_chest': 'Changed the block at 2, -59, 1' in r_setc['reply'],
            'insert_reply': ('Inserted 1 item stack(s) (2 item(s)) from loot table'
                             ' r19probe:loot_test into 2, -59, 1') in r_ins['reply'],
            'insert_container': ('Slot:0b' in r_ins_get['reply']
                                 and 'id:"minecraft:diamond"' in r_ins_get['reply']
                                 and 'count:2' in r_ins_get['reply']),
            'unknown_rejected': 'Unknown loot table: r19probe:nope' in r_unk['reply'],
        }
        result['evidence']['server_loot'] = lt
        check('server.loot_command', all(lt['checks'].values()), lt)

        # 4b-nonies. /attribute: real attribute state + UpdateAttributes(0x81) + max_health
        # clamp (Set Health 0x66) + modifiers (vanilla formula); all replies/messages vanilla.
        at = {'attempted': True}

        def parse_attr_frames(pkts):
            frames = []
            for pkt in pkts:
                if pkt[0] != 0x81:
                    continue
                body = pkt[1]
                eid, off = fp.read_vi(body, 0)
                cnt, off = fp.read_vi(body, off)
                entries = []
                for _ in range(cnt):
                    aid, off = fp.read_vi(body, off)
                    base = struct.unpack('>d', body[off:off + 8])[0]
                    off += 8
                    mc, off = fp.read_vi(body, off)
                    mods_p = []
                    for _m in range(mc):
                        k, off = read_mcstr(body, off)
                        amt = struct.unpack('>d', body[off:off + 8])[0]
                        off += 8
                        op = body[off]
                        off += 1
                        mods_p.append({'key': k, 'amount': amt, 'op': op})
                    entries.append({'attr_id': aid, 'base': base, 'mods': mods_p})
                frames.append({'entity_id': eid, 'entries': entries})
            return frames

        r_get0 = run_cmd(bot, '/attribute HeavyProbe minecraft:max_health get',
                         'The value of attribute minecraft:max_health', timeout=5.0)
        r_base0 = run_cmd(bot, '/attribute HeavyProbe minecraft:max_health base get',
                          'The base value of attribute minecraft:max_health', timeout=5.0)
        st_at = len(bot.packets)
        r_set40 = run_cmd(bot, '/attribute HeavyProbe minecraft:max_health base set 40',
                          'set to 40.0', timeout=5.0)
        time.sleep(0.4)
        f40 = parse_attr_frames(bot.packets[st_at:])
        r_get40 = run_cmd(bot, '/attribute HeavyProbe minecraft:max_health get', timeout=5.0)
        r_reset0 = run_cmd(bot, '/attribute HeavyProbe minecraft:max_health base reset',
                           'reset to default 20.0', timeout=5.0)
        time.sleep(0.3)
        st_mod = len(bot.packets)
        r_mod = run_cmd(bot,
                        '/attribute HeavyProbe minecraft:max_health modifier add minecraft:test 5 add_value',
                        'Added modifier minecraft:test', timeout=5.0)
        time.sleep(0.4)
        fmod = parse_attr_frames(bot.packets[st_mod:])
        r_getmod = run_cmd(bot, '/attribute HeavyProbe minecraft:max_health get', timeout=5.0)
        r_mv = run_cmd(bot,
                       '/attribute HeavyProbe minecraft:max_health modifier value get minecraft:test',
                       'The value of modifier minecraft:test', timeout=5.0)
        r_dup = run_cmd(bot,
                        '/attribute HeavyProbe minecraft:max_health modifier add minecraft:test 5 add_value')
        r_rm = run_cmd(bot,
                       '/attribute HeavyProbe minecraft:max_health modifier remove minecraft:test',
                       'Removed modifier minecraft:test', timeout=5.0)
        r_miss = run_cmd(bot,
                         '/attribute HeavyProbe minecraft:max_health modifier remove minecraft:test')
        st_clamp = len(bot.packets)
        r_set10 = run_cmd(bot, '/attribute HeavyProbe minecraft:max_health base set 10',
                          'set to 10.0', timeout=5.0)
        time.sleep(0.6)
        clamp_health = None
        for pkt in bot.packets[st_clamp:]:
            if pkt[0] == 0x66 and len(pkt[1]) >= 4:
                clamp_health = struct.unpack('>f', pkt[1][:4])[0]
        f10 = parse_attr_frames(bot.packets[st_clamp:])
        r_get10 = run_cmd(bot, '/attribute HeavyProbe minecraft:max_health get', timeout=5.0)
        r_reset = run_cmd(bot, '/attribute HeavyProbe minecraft:max_health base reset',
                          'reset to default 20.0', timeout=5.0)
        r_get_reset = run_cmd(bot, '/attribute HeavyProbe minecraft:max_health get', timeout=5.0)
        r_unk = run_cmd(bot, '/attribute HeavyProbe minecraft:nope get')
        r_other = run_cmd(bot, '/attribute HeavyProbe minecraft:movement_speed get', timeout=5.0)
        at.update({
            'get_initial': r_get0['reply'][:200],
            'base_initial': r_base0['reply'][:200],
            'set40': r_set40['reply'][:200],
            'frames_40': f40[:2],
            'get40': r_get40['reply'][:200],
            'reset0': r_reset0['reply'][:200],
            'mod_add': r_mod['reply'][:220],
            'frames_mod': fmod[-1:],
            'get_with_mod': r_getmod['reply'][:200],
            'mod_value': r_mv['reply'][:220],
            'dup_mod': r_dup['reply'][:220],
            'remove': r_rm['reply'][:200],
            'missing_mod': r_miss['reply'][:220],
            'set10': r_set10['reply'][:200],
            'clamp_health_0x66': clamp_health,
            'frames_10': f10[:2],
            'get10': r_get10['reply'][:200],
            'reset': r_reset['reply'][:200],
            'get_reset': r_get_reset['reply'][:200],
            'unknown_attr': r_unk['reply'][:160],
            'movement_speed': r_other['reply'][:200],
        })
        def _has_attr(frames, attr_id, base=None, want_mod=None):
            for fr in frames:
                for e in fr['entries']:
                    if e['attr_id'] != attr_id:
                        continue
                    if base is not None and abs(e['base'] - base) > 1e-9:
                        continue
                    if want_mod is None:
                        return True
                    if any(m['key'] == want_mod[0] and abs(m['amount'] - want_mod[1]) < 1e-9
                           and m['op'] == want_mod[2] for m in e['mods']):
                        return True
            return False
        at['checks'] = {
            'get_initial_20': 'is 20.0' in r_get0['reply'],
            'base_initial_20': 'is 20.0' in r_base0['reply'],
            'set40_reply': 'set to 40.0' in r_set40['reply'],
            'update_attr_0x81_base40': _has_attr(f40, 19, base=40.0),
            'get_40': 'is 40.0' in r_get40['reply'],
            'reset0_reply': 'reset to default 20.0' in r_reset0['reply'],
            'mod_add_reply': ('Added modifier minecraft:test to attribute minecraft:max_health for entity HeavyProbe'
                              in r_mod['reply']),
            'mod_in_0x81': _has_attr(fmod, 19, want_mod=('minecraft:test', 5.0, 0)),
            'get_with_mod_25': 'is 25.0' in r_getmod['reply'],
            'mod_value_5': 'is 5.0' in r_mv['reply'],
            'dup_rejected': 'is already present on attribute minecraft:max_health for entity HeavyProbe' in r_dup['reply'],
            'remove_reply': 'Removed modifier minecraft:test from attribute minecraft:max_health for entity HeavyProbe' in r_rm['reply'],
            'missing_mod_error': 'Attribute minecraft:max_health for entity HeavyProbe has no modifier minecraft:test' in r_miss['reply'],
            'clamp_reply': 'set to 10.0' in r_set10['reply'],
            'clamp_health_sync_10': clamp_health is not None and abs(clamp_health - 10.0) < 1e-3,
            'update_attr_0x81_base10': _has_attr(f10, 19, base=10.0),
            'get_10': 'is 10.0' in r_get10['reply'],
            'reset_reply': 'reset to default 20.0' in r_reset['reply'],
            'get_reset_20': 'is 20.0' in r_get_reset['reply'],
            'unknown_attr_rejected': 'Unknown attribute: minecraft:nope' in r_unk['reply'],
            'movement_speed_default': 'is 0.10000000149011612' in r_other['reply'],
        }
        result['evidence']['server_attribute'] = at
        check('server.attribute_command', all(at['checks'].values()), at)

        # 4b-undecies. /publish (dedicated server: already hosted on bound port) + /debug
        # (real tick profiler: start/stop reply + debug/profile-results-*.txt).
        dpub = {'attempted': True}
        r_pub = run_cmd(bot, '/publish', 'Multiplayer game is already hosted on port', timeout=5.0)
        r_pub_bad = run_cmd(bot, '/publish allowCommands maybe')
        r_pub_gm = run_cmd(bot, '/publish allowCommands true gamemode nope')
        r_pub_port = run_cmd(bot, '/publish allowCommands true gamemode survival port 70000')
        r_pub_chain = run_cmd(bot, '/publish port 25565')
        dpub.update({'publish': r_pub['reply'][:200], 'bad_bool': r_pub_bad['reply'][:160],
                     'bad_gm': r_pub_gm['reply'][:160], 'bad_port': r_pub_port['reply'][:160],
                     'bad_chain': r_pub_chain['reply'][:160]})
        # /debug: stop-not-running -> start -> duplicate -> 0.9s profiling -> stop -> file
        r_dbg_usage = run_cmd(bot, '/debug')
        r_dbg_stop0 = run_cmd(bot, '/debug stop')
        r_dbg_start = run_cmd(bot, '/debug start', 'Started tick profiling', timeout=5.0)
        r_dbg_dup = run_cmd(bot, '/debug start')
        time.sleep(0.9)
        r_dbg_stop = run_cmd(bot, '/debug stop', 'Stopped tick profiling after', timeout=6.0)
        m_dbg = _re.search(
            r'Stopped tick profiling after ([0-9.]+) second\(s\) and (\d+) tick\(s\)'
            r' \(([0-9.]+) tick\(s\) per second\)', r_dbg_stop['reply'])
        dbg_dir = out / 'debug'
        dbg_files = sorted(dbg_dir.glob('profile-results-*.txt')) if dbg_dir.is_dir() else []
        dbg_file = dbg_files[-1] if dbg_files else None
        dbg_text = dbg_file.read_text(encoding='utf8', errors='replace') if dbg_file else ''
        r_dbg_stop2 = run_cmd(bot, '/debug stop')
        r_dbg_fn = run_cmd(bot, '/debug function r19probe:hello')
        r_dbg_unk = run_cmd(bot, '/debug bogus')
        dpub.update({
            'debug_usage': r_dbg_usage['reply'][:160],
            'debug_stop0': r_dbg_stop0['reply'][:160],
            'debug_start': r_dbg_start['reply'][:160],
            'debug_dup': r_dbg_dup['reply'][:160],
            'debug_stop': r_dbg_stop['reply'][:200],
            'debug_parsed': list(m_dbg.groups()) if m_dbg else None,
            'debug_file': dbg_file.name if dbg_file else None,
            'debug_file_head': dbg_text[:260],
            'debug_stop2': r_dbg_stop2['reply'][:160],
            'debug_function': r_dbg_fn['reply'][:200],
            'debug_unknown': r_dbg_unk['reply'][:160],
        })
        dbg_ticks = int(m_dbg.group(2)) if m_dbg else 0
        dpub['checks'] = {
            'publish_already_hosted_port': ('Multiplayer game is already hosted on port %d' % port)
                                           in r_pub['reply'],
            'publish_bad_bool': 'Invalid allowCommands: maybe' in r_pub_bad['reply'],
            'publish_bad_gamemode': 'Invalid gamemode: nope' in r_pub_gm['reply'],
            'publish_bad_port': 'Invalid port: 70000' in r_pub_port['reply'],
            'publish_bad_chain': 'Usage: /publish' in r_pub_chain['reply'],
            'debug_usage': 'Usage: /debug' in r_dbg_usage['reply'],
            'debug_stop_not_running': "The tick profiler hasn't started" in r_dbg_stop0['reply'],
            'debug_started': 'Started tick profiling' in r_dbg_start['reply'],
            'debug_duplicate': 'The tick profiler is already started' in r_dbg_dup['reply'],
            'debug_stop_parsed': bool(m_dbg) and dbg_ticks >= 8,
            'debug_real_file': bool(dbg_file) and ('ticks=%d' % dbg_ticks) in dbg_text
                               and '# tick interval_ms' in dbg_text and 'started_tick=' in dbg_text,
            'debug_stop2': "The tick profiler hasn't started" in r_dbg_stop2['reply'],
            'debug_function_unsupported': 'Debug function tracing is not implemented' in r_dbg_fn['reply'],
            'debug_unknown_action': 'Unknown debug action: bogus' in r_dbg_unk['reply'],
        }
        result['evidence']['server_debug_publish'] = dpub
        check('server.publish_command',
              all(dpub['checks'][k] for k in dpub['checks'] if k.startswith('publish_')),
              {k: dpub[k] for k in ('publish', 'bad_bool', 'bad_gm', 'bad_port', 'bad_chain')})
        check('server.debug_profiler',
              all(dpub['checks'][k] for k in dpub['checks'] if k.startswith('debug_')),
              {k: dpub.get(k) for k in ('debug_usage', 'debug_stop0', 'debug_start', 'debug_dup',
                                        'debug_stop', 'debug_parsed', 'debug_file',
                                        'debug_file_head', 'debug_stop2', 'debug_function',
                                        'debug_unknown')})

        # 4b-duodecies. /fillbiome: quantized 4-block cell overrides, resent 0x2C biome
        # palettes, exact vanilla replies/errors; restart persistence checked in 5b.
        fb = {'attempted': True}
        biome_ids = biome_wire_ids_from_registry(bot.registry_frames)
        desert_id = biome_ids.get('minecraft:desert')
        taiga_id = biome_ids.get('minecraft:taiga')
        jungle_id = biome_ids.get('minecraft:jungle')
        fb['biome_ids'] = {'desert': desert_id, 'taiga': taiga_id, 'jungle': jungle_id,
                           'registry_biomes': len(biome_ids)}
        pre00 = decode_chunk_biomes(bot.packets, 0, 0)
        pre_s5 = pre00['sections'][5]['biomes'] if pre00 else None
        r_fb_usage = run_cmd(bot, '/fillbiome')
        r_fb_unk = run_cmd(bot, '/fillbiome 0 -64 0 15 -49 15 minecraft:nope')
        r_fb_tag_unk = run_cmd(bot, '/fillbiome 0 -64 0 15 -49 15 #minecraft:nope')
        r_fb_rep = run_cmd(bot, '/fillbiome 0 -64 0 15 -49 15 replace minecraft:desert')
        r_fb_oow = run_cmd(bot, '/fillbiome 0 -100 0 15 15 15 minecraft:desert')
        r_fb_big = run_cmd(bot, '/fillbiome -8000 -64 -8000 8000 319 8000 minecraft:desert')
        r_fb_unl = run_cmd(bot, '/fillbiome 2000 -64 2000 2015 -49 2015 minecraft:desert')
        # relative coords: bot at its sync position -> quantized cell.
        qv = lambda v: (v >> 2) << 2
        bpx = int(math.floor(bot.pos[0]))
        bpy = int(math.floor(bot.pos[1]))
        bpz = int(math.floor(bot.pos[2]))
        rqx, rqy, rqz = qv(bpx), qv(bpy), qv(bpz)
        rel_coord = '%d, %d, %d' % (rqx, rqy, rqz)
        r_chunk = (rqx >> 4, rqz >> 4)
        r_si = (rqy + 64) >> 4
        r_idx = r_si * 64 + ((((rqy + 64) & 15) >> 2) * 4 + ((rqz & 15) >> 2)) * 4 + ((rqx & 15) >> 2)
        st_rel = len(bot.packets)
        r_fb_rel = run_cmd(bot, '/fillbiome ~ ~ ~ ~ ~ ~ minecraft:jungle',
                           '1 biome entry/entries set between %s and %s' % (rel_coord, rel_coord),
                           timeout=6.0)
        time.sleep(0.9)
        rel_chunk = decode_chunk_biomes(bot.packets[st_rel:], r_chunk[0], r_chunk[1])
        rel_cell = (rel_chunk['sections'][r_si]['biomes'][r_idx]
                    if rel_chunk and r_si < len(rel_chunk['sections']) else None)
        # whole section 0 of chunk (0,0) -> desert; chunk (1,0) section 0 -> taiga.
        st_des = len(bot.packets)
        r_fb_des = run_cmd(bot, '/fillbiome 0 -64 0 15 -49 15 minecraft:desert',
                           '64 biome entry/entries set between 0, -64, 0 and 12, -52, 12',
                           timeout=8.0)
        time.sleep(1.2)
        des00 = decode_chunk_biomes(bot.packets[st_des:], 0, 0)
        des_s0 = des00['sections'][0]['biomes'] if des00 else None
        des_s5 = des00['sections'][5]['biomes'] if des00 else None
        st_tai = len(bot.packets)
        r_fb_tai = run_cmd(bot, '/fillbiome 16 -64 0 31 -49 15 minecraft:taiga',
                           '64 biome entry/entries set between 16, -64, 0 and 28, -52, 12',
                           timeout=8.0)
        time.sleep(1.2)
        tai10 = decode_chunk_biomes(bot.packets[st_tai:], 1, 0)
        tai_s0 = tai10['sections'][0]['biomes'] if tai10 else None
        # /fillbiome with biome tags: is_forest (7 members -> deterministic per-cell pick
        # in section 2 of chunk (0,0)) and single-member has_structure/desert_pyramid
        # (deterministic mapping to desert in section 3).
        st_tf = len(bot.packets)
        r_fb_tag_f = run_cmd(bot, '/fillbiome 0 -32 0 15 -17 15 #minecraft:is_forest',
                             '64 biome entry/entries set between 0, -32, 0 and 12, -20, 12',
                             timeout=8.0)
        time.sleep(1.2)
        tagf00 = decode_chunk_biomes(bot.packets[st_tf:], 0, 0)
        tagf_s2 = tagf00['sections'][2]['biomes'] if tagf00 else None
        st_tp = len(bot.packets)
        r_fb_tag_p = run_cmd(
            bot, '/fillbiome 0 -16 0 15 -1 15 #minecraft:has_structure/desert_pyramid',
            '64 biome entry/entries set between 0, -16, 0 and 12, -4, 12', timeout=8.0)
        time.sleep(1.2)
        tagp00 = decode_chunk_biomes(bot.packets[st_tp:], 0, 0)
        tagp_s3 = tagp00['sections'][3]['biomes'] if tagp00 else None
        forest_names = ['minecraft:forest', 'minecraft:flower_forest',
                        'minecraft:birch_forest', 'minecraft:old_growth_birch_forest',
                        'minecraft:dark_forest', 'minecraft:pale_garden',
                        'minecraft:grove']
        forest_ids = {biome_ids[n] for n in forest_names if n in biome_ids}
        fb.update({
            'pre_s0_first': pre00['sections'][0]['biomes'][0] if pre00 else None,
            'usage': r_fb_usage['reply'][:160], 'unknown': r_fb_unk['reply'][:160],
            'tag': r_fb_tag_unk['reply'][:200], 'replace': r_fb_rep['reply'][:200],
            'out_of_world': r_fb_oow['reply'][:160], 'too_big': r_fb_big['reply'][:220],
            'not_loaded': r_fb_unl['reply'][:160],
            'relative': r_fb_rel['reply'][:200], 'relative_coord': rel_coord,
            'relative_chunk': list(r_chunk), 'relative_idx': r_idx,
            'relative_cell': rel_cell,
            'desert': r_fb_des['reply'][:200],
            'desert_s0_sample': des_s0[:8] if des_s0 else None,
            'other_section_unchanged': bool(des_s5 and pre_s5 and des_s5 == pre_s5),
            'taiga': r_fb_tai['reply'][:200],
            'taiga_s0_sample': tai_s0[:8] if tai_s0 else None,
            'tag_unknown': r_fb_tag_unk['reply'][:200],
            'tag_forest': r_fb_tag_f['reply'][:200],
            'tag_forest_ids': sorted(forest_ids),
            'tag_forest_s2_sample': tagf_s2[:8] if tagf_s2 else None,
            'tag_pyramid': r_fb_tag_p['reply'][:200],
            'tag_pyramid_s3_sample': tagp_s3[:8] if tagp_s3 else None,
        })
        fb['checks'] = {
            'usage': 'Usage: /fillbiome' in r_fb_usage['reply'],
            'unknown_biome': 'Unknown biome: minecraft:nope' in r_fb_unk['reply'],
            'unknown_tag': 'Unknown biome: #minecraft:nope' in r_fb_tag_unk['reply'],
            'replace_missing_target': 'Biome filter replacement' in r_fb_rep['reply'],
            'out_of_world': 'That position is out of this world!' in r_fb_oow['reply'],
            'too_big': ('Too many blocks in the specified volume (maximum 32768, but specified '
                        in r_fb_big['reply']),
            'not_loaded': 'That position is not loaded' in r_fb_unl['reply'],
            'relative_reply': ('1 biome entry/entries set between %s and %s' % (rel_coord, rel_coord))
                              in r_fb_rel['reply'],
            'relative_cell_jungle': rel_cell is not None and rel_cell == jungle_id,
            'desert_reply': ('64 biome entry/entries set between 0, -64, 0 and 12, -52, 12')
                            in r_fb_des['reply'],
            'desert_resent_0x2c': des00 is not None,
            'desert_section0_all_desert': bool(des_s0) and len(des_s0) == 64
                                          and all(v == desert_id for v in des_s0),
            'desert_other_section_unchanged': bool(des_s5 and pre_s5 and des_s5 == pre_s5),
            'taiga_reply': ('64 biome entry/entries set between 16, -64, 0 and 28, -52, 12')
                           in r_fb_tai['reply'],
            'taiga_resent_0x2c': tai10 is not None,
            'taiga_section0_all_taiga': bool(tai_s0) and len(tai_s0) == 64
                                        and all(v == taiga_id for v in tai_s0),
            'tag_forest_reply': ('64 biome entry/entries set between 0, -32, 0 and 12, -20, 12')
                                in r_fb_tag_f['reply'],
            'tag_forest_subset': bool(tagf_s2) and len(tagf_s2) == 64
                                 and all(v in forest_ids for v in tagf_s2),
            'tag_forest_variety': bool(tagf_s2) and len(set(tagf_s2)) >= 2,
            'tag_pyramid_reply': ('64 biome entry/entries set between 0, -16, 0 and 12, -4, 12')
                                 in r_fb_tag_p['reply'],
            'tag_pyramid_all_desert': bool(tagp_s3) and len(tagp_s3) == 64
                                      and all(v == desert_id for v in tagp_s3),
        }
        fill_state.update({'desert_id': desert_id, 'taiga_id': taiga_id,
                           'forest_ids': forest_ids, 'pyramid_id': desert_id})
        result['evidence']['server_fillbiome'] = fb
        check('server.fillbiome_command', all(fb['checks'].values()), fb)

        # 4b-quaterdecies. /data: command storage (SNBT + NBT paths + persistence),
        # player entity NBT subset, round-134 container /data get block view and
        # round-139 /data merge|modify|remove block container Items writes (real chest
        # at 4,100,4: merge -> readback -> modify count -> reject non-Items -> remove).
        da = {'attempted': True}
        r_da_usage = run_cmd(bot, '/data')
        r_da_badact = run_cmd(bot, '/data bogus storage x')
        r_da_badtgt = run_cmd(bot, '/data get bogus x')
        r_da_block = run_cmd(bot, '/data get block 0 100 0')
        r_da_block_m = run_cmd(bot, '/data merge block 0 100 0 {a:1}')
        # round 139: real container Items write/readback in the modded heavy world.
        r_da_bw_set = run_cmd(bot, '/setblock 4 100 4 chest',
                              'Changed the block at 4, 100, 4', timeout=5.0)
        r_da_bw_merge = run_cmd(
            bot, '/data merge block 4 100 4 {Items:[{Slot:0b,id:"minecraft:diamond",count:3},'
                 '{Slot:2b,id:"minecraft:emerald",count:2}]}',
            'Modified block data of 4, 100, 4', timeout=5.0)
        r_da_bw_get1 = run_cmd(
            bot, '/data get block 4 100 4 Items',
            '4, 100, 4 has the following block data: '
            '[{Slot:0b,id:"minecraft:diamond",count:3},{Slot:2b,id:"minecraft:emerald",count:2}]',
            timeout=5.0)
        r_da_bw_mod = run_cmd(bot, '/data modify block 4 100 4 Items[0].count set value 5',
                              'Modified block data of 4, 100, 4', timeout=5.0)
        r_da_bw_get2 = run_cmd(bot, '/data get block 4 100 4 Items[0]',
                               '4, 100, 4 has the following block data: '
                               '{Slot:0b,id:"minecraft:diamond",count:5}', timeout=5.0)
        r_da_bw_rej = run_cmd(bot, '/data merge block 4 100 4 {CustomName:"x"}')
        r_da_bw_rem = run_cmd(bot, '/data remove block 4 100 4 Items',
                              'Modified block data of 4, 100, 4', timeout=5.0)
        r_da_bw_get3 = run_cmd(bot, '/data get block 4 100 4',
                               '4, 100, 4 has the following block data: '
                               '{id:"minecraft:chest",x:4,y:100,z:4,Items:[]}', timeout=5.0)
        r_da_empty = run_cmd(bot, '/data get storage probe:test',
                             'Storage probe:test has the following contents: {}', timeout=5.0)
        r_da_merge = run_cmd(bot,
                             '/data merge storage probe:test {a:1,b:"x:y",c:[1,2,3],d:{x:1.5d}}',
                             'Modified storage probe:test', timeout=5.0)
        r_da_all = run_cmd(bot, '/data get storage probe:test',
                           'Storage probe:test has the following contents: {a:1,b:"x:y",c:[1,2,3],d:{x:1.5d}}',
                           timeout=5.0)
        r_da_a = run_cmd(bot, '/data get storage probe:test a',
                         'Storage probe:test has the following contents: 1', timeout=5.0)
        r_da_a10 = run_cmd(bot, '/data get storage probe:test a 10',
                           'a in storage probe:test after scale factor of 10.00 is 10',
                           timeout=5.0)
        r_da_b = run_cmd(bot, '/data get storage probe:test b',
                         'Storage probe:test has the following contents: "x:y"', timeout=5.0)
        r_da_missing = run_cmd(bot, '/data get storage probe:test nope')
        r_da_nonnum = run_cmd(bot, '/data get storage probe:test b 10')
        r_da_unchanged = run_cmd(bot, '/data merge storage probe:test {a:1}')
        r_da_append = run_cmd(bot, '/data modify storage probe:test c append value 4',
                              'Modified storage probe:test', timeout=5.0)
        r_da_c1 = run_cmd(bot, '/data get storage probe:test c',
                          'Storage probe:test has the following contents: [1,2,3,4]', timeout=5.0)
        r_da_insert = run_cmd(bot, '/data modify storage probe:test c insert 1 value 99',
                              'Modified storage probe:test', timeout=5.0)
        r_da_c2 = run_cmd(bot, '/data get storage probe:test c',
                          'Storage probe:test has the following contents: [1,99,2,3,4]',
                          timeout=5.0)
        r_da_prepend = run_cmd(bot, '/data modify storage probe:test c prepend value 0',
                               'Modified storage probe:test', timeout=5.0)
        r_da_c3 = run_cmd(bot, '/data get storage probe:test c',
                          'Storage probe:test has the following contents: [0,1,99,2,3,4]',
                          timeout=5.0)
        r_da_setidx = run_cmd(bot, '/data modify storage probe:test c[1] set value 11',
                              'Modified storage probe:test', timeout=5.0)
        r_da_c4 = run_cmd(bot, '/data get storage probe:test c',
                          'Storage probe:test has the following contents: [0,11,99,2,3,4]',
                          timeout=5.0)
        r_da_mergeop = run_cmd(bot, '/data modify storage probe:test d merge value {y:2.5d}',
                               'Modified storage probe:test', timeout=5.0)
        r_da_d = run_cmd(bot, '/data get storage probe:test d',
                         'Storage probe:test has the following contents: {x:1.5d,y:2.5d}',
                         timeout=5.0)
        r_da_from = run_cmd(bot,
                            '/data modify storage probe:test e set from storage probe:test a',
                            'Modified storage probe:test', timeout=5.0)
        r_da_e = run_cmd(bot, '/data get storage probe:test e',
                         'Storage probe:test has the following contents: 1', timeout=5.0)
        r_da_remove = run_cmd(bot, '/data remove storage probe:test c[2]',
                              'Modified storage probe:test', timeout=5.0)
        r_da_c5 = run_cmd(bot, '/data get storage probe:test c',
                          'Storage probe:test has the following contents: [0,11,2,3,4]',
                          timeout=5.0)
        r_da_rmmiss = run_cmd(bot, '/data remove storage probe:test nope')
        r_da_mismatch = run_cmd(bot, '/data modify storage probe:test c append value "str"')
        r_da_badnbt = run_cmd(bot, '/data merge storage probe:test [1,2]')
        r_da_string = run_cmd(bot, '/data modify storage probe:test text set string storage probe:test b 0 -2',
                              'Modified storage probe:test', timeout=5.0)
        r_da_text = run_cmd(bot, '/data get storage probe:test text',
                            'Storage probe:test has the following contents: x', timeout=5.0)
        r_da_seta = run_cmd(bot, '/data modify storage probe:test a set value 5',
                            'Modified storage probe:test', timeout=5.0)
        r_da_a5 = run_cmd(bot, '/data get storage probe:test a',
                          'Storage probe:test has the following contents: 5', timeout=5.0)
        # player entity NBT subset (real state; Health is 10.0f after the attribute clamp).
        r_da_ehealth = run_cmd(bot, '/data get entity HeavyProbe Health',
                               'HeavyProbe has the following entity data: 10.0f', timeout=5.0)
        pos_expected = '[%sd,%sd,%sd]' % (bot.pos[0], bot.pos[1], bot.pos[2])
        r_da_epos = run_cmd(bot, '/data get entity HeavyProbe Pos',
                            'HeavyProbe has the following entity data: ' + pos_expected,
                            timeout=5.0)
        r_da_epos0 = run_cmd(bot, '/data get entity HeavyProbe Pos[0]',
                             'HeavyProbe has the following entity data: %sd' % bot.pos[0],
                             timeout=5.0)
        r_da_epos0s = run_cmd(bot, '/data get entity HeavyProbe Pos[0] 2',
                              'Pos[0] on HeavyProbe after scale factor of 2.00 is 1',
                              timeout=5.0)
        r_da_ehealths = run_cmd(bot, '/data get entity HeavyProbe Health 10',
                                'Health on HeavyProbe after scale factor of 10.00 is 100',
                                timeout=5.0)
        r_da_edim = run_cmd(bot, '/data get entity HeavyProbe Dimension',
                            'HeavyProbe has the following entity data: "minecraft:overworld"',
                            timeout=5.0)
        r_da_eall = run_cmd(bot, '/data get entity HeavyProbe',
                            'HeavyProbe has the following entity data: {', timeout=5.0)
        r_da_emiss = run_cmd(bot, '/data get entity HeavyProbe NoSuch')
        r_da_enone = run_cmd(bot, '/data get entity Nobody Health')
        r_da_emerge = run_cmd(bot, '/data merge entity HeavyProbe {Health:20.0f}')
        r_da_emod = run_cmd(bot, '/data modify entity HeavyProbe Health set value 20.0f')
        r_da_erm = run_cmd(bot, '/data remove entity HeavyProbe Health')
        da.update({
            'usage': r_da_usage['reply'][:120], 'bad_action': r_da_badact['reply'][:120],
            'bad_target': r_da_badtgt['reply'][:120], 'block': r_da_block['reply'][:160],
            'block_merge': r_da_block_m['reply'][:160],
            'block_write_set': r_da_bw_set['reply'][:160],
            'block_write_merge': r_da_bw_merge['reply'][:160],
            'block_write_get1': r_da_bw_get1['reply'][:240],
            'block_write_mod': r_da_bw_mod['reply'][:160],
            'block_write_get2': r_da_bw_get2['reply'][:200],
            'block_write_rej': r_da_bw_rej['reply'][:200],
            'block_write_rem': r_da_bw_rem['reply'][:160],
            'block_write_get3': r_da_bw_get3['reply'][:240],
            'empty': r_da_empty['reply'][:160], 'merge': r_da_merge['reply'][:120],
            'all': r_da_all['reply'][:240], 'a': r_da_a['reply'][:160],
            'a_scale': r_da_a10['reply'][:160], 'b': r_da_b['reply'][:160],
            'missing': r_da_missing['reply'][:160], 'non_numeric': r_da_nonnum['reply'][:160],
            'unchanged': r_da_unchanged['reply'][:160],
            'append': r_da_append['reply'][:120], 'c1': r_da_c1['reply'][:160],
            'insert': r_da_insert['reply'][:120], 'c2': r_da_c2['reply'][:160],
            'prepend': r_da_prepend['reply'][:120], 'c3': r_da_c3['reply'][:160],
            'set_index': r_da_setidx['reply'][:120], 'c4': r_da_c4['reply'][:160],
            'merge_op': r_da_mergeop['reply'][:120], 'd': r_da_d['reply'][:160],
            'from': r_da_from['reply'][:120], 'e': r_da_e['reply'][:160],
            'remove': r_da_remove['reply'][:120], 'c5': r_da_c5['reply'][:160],
            'remove_missing': r_da_rmmiss['reply'][:160],
            'mismatch': r_da_mismatch['reply'][:160], 'bad_nbt': r_da_badnbt['reply'][:160],
            'string_source': r_da_string['reply'][:160], 'substring': r_da_text['reply'][:160],
            'set_a': r_da_seta['reply'][:120],
            'a5': r_da_a5['reply'][:160],
            'e_health': r_da_ehealth['reply'][:160], 'e_pos': r_da_epos['reply'][:160],
            'e_pos0': r_da_epos0['reply'][:160], 'e_pos0_scale': r_da_epos0s['reply'][:200],
            'e_health_scale': r_da_ehealths['reply'][:200],
            'e_dimension': r_da_edim['reply'][:160], 'e_all': r_da_eall['reply'][:400],
            'e_missing': r_da_emiss['reply'][:160], 'e_none': r_da_enone['reply'][:160],
            'e_merge': r_da_emerge['reply'][:160], 'e_modify': r_da_emod['reply'][:160],
            'e_remove': r_da_erm['reply'][:160],
            'pos_expected': pos_expected,
        })
        da['checks'] = {
            'usage': 'Usage: /data' in r_da_usage['reply'],
            'unknown_action': 'Unknown data action: bogus' in r_da_badact['reply'],
            'unknown_target': 'Unknown data target: bogus' in r_da_badtgt['reply'],
            # round 134/139: /data get block reads container block entities (SNBT),
            # /data merge/modify/remove block write container Items only. Accept any
            # honest outcome for whatever block is at (0,100,0) (air in this world);
            # the real write/readback path is exercised on the chest at 4,100,4.
            'block_get_readonly': ('The target block is not a block entity' in r_da_block['reply']
                                   or 'has the following block data: {' in r_da_block['reply']
                                   or 'has no NBT view in this runtime' in r_da_block['reply']
                                   or 'Failed to read block entity data' in r_da_block['reply']),
            'block_merge_non_container_honest': (
                'The target block is not a block entity' in r_da_block_m['reply']
                or 'Block-entity NBT writes other than Items are not supported' in r_da_block_m['reply']
                or 'has no NBT view in this runtime' in r_da_block_m['reply']
                or 'Failed to read block entity data' in r_da_block_m['reply']),
            'block_write_set': 'Changed the block at 4, 100, 4' in r_da_bw_set['reply'],
            'block_write_merge': 'Modified block data of 4, 100, 4' in r_da_bw_merge['reply'],
            'block_write_get_after_merge': ('Slot:0b,id:"minecraft:diamond",count:3'
                                            in r_da_bw_get1['reply']
                                            and 'Slot:2b,id:"minecraft:emerald",count:2'
                                            in r_da_bw_get1['reply']),
            'block_write_modify_count': 'Modified block data of 4, 100, 4' in r_da_bw_mod['reply'],
            'block_write_get_after_modify': ('Slot:0b,id:"minecraft:diamond",count:5'
                                             in r_da_bw_get2['reply']),
            'block_write_other_field_rejected': (
                'Block-entity NBT writes other than Items are not supported'
                in r_da_bw_rej['reply']),
            'block_write_remove_items': 'Modified block data of 4, 100, 4' in r_da_bw_rem['reply'],
            'block_write_get_after_remove': 'Items:[]' in r_da_bw_get3['reply'],
            'empty_storage': 'Storage probe:test has the following contents: {}' in r_da_empty['reply'],
            'merge_reply': 'Modified storage probe:test' in r_da_merge['reply'],
            'get_all_snbt': ('Storage probe:test has the following contents:'
                             ' {a:1,b:"x:y",c:[1,2,3],d:{x:1.5d}}') in r_da_all['reply'],
            'get_path': 'Storage probe:test has the following contents: 1' in r_da_a['reply'],
            'get_path_scale': 'a in storage probe:test after scale factor of 10.00 is 10'
                              in r_da_a10['reply'],
            'get_string_quoted': 'Storage probe:test has the following contents: "x:y"'
                                 in r_da_b['reply'],
            'missing_path': "Can't get nope; tag doesn't exist" in r_da_missing['reply'],
            'numeric_only': "Can't get b; only numeric tags are allowed" in r_da_nonnum['reply'],
            'merge_unchanged': 'Nothing changed. The specified properties already have these values'
                               in r_da_unchanged['reply'],
            'append': 'Storage probe:test has the following contents: [1,2,3,4]' in r_da_c1['reply'],
            'insert': 'Storage probe:test has the following contents: [1,99,2,3,4]' in r_da_c2['reply'],
            'prepend': 'Storage probe:test has the following contents: [0,1,99,2,3,4]' in r_da_c3['reply'],
            'set_index': 'Storage probe:test has the following contents: [0,11,99,2,3,4]'
                         in r_da_c4['reply'],
            'merge_op': 'Storage probe:test has the following contents: {x:1.5d,y:2.5d}'
                        in r_da_d['reply'],
            'from_storage': 'Storage probe:test has the following contents: 1' in r_da_e['reply'],
            'remove_index': 'Storage probe:test has the following contents: [0,11,2,3,4]'
                            in r_da_c5['reply'],
            'remove_missing': "Can't get nope; tag doesn't exist" in r_da_rmmiss['reply'],
            'list_type_mismatch': 'List element type mismatch' in r_da_mismatch['reply'],
            'invalid_nbt': 'Invalid NBT: Expected a compound tag, got list' in r_da_badnbt['reply'],
            'string_source': ('Modified storage probe:test' in r_da_string['reply']
                              and 'Storage probe:test has the following contents: x' in r_da_text['reply']),
            'set_scalar': 'Storage probe:test has the following contents: 5' in r_da_a5['reply'],
            'entity_health': 'HeavyProbe has the following entity data: 10.0f' in r_da_ehealth['reply'],
            'entity_pos': ('HeavyProbe has the following entity data: ' + pos_expected)
                          in r_da_epos['reply'],
            'entity_pos0': ('HeavyProbe has the following entity data: %sd' % bot.pos[0])
                           in r_da_epos0['reply'],
            'entity_pos0_scale': 'Pos[0] on HeavyProbe after scale factor of 2.00 is 1'
                                 in r_da_epos0s['reply'],
            'entity_health_scale': 'Health on HeavyProbe after scale factor of 10.00 is 100'
                                   in r_da_ehealths['reply'],
            'entity_dimension': 'HeavyProbe has the following entity data: "minecraft:overworld"'
                                in r_da_edim['reply'],
            'entity_whole': ('HeavyProbe has the following entity data: {' in r_da_eall['reply']
                             and 'Health:10.0f' in r_da_eall['reply']
                             and 'Pos:' in r_da_eall['reply']
                             and 'Rotation:[' in r_da_eall['reply']
                             and 'UUID:[I;' in r_da_eall['reply']
                             and 'Dimension:"minecraft:overworld"' in r_da_eall['reply']),
            'entity_missing_path': "Can't get NoSuch; tag doesn't exist" in r_da_emiss['reply'],
            'entity_not_found': 'No entity was found: Nobody' in r_da_enone['reply'],
            'entity_merge_readonly': 'Unable to modify player data' in r_da_emerge['reply'],
            'entity_modify_readonly': 'Unable to modify player data' in r_da_emod['reply'],
            'entity_remove_readonly': 'Unable to modify player data' in r_da_erm['reply'],
        }
        data_state.update({'a_expected': '5', 'c_expected': '[0,11,2,3,4]'})
        result['evidence']['server_data'] = da
        check('server.data_command', all(da['checks'].values()), da)

        # 4b-quindecies. /recipe: real Paper-captured recipe displays (0x48 add / 0x49 remove);
        # vanilla reply texts/counts; '*' = all 1470 recipes; unlocked book persists in
        # playerdata and is replayed on restart (checked in 5b).
        rc = {'attempted': True}

        def parse_0x48(payload):
            cnt, off = fp.read_vi(payload, 0)
            first = fp.read_vi(payload, off)[0] if cnt >= 1 else None
            return {'count': cnt, 'first_display': first, 'replace': payload[-1],
                    'flags': payload[-2] if cnt == 1 else None, 'bytes': len(payload)}

        def parse_0x49(payload):
            cnt, off = fp.read_vi(payload, 0)
            vals = []
            while off < len(payload):
                v, off = fp.read_vi(payload, off)
                vals.append(v)
            return {'count': cnt, 'ids': vals}

        st_m = len(bot.packets)
        r_melon = run_cmd(bot, '/recipe give HeavyProbe minecraft:melon',
                          'Unlocked 1 recipe(s) for HeavyProbe', timeout=6.0)
        time.sleep(0.5)
        fr_melon = [p[1] for p in bot.packets[st_m:] if p[0] == 0x48]
        mel = parse_0x48(fr_melon[-1]) if fr_melon else None
        r_dup = run_cmd(bot, '/recipe give HeavyProbe minecraft:melon')
        r_special = run_cmd(bot, '/recipe give HeavyProbe minecraft:armor_dye')
        st_t = len(bot.packets)
        r_take = run_cmd(bot, '/recipe take HeavyProbe minecraft:melon',
                         'Took 1 recipe(s) from HeavyProbe', timeout=6.0)
        time.sleep(0.5)
        fr_take = [p[1] for p in bot.packets[st_t:] if p[0] == 0x49]
        take_m = parse_0x49(fr_take[-1]) if fr_take else None
        r_take2 = run_cmd(bot, '/recipe take HeavyProbe minecraft:melon')
        r_unknown = run_cmd(bot, '/recipe give HeavyProbe minecraft:nope')
        r_takeall0 = run_cmd(bot, '/recipe take HeavyProbe *', timeout=8.0)
        time.sleep(0.4)
        st_g = len(bot.packets)
        r_giveall = run_cmd(bot, '/recipe give HeavyProbe *',
                            'Unlocked 1470 recipe(s) for HeavyProbe', timeout=10.0)
        time.sleep(1.2)
        fr_giveall = [p[1] for p in bot.packets[st_g:] if p[0] == 0x48]
        giveall = parse_0x48(fr_giveall[-1]) if fr_giveall else None
        st_ta = len(bot.packets)
        r_takeall = run_cmd(bot, '/recipe take HeavyProbe *',
                            'Took 1470 recipe(s) from HeavyProbe', timeout=10.0)
        time.sleep(1.2)
        fr_takeall = [p[1] for p in bot.packets[st_ta:] if p[0] == 0x49]
        takeall = parse_0x49(fr_takeall[-1]) if fr_takeall else None
        r_takeall2 = run_cmd(bot, '/recipe take HeavyProbe *')
        st_g2 = len(bot.packets)
        r_giveall2 = run_cmd(bot, '/recipe give HeavyProbe *',
                             'Unlocked 1470 recipe(s) for HeavyProbe', timeout=10.0)
        time.sleep(1.2)
        fr_giveall2 = [p[1] for p in bot.packets[st_g2:] if p[0] == 0x48]
        giveall2 = parse_0x48(fr_giveall2[-1]) if fr_giveall2 else None
        expect_ids = sorted(set(range(1459)) - {770})
        rc.update({
            'melon_reply': r_melon['reply'][:160], 'melon_0x48': mel,
            'dup_reply': r_dup['reply'][:160], 'special_reply': r_special['reply'][:160],
            'take_reply': r_take['reply'][:160], 'take_0x49': take_m,
            'take2_reply': r_take2['reply'][:160],
            'unknown_reply': r_unknown['reply'][:160],
            'takeall0_reply': r_takeall0['reply'][:160],
            'giveall_reply': r_giveall['reply'][:160], 'giveall_0x48': giveall,
            'takeall_reply': r_takeall['reply'][:160],
            'takeall_0x49_count': takeall['count'] if takeall else None,
            'takeall_0x49_first': takeall['ids'][:6] if takeall else None,
            'takeall_0x49_last': takeall['ids'][-4:] if takeall else None,
            'takeall_ids_match': bool(takeall and sorted(takeall['ids']) == expect_ids),
            'takeall2_reply': r_takeall2['reply'][:160],
            'giveall2_reply': r_giveall2['reply'][:160], 'giveall2_0x48': giveall2,
        })
        rc['checks'] = {
            'usage_or_ok': True,
            'melon_reply': 'Unlocked 1 recipe(s) for HeavyProbe' in r_melon['reply'],
            'melon_0x48_count1_id771_flags3': bool(
                mel and mel['count'] == 1 and mel['first_display'] == 771
                and mel['replace'] == 0 and mel['flags'] == 3),
            'duplicate_failed': 'No new recipes were learned' in r_dup['reply'],
            'special_failed': 'No new recipes were learned' in r_special['reply'],
            'take_reply': 'Took 1 recipe(s) from HeavyProbe' in r_take['reply'],
            'take_0x49_id771': bool(
                take_m and take_m['count'] == 1 and take_m['ids'] == [771]),
            'take_again_failed': 'No recipes could be forgotten' in r_take2['reply'],
            'unknown_recipe': 'Unknown recipe: minecraft:nope' in r_unknown['reply'],
            'giveall_reply': 'Unlocked 1470 recipe(s) for HeavyProbe' in r_giveall['reply'],
            'giveall_0x48_1458_entries': bool(
                giveall and giveall['count'] == 1458 and giveall['replace'] == 0
                and giveall['bytes'] > 86000),
            'takeall_reply': 'Took 1470 recipe(s) from HeavyProbe' in r_takeall['reply'],
            'takeall_0x49_1458_ids_no_770': bool(
                takeall and takeall['count'] == 1458
                and sorted(takeall['ids']) == expect_ids),
            'takeall_again_failed': 'No recipes could be forgotten' in r_takeall2['reply'],
            'giveall2_reply': 'Unlocked 1470 recipe(s) for HeavyProbe' in r_giveall2['reply'],
            'giveall2_0x48_1458_entries': bool(
                giveall2 and giveall2['count'] == 1458 and giveall2['replace'] == 0
                and giveall2['bytes'] > 86000),
        }
        recipe_state.update({'expect_initial_entries': 1458})
        result['evidence']['server_recipe'] = rc
        check('server.recipe_command', all(rc['checks'].values()), rc)

        # 4b-tricies. /place: real structure-template placement from world datapacks and
        # mod jars (r19place:place_test / place_bad + fishofthieves:guardian_fruit_tree_1).
        pl = {'attempted': True}

        def ifblock(x, y, z, token, tag='r34-place-ok'):
            r = run_cmd(bot, '/execute if block %d %d %d %s run say %s'
                        % (x, y, z, token, tag), tag, timeout=6.0)
            return tag in r['reply']

        def expect_place(origin, rotation, mirror):
            ox, oy, oz = origin
            out = []
            for (x, y, z, st) in PLACE_BLOCKS:
                tx, ty, tz = place_transform(3, 2, 2, x, y, z, rotation, mirror)
                out.append((ox + tx, oy + ty, oz + tz,
                            place_token(PLACE_PALETTE[st], rotation, mirror)))
            return out

        r_pu = run_cmd(bot, '/place', 'Usage: /place', timeout=6.0)
        r_pb = run_cmd(bot, '/place bogus', timeout=6.0)
        # Isolated above all template/jigsaw fixtures, clear the whole tree before continuing.
        run_cmd(bot, '/setblock 39 174 29 dirt', 'Changed the block at 39, 174, 29', timeout=6.0)
        r_pf = run_cmd(bot, '/place feature minecraft:oak 39 175 29',
                       'Generated feature "minecraft:oak" at 39, 175, 29', timeout=6.0)
        pf_readback = ifblock(39, 175, 29, 'minecraft:oak_log[axis=y]', 'feature-oak-ok')
        run_cmd(bot, '/fill 37 174 27 41 182 31 air', timeout=6.0)
        r_pj = run_cmd(bot, '/place jigsaw r19place:nope minecraft:empty 1 2 100 2',
                       'There is no template pool', timeout=6.0)
        r_ps = run_cmd(bot, '/place structure r19place:nope 2 100 2',
                       'There is no structure', timeout=6.0)
        r_pt = run_cmd(bot, '/place template r19place:nope 2 100 2', timeout=6.0)
        r_pnl = run_cmd(bot, '/place template r19place:place_test 2000 100 2000', timeout=6.0)
        r_prot = run_cmd(bot, '/place template r19place:place_test 2 100 2 bad', timeout=6.0)
        r_pmir = run_cmd(bot, '/place template r19place:place_test 2 100 2 none bad',
                         timeout=6.0)
        r_pint = run_cmd(bot, '/place template r19place:place_test 2 100 2 none none 2.0',
                         timeout=6.0)
        r_pseed = run_cmd(bot, '/place template r19place:place_test 2 100 2 none none 1.0 abc',
                          timeout=6.0)
        r_ppos = run_cmd(bot, '/place template r19place:place_test abc 100 2', timeout=6.0)

        scenarios = [
            ((2, 100, 2), 'none', 'none', 'r34-place-a'),
            ((8, 100, 4), 'clockwise_90', 'none', 'r34-place-b'),
            ((2, 100, 10), 'none', 'left_right', 'r34-place-c'),
            ((8, 100, 10), 'none', 'front_back', 'r34-place-d'),
            ((14, 100, 4), 'counterclockwise_90', 'none', 'r34-place-e'),
            ((20, 100, 2), 'clockwise_90', 'front_back', 'r34-place-f'),
        ]
        place_obs = {}
        for origin, rot, mir, tag in scenarios:
            cmd = '/place template r19place:place_test %d %d %d' % origin
            if rot != 'none' or mir != 'none':
                cmd += ' ' + rot + ' ' + mir
            exp_reply = 'Loaded template "r19place:place_test" at %d, %d, %d' % origin
            r = run_cmd(bot, cmd, exp_reply, timeout=8.0)
            exp = expect_place(origin, rot, mir)
            obs = [ifblock(x, y, z, tok, tag) for (x, y, z, tok) in exp]
            place_obs['%s_%s_%s' % (origin, rot, mir)] = {
                'reply': r['reply'][:140], 'expected': ['%d,%d,%d %s' % e for e in exp],
                'observed': obs, 'ok': all(obs) and exp_reply in r['reply'],
            }

        # bad template: non-strict skips unknown block, strict fails before writing anything.
        r_bad = run_cmd(bot, '/place template r19place:place_bad 26 100 2', timeout=6.0)
        bad_stone = ifblock(26, 100, 2, 'minecraft:stone', 'r34-bad-ok')
        bad_air = ifblock(27, 100, 2, 'minecraft:air', 'r34-bad-air')
        r_strict = run_cmd(bot,
                           '/place template r19place:place_bad 30 100 2 none none 1.0 0 strict',
                           timeout=6.0)
        strict_air = ifblock(30, 100, 2, 'minecraft:air', 'r34-strict-air')

        # integrity=0.5 seed=42: deterministic java.util.Random(42).nextFloat() sampling over
        # PLACE_BLOCKS order; dropped blocks leave the previous (air) block untouched.
        r_int = run_cmd(bot,
                        '/place template r19place:place_test 34 100 2 none none 0.5 42',
                        timeout=6.0)
        floats = java_random_floats(42, len(PLACE_BLOCKS))
        int_ok = True
        int_kept = 0
        int_dropped = 0
        for (x, y, z, st), f in zip(PLACE_BLOCKS, floats):
            wx, wy, wz = 34 + x, 100 + y, 2 + z
            if f <= 0.5:
                int_kept += 1
                tok = PLACE_PALETTE[st]
                if not ifblock(wx, wy, wz, tok, 'r34-int-kept'):
                    int_ok = False
            else:
                int_dropped += 1
                if not ifblock(wx, wy, wz, 'minecraft:air', 'r34-int-drop'):
                    int_ok = False

        # mod-jar template: fishofthieves:guardian_fruit_tree_1 (13x8x13, 88 blocks, 69
        # prismarine + mod blocks prismarized_log / budding_prismarized_log + structure_block).
        r_mod = None
        mod_ok = True
        mod_checks = {}
        if slug == 'fish-of-thieves':
            r_mod = run_cmd(bot,
                            '/place template fishofthieves:guardian_fruit_tree_1 2 100 20',
                            'Loaded template "fishofthieves:guardian_fruit_tree_1" at 2, 100, 20',
                            timeout=10.0)
            mod_checks = {
                'reply': r_mod['reply'][:160],
                'prismarine': ifblock(4, 100, 24, 'minecraft:prismarine', 'r34-mod-1'),
                'prismarized_log': ifblock(8, 101, 26, 'fishofthieves:prismarized_log',
                                           'r34-mod-2'),
                'budding': ifblock(4, 104, 26, 'fishofthieves:budding_prismarized_log',
                                   'r34-mod-3'),
                'mod_log2': ifblock(5, 104, 26, 'fishofthieves:prismarized_log',
                                    'r34-mod-4'),
            }
            # Mod blocks are namespaced runtime blocks: BlockStates resolves them to their
            # default state (palette Properties like axis/bud do not exist on the runtime
            # single-state mod block), so the mod blocks are placed and match by base id.
            mod_ok = (all(v for k, v in mod_checks.items() if k != 'reply')
                      and 'Loaded template "fishofthieves:guardian_fruit_tree_1" at 2, 100, 20'
                      in r_mod['reply'])

        # ---- Round 37: /place jigsaw + /place structure (real jigsaw assembly).
        # Datapack r19place jig_* fixtures form deterministic 2-piece chains:
        #   jig_start (jigsaw north_up at (1,0,0), final gold_block; diamond at (2,0,0))
        #   -> jig_child (jigsaw south_up at (1,0,2), final air; emerald at (1,0,1))
        #   -> jig_child_east (jigsaw east_up at (2,0,1); rotated cw90: lapis at (1,0,0)).
        jg = {'attempted': True}
        r_jns = run_cmd(bot, '/place jigsaw r19place:jig_start_pool r19place:nope 1 42 100 2',
                        'Failed to generate jigsaw', timeout=8.0)
        r_j0 = run_cmd(bot, '/place jigsaw r19place:jig_start_pool r19place:start 0 42 100 10',
                       'Generated jigsaw at 42, 100, 10', timeout=12.0)
        time.sleep(0.25)
        r_j1 = run_cmd(bot, '/place jigsaw r19place:jig_start_pool r19place:start 1 46 100 10',
                       'Generated jigsaw at 46, 100, 10', timeout=12.0)
        time.sleep(0.25)
        r_je = run_cmd(bot, '/place jigsaw r19place:jig_start_east_pool r19place:start 1 50 100 10',
                       'Generated jigsaw at 50, 100, 10', timeout=12.0)
        time.sleep(0.25)
        r_sa = run_cmd(bot, '/place structure r19place:jig_struct 42 100 20',
                       'Generated structure', timeout=12.0)
        time.sleep(0.25)
        r_sp = run_cmd(bot, '/place structure r19place:jig_struct_plain 46 100 20',
                       'Generated structure', timeout=12.0)
        time.sleep(0.25)
        jg_checks = {
            'no_start_failed': ('Failed to generate jigsaw' in r_jns['reply']
                                and 'no starting jigsaw' in r_jns['reply']),
            'deep0_reply': 'Generated jigsaw at 42, 100, 10' in r_j0['reply'],
            'deep0_gold_final': ifblock(42, 100, 10, 'minecraft:gold_block', 'r37-j0-gold'),
            'deep0_diamond': ifblock(43, 100, 10, 'minecraft:diamond_block', 'r37-j0-dia'),
            'deep0_stone': ifblock(41, 100, 10, 'minecraft:stone', 'r37-j0-st'),
            'deep0_child_absent': ifblock(42, 100, 8, 'minecraft:air', 'r37-j0-air'),
            'deep0_pieces1': 'pieces=1,' in r_j0['reply'],
            'deep1_reply': 'Generated jigsaw at 46, 100, 10' in r_j1['reply'],
            'deep1_gold': ifblock(46, 100, 10, 'minecraft:gold_block', 'r37-j1-gold'),
            'deep1_diamond': ifblock(47, 100, 10, 'minecraft:diamond_block', 'r37-j1-dia'),
            'deep1_emerald': ifblock(46, 100, 8, 'minecraft:emerald_block', 'r37-j1-em'),
            'deep1_child_stones': (ifblock(45, 100, 7, 'minecraft:stone', 'r37-j1-s1')
                                   and ifblock(47, 100, 7, 'minecraft:stone', 'r37-j1-s2')
                                   and ifblock(46, 101, 7, 'minecraft:stone', 'r37-j1-s3')),
            'deep1_pieces2': 'pieces=2,' in r_j1['reply'],
            'east_reply': 'Generated jigsaw at 50, 100, 10' in r_je['reply'],
            'east_gold': ifblock(50, 100, 10, 'minecraft:gold_block', 'r37-je-gold'),
            'east_lapis_rotated': ifblock(51, 100, 7, 'minecraft:lapis_block', 'r37-je-lap'),
            'east_child_stones': (ifblock(51, 100, 8, 'minecraft:stone', 'r37-je-s1')
                                  and ifblock(51, 100, 9, 'minecraft:stone', 'r37-je-s2')
                                  and ifblock(51, 101, 7, 'minecraft:stone', 'r37-je-s3')),
            'east_unrotated_absent': ifblock(52, 100, 7, 'minecraft:air', 'r37-je-air'),
            'struct_reply': ('Generated structure "r19place:jig_struct" at 42, 100, 20'
                             in r_sa['reply']),
            'struct_anchor_gold': ifblock(42, 100, 20, 'minecraft:gold_block', 'r37-sa-gold'),
            'struct_anchor_diamond': ifblock(43, 100, 20, 'minecraft:diamond_block', 'r37-sa-dia'),
            'struct_child_emerald': ifblock(42, 100, 18, 'minecraft:emerald_block', 'r37-sa-em'),
            'struct_child_stones': (ifblock(41, 100, 17, 'minecraft:stone', 'r37-sa-s1')
                                    and ifblock(43, 100, 17, 'minecraft:stone', 'r37-sa-s2')),
            'plain_reply': ('Generated structure "r19place:jig_struct_plain" at 46, 100, 20'
                            in r_sp['reply']),
            'plain_gold': ifblock(47, 100, 20, 'minecraft:gold_block', 'r37-sp-gold'),
            'plain_diamond': ifblock(48, 100, 20, 'minecraft:diamond_block', 'r37-sp-dia'),
            'plain_child_emerald': ifblock(47, 100, 18, 'minecraft:emerald_block', 'r37-sp-em'),
        }
        # Real mod-jar jigsaw data (the-graveyard-fabric): altar structure (single piece,
        # 625 solid blocks, no jigsaw) and a small crypt (1,447 solid blocks, target jigsaw
        # 'graveyard:small_crypt' anchored at pos, final_state ladder). Heavy crypt start
        # room (6,949 solid blocks) / depth-6 crypt are not run here (command-time budget).
        gy = {'applicable': slug == 'the-graveyard-fabric'}
        if slug == 'the-graveyard-fabric':
            r_alt = run_cmd(bot, '/place structure graveyard:altar 10 100 44',
                            'Generated structure', timeout=15.0)
            time.sleep(0.35)
            r_sc = run_cmd(bot, '/place jigsaw graveyard:large_walled_graveyard/small_crypt_pool'
                           ' graveyard:small_crypt 1 30 100 44',
                           'Generated jigsaw at 30, 100, 44', timeout=15.0)
            time.sleep(0.35)
            gy.update({'altar_reply': r_alt['reply'][:300],
                       'small_crypt_reply': r_sc['reply'][:300]})
            gy['checks'] = {
                'altar_reply': ('Generated structure "graveyard:altar" at 10, 100, 44'
                                in r_alt['reply']),
                'altar_tg_deepslate': ifblock(10, 100, 45, 'graveyard:tg_deepslate', 'r37-alt-1'),
                'altar_cobbled_deepslate': ifblock(10, 100, 44, 'minecraft:cobbled_deepslate',
                                                   'r37-alt-2'),
                'altar_polished_slab': ifblock(11, 107, 46, 'minecraft:polished_deepslate_slab',
                                               'r37-alt-3'),
                'altar_dark_iron_trapdoor': ifblock(11, 104, 46, 'graveyard:dark_iron_trapdoor',
                                                    'r37-alt-4'),
                'altar_deepslate_bricks': ifblock(12, 101, 50, 'minecraft:deepslate_bricks',
                                                  'r37-alt-5'),
                'altar_pieces1': 'pieces=1,' in r_alt['reply'],
                'small_crypt_reply': 'Generated jigsaw at 30, 100, 44' in r_sc['reply'],
                'small_crypt_ladder_final': ifblock(30, 100, 44, 'minecraft:ladder', 'r37-sc-1'),
                'small_crypt_stone': ifblock(29, 99, 39, 'minecraft:stone', 'r37-sc-2'),
                'small_crypt_bricks': ifblock(29, 91, 39, 'minecraft:deepslate_bricks', 'r37-sc-3'),
                'small_crypt_basalt': ifblock(30, 90, 41, 'minecraft:basalt', 'r37-sc-4'),
                'small_crypt_pieces1': 'pieces=1,' in r_sc['reply'],
            }
        else:
            gy['checks'] = {'na': True}
        jg['checks'] = jg_checks
        jg['graveyard'] = gy
        pl['jigsaw_structure'] = jg
        pl.update({
            'usage': r_pu['reply'][:120], 'unknown_action': r_pb['reply'][:120],
            'feature': r_pf['reply'][:160], 'jigsaw': r_pj['reply'][:160],
            'structure': r_ps['reply'][:160], 'unknown_template': r_pt['reply'][:140],
            'not_loaded': r_pnl['reply'][:120], 'bad_rotation': r_prot['reply'][:120],
            'bad_mirror': r_pmir['reply'][:120], 'bad_integrity': r_pint['reply'][:120],
            'bad_seed': r_pseed['reply'][:120], 'bad_pos': r_ppos['reply'][:120],
            'scenarios': place_obs,
            'bad_nonstrict_reply': r_bad['reply'][:200],
            'bad_nonstrict_stone': bad_stone, 'bad_nonstrict_other_air': bad_air,
            'bad_strict_reply': r_strict['reply'][:140],
            'bad_strict_untouched_air': strict_air,
            'integrity_reply': r_int['reply'][:200], 'integrity_ok': int_ok,
            'integrity_kept': int_kept, 'integrity_dropped': int_dropped,
            'mod_template_checks': mod_checks,
        })
        all_scen = all(v['ok'] for v in place_obs.values())
        pl['checks'] = {
            'usage': 'Usage: /place' in r_pu['reply'],
            'unknown_action': 'Unknown place action: bogus' in r_pb['reply'],
            'feature_oak_generated': 'Generated feature "minecraft:oak" at 39, 175, 29' in r_pf['reply'],
            'feature_oak_readback': pf_readback,
            'jigsaw_unknown_pool': ('There is no template pool with type "r19place:nope"'
                                    in r_pj['reply']),
            'structure_unknown': ('There is no structure with type "r19place:nope"'
                                  in r_ps['reply']),
            'jigsaw_structure_all_ok': all(jg_checks.values()),
            'graveyard_real_structures': (all(gy['checks'].values())
                                          if gy['checks'] else True),
            'unknown_template': 'There is no template with id "r19place:nope"'
                                in r_pt['reply'],
            'not_loaded': 'That position is not loaded' in r_pnl['reply'],
            'bad_rotation': 'Invalid rotation: bad' in r_prot['reply'],
            'bad_mirror': 'Invalid mirror: bad' in r_pmir['reply'],
            'bad_integrity': 'Invalid integrity: 2.0' in r_pint['reply'],
            'bad_seed': 'Invalid seed: abc' in r_pseed['reply'],
            'bad_pos': 'Invalid position: abc 100 2' in r_ppos['reply'],
            'scenarios_all_ok': all_scen,
            'bad_nonstrict': ('Loaded template "r19place:place_bad" at 26, 100, 2'
                              in r_bad['reply']
                              and '1 block(s) skipped: unsupported block state'
                              in r_bad['reply'] and bad_stone and bad_air),
            'bad_strict': ('Failed to place template' in r_strict['reply']
                           and 'Loaded template' not in r_strict['reply'] and strict_air),
            'integrity': ('Loaded template "r19place:place_test" at 34, 100, 2'
                          in r_int['reply'] and 'dropped by integrity=0.5 (seed=42)'
                          in r_int['reply'] and int_ok and int_kept > 0 and int_dropped > 0),
            'mod_template': mod_ok,
        }
        place_state.update({'persisted_pos': [9, 100, 5, 'oak_stairs[facing=east]']})
        result['evidence']['server_place'] = pl
        check('server.place_command', all(pl['checks'].values()), pl)
        if slug == 'fish-of-thieves':
            check('server.place_mod_template', mod_ok, mod_checks)

        # 4e-bis. mod block item hand loop: /give mod block item (3) -> select hotbar ->
        # survival right-click (Use Item On) places the runtime block & consumes 1 item ->
        # survival START/STOP destroy -> item drop/pickup restores the count in the wire sync.
        hand_blocks = tgt.get('hand_blocks') or [
            b for b in tgt['blocks'] if b in tgt['items']]
        mb = {'applicable': bool(hand_blocks)}
        hand_ok = False
        break_ok = False
        placed_leave_pos = None
        if hand_blocks:
            block_id = hand_blocks[0]
            r_gm = run_cmd(bot, '/gamemode survival')
            mb['gamemode'] = r_gm['reply'][:180]
            st_give = len(bot.packets)
            r_give = run_cmd(bot, '/give %s %s 3' % (BOT_NAME, block_id), 'Gave 3')
            mb['give'] = r_give['reply'][:220]
            give_wire = decode_inventory_sync(bot.packets[st_give:])
            give_hits = [w for w in give_wire if w['mod_id']]
            mb['give_wire'] = give_hits[:4]
            hotbar_slot = None
            block_item_id = None
            give_count = 3
            if give_hits:
                block_item_id = give_hits[0]['item_id']
                give_count = give_hits[0]['count']
                w0 = give_hits[0]
                # 0x14 slot is the InventoryMenu slot (36..44 = hotbar 0..8); 0x6A is local.
                hotbar_slot = (w0['slot'] - 36) if w0['pid'] == 0x14 else w0['slot']
            mb['hotbar_slot'] = hotbar_slot
            mb['block_item_id'] = block_item_id
            mb['give_count'] = give_count
            placed = {}
            consumed_sync = []
            if hotbar_slot is not None and 0 <= hotbar_slot <= 8:
                bot.send(0x34, struct.pack('>h', hotbar_slot))
                time.sleep(0.2)
                st_place = len(bot.packets)
                bot.use_item_on(0, -60, 0, 1, 101)  # floor (0,-60,0) face UP -> (0,-59,0)
                # The server queues Block Update(0x08) on the tick flush (coalesced under
                # ASTRIUM_LITE), so poll up to 2.5s instead of assuming a fixed 0.6s window.
                seen_place = st_place
                place_updates = []
                place_deadline = time.monotonic() + 2.5
                while time.monotonic() < place_deadline:
                    time.sleep(0.1)
                    new_pkts = bot.packets[seen_place:]
                    for upd in decode_block_updates(new_pkts):
                        if upd['pos'] == [0, -59, 0]:
                            placed = {'x': 0, 'y': -59, 'z': 0, 'state': upd['state'],
                                      'pid': upd['pid']}
                            place_updates.append(upd)
                    for pkt in new_pkts:
                        if pkt[0] in (0x14, 0x12, 0x6A):
                            consumed_sync += decode_inventory_sync([pkt])
                    seen_place += len(new_pkts)
                    if placed and consumed_sync:
                        break
                mb['place_updates'] = place_updates[:8]
            mb['placed'] = placed
            mb['consumed_sync'] = [w for w in consumed_sync if w['mod_id']][:6]
            consumed_ok = any(w['mod_id'] and w['item_id'] == block_item_id
                              and w['count'] == give_count - 1 for w in consumed_sync)
            obs = run_cmd(bot, '/execute if block 0 -59 0 %s run say r21-hand-placed' % block_id,
                          'r21-hand-placed', timeout=5.0)
            mb['observe_placed'] = obs['reply'][:260]
            hand_ok = bool(placed.get('state', 0) > 0 and 'r21-hand-placed' in obs['reply']
                           and consumed_ok)
            # Break in survival (START + STOP); drop may be picked up in the same tick.
            st_brk = len(bot.packets)
            mine_mod_block(bot, (0, -59, 0), 102)
            def same_stack(w):
                return (hotbar_slot is not None and w['mod_id'] and w['item_id'] == block_item_id
                        and w['count'] == give_count
                        and w['slot'] == (hotbar_slot if w['pid'] == 0x6A else hotbar_slot + 36))

            broken, drops, pickup_sync, picked_ok, mb['pickup_wait_ms'] = wait_hand_pickup(
                bot, st_brk, (0, -59, 0), same_stack)
            broken_obs = run_cmd(bot, '/execute if block 0 -59 0 minecraft:air run say r21-broken-air',
                                 'r21-broken-air', timeout=5.0)
            mb['broken'] = broken
            mb['broken_observe'] = broken_obs['reply'][:240]
            mb['dropped_entities'] = drops[:6]
            mb['pickup_sync'] = [w for w in pickup_sync if w['mod_id']][:8]
            break_ok = bool(broken.get('state', -1) == 0
                            and 'r21-broken-air' in broken_obs['reply'] and picked_ok)
            # Leave a mod block placed in the world: the shutdown save must persist it via
            # the modblocks sidecar (placeholder air in the chunk NBT) and restore it on restart.
            try:
                bot.send(0x34, struct.pack('>h', hotbar_slot))
                time.sleep(0.15)
                # Spawn-area commands and random ticks may already occupy the
                # target. A rejected placement sends a non-air correction too.
                # Pick a verified empty pair, then require both the authoritative
                # block and a second item consumption before testing persistence.
                mb['leave_attempts'] = []
                mb['left_placed'] = {'pos': None, 'observed': False}
                for tx, ty, tz, seq in [(2, -60, 1, 105), (2, -60, -2, 106), (0, -60, 0, 107)]:
                    want_pos = (tx, ty + 1, tz)
                    pre = run_cmd(
                        bot, '/execute if block %d %d %d minecraft:air if block %d %d %d minecraft:air run say r18-space'
                        % (*want_pos, tx, ty + 2, tz), 'r18-space', timeout=3.0)
                    attempt = {'pos': list(want_pos), 'space': 'r18-space' in pre['reply']}
                    mb['leave_attempts'].append(attempt)
                    if not attempt['space']:
                        continue
                    st_leave = len(bot.packets)
                    bot.use_item_on(tx, ty, tz, 1, seq)
                    deadline = time.monotonic() + 2.5
                    consumed = updated = False
                    while time.monotonic() < deadline and not (updated and consumed):
                        time.sleep(0.08)
                        batch = bot.packets[st_leave:]
                        st_leave += len(batch)
                        updated |= any(tuple(u['pos']) == want_pos and u['state'] > 0
                                       for u in decode_block_updates(batch))
                        consumed |= any(w['item_id'] == block_item_id and w['count'] == give_count - 1
                                        for w in decode_inventory_sync(batch))
                    obs_leave = run_cmd(
                        bot, '/execute if block %d %d %d %s run say r18-left-placed'
                        % (*want_pos, block_id), 'r18-left-placed', timeout=4.0)
                    attempt.update({'observed': 'r18-left-placed' in obs_leave['reply'],
                                    'updated': updated, 'consumed': consumed,
                                    'reply': obs_leave['reply'][:180]})
                    mb['left_placed'] = attempt
                    if attempt['observed']:
                        placed_leave_pos = want_pos
                        break
                    if consumed:
                        break  # A missing block after consumption must fail this run.
            except Exception as leave_exc:  # noqa: BLE001
                mb['left_placed'] = {'pos': None, 'observed': False,
                                      'error': repr(leave_exc)}
            mb['leave_place_pos'] = list(placed_leave_pos) if placed_leave_pos else None
            r_gm2 = run_cmd(bot, '/gamemode creative')
            mb['gamemode_restore'] = r_gm2['reply'][:180]
        result['evidence']['mod_block_hand_loop'] = mb
        check('server.mod_block_hand_placement',
              hand_ok if hand_blocks else True,
              {k: mb.get(k) for k in ('hotbar_slot', 'block_item_id', 'placed',
                                      'consumed_sync', 'observe_placed', 'give',
                                      'hotbar_slot', 'give_wire')})
        leave_evidence = mb.get('left_placed', {})
        check('server.mod_block_before_save',
              all(leave_evidence.get(k) for k in ('observed', 'consumed', 'updated')) if hand_blocks else True,
              mb.get('leave_attempts', [leave_evidence]))
        check('server.mod_block_break_drop_pickup',
              break_ok if hand_blocks else True,
              {k: mb.get(k) for k in ('broken', 'broken_observe', 'dropped_entities',
                                      'pickup_sync')})

        # 4f-pre. target-declared vanilla setup commands (world preparation; not mod
        # command expectations; failures are checks, never silently ignored).
        pre_cmd_results = []
        for pre in tgt.get('pre_commands') or []:
            pcmd = pre if pre.startswith('/') else '/' + pre
            rr = run_cmd(bot, pcmd, timeout=25.0)
            rlow = (rr.get('reply') or '').lower()
            word = pcmd.split()[0].lower() if pcmd.split() else ''
            if word == '/fill':
                rr['ok'] = 'successfully filled' in rlow
            elif word == '/forceload' and ' add ' in (pcmd + ' '):
                rr['ok'] = 'force-loaded chunk' in rlow
            else:
                rr['ok'] = not any(m in rlow for m in (
                    'unknown command', 'too many blocks', 'usage:', 'invalid',
                    'error', 'failed', 'not loaded', 'not present'))
            pre_cmd_results.append(rr)
            print('[heavy-join] pre_command %s -> %s'
                  % (pcmd[:85], (rr.get('reply') or '')[:110]), flush=True)
        result['evidence']['pre_commands'] = pre_cmd_results
        check('content.pre_commands_ok',
              all(r['ok'] for r in pre_cmd_results) if pre_cmd_results else True,
              [(r['cmd'][:70], r['ok'], (r['reply'] or '')[:120])
               for r in pre_cmd_results])

        # 4f. mod commands (real command bridge: tree/help + execute)
        mod_commands = []
        cmd_expect = tgt.get('command_expect', {})
        for cmd in tgt['commands']:
            if cmd == 'horde trigger' and grave_home:
                move_observer(bot, (grave_home[0], 101., grave_home[2]))
            payloads_before = len(CUSTOM_PAYLOAD_EVIDENCE)
            packets_before = len(bot.packets)
            r = run_cmd(bot, '/' + cmd, timeout=10.0)
            # 该命令期间新到的自定义载荷（命令源玩家连接绑定后，Fabric
            # ServerPlayNetworking.send 会真实下发；/chronicle reset 正是这种静默成功命令）。
            new_payloads = CUSTOM_PAYLOAD_EVIDENCE[payloads_before:]
            # 该命令窗口内新到的 Add Entity(0x01) 帧（/horde trigger 真实生成原生生物）。
            new_add_entities = sum(1 for p in bot.packets[packets_before:] if p[0] == 0x01)
            exp = cmd_expect.get(cmd, 'registered')
            allow_silent = bool(exp == 'usable' and new_payloads)
            st, cls = classify_mod_command(r['reply'], exp, allow_silent)
            r['classification'] = cls
            r['state'] = st
            r['expect'] = exp
            r['side_effect_payloads'] = new_payloads
            r['side_effect_add_entities'] = new_add_entities
            r['explicit_failure'] = (st == 'registered_failure')
            r['partial_success'] = bool(
                ('spawned a graveyard horde' in r['reply'].lower()
                 or 'configurations reloaded' in r['reply'].lower())
                and r['explicit_failure'])
            if exp == 'usable':
                r['expect_met'] = (st == 'usable'
                                   and (bool(r['reply'].strip()) or bool(new_payloads)))
            else:
                r['expect_met'] = st not in ('unknown', 'no_reply')
            if cmd == 'horde trigger':
                # 严格侧效：/horde trigger 必须真实产生 >=1 个 Add Entity（原生生物生成），
                # 仅凭文字回执不算成功。
                r['side_effect_spawn_ok'] = new_add_entities >= 1
                r['expect_met'] = bool(r['expect_met']) and r['side_effect_spawn_ok']
                if grave_home:
                    move_observer(bot, grave_home)
            mod_commands.append(r)
        # 4f-bis. /forceload: real chunk loading + an honest failure for chunks that cannot load.
        # 只对命令真实存在时才检查（未实现时 probe 报 unknown_command，不伪造通过）。
        forceload = {}
        fl_query0 = run_cmd(bot, '/forceload query')
        forceload['query_initial'] = fl_query0['reply']
        if 'unknown command' not in (fl_query0['reply'] or '').lower():
            fl_add = run_cmd(bot, '/forceload add 0 0')
            fl_query1 = run_cmd(bot, '/forceload query')
            fl_remove = run_cmd(bot, '/forceload remove 0 0')
            fl_query2 = run_cmd(bot, '/forceload query')
            fl_far = run_cmd(bot, '/forceload add 900 900')
            forceload.update({
                'add': fl_add['reply'], 'query_after_add': fl_query1['reply'],
                'remove': fl_remove['reply'], 'query_after_remove': fl_query2['reply'],
                'add_far': fl_far['reply'],
            })
            check('content.forceload_add_loads_chunk',
                  'force-loaded chunk (0, 0)' in (fl_add['reply'] or '').lower(),
                  repr(fl_add['reply'])[:160])
            check('content.forceload_query_lists_it',
                  '(0, 0)' in (fl_query1['reply'] or ''),
                  repr(fl_query1['reply'])[:160])
            check('content.forceload_remove_works',
                  'removed force-load' in (fl_remove['reply'] or '').lower(),
                  repr(fl_remove['reply'])[:160])
            check('content.forceload_query_after_remove_empty',
                  '(0, 0)' not in (fl_query2['reply'] or ''),
                  repr(fl_query2['reply'])[:160])
            # flat fixture + worldgen disabled: the far chunk genuinely cannot load, so the
            # command must say so instead of claiming success.
            check('content.forceload_unloadable_chunk_fails_honestly',
                  'could not force-load' in (fl_far['reply'] or '').lower(),
                  repr(fl_far['reply'])[:160])
        result['evidence']['forceload'] = forceload

        # 4g. /mod-content (Java-registry report; only exists once ModContentBridge
        # registers it -- absent => vanilla "Unknown command", never faked here)
        mod_content = run_mod_content(bot, '')
        mod_content['all_mod_namespace_hits'] = {
            ns: mod_content['reply'].count(ns + ':') for ns in sorted(all_mod_ns)
            if (ns + ':') in mod_content['reply']}
        mod_content['section_hits'] = {
            g: mod_content['reply'].count(g) for g in
            ('minecraft:item', 'minecraft:block', 'minecraft:entity_type')}
        if mod_content['has_banner'] and mod_content.get('sections'):
            kind_filter = mod_content['sections'][0]['kind']
            mod_content['kind_filter'] = run_mod_content(bot, kind_filter)
        result['evidence']['mod_content'] = mod_content

        # 4h. mod items: wire sync + disk playerdata + reconnect reload.
        # Only meaningful when the target registers items.
        item_wire = {'given': len(mod_items), 'wire_ok': 0, 'ids': {}}
        reconnect_info = {'attempted': False, 'connected': False,
                          'disk_has_mod_items': False, 'reload_ok': False}
        if mod_items:
            item_wire['wire_ok'] = sum(1 for it in mod_items if it.get('wire_ok'))
            item_wire['ids'] = {it['id']: it.get('wire_item_id') for it in mod_items}
            expected_ids = {it['id']: it.get('wire_item_id') for it in mod_items
                            if it.get('wire_ok')}
            reconnect_info['attempted'] = True
            # Disconnect: native writes the playerdata .dat on leave.
            # Pre-disconnect inventory counts (a later round may have changed stack counts, e.g.
            # the mod-block hand loop gives +3 and picks the dropped item back up).
            # Latest per-item counts in wire order: 0x12 is full content, 0x14/0x6A are
            # single-slot updates (later frames overwrite earlier ones).
            pre_counts = {}
            for pkt in bot.packets:
                if pkt[0] in (0x12, 0x14, 0x6A):
                    for w in decode_inventory_sync([pkt]):
                        if w['mod_id']:
                            if w['count'] > 0:
                                pre_counts[w['item_id']] = w['count']
                            else:
                                pre_counts.pop(w['item_id'], None)
            reconnect_info['pre_counts'] = pre_counts
            saves_before = read_log(host_log).count('save uuid')
            try:
                bot.close()
            except Exception:  # noqa: BLE001
                pass
            saved = False
            for _ in range(50):
                if read_log(host_log).count('save uuid') > saves_before:
                    saved = True
                    break
                time.sleep(0.15)
            reconnect_info['saved'] = saved
            # Disk: gzip NBT playerdata must contain the mod item ids. The save log line is
            # emitted before the file is fully flushed/renamed, so poll briefly.
            disk_ids = {}
            dat_dir = world / 'playerdata'
            dat_files = []
            disk_debug = []
            for _ in range(40):
                dat_files = sorted(dat_dir.glob('*.dat')) if dat_dir.is_dir() else []
                disk_ids = {}
                for dat in dat_files:
                    try:
                        raw = dat.read_bytes()
                        try:
                            data = gzip.decompress(raw)
                        except Exception as gz_err:  # noqa: BLE001
                            data = raw
                            if len(disk_debug) < 4:
                                disk_debug.append({'iter': _, 'name': dat.name,
                                                   'raw': len(raw), 'gz_err': repr(gz_err)})
                        if len(disk_debug) < 4 and not disk_ids:
                            disk_debug.append({'iter': _, 'name': dat.name, 'raw': len(raw),
                                               'data': len(data),
                                               'has': {mid: (mid.encode('utf-8') in data)
                                                       for mid in expected_ids}})
                        for mid in expected_ids:
                            if mid.encode('utf-8') in data:
                                disk_ids[mid] = True
                    except Exception as read_err:  # noqa: BLE001
                        if len(disk_debug) < 4:
                            disk_debug.append({'iter': _, 'name': dat.name,
                                               'read_err': repr(read_err)})
                        continue
                if expected_ids and all(disk_ids.get(mid) for mid in expected_ids):
                    break
                time.sleep(0.15)
            reconnect_info['dat_files'] = [d.name for d in dat_files]
            reconnect_info['disk_dir'] = str(dat_dir)
            reconnect_info['disk_debug'] = disk_debug
            reconnect_info['disk_ids'] = disk_ids
            reconnect_info['disk_has_mod_items'] = bool(expected_ids) and all(
                disk_ids.get(mid) for mid in expected_ids)
            # Reconnect as the same player and read the join 0x12 content frame.
            bot2 = None
            attempts = []
            for attempt in range(4):
                cand = HeavyBot(port, 2, BOT_NAME, result, known_packs=known_packs)
                cand.name = BOT_NAME
                cand.start()
                end = time.monotonic() + 12
                while time.monotonic() < end:
                    if cand.ready.is_set() or cand.error is not None or not cand.is_alive():
                        break
                    time.sleep(0.05)
                att = {'attempt': attempt, 'state': cand.state, 'ready': cand.ready.is_set(),
                       'entity_id': cand.entity_id, 'error': cand.error,
                       'alive': cand.is_alive(), 'packets': len(cand.packets),
                       'pids': ['0x%02X' % p for p in cand.play_pids[:12]]}
                attempts.append(att)
                if cand.error is None and cand.state == 'play' and cand.entity_id is not None:
                    bot2 = cand
                    break
                reconnect_info['last_error'] = cand.error or ('state=%s' % cand.state)
                try:
                    cand.close()
                except Exception:  # noqa: BLE001
                    pass
                time.sleep(0.5)
            reconnect_info['attempts'] = attempts
            if bot2 is not None:
                bot = bot2
                reconnect_info['connected'] = True
                reconnect_info['entity_id'] = bot.entity_id
                # Initial join packets arrive over ~1s after Sync Position (the 0x12 content
                # frame is sent in the initial sequence); poll for it before decoding.
                for _ in range(60):
                    if any(p[0] == 0x12 for p in bot.packets):
                        break
                    time.sleep(0.1)
                time.sleep(0.3)
                raw_frames = []
                for pid_f, body_f, _rid_f in bot.packets:
                    if pid_f in (0x12, 0x14, 0x6A):
                        raw_frames.append({'pid': '0x%02X' % pid_f,
                                           'len': len(body_f),
                                           'hex': body_f[:160].hex()})
                reconnect_info['raw_inventory_frames'] = raw_frames[:8]
                reload_wire = decode_inventory_sync(bot.packets)
                reconnect_info['reload_all'] = [
                    {'pid': w['pid'], 'slot': w['slot'], 'count': w['count'],
                     'item_id': w['item_id'], 'added': w['added']}
                    for w in reload_wire if w['count'] > 0]
                mod_reload = [w for w in reload_wire if w['mod_id']]
                reloaded = {w['item_id']: w for w in mod_reload}
                reconnect_info['reload_items'] = [
                    {'slot': w['slot'], 'item_id': w['item_id'], 'count': w['count']}
                    for w in mod_reload]
                matched = {}
                for mid, give_id in expected_ids.items():
                    hit = reloaded.get(give_id) if give_id is not None else None
                    want = pre_counts.get(give_id, 1) if give_id is not None else 1
                    matched[mid] = bool(hit and hit['count'] == want)
                reconnect_info['reload_matched'] = matched
                reconnect_info['reload_ok'] = bool(expected_ids) and all(matched.values())
        result['evidence']['mod_item_wire'] = item_wire
        result['evidence']['mod_item_reconnect'] = reconnect_info

        content = {
            'mod_blocks': mod_blocks,
            'mod_items': mod_items,
            'mod_entities': mod_entities,
            'mod_commands': mod_commands,
            'mod_content': mod_content,
        }
        result['evidence']['content'] = content

        # ---- tri-state tallies (Unknown / Java-only / truly usable) ----
        usable_blocks = sum(1 for b in mod_blocks if b['state'] == 'usable')
        java_blocks = sum(1 for b in mod_blocks if b['state'] == 'java_only')
        recognized_blocks = usable_blocks + java_blocks
        usable_items = sum(1 for it in mod_items if it['state'] == 'usable')
        java_items = sum(1 for it in mod_items if it['state'] == 'java_only')
        recognized_items = usable_items + java_items
        usable_entities = sum(1 for e in mod_entities if e['state'] == 'usable')
        java_entities = sum(1 for e in mod_entities if e['state'] == 'java_only')
        recognized_entities = usable_entities + java_entities
        registered_commands = sum(1 for c in mod_commands
                                  if c['state'] not in ('unknown', 'no_reply'))
        usable_commands = sum(1 for c in mod_commands if c['state'] == 'usable')
        explicit_fail_commands = sum(1 for c in mod_commands
                                     if c['state'] == 'registered_failure')
        expect_total = len(mod_commands)
        expect_met = sum(1 for c in mod_commands if c['expect_met'])
        expects_usable_cmd = any(e == 'usable' for e in cmd_expect.values())

        # ---- /help evidence: command count + whether mod command names appear ----
        help_reply = baseline['help']['reply']
        m_help = re.search(r'Available commands \((\d+)\)', help_reply)
        help_tokens = {t: (t in help_reply.lower()) for t in sorted(set(MOD_CMD_TOKENS))}
        help_info = {
            'available_count': int(m_help.group(1)) if m_help else None,
            'mod_tokens': help_tokens,
            'any_mod_token': any(help_tokens.values()),
            'reply_head': help_reply[:400],
        }
        result['evidence']['help'] = help_info

        result['evidence']['content_summary'] = {
            # round1 aliases (kept for continuity with the baseline document)
            'blocks_total': len(mod_blocks), 'blocks_visible': usable_blocks,
            'items_total': len(mod_items), 'items_visible': usable_items,
            'entities_total': len(mod_entities), 'entities_visible': usable_entities,
            'commands_total': len(mod_commands), 'commands_registered': registered_commands,
            # round2 tri-state
            'tri_state': {
                'blocks': {'usable': usable_blocks, 'java_only': java_blocks,
                           'unknown': len(mod_blocks) - recognized_blocks,
                           'total': len(mod_blocks)},
                'items': {'usable': usable_items, 'java_only': java_items,
                          'unknown': len(mod_items) - recognized_items,
                          'total': len(mod_items)},
                'entities': {'usable': usable_entities, 'java_only': java_entities,
                             'unknown': len(mod_entities) - recognized_entities,
                             'total': len(mod_entities)},
                'commands': {'usable': usable_commands, 'registered': registered_commands,
                             'explicit_failure': explicit_fail_commands,
                             'unknown': len(mod_commands) - registered_commands,
                             'total': len(mod_commands)},
            },
            'commands_expectations': {
                'total': expect_total, 'met': expect_met,
                'expects_usable': expects_usable_cmd,
                'per_command': [
                    {'cmd': c['cmd'], 'expect': c['expect'], 'state': c['state'],
                     'classification': c['classification'],
                     'expect_met': c['expect_met'],
                     'explicit_failure': c['explicit_failure'],
                     'partial_success': c.get('partial_success', False),
                     'reply': c['reply'][:240]}
                    for c in mod_commands],
            },
            'mod_content': {
                'has_banner': mod_content['has_banner'],
                'unknown_command': mod_content['unknown_command'],
                'sections': mod_content.get('sections', []),
                'entries_count': mod_content.get('entries_count', 0),
                'all_mod_namespace_hits': mod_content['all_mod_namespace_hits'],
                'section_hits': mod_content['section_hits'],
            },
            'help': help_info,
            'applicable': {'blocks': bool(mod_blocks), 'items': bool(mod_items),
                           'entities': bool(mod_entities),
                           'commands': bool(mod_commands),
                           'command_tree': bool(expected_cmd_tokens)},
            'registry_data_mod_entries': reg['mod_namespace_entry_count'],
            'update_tags_mod_namespaces': tags_mod_tokens,
            'command_tree_mod_tokens': tree_info['mod_tokens'],
        }
        # ---- old baseline checks (kept; "usable" world-layer meaning) ----
        # N/A probes (mod registers no such content kind) pass instead of failing.
        check('content.mod_blocks_visible',
              usable_blocks > 0 if mod_blocks else True,
              '%d/%d (java_only=%d)' % (usable_blocks, len(mod_blocks), java_blocks))
        check('content.mod_items_visible',
              usable_items > 0 if mod_items else True,
              '%d/%d (java_only=%d)' % (usable_items, len(mod_items), java_items))
        check('content.mod_entities_visible',
              usable_entities > 0 if mod_entities else True,
              '%d/%d (java_only=%d)' % (usable_entities, len(mod_entities), java_entities))
        check('content.mod_commands_registered',
              registered_commands > 0 if mod_commands else True,
              '%d/%d (usable=%d explicit_failure=%d)' % (
                  registered_commands, len(mod_commands), usable_commands,
                  explicit_fail_commands))
        # ---- round2 bridge checks (Java-only / real command bridge) ----
        check('content.mod_content_command_works', mod_content['has_banner'],
              'cmd=/mod-content unknown=%s sections=%s' % (
                  mod_content['unknown_command'], mod_content.get('sections')))
        check('content.mod_blocks_recognized',
              recognized_blocks == len(mod_blocks) if mod_blocks else True,
              'recognized=%d/%d (usable=%d java_only=%d unknown=%d)' % (
                  recognized_blocks, len(mod_blocks), usable_blocks, java_blocks,
                  len(mod_blocks) - recognized_blocks))
        check('content.mod_items_recognized',
              recognized_items == len(mod_items) if mod_items else True,
              'recognized=%d/%d (usable=%d java_only=%d unknown=%d)' % (
                  recognized_items, len(mod_items), usable_items, java_items,
                  len(mod_items) - recognized_items))
        usable_entity_rows = [e for e in mod_entities if e['state'] == 'usable']
        check('content.mod_entities_add_entity_matched',
              all(e.get('add_entity_matched') for e in usable_entity_rows)
              if mod_entities else True,
              'matched=%d/%d' % (
                  sum(1 for e in usable_entity_rows if e.get('add_entity_matched')),
                  len(usable_entity_rows)))
        check('content.mod_entities_runtime_type_id',
              all(e.get('runtime_type_ok') for e in usable_entity_rows)
              if mod_entities else True,
              'types=%s (vanilla_count=%d)' % (
                  [(e['id'], e.get('add_entity_type')) for e in mod_entities],
                  VANILLA_ENTITY_TYPE_COUNT))
        # Round 51: mod entity attributes from Fabric DefaultAttributes show up in the
        # world-layer boundary text (graveyard ghoul: 30 HP, 4.0 attack damage).
        if slug == 'the-graveyard-fabric':
            mc_reply = mod_content['reply']
            attr_expect = {
                'graveyard:ghoul': 'max_health=20.0 attack_damage=4.0',
                'graveyard:ghouling': 'max_health=50.0 attack_damage=6.5',
                'graveyard:lich': 'max_health=400.0 attack_damage=30.0',
            }
            attr_missing = [k for k, v in attr_expect.items()
                            if (k + ' [minecraft:entity_type]') not in mc_reply
                            or v not in mc_reply]
            check('content.mod_entities_real_attributes', not attr_missing,
                  'Fabric DefaultAttributes -> /mod-content boundary: expected %s missing=%s'
                  % (attr_expect, attr_missing))
        check('content.mod_items_wire_synced',
              item_wire['wire_ok'] == len(mod_items) if mod_items else True,
              'wire_ok=%d/%d ids=%s' % (item_wire['wire_ok'], len(mod_items),
                                        item_wire['ids']))
        check('content.mod_items_disk_persisted',
              reconnect_info['disk_has_mod_items'] if mod_items else True,
              'disk=%s dat_files=%s' % (
                  reconnect_info.get('disk_ids'), reconnect_info.get('dat_files')))
        check('content.mod_items_reload_visible',
              reconnect_info['reload_ok'] if mod_items else True,
              'connected=%s reload=%s matched=%s' % (
                  reconnect_info.get('connected'), reconnect_info.get('reload_items'),
                  reconnect_info.get('reload_matched')))
        check('content.mod_entities_recognized',
              recognized_entities == len(mod_entities) if mod_entities else True,
              'recognized=%d/%d (usable=%d java_only=%d unknown=%d)' % (
                  recognized_entities, len(mod_entities), usable_entities,
                  java_entities, len(mod_entities) - recognized_entities))
        check('content.command_expectations_met',
              expect_met == expect_total,
              '%d/%d %s' % (expect_met, expect_total,
                            [(c['cmd'], c['expect'], c['state']) for c in mod_commands
                             if not c['expect_met']]))
        check('content.mod_commands_usable',
              usable_commands > 0 if expects_usable_cmd else True,
              'usable=%d expected_usable=%s' % (usable_commands, expects_usable_cmd))

        # ---- 4j. /setidletimeout: threshold replies + real 1-minute idle kick (fish) ----
        idle = {'attempted': True}
        r_it5 = run_cmd(bot, '/setidletimeout 5',
                        'The player idle timeout is now 5 minute(s)', timeout=5.0)
        r_it0 = run_cmd(bot, '/setidletimeout 0',
                        'The player idle timeout is now disabled', timeout=5.0)
        r_it_bad = run_cmd(bot, '/setidletimeout abc')
        r_it_neg = run_cmd(bot, '/setidletimeout -1')
        idle.update({'set5': r_it5['reply'][:160], 'set0': r_it0['reply'][:160],
                     'bad': r_it_bad['reply'][:160], 'neg': r_it_neg['reply'][:160]})
        idle['checks'] = {
            'set5_reply': 'The player idle timeout is now 5 minute(s)' in r_it5['reply'],
            'set0_reply': 'The player idle timeout is now disabled' in r_it0['reply'],
            'invalid_rejected': 'Invalid minutes: abc' in r_it_bad['reply'],
            'negative_rejected': 'Invalid minutes: -1' in r_it_neg['reply'],
        }
        idle['idle_kick'] = {'applicable': slug == 'fish-of-thieves'}
        if slug == 'fish-of-thieves':
            r_one = run_cmd(bot, '/setidletimeout 1',
                            'The player idle timeout is now 1 minute(s)', timeout=5.0)
            idle['set1'] = r_one['reply'][:160]
            wait_deadline = time.monotonic() + 95
            while time.monotonic() < wait_deadline and not bot.kicked and bot.is_alive():
                time.sleep(0.25)
            ik = idle['idle_kick']
            ik['kicked'] = bool(bot.kicked)
            ik['disconnect_reason'] = (bot.server_disconnect or '')[:200]
            ik['reason_ok'] = 'You have been idle for too long!' in (bot.server_disconnect or '')
            ik['waited_s'] = round(95 - (wait_deadline - time.monotonic()), 1)
            try:
                bot.close()
            except Exception:  # noqa: BLE001
                pass
            time.sleep(0.6)
            b_idle = None
            for attempt in range(6):
                cand = HeavyBot(port, 2, BOT_NAME, result, known_packs=known_packs)
                cand.name = BOT_NAME
                cand.start()
                end = time.monotonic() + 15
                while time.monotonic() < end:
                    if cand.ready.is_set() or cand.error is not None or not cand.is_alive():
                        break
                    time.sleep(0.05)
                if cand.error is None and cand.state == 'play' and cand.entity_id is not None:
                    b_idle = cand
                    break
                try:
                    cand.close()
                except Exception:  # noqa: BLE001
                    pass
                time.sleep(0.5)
            ik['rejoin_ok'] = b_idle is not None
            if b_idle is not None:
                r_back0 = run_cmd(b_idle, '/setidletimeout 0',
                                  'The player idle timeout is now disabled', timeout=5.0)
                ik['rejoin_disable_reply'] = r_back0['reply'][:160]
                bot = b_idle  # section 5 /stop uses the reconnected bot
            else:
                ik['rejoin_error'] = 'could not rejoin after idle kick'
        result['evidence']['server_idle'] = idle
        check('server.setidletimeout_command', all(idle['checks'].values()), idle)
        ik_done = idle['idle_kick']
        ik_ok = bool(ik_done.get('kicked') and ik_done.get('reason_ok')
                     and ik_done.get('rejoin_ok'))
        check('server.idle_kick', ik_ok if slug == 'fish-of-thieves' else True, ik_done)

        # 4b-sexies-ter. Real block loot tables (round 36; after the hand loop so the
        # inventory changes from /give + /loot give cannot perturb the hotbar-slot heuristic).
        # diamond_block + mod jar block tables (fish coconut_sapling / big-globe
        # budding_quartz / potted_charred_sapling) drive /loot give and /setblock destroy.
        lb = {'attempted': True}
        emerald_id = fp.item_id('EMERALD')
        st_lb = len(bot.packets)
        r_lb_give = run_cmd(bot, '/loot give %s minecraft:blocks/diamond_block' % BOT_NAME,
                            'from loot table minecraft:blocks/diamond_block', timeout=5.0)
        time.sleep(0.35)
        lb_wire = decode_inventory_sync(bot.packets[st_lb:])
        em_hits = [w for w in lb_wire if w['item_id'] == emerald_id]
        r_set = run_cmd(bot, '/setblock 33 100 3 minecraft:diamond_block',
                        'Changed the block at 33, 100, 3', timeout=5.0)
        time.sleep(0.25)
        st_des = len(bot.packets)
        r_des = run_cmd(bot, '/setblock 33 100 3 minecraft:air destroy',
                        'Changed the block at 33, 100, 3', timeout=5.0)
        time.sleep(1.1)
        des_adds = []
        for pkt in bot.packets[st_des:]:
            if pkt[0] == 0x01:
                ae = parse_add_entity(pkt[1])
                if (ae and ae['type'] == 71 and abs(ae['x'] - 33.5) <= 2.5
                        and abs(ae['z'] - 3.5) <= 2.5 and abs(ae['y'] - 100.5) <= 2.5):
                    des_adds.append(ae)
        r_air = run_cmd(bot, '/execute if block 33 100 3 minecraft:air run say r36-destroyed-air',
                        'r36-destroyed-air', timeout=5.0)
        # minecraft:block entries: block id -> its item form (emerald_block + gold_block).
        st_be = len(bot.packets)
        r_be = run_cmd(bot, '/loot give %s r19probe:blocks/block_entry_test' % BOT_NAME,
                       'from loot table r19probe:blocks/block_entry_test', timeout=5.0)
        time.sleep(0.35)
        be_wire = decode_inventory_sync(bot.packets[st_be:])
        emb_ids = [w for w in be_wire if w['item_id'] == fp.item_id('EMERALD_BLOCK')]
        gold_ids = [w for w in be_wire if w['item_id'] == fp.item_id('GOLD_BLOCK')]
        lb.update({
            'block_entry_reply': r_be['reply'][:240],
            'block_entry_emerald_block': emb_ids[:3],
            'block_entry_gold_block': gold_ids[:3],
            'give_reply': r_lb_give['reply'][:260], 'emerald_wire': em_hits[:4],
            'set_reply': r_set['reply'][:160], 'destroy_reply': r_des['reply'][:200],
            'destroy_add_entities': des_adds[:6],
            'destroy_air': 'r36-destroyed-air' in r_air['reply'],
        })
        lb['checks'] = {
            'give_reply': ('Gave 2 item stack(s) (3 item(s)) from loot table '
                           'minecraft:blocks/diamond_block' in r_lb_give['reply']),
            'give_emerald': bool(em_hits),
            'destroy_set': 'Changed the block at 33, 100, 3' in r_set['reply'],
            'destroy_reply': 'Changed the block at 33, 100, 3' in r_des['reply'],
            'destroy_two_stacks': len(des_adds) >= 2,
            'destroy_air': 'r36-destroyed-air' in r_air['reply'],
            'block_entry_reply': ('Gave 2 item stack(s) (2 item(s)) from loot table '
                                  'r19probe:blocks/block_entry_test' in r_be['reply']),
            'block_entry_items': bool(emb_ids) and bool(gold_ids),
        }

        # Mod jar block tables: minecraft:block entries resolve to runtime mod items.
        mod_block_table = {'applicable': slug in ('fish-of-thieves', 'big-globe')}
        if slug == 'fish-of-thieves':
            st_g = len(bot.packets)
            r_g = run_cmd(bot, '/give %s fishofthieves:coconut 1' % BOT_NAME, 'Gave 1',
                          timeout=5.0)
            time.sleep(0.35)
            g_wire = decode_inventory_sync(bot.packets[st_g:])
            coconut_id = next((w['item_id'] for w in g_wire if w['mod_id']), None)
            st_l = len(bot.packets)
            r_l = run_cmd(bot, '/loot give %s fishofthieves:blocks/coconut_sapling' % BOT_NAME,
                          'from loot table fishofthieves:blocks/coconut_sapling', timeout=5.0)
            time.sleep(0.35)
            l_wire = decode_inventory_sync(bot.packets[st_l:])
            hit = [w for w in l_wire if w['mod_id'] and w['item_id'] == coconut_id]
            mod_block_table.update({
                'table': 'fishofthieves:blocks/coconut_sapling',
                'expected_item': 'fishofthieves:coconut',
                'coconut_id': coconut_id, 'give_reply': r_l['reply'][:240], 'hits': hit[:4],
                'give_probe_reply': r_g['reply'][:120],
            })
            mod_block_table['checks'] = {
                'coconut_id': coconut_id is not None,
                'loot_reply': ('from loot table fishofthieves:blocks/coconut_sapling'
                               in r_l['reply']),
                'loot_dropped_coconut': bool(hit),
            }
        elif slug == 'big-globe':
            st_g = len(bot.packets)
            r_g = run_cmd(bot, '/give %s bigglobe:rough_quartz 1' % BOT_NAME, 'Gave 1',
                          timeout=5.0)
            time.sleep(0.35)
            g_wire = decode_inventory_sync(bot.packets[st_g:])
            rq_id = next((w['item_id'] for w in g_wire if w['mod_id']), None)
            st_l = len(bot.packets)
            r_l = run_cmd(bot, '/loot give %s bigglobe:blocks/budding_quartz' % BOT_NAME,
                          'from loot table bigglobe:blocks/budding_quartz', timeout=5.0)
            time.sleep(0.35)
            l_wire = decode_inventory_sync(bot.packets[st_l:])
            hit = [w for w in l_wire if w['mod_id'] and w['item_id'] == rq_id]
            r_ps = run_cmd(bot, '/setblock 34 100 3 bigglobe:potted_charred_sapling',
                           'Changed the block at 34, 100, 3', timeout=5.0)
            time.sleep(0.25)
            r_pp = run_cmd(bot, '/execute if block 34 100 3 bigglobe:potted_charred_sapling'
                           ' run say r36-potted-present', 'r36-potted-present', timeout=5.0)
            st_pd = len(bot.packets)
            r_pd = run_cmd(bot, '/setblock 34 100 3 minecraft:air destroy',
                           'Changed the block at 34, 100, 3', timeout=5.0)
            time.sleep(1.1)
            pd_adds = []
            pd_all = []
            for pkt in bot.packets[st_pd:]:
                if pkt[0] == 0x01:
                    ae = parse_add_entity(pkt[1])
                    if ae:
                        pd_all.append(ae)
                        if (ae['type'] == 71 and abs(ae['x'] - 34.5) <= 2.5
                                and abs(ae['z'] - 3.5) <= 2.5 and abs(ae['y'] - 100.5) <= 2.5):
                            pd_adds.append(ae)
            mod_block_table.update({
                'table': 'bigglobe:blocks/budding_quartz',
                'expected_item': 'bigglobe:rough_quartz',
                'rough_quartz_id': rq_id, 'give_reply': r_l['reply'][:240], 'hits': hit[:4],
                'potted_set_reply': r_ps['reply'][:200],
                'potted_destroy_reply': r_pd['reply'][:200],
                'potted_add_entities': pd_adds[:6],
                'potted_present_reply': r_pp['reply'][:140],
                'potted_all_add_entities': pd_all[:8],
            })
            mod_block_table['checks'] = {
                'rough_quartz_id': rq_id is not None,
                'loot_reply': ('from loot table bigglobe:blocks/budding_quartz'
                               in r_l['reply']),
                'loot_dropped_rough_quartz': bool(hit),
                'potted_set': 'Changed the block at 34, 100, 3' in r_ps['reply'],
                'potted_present': 'r36-potted-present' in r_pp['reply'],
                'potted_destroy_two_stacks': len(pd_adds) >= 2,
            }
        else:
            mod_block_table['checks'] = {'na': True}
        lb['mod_block_table'] = mod_block_table
        result['evidence']['server_loot_block_tables'] = lb
        check('server.loot_block_tables', all(lb['checks'].values()), lb)
        check('server.loot_mod_block_tables',
              all(mod_block_table['checks'].values()) if mod_block_table.get('checks') else True,
              mod_block_table)

        # 4b-sexies-quater. Survival hand-break -> real block loot table (round 31):
        # big-globe:budding_quartz's table drops bigglobe:rough_quartz; breaking it by hand
        # in survival must spawn that drop and the pickup must yield rough_quartz, not the
        # block's own item (the old native path dropped state -> same-name item).
        hb = {'applicable': slug == 'big-globe'}
        if hb['applicable']:
            run_cmd(bot, '/gamemode creative', 'game mode to Creative mode')
            run_cmd(bot, '/clear HeavyProbe', 'Cleared')
            time.sleep(0.3)
            st_rq = len(bot.packets)
            r_give_rq = run_cmd(bot, '/give HeavyProbe bigglobe:rough_quartz 1', 'Gave 1',
                                timeout=5.0)
            time.sleep(0.35)
            rq_wire = [w for w in decode_inventory_sync(bot.packets[st_rq:])
                       if w['item_id'] > 0 and w['count'] >= 1]
            rq_id = rq_wire[0]['item_id'] if rq_wire else None
            run_cmd(bot, '/clear HeavyProbe', 'Cleared')
            time.sleep(0.35)
            r_gm2 = run_cmd(bot, '/gamemode survival', 'game mode to Survival mode')
            time.sleep(0.35)
            st_g = len(bot.packets)
            r_give_bq = run_cmd(bot, '/give HeavyProbe bigglobe:budding_quartz 2', 'Gave 2',
                                timeout=5.0)
            time.sleep(0.35)
            give_wire = decode_inventory_sync(bot.packets[st_g:])
            bq_hits = [w for w in give_wire if w['item_id'] > 0]
            bq_id = bq_hits[0]['item_id'] if bq_hits else None
            slot = None
            if bq_hits:
                w0 = bq_hits[0]
                slot = (w0['slot'] - 36) if w0['pid'] == 0x14 else w0['slot']
            hb.update({'rough_quartz_id': rq_id, 'budding_quartz_id': bq_id,
                       'rq_give_reply': r_give_rq['reply'][:140],
                       'give_reply': r_give_bq['reply'][:180],
                       'hotbar_slot': slot, 'gamemode': r_gm2['reply'][:140]})
            placed = {}
            consumed = []
            if slot is not None and 0 <= slot <= 8:
                bot.send(0x34, struct.pack('>h', slot))
                time.sleep(0.2)
                st_p = len(bot.packets)
                bot.use_item_on(1, -60, 1, 1, 201)
                deadline = time.monotonic() + 2.5
                seen = st_p
                while time.monotonic() < deadline:
                    time.sleep(0.1)
                    newp = bot.packets[seen:]
                    for upd in decode_block_updates(newp):
                        if upd['pos'] == [1, -59, 1]:
                            placed = {'x': 1, 'y': -59, 'z': 1, 'state': upd['state']}
                    for pkt in newp:
                        if pkt[0] in (0x14, 0x12, 0x6A):
                            consumed += decode_inventory_sync([pkt])
                    seen += len(newp)
                    if placed and consumed:
                        break
            obs = run_cmd(bot, '/execute if block 1 -59 1 bigglobe:budding_quartz'
                          ' run say r38-placed-bq', 'r38-placed-bq', timeout=5.0)
            hb['placed'] = placed
            hb['observe_placed'] = obs['reply'][:180]
            st_d = len(bot.packets)
            mine_mod_block(bot, (1, -59, 1), 202)
            _, drops, syncs, _, hb['pickup_wait_ms'] = wait_hand_pickup(
                bot, st_d, (1, -59, 1),
                lambda w: w['item_id'] == rq_id and w['count'] > 0, require_drop=True)
            broken_obs = run_cmd(bot, '/execute if block 1 -59 1 minecraft:air'
                                 ' run say r38-broken-air', 'r38-broken-air', timeout=5.0)
            bq_after = [w for w in syncs if w['item_id'] == bq_id and w['count'] > 0]
            rq_after = [w for w in syncs if w['item_id'] == rq_id and w['count'] > 0]
            hb.update({'drops': drops[:5], 'sync_bq': bq_after[:5], 'sync_rq': rq_after[:5],
                       'broken_observe': broken_obs['reply'][:140]})
            hb['checks'] = {
                'rough_quartz_id': rq_id is not None,
                'budding_quartz_id': bq_id is not None,
                'give': 'Gave 2' in r_give_bq['reply'],
                'placed': bool(placed) and 'r38-placed-bq' in obs['reply'],
                'broken_air': 'r38-broken-air' in broken_obs['reply'],
                'drop_item_entity': bool(drops),
                'picked_rough_quartz': bool(rq_after),
                'not_own_item_regained': not any(w['count'] >= 2 for w in bq_after),
            }
        else:
            hb['checks'] = {'na': True}
        result['evidence']['server_hand_break_block_loot'] = hb
        check('server.hand_break_block_loot', all(hb['checks'].values()), hb)

        # 4b-sexies-quater-bis. Round 34: mod block multi-state + real block properties +
        # block_state_property / match_tool(shears) loot conditions (big-globe only).
        #  * bigglobe:rock has 12 real states (rocks 1..6 x waterlogged); its loot table
        #    set_count is gated by block_state_property rocks=1/2/3/... -> breaking
        #    rock[rocks=3,waterlogged=false] must drop 3x bigglobe:rock (count 3), and
        #    rock[rocks=1,...] must drop 1x. /execute if block ns:block[props] checks the
        #    exact state; without props it matches any variant of that mod block.
        #  * bigglobe:charred_grass table uses match_tool items=[minecraft:shears] (first
        #    alternative): breaking it while holding shears drops bigglobe:charred_grass.
        ms = {'applicable': slug == 'big-globe'}
        if ms['applicable']:
            run_cmd(bot, '/gamemode creative', 'game mode to Creative mode')
            run_cmd(bot, '/clear HeavyProbe', 'Cleared')
            time.sleep(0.3)

            def learn_item(item_id, cmd):
                st_i = len(bot.packets)
                r = run_cmd(bot, '/give HeavyProbe %s 1' % item_id, 'Gave 1', timeout=5.0)
                time.sleep(0.3)
                ws = [w for w in decode_inventory_sync(bot.packets[st_i:])
                      if w['item_id'] > 0]
                rid = ws[0]['item_id'] if ws else None
                run_cmd(bot, '/clear HeavyProbe', 'Cleared')
                time.sleep(0.25)
                return rid, r['reply'][:120]

            rock_id, rock_give = learn_item('bigglobe:rock', 'give rock')
            grass_id, grass_give = learn_item('bigglobe:charred_grass', 'give grass')
            # --- multi-state placement + exact property matching ---
            r_set3 = run_cmd(bot, '/setblock 3 -57 0 bigglobe:rock[rocks=3,waterlogged=false]',
                             'Changed the block at 3, -57, 0', timeout=5.0)
            time.sleep(0.25)
            r_if3 = run_cmd(bot, '/execute if block 3 -57 0 bigglobe:rock[rocks=3,waterlogged=false]'
                            ' run say r42-rock3', 'r42-rock3', timeout=5.0)
            r_if1 = run_cmd(bot, '/execute if block 3 -57 0 bigglobe:rock[rocks=1,waterlogged=false]'
                            ' run say r42-rock1-exact', 'r42-rock1-exact', timeout=5.0)
            r_ifany = run_cmd(bot, '/execute if block 3 -57 0 bigglobe:rock run say r42-rock-any',
                              'r42-rock-any', timeout=5.0)
            r_setw = run_cmd(bot, '/setblock 3 -57 2 bigglobe:rock[rocks=6,waterlogged=true]',
                             'Changed the block at 3, -57, 2', timeout=5.0)
            time.sleep(0.25)
            r_ifw = run_cmd(bot, '/execute if block 3 -57 2 bigglobe:rock[rocks=6,waterlogged=true]'
                            ' run say r42-rock6w', 'r42-rock6w', timeout=5.0)
            # --- round 47: real vanilla-class state schema on mod blocks ---
            # charred_stairs is a shadow StairBlock (80 real states); charred_log is a
            # RotatedPillarBlock (axis, default y); charred_door is a DoorBlock (64 states,
            # default facing=north,half=lower,hinge=left,open=false,powered=false).
            r_st = run_cmd(bot, '/setblock 5 -57 0 bigglobe:charred_stairs[facing=east,half=top,'
                            'shape=outer_right,waterlogged=true]',
                           'Changed the block at 5, -57, 0', timeout=5.0)
            time.sleep(0.25)
            r_st_ok = run_cmd(bot, '/execute if block 5 -57 0 bigglobe:charred_stairs[facing=east,'
                              'half=top,shape=outer_right,waterlogged=true] run say r47-stair-exact',
                              'r47-stair-exact', timeout=5.0)
            r_st_bad = run_cmd(bot, '/execute if block 5 -57 0 bigglobe:charred_stairs[facing=east,'
                               'half=top,shape=straight,waterlogged=true] run say r47-stair-bad',
                               'r47-stair-bad', timeout=5.0)
            r_st_any = run_cmd(bot, '/execute if block 5 -57 0 bigglobe:charred_stairs'
                               ' run say r47-stair-any', 'r47-stair-any', timeout=5.0)
            r_lg = run_cmd(bot, '/setblock 5 -57 2 bigglobe:charred_log',
                           'Changed the block at 5, -57, 2', timeout=5.0)
            time.sleep(0.25)
            r_lg_ok = run_cmd(bot, '/execute if block 5 -57 2 bigglobe:charred_log[axis=y]'
                              ' run say r47-log-default', 'r47-log-default', timeout=5.0)
            r_lg_bad = run_cmd(bot, '/execute if block 5 -57 2 bigglobe:charred_log[axis=x]'
                               ' run say r47-log-bad', 'r47-log-bad', timeout=5.0)
            r_dr = run_cmd(bot, '/setblock 5 -57 4 bigglobe:charred_door',
                           'Changed the block at 5, -57, 4', timeout=5.0)
            time.sleep(0.25)
            r_dr_ok = run_cmd(bot, '/execute if block 5 -57 4 bigglobe:charred_door[facing=north,'
                              'half=lower,hinge=left,open=false,powered=false] run say r47-door-default',
                              'r47-door-default', timeout=5.0)
            try:
                _hlog = (out / 'host.log').read_text(encoding='utf-8', errors='replace')
                _mm = re.search(r'\[block-states\] mirrored blocks=(\d+) with_variants=(\d+) '
                                r'extra_states=(\d+)', _hlog)
                mirror = ({'blocks': int(_mm.group(1)), 'variants': int(_mm.group(2)),
                           'extra_states': int(_mm.group(3))} if _mm else None)
            except Exception:
                mirror = None
            # --- survival hand-break: block_state_property rocks=3 -> 3x rock ---
            run_cmd(bot, '/gamemode survival', 'game mode to Survival mode')
            time.sleep(0.35)
            st_rb = len(bot.packets)
            mine_mod_block(bot, (3, -57, 0), 301)
            rb_adds, rb_meta, rb_ok, rb_ms = wait_block_drop(
                bot, st_rb, (3, -57, 0), rock_id, 3)
            r_rb_air = run_cmd(bot, '/execute if block 3 -57 0 minecraft:air run say r42-rb-air',
                               'r42-rb-air', timeout=5.0)
            # --- match_tool shears: charred_grass -> charred_grass ---
            run_cmd(bot, '/gamemode creative', 'game mode to Creative mode')
            time.sleep(0.3)
            r_cg = run_cmd(bot, '/setblock 4 -57 0 bigglobe:charred_grass',
                           'Changed the block at 4, -57, 0', timeout=5.0)
            time.sleep(0.25)
            st_sh = len(bot.packets)
            r_sh = run_cmd(bot, '/give HeavyProbe minecraft:shears 1', 'Gave 1', timeout=5.0)
            time.sleep(0.35)
            sh_slot = None
            for w in decode_inventory_sync(bot.packets[st_sh:]):
                if w['item_id'] > 0:
                    sh_slot = (w['slot'] - 36) if w['pid'] == 0x14 else w['slot']
                    break
            if sh_slot is not None and 0 <= sh_slot <= 8:
                bot.send(0x34, struct.pack('>h', sh_slot))
                time.sleep(0.2)
            run_cmd(bot, '/gamemode survival', 'game mode to Survival mode')
            time.sleep(0.35)
            st_gb = len(bot.packets)
            mine_mod_block(bot, (4, -57, 0), 303)
            gb_adds, gb_meta, gb_ok, gb_ms = wait_block_drop(
                bot, st_gb, (4, -57, 0), grass_id, 1)
            r_gb_air = run_cmd(bot, '/execute if block 4 -57 0 minecraft:air run say r42-gb-air',
                               'r42-gb-air', timeout=5.0)
            run_cmd(bot, '/gamemode creative', 'game mode to Creative mode')
            ms.update({
                'rock_id': rock_id, 'grass_id': grass_id,
                'rock_give_reply': rock_give, 'grass_give_reply': grass_give,
                'set3_reply': r_set3['reply'][:140], 'setw_reply': r_setw['reply'][:140],
                'if_rock3': r_if3['reply'][:120], 'if_rock1_exact': r_if1['reply'][:120],
                'if_rock_any': r_ifany['reply'][:120], 'if_rock6w': r_ifw['reply'][:120],
                'break_rock3_adds': rb_adds[:5], 'break_rock3_meta': rb_meta[:6],
                'rock3_wait_ms': rb_ms, 'grass_wait_ms': gb_ms,
                'break_rock3_air': r_rb_air['reply'][:120],
                'set_grass_reply': r_cg['reply'][:140], 'shears_give': r_sh['reply'][:120],
                'shears_slot': sh_slot,
                'break_grass_adds': gb_adds[:5], 'break_grass_meta': gb_meta[:6],
                'break_grass_air': r_gb_air['reply'][:120],
                'schema_stair_set': r_st['reply'][:140],
                'schema_stair_exact': r_st_ok['reply'][:140],
                'schema_stair_mismatch': r_st_bad['reply'][:140],
                'schema_log_default': r_lg_ok['reply'][:140],
                'schema_door_default': r_dr_ok['reply'][:140],
                'schema_mirror': mirror,
            })
            ms['checks'] = {
                'rock_id': rock_id is not None,
                'grass_id': grass_id is not None,
                'set_rock_state_ok': 'Changed the block at 3, -57, 0' in r_set3['reply'],
                'exact_match_rock3': 'r42-rock3' in r_if3['reply'],
                'exact_mismatch_rock1': 'r42-rock1-exact' not in r_if1['reply'],
                'any_state_match': 'r42-rock-any' in r_ifany['reply'],
                'set_rock_waterlogged': 'Changed the block at 3, -57, 2' in r_setw['reply'],
                'exact_match_rock6w': 'r42-rock6w' in r_ifw['reply'],
                'rock3_broken': 'r42-rb-air' in r_rb_air['reply'],
                'rock3_drop_item_rock': any(m['item_id'] == rock_id for m in rb_meta),
                'rock3_drop_count3': rb_ok,
                'grass_broken': 'r42-gb-air' in r_gb_air['reply'],
                'shears_drop_grass': gb_ok,
                # round 47: shadow block subclasses use real vanilla StateDefinition schema
                'stair_high_state_set': 'Changed the block at 5, -57, 0' in r_st['reply'],
                'stair_high_state_exact': 'r47-stair-exact' in r_st_ok['reply'],
                'stair_high_state_mismatch': 'r47-stair-bad' not in r_st_bad['reply'],
                'stair_any_state': 'r47-stair-any' in r_st_any['reply'],
                'log_default_axis_y': ('r47-log-default' in r_lg_ok['reply']
                                       and 'r47-log-bad' not in r_lg_bad['reply']),
                'door_default_state': 'r47-door-default' in r_dr_ok['reply'],
                'mirror_39_variants_735_extra': bool(
                    mirror and mirror['blocks'] == 106 and mirror['variants'] >= 39
                    and mirror['extra_states'] >= 735),
            }
        else:
            ms['checks'] = {'na': True}
        result['evidence']['server_mod_block_states_tool_loot'] = ms
        check('server.mod_block_states_tool_loot', all(ms['checks'].values()), ms)

        # 4b-sexies-quater-ter. Round 49: mod block placement states + neighbour shape updates.
        # Big-globe's charred_* blocks are vanilla-class blocks: stairs (80 states), door (64),
        # trapdoor (64), slab (6), log (3), fence (32) / fence_gate. Placement now resolves the
        # real facing/half/axis/type/hinge from click face + yaw + click height, places both
        # door halves, connects fences to same-fence / solid neighbours, and updates neighbour
        # connections when a fence/solid/door is placed or broken.
        pl = {'applicable': slug == 'big-globe'}
        if pl['applicable']:
            run_cmd(bot, '/gamemode creative', 'game mode to Creative mode')
            run_cmd(bot, '/clear HeavyProbe', 'Cleared')
            time.sleep(0.35)
            pl_seq = 500
            inv = {}

            def give_block(item):
                run_cmd(bot, '/clear HeavyProbe', 'Cleared')
                time.sleep(0.2)
                st = len(bot.packets)
                r = run_cmd(bot, '/give HeavyProbe %s 1' % item, 'Gave 1', timeout=5.0)
                time.sleep(0.3)
                slot = None
                for w in decode_inventory_sync(bot.packets[st:]):
                    if w['item_id'] > 0 or w.get('mod_id'):
                        slot = (w['slot'] - 36) if w['pid'] == 0x14 else w['slot']
                        break
                if slot is not None and 0 <= slot <= 8:
                    bot.send(0x34, struct.pack('>h', slot))
                    time.sleep(0.22)
                return r['reply'][:100]

            def set_yaw(yaw):
                bot.send(0x1E, struct.pack('>dddffB', 0.5, -59.0, 0.5, yaw, 0.0, 1))
                time.sleep(0.3)

            def use_on(cx, cy, cz, face, cursor_y=0.5):
                nonlocal pl_seq
                pl_seq += 1
                body = (fp.vi(0) + struct.pack('>q', fp.pack_block_pos(cx, cy, cz))
                        + fp.vi(face) + struct.pack('>fff', 0.5, cursor_y, 0.5)
                        + b'\0\0' + fp.vi(pl_seq))
                bot.send(0x3F, body)
                time.sleep(0.42)

            def has_block(x, y, z, spec, mark='ok'):
                r = run_cmd(
                    bot, '/execute if block %d %d %d %s run say r49-%s' % (x, y, z, spec, mark),
                    'r49-' + mark, timeout=5.0)
                return ('r49-' + mark) in r['reply']

            def place_ground(tx, tz, face=1, cursor_y=0.5, yaw=0.0):
                set_yaw(yaw)
                use_on(tx, -60, tz, face, cursor_y)

            def break_creative(x, y, z):
                nonlocal pl_seq
                pl_seq += 1
                bot.player_action(0, x, y, z, 1, pl_seq)  # creative START = instant break
                time.sleep(0.6)

            # stairs A at (1,-59,2): ground click, yaw 180 -> facing north, half bottom.
            inv['stairs'] = give_block('bigglobe:charred_stairs')
            place_ground(1, 2, yaw=180.0)
            # stairs B at (2,-59,2): clicked north face of a stone support at (2,-59,3),
            # click height 0.75, yaw 0 -> facing south, half top.
            run_cmd(bot, '/setblock 2 -59 3 stone', 'Changed the block')
            time.sleep(0.25)
            set_yaw(0.0)
            use_on(2, -59, 3, 2, cursor_y=0.75)
            run_cmd(bot, '/setblock 2 -59 3 air', 'Changed the block')
            time.sleep(0.2)
            # trapdoor at (1,-59,3): ground click yaw 0 -> facing north, half bottom.
            inv['trapdoor'] = give_block('bigglobe:charred_trapdoor')
            place_ground(1, 3, yaw=0.0)
            # logs: y at (1,-59,4); x at (2,-59,4) from east face of (1,4); z at (1,-59,5)
            # from south face of (1,4).
            inv['log'] = give_block('bigglobe:charred_log')
            place_ground(1, 4)
            set_yaw(0.0)
            use_on(1, -59, 4, 5)
            use_on(1, -59, 4, 3)
            # slabs: bottom at (3,-59,4) ground click; top at (4,-59,4) from DOWN face of a
            # support placed at (4,-58,4).
            inv['slab'] = give_block('bigglobe:charred_slab')
            place_ground(3, 4)
            run_cmd(bot, '/setblock 4 -58 4 stone', 'Changed the block')
            time.sleep(0.25)
            set_yaw(0.0)
            use_on(4, -58, 4, 0, cursor_y=0.5)
            # fences: A at (4,-59,3); B at (4,-59,2) is NORTH of A (z-1). A's south
            # neighbour is the top slab at (4,-59,4) (solid). Before B: A south=true.
            # After B: A north=true+south=true; B south=true (same fence south). A fence
            # also sees B's north side: B north only sees air at (4,-59,1).
            inv['fence'] = give_block('bigglobe:charred_fence')
            place_ground(4, 3)
            place_ground(4, 2)
            time.sleep(0.4)
            pl.update({
                'give_replies': inv,
                'stairs_a': has_block(1, -59, 2, 'bigglobe:charred_stairs[facing=north,'
                                    'half=bottom,shape=straight,waterlogged=false]', 'sa'),
                'stairs_b': has_block(2, -59, 2, 'bigglobe:charred_stairs[facing=south,'
                                    'half=top,shape=straight,waterlogged=false]', 'sb'),
                'log_y': has_block(1, -59, 4, 'bigglobe:charred_log[axis=y]', 'ly'),
                'log_x': has_block(2, -59, 4, 'bigglobe:charred_log[axis=x]', 'lx'),
                'log_z': has_block(1, -59, 5, 'bigglobe:charred_log[axis=z]', 'lz'),
                'trapdoor': has_block(1, -59, 3, 'bigglobe:charred_trapdoor[facing=north,'
                                     'half=bottom,open=false,powered=false,waterlogged=false]', 'tp'),
                'slab_bottom': has_block(3, -59, 4, 'bigglobe:charred_slab[type=bottom,'
                                         'waterlogged=false]', 'sb0'),
                'slab_top': has_block(4, -59, 4, 'bigglobe:charred_slab[type=top,'
                                      'waterlogged=false]', 'sbt'),
                'fence_a_before': has_block(4, -59, 3, 'bigglobe:charred_fence[north=true,'
                                          'east=false,west=false,south=true,waterlogged=false]', 'fa1'),
                'fence_b': has_block(4, -59, 2, 'bigglobe:charred_fence[north=false,'
                                     'east=false,west=false,south=true,waterlogged=false]', 'fb'),
            })
            # break fence B -> A east disconnects.
            break_creative(4, -59, 2)
            pl['fence_a_after_break_b'] = has_block(4, -59, 3, 'bigglobe:charred_fence[north=false,'
                                                   'east=false,west=false,south=true,waterlogged=false]', 'fa2')
            # break top slab (north of A) -> A north disconnects.
            break_creative(4, -59, 4)
            pl['fence_a_after_break_slab'] = has_block(4, -59, 3, 'bigglobe:charred_fence[north=false,'
                                                      'east=false,west=false,south=false,waterlogged=false]', 'fa3')
            # door at (3,-59,2) + upper (3,-58,2): ground click yaw 90 -> facing west.
            inv['door'] = give_block('bigglobe:charred_door')
            place_ground(3, 2, yaw=90.0)
            time.sleep(0.5)
            pl['door_lower'] = has_block(3, -59, 2, 'bigglobe:charred_door[facing=west,'
                                         'half=lower,hinge=left,open=false,powered=false]', 'dl')
            pl['door_upper'] = has_block(3, -58, 2, 'bigglobe:charred_door[facing=west,'
                                         'half=upper,hinge=left,open=false,powered=false]', 'du')
            # break door lower -> upper half removed too (both air).
            break_creative(3, -59, 2)
            pl['door_lower_air'] = has_block(3, -59, 2, 'minecraft:air', 'dla')
            pl['door_upper_air'] = has_block(3, -58, 2, 'minecraft:air', 'dua')
            # Round 52: mod stairs shape updates (StairsBlock.getStairsShape semantics) and
            # revert when the neighbour stair is broken. Layout on cleared cells:
            #  outer_left: center (2,2) facing east, front (3,2) facing north.
            #  inner_left: back (1,2) facing north; inner_right: back facing south.
            #  outer_right: center (3,2) facing east, front (4,2) facing south.
            inv['stairs2'] = give_block('bigglobe:charred_stairs')
            for cx, cz in ((1, 2), (2, 2), (3, 2), (4, 2), (1, 3), (2, 3), (3, 3)):
                run_cmd(bot, '/setblock %d -59 %d air' % (cx, cz), 'Changed the block')
            time.sleep(0.3)
            place_ground(2, 2, yaw=270.0)   # center facing east
            place_ground(3, 2, yaw=180.0)   # front at east facing north
            time.sleep(0.5)
            pl['stairs_outer_left'] = has_block(2, -59, 2, 'bigglobe:charred_stairs[facing=east,'
                                                'half=bottom,shape=outer_left,waterlogged=false]', 'so1')
            pl['stairs_outer_left_front_straight'] = has_block(
                3, -59, 2, 'bigglobe:charred_stairs[facing=north,half=bottom,'
                'shape=straight,waterlogged=false]', 'so2')
            break_creative(3, -59, 2)       # remove front -> center reverts straight
            time.sleep(0.45)
            pl['stairs_outer_left_revert'] = has_block(
                2, -59, 2, 'bigglobe:charred_stairs[facing=east,half=bottom,'
                'shape=straight,waterlogged=false]', 'so3')
            place_ground(1, 2, yaw=180.0)   # back at west facing north -> inner_left
            time.sleep(0.5)
            pl['stairs_inner_left'] = has_block(2, -59, 2, 'bigglobe:charred_stairs[facing=east,'
                                                'half=bottom,shape=inner_left,waterlogged=false]', 'si1')
            break_creative(1, -59, 2)
            time.sleep(0.45)
            place_ground(1, 2, yaw=0.0)     # back facing south -> inner_right
            time.sleep(0.5)
            pl['stairs_inner_right'] = has_block(2, -59, 2, 'bigglobe:charred_stairs[facing=east,'
                                                 'half=bottom,shape=inner_right,waterlogged=false]', 'si2')
            break_creative(1, -59, 2)
            break_creative(2, -59, 2)
            time.sleep(0.45)
            place_ground(3, 2, yaw=270.0)   # center (3,2) facing east
            place_ground(4, 2, yaw=0.0)     # front at east facing south -> outer_right
            time.sleep(0.5)
            pl['stairs_outer_right'] = has_block(3, -59, 2, 'bigglobe:charred_stairs[facing=east,'
                                                 'half=bottom,shape=outer_right,waterlogged=false]', 'so4')
            break_creative(4, -59, 2)
            time.sleep(0.4)
            run_cmd(bot, '/gamemode creative', 'game mode to Creative mode')
            run_cmd(bot, '/clear HeavyProbe', 'Cleared')
            pl['checks'] = {
                'stairs_a_facing_north_bottom': pl['stairs_a'],
                'stairs_b_side_top_facing_south': pl['stairs_b'],
                'log_axis_y': pl['log_y'],
                'log_axis_x': pl['log_x'],
                'log_axis_z': pl['log_z'],
                'trapdoor_facing_north_bottom': pl['trapdoor'],
                'slab_bottom': pl['slab_bottom'],
                'slab_top': pl['slab_top'],
                'door_lower_facing_west': pl['door_lower'],
                'door_upper_facing_west': pl['door_upper'],
                'fence_a_connected_both': pl['fence_a_before'],
                'fence_b_connected_to_a': pl['fence_b'],
                'fence_a_east_disconnects_on_break_b': pl['fence_a_after_break_b'],
                'fence_a_north_disconnects_on_break_slab': pl['fence_a_after_break_slab'],
                'door_lower_removed': pl['door_lower_air'],
                'door_upper_removed_with_lower': pl['door_upper_air'],
                'stairs_outer_left': pl['stairs_outer_left'],
                'stairs_outer_left_front_straight': pl['stairs_outer_left_front_straight'],
                'stairs_outer_left_revert': pl['stairs_outer_left_revert'],
                'stairs_inner_left': pl['stairs_inner_left'],
                'stairs_inner_right': pl['stairs_inner_right'],
                'stairs_outer_right': pl['stairs_outer_right'],
            }
        else:
            pl['checks'] = {'na': True}
        result['evidence']['server_mod_block_placement_states'] = pl
        check('server.mod_block_placement_states', all(pl['checks'].values()), pl)

        # 4b-sexies-quater-quater. Round 50 (B3-4): mod jar recipes in real crafting & smelting.
        # Recipe table now includes mod jar data/<ns>/recipe/*.json (vanilla -> datapacks ->
        # mod jars): crafting_find_recipe and furnace_find_recipe consume mod ingredients /
        # produce mod results natively. Tests:
        #  * fish: shapeless fishofthieves:fish_bone -> 4x bone_meal (mod ingredient, vanilla
        #    result); shaped acacia_fish_plaque (8 acacia_planks + item_frame -> 6x mod item);
        #    wrong grid (2 fish bones in one cell) -> no result; smoker smelts
        #    fishofthieves:ancientscale -> fishofthieves:cooked_ancientscale (100 ticks).
        #  * graveyard: shaped acacia_coffin (8 acacia_planks + graveyard:dark_iron_ingot ->
        #    graveyard:acacia_coffin).
        mr = {'applicable': slug in ('fish-of-thieves', 'the-graveyard-fabric',
                                       'friends-and-foes')}
        if mr['applicable']:
            run_cmd(bot, '/gamemode creative', 'game mode to Creative mode')
            run_cmd(bot, '/clear HeavyProbe', 'Cleared')
            time.sleep(0.35)
            mr_seq = [700]

            def mr_learn(item):
                run_cmd(bot, '/clear HeavyProbe', 'Cleared')
                time.sleep(0.2)
                st = len(bot.packets)
                r = run_cmd(bot, '/give HeavyProbe %s 1' % item, 'Gave 1', timeout=5.0)
                time.sleep(0.35)
                ws = [w for w in decode_inventory_sync(bot.packets[st:])
                      if w['item_id'] > 0]
                rid = ws[0]['item_id'] if ws else None
                run_cmd(bot, '/clear HeavyProbe', 'Cleared')
                time.sleep(0.2)
                return rid, r['reply'][:100]

            def win_latest(start=0):
                for p in reversed(bot.packets[start:]):
                    if p[0] == 0x12:
                        ci = _parse_window_content(p[1])
                        return ci, {sl[0]: (sl[1], sl[2]) for sl in ci['slots']}
                return None, {}

            def mr_click(wid, state, slot, button=0, mode=0, settle=0.6, wait=4.0):
                # Refresh the window stateId right before each click: furnace/smoker
                # tick updates advance it, so a stale stateId is rejected silently.
                pre, _ = win_latest(0)
                if pre is not None:
                    state = pre['state']
                st = len(bot.packets)
                body = (fp.vi(wid) + fp.vi(state) + struct.pack('>h', slot)
                        + bytes([button]) + fp.vi(mode) + fp.vi(0) + b'\x00')
                bot.send(0x11, body)
                # 第 171 轮（round 121）：慢主机下固定 sleep 后点击回执可能尚未到达，
                # 继而读到旧窗口/旧 stateId 使下一次点击被服务端按过期状态静默拒绝
                # （fish 烟熏炉 after_feed 留在原槽/鱼在光标）。改为轮询本次点击后的
                # 新 Window Items(0x12)（最多 wait 秒），拿到后再继续。
                end = time.time() + max(wait, settle)
                got = False
                while time.time() < end:
                    for pkt in reversed(bot.packets[st:]):
                        if pkt[0] == 0x12:
                            got = True
                            break
                    if got:
                        break
                    time.sleep(0.04)
                if got:
                    time.sleep(0.10)
                else:
                    time.sleep(min(settle, 0.5))
                ci, slots = win_latest(st)
                if ci is None:
                    ci, slots = win_latest(0)
                return (ci['state'] if ci else state), slots

            def mr_open(x, z):
                mr_seq[0] += 1
                st = len(bot.packets)
                bot.use_item_on(x, -59, z, 1, mr_seq[0])
                end = time.time() + 3.0
                openp = None
                while time.time() < end and openp is None:
                    openp = next((p[1] for p in bot.packets[st:] if p[0] == 0x39), None)
                    if openp is None:
                        time.sleep(0.05)
                time.sleep(0.5)
                if openp is None:
                    return None, None, {}
                wid, off = fp.read_vi(openp, 0)
                wtype, off = fp.read_vi(openp, off)
                ci, slots = win_latest(st)
                return ({'wid': wid, 'type': wtype, 'state': ci['state'] if ci else 1},
                        ci, slots)

            def find_slot(slots, iid, lo=0, hi=46):
                for sl in sorted(slots):
                    if lo <= sl < hi and slots[sl][0] == iid and slots[sl][1] > 0:
                        return sl
                return None

            def mr_craft(cx, cz, give_list, grid_ops):
                run_cmd(bot, '/clear HeavyProbe', 'Cleared')
                time.sleep(0.25)
                for item, cnt in give_list:
                    run_cmd(bot, '/give HeavyProbe %s %d' % (item, cnt), 'Gave', timeout=5.0)
                    time.sleep(0.25)
                run_cmd(bot, '/setblock %d -59 %d minecraft:crafting_table' % (cx, cz),
                        'Changed the block', timeout=5.0)
                time.sleep(0.3)
                win, ci, slots = mr_open(cx, cz)
                if win is None:
                    return {'error': 'crafting window did not open'}
                state = win['state']
                wid = win['wid']
                trace = []
                for iid, placements in grid_ops:
                    src = find_slot(slots, iid)
                    if src is None:
                        return {'error': 'missing ingredient', 'want': iid,
                                'slots': {k: v for k, v in slots.items() if v[1]},
                                'trace': trace}
                    state, slots = mr_click(wid, state, src, 0, 0)
                    trace.append(('pick', iid, src, slots.get(src)))
                    for gslot, button in placements:
                        state, slots = mr_click(wid, state, gslot, button, 0)
                        trace.append(('place', gslot, button, slots.get(gslot)))
                time.sleep(0.5)
                ci, slots = win_latest(0)
                result = slots.get(0, (0, 0))
                after = None
                if result[0] != 0:
                    state, slots = mr_click(wid, state, 0, 0, 1, settle=0.85)
                    after = slots
                bot.container_close(wid)
                time.sleep(0.35)
                return {'result': result, 'after_take': after, 'trace': trace,
                        'window_type': win['type']}

            def inv_count(slots, iid):
                if not slots:
                    return 0
                return sum(v[1] for k, v in slots.items() if 10 <= k < 46 and v[0] == iid)

            # Learn expected runtime item ids first (via /give + inventory sync).
            coal_id = fp.item_id('COAL')
            acacia_planks_id = fp.item_id('ACACIA_PLANKS')
            copper_ingot_id = fp.item_id('COPPER_INGOT')
            if slug == 'fish-of-thieves':
                ancientscale_id, _ = mr_learn('fishofthieves:ancientscale')
                cooked_id, _ = mr_learn('fishofthieves:cooked_ancientscale')
                mr['ids'] = {'ancientscale': ancientscale_id, 'cooked': cooked_id,
                             'coal': coal_id}
                # Smoker: mod fish -> mod cooked fish (100 ticks).
                run_cmd(bot, '/clear HeavyProbe', 'Cleared')
                time.sleep(0.25)
                run_cmd(bot, '/give HeavyProbe fishofthieves:ancientscale 1', 'Gave',
                        timeout=5.0)
                time.sleep(0.25)
                run_cmd(bot, '/give HeavyProbe minecraft:coal 2', 'Gave', timeout=5.0)
                time.sleep(0.25)
                run_cmd(bot, '/setblock 0 -59 3 minecraft:smoker', 'Changed the block',
                        timeout=5.0)
                time.sleep(0.35)
                win3, ci3, slots3 = mr_open(0, 3)
                smelt = {'window_open': win3 is not None}
                if win3 is not None:
                    state = win3['state']
                    wid = win3['wid']
                    src_fish = find_slot(slots3, ancientscale_id)
                    src_coal = find_slot(slots3, coal_id)
                    smelt.update({'src_fish': src_fish, 'src_coal': src_coal,
                                  'slots': {k: v for k, v in slots3.items() if v[1]}})
                    if src_fish is not None and src_coal is not None:
                        # Mod fish -> input slot by cursor (furnace input accept rules allow
                        # any item); coal -> fuel via shift-click (player stack gets the
                        # fuel classification; cursor stacks are not classified).
                        # 第 171 轮（round 121）：喂料最多 3 次尝试并逐次核对窗口槽位
                        # （0=鱼、1=煤），处理慢主机点击/状态竞态。
                        feed_attempts = 0
                        for _feed_attempt in range(3):
                            feed_attempts += 1
                            _, sl_now = win_latest(0)
                            if not sl_now:
                                sl_now = slots3
                            if find_slot(sl_now, ancientscale_id) is None:
                                # 鱼不在任何窗口槽位：可能仍在光标上 → 点击输入槽 0 放下
                                state, sl_now = mr_click(wid, state, 0, 0, 0)
                            if sl_now.get(0, (0, 0))[0] != ancientscale_id:
                                f_src = find_slot(sl_now, ancientscale_id)
                                if f_src is not None:
                                    state, sl_now = mr_click(wid, state, f_src, 0, 0)
                                    state, sl_now = mr_click(wid, state, 0, 0, 0)
                            if sl_now.get(1, (0, 0))[0] != coal_id:
                                c_src = find_slot(sl_now, coal_id)
                                if c_src is not None:
                                    state, sl_now = mr_click(wid, state, c_src, 0, 1, settle=0.8)
                            slots3 = sl_now
                            if (sl_now.get(0, (0, 0))[0] == ancientscale_id
                                    and sl_now.get(1, (0, 0))[0] == coal_id):
                                break
                            time.sleep(0.3)
                        smelt['feed_attempts'] = feed_attempts
                        smelt['after_feed'] = {k: v for k, v in slots3.items() if v[1]}
                        end = time.time() + 15.0
                        smelt_out = None
                        while time.time() < end:
                            _, sl = win_latest(0)
                            if sl.get(2, (0, 0))[0] == cooked_id:
                                smelt_out = sl
                                break
                            time.sleep(0.25)
                        smelt['output'] = (smelt_out or {}).get(2)
                        if smelt_out is not None:
                            # 第 82 轮：冶炼完成的那一 tick 会推进 window stateId；点击包若带着
                            # 刚读到旧 stateId 抵达会被服务端按过期状态拒绝（state=28/29）。
                            # 真实客户端会应用最新 Set Slot 后重试；这里同样刷新 stateId 重试，
                            # 避免把状态竞态误报成模组配方失败。
                            for _take_attempt in range(3):
                                state, sl = mr_click(wid, state, 2, 0, 1, settle=0.85)
                                smelt['after_take'] = {k: v for k, v in sl.items() if v[1]}
                                smelt['cooked_in_inventory'] = inv_count(sl, cooked_id)
                                if smelt['cooked_in_inventory'] >= 1:
                                    break
                                time.sleep(0.25)
                    bot.container_close(wid)
                    time.sleep(0.35)
                mr.update({'smelt': smelt})
                mr['checks'] = {
                    'learned_smelt_ids': ancientscale_id is not None and cooked_id is not None,
                    'smoker_opened': bool(smelt.get('window_open')),
                    'smoker_fed_input_fuel': bool(smelt.get('after_feed', {}).get(0))
                        and bool(smelt.get('after_feed', {}).get(1)),
                    'smoker_output_cooked': smelt.get('output') == (cooked_id, 1),
                    'smoker_taken_cooked': smelt.get('cooked_in_inventory', 0) >= 1,
                }
            elif slug == 'the-graveyard-fabric':
                coffin_id, _ = mr_learn('graveyard:acacia_coffin')
                ingot_id, _ = mr_learn('graveyard:dark_iron_ingot')
                cells = [1, 2, 3, 4, 6, 7, 8, 9]
                r3 = mr_craft(0, 2,
                              [('minecraft:acacia_planks', 8),
                               ('graveyard:dark_iron_ingot', 1)],
                              [(acacia_planks_id, [(g, 1) for g in cells]),
                               (ingot_id, [(5, 0)])])
                mr.update({'coffin': r3, 'ids': {'coffin': coffin_id,
                                                  'dark_iron_ingot': ingot_id,
                                                  'acacia_planks': acacia_planks_id}})
                mr['checks'] = {
                    'coffin_ingot_learned': ingot_id is not None,
                    'coffin_learned': coffin_id is not None,
                    'coffin_crafted_1_mod_result': r3.get('result') == (coffin_id, 1),
                    'coffin_taken_to_inventory': inv_count(r3.get('after_take'), coffin_id) >= 1,
                }
            else:
                button_id, _ = mr_learn('friendsandfoes:copper_button')
                r4 = mr_craft(0, 2, [('minecraft:copper_ingot', 2)],
                              [(copper_ingot_id, [(1, 1), (4, 1)])])
                mr.update({'copper_button': r4,
                           'ids': {'copper_button': button_id,
                                   'copper_ingot': copper_ingot_id}})
                mr['checks'] = {
                    'button_learned': button_id is not None,
                    'copper_button_crafted_2_mod_result': r4.get('result') == (button_id, 2),
                    'copper_button_taken': inv_count(r4.get('after_take'), button_id) >= 2,
                }
            run_cmd(bot, '/gamemode creative', 'game mode to Creative mode')
            run_cmd(bot, '/clear HeavyProbe', 'Cleared')
        else:
            mr['checks'] = {'na': True}
        result['evidence']['server_mod_recipes'] = mr
        check('server.mod_recipes', all(mr['checks'].values()), mr)

        # 4b-sexies-quinquies. Mob kill -> real entity loot table + mod entity AI (rounds 31/33):
        # the player kills mod entities with a diamond sword (creative; 7 dmg -> 3 hits);
        # dropped item entities' Set Entity Data(0x61) item entries prove which items the
        # entity loot table produced, and 0x23 Sync Entity Position + host "mob attack" logs
        # prove the real MobCategory drives mod entity AI (monster = chase/attack; passive
        # water_creature = no chase). Observe AI as a survival target. Switch back
        # to creative only for the kill loop so the loot checks stay independent:
        #  * the-graveyard-fabric: 3x graveyard:ghoul (MobCategory monster) -> ghoul.json
        #    pool 1: minecraft:rotten_flesh (1-2) or graveyard:corruption (0-1); pool 2
        #    (killed_by_player + 2.5% chance) bone.
        #  * fish-of-thieves: 2x fishofthieves:pondie (MobCategory water_creature) ->
        #    pondie.json pool 1: fishofthieves:pondie (item; furnace_smelt / variant
        #    set_custom_data branches skipped), pool 2 5% bone_meal, pool 3 2.5% fish_bone.
        #  * artifacts: artifacts:mimic -> artifacts:entities/mimic -> artifacts:artifact
        #    (nested) -> artifacts:items/<item> gated by artifacts:config_value
        #    (config/artifacts/items.toml generateAsLoot = true) -> one of the 49 artifact
        #    runtime item ids reported by /mod-content.
        kk = {'applicable': slug in ('the-graveyard-fabric', 'artifacts', 'fish-of-thieves')}
        if kk['applicable']:
            run_cmd(bot, '/gamemode creative', 'game mode to Creative mode')
            run_cmd(bot, '/clear HeavyProbe', 'Cleared')
            time.sleep(0.3)
            rotten_id = fp.item_id('ROTTEN_FLESH')
            bone_id = fp.item_id('BONE')
            sword_id = fp.item_id('DIAMOND_SWORD')
            corruption_id = None
            pondie_id = None
            fish_bone_id = None
            bone_meal_id = fp.item_id('BONE_MEAL')
            hostile_ai = None
            passive_ai = None
            if slug == 'the-graveyard-fabric':
                # The imported fixture is on Easy. Assert unscaled mod damage
                # on Normal, independently of the source world's difficulty.
                run_cmd(bot, '/difficulty normal', 'Normal', timeout=4.0)
                setting = run_cmd(bot, '/difficulty', 'difficulty is Normal', timeout=4.0)
                kk['difficulty'] = setting['reply'][:140]
                st_c = len(bot.packets)
                r_gc = run_cmd(bot, '/give HeavyProbe graveyard:corruption 1', 'Gave 1',
                               timeout=5.0)
                time.sleep(0.35)
                cw = [w for w in decode_inventory_sync(bot.packets[st_c:])
                      if w['item_id'] > 0]
                corruption_id = cw[0]['item_id'] if cw else None
                run_cmd(bot, '/clear HeavyProbe', 'Cleared')
                time.sleep(0.35)
                mob_type = 'graveyard:ghoul'
                # 6 / 5.5 / 6 blocks from the bot: monster AI chases into attack range.
                spawns = ((6.5, 0.5), (-5.5, 0.5), (0.5, 6.5))
                allowed = {x for x in (rotten_id, corruption_id, bone_id) if x}
                kk.update({'corruption_id': corruption_id, 'rotten_flesh_id': rotten_id,
                           'bone_id': bone_id, 'corruption_give_reply': r_gc['reply'][:140]})
            elif slug == 'fish-of-thieves':
                st_f = len(bot.packets)
                r_gp = run_cmd(bot, '/give HeavyProbe fishofthieves:pondie 1', 'Gave 1',
                               timeout=5.0)
                time.sleep(0.35)
                fw = [w for w in decode_inventory_sync(bot.packets[st_f:])
                      if w['item_id'] > 0]
                pondie_id = fw[0]['item_id'] if fw else None
                st_fb = len(bot.packets)
                r_gb = run_cmd(bot, '/give HeavyProbe fishofthieves:fish_bone 1', 'Gave 1',
                               timeout=5.0)
                time.sleep(0.35)
                fbw = [w for w in decode_inventory_sync(bot.packets[st_fb:])
                       if w['item_id'] > 0]
                fish_bone_id = fbw[0]['item_id'] if fbw else None
                run_cmd(bot, '/clear HeavyProbe', 'Cleared')
                time.sleep(0.35)
                mob_type = 'fishofthieves:pondie'
                spawns = ((6.5, 0.5), (-5.5, 0.5))
                allowed = {x for x in (pondie_id, bone_meal_id, fish_bone_id) if x}
                kk.update({'pondie_id': pondie_id, 'fish_bone_id': fish_bone_id,
                           'pondie_give_reply': r_gp['reply'][:140],
                           'fish_bone_give_reply': r_gb['reply'][:140]})
            else:
                # artifacts owns every runtime mod item in this pack: 49 items allocated
                # contiguously from MOD_ITEM_ID_FLOOR (verified in /mod-content: item (49),
                # sampled runtime ids 1505..1550). The mimic table drops one of them.
                art_count = 0
                mmc = re.search(r'item \((\d+)\)', str(mod_content.get('reply', '')))
                if mmc:
                    art_count = int(mmc.group(1))
                mob_type = 'artifacts:mimic'
                spawns = ((1.5, 0.5),)
                allowed = set(range(MOD_ITEM_ID_FLOOR, MOD_ITEM_ID_FLOOR + art_count)) \
                    if art_count else set()
                kk.update({'artifact_item_count': art_count,
                           'allowed_range': [MOD_ITEM_ID_FLOOR,
                                             MOD_ITEM_ID_FLOOR + art_count - 1]
                           if art_count else []})
            bot.send(0x34, struct.pack('>h', 0))
            time.sleep(0.15)
            bot.creative_slot(36, 1, 936)  # diamond sword in hotbar 0
            time.sleep(0.55)
            mobs = []
            floor_y = -59
            restore_regeneration = False
            if slug == 'the-graveyard-fabric':
                # /horde trigger left many unrelated attackers around spawn. Keep
                # their entities alive and build a separate arena one level up.
                # This keeps the preceding command checks independent of combat.
                floor_y = -30
                floor = run_cmd(bot, '/fill -24 -31 -24 24 -31 24 stone', 'Successfully filled')
                moved_to_floor = run_cmd(bot, '/tp HeavyProbe 0.5 -30 0.5', 'Teleported')
                rule = run_cmd(bot, '/gamerule naturalRegeneration')['reply']
                restore_regeneration = 'true' in rule.lower()
                if restore_regeneration:
                    run_cmd(bot, '/gamerule naturalRegeneration false', 'set to: false')
                kk['arena'] = {'floor': floor['reply'][:160], 'tp': moved_to_floor['reply'][:160],
                               'regeneration': rule[:160]}
            st_ai = len(bot.packets)
            ai_pattern = re.compile(r'\[mobs\] mob attack wire=(\d+) -> player=(\d+) dmg=([\d.]+)')
            ai_log_before = len(ai_pattern.findall(read_log(host_log)))
            survival = run_cmd(bot, '/gamemode survival', 'game mode to Survival mode')
            kk['survival_reply'] = survival['reply'][:160]
            for gx, gz in spawns:
                st_s = len(bot.packets)
                r_s = run_cmd(bot, '/summon %s %.1f %d %.1f' % (mob_type, gx, floor_y, gz),
                              'Summoned new', timeout=6.0)
                mm = re.search(r'network entity id (\d+)', r_s['reply'])
                nid = int(mm.group(1)) if mm else None
                ae = wait_summon_add_entity(bot, st_s, nid, timeout=2.5)
                mobs.append({'net_id': nid, 'add': ae is not None,
                             'reply': r_s['reply'][:120], 'x': gx, 'z': gz,
                             'start_dist': round(((gx - 0.5) ** 2
                                                  + (gz - 0.5) ** 2) ** 0.5, 2)})
                time.sleep(0.2)
            target_wires = {g['net_id'] for g in mobs if g['net_id'] is not None}
            # Stay in survival until a real ghoul hit reaches the client. Other
            # roots retain their complete observation interval, including fish.
            deadline = time.monotonic() + (5.0 if slug == 'the-graveyard-fabric' else 1.7)
            while time.monotonic() < deadline:
                if slug == 'the-graveyard-fabric' and observed_mob_hits(bot, st_ai, target_wires):
                    break
                time.sleep(.05)
            st_return = len(bot.packets)
            creative = run_cmd(bot, '/gamemode creative', 'game mode to Creative mode')
            kk['creative_reply'] = creative['reply'][:160]
            # 0x23 Sync Entity Position for each mob -> horizontal distance to the bot.
            mob_pos = {}
            for pkt in bot.packets[st_ai:st_return]:
                if pkt[0] == 0x23:
                    try:
                        eid, off = fp.read_vi(pkt[1], 0)
                        mx, my, mz = struct.unpack('>ddd', pkt[1][off:off + 24])
                        mob_pos[eid] = (mx, mz)
                    except Exception:  # noqa: BLE001
                        pass
            moved = []
            for g in mobs:
                p2 = mob_pos.get(g['net_id'])
                if p2 is None:
                    moved.append({'net_id': g['net_id'], 'moved': None})
                    continue
                dist = ((p2[0] - 0.5) ** 2 + (p2[1] - 0.5) ** 2) ** 0.5
                moved.append({'net_id': g['net_id'], 'x': round(p2[0], 2),
                              'z': round(p2[1], 2), 'dist': round(dist, 2),
                              'start_dist': g['start_dist'],
                              'closer_by': round(g['start_dist'] - dist, 2)})
            # Scope attacks to this bot and these summoned IDs. Other roots may
            # have already spawned an independent horde at the same coordinates.
            swings = [(int(wire), float(damage)) for wire, player, damage in
                      ai_pattern.findall(read_log(host_log))[ai_log_before:] if int(player) == bot.entity_id]
            targeted = [dmg for wire, dmg in swings if wire in target_wires]
            observed = observed_mob_hits(bot, st_ai, target_wires, st_return)
            ai = {'mob_type': mob_type, 'moved': moved,
                  'attack_logs_after': len(targeted),
                  'attack_damages': sorted({dmg for _, dmg in swings}),
                  'attack_damages_summoned': sorted(set(targeted)),
                  'observed_hits': observed}
            st_kill = len(bot.packets)
            attack_position = [.5, float(floor_y), .5]
            kills = [strike_visible_mob(bot, st_ai, g['net_id'], attack_position) for g in mobs]
            time.sleep(1.8)
            k_drops = []
            k_meta = []
            k_sync = []
            for pkt in bot.packets[st_kill:]:
                if pkt[0] == 0x01:
                    ae = parse_add_entity(pkt[1])
                    if ae and ae['type'] == 71:
                        k_drops.append(ae)
                if pkt[0] == 0x61:
                    md = parse_item_entity_data(pkt[1])
                    if md:
                        k_meta.append(md)
                if pkt[0] in (0x14, 0x12, 0x6A):
                    k_sync += decode_inventory_sync([pkt])
            # round 132: graveyard:ghoul loot is genuinely random — ghoul.json pool 1 rolls 1
            # of {rotten_flesh 1-2, graveyard:corruption 0-1}; corruption with set_count=0
            # yields no stack, so ~25% of kills legitimately drop nothing and 3 kills are
            # all-empty ~1.56% (observed once in r198: host log 3x "[loot] entity
            # graveyard:ghoul -> empty (table evaluated to no drops)"). Only when all
            # initial kills are empty, re-kill up to 2 extra batches of 3 ghouls so the
            # table/drop-sync path is actually exercised (P(all 9 empty) ~ 3.8e-6).
            if slug == 'the-graveyard-fabric' and not k_drops:
                loot_retry = []
                for attempt in range(2):
                    st_r = len(bot.packets)
                    rs = []
                    for gx, gz in spawns:
                        st_s = len(bot.packets)
                        r_s = run_cmd(bot, '/summon %s %.1f %d %.1f' % (mob_type, gx, floor_y, gz),
                                      'Summoned new', timeout=6.0)
                        mm = re.search(r'network entity id (\d+)', r_s['reply'])
                        nid = int(mm.group(1)) if mm else None
                        ae = wait_summon_add_entity(bot, st_s, nid, timeout=2.5)
                        rs.append({'net_id': nid, 'add': ae is not None})
                        time.sleep(0.2)
                    time.sleep(1.2)
                    for g in rs:
                        g.update(strike_visible_mob(bot, st_r, g['net_id'], attack_position))
                    time.sleep(1.8)
                    for pkt in bot.packets[st_r:]:
                        if pkt[0] == 0x01:
                            ae = parse_add_entity(pkt[1])
                            if ae and ae['type'] == 71:
                                k_drops.append(ae)
                        if pkt[0] == 0x61:
                            md = parse_item_entity_data(pkt[1])
                            if md:
                                k_meta.append(md)
                        if pkt[0] in (0x14, 0x12, 0x6A):
                            k_sync += decode_inventory_sync([pkt])
                    loot_retry.append({'round': attempt + 1,
                                       'mobs': [g['net_id'] for g in rs],
                                       'drops_after': len(k_drops)})
                    if k_drops:
                        break
                kk['loot_retry'] = loot_retry
            dropped_ids = sorted({m['item_id'] for m in k_meta})
            picked = sorted({w['item_id'] for w in k_sync
                             if w['item_id'] in allowed and w['count'] > 0})
            # Following a wandering mob can cross a drop left by a previous
            # command. Exclude only a pre-existing item entity with matching
            # TakeItemEntity directed at this player. Every new drop and every
            # unexplained inventory id is still checked against the table.
            previous = prior_item_pickups(bot, st_kill)
            ignore = {sword_id} if sword_id else set()
            ignore.update(pickup['item_id'] for pickup in previous)
            unexpected = sorted({w['item_id'] for w in k_sync
                                 if w['item_id'] > 0 and w['item_id'] not in allowed
                                 and w['item_id'] not in ignore})
            kk.update({'entity': mob_type, 'mobs': mobs, 'kills': kills, 'ai': ai,
                       'hostile_ai': hostile_ai, 'passive_ai': passive_ai,
                       'drop_entities': k_drops[:10], 'drop_item_meta': k_meta[:10],
                       'dropped_item_ids': dropped_ids, 'picked_ids': picked,
                       'prior_item_pickups': previous,
                       'unexpected_picked_ids': unexpected,
                       'unexpected_sync': [w for w in k_sync if w['item_id'] in unexpected][:10],
                       'pickup_sync': [w for w in k_sync if w['item_id'] in allowed][:10]})
            # Round 51: real DefaultAttributes HP in-world. graveyard:ghouling has 50 HP
            # (Fabric DefaultAttributes); a diamond sword deals 7 -> 7 hits (49) are not
            # enough, the 8th kills it. The old hard-coded 20 HP mob died in 3 hits.
            attr_hp = None
            if slug == 'the-graveyard-fabric':
                st_attr = len(bot.packets)
                r_ga = run_cmd(bot, f'/summon graveyard:ghouling 2.5 {floor_y} 0.5',
                               'Summoned new', timeout=6.0)
                mma = re.search(r'network entity id (\d+)', r_ga['reply'])
                nid_a = int(mma.group(1)) if mma else None
                ae_a = wait_summon_add_entity(bot, st_attr, nid_a, timeout=2.5)
                time.sleep(1.0)
                result_a = strike_visible_mob(bot, st_attr, nid_a, attack_position)
                attr_hp = {'mob': 'graveyard:ghouling', 'responses': r_ga['reply'][:120],
                           'add_entity': ae_a is not None, **result_a, 'expected_hp': 50}
                kk['attr_hp_probe'] = attr_hp
            kk['checks'] = {
                'survival_ai_target': 'Survival' in kk['survival_reply'],
                'creative_loot_phase': 'Creative' in kk['creative_reply'],
                'summoned_all': all(g['add'] for g in mobs),
                'killed_all': all(k['removed'] and k['hits'] > 0 for k in kills),
                # Round 51: real DefaultAttributes HP/melee. Ghoul: 20 HP -> 3 sword hits
                # (and melee event dmg=4.0, was hard-coded 3.0); ghouling: 50 HP -> >=7 hits
                # (7*7=49 < 50 <= 56=8*7), proving the native mob type no longer uses the
                # old hard-coded 20 HP.
                'entity_real_hp_from_hits': (
                    bool(attr_hp) and attr_hp['removed'] and attr_hp['hits'] >= 8
                    if slug == 'the-graveyard-fabric' else True),
                'entity_real_attack_damage': (
                    bool(ai['attack_damages_summoned'])
                    and all(abs(v - 4.0) < 0.01 for v in ai['attack_damages_summoned'])
                    if mob_type == 'graveyard:ghoul' else True),
                'item_entity_dropped': len(k_drops) >= 1,
                'item_meta_decoded': bool(k_meta) and {ae['id'] for ae in k_drops}.issubset(
                    {md['id'] for md in k_meta}),
                'allowed_ids_known': bool(allowed),
                'drops_from_table': (len(dropped_ids) >= 1
                                     and all(i in allowed for i in dropped_ids)),
                'no_unexpected_items': not unexpected,
            }
            if slug == 'the-graveyard-fabric':
                chase_ok = sum(1 for m in moved if m.get('closer_by', -9) >= 1.0) >= 2
                hostile_ai = {'mob_type': mob_type, 'chased': chase_ok,
                              'attack_attempts': ai['attack_logs_after'], **ai}
                kk['checks']['hostile_ai_chase'] = chase_ok
                kk['checks']['hostile_ai_attack_attempted'] = ai['attack_logs_after'] >= 1
                kk['checks']['normal_damage_fixture'] = 'difficulty is Normal' in kk['difficulty']
                kk['checks']['ghoul_hit_player'] = any(abs(event['loss'] - 4.0) < .01 for event in observed)
            if slug == 'fish-of-thieves':
                # water_creature (MobCategory) -> passive: no chase / no melee; only random
                # swim. 0.06/tick over the ~2.3 s window can drift up to ~3 blocks toward the
                # bot by chance (observed closer_by 2.87 in one run, 1.7 in another), while a
                # chasing mob from 6 blocks covers >4 blocks; so assert no attack attempt and
                # closer_by <= 3.5 instead of an absolute distance threshold (round 47: old
                # dist >= 3.5 flaked when the random wander went straight at the bot once).
                stayed = (len(moved) >= 1
                          and all(m.get('closer_by') is not None and m.get('closer_by') <= 3.5
                                  for m in moved)
                          and ai['attack_logs_after'] == 0 and not observed)
                passive_ai = {'mob_type': mob_type, 'stayed_away': stayed, **ai}
                kk['checks']['passive_ai_no_chase'] = stayed
                kk['checks']['pondie_dropped'] = (pondie_id is not None
                                                  and pondie_id in dropped_ids)
            if floor_y != -59:
                home = run_cmd(bot, '/tp HeavyProbe 0.5 -59 0.5', 'Teleported')
                kk['checks']['isolated_arena'] = ('Successfully filled' in kk['arena']['floor']
                    and 'Teleported' in kk['arena']['tp'] and 'Teleported' in home['reply'])
                if restore_regeneration:
                    run_cmd(bot, '/gamerule naturalRegeneration true', 'set to: true')
            elif attack_position != [.5, -59., .5]:
                # Restore the pre-combat viewpoint for subsequent tracking checks.
                home = [.5, -59., .5]
                steps = max(1, math.ceil(math.dist(attack_position, home) / 2.0))
                for left in range(steps, 0, -1):
                    for i in range(3):
                        attack_position[i] += (home[i] - attack_position[i]) / left
                    bot.send(0x1D, struct.pack('>dddB', *attack_position, 1))
                    time.sleep(.06)
            kk['hostile_ai'] = hostile_ai
            kk['passive_ai'] = passive_ai
        else:
            kk['checks'] = {'na': True}
        result['evidence']['server_mob_entity_loot'] = kk
        check('server.mob_entity_loot', all(kk['checks'].values()), kk)


        # 4b-quattuor. Entity persistence: summon a zombie + up to two mod entities at
        # ground level in loaded chunk (2,2), within 64 blocks of the player so they stay
        # alive until shutdown (zombie/mod types never spawn naturally -> unambiguous on
        # restart; wire ids are reallocated from mobs.dat, so match by type + position).
        ep = {'attempted': True}
        peers = []
        persist_specs = [('minecraft:zombie', 38, 38)]
        for i, ent in enumerate(((TARGETS.get(slug) or {}).get('entities') or [])[:2]):
            persist_specs.append((ent, 41 + i * 3, 40 + i * 2))
        for ent, sx, sz in persist_specs:
            st_e = len(bot.packets)
            r_e = run_cmd(bot, '/summon %s %d -59 %d' % (ent, sx, sz), 'Summoned new',
                          timeout=6.0)
            m_e = re.search(r'network entity id (\d+)', r_e['reply'])
            nid = int(m_e.group(1)) if m_e else None
            ae = wait_summon_add_entity(bot, st_e, nid, timeout=2.5)
            peers.append({'entity': ent, 'network_id': nid,
                          'net_type': ae['type'] if ae else None,
                          'x': sx, 'y': -59, 'z': sz,
                          'summoned': 'Summoned new' in r_e['reply'],
                          'reply': r_e['reply'][:140], 'add': ae})
            time.sleep(0.25)
        ep['peers'] = peers
        ep['checks'] = {
            'summoned': all(p['summoned'] for p in peers),
            'add_entity_types': all(p['net_type'] is not None for p in peers),
        }
        entity_state.update({'peers': peers})
        result['evidence']['server_entity_summon'] = ep
        check('server.entity_persist_summon',
              ep['checks']['summoned'] and ep['checks']['add_entity_types'], ep)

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

        # ---- 5b. restart persistence: placed mod block + same-chunk vanilla edit survive ----
        restart = {'attempted': False}
        if hand_blocks and not killed and rc == 0 and placed_leave_pos:
            restart['attempted'] = True
            restart['placed_at'] = list(placed_leave_pos)
            block_id = hand_blocks[0]
            first_log = read_log(host_log)
            restart['first_save_clean'] = 'region 写回失败' not in first_log
            restart['sidecar_log'] = '侧车已写回' in first_log
            sidecar_path = world / 'modblocks.dat'
            restart['sidecar_exists'] = sidecar_path.is_file()
            sidecar_text = (sidecar_path.read_text(encoding='utf8')
                            if sidecar_path.is_file() else '')
            restart['sidecar_has_block'] = block_id in sidecar_text
            restart['sidecar_lines'] = sidecar_text.strip().splitlines()[:8]
            host2_log = out / 'host2.log'
            hp2 = None
            port2 = None
            restart['attempts'] = 0
            # 第 171 轮（round 121）：重启宿主预重试 1 次 + 重启宿主内存限 1536 MiB
            # （fish-of-thieves 49 模组在 1024 MiB 下偶发 registry-sync 后 exit 1、无 summary）。
            for _h2_try in range(2):
                restart['attempts'] += 1
                port2 = fp.free_port()
                cmd2 = [str(host), '40', '--fast', '--no-probe', '--net-port', str(port2),
                        '--bind-ip', '127.0.0.1', '--store-attach', str(world / 'region'),
                        '--store-area', '4', '--hold-seconds', '45', '--classes', classes,
                        '--max-players', '8', '--motd', 'HeavyJoin', '--world-time', '6000',
                        '--mods', str(mods), '--mc-version', '1.21.11']
                hp2 = HostProc(cmd2, out, env, host2_log, limit=not args.no_limit,
                               memory=1536)
                sum_deadline = time.monotonic() + 75
                while time.monotonic() < sum_deadline:
                    if hp2.poll() is not None:
                        break
                    if SUMMARY_RE.search(read_log(host2_log)):
                        break
                    time.sleep(0.2)
                if hp2.poll() is None:
                    break
                try:
                    hp2.wait_exit(5.0)
                except Exception:  # noqa: BLE001
                    pass
            bot3 = None
            try:
                # Wait for bootstrap to finish (mod summary printed == login_ready soon),
                # then join with retries — mirrors the first join flow.
                sum_deadline = time.monotonic() + 60
                while time.monotonic() < sum_deadline:
                    if hp2.poll() is not None:
                        break
                    if SUMMARY_RE.search(read_log(host2_log)):
                        break
                    time.sleep(0.2)
                join_deadline = time.monotonic() + 70
                for attempt in range(8):
                    if hp2.poll() is not None or time.monotonic() > join_deadline:
                        break
                    cand = HeavyBot(port2, 2, BOT_NAME, result, known_packs=known_packs)
                    cand.name = BOT_NAME
                    cand.start()
                    end = time.monotonic() + 20
                    while time.monotonic() < end:
                        if cand.ready.is_set() or cand.error is not None or not cand.is_alive():
                            break
                        time.sleep(0.05)
                    if (cand.error is None and cand.state == 'play'
                            and cand.entity_id is not None):
                        bot3 = cand
                        break
                    try:
                        cand.close()
                    except Exception:  # noqa: BLE001
                        pass
                    time.sleep(0.6)
                restart['joined'] = bot3 is not None
                if bot3 is not None:
                    time.sleep(0.8)
                    # /fillbiome persistence: restarted host's join chunks carry the
                    # overrides loaded from <world>/biomes.dat.
                    # /data storage persistence: storage reloaded from world/data.
                    if data_state.get('a_expected'):
                        r_da_r1 = run_cmd(bot3, '/data get storage probe:test a', timeout=5.0)
                        r_da_r2 = run_cmd(bot3, '/data get storage probe:test c', timeout=5.0)
                        store_file = world / 'data' / 'command_storage_probe.dat'
                        restart['data'] = {
                            'a_ok': ('Storage probe:test has the following contents: '
                                     + data_state['a_expected']) in r_da_r1['reply'],
                            'c_ok': ('Storage probe:test has the following contents: '
                                     + data_state['c_expected']) in r_da_r2['reply'],
                            'file_exists': store_file.is_file(),
                            'file_bytes': store_file.stat().st_size if store_file.is_file() else 0,
                            'a_reply': r_da_r1['reply'][:160],
                            'c_reply': r_da_r2['reply'][:160],
                        }
                    # /recipe persistence: initial 0x48 replays the persisted book (1458 entries).
                    if recipe_state.get('expect_initial_entries'):
                        init48 = [p[1] for p in bot3.packets if p[0] == 0x48]
                        init_counts = [fp.read_vi(b, 0)[0] for b in init48]
                        init_replace = [b[-1] for b in init48]
                        r_rr = run_cmd(bot3, '/recipe take HeavyProbe minecraft:melon',
                                       'Took 1 recipe(s) from HeavyProbe', timeout=6.0)
                        time.sleep(0.5)
                        rr_49 = [p[1] for p in bot3.packets if p[0] == 0x49]
                        rr_ids = None
                        if rr_49:
                            c, off = fp.read_vi(rr_49[-1], 0)
                            vals = []
                            while off < len(rr_49[-1]):
                                v, off = fp.read_vi(rr_49[-1], off)
                                vals.append(v)
                            rr_ids = vals
                        restart['recipe'] = {
                            'initial_0x48_counts': init_counts,
                            'initial_0x48_replace': init_replace,
                            'initial_entries_total': sum(init_counts),
                            'initial_count_ok': sum(init_counts) == 1458,
                            'take_reply': r_rr['reply'][:160],
                            'take_ok': 'Took 1 recipe(s) from HeavyProbe' in r_rr['reply'],
                            'take_0x49_ids': rr_ids,
                            'take_id_ok': rr_ids == [771],
                        }
                    # Entity persistence: zombies + mod entities summoned before shutdown
                    # must be restored from <world>/mobs.dat and replayed as Add Entity(0x01).
                    if entity_state.get('peers'):
                        persist_peers = entity_state['peers']
                        deadline_e = time.monotonic() + 5.0
                        adds = []
                        matched = []
                        while time.monotonic() < deadline_e:
                            adds = [a for a in (parse_add_entity(p[1])
                                                for p in bot3.packets
                                                if p[0] == PID_PLAY_ADD_ENTITY) if a]
                            matched = []
                            for m in persist_peers:
                                nt = m.get('net_type')
                                hit = None
                                if nt is not None:
                                    for a in adds:
                                        if (a['type'] == nt
                                                and abs(a['x'] - m['x']) <= 8.0
                                                and abs(a['z'] - m['z']) <= 8.0
                                                and abs(a['y'] - m['y']) <= 6.0):
                                            hit = a
                                            break
                                matched.append({'entity': m['entity'], 'net_type': nt,
                                                'spawn': [m['x'], m['y'], m['z']],
                                                'hit': hit})
                            if matched and all(x['hit'] is not None for x in matched):
                                break
                            time.sleep(0.1)
                        restart['entities'] = {
                            'peers': [{'entity': m['entity'], 'net_type': m['net_type'],
                                       'spawn': [m['x'], m['y'], m['z']]} for m in persist_peers],
                            'add_entities_total': len(adds),
                            'add_types': sorted({a['type'] for a in adds}),
                            'matched': matched,
                            'all_ok': bool(matched) and all(x['hit'] is not None for x in matched),
                        }
                    # /place persistence: a template-placed rotated stair survives restart.
                    if place_state.get('persisted_pos'):
                        px, py, pz, ptok = place_state['persisted_pos']
                        r_pp = run_cmd(bot3,
                                       '/execute if block %d %d %d %s run say r34-place-persisted'
                                       % (px, py, pz, ptok), 'r34-place-persisted',
                                       timeout=6.0)
                        restart['place'] = {
                            'pos': [px, py, pz, ptok],
                            'reply': r_pp['reply'][:140],
                            'persisted': 'r34-place-persisted' in r_pp['reply'],
                        }
                    if fill_state.get('desert_id') is not None:
                        r00 = decode_chunk_biomes(bot3.packets, 0, 0)
                        r10 = decode_chunk_biomes(bot3.packets, 1, 0)
                        rs0 = r00['sections'][0]['biomes'] if r00 else None
                        rt0 = r10['sections'][0]['biomes'] if r10 else None
                        rs2 = r00['sections'][2]['biomes'] if r00 else None
                        rs3 = r00['sections'][3]['biomes'] if r00 else None
                        fset = set(fill_state.get('forest_ids') or set())
                        restart['biome'] = {
                            'desert_expected': fill_state['desert_id'],
                            'taiga_expected': fill_state['taiga_id'],
                            'desert_ok': bool(rs0) and len(rs0) == 64
                                         and all(v == fill_state['desert_id'] for v in rs0),
                            'taiga_ok': bool(rt0) and len(rt0) == 64
                                        and all(v == fill_state['taiga_id'] for v in rt0),
                            'desert_sample': rs0[:8] if rs0 else None,
                            'taiga_sample': rt0[:8] if rt0 else None,
                            'forest_expected': sorted(fset),
                            'forest_ok': bool(rs2) and len(rs2) == 64 and bool(fset)
                                         and all(v in fset for v in rs2)
                                         and len(set(rs2)) >= 2,
                            'forest_sample': rs2[:8] if rs2 else None,
                            'pyramid_expected': fill_state.get('pyramid_id'),
                            'pyramid_ok': bool(rs3) and len(rs3) == 64
                                          and all(v == fill_state.get('pyramid_id') for v in rs3),
                            'pyramid_sample': rs3[:8] if rs3 else None,
                        }
                    lx, ly, lz = placed_leave_pos
                    r_mb = run_cmd(
                        bot3, '/execute if block %d %d %d %s run say r18-persisted-modblock'
                        % (lx, ly, lz, block_id), 'r18-persisted-modblock', timeout=6.0)
                    r_vn = run_cmd(bot3, '/execute if block 10 100 10 stone run say r18-persisted-vanilla',
                                   'r18-persisted-vanilla', timeout=6.0)
                    restart['modblock_observed'] = 'r18-persisted-modblock' in r_mb['reply']
                    restart['vanilla_observed'] = 'r18-persisted-vanilla' in r_vn['reply']
                    restart['replies'] = {'modblock': r_mb['reply'][:200],
                                          'vanilla': r_vn['reply'][:200]}
                    try:
                        run_cmd(bot3, '/stop', 'Stopping the server', timeout=3.0)
                    except Exception:  # noqa: BLE001
                        pass
            finally:
                if bot3 is not None:
                    try:
                        bot3.close()
                    except Exception:  # noqa: BLE001
                        pass
                rc2 = hp2.wait_exit(20.0)
                if rc2 is None:
                    rc2 = hp2.poll()
                if rc2 is None:
                    hp2.kill()
                    rc2 = hp2.wait_exit(8.0)
                fin2, k2, _peak2 = hp2.finish(kill=False)
                restart['exit_code'] = rc2 if rc2 is not None else fin2
                restart['killed'] = bool(k2)
                log2 = read_log(host2_log)
                restart['second_save_clean'] = 'region 写回失败' not in log2
                restart['second_region_ok'] = 'region 写回：' in log2
                restart['modlog'] = [ln for ln in log2.splitlines() if '[modblocks]' in ln][:6]
        result['evidence']['restart_persist'] = restart
        if restart.get('attempted'):
            rb = restart.get('biome')
            check('server.fillbiome_persist',
                  bool(rb and rb.get('desert_ok') and rb.get('taiga_ok')
                       and rb.get('forest_ok') and rb.get('pyramid_ok')),
                  rb if rb else {'error': 'restart joined but no biome chunk decode'})
            rd = restart.get('data')
            check('server.data_persist',
                  bool(rd and rd.get('a_ok') and rd.get('c_ok') and rd.get('file_exists')),
                  rd if rd else {'error': 'restart joined but no storage check'})
            rr = restart.get('recipe')
            check('server.recipe_persist',
                  bool(rr and rr.get('initial_count_ok') and rr.get('take_ok')
                       and rr.get('take_id_ok')),
                  rr if rr else {'error': 'restart joined but no recipe check'})
            rpl = restart.get('place')
            check('server.place_persist',
                  bool(rpl and rpl.get('persisted')),
                  rpl if rpl else {'error': 'restart joined but no place check'})
            re_ = restart.get('entities')
            check('server.entity_persist',
                  bool(re_ and re_.get('all_ok')),
                  re_ if re_ else {'error': 'restart joined but no entity check'})
        else:
            check('server.fillbiome_persist', True,
                  {'note': 'restart not attempted for this target'})
            check('server.data_persist', True,
                  {'note': 'restart not attempted for this target'})
            check('server.recipe_persist', True,
                  {'note': 'restart not attempted for this target'})
            check('server.place_persist', True,
                  {'note': 'restart not attempted for this target'})
            check('server.entity_persist', True,
                  {'note': 'restart not attempted for this target'})
    except Exception as exc:  # noqa: BLE001
        result['error'] = repr(exc)
        print('[heavy-join] ERROR: %r' % (exc,), flush=True)
        if os.environ.get('HEAVY_JOIN_TRACEBACK'):
            import traceback
            traceback.print_exc()
        # Round 51: a mod shutdown cleanup pass (fabric event/jar-cache errors) can push
        # process exit past 2 s; wait 5 s before treating it as a hang.
        rc = hp.wait_exit(5.0)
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

    # ---- 6b. mod-block persistence + clean world save (round 25) ----
    rp = result['evidence'].get('restart_persist', {})
    rp_ok = bool(rp.get('attempted') and rp.get('sidecar_has_block')
                 and rp.get('joined') and rp.get('modblock_observed')
                 and rp.get('vanilla_observed') and rp.get('first_save_clean')
                 and rp.get('second_save_clean'))
    _tgt = result.get('target', {})
    hand_blocks_now = _tgt.get('hand_blocks') or [
        b for b in _tgt.get('blocks', []) if b in _tgt.get('items', [])]
    check('server.modblock_persistence', rp_ok if hand_blocks_now else True,
          {k: rp.get(k) for k in ('attempted', 'placed_at', 'sidecar_exists',
                                  'sidecar_has_block', 'first_save_clean', 'sidecar_log',
                                  'joined', 'modblock_observed', 'vanilla_observed',
                                  'second_save_clean', 'second_region_ok', 'replies',
                                  'sidecar_lines', 'modlog')})
    check('server.world_save_clean', 'region 写回失败' not in read_log(host_log),
          [ln for ln in read_log(host_log).splitlines() if 'region 写回' in ln][-3:])

    # ---- 6c. saved-world content verification (round 96) ----
    # Diff the saved <out>/world/region against the staged source world region and
    # evaluate target['world_assert']. A command reply alone never proves a block
    # was persisted; this check does (evidence kept in result['evidence']['world_content']).
    wa_spec = tgt.get('world_assert')
    world_content = {'applicable': bool(wa_spec), 'verified': False,
                     'source_region': str(world_src / 'region'),
                     'saved_region': str(world / 'region')}
    if wa_spec:
        try:
            wres = verify_world_assert(world_src / 'region', world / 'region', wa_spec)
            world_content.update(wres)
            world_content['applicable'] = True
            check('content.world_content_verified', wres['verified'],
                  {'checks': wres['checks'], 'diff': wres['diff_total'],
                   'non_air_diff': wres['non_air_diff'],
                   'y': [wres['y_min'], wres['y_max']],
                   'counts': wres['plain_counts']})
        except Exception as wexc:  # noqa: BLE001
            world_content['error'] = repr(wexc)
            check('content.world_content_verified', False, repr(wexc))
    result['evidence']['world_content'] = world_content
    world_content_verified = bool(world_content.get('verified'))

    # ---- 7. verdict (round2: separate join/root, bridge, tri-state content, real gaps) ----
    # Round 62: if the flow aborted before the content phase (e.g. host crash / early join
    # failure), verdict assembly must still produce an honest failed result instead of raising
    # UnboundLocalError. Defaults mean "nothing observed".
    if 'usable_blocks' not in locals():
        usable_blocks = java_blocks = recognized_blocks = 0
        usable_items = java_items = recognized_items = 0
        usable_entities = java_entities = recognized_entities = 0
        registered_commands = usable_commands = explicit_fail_commands = 0
        expect_total = expect_met = 0
        expects_usable_cmd = False
        mod_blocks = mod_items = mod_entities = mod_commands = []
        mod_content = {'has_banner': False, 'unknown_command': True, 'sections': [],
                       'entries_count': 0, 'all_mod_namespace_hits': {}, 'section_hits': {}}
        tree_info = {'expected_mod_token_visible': False}
    if result.pop('pending_summary_check', False):
        end = time.monotonic() + 20.0
        while time.monotonic() < end:
            if SUMMARY_RE.search(read_log(host_log)):
                break
            time.sleep(0.2)
        if SUMMARY_RE.search(read_log(host_log)):
            check('server.mod_summary_printed', True)
        else:
            check('server.mod_summary_printed', False, 'no [mod] summary line')
    join_ok = all(result['checks'].get(k, False) for k in (
        'client.reached_play', 'client.login_success',
        'client.config_registry_data_received', 'client.join_game_received',
        'client.sync_position_received', 'client.chunks_received',
        'config.registry_data_has_vanilla_entries'))
    root_ok = log['root_initialized'] and not log['root_failed']

    # A token on the wire, a registry entry and an executable command are distinct
    # observations. None of these alone demonstrates an in-world block/item/entity.
    world_action = any((usable_blocks, usable_items, usable_entities))
    wire_evidence = bool(reg['mod_namespace_entry_count'] or reg['raw_mod_namespace_tokens'] or tags_mod_tokens)
    recognized_any = any([
        recognized_blocks > 0, recognized_items > 0, recognized_entities > 0,
        registered_commands > 0, mod_content['has_banner'],
        tree_info['expected_mod_token_visible'],
    ])
    content_state = ('world_content' if world_content_verified else
                     'world_command_only' if world_action else 'command_only' if usable_commands
                     else 'wire_only' if wire_evidence else 'java_only' if recognized_any else 'none')
    # A positive reply does not prove a block state, slot or entity identity.
    # Round 96: only an independent saved-world region diff (target['world_assert'])
    # promotes world_effect_verified/content_visible; command replies still do not.
    content_visible = bool(world_content_verified)
    content_java_only = (content_state == 'java_only')

    # bridge checks: did the Java content/command bridge take effect on this root?
    bridge_checks = {
        'root_initialized': root_ok,
        'command_tree_has_mod_tokens':
            tree_info['expected_mod_token_visible'] if expected_cmd_tokens else True,
        'all_mod_commands_registered':
            (registered_commands == len(mod_commands)) if mod_commands else True,
        'command_expectations_met': (expect_met == expect_total),
        'mod_commands_usable_as_expected':
            (usable_commands >= sum(1 for e in cmd_expect.values() if e == 'usable'))
            if expects_usable_cmd else True,
        'mod_content_command_works': mod_content['has_banner'],
        'blocks_recognized':
            (recognized_blocks == len(mod_blocks)) if mod_blocks else True,
        'items_recognized':
            (recognized_items == len(mod_items)) if mod_items else True,
        'entities_recognized':
            (recognized_entities == len(mod_entities)) if mod_entities else True,
    }
    bridge_expected = root_ok
    bridge_ok = bool(bridge_expected and all(bridge_checks.values()))
    bridge_status = ('root_failed' if not bridge_expected
                     else ('ok' if bridge_ok else 'incomplete'))

    content_reason = []
    if not root_ok:
        content_reason.append('目标根未完成 init')
    if not world_content_verified:
        if reg['mod_namespace_entry_count'] == 0 and not reg['raw_mod_namespace_tokens']:
            content_reason.append('Config Registry Data(0x07) 无 mod 命名空间条目（仅 C++ 生成表；需 native 扩展）')
        if not tags_mod_tokens:
            content_reason.append('Update Tags(0x0D) 无 mod 命名空间（仅原版 tags）')
    if expected_cmd_tokens and not tree_info['expected_mod_token_visible']:
        content_reason.append('PLAY 命令树(0x10) 无目标 mod 命令名 %s（CommandRegistrationCallback 未派发/命令桥未生效）'
                              % expected_cmd_tokens)
    if not mod_content['has_banner']:
        content_reason.append('/mod-content 不可用（无 "Mod content registered in Java registry" 首行；ModContentBridge 未生效）')
    for c in mod_commands:
        if not c['expect_met']:
            content_reason.append('命令 /%s 期望=%s 实际=%s（%s）'
                                  % (c['cmd'], c['expect'], c['state'], c['reply'][:100]))
    if mod_blocks:
        if recognized_blocks < len(mod_blocks):
            content_reason.append('/setblock 对 mod 方块仍 Unknown（%d/%d 未识别为 Java 注册）'
                                  % (len(mod_blocks) - recognized_blocks, len(mod_blocks)))
        elif usable_blocks == 0:
            content_reason.append('mod 方块 Java 已注册但世界层不可用（java_only: %d/%d；C++ 方块表 1166/29671 仅原版）'
                                  % (java_blocks, len(mod_blocks)))
    if mod_items:
        if recognized_items < len(mod_items):
            content_reason.append('/give 对 mod 物品仍 Unknown（%d/%d 未识别为 Java 注册）'
                                  % (len(mod_items) - recognized_items, len(mod_items)))
        elif usable_items == 0:
            content_reason.append('mod 物品 Java 已注册但世界层不可用（java_only: %d/%d；Material/ItemRegistryIds 1505 仅原版）'
                                  % (java_items, len(mod_items)))
    if mod_entities:
        if recognized_entities < len(mod_entities):
            content_reason.append('/summon 对 mod 实体仍 Unknown（%d/%d 未识别为 Java 注册）'
                                  % (len(mod_entities) - recognized_entities, len(mod_entities)))
        elif usable_entities == 0:
            content_reason.append('mod 实体 Java 已注册但世界层不可用（java_only: %d/%d；C++ mob 池 157 仅原版）'
                                  % (java_entities, len(mod_entities)))

    if not (join_ok and root_ok):
        summary = 'JOIN_OR_ROOT_FAILED'
    elif content_state == 'world_content':
        summary = 'JOIN_OK; root init; MOD WORLD CONTENT VERIFIED (saved-world region diff)'
    elif content_state == 'world_command_only':
        summary = 'JOIN_OK; root init; at least one world command succeeded (see content_summary)'
    elif content_state == 'command_only':
        summary = 'JOIN_OK; root init; MOD COMMAND ONLY (no world content demonstrated)'
    elif content_state == 'wire_only':
        summary = 'JOIN_OK; root init; MOD WIRE DATA ONLY (no world content demonstrated)'
    elif content_state == 'java_only':
        summary = ('JOIN_OK; root init; mod content JAVA-ONLY (commands/registry; '
                   'world layer not usable)')
    else:
        summary = 'JOIN_OK; root init; mod content NOT in runtime (real gaps)'
    if root_ok and not bridge_ok:
        summary += ' [bridge incomplete]'
    result['verdict'] = {
        'root_initialized': root_ok,
        'join_ok': join_ok,
        'bridge_expected': bridge_expected,
        'bridge_ok': bridge_ok,
        'bridge_status': bridge_status,
        'bridge_checks': bridge_checks,
        'content_state': content_state,
        'world_content_verified': world_content_verified,
        'world_command_accepted': world_action,
        'world_effect_verified': content_visible,
        'mod_command_accepted': bool(usable_commands),
        'mod_wire_evidence': wire_evidence,
        'content_visible_in_runtime': content_visible,
        'content_java_only': content_java_only,
        'content_in_java_registry': recognized_any,
        'content_not_visible_reasons': content_reason,
        'world_content': world_content,
        'summary': summary,
        'failed_checks': result['failed_checks'],
    }
    result['duration_s'] = round(time.monotonic() - t_start, 1)
    result['startup'] = startup

    # ---- 8. write evidence ----
    wire_src = bot_for_wire if bot_for_wire is not None else bot
    wire = [{'state': s, 'pid': '0x%02X' % p, 'bytes': n} for s, p, n in
            (wire_src.wire if wire_src is not None else [])]
    (out / 'wire.json').write_text(json.dumps(wire, indent=1), encoding='utf8')
    result['evidence']['custom_payloads_received'] = CUSTOM_PAYLOAD_EVIDENCE[:40]
    (out / 'result.json').write_text(json.dumps(result, indent=2, ensure_ascii=False),
                                     encoding='utf8')
    print('[heavy-join] %s -> %s | %s | failed_checks=%s | %.1fs'
          % (slug, result['verdict']['summary'],
             'root_init=%s join=%s content_state=%s bridge_ok=%s' % (
                 root_ok, join_ok, content_state, bridge_ok),
             result['failed_checks'], result['duration_s']), flush=True)
    return result


def main() -> int:
    ap = argparse.ArgumentParser(description=__doc__,
                                 formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument('--slug', action='append', default=None,
                    help='target slug (repeatable; default: the 3 required roots)')
    ap.add_argument('--all', action='store_true', help='run all listed targets')
    ap.add_argument('--host', default='build/lite-host/heavy-r5/final/mcchajian_host.exe')
    ap.add_argument('--classes', default=ROOT / 'java/rt/build/classes')
    ap.add_argument('--demo', default=ROOT / 'java/demo/build/classes')
    ap.add_argument('--strict', action='store_true', help='also fail on any failed gameplay check')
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
    args.multi_target = len(slugs) > 1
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
                    and r['verdict']['root_initialized']
                    and (not args.strict or not r['verdict']['failed_checks']) for r in results) else 1


if __name__ == '__main__':
    sys.exit(main())
