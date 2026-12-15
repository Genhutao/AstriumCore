package com.mcchajian.rt.command.builtin;

import java.util.List;

import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.block.Biome;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

import com.mcchajian.rt.bukkit.McBiomeRegistry;

/**
 * {@code /locate biome <biome>} —— 在已装载存档中查找最近的指定群系。
 *
 * <p><b>真实数据源</b>：{@link World#getBiome(int, int, int)} →
 * {@code NativeBridge.worldBiomeAt}（存档 sections[].biomes 的真实 4×4×4 群系单元）。
 * 在发送者（或世界出生点）周围 ±64 格、按 4 格步长扫描并按平面距离取最近；
 * 超出已装载区域返回"未找到"而不是编造坐标。群系解析走
 * {@link McBiomeRegistry#getBiome(String)}（真实注册表，支持 {@code plains} 与
 * {@code minecraft:plains}）。
 *
 * <p>未支持：{@code /locate structure ...}（无结构生成/结构索引数据源，明确报错）。
 *
 * <p>权限：{@code minecraft.command.locate}（默认 OP）。
 */
public final class LocateCommand implements BuiltinCommand {

    /** 扫描半径（格）。 */
    private static final int RADIUS = 64;
    /** 群系单元边长（4×4×4）；步长 4 覆盖全部已装载群系单元。 */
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
        return "/locate biome <biome>";
    }

    @Override
    public String description() {
        return "查找最近的指定群系（扫描已装载存档群系数据）";
    }

    @Override
    public boolean execute(final CommandSender sender, final String label, final String[] args) {
        if (args == null || args.length < 1) {
            return CommandSupport.usage(sender, this);
        }
        final String kind = CommandSupport.lower(args[0]);
        if ("structure".equals(kind) || "structures".equals(kind)) {
            return CommandSupport.error(sender, "Locating structures is not supported:"
                    + " this runtime has no structure generation/index data source"
                    + " (only /locate biome is implemented).");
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
        final Location origin = (player != null) ? player.getLocation() : world.getSpawnLocation();
        if (origin == null) {
            return CommandSupport.error(sender, "No command position is available for /locate.");
        }
        final int originX = origin.getBlockX();
        final int originY = origin.getBlockY();
        final int originZ = origin.getBlockZ();
        final String targetKey = target.getKey().asString();
        // 先探一次数据源：群系数据不可用时明确报错（不伪装未找到）。
        final String originBiomeKey;
        try {
            final Biome originBiome = world.getBiome(originX, originY, originZ);
            originBiomeKey = (originBiome == null) ? "unknown" : originBiome.getKey().asString();
        } catch (RuntimeException ex) {
            return CommandSupport.error(sender, "Biome data source unavailable: " + ex.getMessage());
        }

        int bestX = 0;
        int bestY = 0;
        int bestZ = 0;
        double bestDistance = Double.MAX_VALUE;
        int scanned = 0;
        int biomeErrors = 0;
        for (int dx = -RADIUS; dx <= RADIUS; dx += STEP) {
            for (int dz = -RADIUS; dz <= RADIUS; dz += STEP) {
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
                        bestY = originY;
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
                    + " within " + RADIUS + " blocks of [" + originX + ", " + originY + ", "
                    + originZ + "]" + suffix + "; biome at origin is " + originBiomeKey
                    + " (only loaded save biome data is searchable).");
        }
        CommandSupport.send(sender, "The nearest " + targetKey + " is at [" + bestX + ", "
                + bestY + ", " + bestZ + "] (" + Math.round(bestDistance)
                + " blocks away; scanned " + scanned + " columns)");
        return true;
    }

    @Override
    public List<String> tabComplete(final CommandSender sender, final String[] args) {
        if (args == null || args.length == 0) {
            return List.of();
        }
        if (args.length == 1) {
            return List.of("biome");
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
