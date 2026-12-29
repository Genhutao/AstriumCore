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
 * {@code /locate biome <biome>}（round 128）与 {@code /locate structure <structure>}
 * （round 147）—— 查找最近的指定群系 / 结构。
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
 * <p><b>/locate structure（round 147）</b>：数据源 = 原生 {@code NativeBridge.worldLocateStructure}
 * （{@code mc_worldgen_locate_structure}；纯世界生成选址，条件与 {@code generate_chunk}
 * 的结构规划一致）。支持 13 类 <b>overworld 地表/固定站点</b>结构（village_plains /
 * desert_pyramid / swamp_hut / jungle_temple / pillager_outpost / shipwreck_beached /
 * igloo / woodland_mansion / trail_ruins / ruined_portal / ocean_monument /
 * ocean_ruin_cold / buried_treasure；{@code #village}/#{@code minecraft:village} 映射到
 * {@code village_plains}）。搜索半径 {@value #SEARCH_RADIUS} 格（按结构锚点水平距离）；
 * 回复 {@code The nearest <key> is at [x, ~, z] (D blocks away)}（y 为 {@code ~}：
 * 结构锚点不暴露垂直坐标），命令结果 = 取整水平距离（{@code /execute store result} 可用）。
 *
 * <p><b>边界/未支持</b>：地下/下界/末地结构及未建模变体（stronghold、trial_chambers、
 * ancient_city、mineshaft、bastion_remnant、nether_fortress、end_city、nether_fossil、
 * 其它村庄/废弃传送门变体、ocean_ruin_warm、shipwreck 等）不索引——已知结构给出
 * {@code known but not indexed}，未知 id 报 {@code Unknown structure}，不编造坐标；flat
 * 世界（worldgen 关闭）与非 overworld 维度返回明确原因；除 {@code #village} 外结构 tag
 * 报不支持；{@code /fillbiome} 的运行期覆盖不反映在 locate 中（读存档/世界生成基础群系）；
 * attrs 表仅覆盖装载器已加载的存档区块，其余走 worldgen；群系 cell 为列群系（y 取发送者 y）。
 * 结构定位不做已载入存档扫描（仅世界生成选址；固定站点按生成条件验证）。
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
        return "/locate biome <biome> | /locate structure <structure>";
    }

    @Override
    public String description() {
        return "查找最近的指定群系（已载入存档 + 世界生成）或结构（overworld 地表 13 类；"
                + "半径 " + SEARCH_RADIUS + " 格）";
    }

    /** 支持的结构 id（无命名空间）→ 原生 kind（顺序与 worldgen.cpp 内表一致）。 */
    private static final java.util.LinkedHashMap<String, Integer> STRUCTURES =
            new java.util.LinkedHashMap<>();

    static {
        STRUCTURES.put("village_plains", 0);
        STRUCTURES.put("desert_pyramid", 1);
        STRUCTURES.put("swamp_hut", 2);
        STRUCTURES.put("jungle_temple", 3);
        STRUCTURES.put("pillager_outpost", 4);
        STRUCTURES.put("shipwreck_beached", 5);
        STRUCTURES.put("igloo", 6);
        STRUCTURES.put("woodland_mansion", 7);
        STRUCTURES.put("trail_ruins", 8);
        STRUCTURES.put("ruined_portal", 9);
        STRUCTURES.put("ocean_monument", 10);
        STRUCTURES.put("ocean_ruin_cold", 11);
        STRUCTURES.put("buried_treasure", 12);
    }

    /** 已知 vanilla 结构但本运行时未索引（明确提示，不误报 Unknown / 不编造坐标）。 */
    private static final java.util.List<String> KNOWN_UNINDEXED = java.util.List.of(
            "village_desert", "village_savanna", "village_snowy", "village_taiga",
            "ocean_ruin_warm", "shipwreck", "ruined_portal_desert", "ruined_portal_jungle",
            "ruined_portal_mountain", "ruined_portal_nether", "ruined_portal_ocean",
            "ruined_portal_swamp", "mineshaft", "mineshaft_mesa", "stronghold",
            "trial_chambers", "ancient_city", "bastion_remnant", "nether_fortress",
            "nether_fossil", "end_city");

    @Override
    public boolean execute(final CommandSender sender, final String label, final String[] args) {
        if (args == null || args.length < 1) {
            return CommandSupport.usage(sender, this);
        }
        final String kind = CommandSupport.lower(args[0]);
        if ("structure".equals(kind) || "structures".equals(kind)) {
            return executeStructure(sender, args);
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

    /** {@code /locate structure <structure>}（round 147）：原生世界生成结构选址。 */
    private boolean executeStructure(final CommandSender sender, final String[] args) {
        if (args.length != 2) {
            return CommandSupport.usage(sender, this);
        }
        final String raw = args[1] == null ? "" : args[1].trim();
        final String lower = raw.toLowerCase(java.util.Locale.ROOT);
        final String bare;
        if (lower.startsWith("#")) {
            String tag = lower.substring(1);
            if (tag.startsWith("minecraft:")) {
                tag = tag.substring("minecraft:".length());
            }
            if ("village".equals(tag)) {
                bare = "village_plains"; // #village / #minecraft:village → 唯一村庄类型
            } else {
                return CommandSupport.error(sender, "Structure tags are not supported by"
                        + " this runtime: " + raw + " (use a structure id or #village)");
            }
        } else {
            bare = lower.startsWith("minecraft:")
                    ? lower.substring("minecraft:".length()) : lower;
        }
        final Integer kind = STRUCTURES.get(bare);
        if (kind == null) {
            if (KNOWN_UNINDEXED.contains(bare)) {
                return CommandSupport.error(sender, "Structure minecraft:" + bare
                        + " is known but not indexed by this runtime (supported: "
                        + supportedStructures() + ")");
            }
            return CommandSupport.error(sender, "Unknown structure: " + raw);
        }
        final String shown = "minecraft:" + bare;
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
        int dimension = 0;
        if (player != null) {
            try {
                final int pd = NativeBridge.playerDimension(player.getEntityId());
                if (pd >= 0 && pd <= 2) {
                    dimension = pd;
                }
            } catch (final LinkageError | RuntimeException unavailable) {
                dimension = 0;
            }
        }
        int[] located = null;
        try {
            located = NativeBridge.worldLocateStructure(kind.intValue(), originX, originZ,
                    SEARCH_RADIUS, dimension);
        } catch (final LinkageError | RuntimeException unavailable) {
            located = null; // 纯 JVM/自测/无世界数据
        }
        if (located != null && located.length >= 4) {
            final boolean found = located[0] != 0;
            final boolean worldgen = (located[3] & 1) != 0;
            final boolean indexedDim = (located[3] & 2) != 0;
            if (found) {
                final int lx = located[1];
                final int lz = located[2];
                final double distance = Math.hypot((double) (lx - originX),
                        (double) (lz - originZ));
                final int distInt = (int) Math.round(distance);
                CommandSupport.send(sender, "The nearest " + shown + " is at [" + lx
                        + ", ~, " + lz + "] (" + distInt + " blocks away)");
                com.mcchajian.rt.command.CommandResults.report(distInt);
                return true;
            }
            final String why;
            if (!indexedDim) {
                why = "only minecraft:overworld structures are indexed";
            } else if (!worldgen) {
                why = "worldgen disabled for flat world";
            } else {
                why = "no structure site in radius";
            }
            return CommandSupport.error(sender, "Could not find structure " + shown
                    + " within " + SEARCH_RADIUS + " blocks of [" + originX + ", " + originY
                    + ", " + originZ + "] (searched worldgen; " + why + ").");
        }
        return CommandSupport.error(sender, "Structure locating is unavailable: native"
                + " worldgen data source is not bound.");
    }

    private static String supportedStructures() {
        final StringBuilder sb = new StringBuilder();
        for (final String name : STRUCTURES.keySet()) {
            if (sb.length() > 0) {
                sb.append(", ");
            }
            sb.append("minecraft:").append(name);
        }
        return sb.toString();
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
            final List<String> names = new java.util.ArrayList<>();
            for (final String name : STRUCTURES.keySet()) {
                names.add("minecraft:" + name);
            }
            return names;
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
