package com.mcchajian.rt.recipe;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.logging.Logger;

import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.inventory.FurnaceRecipe;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.Recipe;
import org.bukkit.inventory.RecipeChoice;
import org.bukkit.inventory.ShapedRecipe;
import org.bukkit.inventory.ShapelessRecipe;
import org.bukkit.inventory.StonecuttingRecipe;

/**
 * C++ datapack 配方表 → Bukkit {@link Recipe} 的<b>运行时注册表</b>。
 *
 * <p><b>数据真源</b>：C++ 解析器（{@code native/src/datapack/}）产出的扁平表，经
 * {@link RecipeTable} 0 拷贝直读；本类只做类型转换与索引，不解析任何 JSON、不
 * 编造任何配方。
 *
 * <p><b>支持的类型</b>（C++ 已解析，1.21.11 原版全部 11 类）：
 * {@code crafting_shaped} → {@link ShapedRecipe}、{@code crafting_shapeless} →
 * {@link ShapelessRecipe}、{@code smelting} → {@link FurnaceRecipe}、{@code stonecutting}
 * → {@link StonecuttingRecipe}；其余原版类型（{@code blasting}、{@code smoking}、
 * {@code campfire_cooking}、{@code smithing_transform}、{@code smithing_trim}、
 * {@code crafting_transmute}、{@code crafting_special_*}、{@code crafting_decorated_pot}）
 * 保留真实 type/原料/产物，用 {@link NativeRecipe} 承载：{@code smithing_trim} 与
 * {@code crafting_special_*} 的 JSON 本身无 result，产物为空（不伪造），也不进
 * {@code getRecipesFor} 的产物索引（与原版一致）。
 *
 * <p><b>物品 id ↔ Material</b>：{@code minecraft:<path>} → 大写枚举名。注册表里没有的
 * id（模组物品等）不猜 Material：整条配方跳过并记日志（结果物品无法用 ItemStack
 * 表示），原料侧则保留为 {@link RecipeChoice.UnknownItemChoice}（访问时才抛 UOE）。
 * 标签原料（{@code #ns:tag}）保留为 {@link RecipeChoice.TagChoice}——C++ 还没解析
 * {@code tags/}，不把标签猜成候选物品。
 *
 * <p><b>线程模型</b>：首次查询时懒建表（synchronized）；建表完成后读路径无锁
 * （volatile 快照）；add/remove/clear 写路径 synchronized。
 */
public final class RecipeRegistry {

    private static final Logger LOG = Logger.getLogger("mcchajian");

    private static final Object LOCK = new Object();
    private static volatile State state;

    private RecipeRegistry() {
    }

    // ---------------------------------------------------------------- 状态

    private static final class State {
        final boolean mounted;
        final RecipeTable table;
        final List<Recipe> all;
        final Map<Material, List<Recipe>> byResult;
        final Map<String, Recipe> byId;

        State(final boolean mounted, final RecipeTable table, final List<Recipe> all,
              final Map<Material, List<Recipe>> byResult, final Map<String, Recipe> byId) {
            this.mounted = mounted;
            this.table = table;
            this.all = all;
            this.byResult = byResult;
            this.byId = byId;
        }

        static State empty() {
            return new State(false, null, Collections.<Recipe>emptyList(),
                    Collections.<Material, List<Recipe>>emptyMap(),
                    Collections.<String, Recipe>emptyMap());
        }
    }

    // ---------------------------------------------------------------- 建表

    private static State ensure() {
        State current = state;
        if (current != null) {
            return current;
        }
        synchronized (LOCK) {
            current = state;
            if (current != null) {
                return current;
            }
            current = build();
            state = current;
            return current;
        }
    }

    private static State build() {
        final RecipeTable table;
        try {
            table = RecipeTable.open();
        } catch (RuntimeException ex) {
            // 数据源已挂载但校验失败：绝不静默降级成"没有配方"。
            throw new IllegalStateException("配方表挂载失败: " + ex.getMessage(), ex);
        }
        if (table == null) {
            // 宿主没有加载 datapack（合法）：空表，且不打印任何日志（默认输出不变）。
            return State.empty();
        }

        final List<Recipe> all = new ArrayList<>();
        final Map<Material, List<Recipe>> byResult = new HashMap<>();
        final Map<String, Recipe> byId = new LinkedHashMap<>();
        int skippedUnknownResult = 0;
        int skippedBadShape = 0;
        int skippedModRecipes = 0;
        final List<String> skippedSamples = new ArrayList<>();
        // 第 50 轮（B3-4）：模组 jar 配方已进入 C++ 配方表（native 合成台/熔炉直接消费），
        // 但 Bukkit Recipe API 以 Material/ItemStack 为中心、无法表示模组物品与模组原料：
        // 模组命名空间的配方在 Java 侧整条跳过（保持 /recipe 1470 条原版口径与既有测试），
        // 数据包命名空间（如 r19probe）仍按旧行为进入。
        final java.util.Set<String> modIds = new java.util.HashSet<String>();
        try {
            modIds.addAll(com.mcchajian.rt.mod.ModLoader.loadedModIds());
        } catch (final RuntimeException | LinkageError ignored) {
            // 无模组运行时/隔离自测：空集合
        }

        for (int i = 0; i < table.recipeCount(); ++i) {
            final String id = table.id(i);
            final int idColon = id == null ? -1 : id.indexOf(':');
            if (idColon > 0 && modIds.contains(id.substring(0, idColon))) {
                ++skippedModRecipes;
                continue;
            }
            final String type = table.type(i);
            final String resultItem = table.resultItem(i);
            final int resultCount = table.resultCount(i);
            final boolean hasResult = !resultItem.isEmpty();
            final Material resultMaterial = hasResult ? materialOf(resultItem) : null;
            if (hasResult && resultMaterial == null) {
                ++skippedUnknownResult;
                if (skippedSamples.size() < 8) {
                    skippedSamples.add(resultItem + " (from " + id + ")");
                }
                continue;
            }
            final ItemStack result = hasResult
                    ? new ItemStack(resultMaterial, resultCount > 0 ? resultCount : 1)
                    : new ItemStack(Material.AIR);
            final String baseType = baseType(type);
            final Recipe recipe = buildTyped(table, i, id, type, baseType, result, hasResult);
            if (recipe == null) {
                ++skippedBadShape;
                if (skippedSamples.size() < 8) {
                    skippedSamples.add("bad pattern (from " + id + ")");
                }
                continue;
            }
            all.add(recipe);
            byId.put(id, recipe);
            if (hasResult) {
                List<Recipe> list = byResult.get(resultMaterial);
                if (list == null) {
                    list = new ArrayList<>();
                    byResult.put(resultMaterial, list);
                }
                list.add(recipe);
            }
        }

        // 未支持类型：明确日志（判据 4），绝不静默。
        for (int i = 0; i < table.unsupportedCount(); ++i) {
            LOG.warning("[recipe] 类型 " + table.unsupportedType(i) + " 未支持：跳过 "
                    + table.unsupportedRecipeCount(i) + " 条（不在 getRecipesFor 返回，不伪造）");
        }
        if (skippedModRecipes > 0) {
            LOG.info("[recipe] 模组配方 " + skippedModRecipes
                    + " 条由 native 合成/熔炉处理（Bukkit Recipe 不表示模组物品/原料，不在 /recipe 列表）");
        }
        if (skippedUnknownResult > 0) {
            LOG.warning("[recipe] 跳过 " + skippedUnknownResult
                    + " 条配方：结果物品 id 不在 Material 注册表（无法用 ItemStack 表示，不伪造）"
                    + (skippedSamples.isEmpty() ? "" : "，样例: " + skippedSamples));
        }
        if (skippedBadShape > 0) {
            LOG.warning("[recipe] 跳过 " + skippedBadShape
                    + " 条配方：pattern/ingredient 无法用 Bukkit 形状表示（数据不完整或标签/未知物品作原料时保留）");
        }
        LOG.info("[recipe] C++ 配方表已挂载 " + table.sourceDescription()
                + " recipes=" + table.recipeCount() + " unsupported_types="
                + table.unsupportedCount() + " total_bytes=" + table.totalBytes()
                + " -> Bukkit recipes=" + all.size());

        for (final Map.Entry<Material, List<Recipe>> entry : byResult.entrySet()) {
            entry.setValue(Collections.unmodifiableList(entry.getValue()));
        }
        return new State(true, table, Collections.unmodifiableList(all),
                Collections.unmodifiableMap(byResult), Collections.unmodifiableMap(byId));
    }

    private static String baseType(final String type) {
        if (type == null) {
            return "";
        }
        final int colon = type.indexOf(':');
        return colon >= 0 ? type.substring(colon + 1) : type;
    }

    /**
     * 一条 C++ 记录 → Bukkit {@link Recipe}：能用手写真实类的类型用真实类；
     * 其余官方类型（blasting / smoking / campfire_cooking / smithing_transform /
     * smithing_trim / crafting_transmute / crafting_special_* / crafting_decorated_pot
     * 及未来新增类型）用 {@link NativeRecipe}，保留原始 type + 原料，不丢数据、不伪造。
     *
     * @return 配方；null = shaped/shapeless/smelting 的数据本身无法用 Bukkit 形状表示
     */
    private static Recipe buildTyped(final RecipeTable table, final int index, final String id,
                                     final String type, final String baseType,
                                     final ItemStack result, final boolean hasResult) {
        if ("crafting_shaped".equals(baseType)) {
            return buildShaped(table, index, id, result);
        }
        if ("crafting_shapeless".equals(baseType)) {
            return buildShapeless(table, index, id, result);
        }
        if ("smelting".equals(baseType)) {
            return buildSmelting(table, index, id, result);
        }
        if ("stonecutting".equals(baseType)) {
            final String item = table.ingredient(index, 0);
            if (item.isEmpty()) {
                return null;
            }
            return new StonecuttingRecipe(NamespacedKey.fromString(id), result,
                    choiceOf(item));
        }
        return buildNative(table, index, id, type, result, hasResult);
    }

    /** 非三类手写配方类的统一真实数据面（原版类型字符串 + 原料 + 可选产物）。 */
    private static Recipe buildNative(final RecipeTable table, final int index,
                                      final String id, final String type,
                                      final ItemStack result, final boolean hasResult) {
        final List<RecipeChoice> ingredients = new ArrayList<>();
        for (int slot = 0; slot < table.ingredientCount(index) && slot < 9; ++slot) {
            final String item = table.ingredient(index, slot);
            if (!item.isEmpty()) {
                ingredients.add(choiceOf(item));
            }
        }
        return new NativeRecipe(id, type, result, ingredients, hasResult);
    }

    private static Recipe buildShaped(final RecipeTable table, final int index,
                                      final String id, final ItemStack result) {
        int maxRow = -1;
        int maxCol = -1;
        for (int row = 0; row < 3; ++row) {
            for (int col = 0; col < 3; ++col) {
                final String item = table.ingredient(index, row * 3 + col);
                if (!item.isEmpty()) {
                    if (row > maxRow) {
                        maxRow = row;
                    }
                    if (col > maxCol) {
                        maxCol = col;
                    }
                }
            }
        }
        if (maxRow < 0 || maxCol < 0) {
            return null; // 空 pattern：数据不完整，跳过（不伪造形状）
        }
        final String[] rows = new String[maxRow + 1];
        final Map<Character, RecipeChoice> choices = new LinkedHashMap<>();
        char symbol = 'a';
        for (int row = 0; row <= maxRow; ++row) {
            final StringBuilder shapeRow = new StringBuilder(maxCol + 1);
            for (int col = 0; col <= maxCol; ++col) {
                final String item = table.ingredient(index, row * 3 + col);
                if (item.isEmpty()) {
                    shapeRow.append(' ');
                } else {
                    shapeRow.append(symbol);
                    choices.put(Character.valueOf(symbol), choiceOf(item));
                    ++symbol;
                }
            }
            rows[row] = shapeRow.toString();
        }
        final ShapedRecipe recipe = new ShapedRecipe(id, result).shape(rows);
        for (final Map.Entry<Character, RecipeChoice> entry : choices.entrySet()) {
            recipe.setIngredient(entry.getKey().charValue(), entry.getValue());
        }
        return recipe;
    }

    private static Recipe buildShapeless(final RecipeTable table, final int index,
                                         final String id, final ItemStack result) {
        final ShapelessRecipe recipe = new ShapelessRecipe(id, result);
        int count = 0;
        for (int slot = 0; slot < table.ingredientCount(index) && slot < 9; ++slot) {
            final String item = table.ingredient(index, slot);
            if (item.isEmpty()) {
                continue;
            }
            recipe.addIngredient(choiceOf(item));
            ++count;
        }
        return count == 0 ? null : recipe;
    }

    private static Recipe buildSmelting(final RecipeTable table, final int index,
                                        final String id, final ItemStack result) {
        final String item = table.ingredient(index, 0);
        if (item.isEmpty()) {
            return null;
        }
        return new FurnaceRecipe(id, result, choiceOf(item));
    }

    /** datapack 原料串 → Bukkit 选择器（真实映射；标签/未知物品保留为诚实型选择器）。 */
    private static RecipeChoice choiceOf(final String item) {
        if (item.startsWith("#")) {
            return new RecipeChoice.TagChoice(item);
        }
        final Material material = materialOf(item);
        if (material == null) {
            return new RecipeChoice.UnknownItemChoice(item);
        }
        return new RecipeChoice.MaterialChoice(material);
    }

    // ---------------------------------------------------------------- 物品 id 映射

    /** {@code "minecraft:stone"} → {@code Material.STONE}；无法映射返回 null（不猜）。 */
    public static Material materialOf(final String itemId) {
        if (itemId == null || itemId.isEmpty()) {
            return null;
        }
        String path = itemId;
        final int colon = path.indexOf(':');
        if (colon >= 0) {
            final String namespace = path.substring(0, colon);
            if (!"minecraft".equals(namespace)) {
                return null; // 非原版命名空间：Material 表里没有（不猜测）
            }
            path = path.substring(colon + 1);
        }
        if (path.isEmpty()) {
            return null;
        }
        final String name = path.toUpperCase(Locale.ROOT);
        final Material cached = MATERIAL_CACHE.get(name);
        if (cached != null) {
            return cached;
        }
        try {
            final Material material = Material.valueOf(name);
            MATERIAL_CACHE.put(name, material);
            return material;
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }

    private static final Map<String, Material> MATERIAL_CACHE = new HashMap<>();

    /** {@code Material.STONE} → {@code "minecraft:stone"}（与 {@link #materialOf} 互逆）。 */
    public static String itemIdOf(final Material material) {
        if (material == null) {
            return null;
        }
        return "minecraft:" + material.name().toLowerCase(Locale.ROOT);
    }

    // ---------------------------------------------------------------- Bukkit API 面（McServer 委派）

    /** 表是否挂载（宿主加载了 datapack 配方表）。 */
    public static boolean mounted() {
        return ensure().mounted;
    }

    /** C++ 解析出的已支持配方总数（非 Bukkit 可表示数量）。 */
    public static int recipeCount() {
        final State s = ensure();
        return s.table == null ? 0 : s.table.recipeCount();
    }

    /** 未支持类型描述（诊断用；每项形如 {@code minecraft:campfire_cooking x2}）。 */
    public static List<String> unsupportedTypes() {
        final State s = ensure();
        if (s.table == null) {
            return Collections.emptyList();
        }
        final List<String> list = new ArrayList<>();
        for (int i = 0; i < s.table.unsupportedCount(); ++i) {
            list.add(s.table.unsupportedType(i) + " x" + s.table.unsupportedRecipeCount(i));
        }
        return Collections.unmodifiableList(list);
    }

    /**
     * {@code Server#getRecipesFor} 的真实实现：按产物 Material 返回配方快照。
     *
     * @param item 查询物品（null → IAE；空物品 → 空表）
     * @return 只读配方列表（可能为空）
     */
    public static List<Recipe> getRecipesFor(final ItemStack item) {
        if (item == null) {
            throw new IllegalArgumentException("item cannot be null");
        }
        final State s = ensure();
        if (item.isEmpty() || item.getType() == null) {
            return Collections.emptyList();
        }
        final List<Recipe> list = s.byResult.get(item.getType());
        return list == null ? Collections.<Recipe>emptyList() : list;
    }

    /**
     * 按 id（{@code ns:path}）取配方。
     *
     * @param id 配方 id（null → null）
     * @return 配方或 {@code null}
     */
    public static Recipe getRecipeById(final String id) {
        if (id == null) {
            return null;
        }
        return ensure().byId.get(id);
    }

    /**
     * {@code Server#getRecipe(NamespacedKey)} 的实现：按键取真实配方。
     *
     * @param key 配方键（null → IllegalArgumentException，Bukkit 语义）
     * @return 配方或 {@code null}（键合法但无此配方）
     */
    public static Recipe getRecipe(final NamespacedKey key) {
        if (key == null) {
            throw new IllegalArgumentException("key cannot be null");
        }
        return ensure().byId.get(key.toString());
    }

    /**
     * {@code Server#addRecipe} 的实现（真实插入到运行期配方表）。
     *
     * @param recipe 配方（必须实现 {@link KeyedRecipe} 以提供键）
     * @return true = 已加入；false = 同 id 已存在（Bukkit 语义）
     */
    public static boolean addRecipe(final Recipe recipe) {
        return addRecipe(recipe, true);
    }

    /**
     * {@code Server#addRecipe(Recipe, boolean)} 的实现。
     *
     * @param recipe   配方
     * @param override true = 同 id 覆盖（先移除旧项）；false = 同 id 时返回 false
     * @return true = 已加入/覆盖；false = 同 id 且 {@code override=false}
     */
    public static boolean addRecipe(final Recipe recipe, final boolean override) {
        if (recipe == null) {
            throw new IllegalArgumentException("recipe cannot be null");
        }
        ensure();
        final String id = keyOf(recipe);
        if (id == null || id.isEmpty()) {
            throw new UnsupportedOperationException(
                    "not implemented: Server.addRecipe"
                            + "（无法确定配方键：配方需实现 org.bukkit.Keyed（手写 Shaped/Shapeless/"
                            + "FurnaceRecipe 均实现）或 com.mcchajian.rt.recipe.KeyedRecipe）");
        }
        final ItemStack result;
        try {
            result = recipe.getResult();
        } catch (RuntimeException ex) {
            throw ex;
        }
        if (result == null || result.getType() == null || result.isEmpty()) {
            throw new IllegalArgumentException("recipe result cannot be null/empty");
        }
        synchronized (LOCK) {
            final State current = ensure();
            if (current.byId.containsKey(id)) {
                if (!override) {
                    return false;
                }
                removeByIdLocked(current, id);
            }
            final State next = mutate(current, recipe, id, result.getType());
            state = next;
            return true;
        }
    }

    /**
     * 按 id 移除（真实数据面；{@code NamespacedKey} 版本见
     * {@link #removeRecipe(NamespacedKey)}）。
     *
     * @param id 配方 id
     * @return true = 找到并移除
     */
    public static boolean removeRecipeById(final String id) {
        if (id == null) {
            return false;
        }
        synchronized (LOCK) {
            final State current = ensure();
            if (!current.byId.containsKey(id)) {
                return false;
            }
            removeByIdLocked(current, id);
            return true;
        }
    }

    /**
     * {@code Server#removeRecipe(NamespacedKey)} 的实现：按真实键移除。
     *
     * @param key 配方键（null → IllegalArgumentException，Bukkit 语义）
     * @return true = 找到并移除；false = 无此配方
     */
    public static boolean removeRecipe(final NamespacedKey key) {
        if (key == null) {
            throw new IllegalArgumentException("key cannot be null");
        }
        return removeRecipeById(key.toString());
    }

    /** {@code Server#recipeIterator()}：真实配方快照的迭代器（不可删除）。 */
    public static Iterator<Recipe> iterator() {
        return Collections.unmodifiableList(new ArrayList<>(ensure().all)).iterator();
    }

    /** {@code Server#clearRecipes()}：清空运行期配方表（不触碰 C++ 数据源）。 */
    public static void clearRecipes() {
        synchronized (LOCK) {
            state = State.empty();
        }
    }

    /** {@code Server#resetRecipes()}：丢弃运行期修改，重新从 C++ 表建表。 */
    public static void resetRecipes() {
        synchronized (LOCK) {
            state = null;
        }
        ensure();
    }

    /** {@code Server#updateRecipes()}：重新读取 C++ 表（同 resetRecipes）。 */
    public static void updateRecipes() {
        resetRecipes();
    }

    // ---------------------------------------------------------------- 内部变更辅助

    private static String keyOf(final Recipe recipe) {
        if (recipe instanceof org.bukkit.Keyed) {
            try {
                final NamespacedKey key = ((org.bukkit.Keyed) recipe).getKey();
                if (key != null) {
                    return key.toString();
                }
            } catch (RuntimeException ignored) {
                // 生成壳实现可能抛 UOE：退回 KeyedRecipe / 字符串键（不猜、不伪造）
            }
        }
        return (recipe instanceof KeyedRecipe) ? ((KeyedRecipe) recipe).getId() : null;
    }

    private static void removeByIdLocked(final State current, final String id) {
        final Recipe removed = current.byId.get(id);
        if (removed == null) {
            return;
        }
        final List<Recipe> all = new ArrayList<>(current.all);
        all.remove(removed);
        final Map<String, Recipe> byId = new LinkedHashMap<>(current.byId);
        byId.remove(id);
        final Map<Material, List<Recipe>> byResult = new HashMap<>();
        for (final Map.Entry<Material, List<Recipe>> entry : current.byResult.entrySet()) {
            final List<Recipe> list = new ArrayList<>(entry.getValue());
            list.remove(removed);
            byResult.put(entry.getKey(), list);
        }
        rebuildState(current.mounted, current.table, all, byResult, byId);
    }

    private static State mutate(final State current, final Recipe recipe, final String id,
                                final Material resultMaterial) {
        final List<Recipe> all = new ArrayList<>(current.all);
        all.add(recipe);
        final Map<Material, List<Recipe>> byResult = new HashMap<>();
        for (final Map.Entry<Material, List<Recipe>> entry : current.byResult.entrySet()) {
            byResult.put(entry.getKey(), new ArrayList<>(entry.getValue()));
        }
        byResult.computeIfAbsent(resultMaterial, key -> new ArrayList<>()).add(recipe);
        final Map<String, Recipe> byId = new LinkedHashMap<>(current.byId);
        byId.put(id, recipe);
        return buildState(current.mounted, current.table, all, byResult, byId);
    }

    private static void rebuildState(final boolean mounted, final RecipeTable table,
                                     final List<Recipe> all,
                                     final Map<Material, List<Recipe>> byResult,
                                     final Map<String, Recipe> byId) {
        state = buildState(mounted, table, all, byResult, byId);
    }

    private static State buildState(final boolean mounted, final RecipeTable table,
                                    final List<Recipe> all,
                                    final Map<Material, List<Recipe>> byResult,
                                    final Map<String, Recipe> byId) {
        final Map<Material, List<Recipe>> frozenResult = new HashMap<>();
        for (final Map.Entry<Material, List<Recipe>> entry : byResult.entrySet()) {
            frozenResult.put(entry.getKey(), Collections.unmodifiableList(entry.getValue()));
        }
        return new State(mounted, table, Collections.unmodifiableList(all),
                Collections.unmodifiableMap(frozenResult), Collections.unmodifiableMap(byId));
    }
}
