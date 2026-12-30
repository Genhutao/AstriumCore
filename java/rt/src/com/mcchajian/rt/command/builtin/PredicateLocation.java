package com.mcchajian.rt.command.builtin;

import static com.mcchajian.rt.command.builtin.CommandPredicates.*;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.IntConsumer;
import java.util.function.Predicate;
import org.bukkit.Location;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.mcchajian.rt.NativeBridge;

/** Read loaded block/biome data in the selected dimension. A missing store never passes an inversion. */
final class PredicateLocation {
    private PredicateLocation() {}

    private record Query(String dimension, Range x, Range y, Range z, Set<String> biomes,
                         List<BlockStates.Resolved> blocks, Map<String, String> state) {
        boolean matches(int dim, Location source, int dx, int dy, int dz) {
            if (dimension != null && !dimension.equals(ExecuteCommand.dimensionName(dim))) return false;
            if (x == null && y == null && z == null && biomes == null && blocks == null && state == null) return true;
            if (source == null) throw invalid("location_check requires a position source");
            double px = source.getX() + dx, py = source.getY() + dy, pz = source.getZ() + dz;
            if (x != null && !x.accepts(px) || y != null && !y.accepts(py) || z != null && !z.accepts(pz)) return false;
            if (biomes == null && blocks == null && state == null) return true;
            if (px < -30_000_000 || px >= 30_000_000 || pz < -30_000_000 || pz >= 30_000_000
                    || py < (dim == 0 ? -64 : 0) || py >= (dim == 0 ? 320 : 256)) {
                throw invalid("location outside world");
            }
            int bx = (int) Math.floor(px), by = (int) Math.floor(py), bz = (int) Math.floor(pz);
            try {
                if (biomes != null) {
                    int wire = NativeBridge.worldBiomeWireAt(dim, bx, by, bz);
                    String name = wire < 0 ? null : NativeBridge.worldBiomeWireKey(wire);
                    if (name == null) throw invalid("biome unavailable at location");
                    if (!biomes.contains(name)) return false;
                }
                if (blocks != null || state != null) {
                    int raw = NativeBridge.worldStateInDimension(dim, bx, by, bz);
                    if (raw < 0) throw invalid("block location is not loaded");
                    if (state != null && !BlockStates.statePropsOf(raw).entrySet().containsAll(state.entrySet())) {
                        return false;
                    }
                    if (blocks == null) return true;
                    for (var block : blocks) if (BlockStates.matches(block, raw)) return true;
                    return false;
                }
                return true;
            } catch (LinkageError unavailable) {
                throw invalid("location data is unavailable");
            }
        }
    }

    static Predicate<CommandSender> compile(JsonObject obj, IntConsumer charge, int depth) {
        fields(obj, "condition", "predicate", "offsetX", "offsetY", "offsetZ");
        int dx = offset(obj, "offsetX"), dy = offset(obj, "offsetY"), dz = offset(obj, "offsetZ");
        Query location = query(obj.get("predicate"), charge, depth);
        return sender -> location.matches(ExecuteCommand.commandDimension(sender),
                ExecuteCommand.commandOrigin(sender), dx, dy, dz);
    }

    static boolean matchesLoot(JsonObject obj, int dimension, Location origin) {
        fields(obj, "condition", "predicate", "offsetX", "offsetY", "offsetZ");
        int dx = offset(obj, "offsetX"), dy = offset(obj, "offsetY"), dz = offset(obj, "offsetZ");
        int[] work = {128};
        Query location = query(obj.get("predicate"), depth -> {
            if (depth > 16 || --work[0] < 0) throw invalid("loot location expansion limit exceeded");
        }, 0);
        return location.matches(dimension, origin, dx, dy, dz);
    }

    private static int offset(JsonObject obj, String name) {
        return obj.has(name) ? integer(obj.get(name), name) : 0;
    }

    private static Range axis(JsonObject position, String name) {
        return position.has(name) ? range(position.get(name), false) : null;
    }

    private static Query query(JsonElement raw, IntConsumer charge, int depth) {
        JsonObject obj = object(raw, "location predicate");
        fields(obj, "dimension", "position", "biomes", "block");
        String dimension = null;
        if (obj.has("dimension")) {
            dimension = CommandJson.id(string(obj.get("dimension"), "dimension"), "dimension");
            if (!Set.of("minecraft:overworld", "minecraft:the_nether", "minecraft:the_end").contains(dimension)) {
                throw invalid("unknown dimension " + dimension);
            }
        }
        JsonObject pos = obj.has("position") ? object(obj.get("position"), "position") : new JsonObject();
        fields(pos, "x", "y", "z");
        Set<String> biomes = null;
        if (obj.has("biomes")) {
            biomes = new HashSet<>();
            for (String token : choices(obj.get("biomes"), "biomes")) {
                charge.accept(depth + 1);
                BiomeSelection selection = BiomeSelection.parse(token);
                if (selection == null) throw invalid("unknown biome " + token);
                biomes.addAll(selection.members());
            }
        }
        List<BlockStates.Resolved> blocks = null;
        Map<String, String> state = null;
        if (obj.has("block")) {
            JsonObject block = object(obj.get("block"), "block");
            fields(block, "blocks", "state");
            if (block.has("state")) {
                JsonObject props = object(block.get("state"), "state");
                if (props.size() > 32) throw invalid("too many block state properties");
                state = new java.util.LinkedHashMap<>();
                for (var field : props.entrySet()) {
                    if (!field.getKey().matches("[a-z0-9_]+") || !field.getValue().isJsonPrimitive()
                            || !field.getValue().getAsString().matches("[a-z0-9_\\-]+")) {
                        throw invalid("expected exact block state properties");
                    }
                    state.put(field.getKey(), field.getValue().getAsString());
                }
            }
            if (block.has("blocks")) {
                blocks = new ArrayList<>();
                for (String token : choices(block.get("blocks"), "blocks")) {
                    charge.accept(depth + 1);
                    String id = token.startsWith("#") ? "#" + CommandJson.id(token.substring(1), "block tag")
                            : CommandJson.id(token, "block");
                    blocks.add(BlockStates.resolveFilter(id));
                }
            } else if (state == null) {
                throw invalid("block requires blocks or state");
            }
        }
        return new Query(dimension, axis(pos, "x"), axis(pos, "y"), axis(pos, "z"), biomes, blocks, state);
    }

    static Predicate<Player> player(JsonElement raw, IntConsumer charge, int depth) {
        JsonObject obj = object(raw, "entity predicate");
        fields(obj, "type", "location", "flags", "equipment");
        if (obj.has("type") && !"minecraft:player".equals(CommandJson.id(string(obj.get("type"), "type"), "entity"))) {
            throw invalid("only player entity predicates are available");
        }
        Predicate<Player> equipment = obj.has("equipment")
                ? PredicateEquipment.compile(obj.get("equipment"), charge, depth + 1) : null;
        Query loc = obj.has("location") ? query(obj.get("location"), charge, depth + 1) : null;
        JsonObject flags = obj.has("flags") ? object(obj.get("flags"), "flags") : new JsonObject();
        fields(flags, "is_sneaking", "is_sprinting", "is_swimming", "is_on_fire", "is_flying");
        Boolean sneak = flag(flags, "is_sneaking"), sprint = flag(flags, "is_sprinting");
        Boolean swim = flag(flags, "is_swimming"), fire = flag(flags, "is_on_fire");
        Boolean flying = flag(flags, "is_flying");
        return player -> (sneak == null || player.isSneaking() == sneak)
                && (sprint == null || player.isSprinting() == sprint)
                && (swim == null || player.isSwimming() == swim)
                && (fire == null || (player.getFireTicks() > 0) == fire)
                && (flying == null || player.isFlying() == flying)
                && (equipment == null || equipment.test(player))
                && (loc == null || loc.matches(ExecuteCommand.sourceDimension(player),
                player.getLocation(), 0, 0, 0));
    }
}
