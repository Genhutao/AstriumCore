package com.mcchajian.rt.bukkit;

import com.mcchajian.rt.NativeBridge;
import com.mcchajian.rt.inventory.McPersistentDataContainer;
import com.mcchajian.rt.inventory.Nbt;
import io.papermc.paper.math.Position;
import org.bukkit.Bukkit;
import org.bukkit.Chunk;
import org.bukkit.Location;
import org.bukkit.NamespacedKey;
import org.bukkit.Registry;
import org.bukkit.generator.structure.GeneratedStructure;
import org.bukkit.generator.structure.Structure;
import org.bukkit.generator.structure.StructurePiece;
import org.bukkit.generator.structure.StructureType;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.util.StructureSearchResult;
import org.bukkit.util.BoundingBox;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** Per-world views of vanilla starts, procedural structures and their owning chunks. */
final class WorldStructures {
    private static final String VALUES = "StructureBukkitValues";
    private final McWorld world;
    private final Map<Long, Records> records = new HashMap<>();

    WorldStructures(McWorld world) { this.world = world; }

    private static void requireTick() {
        if (!Bukkit.isPrimaryThread()) throw new IllegalStateException("Structure access requires the primary thread");
    }

    private record Result(Structure structure, Location location) implements StructureSearchResult {
        @Override public Structure getStructure() { return structure; }
        @Override public Location getLocation() { return location; }
    }

    StructureSearchResult locate(Location origin, int radius, boolean unexplored, List<Structure> targets) {
        requireTick();
        Objects.requireNonNull(origin, "origin").checkFinite();
        if (radius < 0) throw new IllegalArgumentException("Negative structure search radius");
        if (targets.isEmpty()) return null;
        String[] keys = targets.stream().map(type -> type.getKey().toString()).toArray(String[]::new);
        int[] hit = NativeBridge.worldSearchStructures(world.dimensionId(), origin.getBlockX(),
                origin.getBlockZ(), radius, unexplored, keys);
        if (hit == null) return null;
        Structure type = targets.get(hit[0]);
        if (unexplored) {
            // Only the winning start needs a resident handle to consume a reference.
            Start match = null;
            for (Start s : at(hit[1] >> 4, hit[2] >> 4, true).starts) {
                if (s.structure == type && !s.referenced) { match = s; break; }
            }
            if (match == null) return null;
            match.write(null);
            match.referenced = true;
        }
        return new Result(type, new Location(world, hit[1], 0, hit[2]));
    }

    /** Same 100-chunk search as the item. Never generate or load the destination for its Y. */
    Location enderEyeTarget(Location origin) {
        if (world.dimensionId() != 0 || origin.getWorld() != world) return null;
        var result = locate(origin, 100, false, List.of(Structure.STRONGHOLD));
        if (result == null) return null;
        var target = result.getLocation();
        int cx = target.getBlockX() >> 4, cz = target.getBlockZ() >> 4;
        // Structure search returns the chunk anchor. Astrium's ring is centred at local 8,8
        // one block above its floor, even when the start is not loaded yet.
        boolean generated = true;
        if (world.isChunkLoaded(cx, cz)) {
            for (Start start : at(cx, cz, false).starts) {
                if (start.structure != Structure.STRONGHOLD) continue;
                generated = start.generated;
                double y = start.pieces.getFirst().bounds.getMinY() + (generated ? 1 : 0);
                if (y >= world.getMinHeight() && y < world.getMaxHeight()) target.setY(y);
                break;
            }
        }
        if (generated) {
            target.setX((cx << 4) + 8);
            target.setZ((cz << 4) + 8);
        }
        return target;
    }

    StructureSearchResult locate(Location origin, StructureType type, int radius, boolean unexplored) {
        Objects.requireNonNull(type, "structure type");
        return locate(origin, radius, unexplored,
                Registry.STRUCTURE.stream().filter(s -> s.getStructureType() == type).toList());
    }

    @SuppressWarnings("deprecation")
    Location locate(Location origin, org.bukkit.StructureType category, int radius, boolean unexplored) {
        // The three legacy jigsaw categories each select a distinct subset.
        StructureSearchResult hit = switch (category.getName()) {
            case "village" -> locate(origin, radius, unexplored, List.of(Structure.VILLAGE_DESERT,
                    Structure.VILLAGE_PLAINS, Structure.VILLAGE_SAVANNA, Structure.VILLAGE_SNOWY,
                    Structure.VILLAGE_TAIGA));
            case "pillager_outpost" -> locate(origin, radius, unexplored, List.of(Structure.PILLAGER_OUTPOST));
            case "bastion_remnant" -> locate(origin, radius, unexplored, List.of(Structure.BASTION_REMNANT));
            case "jungle_pyramid" -> locate(origin, StructureType.JUNGLE_TEMPLE, radius, unexplored);
            case "mansion" -> locate(origin, StructureType.WOODLAND_MANSION, radius, unexplored);
            case "monument" -> locate(origin, StructureType.OCEAN_MONUMENT, radius, unexplored);
            default -> locate(origin, Registry.STRUCTURE_TYPE.getOrThrow(category.getKey()), radius, unexplored);
        };
        return hit == null ? null : hit.getLocation();
    }

    private record Piece(BoundingBox bounds) implements StructurePiece {
        @Override public BoundingBox getBoundingBox() { return bounds.clone(); }

        // NBT stores inclusive block maxima, including single-block pieces.
        boolean contains(int x, int y, int z) {
            return x >= bounds.getMinX() && x <= bounds.getMaxX() && y >= bounds.getMinY()
                    && y <= bounds.getMaxY() && z >= bounds.getMinZ() && z <= bounds.getMaxZ();
        }
    }

    private final class Start implements GeneratedStructure {
        final int x, z;
        final String key;
        final boolean generated;
        final Structure structure;
        final List<Piece> pieces;
        final BoundingBox bounds;
        final McPersistentDataContainer values;
        boolean referenced;

        Start(int x, int z, String key, boolean generated, Structure structure,
              List<Piece> pieces, Nbt.CompoundTag data) {
            this.x = x;
            this.z = z;
            this.key = key;
            this.generated = generated;
            this.structure = structure;
            this.pieces = List.copyOf(pieces);
            this.bounds = pieces.getFirst().getBoundingBox();
            for (int i = 1; i < pieces.size(); i++) bounds.union(pieces.get(i).bounds);
            if (!generated && adaptsTerrain(structure)) {
                bounds.resize(bounds.getMinX() - 12, bounds.getMinY() - 12, bounds.getMinZ() - 12,
                        bounds.getMaxX() + 12, bounds.getMaxY() + 12, bounds.getMaxZ() + 12);
            }
            referenced = data.get("references") instanceof Nbt.IntTag n && n.value() != 0;
            Nbt.Tag stored = data.get(VALUES);
            values = stored != null && !(stored instanceof Nbt.CompoundTag) ? null :
                    new McPersistentDataContainer(stored == null ? new Nbt.CompoundTag() : (Nbt.CompoundTag) stored,
                            next -> write(next.isEmpty() ? new byte[0] : McPersistentDataContainer.encodeStored(next, VALUES)));
        }

        void write(byte[] payload) {
            requireTick();
            if (!NativeBridge.worldSetStructureData(world.dimensionId(), x, z, key, generated, payload)) {
                throw new IllegalStateException("Cannot update structure " + key + " at " + x + "," + z);
            }
        }

        @Override public Structure getStructure() { return structure; }
        @Override public BoundingBox getBoundingBox() { return bounds.clone(); }
        @Override public Collection<StructurePiece> getPieces() { return List.copyOf(pieces); }
        @Override public PersistentDataContainer getPersistentDataContainer() {
            requireTick();
            if (values == null) throw new IllegalStateException("Malformed " + VALUES + " on " + key);
            return values;
        }
    }

    private static boolean adaptsTerrain(Structure structure) {
        return switch (structure.getKey().getKey()) {
            case "nether_fossil", "village_desert", "village_taiga", "village_plains", "village_savanna",
                    "village_snowy", "ancient_city", "trial_chambers", "trail_ruins", "stronghold",
                    "pillager_outpost" -> true;
            default -> false;
        };
    }

    private record Reference(Structure structure, boolean generated, int x, int z) {}
    private record Records(List<Start> starts, List<Reference> references) {}
    private static final Records EMPTY = new Records(List.of(), List.of());

    private static Structure resolve(String name) {
        NamespacedKey key = NamespacedKey.fromString(name);
        return key == null ? null : Registry.STRUCTURE.get(key);
    }

    private void decodeStarts(int cx, int cz, Nbt.Tag tag, boolean generated, List<Start> out) {
        if (!(tag instanceof Nbt.CompoundTag starts)) return;
        for (var entry : starts.entries().entrySet()) {
            if (!(entry.getValue() instanceof Nbt.CompoundTag data)
                    || !(data.get("id") instanceof Nbt.StringTag id) || id.value().equals("INVALID")
                    || !(data.get("Children") instanceof Nbt.ListTag children)
                    || !(data.get("ChunkX") instanceof Nbt.IntTag x) || x.value() != cx
                    || !(data.get("ChunkZ") instanceof Nbt.IntTag z) || z.value() != cz) continue;
            Structure structure = resolve(entry.getKey());
            if (structure == null || structure != resolve(id.value())) continue;
            List<Piece> pieces = new ArrayList<>();
            for (var child : children.values()) {
                if (!(child instanceof Nbt.CompoundTag piece) || !(piece.get("BB") instanceof Nbt.IntArrayTag box)) continue;
                int[] b = box.value();
                if (b.length != 6 || b[0] > b[3] || b[1] > b[4] || b[2] > b[5]) continue;
                pieces.add(new Piece(new BoundingBox(b[0], b[1], b[2], b[3], b[4], b[5])));
            }
            if (!pieces.isEmpty()) out.add(new Start(cx, cz, entry.getKey(), generated, structure, pieces, data));
        }
    }

    private static void decodeReferences(int cx, int cz, Nbt.Tag tag, boolean generated, List<Reference> out) {
        if (!(tag instanceof Nbt.CompoundTag refs)) return;
        for (var entry : refs.entries().entrySet()) {
            if (!(entry.getValue() instanceof Nbt.LongArrayTag packed)) continue;
            Structure structure = resolve(entry.getKey());
            if (structure == null) continue;
            for (long pos : packed.value()) {
                int x = (int) pos, z = (int) (pos >> 32);
                if (cx == x && cz == z) continue;
                // Vanilla discards structure references beyond eight chunks.
                if (Math.abs((long) x - cx) > 8 || Math.abs((long) z - cz) > 8) continue;
                out.add(new Reference(structure, generated, x, z));
            }
        }
    }

    private Records at(int cx, int cz, boolean generate) {
        long key = Chunk.getChunkKey(cx, cz);
        Records prior = records.get(key);
        if (prior != null) return prior;
        if (!world.isChunkLoaded(cx, cz) && !world.loadChunk(cx, cz, generate)) return EMPTY;
        byte[] bytes = NativeBridge.worldChunkStructures(world.dimensionId(), cx, cz);
        if (bytes == null) throw new IllegalStateException("Unreadable structure data in chunk " + cx + "," + cz);
        Records result = EMPTY;
        if (bytes.length > 0) {
            final var root = (Nbt.CompoundTag) Nbt.fromBoundedBytes(bytes, true, 2 * 1024 * 1024, 128, 262144);
            final List<Start> starts = new ArrayList<>();
            final List<Reference> refs = new ArrayList<>();
            decodeStarts(cx, cz, root.get("starts"), false, starts);
            decodeStarts(cx, cz, root.get("AstriumStarts"), true, starts);
            decodeReferences(cx, cz, root.get("References"), false, refs);
            decodeReferences(cx, cz, root.get("AstriumReferences"), true, refs);
            if (!starts.isEmpty() || !refs.isEmpty()) result = new Records(List.copyOf(starts), List.copyOf(refs));
        }
        records.put(key, result);
        return result;
    }

    Collection<GeneratedStructure> query(int cx, int cz, Structure filter) {
        requireTick();
        Records local = at(cx, cz, true);
        if (local == EMPTY) return List.of();
        var matches = new LinkedHashSet<GeneratedStructure>();
        for (Start s : local.starts) {
            if (filter == null || s.structure == filter) matches.add(s);
        }
        for (Reference ref : local.references) {
            if (filter != null && ref.structure != filter) continue;
            for (Start s : at(ref.x, ref.z, ref.generated).starts) {
                if (s.structure == ref.structure && s.generated == ref.generated) matches.add(s);
            }
        }
        return List.copyOf(matches);
    }

    boolean contains(Position position, Structure structure) {
        Objects.requireNonNull(structure, "structure");
        int x = position.blockX(), y = position.blockY(), z = position.blockZ();
        for (GeneratedStructure s : query(x >> 4, z >> 4, structure)) {
            for (Piece piece : ((Start) s).pieces) if (piece.contains(x, y, z)) return true;
        }
        return false;
    }
}
