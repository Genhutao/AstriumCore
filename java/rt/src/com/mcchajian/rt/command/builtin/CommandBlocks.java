package com.mcchajian.rt.command.builtin;

import com.mcchajian.rt.NativeBridge;
import com.mcchajian.rt.bukkit.BukkitBridge;
import com.mcchajian.rt.bukkit.McWorld;

import java.nio.ByteBuffer;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;

import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.plugin.SimplePluginManager;

/**
 * Same-dimension block transactions. Region snapshots precede event callbacks.
 * Native code validates the complete set of writes under the authoritative writer
 * lock, including old block state and both ends' container generations.
 */
final class CommandBlocks {
    private static final int MAX_CELLS = 262144;
    private static final int WORDS = 6;
    private static final String OUTSIDE = "That position is out of this world!";

    private CommandBlocks() {}

    static World world(final CommandSender sender) {
        final World world = CommandSupport.world(sender);
        if (world == null) throw new IllegalArgumentException("No world is available.");
        return world;
    }

    /** Keep absolute block arguments integer-only. Local and relative axes use the execute cursor. */
    static int[] positions(final CommandSender sender, final String[] args, final int triples) {
        final Player actor = CommandSupport.senderPlayer(sender);
        final int[] result = new int[triples * 3];
        Location origin = null;
        for (int i = 0; i < result.length; i += 3) {
            boolean relative = false;
            for (int j = i; j < i + 3; ++j) {
                final String token = args[j];
                if (token.startsWith("^") || token.startsWith("~")) {
                    relative = true;
                    continue;
                }
                final Integer value = CommandSupport.parseInt(token);
                if (value == null) throw new IllegalArgumentException("Invalid coordinate: " + token);
                result[j] = value;
            }
            if (relative) {
                if (origin == null) origin = ExecuteCommand.commandOrigin(sender);
                final Location pos = ExecuteCommand.commandPosition(actor, origin, args, i);
                if (!validAxis(pos.getX()) || !validAxis(pos.getY()) || !validAxis(pos.getZ())) {
                    throw new IllegalArgumentException(OUTSIDE);
                }
                result[i] = pos.getBlockX();
                result[i + 1] = pos.getBlockY();
                result[i + 2] = pos.getBlockZ();
            }
        }
        return result;
    }

    private static boolean validAxis(final double v) {
        return v >= -30000000 && v < 30000000;
    }

    static Box region(final World world, final int dim, final int[] xyz) {
        final int x = Math.min(xyz[0], xyz[3]), y = Math.min(xyz[1], xyz[4]), z = Math.min(xyz[2], xyz[5]);
        final int xmax = Math.max(xyz[0], xyz[3]), ymax = Math.max(xyz[1], xyz[4]), zmax = Math.max(xyz[2], xyz[5]);
        // Validate endpoints first. Subtracting two unrestricted command integers can wrap.
        bounds(dim, x, y, z, 1, 1, 1);
        bounds(dim, xmax, ymax, zmax, 1, 1, 1);
        final int nx = xmax - x + 1, ny = ymax - y + 1, nz = zmax - z + 1;
        final long volume = (long) nx * ny * nz;
        final int limit = Math.min(blockLimit(world), MAX_CELLS);
        if (volume > limit) {
            throw new IllegalArgumentException("Too many blocks in the specified area (maximum "
                    + limit + ", but specified " + volume + ")");
        }
        return new Box(dim, x, y, z, nx, ny, nz);
    }

    private static int blockLimit(final World world) {
        if (world instanceof McWorld runtime) return runtime.maxBlockModifications();
        try {
            final String raw = world.getGameRuleValue("max_block_modifications");
            if (raw != null) return Math.max(0, Integer.parseInt(raw.trim()));
        } catch (UnsupportedOperationException | NumberFormatException unavailable) {
            // A test world can have no level.dat.
        }
        return 32768;
    }

    private static void bounds(final int dim, final int x, final int y, final int z,
                               final int nx, final int ny, final int nz) {
        if (x < -30000000 || x > 30000000 - nx || z < -30000000 || z > 30000000 - nz
                || y < (dim == 0 ? -64 : 0) || y > (dim == 0 ? 320 : 256) - ny) {
            throw new IllegalArgumentException(OUTSIDE);
        }
    }

    record Box(int dimension, int x, int y, int z, int nx, int ny, int nz) {
        Box {
            if (nx < 1 || ny < 1 || nz < 1 || nx > MAX_CELLS || ny > MAX_CELLS || nz > MAX_CELLS
                    || (long) nx * ny * nz > MAX_CELLS) throw new IllegalArgumentException(OUTSIDE);
            bounds(dimension, x, y, z, nx, ny, nz);
        }

        int volume() { return nx * ny * nz; }
        int xAt(int i) { return x + i % nx; }
        int yAt(int i) { return y + i / nx / nz; }
        int zAt(int i) { return z + i / nx % nz; }
        int index(int px, int py, int pz) {
            final int dx = px - x, dy = py - y, dz = pz - z;
            if (dx < 0 || dx >= nx || dy < 0 || dy >= ny || dz < 0 || dz >= nz) return -1;
            return (dy * nz + dz) * nx + dx;
        }
        boolean interior(int i) {
            final int dx = i % nx, dy = i / nx / nz, dz = i / nx % nz;
            return dx > 0 && dx < nx - 1 && dy > 0 && dy < ny - 1 && dz > 0 && dz < nz - 1;
        }
        boolean overlaps(Box other) {
            return x < other.x + other.nx && x + nx > other.x
                    && y < other.y + other.ny && y + ny > other.y
                    && z < other.z + other.nz && z + nz > other.z;
        }
        Box at(int tx, int ty, int tz) { return new Box(dimension, tx, ty, tz, nx, ny, nz); }
        long packed(int i) {
            return CommandBlocks.packed(xAt(i), yAt(i), zAt(i));
        }
        Region read() {
            final long[] data = new long[2 * volume()];
            final int count = NativeBridge.worldReadCommandBlocks(dimension, x, y, z, nx, ny, nz, data);
            if (count != volume()) throw failure(count);
            return new Region(this, data);
        }
    }

    record Region(Box box, long[] pairs) {
        int state(int i) { return (int) pairs[2 * i]; }
        long revision(int i) { return pairs[2 * i + 1]; }
    }

    private static IllegalArgumentException failure(final int result) {
        return new IllegalArgumentException(switch (result) {
            case -1 -> "Invalid block state or coordinates";
            case -2 -> "That position is not loaded";
            case -3 -> "Blocks or container contents changed before commit";
            case -4 -> "Container data is unavailable or exceeds the block command read budget";
            case -5 -> "Cannot destroy a non-empty container without dropping its contents";
            case -6 -> "Block command exceeds its transaction capacity";
            case -7 -> "Cannot safely edit this block entity type";
            case -8 -> "Invalid template block-entity data";
            default -> "Block command did not commit the whole region";
        });
    }

    private static long packed(int x, int y, int z) {
        return (long) x << 38 | (long) (z & 0x3ffffff) << 12 | (y & 0xfff);
    }

    /**
     * A placement can cross chunks with mostly empty space between pieces. Read aligned
     * 4x4x4 pages lazily, retaining only watched cells in the native validation set.
     * No page crosses a chunk or a build height boundary. Repeated reads see staged
     * writes, but the revision checked at publication always belongs to the first read.
     */
    static final class Sparse {
        private record Cell(int state, long revision) {}
        private final World world;
        private final int dimension;
        private final String kind;
        private final int limit;
        private final Map<Long, Region> pages = new HashMap<>();
        private final Map<Long, Cell> reads = new HashMap<>();
        private final Map<Long, Integer> writes = new LinkedHashMap<>();
        private final Map<Long, byte[]> entities = new HashMap<>();
        private int entityBytes;
        private int chunkChecks = 8192;

        Sparse(World world, int dimension, String kind) {
            this.world = world;
            this.dimension = dimension;
            this.kind = kind;
            limit = Math.min(20000, blockLimit(world));
        }

        int minHeight() { return dimension == 0 ? -64 : 0; }

        void validateBox(int x, int y, int z, int nx, int ny, int nz) {
            if (nx < 1 || ny < 1 || nz < 1 || nx > 512 || ny > 512 || nz > 512) {
                throw new IllegalArgumentException(OUTSIDE);
            }
            bounds(dimension, x, y, z, nx, ny, nz);
            for (int cz = z >> 4; cz <= (z + nz - 1) >> 4; ++cz) {
                for (int cx = x >> 4; cx <= (x + nx - 1) >> 4; ++cx) {
                    if (--chunkChecks < 0) throw new IllegalArgumentException(kind + " area limit exceeded");
                    if (NativeBridge.worldStateInDimension(dimension, cx << 4, y, cz << 4) < 0) {
                        throw failure(-2);
                    }
                }
            }
        }

        private Cell snapshot(long pos, int x, int y, int z) {
            final Cell existing = reads.get(pos);
            if (existing != null) return existing;
            if (reads.size() >= 32768) throw new IllegalArgumentException(kind + " area limit exceeded");
            final long key = packed(x & ~3, y & ~3, z & ~3);
            Region region = pages.get(key);
            if (region == null) {
                if (pages.size() < 512) {
                    region = new Box(dimension, x & ~3, y & ~3, z & ~3, 4, 4, 4).read();
                    pages.put(key, region);
                } else {
                    region = new Box(dimension, x, y, z, 1, 1, 1).read();
                }
            }
            final int index = region.box.index(x, y, z);
            final Cell cell = new Cell(region.state(index), region.revision(index));
            reads.put(pos, cell);
            return cell;
        }

        int read(int x, int y, int z) {
            bounds(dimension, x, y, z, 1, 1, 1);
            final long pos = packed(x, y, z);
            final Integer pending = writes.get(pos);
            return pending != null ? pending : snapshot(pos, x, y, z).state;
        }

        void put(int x, int y, int z, int state, boolean includeUnchanged) {
            bounds(dimension, x, y, z, 1, 1, 1);
            final long pos = packed(x, y, z);
            final Cell original = snapshot(pos, x, y, z);
            if (!entities.isEmpty()) {
                final byte[] discarded = entities.remove(pos);
                if (discarded != null) entityBytes -= Integer.BYTES * 2 + discarded.length;
            }
            if (!includeUnchanged && original.state == state) {
                writes.remove(pos);
                return;
            }
            writes.put(pos, state);
            if (writes.size() > limit) {
                throw new IllegalArgumentException(kind + " exceeds block modification limit " + limit);
            }
        }

        void putTemplate(int x, int y, int z, int state, byte[] payload) {
            put(x, y, z, state, true);
            if (payload == null) return;
            if (entities.size() >= 1024 || payload.length > 512 * 1024
                    || (entityBytes += Integer.BYTES * 2 + payload.length) > 4 * 1024 * 1024) {
                throw new IllegalArgumentException("Template block-entity limit exceeded");
            }
            entities.put(packed(x, y, z), payload);
        }

        int publish(CommandSender sender) {
            if (writes.isEmpty()) return 0;
            final Plan plan = new Plan(dimension, reads.size());
            final ByteBuffer payloads = entityBytes == 0 ? null : ByteBuffer.allocate(entityBytes);
            writes.forEach((pos, state) -> {
                if (payloads != null) {
                    final byte[] bytes = entities.get(pos);
                    if (bytes != null) payloads.putInt(plan.size()).putInt(bytes.length).put(bytes);
                }
                final Cell old = reads.get(pos);
                plan.add(pos, old.state, old.revision, state, Long.MIN_VALUE, 0L);
            });
            // Validate soil, clearance and other dependencies after plugin callbacks.
            // These no-op rows generate neither placement events nor block update packets.
            reads.forEach((pos, old) -> {
                if (!writes.containsKey(pos)) {
                    plan.add(pos, old.state, old.revision, old.state, Long.MIN_VALUE, 0L);
                }
            });
            plan.commit(sender, world, false, writes.size(), payloads == null ? null : payloads.array());
            return writes.size();
        }
    }

    static final class Plan {
        private final long[] rows;
        private final int dimension;
        private int count;

        Plan(int dimension, int capacity) {
            this.dimension = dimension;
            this.rows = new long[WORDS * capacity];
        }
        int size() { return count; }

        void add(Region target, int i, int after, Region source) {
            if (target.box.dimension != dimension || (source != null && source.box.dimension != dimension)) {
                throw new IllegalArgumentException("Mismatched command dimensions");
            }
            add(target.box.packed(i), target.state(i), target.revision(i), after,
                    source == null ? Long.MIN_VALUE : source.box.packed(i),
                    source == null ? 0L : source.revision(i));
        }

        private void add(long pos, int before, long revision, int after, long source, long sourceRevision) {
            final int base = WORDS * count++;
            rows[base] = pos;
            rows[base + 1] = before;
            rows[base + 2] = revision;
            rows[base + 3] = after;
            rows[base + 4] = source;
            rows[base + 5] = sourceRevision;
        }

        private static int x(long packed) { return (int) (packed >> 38); }
        private static int y(long packed) { return (int) (packed << 52 >> 52); }
        private static int z(long packed) { return (int) (packed << 26 >> 38); }

        void commit(CommandSender sender, World world, boolean destroy) {
            commit(sender, world, destroy, count, null);
        }

        private void commit(CommandSender sender, World world, boolean destroy, int events,
                            byte[] entities) {
            final SimplePluginManager manager = BukkitBridge.pluginManager();
            if (manager != null && BlockPlaceEvent.getHandlerList().getRegisteredListeners().length != 0) {
                final World view = CommandSupport.inDimension(world, dimension);
                if (view == null) throw new IllegalArgumentException("World unavailable for command events");
                final Player actor = sender instanceof Player player
                        ? CommandSupport.targetPlayer(player) : BukkitBridge.player();
                for (int i = 0; i < events; ++i) {
                    final long pos = rows[i * WORDS];
                    final Block block = view.getBlockAt(x(pos), y(pos), z(pos));
                    final BlockPlaceEvent event = new BlockPlaceEvent(block, block, actor);
                    manager.call(event);
                    if (event.isCancelled() || !event.canBuild()) {
                        throw new IllegalArgumentException("Could not set the block (placement cancelled at "
                                + x(pos) + ", " + y(pos) + ", " + z(pos) + ")");
                    }
                }
            }
            final int changed = entities == null
                    ? NativeBridge.worldApplyCommandBlocks(dimension, rows, count, destroy)
                    : NativeBridge.worldApplyCommandTemplate(dimension, rows, count, entities);
            if (changed != count) throw failure(changed);
        }

        String drops(World world) {
            int dropped = 0;
            for (int i = 0; i < count; ++i) {
                final int state = (int) rows[i * WORDS + 1];
                if (BlockStates.isAir(state)) continue;
                final long pos = rows[i * WORDS];
                try {
                    if (BlockStates.dropBlock(world, x(pos), y(pos), z(pos), state,
                            BlockStates.blockIdOfState(state), dimension)) ++dropped;
                } catch (BlockStates.BlockStateException ex) {
                    return " (" + dropped + " block drop(s) spawned, further drops stopped: "
                            + ex.getMessage() + ")";
                }
            }
            return "";
        }
    }
}
