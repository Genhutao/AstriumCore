#!/usr/bin/env python3
"""Verify the official 26.4 GUI directly against an already running loopback preview.

On Windows with the pinned client staged, --prepare-only builds the probe
without starting either endpoint. The live mode needs the listener's log and the
exact saved world it serves. A fresh output directory collects all evidence.
"""

import argparse
import hashlib
import json
import math
import os
from dataclasses import dataclass, replace
from pathlib import Path
import re
import subprocess
import sys
import time
from types import SimpleNamespace
from zipfile import ZIP_DEFLATED, ZipFile

import modern_client
import native_778_scripted as scripted


ROOT = modern_client.ROOT
WORKSPACE = Path(__file__).resolve().parents[2]
SCRIPT_INPUT_SOURCE = Path(__file__).with_name('NativeRoamInput.java')
RELEASE_AGENT = WORKSPACE / 'dist/agent.jar'
RELEASE_AGENT_SHA256 = '5001f9d933b79950e90d6f58135ae5f5d63a3fdee06c5a5459fce095ac1a3e65'
STOCK_CLIENT_SHA256 = '14299f656b8cd21c26192296a43617c345479f7223e7e58b5383c90e3c459bb3'
GUI_AGENT = ROOT / 'astrium-client-first-batch.jar'  # Already exercised by the official GUI harness.
GUI_AGENT_SHA256 = '521986c9642680c5ae422399d11047062d087cd5aefe84207faa9e6c85621904'
PROBE = 'fixture.NativePreviewProbe'
MIN_MOVEMENT = 0.25
MAX_MOVEMENT = 6.0
KEY_SECONDS = 0.20
POSE_TOLERANCE = 0.000001
ROAM_OUTPUT = re.compile(r'native-778-direct-roam-[A-Za-z0-9_-]{1,16}')
PINNED_NATURAL = ROOT / 'official-26-4-natural-04'
NATURAL_FILES_SHA256 = '9584a3cbf0128bbbdc6a61d5916eb035b73ab05228d859551ab993830cffd68c'
ROAM_RADIUS = 5
EXTRA_POS = (0, 16, 48)
EXTRA_CHUNK = (0, 3)
EXTRA_BLOCK = 'minecraft:granite'
EXTRA_BIOME = 'minecraft:lush_caves'
START_CENTER = (0, 0)
OUTBOUND = ((0, 0), (0, 1), (0, 2), (0, 3))
ROUND_TRIP = (*OUTBOUND, (0, 2), (0, 1), (0, 0))
# Stop well inside the target chunks, leaving room for normal spectator deceleration.
OUTBOUND_Z = 52.0
RETURN_Z = 10.0

# This client-side observation uses stock 26.4 objects. It neither changes the
# player's pose nor intercepts/manufactures packets. Astrium supplies only the tick hook.
JAVA_SOURCE = '''package fixture;

import astrium.ClientMod;
import astrium.Events;
import java.io.IOException;
import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Locale;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientChunkCache;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.ChestBlockEntity;
import net.minecraft.world.level.block.entity.SpawnerBlockEntity;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.status.ChunkStatus;

public final class NativePreviewProbe implements ClientMod {
    private final Path telemetry = Path.of(System.getProperty("astrium.preview778.telemetry"));
    private final boolean natural = Boolean.getBoolean("astrium.preview778.natural");
    private final boolean roam = Boolean.getBoolean("astrium.preview778.roam");
    private final String control = System.getProperty("astrium.preview778.control");
    private final NativeRoamInput input = control == null ? null : new NativeRoamInput(control,
            Double.parseDouble(System.getProperty("astrium.preview778.outboundZ")),
            Double.parseDouble(System.getProperty("astrium.preview778.returnZ")));
    private boolean ready;
    private int centerX;
    private int centerZ;
    private int previousX;
    private int previousZ;
    private double lastX = Double.NaN;
    private double lastY = Double.NaN;
    private double lastZ = Double.NaN;
    private double lastWindowX = Double.NaN;
    private double lastWindowY = Double.NaN;
    private double lastWindowZ = Double.NaN;
    private Field storageField;
    private Field centerXField;
    private Field centerZField;
    private static final BlockPos EXTRA_SAMPLE = new BlockPos(0, 16, 48);

    @Override
    public void onInitializeClient() {
        Events.onClientTick(this::sample);
    }

    private static LevelChunk loadedChunk(ClientLevel level, int cx, int cz) {
        LevelChunk chunk = level.getChunkSource().getChunk(cx, cz, ChunkStatus.FULL, false);
        return chunk != null && chunk.getPos().x() == cx && chunk.getPos().z() == cz ? chunk : null;
    }

    private static boolean matchesSavedColumn(ClientLevel level, int x, int z) {
        LevelChunk chunk = loadedChunk(level, Math.floorDiv(x, 16), Math.floorDiv(z, 16));
        if (chunk == null || !chunk.getBlockState(new BlockPos(x, -64, z)).is(Blocks.BEDROCK)
                || chunk.getBlockState(new BlockPos(x, -60, z)) != Blocks.GRASS_BLOCK.defaultBlockState()
                || !chunk.getBlockState(new BlockPos(x, -59, z)).is(Blocks.AIR)) {
            return false;
        }
        for (int y = -63; y <= -61; y++) {
            if (!chunk.getBlockState(new BlockPos(x, y, z)).is(Blocks.DIRT)) return false;
        }
        return true;
    }

    private static boolean matchesNaturalTerrain(ClientLevel level, int x, int z) {
        var column = loadedChunk(level, Math.floorDiv(x, 16), Math.floorDiv(z, 16));
        var samples = loadedChunk(level, -2, -2);
        var center = loadedChunk(level, 0, 0);
        var dungeon = loadedChunk(level, 1, -2);
        if (column == null || samples == null || center == null || dungeon == null
                || !column.getBlockState(new BlockPos(x, -64, z)).is(Blocks.BEDROCK)) return false;
        var section = samples.getSections()[samples.getSectionIndex(12)];
        // Both observations are in a single old 4x4x4 biome cell, but 26.4
        // stores a different biome at each of these two stone positions.
        if (!section.getBlockState(0, 12, 0).is(Blocks.STONE) || !section.getBlockState(0, 15, 0).is(Blocks.STONE)
                || !section.getBiome(0, 12, 0).is(Biomes.LUSH_CAVES)
                || !section.getBiome(0, 15, 0).is(Biomes.JUNGLE)) return false;
        var log = center.getBlockState(new BlockPos(10, 68, 13));
        if (!log.is(Blocks.OAK_LOG) || log.getValue(BlockStateProperties.AXIS) != Direction.Axis.X) return false;
        var chestPos = new BlockPos(17, 42, -27);
        var chest = dungeon.getBlockState(chestPos);
        if (!chest.is(Blocks.CHEST) || chest.getValue(BlockStateProperties.HORIZONTAL_FACING) != Direction.EAST
                || !(dungeon.getBlockEntity(chestPos, LevelChunk.EntityCreationType.CHECK) instanceof ChestBlockEntity)) return false;
        var spawnerPos = new BlockPos(19, 42, -27);
        if (!(dungeon.getBlockEntity(spawnerPos, LevelChunk.EntityCreationType.CHECK) instanceof SpawnerBlockEntity spawner)) return false;
        var tag = spawner.getUpdateTag(level.registryAccess());
        return tag.getCompoundOrEmpty("SpawnData").getCompoundOrEmpty("entity").getStringOr("id", "")
                .equals("minecraft:zombie");
    }

    // Read only the pinned 26.4 cache's own packet-updated center, never infer it from the player.
    private Object currentStorage(ClientChunkCache cache) throws ReflectiveOperationException {
        if (storageField == null) {
            storageField = ClientChunkCache.class.getDeclaredField("storage");
            storageField.setAccessible(true);
            centerXField = storageField.getType().getDeclaredField("viewCenterX");
            centerZField = storageField.getType().getDeclaredField("viewCenterZ");
            centerXField.setAccessible(true);
            centerZField.setAccessible(true);
        }
        return storageField.get(cache);
    }

    private static int missingDeparted(ClientLevel level, int fromX, int fromZ, int toX, int toZ) {
        int absent = 0;
        for (int z = fromZ - 2; z <= fromZ + 2; z++) {
            for (int x = fromX - 2; x <= fromX + 2; x++) {
                if (Math.abs(x - toX) <= 2 && Math.abs(z - toZ) <= 2) continue;
                if (loadedChunk(level, x, z) == null) absent++;
            }
        }
        return absent;
    }

    private void sampleRoam(ClientLevel level, double x, double y, double z, float yaw, float pitch) {
        String pose = String.format(Locale.ROOT, "%.9f %.9f %.9f %.9f %.9f", x, y, z, yaw, pitch);
        StringBuilder records = new StringBuilder();
        if (x != lastX || y != lastY || z != lastZ) {
            records.append("TRACK ").append(pose).append('\\n');
            lastX = x;
            lastY = y;
            lastZ = z;
        }
        try {
            var cache = level.getChunkSource();
            var storage = currentStorage(cache);
            int cx = centerXField.getInt(storage), cz = centerZField.getInt(storage);
            int playerCx = (int) Math.floor(x / 16), playerCz = (int) Math.floor(z / 16);
            boolean changed = ready && (cx != centerX || cz != centerZ);
            if (cx == playerCx && cz == playerCz && (ready || (cx == 0 && cz == 0))
                    && (!ready || changed || x != lastWindowX || y != lastWindowY || z != lastWindowZ)) {
                int count = 0;
                for (int dz = -2; dz <= 2; dz++) {
                    for (int dx = -2; dx <= 2; dx++) {
                        if (loadedChunk(level, cx + dx, cz + dz) != null) count++;
                    }
                }
                int total = cache.getLoadedChunksCount();
                if (count == 25 && total == 25) {
                    int fromX = changed ? centerX : previousX, fromZ = changed ? centerZ : previousZ;
                    String block = "-", biome = "-";
                    var extra = loadedChunk(level, 0, 3);
                    if (extra != null) {
                        var pos = EXTRA_SAMPLE;
                        var section = extra.getSections()[extra.getSectionIndex(pos.getY())];
                        block = BuiltInRegistries.BLOCK.getKey(extra.getBlockState(pos).getBlock()).toString();
                        biome = section.getBiome(pos.getX() & 15, pos.getY() & 15, pos.getZ() & 15).getRegisteredName();
                    }
                    boolean initialTerrain = cx == 0 && cz == 0
                            && matchesNaturalTerrain(level, (int) Math.floor(x), (int) Math.floor(z));
                    records.append(String.format(Locale.ROOT, "%s %s %d %d %d %d %d %d %d %d %s %s %d%n",
                            ready ? "WINDOW" : "READY", pose, cx, cz, count, total, fromX, fromZ,
                            missingDeparted(level, fromX, fromZ, cx, cz), missingDeparted(level, 0, 0, cx, cz),
                            block, biome, initialTerrain ? 1 : 0));
                    previousX = fromX;
                    previousZ = fromZ;
                    centerX = cx;
                    centerZ = cz;
                    ready = true;
                    lastWindowX = x;
                    lastWindowY = y;
                    lastWindowZ = z;
                }
            }
            if (!records.isEmpty()) Files.writeString(telemetry, records, StandardOpenOption.APPEND);
        } catch (IOException | ReflectiveOperationException ex) {
            throw new IllegalStateException("Could not record official 26.4 chunk cache", ex);
        }
    }

    private void sample() {
        Minecraft game = Minecraft.getInstance();
        var listener = game.getConnection();
        var level = game.level;
        var player = game.player;
        boolean eligible = listener != null && level != null && player != null && listener.hasClientLoaded()
                && game.gui.screen() == null && player.isSpectator() && Level.OVERWORLD.equals(level.dimension());
        if (!eligible) {
            if (input != null) input.tick(game, false, false, Double.NaN);
            return;
        }
        double x = player.getX(), y = player.getY(), z = player.getZ();
        if (roam) {
            sampleRoam(level, x, y, z, player.getYRot(), player.getXRot());
            if (input != null) input.tick(game, !game.isPaused(), ready, z);
            return;
        }
        if (ready && x == lastX && y == lastY && z == lastZ) return;
        int bx = player.getBlockX(), bz = player.getBlockZ();
        if (!(natural ? matchesNaturalTerrain(level, bx, bz) : matchesSavedColumn(level, bx, bz))) return;
        if (!ready) {
            centerX = Math.floorDiv(bx, 16);
            centerZ = Math.floorDiv(bz, 16);
        }
        int count = 0;
        for (int cz = centerZ - 2; cz <= centerZ + 2; cz++) {
            for (int cx = centerX - 2; cx <= centerX + 2; cx++) {
                if (loadedChunk(level, cx, cz) != null) count++;
            }
        }
        if (count != 25) return;
        String line = String.format(Locale.ROOT, "%s %.9f %.9f %.9f %.9f %.9f %d %d %d%n",
                ready ? "POSE" : "READY", x, y, z, player.getYRot(), player.getXRot(), centerX, centerZ, count);
        try {
            Files.writeString(telemetry, line, StandardOpenOption.APPEND);
        } catch (IOException ex) {
            throw new IllegalStateException("Could not record official 26.4 terrain probe", ex);
        }
        ready = true;
        lastX = x;
        lastY = y;
        lastZ = z;
    }
}
'''


MOVEMENT = re.compile(r'\[778\] movement accepted conn=(\d+) moves=(\d+) '
                      r'x=(-?\d+\.\d+) y=(-?\d+\.\d+) z=(-?\d+\.\d+)')
HEARTBEAT = re.compile(r'\[778\] keepalive echoed conn=(\d+) id=(-?\d+)')
WINDOW_SENT = re.compile(r'\[778\] chunk window sent conn=(\d+) batch=(\d+) '
                         r'cx=(-?\d+) cz=(-?\d+) add=(\d+) forget=(\d+)(?=\r?\n)')
WINDOW_ACK = re.compile(r'\[778\] chunk batch acknowledged conn=(\d+) batch=(\d+)(?=\r?\n)')
MARKERS = {
    'teleport': re.compile(r'\[778\] teleport acknowledged conn=(\d+)'),
    'batch': re.compile(r'\[778\] chunk batch acknowledged conn=(\d+)'),
    'loaded': re.compile(r'\[778\] player loaded conn=(\d+)'),
}


def digest(path):
    with path.open('rb') as file:
        return hashlib.file_digest(file, 'sha256').hexdigest()


def snapshot(world):
    if not (world / 'level.dat').is_file():
        raise ValueError(f'Not a saved world: {world}')
    return {file.relative_to(world).as_posix(): digest(file)
            for file in sorted(world.rglob('*')) if file.is_file()}


def verify_roam_fixture(world, files=None):
    files = snapshot(world) if files is None else files
    inventory = json.dumps(files, sort_keys=True, separators=(',', ':')).encode('ascii')
    if len(files) != 30 or hashlib.sha256(inventory).hexdigest() != NATURAL_FILES_SHA256:
        raise ValueError('Roaming requires the unmodified pinned natural-04 30-file world')
    # Independent read-only decode of the expected sample, never sourced from host packets.
    import natural_778_fixture as saved

    terrain = saved.World(world / saved.TERRAIN_PATH)
    chunk = terrain.read(EXTRA_CHUNK)
    if chunk is None or chunk['status'].as_kind(8) != 'minecraft:full' or chunk['isLightOn'].as_kind(1) != 1:
        raise ValueError(f'Pinned sample chunk is not full and lit: {EXTRA_CHUNK}')
    x, y, z = EXTRA_POS
    section = next(s for s in chunk['sections'].as_kind(9)[1] if s['Y'].as_kind(1) == y // 16)
    index = saved.index_from_xyz(x, y, z)
    _, blocks, block_indexes, _, _ = saved.decode_palette(section['block_states'], 4)
    _, biomes, biome_indexes, _, _ = saved.decode_palette(section['biomes'], 1)
    _, block = saved.block_entry(blocks[block_indexes[index]])
    biome = biomes[biome_indexes[index]].as_kind(8)
    if block != {'id': EXTRA_BLOCK} or biome != EXTRA_BIOME or len(biomes) < 2:
        raise ValueError(f'Pinned sample differs from the expected block and mixed-section biome: {block}, {biome}')
    return {'pos': EXTRA_POS, 'chunk': EXTRA_CHUNK, 'block': EXTRA_BLOCK, 'biome': EXTRA_BIOME,
            'section_biome_palette_size': len(biomes), 'source_inventory_sha256': NATURAL_FILES_SHA256}


def wait_for(process, seconds, message, check):
    deadline = time.monotonic() + seconds
    while time.monotonic() < deadline:
        if process.poll() is not None:
            raise RuntimeError(f'Official client exited with code {process.returncode} while {message}')
        result = check()
        if result is not None:
            return result
        time.sleep(0.15)
    raise TimeoutError(message)


def prepare(output, port, username, *, natural=False, roam=False, scripted_roam=False):
    metadata, libraries, logging = modern_client.verified_inputs()
    gui_agent, gui_agent_sha256 = (RELEASE_AGENT, RELEASE_AGENT_SHA256) if scripted_roam else (GUI_AGENT, GUI_AGENT_SHA256)
    for path, expected in ((modern_client.CLIENT, STOCK_CLIENT_SHA256), (gui_agent, gui_agent_sha256)):
        if digest(path) != expected:
            raise ValueError(f'Wrong SHA-256 for {path}')
    # Preserve the existing staged assets; put writable instance options/logs under this run.
    old_games = modern_client.GAMES
    try:
        modern_client.GAMES = output / 'games'
        command = modern_client.command(SimpleNamespace(port=port, instance=output.name,
                                                         username=username, dry_run=False),
                                        metadata, libraries, logging)
    finally:
        modern_client.GAMES = old_games
    env = {key: value for key, value in os.environ.items() if key.upper() not in command['unset_environment']}
    source = output / 'NativePreviewProbe.java'
    source.write_text(JAVA_SOURCE, encoding='utf-8')
    classes = output / 'classes'
    classes.mkdir()
    mods = output / 'mods'
    mods.mkdir()
    game_classpath = command['argv'][command['argv'].index('-cp') + 1]
    classpath = os.pathsep.join((str(gui_agent), game_classpath))
    javac = modern_client.JAVA.with_name('javac.exe')
    # Stock dependencies reference optional compile-only JetBrains annotations absent from the launcher classpath.
    subprocess.run([str(javac), '--release', '25', '-proc:none', '-encoding', 'UTF-8', '-Xlint:all,-classfile', '-Werror',
                    '-cp', classpath, '-d', str(classes), str(source), str(SCRIPT_INPUT_SOURCE)],
                   cwd=output, env=env, check=True, timeout=60)
    probe_jar = mods / 'native-preview-probe.jar'
    with ZipFile(probe_jar, 'x', ZIP_DEFLATED) as jar:
        for item in sorted(classes.rglob('*.class')):
            jar.write(item, item.relative_to(classes).as_posix())
        jar.writestr('astrium.mod.json', json.dumps({'id': 'native_preview_probe', 'version': '1', 'entrypoint': PROBE}))
    telemetry = output / 'client-terrain.txt'
    telemetry.touch(exist_ok=False)
    command['argv'][1:1] = [f'-javaagent:{gui_agent}', f'-Dastrium.mods.dir={mods}',
                            '-Dastrium.example=off', f'-Dastrium.preview778.telemetry={telemetry}',
                            f'-Dastrium.preview778.natural={str(natural).lower()}']
    if roam:
        command['argv'].insert(1, '-Dastrium.preview778.roam=true')
    command['fixture_hashes'] = {str(modern_client.CLIENT): STOCK_CLIENT_SHA256, str(gui_agent): gui_agent_sha256,
                                 str(probe_jar): digest(probe_jar), str(Path(__file__).resolve()): digest(Path(__file__)),
                                 str(SCRIPT_INPUT_SOURCE.resolve()): digest(SCRIPT_INPUT_SOURCE),
                                 str(scripted.SOURCE.resolve()): digest(scripted.SOURCE),
                                 str(Path(__file__).with_name('native_778_scripted.py').resolve()):
                                     digest(Path(__file__).with_name('native_778_scripted.py')),
                                 str(Path(__file__).with_name('test_native_778.py').resolve()):
                                     digest(Path(__file__).with_name('test_native_778.py'))}
    if scripted_roam:
        control = output / 'control'
        control.mkdir()
        (control / 'input.txt').touch(exist_ok=False)
        mouse, mouse_hash = scripted.build_mouse_agent(output, modern_client.JAVA, modern_client.CLIENT, gui_agent,
                                                       game_classpath, env)
        command['fixture_hashes'][str(mouse)] = mouse_hash
        command['argv'][1:1] = [f'-javaagent:{mouse}={modern_client.CLIENT}', '-Xverify:all',
                                f'-Dastrium.preview778.control={control}',
                                f'-Dastrium.preview778.outboundZ={OUTBOUND_Z}', f'-Dastrium.preview778.returnZ={RETURN_Z}']
    if len(subprocess.list2cmdline(command['argv']).encode('utf-16-le')) // 2 >= 32767:
        raise ValueError('Windows process command line is too long')
    (output / 'client-command.json').write_text(json.dumps(command, indent=2) + '\n', encoding='utf-8')
    return command, env, telemetry, probe_jar


def poses(telemetry):
    # Ignore a final partial record while the client is writing it.
    text = telemetry.read_text(encoding='ascii')
    for line in text.split('\n')[:-1]:
        marker, x, y, z, yaw, pitch, cx, cz, count = line.split()
        pose = tuple(map(float, (x, y, z, yaw, pitch)))
        center = (int(cx), int(cz))
        if marker not in {'READY', 'POSE'} or not all(map(math.isfinite, pose)) or int(count) != 25:
            raise ValueError(f'Invalid client terrain record: {line}')
        yield marker, pose, center


def log_delta(path, offset):
    with path.open('rb') as log:
        log.seek(0, os.SEEK_END)
        if log.tell() < offset:
            raise RuntimeError('Native log was truncated during acceptance')
        log.seek(offset)
        return log.read().decode('utf-8', errors='replace')


def correlate(ready, samples, native_log):
    start, center = ready
    # Ignore an incomplete line while the native logger is still writing it.
    native_log = native_log.rpartition('\n')[0]
    ack = {key: {int(match[1]) for match in regex.finditer(native_log)} for key, regex in MARKERS.items()}
    echoed = {int(match[1]): int(match[2]) for match in HEARTBEAT.finditer(native_log) if int(match[2]) == 1}
    candidates = set.intersection(set(echoed), *ack.values())
    for match in MOVEMENT.finditer(native_log):
        conn, sequence = int(match[1]), int(match[2])
        if conn not in candidates:
            continue
        accepted = tuple(map(float, match.groups()[2:]))
        for marker, pose, sample_center in samples:
            if marker != 'POSE' or sample_center != center:
                continue
            if math.dist(pose[:3], accepted) > POSE_TOLERANCE:
                continue
            delta = math.hypot(pose[0] - start[0], pose[2] - start[2])
            if delta < MIN_MOVEMENT or math.dist(start[:3], pose[:3]) > MAX_MOVEMENT:
                continue
            if any(abs(math.floor(pose[i] / 16) - center[j]) > 2 for j, i in enumerate((0, 2))):
                continue
            return {'connection': conn, 'movement_sequence': sequence, 'keepalive_id': echoed[conn],
                    'spawn': start, 'window_center_chunk': center, 'stock_end': pose,
                    'native_end': accepted, 'horizontal_displacement_blocks': delta,
                    'loaded_chunks': 25, 'verified_terrain': 'bedrock -64, dirt -63..-61, grass -60, air -59'}
    return None


@dataclass(frozen=True)
class RoamWindow:
    marker: str
    pose: tuple[float, ...]
    center: tuple[int, int]
    loaded: int
    cache_total: int
    previous: tuple[int, int]
    previous_absent: int
    initial_absent: int
    block: str
    biome: str
    initial_terrain: bool


def roam_telemetry(telemetry):
    track, windows = [], []
    text = telemetry.read_text(encoding='ascii')
    for line in text.split('\n')[:-1]:
        marker, *fields = line.split()
        pose = tuple(map(float, fields[:5]))
        if len(pose) != 5 or not all(map(math.isfinite, pose)):
            raise ValueError(f'Invalid roaming pose: {line}')
        if marker == 'TRACK' and len(fields) == 5:
            track.append(pose)
        elif marker in {'READY', 'WINDOW'} and len(fields) == 16 and fields[-1] in {'0', '1'}:
            cx, cz, loaded, total, px, pz, previous_absent, initial_absent = map(int, fields[5:13])
            windows.append(RoamWindow(marker, pose, (cx, cz), loaded, total, (px, pz), previous_absent,
                                      initial_absent, fields[13], fields[14], fields[15] == '1'))
        else:
            raise ValueError(f'Invalid roaming telemetry: {line}')
    return track, windows


def window_chunks(center):
    cx, cz = center
    return {(cx + dx, cz + dz) for dz in range(-2, 3) for dx in range(-2, 3)}


def correlate_roam(windows, native_log, route):
    # Correlate in order, including a repeat of a center on the return. A
    # globally observed ACK or an old measurement at that center is not proof.
    groups = []
    for window in windows:
        if not groups or window.center != groups[-1][0].center:
            groups.append([])
        groups[-1].append(window)
    if tuple(group[0].center for group in groups) != route:
        return None
    native_log = native_log[:native_log.rfind('\n') + 1]
    sent = [(m.start(), tuple(map(int, m.groups()))) for m in WINDOW_SENT.finditer(native_log)]
    acks = [(m.start(), tuple(map(int, m.groups()))) for m in WINDOW_ACK.finditer(native_log)]
    teleported = {int(m[1]) for m in MARKERS['teleport'].finditer(native_log)}
    loaded = {int(m[1]) for m in MARKERS['loaded'].finditer(native_log)}
    echoed = {int(m[1]) for m in HEARTBEAT.finditer(native_log) if int(m[2]) == 1}
    spawn_sample = groups[0][0]
    if spawn_sample.marker != 'READY' or math.dist(spawn_sample.pose, (0.5, 71.0, 0.5, 0.0, 0.0)) > POSE_TOLERANCE:
        return None

    for conn in sorted(teleported & loaded & echoed):
        shipments = [(offset, record[1:]) for offset, record in sent if record[0] == conn]
        replies = [(offset, record[1]) for offset, record in acks if record[0] == conn]
        if len(shipments) != len(route) or len(replies) != len(route):
            continue
        moves = [(m.start(), int(m[2]), tuple(map(float, m.groups()[2:])))
                 for m in MOVEMENT.finditer(native_log) if int(m[1]) == conn]
        history, last_sequence = [], 0
        for i, (group, shipment, reply) in enumerate(zip(groups, shipments, replies, strict=True)):
            center = route[i]
            previous = route[max(0, i - 1)]
            retained = window_chunks(center)
            departed = sorted(window_chunks(previous) - retained)
            initial_departed = sorted(window_chunks(START_CENTER) - retained)
            extra_loaded = EXTRA_CHUNK in retained
            required_sample = (EXTRA_BLOCK, EXTRA_BIOME) if extra_loaded else ('-', '-')
            send_at, batch = shipment
            ack_at, ack_batch = reply
            transit_add = 25 if i == 0 else len(retained - window_chunks(previous))
            if (batch != (i + 1, *center, transit_add, len(departed)) or ack_batch != i + 1
                    or not send_at < ack_at or (i and replies[i - 1][0] >= send_at)):
                break
            ready = [w for w in group if w.previous == previous and w.loaded == w.cache_total == 25
                     and w.previous_absent == len(departed) and w.initial_absent == len(initial_departed)
                     and (w.block, w.biome) == required_sample and w.initial_terrain == (center == START_CENTER)
                     and (math.floor(w.pose[0] / 16), math.floor(w.pose[2] / 16)) == center
                     and abs(w.pose[1] - spawn_sample.pose[1]) <= POSE_TOLERANCE]
            match = {}
            if i == 0:
                if spawn_sample not in ready:
                    break
                witness = spawn_sample
            else:
                def scoped(offset, sequence):
                    return (replies[i - 1][0] < offset and sequence > last_sequence
                            and (i + 1 == len(shipments) or offset < shipments[i + 1][0]))

                matched = next(((w, sequence, native_pose) for w in ready for offset, sequence, native_pose in moves
                                if scoped(offset, sequence) and math.dist(w.pose[:3], native_pose) <= POSE_TOLERANCE), None)
                if matched is None:
                    break
                witness, last_sequence, native_pose = matched
                match = {'movement_sequence': last_sequence, 'native_pose': native_pose}
            history.append({'batch': i + 1, 'previous_center': previous, 'stock_cache_center': center,
                            'stock_pose': witness.pose, 'loaded_chunks': witness.loaded,
                            'stock_cache_total': witness.cache_total, 'host_add': transit_add,
                            'host_forget': len(departed), 'host_acknowledged': True,
                            'departed_previous_absent': departed, 'departed_initial_absent': initial_departed,
                            'initial_terrain_verified': witness.initial_terrain,
                            'extra_terrain': {'pos': EXTRA_POS, 'block': witness.block, 'biome': witness.biome}
                            if extra_loaded else None, **match})
        if len(history) == len(route):
            return {'connection': conn, 'keepalive_id': 1, 'spawn': spawn_sample.pose, 'windows': history}
    return None


def focus_roam_window(client, controls, seconds=8):
    # Windows may still be finishing the foreground handoff after the client
    # loads. Retry the existing wrapper, not the key press, and fail closed.
    def focused():
        try:
            controls.focus()
        except RuntimeError:
            return None
        return True

    wait_for(client, seconds, 'waiting for the Minecraft window to acquire exclusive foreground input', focused)


def hold_until(client, controls, key, telemetry, timeout, crossed):
    controls.key(key, True)
    try:
        def position_reached():
            controls.require_focus()
            track, _ = roam_telemetry(telemetry)
            return track[-1] if track and crossed(track[-1][2]) else None

        return wait_for(client, timeout, f'waiting for real {key.upper()} input to reach the target Z', position_reached)
    finally:
        if client.poll() is None:
            try:
                controls.require_focus()
            except RuntimeError:
                controls.focus()  # Reacquire the authorized window only to release the held key.
        controls.key(key, False)


def roam_round_trip(client, controls, telemetry, native_log, log_offset, timeout):
    def verify(route):
        return correlate_roam(roam_telemetry(telemetry)[1], log_delta(native_log, log_offset), route)

    wait_for(client, timeout, 'waiting for initial stock cache, teleport/batch ACK and keepalive',
             lambda: verify((START_CENTER,)))
    focus_roam_window(client, controls)
    outbound = hold_until(client, controls, 'w', telemetry, timeout, lambda z: z >= OUTBOUND_Z)
    wait_for(client, timeout, 'waiting for acknowledged outbound windows and the extra saved terrain', lambda: verify(OUTBOUND))
    returned = hold_until(client, controls, 's', telemetry, timeout, lambda z: z <= RETURN_Z)
    result = wait_for(client, timeout, 'waiting for acknowledged return windows and restored spawn terrain',
                      lambda: verify(ROUND_TRIP))
    result.update(input_method='Win32 GameInput.SendInput (foreground-owned W and S holds)',
                  outbound_target_reached=outbound, return_target_reached=returned,
                  roamed_beyond_initial_window=True, returned_and_reloaded=True, roam_radius=ROAM_RADIUS)
    return result


def wait_status(status_probe, port, online, timeout):
    deadline = time.monotonic() + timeout
    last_error = None
    while time.monotonic() < deadline:
        try:
            result = status_probe(port, online)
            if result is not None:
                return result
        except (OSError, ValueError) as error:
            last_error = error
        time.sleep(0.2)
    raise TimeoutError(f'26.4 STATUS did not reach online={online}: {last_error}')


def scripted_round_trip(client, output, telemetry, native_log, log_offset, timeout, port):
    from test_native_778 import status

    client_log = output / 'client.log'
    control = output / 'control'

    def verify(route):
        return correlate_roam(roam_telemetry(telemetry)[1], log_delta(native_log, log_offset), route)

    def wait_event(event):
        def check():
            scripted.require_mouse_applied(client_log.read_text(encoding='utf-8', errors='replace'))
            return next((e for e in scripted.input_events(control) if e['event'] == event), None)
        return wait_for(client, timeout, f'waiting for stock scripted input {event}', check)

    wait_for(client, timeout, 'waiting for stock spawn cache, teleport/batch ACK and keepalive',
             lambda: verify((START_CENTER,)))
    scripted.require_mouse_applied(client_log.read_text(encoding='utf-8', errors='replace'))
    online = wait_status(status, port, 1, timeout)
    scripted.issue(control, 'forward')
    outbound = wait_event('OUTBOUND_STOP')
    wait_for(client, timeout, 'waiting for acknowledged outbound windows and the extra saved terrain',
             lambda: verify(OUTBOUND))
    scripted.issue(control, 'return')
    returned = wait_event('RETURN_STOP')
    result = wait_for(client, timeout, 'waiting for acknowledged return windows and restored spawn terrain',
                      lambda: verify(ROUND_TRIP))
    scripted.issue(control, 'quit')
    if client.wait(timeout=20) != 0:
        raise RuntimeError(f'Official client did not close cleanly (exit {client.returncode})')
    log_text = client_log.read_text(encoding='utf-8', errors='replace')
    scripted.require_mouse_applied(log_text)
    if log_text.count('<![CDATA[Stopping!]]>') != 1:
        raise ValueError('missing or duplicated normal official client shutdown log')
    # Read exact final evidence, including the coasting ticks just before shutdown.
    final = verify(ROUND_TRIP)
    if final is None or final['connection'] != result['connection']:
        raise ValueError('final 26.4 cache/batch evidence differs after normal client exit')
    native = log_delta(native_log, log_offset)
    conn = result['connection']
    if f'[778] conn={conn} closed' in native:
        raise ValueError('26.4 host reported a protocol error closing the official client')
    accepted = [tuple(map(float, m.groups()[2:])) for m in MOVEMENT.finditer(native) if int(m[1]) == conn]
    track, _ = roam_telemetry(telemetry)
    events = scripted.audit_input(control, track, accepted, spawn=result['spawn'], outbound_z=OUTBOUND_Z,
                                  return_z=RETURN_Z, tolerance=POSE_TOLERANCE)
    offline = wait_status(status, port, 0, timeout)
    final.update(input_method='test-only stock KeyMapping state on the Minecraft client tick; no Win32 input',
                 mouse_turn_isolated=True, input_events=events,
                 status_before_and_after=[online['players'], offline['players']],
                 outbound_target_reached=outbound['z'], return_target_reached=returned['z'],
                 track_positions=len(track), accepted_position_frames=len(accepted),
                 roamed_beyond_initial_window=True, returned_and_reloaded=True, roam_radius=ROAM_RADIUS)
    return final


def exercise(output, command, env, telemetry, world, native_log, timeout, *, port, roam=False, scripted_roam=False):
    if not scripted_roam:
        sys.path.insert(0, str(ROOT.parent / 'traffic'))
        from win32_game_input import GameInput

    for name, expected in command['fixture_hashes'].items():
        if digest(Path(name)) != expected:
            raise ValueError(f'Fixture changed before official client launch: {name}')
    world_before = snapshot(world)
    log_offset = native_log.stat().st_size
    controls = None
    try:
        with (output / 'client.log').open('xb') as out:
            client = subprocess.Popen(command['argv'], cwd=command['cwd'], env=env, stdout=out,
                                      stderr=subprocess.STDOUT)
            try:
                if scripted_roam:
                    result = scripted_round_trip(client, output, telemetry, native_log, log_offset, timeout, port)
                elif roam:
                    wait_for(client, timeout, 'waiting for the initial complete stock cache',
                             lambda: next((w for w in roam_telemetry(telemetry)[1] if w.marker == 'READY'), None))
                    controls = GameInput(client)
                    result = roam_round_trip(client, controls, telemetry, native_log, log_offset, timeout)
                else:
                    start, center = wait_for(client, timeout, 'waiting for stock PLAY spectator and all 25 saved chunks',
                                             lambda: next(((p, c) for mark, p, c in poses(telemetry) if mark == 'READY'), None))
                    controls = GameInput(client)
                    controls.focus()
                    sample_offset = len(list(poses(telemetry)))
                    # Exercise real input; the observer never changes the pose or inserts a packet.
                    controls.tap('w', KEY_SECONDS)
                    result = wait_for(client, timeout, 'waiting for correlated motion and first native keepalive echo',
                                      lambda: correlate((start, center), list(poses(telemetry))[sample_offset:],
                                                        log_delta(native_log, log_offset)))
                if controls is not None:
                    controls.post(0x0010)  # WM_CLOSE to this process's window only.
                    if client.wait(timeout=20) != 0:
                        raise RuntimeError(f'Official client did not close cleanly (exit {client.returncode})')
            finally:
                if client.poll() is None:
                    if controls is not None:
                        try:
                            controls.post(0x0010)
                            client.wait(timeout=5)
                        except (OSError, subprocess.TimeoutExpired):
                            pass
                    if client.poll() is None:
                        client.kill()
                        client.wait(timeout=10)
    finally:
        (output / 'native-session.log').write_text(log_delta(native_log, log_offset), encoding='utf-8', newline='')
        if snapshot(world) != world_before:
            raise RuntimeError('Native preview altered the source world during the test')
    for name, expected in command['fixture_hashes'].items():
        if digest(Path(name)) != expected:
            raise ValueError(f'Fixture changed during official client run: {name}')
    result.update(immutable_world=True, world_file_count=len(world_before), client_sha256=STOCK_CLIENT_SHA256,
                  gui_agent_sha256=RELEASE_AGENT_SHA256 if scripted_roam else GUI_AGENT_SHA256,
                  direct_loopback=True, client_exit_code=0)
    if scripted_roam:
        result['mouse_agent_sha256'] = command['fixture_hashes'][str(output / 'mouse-isolate.jar')]
    return result


def self_test_roam():
    lines = ['[778] teleport acknowledged conn=10', '[778] player loaded conn=10',
             '[778] keepalive echoed conn=10 id=1']
    windows = []
    for i, (center, z) in enumerate(zip(ROUND_TRIP, (0.5, 16.7, 33.0, 52.0, 47.1, 30.9, 9.0), strict=True)):
        previous = ROUND_TRIP[max(0, i - 1)]
        x, yaw = (2.75, -2.55) if i == 3 else (0.5, 0.0)
        extra = (EXTRA_BLOCK, EXTRA_BIOME) if EXTRA_CHUNK in window_chunks(center) else ('-', '-')
        windows.append(RoamWindow('WINDOW' if i else 'READY', (x, 71.0, z, yaw, 0.0), center,
                                  25, 25, previous, 5 if i else 0, 5 * center[1], *extra, center == START_CENTER))
        if i:
            lines.append(f'[778] movement accepted conn=10 moves={12 + i} x={x:.9f} y=71.000000000 z={z:.9f}')
        lines.extend((f'[778] chunk window sent conn=10 batch={i + 1} cx=0 cz={center[1]} '
                      f'add={5 if i else 25} forget={5 if i else 0}',
                      f'[778] chunk batch acknowledged conn=10 batch={i + 1}'))
    log = '\n'.join(lines) + '\n'
    result = correlate_roam(windows, log, ROUND_TRIP)
    if (result is None or result['windows'][3]['movement_sequence'] != 15
            or len(result['windows'][3]['departed_initial_absent']) != 15
            or result['windows'][-1]['stock_cache_center'] != START_CENTER):
        raise AssertionError(result)
    for bad in (log.replace('acknowledged conn=10 batch=4', 'acknowledged conn=9 batch=4'),
                log.replace('add=5 forget=5', 'add=5 forget=4'),
                log.replace('z=52.000000000', 'z=52.000010000'),
                log.replace('acknowledged conn=10 batch=4', 'acknowledged conn=10 batch=4\n'
                            '[778] chunk batch acknowledged conn=10 batch=4'),
                log.replace('moves=18', 'moves=12'), log.rstrip('\n')):
        if correlate_roam(windows, bad, ROUND_TRIP) is not None:
            raise AssertionError(f'False positive in roaming server evidence: {bad}')
    for bad in (replace(windows[3], biome='minecraft:jungle'), replace(windows[3], initial_absent=14),
                replace(windows[3], cache_total=26), replace(windows[3], previous_absent=4),
                replace(windows[3], center=(0, 4)), replace(windows[-1], initial_terrain=False)):
        trial = windows.copy()
        trial[-1 if bad.center == START_CENTER else 3] = bad
        if correlate_roam(trial, log, ROUND_TRIP) is not None:
            raise AssertionError(f'False positive in stock cache evidence: {bad}')
    print('PASS offline native-778 roaming batch/position/cache round-trip checks and negative cases.')


def self_test():
    ready = ((-4.5, -59.0, -0.5, 0.0, 0.0), (-1, -1))
    base_log = ('[778] teleport acknowledged conn=10\n[778] chunk batch acknowledged conn=10\n'
                '[778] player loaded conn=10\n[778] keepalive echoed conn=10 id=1\n'
                '[778] movement accepted conn=10 moves=3 x=-4.500000000 y=-59.000000000 z=0.125000000\n')
    samples = [('READY', ready[0], ready[1]), ('POSE', (-4.5, -59.0, 0.125, 0.0, 0.0), ready[1])]
    result = correlate(ready, samples, base_log)
    if not result or result['horizontal_displacement_blocks'] != 0.625 or result['keepalive_id'] != 1:
        raise AssertionError(result)
    for changed in (base_log.replace('id=1', 'id=2'), base_log.replace('loaded conn=10', 'loaded conn=9'),
                    base_log.replace('z=0.125000000', 'z=0.125100000'), base_log.replace('batch acknowledged', 'batch sent')):
        if correlate(ready, samples, changed) is not None:
            raise AssertionError(f'False positive: {changed}')
    if correlate(ready, samples[:1], base_log) is not None:
        raise AssertionError('Starting pose alone passed movement check')
    print('PASS offline native-778 log/terrain-pose correlation and negative cases; neither endpoint launched.')
    self_test_roam()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    mode = parser.add_mutually_exclusive_group()
    mode.add_argument('--prepare-only', action='store_true', help='verify input hashes and build; do not launch')
    mode.add_argument('--self-test', action='store_true', help='offline log/pose acceptance checks only')
    parser.add_argument('--port', type=int, default=25572)
    parser.add_argument('--output', default='native-778-direct-01', help='fresh evidence directory name')
    parser.add_argument('--username', default='Preview778')
    parser.add_argument('--native-log', type=Path, help='combined native listener output (required for live mode)')
    parser.add_argument('--world', type=Path, help='the exact saved world served by the listener (required for live mode)')
    parser.add_argument('--timeout', type=int, default=75, help='seconds for each live verification phase')
    parser.add_argument('--natural', action='store_true', help='verify the stock ordinary Overworld fixture (seed 1234567890)')
    parser.add_argument('--roam', action='store_true', help='with --natural, observe a real spectator round trip across chunk windows')
    parser.add_argument('--scripted-roam', action='store_true', help='with --roam, set stock movement keys without Win32 input')
    args = parser.parse_args()
    if args.roam and not args.natural:
        parser.error('--roam requires --natural (pinned natural-04 terrain)')
    if args.scripted_roam and not args.roam:
        parser.error('--scripted-roam requires --roam')
    if args.self_test:
        self_test()
        return
    if os.name != 'nt':
        parser.error('the official staged GUI and GameInput fixture target Windows x64')
    if not re.fullmatch(r'native-778-direct(?:-[A-Za-z0-9_-]{1,21})?', args.output):
        parser.error('--output must be a fresh native-778-direct* directory name, up to 39 characters')
    if args.roam and not ROAM_OUTPUT.fullmatch(args.output):
        parser.error('--roam requires a fresh native-778-direct-roam-* output name')
    if not 1 <= args.port <= 65535 or not 1 <= args.timeout <= 180:
        parser.error('invalid port or timeout')
    if not re.fullmatch(r'[A-Za-z0-9_]{1,16}', args.username):
        parser.error('invalid Minecraft username')
    try:
        if not args.prepare_only and (args.native_log is None or args.world is None):
            parser.error('--native-log and --world are required unless --prepare-only or --self-test is selected')
        output = ROOT / args.output
        if not args.prepare_only:
            world = args.world.resolve(strict=True)
            native_log = args.native_log.resolve(strict=True)
            if output.resolve().is_relative_to(world) or native_log.is_relative_to(world):
                raise ValueError('Acceptance outputs and listener log must not be inside the saved world')
        saved_sample = None
        if args.roam:
            fixture = (args.world or PINNED_NATURAL / 'server/world').resolve(strict=True)
            saved_sample = verify_roam_fixture(fixture)
        output.mkdir(exist_ok=False)
        command, env, telemetry, probe = prepare(output, args.port, args.username, natural=args.natural, roam=args.roam,
                                                 scripted_roam=args.scripted_roam)
        if saved_sample is not None:
            (output / 'saved-sample.json').write_text(json.dumps(saved_sample, indent=2) + '\n', encoding='utf-8')
        if args.prepare_only:
            print(f'PASS prepared stock 26.4 client and terrain probe (SHA-256 {digest(probe)}); neither endpoint launched.')
            print(output)
            return
        result = exercise(output, command, env, telemetry, world, native_log, args.timeout, port=args.port,
                          roam=args.roam, scripted_roam=args.scripted_roam)
        result.update(minecraft='26.4', protocol=778, target=f'127.0.0.1:{args.port}', probe_sha256=digest(probe),
                      terrain_fixture='overworld_noise_seed_1234567890' if args.natural else 'flat')
        if args.roam:
            result['verified_extra_saved_terrain'] = saved_sample
        if args.natural:
            result['verified_terrain'] = (
                'bedrock at current column Y=-64; stone at (-32,12,-32) and (-32,15,-32) with '
                'lush_caves and jungle respectively; oak_log axis=x at (10,68,13); east-facing chest at '
                '(17,42,-27); spawner with zombie SpawnData at (19,42,-27)')
        (output / 'result.json').write_text(json.dumps(result, indent=2) + '\n', encoding='utf-8')
        print(f'PASS direct official 26.4 GUI, stock terrain, accepted movement, matching keepalive: {output}')
    except (OSError, RuntimeError, ValueError, subprocess.SubprocessError) as error:
        parser.exit(1, f'{error}\n')


if __name__ == '__main__':
    main()
