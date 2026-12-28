package com.mcchajian.rt.command.builtin;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.block.Biome;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

import com.mcchajian.rt.NativeBridge;
import com.mcchajian.rt.bukkit.McBiomeRegistry;
import com.mcchajian.rt.bukkit.McWorld;

/**
 * {@code /fillbiome <from> <to> <biome>} —— 真实群系区域填充（原版 1.21.11 {@code FillBiomeCommand} 对齐）。
 *
 * <p><b>原版语义（jar 逐字节核对）</b>：
 * <ul>
 *   <li>{@code from}/{@code to} 先量化到 4 格边界（{@code floor(v/4)*4}），bbox 取两角 min/max；
 *       遍历 bbox 内 4 的倍数原点（每原点 = 一个 4×4×4 群系 cell）；cell 数 = 各轴原点个数乘积；</li>
 *   <li>体积 = bbox 三轴跨度（max-min+1）乘积，上限 = gamerule {@code max_block_modifications}
 *       （默认 32768）；超限 → {@code Too many blocks in the specified volume (maximum %s, but specified %s)}；</li>
 *   <li>区域涉及区块必须已装载，否则 {@code That position is not loaded}；y 越界（[-64, 319]）→
 *       {@code That position is out of this world!}；</li>
 *   <li>成功文案：{@code %s biome entry/entries set between %s, %s, %s and %s, %s, %s}
 *       （数量 = 设置的 cell 数；坐标为量化后 bbox 的 min/max——原版 {@code BoundingBox} 打印值）。</li>
 * </ul>
 *
 * <p><b>真实实现</b>：群系 key 经原生注册表解析为线缆 biome id（{@code worldBiomeWireId}）；
 * 覆盖写入 native 稀疏覆盖表（每区块 cell→wire id），编码时叠加在存档/世界生成的基础群系之上；
 * 写入后 bump 覆盖代际、通知所有在线连接重发其已发送区块（{@code Level Chunk With Light 0x2C}，
 * 客户端立即看到新群系），并原子写回 {@code <world>/biomes.dat} 侧车（重启后保持）。
 *
 * <p><b>群系标签</b>：支持 {@code #minecraft:is_forest} 等 vanilla 1.21.11 群系 tag
 * （{@link BiomeTags} 由 vanilla 数据生成，共 68 个 tag、递归展开 {@code #} 引用）。
 * 单成员 tag（如 {@code #minecraft:has_structure/desert_pyramid}）等价直接 id；
 * 多成员 tag 对每个 4×4×4 cell 以坐标确定性哈希从成员中选一个（保证每个 cell 都属于该 tag；
 * 原生 vanilla 使用 level RNG 逐 cell 随机，本实现确定性可复现，属诚实边界）。
 * 未知 tag → {@code Unknown biome: #...}；tag 无可注册成员 → 明确报错不伪造。
 *
 * <p><b>不支持（明确报错，不静默忽略）</b>：{@code replace <filter>}（按群系/标签过滤替换）。
 * 相对坐标 {@code ~}/{@code ~N} 以玩家发送者位置为基准；控制台不支持相对坐标。
 *
 * <p>权限：{@code minecraft.command.fillbiome}（默认 OP；vanilla 权限等级 2）。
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
        return "/fillbiome <x1> <y1> <z1> <x2> <y2> <z2> <biome>";
    }

    @Override
    public String description() {
        return "真实群系区域填充（量化 4 格 cell；覆盖 + 区块重发 + biomes.dat 持久化）";
    }

    /** 量化到 4 的倍数（向下取整；vanilla QuartPos.fromBlock→toBlock）。 */
    public static int quantize(final int value) {
        return (value >> 2) << 2;
    }

    /** 解析单轴坐标：绝对整数或玩家相对坐标（~ / ~N）；非法返回 null。 */
    private static Integer parseCoord(final CommandSender sender, final String token, final int axis) {
        if (token == null || token.isEmpty()) {
            return null;
        }
        if (token.charAt(0) == '~') {
            int base;
            if (sender instanceof Player) {
                final Location loc = ((Player) sender).getLocation();
                final double raw = axis == 0 ? loc.getX() : (axis == 1 ? loc.getY() : loc.getZ());
                base = (int) Math.floor(raw);
            } else if (token.length() == 1) {
                return null;
            } else {
                // 控制台相对坐标：无位置基准（宿主无命令源坐标）→ 明确拒绝，不猜 0。
                return null;
            }
            if (token.length() == 1) {
                return Integer.valueOf(base);
            }
            try {
                return Integer.valueOf(base + Integer.parseInt(token.substring(1)));
            } catch (final NumberFormatException ex) {
                return null;
            }
        }
        if (token.charAt(0) == '^') {
            return null; // 局部坐标（^left ^up ^forward）不支持
        }
        try {
            return Integer.valueOf(Integer.parseInt(token));
        } catch (final NumberFormatException ex) {
            return null;
        }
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
        if (args == null || args.length < 7) {
            return CommandSupport.usage(sender, this);
        }
        // /fillbiome <from> <to> replace <filter>（原版 8 参数形式）：过滤替换未实现，明确拒绝。
        if ("replace".equalsIgnoreCase(args[6]) || args.length > 7) {
            return CommandSupport.error(sender, "Biome filter replacement (/fillbiome ... replace"
                    + " <filter>) is not supported by this runtime; only a direct biome id is"
                    + " supported (e.g. /fillbiome 0 -64 0 15 -49 15 minecraft:desert).");
        }
        final int[] raw = new int[6];
        for (int i = 0; i < 6; i++) {
            final int axis = i % 3;
            final Integer parsed = parseCoord(sender, args[i], axis);
            if (parsed == null) {
                if (args[i] != null && args[i].startsWith("~") && !(sender instanceof Player)) {
                    return CommandSupport.error(sender, "Relative coordinates (~) require a player"
                            + " sender (console has no position): " + args[i]);
                }
                return CommandSupport.error(sender, "Invalid coordinate: " + args[i]
                        + " (expected integer or ~ relative to a player)");
            }
            raw[i] = parsed.intValue();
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
        if (minY < -64 || maxY > 319) {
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
        final String biomeToken = args[6];
        // 解析群系：直接 id 或群系 tag（#namespace:path；BiomeTags 由 vanilla 数据生成）。
        final boolean isTag = biomeToken != null && biomeToken.startsWith("#");
        final List<Integer> wireIds = new ArrayList<Integer>();
        if (isTag) {
            final String rawTag = biomeToken.substring(1).trim().toLowerCase(Locale.ROOT);
            final String tagKey = rawTag.indexOf(':') < 0 ? "minecraft:" + rawTag : rawTag;
            if (!tagKey.matches("[a-z0-9_.-]+:[a-z0-9_./-]+")) {
                return CommandSupport.error(sender, "Unknown biome: " + biomeToken);
            }
            final List<String> members = BiomeTags.members(tagKey);
            if (members.isEmpty()) {
                return CommandSupport.error(sender, "Unknown biome: " + biomeToken);
            }
            try {
                for (final String key : members) {
                    final int id = NativeBridge.worldBiomeWireId(key);
                    if (id >= 0 && !wireIds.contains(Integer.valueOf(id))) {
                        wireIds.add(Integer.valueOf(id));
                    }
                }
            } catch (final LinkageError | RuntimeException ex) {
                return CommandSupport.error(sender, "Biome registry is unavailable:"
                        + " NativeBridge.worldBiomeWireId is not bound (" + ex
                        + "); not faking biome fill.");
            }
            if (wireIds.isEmpty()) {
                return CommandSupport.error(sender, "Biome tag resolves to no registered biomes: "
                        + biomeToken);
            }
        } else {
            String norm = biomeToken == null ? "" : biomeToken.trim().toLowerCase(Locale.ROOT);
            if (norm.isEmpty()) {
                return CommandSupport.error(sender, "Unknown biome: " + biomeToken);
            }
            if (norm.indexOf(':') < 0) {
                norm = "minecraft:" + norm;
            }
            if (!norm.matches("[a-z0-9_.-]+:[a-z0-9_./-]+")) {
                return CommandSupport.error(sender, "Unknown biome: " + biomeToken);
            }
            final int wireId;
            try {
                wireId = NativeBridge.worldBiomeWireId(norm);
            } catch (final LinkageError | RuntimeException ex) {
                return CommandSupport.error(sender, "Biome registry is unavailable:"
                        + " NativeBridge.worldBiomeWireId is not bound (" + ex
                        + "); not faking biome fill.");
            }
            if (wireId < 0) {
                return CommandSupport.error(sender, "Unknown biome: " + biomeToken);
            }
            wireIds.add(Integer.valueOf(wireId));
        }
        final int[] counts = new int[2];
        final int rc;
        try {
            if (wireIds.size() == 1) {
                rc = NativeBridge.worldFillBiome(minX, minY, minZ, maxX, maxY, maxZ,
                        wireIds.get(0).intValue(), counts);
            } else {
                final int[] ids = new int[wireIds.size()];
                for (int i = 0; i < ids.length; i++) {
                    ids[i] = wireIds.get(i).intValue();
                }
                rc = NativeBridge.worldFillBiomeTags(minX, minY, minZ, maxX, maxY, maxZ,
                        ids, counts);
            }
        } catch (final LinkageError | RuntimeException ex) {
            return CommandSupport.error(sender, "Biome fill is unavailable:"
                    + " NativeBridge biome fill is not bound (" + ex
                    + "); nothing was changed.");
        }
        switch (rc) {
            case 0: {
                final int cells = counts.length > 0 ? counts[0] : 0;
                CommandSupport.send(sender, cells + " biome entry/entries set between "
                        + minX + ", " + minY + ", " + minZ + " and "
                        + maxX + ", " + maxY + ", " + maxZ);
                return true;
            }
            case -1:
                return CommandSupport.error(sender, "That position is not loaded");
            case -3:
                return CommandSupport.error(sender, "Biome overrides were applied in memory"
                        + " and chunks were resent, but saving " + "biomes.dat failed (see host"
                        + " log); the change will not survive a restart.");
            case -2:
            default:
                return CommandSupport.error(sender, "Biome fill was rejected by the native"
                        + " world layer (code " + rc + "); nothing was changed.");
        }
    }

    @Override
    public List<String> tabComplete(final CommandSender sender, final String[] args) {
        if (args == null || args.length < 7) {
            return List.of();
        }
        if (args.length == 7) {
            final String prefix = args[6] == null ? "" : args[6].toLowerCase(Locale.ROOT);
            final List<String> out = new ArrayList<String>();
            if (prefix.startsWith("#")) {
                final String bare = prefix.substring(1);
                for (final String tag : BiomeTags.tagKeys()) {
                    if (tag.startsWith(bare)) {
                        out.add("#" + tag);
                    }
                }
                return out;
            }
            for (final Biome biome : McBiomeRegistry.values()) {
                final String key = biome.getKey().toString();
                if (key.startsWith(prefix)) {
                    out.add(key);
                }
            }
            return out;
        }
        return List.of();
    }
}
