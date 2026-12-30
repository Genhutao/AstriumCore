package com.mcchajian.rt.command.builtin;

import java.util.List;
import java.util.Locale;

import org.bukkit.World;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

import com.mcchajian.rt.NativeBridge;
import com.mcchajian.rt.command.CommandResults;
import com.mcchajian.rt.bukkit.McWorld;

/**
 * Fills 4x4x4 biome cells in one dimension. Both the target and the optional
 * replace filter accept IDs and tags. The filter sees the current effective
 * biome, including any earlier fill. A multi-member target picks by coordinate
 * for repeatability. The volume rule applies to the quantized bounding box.
 * The native store persists changes before notifying viewers of modified chunks.
 */
public final class FillBiomeCommand implements BuiltinCommand {

    @Override
    public String name() {
        return "fillbiome";
    }

    @Override
    public String permission() {
        return "minecraft.command.fillbiome";
    }

    @Override
    public List<String> aliases() {
        return List.of();
    }

    @Override
    public String usage() {
        return "/fillbiome <x1> <y1> <z1> <x2> <y2> <z2> <biome> [replace <filter>]";
    }

    @Override
    public String description() {
        return "真实群系区域填充（量化 4 格 cell；覆盖 + 区块重发 + biomes.dat 持久化）";
    }

    /** 量化到 4 的倍数（向下取整；vanilla QuartPos.fromBlock→toBlock）。 */
    public static int quantize(final int value) {
        return (value >> 2) << 2;
    }

    private static int blockLimit(final World world) {
        if (world instanceof McWorld) {
            try {
                return ((McWorld) world).maxBlockModifications();
            } catch (final RuntimeException ignored) {
                // 回退到通用读取
            }
        }
        if (world != null) {
            try {
                final String raw = world.getGameRuleValue("max_block_modifications");
                if (raw != null) {
                    return Math.max(1, Integer.parseInt(raw.trim()));
                }
            } catch (final RuntimeException ignored) {
                // 无 level.dat / 无 gamerule 数据源：vanilla 默认
            }
        }
        return 32768;
    }

    @Override
    public boolean execute(final CommandSender sender, final String label, final String[] args) {
        return fill(sender, args, -1);
    }

    static boolean executeInDimension(CommandSender sender, String[] args, int dimension) {
        if (dimension < 0 || dimension > 2) {
            return CommandSupport.error(sender, "Invalid dimension for /fillbiome.");
        }
        return new FillBiomeCommand().fill(sender, args, dimension);
    }

    private boolean fill(CommandSender sender, String[] args, int dimension) {
        if (args == null || args.length < 7) return CommandSupport.usage(sender, this);
        if ("replace".equalsIgnoreCase(args[6])) {
            return CommandSupport.error(sender, "Biome filter replacement requires a target biome"
                    + " before 'replace'. Usage: " + usage());
        }
        if (args.length != 7 && (args.length != 9 || !"replace".equalsIgnoreCase(args[7]))) {
            return CommandSupport.usage(sender, this);
        }
        if (dimension < 0) {
            try {
                dimension = sender instanceof Player player ? NativeBridge.playerDimension(player.getEntityId()) : 0;
            } catch (LinkageError | RuntimeException unavailable) {
                return CommandSupport.error(sender, "The player's dimension is unavailable.");
            }
            if (dimension < 0 || dimension > 2) {
                return CommandSupport.error(sender, "The player's dimension is unavailable.");
            }
        }
        final int[] raw;
        try {
            raw = CommandBlocks.positions(sender, args, 2);
        } catch (IllegalArgumentException invalid) {
            if ("Relative coordinates require a position source.".equals(invalid.getMessage())) {
                return CommandSupport.error(sender, "Relative coordinates (~) require a player sender"
                        + " or an explicit execution position.");
            }
            return CommandSupport.error(sender, invalid.getMessage());
        }
        final int qx1 = quantize(raw[0]);
        final int qy1 = quantize(raw[1]);
        final int qz1 = quantize(raw[2]);
        final int qx2 = quantize(raw[3]);
        final int qy2 = quantize(raw[4]);
        final int qz2 = quantize(raw[5]);
        final int minX = Math.min(qx1, qx2);
        final int minY = Math.min(qy1, qy2);
        final int minZ = Math.min(qz1, qz2);
        final int maxX = Math.max(qx1, qx2);
        final int maxY = Math.max(qy1, qy2);
        final int maxZ = Math.max(qz1, qz2);
        if (minY < (dimension == 0 ? -64 : 0) || maxY > (dimension == 0 ? 319 : 255)) {
            return CommandSupport.error(sender, "That position is out of this world!");
        }
        if (minX < -(1 << 20) || maxX >= (1 << 20) || minZ < -(1 << 20) || maxZ >= (1 << 20)) {
            return CommandSupport.error(sender, "That position is outside the allowed boundaries.");
        }
        final long volume = (long) (maxX - minX + 1) * (long) (maxY - minY + 1)
                * (long) (maxZ - minZ + 1);
        final int limit = blockLimit(CommandSupport.world(sender));
        if (volume > (long) limit) {
            return CommandSupport.error(sender, "Too many blocks in the specified volume"
                    + " (maximum " + limit + ", but specified " + volume + ")");
        }
        final BiomeSelection target = BiomeSelection.parse(args[6]);
        if (target == null) return CommandSupport.error(sender, "Unknown biome: " + args[6]);
        final BiomeSelection filter = args.length == 9 ? BiomeSelection.parse(args[8]) : null;
        if (args.length == 9 && filter == null) {
            return CommandSupport.error(sender, "Unknown biome: " + args[8]);
        }
        final int[] targets, filters;
        try {
            targets = target.wireIds();
            filters = filter == null ? null : filter.wireIds();
        } catch (final LinkageError | RuntimeException ex) {
            return CommandSupport.error(sender, "Biome registry is unavailable:"
                    + " NativeBridge.worldBiomeWireId is not bound (" + ex + ").");
        }
        if (targets.length == 0) return CommandSupport.error(sender, "Unknown biome: " + args[6]);
        if (filters != null && filters.length == 0) {
            return CommandSupport.error(sender, "Unknown biome: " + args[8]);
        }
        final int[] counts = new int[2];
        final int rc;
        try {
            rc = NativeBridge.worldFillBiomeInDimension(dimension, minX, minY, minZ,
                    maxX, maxY, maxZ, targets, filters, counts);
        } catch (final LinkageError | RuntimeException ex) {
            return CommandSupport.error(sender, "Biome fill is unavailable:"
                    + " NativeBridge biome fill is not bound (" + ex
                    + "); nothing was changed.");
        }
        switch (rc) {
            case 0: {
                final int cells = counts[0];
                CommandResults.report(cells);
                CommandSupport.send(sender, cells + " biome entry/entries set between "
                        + minX + ", " + minY + ", " + minZ + " and "
                        + maxX + ", " + maxY + ", " + maxZ);
                return true;
            }
            case -1:
                return CommandSupport.error(sender, "That position is not loaded");
            case -3:
                return CommandSupport.error(sender, "Cannot save biomes.dat (see host log)."
                        + " Nothing was changed.");
            case -4:
                return CommandSupport.error(sender, "Source biome data is unavailable for"
                        + " this filter. Nothing was changed.");
            case -2:
            default:
                return CommandSupport.error(sender, "Biome fill was rejected by the native"
                        + " world layer (code " + rc + "); nothing was changed.");
        }
    }

    @Override
    public List<String> tabComplete(final CommandSender sender, final String[] args) {
        if (args == null) return List.of();
        if (args.length == 7) return BiomeSelection.complete(args[6]);
        if (args.length == 8 && (args[7] == null || "replace".startsWith(args[7].toLowerCase(Locale.ROOT)))) {
            return List.of("replace");
        }
        if (args.length == 9 && "replace".equalsIgnoreCase(args[7])) {
            return BiomeSelection.complete(args[8]);
        }
        return List.of();
    }
}
