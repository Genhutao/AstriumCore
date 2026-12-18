package com.mcchajian.rt.command;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ThreadLocalRandom;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import org.bukkit.Material;
import org.bukkit.inventory.ItemStack;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import com.mcchajian.rt.inventory.ModItemRegistry;
import com.mcchajian.rt.mod.ModLoader;

/**
 * 战利品表（loot table）真实求值器 —— 供 {@code /loot give|spawn} 使用。
 *
 * <p><b>数据源</b>：启用的世界数据包（{@code /datapack enable|disable} 真实生效）与已加载模组 jar：
 * {@code data/<ns>/loot_table/<path>.json}（1.21 布局；兼容旧 {@code loot_tables/}）。
 *
 * <p><b>真实求值语义（支持子集）</b>：
 * <ul>
 *   <li>{@code pools}：每池 {@code rolls}（整数 / {@code {min,max}} / {@code {type:"constant"|"uniform"}}）、
 *       {@code entries}、可选池级/条目级 {@code conditions}（支持 {@code minecraft:random_chance}）；</li>
 *   <li>条目类型：{@code minecraft:item}（{@code name} + 权重 {@code weight}）、{@code minecraft:empty}、
 *       {@code minecraft:alternatives}（首个产出非空子条目）、{@code minecraft:group}（全部子条目）、
 *       {@code minecraft:loot_table}（嵌套表，深度 ≤8 防环）；</li>
 *   <li>物品函数：{@code minecraft:set_count}（常量/均匀区间、{@code add} 语义）；</li>
 *   <li>物品解析：{@code minecraft:*} → 原版 {@link Material}；模组命名空间 → 运行时模组物品
 *       （{@link ModItemRegistry#runtimeIdFor}，已注册才可用）；数量超堆叠上限自动拆栈。</li>
 * </ul>
 *
 * <p><b>不支持的字段明确报错（不静默忽略）</b>：其它条件/函数/条目类型、非零 {@code bonus_rolls}、
 * 非零 {@code quality}、未知条目名等 → 抛 {@link IllegalArgumentException} 并带原因；调用方原样回报。
 * 不使用战利品上下文（无 luck/击杀者/附魔/抢夺加成），随机源为进程内 {@link ThreadLocalRandom}。
 */
public final class LootTables {

    private static final int MAX_DEPTH = 8;
    private static final int MAX_ITEMS = 512;

    /** 实体战利品求值上下文（击杀掉落路径）：非 null 表示正在求值实体表。 */
    private static final class EntityContext {
        final String entityType;
        final boolean killedByPlayer;
        final int looting;
        final boolean fire;
        final boolean smeltsLoot;

        EntityContext(final String entityType, final boolean killedByPlayer, final int looting,
                      final boolean fire, final boolean smeltsLoot) {
            this.entityType = entityType;
            this.killedByPlayer = killedByPlayer;
            this.looting = looting;
            this.fire = fire;
            this.smeltsLoot = smeltsLoot;
        }
    }

    private static final ThreadLocal<EntityContext> ENTITY_CONTEXT =
            new ThreadLocal<EntityContext>();

    /** 破坏方块时的工具上下文（手持物品 + 附魔；由 InventoryBridge 从真实主手构造）。 */
    public static final class ToolInfo {
        public final String vanillaName;  // "shears" / "diamond_pickaxe"（小写 Material 名）
        public final String modItemId;    // "ns:path"（模组物品）或 null
        public final int fortune;
        public final int silkTouch;
        public final boolean shears;

        public ToolInfo(final String vanillaName, final String modItemId, final int fortune,
                        final int silkTouch) {
            this.vanillaName = vanillaName;
            this.modItemId = modItemId;
            this.fortune = Math.max(0, fortune);
            this.silkTouch = Math.max(0, silkTouch);
            this.shears = "shears".equals(vanillaName);
        }
    }

    /** 方块上下文：被破坏方块的 id + 真实属性（block_state_property 条件用）。 */
    private static final class BlockContext {
        final String blockId;
        final java.util.Map<String, String> props;
        final ToolInfo tool;
        final boolean propsKnown;

        BlockContext(final String blockId, final java.util.Map<String, String> props,
                     final ToolInfo tool, final boolean propsKnown) {
            this.blockId = blockId;
            this.props = props == null ? java.util.Collections.<String, String>emptyMap()
                    : props;
            this.tool = tool;
            this.propsKnown = propsKnown;
        }
    }

    private static final ThreadLocal<BlockContext> BLOCK_CONTEXT =
            new ThreadLocal<BlockContext>();

    private static ToolInfo currentTool() {
        final BlockContext ctx = BLOCK_CONTEXT.get();
        return ctx == null ? null : ctx.tool;
    }

    private LootTables() {
    }

    /** 求值结果 + 展示用数量（物品栈列表；每栈数量 ≤ 堆叠上限）。 */
    public static List<ItemStack> evaluate(final String rawTableId) {
        final String id = CommandFunctions.normalizeId(rawTableId);
        if (id == null) {
            throw new IllegalArgumentException("Invalid loot table id: " + rawTableId);
        }
        final List<ItemStack> out = new ArrayList<ItemStack>();
        evaluateTable(id, ThreadLocalRandom.current(), out, new HashSet<String>(), 0);
        return out;
    }

    /**
     * 方块破坏掉落：按真实方块战利品表 {@code data/<ns>/loot_table/blocks/<path>.json}
     * （世界数据包 + 模组 jar）求值。
     *
     * @return 掉落物品栈；表不存在返回 {@code null}（调用方回退到方块自身物品）；
     *         表存在但含不支持字段/求值失败时抛 {@link IllegalArgumentException}
     */
    public static List<ItemStack> evaluateBlock(final String rawBlockId) {
        return evaluateBlock(rawBlockId, null, null);
    }

    /**
     * 方块破坏掉落（带真实方块属性与破坏工具上下文）：用于生存手持破块与 {@code /setblock|/fill
     * ... destroy}。表不存在返回 {@code null}（调用方回退自身物品）；表存在但求值失败抛错。
     *
     * @param blockProps 被破坏方块 state 的真实属性（可为 null/空）
     * @param tool       破坏工具（可为 null = 无工具上下文，如命令 destroy / 空手）
     */
    public static List<ItemStack> evaluateBlock(final String rawBlockId,
                                                final java.util.Map<String, String> blockProps,
                                                final ToolInfo tool) {
        return evaluateBlock(rawBlockId, blockProps, tool, true);
    }

    /**
     * @param propsKnown 被破坏方块的属性是否已知（false = 模组方块 shadow StateDefinition 为空壳：
     *                   `block_state_property` 会明确报错，由调用方回退自身物品，不伪造属性）
     */
    public static List<ItemStack> evaluateBlock(final String rawBlockId,
                                                final java.util.Map<String, String> blockProps,
                                                final ToolInfo tool,
                                                final boolean propsKnown) {
        final String block = CommandFunctions.normalizeId(rawBlockId);
        if (block == null) {
            return null;
        }
        final int colon = block.indexOf(':');
        if (colon <= 0) {
            return null;
        }
        final String tableId = block.substring(0, colon + 1) + "blocks/"
                + block.substring(colon + 1);
        if (!exists(tableId)) {
            return null;
        }
        final List<ItemStack> out = new ArrayList<ItemStack>();
        final BlockContext prev = BLOCK_CONTEXT.get();
        BLOCK_CONTEXT.set(new BlockContext(block, blockProps, tool, propsKnown));
        try {
            evaluateTable(tableId, ThreadLocalRandom.current(), out, new HashSet<String>(), 0);
        } finally {
            if (prev == null) {
                BLOCK_CONTEXT.remove();
            } else {
                BLOCK_CONTEXT.set(prev);
            }
        }
        return out;
    }

    /** 表是否存在（启用数据包或模组 jar 中可读到 JSON）。 */
    public static boolean exists(final String rawTableId) {
        return readTableText(rawTableId) != null;
    }

    /** 读取 loot table JSON 文本；不存在返回 null。 */
    static String readTableText(final String rawTableId) {
        final String id = CommandFunctions.normalizeId(rawTableId);
        if (id == null) {
            return null;
        }
        final int colon = id.indexOf(':');
        final String ns = id.substring(0, colon);
        final String path = id.substring(colon + 1);
        String text = CommandFunctions.readResourceText(ns, "loot_table/" + path + ".json");
        if (text == null) {
            text = CommandFunctions.readResourceText(ns, "loot_tables/" + path + ".json");
        }
        return text;
    }

    /** 列出可用 loot table id（启用数据包目录 + 模组 jar；按名排序，最多 200 条供补全）。 */
    public static List<String> listIds() {
        final Set<String> ids = new java.util.TreeSet<String>();
        for (final Path pack : CommandFunctions.worldDatapackDirs()) {
            final Path data = pack.resolve("data");
            if (!Files.isDirectory(data)) {
                continue;
            }
            try (Stream<Path> namespaces = Files.list(data)) {
                for (final Path nsDir : (Iterable<Path>) namespaces::iterator) {
                    if (!Files.isDirectory(nsDir)) {
                        continue;
                    }
                    final String ns = nsDir.getFileName().toString();
                    for (final String dir : new String[] {"loot_table", "loot_tables"}) {
                        final Path root = nsDir.resolve(dir);
                        if (!Files.isDirectory(root)) {
                            continue;
                        }
                        try (Stream<Path> walk = Files.walk(root, 8)) {
                            for (final Path file : (Iterable<Path>) walk::iterator) {
                                if (Files.isRegularFile(file)
                                        && file.getFileName().toString().endsWith(".json")) {
                                    final String rel = root.relativize(file).toString()
                                            .replace('\\', '/');
                                    ids.add(ns + ":" + rel.substring(0, rel.length() - 5));
                                }
                            }
                        }
                    }
                }
            } catch (IOException ignored) {
                // 目录不可读：跳过该包。
            }
        }
        for (final Path jar : ModLoader.loadedJarPaths()) {
            if (jar == null || !Files.isRegularFile(jar)) {
                continue;
            }
            try (ZipFile zip = new ZipFile(jar.toFile())) {
                final java.util.Enumeration<? extends ZipEntry> entries = zip.entries();
                while (entries.hasMoreElements()) {
                    final String name = entries.nextElement().getName();
                    if (!name.startsWith("data/") || !name.endsWith(".json")) {
                        continue;
                    }
                    int slash = name.indexOf('/', 5);
                    if (slash < 0) {
                        continue;
                    }
                    final String ns = name.substring(5, slash);
                    final String rest = name.substring(slash + 1);
                    for (final String dir : new String[] {"loot_table/", "loot_tables/"}) {
                        if (rest.startsWith(dir)) {
                            ids.add(ns + ":" + rest.substring(dir.length(),
                                    rest.length() - 5));
                        }
                    }
                }
            } catch (IOException ignored) {
                // 坏 jar 跳过。
            }
        }
        final List<String> out = new ArrayList<String>(ids);
        if (out.size() > 200) {
            return out.subList(0, 200);
        }
        return out;
    }

    // ==================================================================
    //  求值
    // ==================================================================

    private static void evaluateTable(final String id, final java.util.Random rng,
                                      final List<ItemStack> out, final Set<String> visiting,
                                      final int depth) {
        if (depth > MAX_DEPTH) {
            throw new IllegalArgumentException("Loot table nesting too deep (>" + MAX_DEPTH
                    + ") at " + id);
        }
        if (!visiting.add(id)) {
            throw new IllegalArgumentException("Loot table cycle detected at " + id);
        }
        try {
            final String text = readTableText(id);
            if (text == null) {
                throw new IllegalArgumentException("Unknown loot table: " + id);
            }
            final JsonElement parsed;
            try {
                parsed = JsonParser.parseString(text);
            } catch (RuntimeException ex) {
                throw new IllegalArgumentException("Invalid JSON in loot table " + id + ": "
                        + ex.getMessage());
            }
            if (!parsed.isJsonObject()) {
                throw new IllegalArgumentException("Loot table " + id + " must be a JSON object");
            }
            final JsonObject root = parsed.getAsJsonObject();
            final JsonArray pools = array(root, "pools", id);
            if (pools == null) {
                throw new IllegalArgumentException("Loot table " + id + " has no pools");
            }
            if (!conditionsPass(root, id, rng)) {
                return;
            }
            for (final JsonElement poolEl : pools) {
                if (!poolEl.isJsonObject()) {
                    throw new IllegalArgumentException("Loot table " + id + ": pool is not an object");
                }
                final JsonObject pool = poolEl.getAsJsonObject();
                evaluatePool(pool, id, rng, out, visiting, depth);
            }
        } finally {
            visiting.remove(id);
        }
    }

    private static void evaluatePool(final JsonObject pool, final String tableId,
                                     final java.util.Random rng, final List<ItemStack> out,
                                     final Set<String> visiting, final int depth) {
        if (!conditionsPass(pool, tableId, rng)) {
            return;
        }
        final int rolls = numberProvider(pool.get("rolls"), 1, tableId, "rolls");
        final JsonElement bonus = pool.get("bonus_rolls");
        if (bonus != null && !bonus.isJsonNull()) {
            final double b = number(bonus, tableId, "bonus_rolls");
            if (b != 0.0d) {
                throw new IllegalArgumentException("Loot table " + tableId
                        + ": bonus_rolls=" + b + " is not supported (luck/bonus context absent)");
            }
        }
        final JsonArray entries = array(pool, "entries", tableId);
        if (entries == null || entries.size() == 0) {
            throw new IllegalArgumentException("Loot table " + tableId + ": pool has no entries");
        }
        int totalWeight = 0;
        final int[] weights = new int[entries.size()];
        for (int i = 0; i < entries.size(); i++) {
            final JsonElement el = entries.get(i);
            if (!el.isJsonObject()) {
                throw new IllegalArgumentException("Loot table " + tableId + ": entry is not an object");
            }
            final JsonObject entry = el.getAsJsonObject();
            final JsonElement quality = entry.get("quality");
            if (quality != null && !quality.isJsonNull() && number(quality, tableId, "quality") != 0.0d) {
                throw new IllegalArgumentException("Loot table " + tableId
                        + ": non-zero entry quality is not supported");
            }
            int w = 1;
            final JsonElement wEl = entry.get("weight");
            if (wEl != null && !wEl.isJsonNull()) {
                w = (int) number(wEl, tableId, "weight");
            }
            if (w < 0) {
                throw new IllegalArgumentException("Loot table " + tableId + ": negative weight");
            }
            weights[i] = w;
            totalWeight += w;
        }
        if (totalWeight <= 0) {
            return;
        }
        for (int r = 0; r < rolls; r++) {
            int pick = rng.nextInt(totalWeight);
            int chosen = 0;
            for (int i = 0; i < weights.length; i++) {
                pick -= weights[i];
                if (pick < 0) {
                    chosen = i;
                    break;
                }
            }
            final List<ItemStack> produced = new ArrayList<ItemStack>();
            evaluateEntry(entries.get(chosen).getAsJsonObject(), tableId, rng, produced,
                    visiting, depth);
            for (final ItemStack stack : produced) {
                if (out.size() >= MAX_ITEMS) {
                    throw new IllegalArgumentException("Loot table " + tableId
                            + " produced more than " + MAX_ITEMS + " item stacks");
                }
                out.add(stack);
            }
        }
    }

    private static void evaluateEntry(final JsonObject entry, final String tableId,
                                      final java.util.Random rng, final List<ItemStack> out,
                                      final Set<String> visiting, final int depth) {
        if (!conditionsPass(entry, tableId, rng)) {
            return;
        }
        final String type = string(entry, "type", tableId);
        if (type == null) {
            throw new IllegalArgumentException("Loot table " + tableId + ": entry has no type");
        }
        switch (type) {
            case "minecraft:item": {
                final String name = string(entry, "name", tableId);
                if (name == null) {
                    throw new IllegalArgumentException("Loot table " + tableId
                            + ": minecraft:item entry has no name");
                }
                emitItemEntry(entry, resolveItem(name, tableId), tableId, rng, out);
                return;
            }
            case "minecraft:block": {
                // 真实方块表条目：方块 id → 其物品形态（模组命名空间 → 运行时模组物品）；
                // 无物品形态的方块（空气/技术方块）不产出。数量/函数与 minecraft:item 同语义。
                final String name = string(entry, "name", tableId);
                if (name == null) {
                    throw new IllegalArgumentException("Loot table " + tableId
                            + ": minecraft:block entry has no name");
                }
                final ItemStack base = resolveBlockItem(name, tableId);
                if (base == null) {
                    return;
                }
                emitItemEntry(entry, base, tableId, rng, out);
                return;
            }
            case "minecraft:empty":
                return;
            case "minecraft:alternatives": {
                final JsonArray children = array(entry, "children", tableId);
                if (children == null) {
                    throw new IllegalArgumentException("Loot table " + tableId
                            + ": alternatives entry has no children");
                }
                for (final JsonElement childEl : children) {
                    if (!childEl.isJsonObject()) {
                        throw new IllegalArgumentException("Loot table " + tableId
                                + ": alternative child is not an object");
                    }
                    final List<ItemStack> produced = new ArrayList<ItemStack>();
                    evaluateEntry(childEl.getAsJsonObject(), tableId, rng, produced, visiting,
                            depth);
                    if (!produced.isEmpty()) {
                        out.addAll(produced);
                        return;
                    }
                }
                return;
            }
            case "minecraft:group": {
                final JsonArray children = array(entry, "children", tableId);
                if (children == null) {
                    throw new IllegalArgumentException("Loot table " + tableId
                            + ": group entry has no children");
                }
                for (final JsonElement childEl : children) {
                    if (!childEl.isJsonObject()) {
                        throw new IllegalArgumentException("Loot table " + tableId
                                + ": group child is not an object");
                    }
                    evaluateEntry(childEl.getAsJsonObject(), tableId, rng, out, visiting, depth);
                }
                return;
            }
            case "minecraft:loot_table": {
                String nested = string(entry, "value", tableId);
                if (nested == null) {
                    nested = string(entry, "name", tableId);
                }
                if (nested == null) {
                    throw new IllegalArgumentException("Loot table " + tableId
                            + ": nested loot_table entry has no value");
                }
                final String normalized = CommandFunctions.normalizeId(nested);
                if (normalized == null) {
                    throw new IllegalArgumentException("Loot table " + tableId
                            + ": invalid nested loot table id " + nested);
                }
                evaluateTable(normalized, rng, out, visiting, depth + 1);
                return;
            }
            default:
                throw new IllegalArgumentException("Loot table " + tableId
                        + ": loot entry type " + type + " is not supported");
        }
    }

    /**
     * 单条目（item/block）的产出：先按 functions 计算数量（set_count / limit_count；
     * explosion_decay、apply_bonus、copy_name、copy_components、copy_state 在无爆炸/工具附魔/
     * 方块实体上下文下为 no-op），再按最大堆叠拆栈。其它函数仍明确报错。
     */
    private static void emitItemEntry(final JsonObject entry, final ItemStack base,
                                      final String tableId, final java.util.Random rng,
                                      final List<ItemStack> out) {
        int count = 1;
        final JsonArray functions = array(entry, "functions", tableId);
        if (functions != null) {
            for (final JsonElement fnEl : functions) {
                if (!fnEl.isJsonObject()) {
                    throw new IllegalArgumentException("Loot table " + tableId
                            + ": function is not an object");
                }
                final JsonObject fn = fnEl.getAsJsonObject();
                // 函数自带 conditions（如 furnace_smelt 的"着火/抢夺熔炼"条件）不满足 → 跳过该函数。
                if (!conditionsPass(fn, tableId, rng)) {
                    continue;
                }
                String fnName = string(fn, "function", tableId);
                if (fnName == null) {
                    fnName = string(fn, "name", tableId);
                }
                if ("minecraft:set_count".equals(fnName)) {
                    final JsonElement addEl = fn.get("add");
                    final boolean add = addEl != null && !addEl.isJsonNull()
                            && addEl.getAsBoolean();
                    final int value = numberProvider(fn.get("count"), 1, tableId,
                            "set_count.count");
                    count = add ? count + value : value;
                } else if ("minecraft:limit_count".equals(fnName)) {
                    final int limit = numberProvider(fn.get("limit"), count, tableId,
                            "limit_count.limit");
                    if (count > limit) {
                        count = limit;
                    }
                } else if ("minecraft:enchanted_count_increase".equals(fnName)) {
                    // 抢夺附魔加成：无抢夺上下文（looting=0）不加；有抢夺时按 count 区间随机
                    // 追加 0..max（近似 vanilla，仅影响 looting>0 的路径）。
                    final EntityContext ctx = ENTITY_CONTEXT.get();
                    if (ctx != null && ctx.looting > 0) {
                        final int extraMax = numberProvider(fn.get("count"), 1, tableId,
                                "enchanted_count_increase.count");
                        if (extraMax > 0) {
                            count += rng.nextInt(extraMax + 1);
                        }
                    }
                } else if ("minecraft:set_custom_data".equals(fnName)) {
                    // 自定义数据组件（如鱼的变种标签）不随掉落物携带：保留物品本体（见审计边界）。
                } else if ("minecraft:apply_bonus".equals(fnName)) {
                    // 时运加成：无工具/无时运（level=0）为 no-op；uniform_bonus_count 追加
                    // 0..bonusMultiplier*level；ore_drops 按 vanilla OreDrops 公式倍增。
                    final ToolInfo tool = currentTool();
                    final int level = tool == null ? 0 : tool.fortune;
                    if (level > 0) {
                        String formula = string(fn, "formula", tableId);
                        if (formula == null) {
                            formula = "minecraft:uniform_bonus_count";
                        }
                        if ("minecraft:uniform_bonus_count".equals(formula)) {
                            int mult = 1;
                            if (fn.has("parameters") && fn.get("parameters").isJsonObject()) {
                                final JsonElement bm = fn.getAsJsonObject("parameters")
                                        .get("bonusMultiplier");
                                if (bm != null && bm.isJsonPrimitive()) {
                                    mult = Math.max(1, bm.getAsInt());
                                }
                            }
                            count += rng.nextInt(Math.max(1, mult * level + 1));
                        } else if ("minecraft:ore_drops".equals(formula)) {
                            int m = rng.nextInt(level + 2) - 1;
                            if (m < 0) {
                                m = 0;
                            }
                            count *= (m + 1);
                        } else {
                            throw new IllegalArgumentException("Loot table " + tableId
                                    + ": apply_bonus formula " + formula + " is not supported");
                        }
                    }
                } else if ("minecraft:explosion_decay".equals(fnName)
                        || "minecraft:copy_name".equals(fnName)
                        || "minecraft:copy_components".equals(fnName)
                        || "minecraft:copy_state".equals(fnName)) {
                    // 无爆炸/工具附魔/方块实体上下文：/loot 与 setblock destroy 语义下等价 no-op
                    //（copy_components / copy_state 的组件与方块状态数据不随物品携带，见审计边界）。
                } else {
                    throw new IllegalArgumentException("Loot table " + tableId
                            + ": loot function " + fnName + " is not supported");
                }
            }
        }
        if (count <= 0) {
            return;
        }
        final int max = base.getMaxStackSize() > 0 ? base.getMaxStackSize() : 64;
        int remaining = count;
        while (remaining > 0) {
            final int part = Math.min(remaining, max);
            final ItemStack stack = base.clone();
            stack.setAmount(part);
            out.add(stack);
            remaining -= part;
        }
    }

    /**
     * 实体击杀掉落：按真实实体战利品表 {@code data/<ns>/loot_table/entities/<path>.json}
     * （世界数据包 + 模组 jar；兼容旧 {@code entity/}）求值。
     *
     * @param rawType         实体类型 id（如 {@code graveyard:ghoul}；也接受 {@code zombie}）
     * @param killedByPlayer  是否玩家击杀（{@code minecraft:killed_by_player} 条件）
     * @param looting         抢夺等级（{@code random_chance_with_enchanted_bonus} /
     *                        {@code enchanted_count_increase}；0 = 无抢夺附魔）
     * @return 掉落物品栈；表不存在返回 {@code null}（调用方回退原生掉落表）；表存在但含
     *         不支持条件/函数时抛 {@link IllegalArgumentException}
     */
    public static List<ItemStack> evaluateEntity(final String rawType,
                                                 final boolean killedByPlayer,
                                                 final int looting) {
        return evaluateEntity(rawType, killedByPlayer, looting, false, false);
    }

    /**
     * 实体击杀掉落（带完整上下文）：{@code fire} = 击杀时实体着火；{@code smeltsLoot} =
     * 攻击者主手带 {@code #minecraft:smelts_loot} 附魔（火矢/火焰附加等，1.21.11 = 火焰附加）。
     */
    public static List<ItemStack> evaluateEntity(final String rawType,
                                                 final boolean killedByPlayer,
                                                 final int looting,
                                                 final boolean fire,
                                                 final boolean smeltsLoot) {
        final String type = CommandFunctions.normalizeId(rawType);
        if (type == null) {
            return null;
        }
        final String table = entityTableId(type);
        if (table == null) {
            return null;
        }
        final List<ItemStack> out = new ArrayList<ItemStack>();
        final EntityContext prev = ENTITY_CONTEXT.get();
        ENTITY_CONTEXT.set(new EntityContext(type, killedByPlayer, Math.max(0, looting),
                fire, smeltsLoot));
        try {
            evaluateTable(table, ThreadLocalRandom.current(), out, new HashSet<String>(), 0);
        } finally {
            if (prev == null) {
                ENTITY_CONTEXT.remove();
            } else {
                ENTITY_CONTEXT.set(prev);
            }
        }
        return out;
    }

    /** 实体类型 → 表 id（entities/ 优先，兼容 entity/）；表不存在返回 null。 */
    private static String entityTableId(final String entityType) {
        final int colon = entityType.indexOf(':');
        if (colon <= 0) {
            return null;
        }
        final String ns = entityType.substring(0, colon);
        final String path = entityType.substring(colon + 1);
        for (final String dir : new String[] {"entities", "entity"}) {
            final String id = ns + ":" + dir + "/" + path;
            if (exists(id)) {
                return id;
            }
        }
        return null;
    }

    /**
     * 方块 id → 其物品形态：模组命名空间走运行时模组物品（与方块同名；未注册物品返回
     * null = 无产出）；原版走 {@link Material#matchMaterial}。无物品形态的方块返回 null。
     */
    private static ItemStack resolveBlockItem(final String name, final String tableId) {
        if (ModItemRegistry.isModNamespace(name)) {
            final String normalized = ModItemRegistry.normalizeId(name);
            if (normalized == null) {
                return null;
            }
            final int runtimeId = ModItemRegistry.runtimeIdFor(normalized);
            if (runtimeId <= 0) {
                return null;
            }
            return ItemStack.modItem(normalized, runtimeId, 1);
        }
        final Material material;
        try {
            material = Material.matchMaterial(name);
        } catch (final IllegalArgumentException ex) {
            return null;
        }
        if (material == null || material == Material.AIR) {
            return null;
        }
        return new ItemStack(material, 1);
    }

    private static ItemStack resolveItem(final String name, final String tableId) {
        if (ModItemRegistry.isModNamespace(name)) {
            final String normalized = ModItemRegistry.normalizeId(name);
            if (normalized == null) {
                throw new IllegalArgumentException("Loot table " + tableId
                        + ": invalid item name " + name);
            }
            final int runtimeId = ModItemRegistry.runtimeIdFor(normalized);
            if (runtimeId <= 0) {
                throw new IllegalArgumentException("Loot table " + tableId
                        + ": unknown mod item " + name + " (not registered by any loaded mod)");
            }
            return ItemStack.modItem(normalized, runtimeId, 1);
        }
        final Material material;
        try {
            material = Material.matchMaterial(name);
        } catch (IllegalArgumentException ex) {
            throw new IllegalArgumentException("Loot table " + tableId
                    + ": unknown item " + name);
        }
        if (material == null || material == Material.AIR) {
            throw new IllegalArgumentException("Loot table " + tableId
                    + ": unknown item " + name);
        }
        return new ItemStack(material, 1);
    }

    // ==================================================================
    //  JSON 辅助
    // ==================================================================

    private static boolean conditionsPass(final JsonObject holder, final String tableId,
                                          final java.util.Random rng) {
        final JsonArray conditions = array(holder, "conditions", tableId);
        if (conditions == null) {
            return true;
        }
        for (final JsonElement el : conditions) {
            if (!el.isJsonObject()) {
                throw new IllegalArgumentException("Loot table " + tableId
                        + ": condition is not an object");
            }
            if (!conditionPass(el.getAsJsonObject(), tableId, rng)) {
                return false;
            }
        }
        return true;
    }

    /**
     * 单条件求值。支持的子集：
     * <ul>
     *   <li>{@code minecraft:random_chance}（rng）</li>
     *   <li>{@code minecraft:survives_explosion}：无爆炸上下文 → 恒真</li>
     *   <li>{@code minecraft:match_tool}：无工具上下文 → 空谓词视为通过，任何约束
     *       （items/enchantments/predicates…）不匹配（如精准采集/时运分支 → false，
     *       由 {@code alternatives} 走普通掉落分支）</li>
     *   <li>{@code minecraft:inverted} / {@code minecraft:any_of} / {@code minecraft:all_of}</li>
     * </ul>
     * 其它条件（block_state_property / table_bonus / 模组自定义…）明确报不支持。
     */
    private static boolean conditionPass(final JsonObject cond, final String tableId,
                                         final java.util.Random rng) {
        String type = string(cond, "type", tableId);
        if (type == null) {
            type = string(cond, "condition", tableId);
        }
        if (type == null) {
            throw new IllegalArgumentException("Loot table " + tableId
                    + ": condition has no type");
        }
        if ("minecraft:random_chance".equals(type)) {
            final JsonElement chanceEl = cond.get("chance");
            if (chanceEl == null || chanceEl.isJsonNull()) {
                throw new IllegalArgumentException("Loot table " + tableId
                        + ": random_chance condition has no chance");
            }
            final double chance = number(chanceEl, tableId, "chance");
            return rng.nextDouble() < chance;
        }
        if ("minecraft:survives_explosion".equals(type)) {
            return true;
        }
        if ("minecraft:killed_by_player".equals(type)) {
            final EntityContext ctx = ENTITY_CONTEXT.get();
            return ctx != null && ctx.killedByPlayer;
        }
        if ("minecraft:random_chance_with_enchanted_bonus".equals(type)) {
            final EntityContext ctx = ENTITY_CONTEXT.get();
            final int looting = ctx == null ? 0 : ctx.looting;
            final double chance;
            if (looting <= 0) {
                final JsonElement un = cond.get("unenchanted_chance");
                if (un == null || un.isJsonNull()) {
                    throw new IllegalArgumentException("Loot table " + tableId
                            + ": random_chance_with_enchanted_bonus has no unenchanted_chance");
                }
                chance = number(un, tableId, "unenchanted_chance");
            } else {
                final JsonElement en = cond.get("enchanted_chance");
                if (en == null || en.isJsonNull()) {
                    throw new IllegalArgumentException("Loot table " + tableId
                            + ": random_chance_with_enchanted_bonus has no enchanted_chance");
                }
                chance = enchantedChance(en, looting, tableId);
            }
            return rng.nextDouble() < chance;
        }
        if ("minecraft:entity_properties".equals(type)) {
            final EntityContext ctx = ENTITY_CONTEXT.get();
            if (ctx == null) {
                return false;
            }
            final JsonElement pred = cond.get("predicate");
            if (pred == null || pred.isJsonNull()) {
                return false;
            }
            if (!pred.isJsonObject()) {
                throw new IllegalArgumentException("Loot table " + tableId
                        + ": entity_properties predicate is not an object");
            }
            final JsonObject po = pred.getAsJsonObject();
            if (po.size() == 0) {
                return true;
            }
            // 逐键 AND 求值。可用上下文：
            //   type            击杀实体类型
            //   flags.is_on_fire 击杀时是否着火（mob 子系统无燃烧状态 → false）
            //   equipment        仅 direct_attacker 主手附魔 (#minecraft:smelts_loot = 火焰附加)
            //   type_specific    fishofthieves 的 trophy / treasured（mob 无该数据 → false）
            //   components       鱼变体等组件（不跟踪变体 → 不匹配）
            // 其它谓词键 / 其它 entity 目标（this 火焰、非主手装备等）→ 不匹配。
            final String entity = string(cond, "entity", tableId);
            for (final String key : po.keySet()) {
                final JsonElement val = po.get(key);
                if ("type".equals(key)) {
                    if (val.isJsonPrimitive() && val.getAsJsonPrimitive().isString()) {
                        if (!ctx.entityType.equals(
                                CommandFunctions.normalizeId(val.getAsString()))) {
                            return false;
                        }
                    } else if (val.isJsonArray()) {
                        boolean hit = false;
                        for (final JsonElement el : val.getAsJsonArray()) {
                            if (el.isJsonPrimitive() && el.getAsJsonPrimitive().isString()
                                    && ctx.entityType.equals(
                                            CommandFunctions.normalizeId(el.getAsString()))) {
                                hit = true;
                                break;
                            }
                        }
                        if (!hit) {
                            return false;
                        }
                    } else {
                        return false;
                    }
                } else if ("flags".equals(key)) {
                    if (entity != null && !"this".equals(entity)) {
                        return false;
                    }
                    if (!val.isJsonObject()) {
                        return false;
                    }
                    for (final java.util.Map.Entry<String, JsonElement> flag
                            : val.getAsJsonObject().entrySet()) {
                        if (!flag.getValue().isJsonPrimitive()
                                || !flag.getValue().getAsJsonPrimitive().isBoolean()) {
                            return false;
                        }
                        final boolean want = flag.getValue().getAsBoolean();
                        final boolean actual = "is_on_fire".equals(flag.getKey()) && ctx.fire;
                        if (actual != want) {
                            return false;
                        }
                    }
                } else if ("equipment".equals(key)) {
                    // 只有 direct_attacker 的主手附魔可求值；其它装备槽/物品谓词无上下文。
                    if (!"direct_attacker".equals(entity) || !val.isJsonObject()) {
                        return false;
                    }
                    final JsonObject eq = val.getAsJsonObject();
                    if (eq.size() == 0) {
                        continue;
                    }
                    if (!eq.has("mainhand") || eq.size() != 1
                            || !eq.get("mainhand").isJsonObject()) {
                        return false;
                    }
                    final JsonObject mh = eq.getAsJsonObject("mainhand");
                    if (mh.size() != 1 || !mh.has("predicates")
                            || !mh.get("predicates").isJsonObject()) {
                        return false;
                    }
                    final JsonObject preds = mh.getAsJsonObject("predicates");
                    if (preds.size() != 1 || !preds.has("minecraft:enchantments")) {
                        return false;
                    }
                    if (!smeltsLootMatches(preds.get("minecraft:enchantments"), ctx.smeltsLoot)) {
                        return false;
                    }
                } else if ("type_specific".equals(key)) {
                    if (!val.isJsonObject()) {
                        return false;
                    }
                    final JsonObject ts = val.getAsJsonObject();
                    final String tsType = string(ts, "type", tableId);
                    boolean actual = false;
                    if ("fishofthieves:trophy".equals(tsType)) {
                        actual = false;  // 本运行时不跟踪奖杯鱼
                    } else if ("fishofthieves:treasured".equals(tsType)) {
                        actual = false;  // 本运行时不跟踪珍藏鱼
                    } else {
                        return false;
                    }
                    for (final java.util.Map.Entry<String, JsonElement> f
                            : ts.entrySet()) {
                        if ("type".equals(f.getKey())) {
                            continue;
                        }
                        if (!f.getValue().isJsonPrimitive()
                                || !f.getValue().getAsJsonPrimitive().isBoolean()) {
                            return false;
                        }
                        if (f.getValue().getAsBoolean() != actual) {
                            return false;
                        }
                    }
                } else {
                    // components（变体）/ 其它未知键：无上下文 → 不匹配
                    return false;
                }
            }
            return true;
        }
        if ("fishofthieves:fish_variant_loot_config".equals(type)) {
            // FishOfThieves.CONFIG.general.enableFishItemDropWithVariant（默认 false）。
            return fishConfigValue("enableFishItemDropWithVariant", false);
        }
        if ("artifacts:config_value".equals(type)) {
            final String key = string(cond, "value", tableId);
            if (key == null) {
                throw new IllegalArgumentException("Loot table " + tableId
                        + ": artifacts:config_value condition has no value");
            }
            return artifactConfigValue(key);
        }
        if ("minecraft:block_state_property".equals(type)) {
            // 第 34 轮：被破坏方块的 id + 真实 state 属性（生存破块/命令 destroy 有上下文；
            // /loot 无方块上下文 → 明确报错而不是静默当成 false）。
            final BlockContext ctx = BLOCK_CONTEXT.get();
            if (ctx == null) {
                throw new IllegalArgumentException("Loot table " + tableId
                        + ": minecraft:block_state_property requires a broken-block context"
                        + " (not available for /loot give|spawn)");
            }
            if (!ctx.propsKnown) {
                throw new IllegalArgumentException("Loot table " + tableId
                        + ": minecraft:block_state_property needs block-state properties, but"
                        + " block " + ctx.blockId + " has no mirrored state definition"
                        + " (shadow StateDefinition is a shell)");
            }
            final String wantBlock = string(cond, "block", tableId);
            if (wantBlock != null) {
                final String want = CommandFunctions.normalizeId(wantBlock);
                if (want == null || !want.equals(ctx.blockId)) {
                    return false;
                }
            }
            final JsonElement propsEl = cond.get("properties");
            if (propsEl != null && !propsEl.isJsonNull()) {
                if (!propsEl.isJsonObject()) {
                    throw new IllegalArgumentException("Loot table " + tableId
                            + ": block_state_property properties is not an object");
                }
                for (final java.util.Map.Entry<String, JsonElement> p
                        : propsEl.getAsJsonObject().entrySet()) {
                    final String key = p.getKey().toLowerCase(Locale.ROOT);
                    final String actual = ctx.props.get(key);
                    final String want = p.getValue().isJsonPrimitive()
                            ? p.getValue().getAsString() : null;
                    if (actual == null || want == null
                            || !actual.equalsIgnoreCase(want)) {
                        return false;
                    }
                }
            }
            return true;
        }
        if ("minecraft:table_bonus".equals(type)) {
            // 时运概率表：索引 = 时运等级（无工具/无时运 = 0 → chances[0]）。
            final String enchant = string(cond, "enchantment", tableId);
            final JsonArray chances = array(cond, "chances", tableId);
            if (chances == null || chances.size() == 0) {
                throw new IllegalArgumentException("Loot table " + tableId
                        + ": table_bonus needs chances");
            }
            final ToolInfo tool = currentTool();
            int level = 0;
            if (tool != null && (enchant == null || enchant.endsWith("fortune"))) {
                level = tool.fortune;
            }
            final int index = Math.min(Math.max(level, 0), chances.size() - 1);
            final double chance = number(chances.get(index), tableId, "table_bonus chances");
            return rng.nextDouble() < chance;
        }
        if ("minecraft:match_tool".equals(type)) {
            final JsonElement pred = cond.get("predicate");
            if (pred == null || pred.isJsonNull() || !pred.isJsonObject()) {
                return false;
            }
            return toolMatches(pred.getAsJsonObject(), tableId);
        }
        if ("minecraft:inverted".equals(type)) {
            final JsonElement term = cond.get("term");
            if (term == null || !term.isJsonObject()) {
                throw new IllegalArgumentException("Loot table " + tableId
                        + ": inverted condition needs a term object");
            }
            return !conditionPass(term.getAsJsonObject(), tableId, rng);
        }
        if ("minecraft:any_of".equals(type) || "minecraft:all_of".equals(type)) {
            final JsonArray terms = array(cond, "terms", tableId);
            if (terms == null) {
                throw new IllegalArgumentException("Loot table " + tableId
                        + ": " + type + " condition needs terms");
            }
            final boolean any = "minecraft:any_of".equals(type);
            for (final JsonElement term : terms) {
                if (!term.isJsonObject()) {
                    throw new IllegalArgumentException("Loot table " + tableId
                            + ": condition term is not an object");
                }
                final boolean pass = conditionPass(term.getAsJsonObject(), tableId, rng);
                if (any && pass) {
                    return true;
                }
                if (!any && !pass) {
                    return false;
                }
            }
            return !any;
        }
        throw new IllegalArgumentException("Loot table " + tableId
                + ": condition type " + type + " is not supported");
    }

    /** 附魔加成概率：数字 或 {type:"linear", base, per_level_above_first}（等级 1 = base）。 */
    private static double enchantedChance(final JsonElement el, final int looting,
                                          final String tableId) {
        if (el.isJsonPrimitive() && el.getAsJsonPrimitive().isNumber()) {
            return el.getAsDouble();
        }
        if (!el.isJsonObject()) {
            throw new IllegalArgumentException("Loot table " + tableId
                    + ": enchanted_chance must be a number or linear provider");
        }
        final JsonObject obj = el.getAsJsonObject();
        final String type = string(obj, "type", tableId);
        if (type == null || "minecraft:linear".equals(type) || "linear".equals(type)) {
            final JsonElement baseEl = obj.get("base");
            if (baseEl == null) {
                throw new IllegalArgumentException("Loot table " + tableId
                        + ": linear enchanted_chance needs base");
            }
            double value = number(baseEl, tableId, "enchanted_chance.base");
            final JsonElement perEl = obj.get("per_level_above_first");
            if (perEl != null && !perEl.isJsonNull()) {
                value += number(perEl, tableId, "enchanted_chance.per_level_above_first")
                        * Math.max(0, looting - 1);
            }
            return value;
        }
        throw new IllegalArgumentException("Loot table " + tableId
                + ": enchanted_chance type " + type + " is not supported");
    }

    /** artifacts 配置表缓存（config/artifacts/items.toml：section.key -> bool）。 */
    private static volatile java.util.Map<String, Boolean> artifactConfigCache;

    /**
     * artifacts 模组配置条件（{@code artifacts:config_value}）：读取服务端工作目录下
     * {@code config/artifacts/items.toml}（{@code [item]} + {@code generateAsLoot = true}）。
     * 文件或键缺失时按模组生成默认值 true 处理（实测生成的 items.toml 47/47 项均为 true）。
     */
    private static boolean artifactConfigValue(final String dotted) {
        java.util.Map<String, Boolean> cfg = artifactConfigCache;
        if (cfg == null) {
            cfg = loadArtifactConfig();
            artifactConfigCache = cfg;
        }
        final Boolean value = cfg.get(dotted.toLowerCase(Locale.ROOT));
        return value == null || value.booleanValue();
    }

    private static java.util.Map<String, Boolean> loadArtifactConfig() {
        final java.util.Map<String, Boolean> out = new java.util.HashMap<String, Boolean>();
        final Path file = java.nio.file.Paths.get("config", "artifacts", "items.toml");
        if (!Files.isRegularFile(file)) {
            return out;
        }
        String section = "";
        try {
            for (final String raw : Files.readAllLines(file, StandardCharsets.UTF_8)) {
                final String line = raw.trim();
                if (line.isEmpty() || line.startsWith("#")) {
                    continue;
                }
                if (line.startsWith("[") && line.endsWith("]")) {
                    section = line.substring(1, line.length() - 1).trim()
                            .toLowerCase(Locale.ROOT);
                    continue;
                }
                final int eq = line.indexOf('=');
                if (eq <= 0) {
                    continue;
                }
                final String key = line.substring(0, eq).trim().toLowerCase(Locale.ROOT);
                final String val = line.substring(eq + 1).trim().toLowerCase(Locale.ROOT);
                final String full = section.isEmpty() ? key : section + "." + key;
                out.put(full, "true".equals(val));
            }
        } catch (final IOException ignored) {
            // 读失败：按默认值
        }
        return out;
    }

    /** {@code match_tool} 谓词：items（物品 id 列表）+ predicates.minecraft:enchantments。 */
    private static boolean toolMatches(final JsonObject pred, final String tableId) {
        if (pred.size() == 0) {
            return true;
        }
        final ToolInfo tool = currentTool();
        if (tool == null) {
            return false;
        }
        for (final java.util.Map.Entry<String, JsonElement> e : pred.entrySet()) {
            final String key = e.getKey();
            if ("items".equals(key)) {
                if (!toolItemMatches(e.getValue(), tool)) {
                    return false;
                }
            } else if ("predicates".equals(key)) {
                if (!e.getValue().isJsonObject()) {
                    return false;
                }
                final JsonObject po = e.getValue().getAsJsonObject();
                for (final java.util.Map.Entry<String, JsonElement> pe : po.entrySet()) {
                    if (!"minecraft:enchantments".equals(pe.getKey())) {
                        return false;  // 其它谓词类别（durability/components/...）无上下文
                    }
                    if (!toolEnchantmentsMatch(pe.getValue(), tool)) {
                        return false;
                    }
                }
            } else if ("count".equals(key) || "durability".equals(key)
                    || "nbt".equals(key) || "components".equals(key)) {
                return false;
            } else {
                return false;
            }
        }
        return true;
    }

    private static boolean toolItemMatches(final JsonElement el, final ToolInfo tool) {
        if (el.isJsonPrimitive() && el.getAsJsonPrimitive().isString()) {
            return toolItemEquals(el.getAsString(), tool);
        }
        if (el.isJsonArray()) {
            for (final JsonElement item : el.getAsJsonArray()) {
                if (item.isJsonPrimitive() && item.getAsJsonPrimitive().isString()
                        && toolItemEquals(item.getAsString(), tool)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean toolItemEquals(final String raw, final ToolInfo tool) {
        if (raw == null || raw.startsWith("#")) {
            return false;
        }
        final String id = CommandFunctions.normalizeId(raw);
        if (id == null) {
            return false;
        }
        if (id.startsWith("minecraft:")) {
            return tool.vanillaName != null
                    && id.equals("minecraft:" + tool.vanillaName);
        }
        return id.equals(tool.modItemId);
    }

    private static boolean toolEnchantmentsMatch(final JsonElement el, final ToolInfo tool) {
        if (el.isJsonPrimitive() && el.getAsJsonPrimitive().isString()) {
            return toolEnchantMatches(el.getAsString(), 1, 255, tool);
        }
        if (el.isJsonArray()) {
            for (final JsonElement item : el.getAsJsonArray()) {
                if (toolEnchantmentsMatch(item, tool)) {
                    return true;
                }
            }
            return false;
        }
        if (!el.isJsonObject()) {
            return false;
        }
        final JsonObject obj = el.getAsJsonObject();
        final JsonElement ench = obj.has("enchantments") ? obj.get("enchantments")
                : obj.get("enchantment");
        if (ench == null || ench.isJsonNull()) {
            return false;
        }
        int min = 1;
        int max = 255;
        final JsonElement levels = obj.get("levels");
        if (levels != null && levels.isJsonObject()) {
            if (levels.getAsJsonObject().has("min")) {
                min = levels.getAsJsonObject().get("min").getAsInt();
            }
            if (levels.getAsJsonObject().has("max")) {
                max = levels.getAsJsonObject().get("max").getAsInt();
            }
        }
        if (ench.isJsonPrimitive() && ench.getAsJsonPrimitive().isString()) {
            return toolEnchantMatches(ench.getAsString(), min, max, tool);
        }
        if (ench.isJsonArray()) {
            for (final JsonElement item : ench.getAsJsonArray()) {
                if (item.isJsonPrimitive() && item.getAsJsonPrimitive().isString()
                        && toolEnchantMatches(item.getAsString(), min, max, tool)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean toolEnchantMatches(final String raw, final int min, final int max,
                                              final ToolInfo tool) {
        if (raw == null) {
            return false;
        }
        String id = raw.trim().toLowerCase(Locale.ROOT);
        if (id.startsWith("#")) {
            id = id.substring(1);
        }
        if (id.startsWith("minecraft:")) {
            id = id.substring("minecraft:".length());
        }
        final int level;
        if ("silk_touch".equals(id)) {
            level = tool.silkTouch;
        } else if ("fortune".equals(id)) {
            level = tool.fortune;
        } else {
            level = 0;  // 其它附魔无上下文
        }
        return level >= min && level <= max;
    }

    /**
     * direct_attacker 主手附魔谓词：{@code {"enchantments": [...]}}（每项可为 "minecraft:fire_aspect"、
     * "#minecraft:smelts_loot" 或 {enchantments, levels} 对象）。1.21.11 smelts_loot 标签 = 火焰附加；
     * levels 满足 min≤level≤max 才匹配。
     */
    private static boolean smeltsLootMatches(final JsonElement el, final boolean smeltsLoot) {
        if (!smeltsLoot) {
            return false;
        }
        if (el.isJsonPrimitive() && el.getAsJsonPrimitive().isString()) {
            return smeltsTagContains(el.getAsString());
        }
        if (el.isJsonArray()) {
            for (final JsonElement item : el.getAsJsonArray()) {
                if (smeltsLootMatches(item, true)) {
                    return true;
                }
            }
            return false;
        }
        if (!el.isJsonObject()) {
            return false;
        }
        final JsonObject obj = el.getAsJsonObject();
        final JsonElement ench = obj.get("enchantments");
        final boolean contentOk;
        if (ench != null && !ench.isJsonNull()) {
            contentOk = smeltsLootMatches(ench, true);
        } else if (obj.has("enchantment")) {
            contentOk = smeltsLootMatches(obj.get("enchantment"), true);
        } else {
            return false;
        }
        if (!contentOk) {
            return false;
        }
        final JsonElement levels = obj.get("levels");
        if (levels == null || levels.isJsonNull()) {
            return true;
        }
        if (levels.isJsonObject()) {
            final JsonObject lo = levels.getAsJsonObject();
            final double min = lo.has("min") ? lo.get("min").getAsDouble() : 1.0;
            final double max = lo.has("max") ? lo.get("max").getAsDouble() : 255.0;
            return min <= 1.0 && max >= 1.0;
        }
        return true;  // 固定等级/区间对象以外：火焰附加等级 1 是常态
    }

    private static boolean smeltsTagContains(final String raw) {
        final String id = raw == null ? "" : raw.trim().toLowerCase(Locale.ROOT);
        return "#minecraft:smelts_loot".equals(id) || "minecraft:smelts_loot".equals(id)
                || "minecraft:fire_aspect".equals(id) || "fire_aspect".equals(id);
    }

    /** Fish of Thieves 配置缓存（config/fishofthieves.json: general.<key>）。 */
    private static volatile JsonObject fishConfigCache;

    private static boolean fishConfigValue(final String key, final boolean fallback) {
        JsonObject cfg = fishConfigCache;
        if (cfg == null) {
            final JsonObject loaded = new JsonObject();
            final Path file = java.nio.file.Paths.get("config", "fishofthieves.json");
            if (Files.isRegularFile(file)) {
                try {
                    final JsonElement el = JsonParser.parseString(
                            Files.readString(file, StandardCharsets.UTF_8));
                    if (el.isJsonObject()) {
                        final JsonElement general = el.getAsJsonObject().get("general");
                        if (general != null && general.isJsonObject()) {
                            for (final java.util.Map.Entry<String, JsonElement> e
                                    : general.getAsJsonObject().entrySet()) {
                                loaded.add(e.getKey(), e.getValue());
                            }
                        }
                    }
                } catch (final RuntimeException | IOException ignored) {
                    // 配置不可读：按模组默认值（false）
                }
            }
            cfg = loaded;
            fishConfigCache = cfg;
        }
        final JsonElement v = cfg.get(key);
        if (v != null && v.isJsonPrimitive() && v.getAsJsonPrimitive().isBoolean()) {
            return v.getAsBoolean();
        }
        return fallback;
    }

    private static JsonArray array(final JsonObject obj, final String key, final String tableId) {
        final JsonElement el = obj.get(key);
        if (el == null || el.isJsonNull()) {
            return null;
        }
        if (!el.isJsonArray()) {
            throw new IllegalArgumentException("Loot table " + tableId + ": field " + key
                    + " must be an array");
        }
        return el.getAsJsonArray();
    }

    private static String string(final JsonObject obj, final String key, final String tableId) {
        final JsonElement el = obj.get(key);
        if (el == null || el.isJsonNull()) {
            return null;
        }
        if (!el.isJsonPrimitive() || !el.getAsJsonPrimitive().isString()) {
            throw new IllegalArgumentException("Loot table " + tableId + ": field " + key
                    + " must be a string");
        }
        return el.getAsString();
    }

    private static double number(final JsonElement el, final String tableId, final String what) {
        if (!el.isJsonPrimitive() || !el.getAsJsonPrimitive().isNumber()) {
            throw new IllegalArgumentException("Loot table " + tableId + ": " + what
                    + " must be a number");
        }
        return el.getAsDouble();
    }

    /**
     * 数量提供器：整数 / {min,max} / {type:"constant",value} / {type:"uniform",min,max}。
     * 缺省返回 {@code fallback}。
     */
    private static int numberProvider(final JsonElement el, final int fallback,
                                      final String tableId, final String what) {
        if (el == null || el.isJsonNull()) {
            return fallback;
        }
        if (el.isJsonPrimitive() && el.getAsJsonPrimitive().isNumber()) {
            return integral(el.getAsDouble(), tableId, what);
        }
        if (!el.isJsonObject()) {
            throw new IllegalArgumentException("Loot table " + tableId + ": " + what
                    + " must be a number or object");
        }
        final JsonObject obj = el.getAsJsonObject();
        final String type = string(obj, "type", tableId);
        if (type == null || "minecraft:uniform".equals(type) || "uniform".equals(type)) {
            final JsonElement minEl = obj.get("min");
            final JsonElement maxEl = obj.get("max");
            if (minEl == null || maxEl == null) {
                throw new IllegalArgumentException("Loot table " + tableId + ": " + what
                        + " uniform provider needs min and max");
            }
            final int min = integral(number(minEl, tableId, what + ".min"), tableId, what);
            final int max = integral(number(maxEl, tableId, what + ".max"), tableId, what);
            if (max < min) {
                throw new IllegalArgumentException("Loot table " + tableId + ": " + what
                        + " has max < min");
            }
            return min + ThreadLocalRandom.current().nextInt(max - min + 1);
        }
        if ("minecraft:constant".equals(type) || "constant".equals(type)) {
            final JsonElement valueEl = obj.get("value");
            if (valueEl == null) {
                throw new IllegalArgumentException("Loot table " + tableId + ": " + what
                        + " constant provider needs value");
            }
            return integral(number(valueEl, tableId, what + ".value"), tableId, what);
        }
        throw new IllegalArgumentException("Loot table " + tableId + ": " + what
                + " provider type " + type + " is not supported");
    }

    private static int integral(final double value, final String tableId, final String what) {
        if (Double.isNaN(value) || Double.isInfinite(value)
                || value != Math.rint(value) || value < -2147483648.0d
                || value > 2147483647.0d) {
            throw new IllegalArgumentException("Loot table " + tableId + ": " + what
                    + " must be an integer");
        }
        return (int) value;
    }

    /** 展示用：物品栈名称（mod: id 或 material 小写名）。 */
    public static String describe(final ItemStack stack) {
        if (stack == null || stack.isEmpty()) {
            return "empty";
        }
        if (stack.isModItem()) {
            return stack.getModItemId() + " x" + stack.getAmount();
        }
        return stack.getType().name().toLowerCase(Locale.ROOT) + " x" + stack.getAmount();
    }
}
