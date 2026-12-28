package com.mcchajian.rt.command.builtin;

import java.util.List;

import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.block.Biome;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

import com.mcchajian.rt.NativeBridge;
import com.mcchajian.rt.bukkit.McBiomeRegistry;

/**
 * {@code /locate biome <biome>} —— 查找最近的指定群系（round 128）。
 *
 * <p><b>真实数据源（混合，原生 {@code NativeBridge.worldLocateBiome}）</b>：
 * <ul>
 *   <li><b>已载入存档区块</b>（attrs side 表，region 文件内带群系数据的区块）：直接用真实
 *       存档群系 cell（含全 badlands wire id 0 的区块）；</li>
 *   <li><b>其余区块</b>：仅当 store 启用世界生成（非 flat）时，用世界生成的 4×4 列群系
 *       cell；<b>flat 世界不搜索 worldgen</b>（未载入区块不会被编造群系）。</li>
 * </ul>
 * 搜索半径 {@value #SEARCH_RADIUS} 格；按 4×4×4 cell 网格取最近，代表点 = 发送者位置
 * 在该 cell 矩形内的最近点（返回坐标必落在目标群系 cell 内）；以
 * {@code (距离平方, x, z)} 确定性取最小（重复执行同结果）。回复：
 * {@code The nearest <key> is at [x, y, z] (D blocks away; searched loaded save + worldgen
 * within 1024 blocks)}；flat 世界注明 {@code worldgen disabled for flat world}。
 *
 * <p><b>未找到</b>：返回 {@code Could not find biome <key> within 1024 blocks of [x, y, z];
 * biome at origin is <origin> (...)}，不编造坐标。
 *
 * <p><b>回退</b>：native 未绑定（纯 JVM/自测）时退回旧实现——在发送者周围 ±64 格按 4 格
 * 步长扫描已载入存档群系数据，并在回复中注明仅已载入数据可搜。
 *
 * <p><b>边界/未支持</b>：{@code /locate structure ...} 仍明确报错（无结构索引数据源）；
 * {@code /fillbiome} 的运行期覆盖不反映在 locate 中（读存档/世界生成基础群系）；attrs 表
 * 仅覆盖装载器已加载的存档区块，其余走 worldgen；群系 cell 为列群系（y 取发送者 y）。
 *
 * <p>权限：{@code minecraft.command.locate}（默认 OP）。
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
        return "/locate biome <biome>";
    }

    @Override
    public String description() {
        return "查找最近的指定群系（已载入存档 + 世界生成；半径 " + SEARCH_RADIUS + " 格）";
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

        // ---- 原生混合搜索（已载入存档 attrs + 世界生成；flat 不搜 worldgen） ----
        int[] located = null;
        try {
            final int wireId = NativeBridge.worldBiomeWireId(targetKey);
            if (wireId >= 0) {
                located = NativeBridge.worldLocateBiome(wireId, originX, originY, originZ,
                        SEARCH_RADIUS);
            }
        } catch (final LinkageError | RuntimeException unavailable) {
            located = null; // 纯 JVM/自测/无世界数据：退回旧 ±64 已载入扫描
        }
        if (located != null && located.length >= 4) {
            final boolean found = located[0] != 0;
            final boolean worldgen = (located[3] & 1) != 0;
            final boolean attrsSeen = (located[3] & 2) != 0;
            final String foundScope;
            if (worldgen) {
                foundScope = "searched loaded save + worldgen within " + SEARCH_RADIUS + " blocks";
            } else {
                foundScope = "searched loaded save chunks within " + SEARCH_RADIUS
                        + " blocks; worldgen disabled for flat world";
            }
            if (found) {
                final int lx = located[1];
                final int lz = located[2];
                final double distance = Math.hypot((double) (lx - originX), (double) (lz - originZ));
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
        CommandSupport.send(sender, "The nearest " + targetKey + " is at [" + bestX + ", "
                + originY + ", " + bestZ + "] (" + Math.round(bestDistance)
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
