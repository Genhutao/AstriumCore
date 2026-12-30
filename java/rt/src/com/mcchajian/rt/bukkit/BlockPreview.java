package com.mcchajian.rt.bukkit;

import java.nio.ByteBuffer;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import io.papermc.paper.math.Position;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import org.bukkit.DyeColor;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.BlockState;
import org.bukkit.block.data.BlockData;
import org.bukkit.entity.Entity;

import com.mcchajian.rt.BlockRegistry;
import com.mcchajian.rt.NativeBridge;
import com.mcchajian.rt.chat.MessageWire;

/** Per-viewer 774 packets only. No store lookups, chunk loads, lighting or state mutations. */
final class BlockPreview {
    private static final int DAMAGE = 0x05;
    private static final int BLOCK_ENTITY = 0x06;
    private static final int BLOCK = 0x08;
    private static final int SECTION = 0x52;
    private static final int SIGN = 7;

    private BlockPreview() {}

    static int state(Material material) {
        if (material == null || BlockRegistry.blockIndexOf(material) < 0) {
            throw new IllegalArgumentException("Not a registered block: " + material);
        }
        return BukkitBridge.stateOfMaterial(material);
    }

    static int state(BlockData data) {
        if (data == null || BlockRegistry.blockIndexOf(data.getMaterial()) < 0) {
            throw new IllegalArgumentException("Expected registered block data");
        }
        int state = BukkitBridge.stateOfData(data);
        if (state < 0 || state >= BlockRegistry.STATE_COUNT) throw new IllegalArgumentException("Unknown block state");
        return state;
    }

    static long position(Position at) {
        if (at == null || !at.isFinite()
                || at.x() < -33554432 || at.x() >= 33554432
                || at.z() < -33554432 || at.z() >= 33554432
                || at.y() < -2048 || at.y() >= 2048) {
            throw new IllegalArgumentException("Outside the packed block position range");
        }
        return ((long) at.blockX() & 0x3ffffffL) << 38
                | ((long) at.blockZ() & 0x3ffffffL) << 12 | (at.blockY() & 0xfffL);
    }

    private static boolean visibleWorld(World world, Position at) {
        if (at == null) throw new IllegalArgumentException("Missing block position");
        if (at instanceof Location loc && loc.getWorld() != null && loc.getWorld() != world) return false;
        return at.blockY() >= world.getMinHeight() && at.blockY() < world.getMaxHeight();
    }

    private static void send(McPlayer player, World world, int cx, int cz, int id, byte[] packet) {
        int target = player.getNetworkEntityId();
        if (!(world instanceof McWorld live) || target <= 0 || !player.isOnline()) return;
        int count = NativeBridge.sendPlayPacketInChunk(target, live.dimensionId(), cx, cz, id, packet);
        if (count < 0) throw new IllegalStateException("Invalid block preview packet " + id);
    }

    static void change(McPlayer player, Location at, Material material, byte legacyData) {
        if (legacyData != 0) throw new IllegalArgumentException("Use BlockData for non-default block states");
        change(player, at, state(material));
    }

    static void change(McPlayer player, Location at, int state) {
        World world = player.getWorld();
        long pos = position(at);
        if (!visibleWorld(world, at)) return;
        byte[] packet = ByteBuffer.allocate(8 + MessageWire.varIntSize(state)).putLong(pos).array();
        MessageWire.writeVarInt(packet, 8, state);
        send(player, world, at.blockX() >> 4, at.blockZ() >> 4, BLOCK, packet);
    }

    static void damage(McPlayer player, Location at, float progress, Entity source) {
        if (source == null) throw new IllegalArgumentException("Missing block damage source");
        damage(player, at, progress, source.getEntityId());
    }

    static void damage(McPlayer player, Location at, float progress, int source) {
        if (!(progress >= 0 && progress <= 1)) throw new IllegalArgumentException("Block damage outside 0..1");
        World world = player.getWorld();
        long pos = position(at);
        if (!visibleWorld(world, at)) return;
        ByteBuffer out = ByteBuffer.allocate(MessageWire.varIntSize(source) + 9);
        out.position(MessageWire.writeVarInt(out.array(), 0, source));
        out.putLong(pos).put((byte) (progress == 0 ? -1 : (int) (9 * progress)));
        send(player, world, at.blockX() >> 4, at.blockZ() >> 4, DAMAGE, out.array());
    }

    static void sign(McPlayer player, Location at, String[] lines, DyeColor color, boolean glowing) {
        if (lines != null && lines.length < 4) throw new IllegalArgumentException("Expected at least four sign lines");
        Component[] converted = new Component[4];
        for (int i = 0; i < converted.length; i++) {
            converted[i] = lines == null || lines[i] == null ? Component.empty()
                    : LegacyComponentSerializer.legacySection().deserialize(lines[i]);
        }
        sign(player, at, List.of(converted), color, glowing);
    }

    static void sign(McPlayer player, Location at, List<? extends Component> lines, DyeColor color, boolean glowing) {
        if (color == null || (lines != null && lines.size() < 4)) {
            throw new IllegalArgumentException("Expected a color and four sign lines");
        }
        World world = player.getWorld();
        long pos = position(at);
        if (!visibleWorld(world, at)) return;
        Component[] front = new Component[4];
        for (int i = 0; i < front.length; ++i) {
            Component line = lines == null ? null : lines.get(i);
            front[i] = line == null ? Component.empty() : line;
        }
        byte[] nbt = MessageWire.signTextNbt(List.of(front), color.name().toLowerCase(Locale.ROOT), glowing);
        ByteBuffer out = ByteBuffer.allocate(9 + nbt.length).putLong(pos).put((byte) SIGN).put(nbt);
        send(player, world, at.blockX() >> 4, at.blockZ() >> 4, BLOCK_ENTITY, out.array());
    }

    static void blocks(McPlayer player, Collection<BlockState> blocks) {
        if (blocks == null) throw new IllegalArgumentException("Missing block snapshots");
        Sections sections = new Sections(player);
        for (BlockState block : blocks) {
            if (block == null || !block.isPlaced()) throw new IllegalArgumentException("Expected a placed block state");
            int id = block instanceof McBlockState own ? own.getStateId() : state(block.getBlockData());
            sections.add(block.getLocation(), id);
        }
        sections.publish();
    }

    static void blocks(McPlayer player, Map<? extends Position, BlockData> blocks) {
        if (blocks == null) throw new IllegalArgumentException("Missing block data");
        Sections sections = new Sections(player);
        for (var entry : blocks.entrySet()) sections.add(entry.getKey(), state(entry.getValue()));
        sections.publish();
    }

    /** One ordered map per section. Validate all input before publishing any section. */
    private static final class Sections {
        private final McPlayer player;
        private final World world;
        private final Map<Long, Map<Integer, Integer>> sections = new LinkedHashMap<>();

        Sections(McPlayer player) {
            this.player = player;
            world = player.getWorld();
        }

        void add(Position at, int state) {
            if (state < 0 || state >= BlockRegistry.STATE_COUNT) throw new IllegalArgumentException("Unknown block state");
            position(at);
            if (!visibleWorld(world, at)) return;
            int x = at.blockX(), y = at.blockY(), z = at.blockZ();
            long section = ((long) (x >> 4) & 0x3fffffL) << 42 | ((long) (z >> 4) & 0x3fffffL) << 20
                    | ((y >> 4) & 0xfffffL);
            int local = (x & 15) << 8 | (z & 15) << 4 | (y & 15);
            sections.computeIfAbsent(section, ignored -> new LinkedHashMap<>()).put(local, state);
        }

        void publish() {
            for (var section : sections.entrySet()) {
                long packed = section.getKey();
                int cx = (int) (packed >> 42), cz = (int) (packed << 22 >> 42);
                Map<Integer, Integer> blocks = section.getValue();
                int size = 8 + MessageWire.varIntSize(blocks.size());
                // Protocol 774 states fit in 19 bits, so each positive
                // (state << 12 | local) has the same VarInt and VarLong bytes.
                for (var e : blocks.entrySet()) {
                    size += MessageWire.varIntSize((e.getValue() << 12) | e.getKey());
                }
                ByteBuffer out = ByteBuffer.allocate(size).putLong(packed);
                int cursor = MessageWire.writeVarInt(out.array(), 8, blocks.size());
                for (var e : blocks.entrySet()) {
                    int record = (e.getValue() << 12) | e.getKey();
                    cursor = MessageWire.writeVarInt(out.array(), cursor, record);
                }
                send(player, world, cx, cz, SECTION, out.array());
            }
        }
    }
}
