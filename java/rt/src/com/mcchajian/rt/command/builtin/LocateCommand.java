package com.mcchajian.rt.command.builtin;

import java.util.List;

import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.block.Biome;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

import com.mcchajian.rt.NativeBridge;
import com.mcchajian.rt.world.StructureIndex;
import com.mcchajian.rt.bukkit.McBiomeRegistry;

/**
 * /locate uses the dimension's generator and the player's block position.
 * Overworld biome lookup overlays saved cells and /fillbiome onto the generator.
 * Structure results are predicted sites, not scans of imported or edited chunks.
 * The End ship belongs to the city and is not a separate structure key.
 * A successful query reports rounded horizontal distance to /execute store.
 */
public final class LocateCommand implements BuiltinCommand {

    /** 原生混合搜索半径（格）。 */
    public static final int SEARCH_RADIUS = 1024;
    /** 无 native 回退搜索半径（格；仅已载入存档）。 */
    private static final int FALLBACK_RADIUS = 64;
    /** 回退扫描步长（4×4 cell 网格）。 */
    private static final int STEP = 4;

    @Override
    public String name() {
        return "locate";
    }

    @Override
    public String permission() {
        return "minecraft.command.locate";
    }

    @Override
    public List<String> aliases() {
        return List.of();
    }

    @Override
    public String usage() {
        return "/locate biome <biome> | /locate structure <structure>";
    }

    @Override
    public String description() {
        return "查找最近的群系或结构（主世界、下界、末地，半径 " + SEARCH_RADIUS + " 格）";
    }

    private static final List<String> DIMENSIONS =
            List.of("minecraft:overworld", "minecraft:the_nether", "minecraft:the_end");

    @Override
    public boolean execute(final CommandSender sender, final String label, final String[] args) {
        return locate(sender, args, -1);
    }

    static boolean executeInDimension(CommandSender sender, String[] args, int dimension) {
        if (dimension < 0 || dimension >= DIMENSIONS.size()) {
            return CommandSupport.error(sender, "Invalid dimension for /locate.");
        }
        return new LocateCommand().locate(sender, args, dimension);
    }

    private static int dimension(Player player, int explicit) {
        if (explicit >= 0) return explicit;
        if (player == null) return 0;
        try {
            return NativeBridge.playerDimension(player.getEntityId());
        } catch (LinkageError | RuntimeException unavailable) {
            return -1;
        }
    }

    private boolean locate(CommandSender sender, String[] args, int explicit) {
        if (args == null || args.length < 1) {
            return CommandSupport.usage(sender, this);
        }
        final String kind = CommandSupport.lower(args[0]);
        if ("structure".equals(kind) || "structures".equals(kind)) {
            return executeStructure(sender, args, explicit);
        }
        if (!"biome".equals(kind) || args.length != 2) {
            return CommandSupport.usage(sender, this);
        }
        final Biome target;
        try {
            // 先触碰 Biome 常量：触发 Biome 接口静态初始化，把全部原版群系登记进
            // McBiomeRegistry（否则仅按存档发现的群系在表里，plains 等会被误报未知）。
            final Biome registryProbe = Biome.PLAINS;
            if (registryProbe == null || McBiomeRegistry.lookup(args[1]) == null) {
                return CommandSupport.error(sender, "Unknown biome: " + args[1]);
            }
            target = McBiomeRegistry.getBiome(args[1]);
        } catch (IllegalArgumentException ex) {
            return CommandSupport.error(sender, "Unknown biome: " + args[1]);
        }
        final World world = CommandSupport.world(sender);
        if (world == null) {
            return CommandSupport.error(sender, "No world is available.");
        }
        final Player player = CommandSupport.senderPlayer(sender);
        final Location source = ExecuteCommand.commandOrigin(sender);
        final Location origin = source != null || player != null ? source : world.getSpawnLocation();
        if (origin == null) {
            return CommandSupport.error(sender, "No command position is available for /locate.");
        }
        final int originX = origin.getBlockX();
        final int originY = origin.getBlockY();
        final int originZ = origin.getBlockZ();
        final String targetKey = target.getKey().asString();
        final int dim = dimension(player, explicit);
        int[] located = null;
        String originBiomeKey = "unknown";
        try {
            final int wireId = NativeBridge.worldBiomeWireId(targetKey);
            if (wireId >= 0 && dim >= 0) {
                located = NativeBridge.worldLocateBiomeInDimension(wireId, originX, originY,
                        originZ, SEARCH_RADIUS, dim);
                if (located != null && located.length >= 5 && located[4] >= 0) {
                    final String key = NativeBridge.worldBiomeWireKey(located[4]);
                    if (key != null) originBiomeKey = key;
                }
            }
        } catch (final LinkageError | RuntimeException unavailable) {
            located = null;
        }
        if (located != null && located.length >= 4) {
            final boolean found = located[0] != 0;
            final boolean worldgen = (located[3] & 1) != 0;
            final boolean attrsSeen = (located[3] & 2) != 0;
            final String foundScope;
            if (worldgen) {
                foundScope = (dim == 0 ? "searched loaded save + worldgen within "
                        : "searched worldgen within ") + SEARCH_RADIUS + " blocks";
            } else {
                foundScope = "searched loaded save chunks within " + SEARCH_RADIUS
                        + " blocks; worldgen disabled for flat world";
            }
            if (found) {
                final int lx = located[1];
                final int lz = located[2];
                final double distance = Math.hypot((double) (lx - originX), (double) (lz - originZ));
                com.mcchajian.rt.command.CommandResults.report((int) Math.round(distance));
                CommandSupport.send(sender, "The nearest " + targetKey + " is at [" + lx + ", "
                        + originY + ", " + lz + "] (" + Math.round(distance) + " blocks away; "
                        + foundScope + ")");
                return true;
            }
            final String searched;
            if (worldgen) {
                searched = (attrsSeen ? "loaded save chunks and worldgen columns"
                        : "worldgen columns") + " within " + SEARCH_RADIUS + " blocks";
            } else {
                searched = "loaded save chunks within " + SEARCH_RADIUS
                        + " blocks; worldgen disabled for flat world"
                        + (attrsSeen ? "" : " (no saved biome data)");
            }
            return CommandSupport.error(sender, "Could not find biome " + targetKey + " within "
                    + SEARCH_RADIUS + " blocks of [" + originX + ", " + originY + ", " + originZ
                    + "]; biome at origin is " + originBiomeKey + " (searched " + searched + ").");
        }

        // ---- 回退：无 native 时仅扫描 ±64 已载入存档群系数据（旧行为，明确注明） ----
        if (dim > 0 || explicit >= 0) {
            return CommandSupport.error(sender, "Biome locating is unavailable in this dimension.");
        }
        try {
            final Biome here = world.getBiome(originX, originY, originZ);
            if (here != null) originBiomeKey = here.getKey().asString();
        } catch (RuntimeException ex) {
            return CommandSupport.error(sender, "Biome data source unavailable: " + ex.getMessage());
        }
        int bestX = 0;
        int bestZ = 0;
        double bestDistance = Double.MAX_VALUE;
        int scanned = 0;
        int biomeErrors = 0;
        for (int dx = -FALLBACK_RADIUS; dx <= FALLBACK_RADIUS; dx += STEP) {
            for (int dz = -FALLBACK_RADIUS; dz <= FALLBACK_RADIUS; dz += STEP) {
                final int x = originX + dx;
                final int z = originZ + dz;
                final double distance = Math.sqrt((double) dx * (double) dx
                        + (double) dz * (double) dz);
                if (distance >= bestDistance) {
                    continue;
                }
                scanned++;
                try {
                    final Biome here = world.getBiome(x, originY, z);
                    if (here != null && targetKey.equals(here.getKey().asString())) {
                        bestDistance = distance;
                        bestX = x;
                        bestZ = z;
                    }
                } catch (RuntimeException ex) {
                    biomeErrors++;
                }
            }
        }
        if (bestDistance == Double.MAX_VALUE) {
            final String suffix = (biomeErrors > 0)
                    ? " (" + biomeErrors + " unloaded/error cell(s) skipped)" : "";
            return CommandSupport.error(sender, "Could not find biome " + targetKey
                    + " within " + FALLBACK_RADIUS + " blocks of [" + originX + ", " + originY
                    + ", " + originZ + "]" + suffix + "; biome at origin is " + originBiomeKey
                    + " (only loaded save biome data is searchable).");
        }
        com.mcchajian.rt.command.CommandResults.report((int) Math.round(bestDistance));
        CommandSupport.send(sender, "The nearest " + targetKey + " is at [" + bestX + ", "
                + originY + ", " + bestZ + "] (" + Math.round(bestDistance)
                + " blocks away; scanned " + scanned + " columns)");
        return true;
    }

    private boolean executeStructure(CommandSender sender, String[] args, int explicit) {
        if (args.length != 2) return CommandSupport.usage(sender, this);
        final String raw = args[1] == null ? "" : args[1].trim();
        final boolean tag = raw.startsWith("#");
        final String key = StructureIndex.bare(raw);
        final List<String> members = tag ? StructureIndex.TAGS.get(key) : List.of(key);
        if (members == null) return CommandSupport.error(sender, "Unknown structure tag: " + raw);
        if (!tag && StructureIndex.kind(key) < 0 && !StructureIndex.UNINDEXED.contains(key)) {
            return CommandSupport.error(sender, "Unknown structure: " + raw);
        }
        final String shown = tag ? "#minecraft:" + key : StructureIndex.display(key);
        if (members.stream().noneMatch(m -> StructureIndex.kind(m) >= 0)) {
            return CommandSupport.error(sender, "Structure " + shown
                    + " is known but not indexed by this runtime (supported: "
                    + String.join(", ", StructureIndex.NAMES) + ")");
        }
        final World world = CommandSupport.world(sender);
        if (world == null) return CommandSupport.error(sender, "No world is available.");
        final Player player = CommandSupport.senderPlayer(sender);
        final Location source = ExecuteCommand.commandOrigin(sender);
        final Location origin = source != null || player != null ? source : world.getSpawnLocation();
        if (origin == null) {
            return CommandSupport.error(sender, "No command position is available for /locate.");
        }
        final int dim = dimension(player, explicit);
        final int ox = origin.getBlockX(), oz = origin.getBlockZ();
        int x = 0, z = 0, expected = -1;
        long best = Long.MAX_VALUE;
        String nearest = null, onlyMember = null;
        int indexed = 0;
        boolean matches = false, enabled = false;
        for (String member : members) {
            final int kind = StructureIndex.kind(member);
            if (kind < 0) continue;
            ++indexed;
            onlyMember = member;
            int[] hit;
            try {
                hit = NativeBridge.worldLocateStructure(kind, ox, oz, SEARCH_RADIUS, dim);
            } catch (LinkageError | RuntimeException unavailable) {
                hit = null;
            }
            if (hit == null || hit.length < 4 || dim < 0 || dim >= DIMENSIONS.size()) {
                return CommandSupport.error(sender, "Structure locating is unavailable: native"
                        + " worldgen data source is not bound.");
            }
            expected = (hit[3] >>> 8) & 3;
            if ((hit[3] & 2) == 0) continue;
            matches = true;
            enabled = (hit[3] & 1) != 0;
            if (hit[0] == 0) continue;
            final long dx = (long) hit[1] - ox, dz = (long) hit[2] - oz;
            final long d2 = dx * dx + dz * dz;
            if (d2 < best || (d2 == best && (hit[1] < x || (hit[1] == x && hit[2] < z)))) {
                best = d2;
                x = hit[1];
                z = hit[2];
                nearest = StructureIndex.display(member);
            }
        }
        if (nearest != null) {
            final int distance = (int) Math.round(Math.sqrt(best));
            CommandSupport.send(sender, "The nearest " + nearest + " is at [" + x
                    + ", ~, " + z + "] (" + distance + " blocks away)");
            com.mcchajian.rt.command.CommandResults.report(distance);
            return true;
        }
        if (!matches && expected >= 0 && expected < DIMENSIONS.size()) {
            return CommandSupport.error(sender, "Structure " + shown
                    + " does not generate in this dimension (current: " + DIMENSIONS.get(dim)
                    + ", expected: " + DIMENSIONS.get(expected) + ").");
        }
        final String why = enabled ? "no structure site in radius"
                : dim == 0 ? "worldgen disabled for flat world" : "worldgen disabled";
        final String target = tag && indexed == 1 ? StructureIndex.display(onlyMember) : shown;
        return CommandSupport.error(sender, "Could not find structure " + target
                + " within " + SEARCH_RADIUS + " blocks of [" + ox + ", " + origin.getBlockY()
                + ", " + oz + "] (searched worldgen; " + why + ").");
    }

    @Override
    public List<String> tabComplete(final CommandSender sender, final String[] args) {
        if (args == null || args.length == 0) {
            return List.of();
        }
        if (args.length == 1) {
            return List.of("biome", "structure");
        }
        if (args.length == 2 && "structure".equalsIgnoreCase(args[0])) {
            return args[1] != null && args[1].startsWith("#")
                    ? StructureIndex.TAG_NAMES : StructureIndex.NAMES;
        }
        if (args.length == 2 && "biome".equalsIgnoreCase(args[0])) {
            final List<String> names = new java.util.ArrayList<>();
            final Biome registryProbe = Biome.PLAINS;
            if (registryProbe == null) {
                return List.of();
            }
            for (final Biome biome : McBiomeRegistry.values()) {
                names.add(biome.getKey().getKey());
            }
            return names;
        }
        return List.of();
    }
}
