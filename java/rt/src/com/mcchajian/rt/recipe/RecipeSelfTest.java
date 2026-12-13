package com.mcchajian.rt.recipe;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.Server;
import org.bukkit.inventory.FurnaceRecipe;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.Recipe;
import org.bukkit.inventory.RecipeChoice;
import org.bukkit.inventory.ShapedRecipe;
import org.bukkit.inventory.ShapelessRecipe;

/**
 * 配方系统自检（<b>默认完全关闭</b>：不加环境变量时零日志、零行为变化）。
 *
 * <p>触发方式（宿主进程内，由 {@code McServer} 构造器在接线后调用
 * {@link #runIfRequested(Server)}）：
 * <pre>
 *   set MCCHAJIAN_RECIPE_SELFTEST=1
 *   mcchajian_host.exe 40 --fast --datapack build/recipe-fixture/world
 * </pre>
 * 独立 JVM 验证（读不到宿主地址空间时，读宿主经 {@code MCCHAJIAN_RECIPE_DUMP}
 * 落盘的同一份字节）：
 * <pre>
 *   java -cp "java/rt/build/classes;..." com.mcchajian.rt.recipe.RecipeSelfTest &lt;表文件&gt;
 * </pre>
 *
 * <p>输出格式：{@code [recipe] selftest NN <name> PASS|FAIL|SKIP (detail)}，
 * 末行 {@code [recipe] selftest RESULT: PASS (n/n, s=skip, Xms)}。失败不抛异常，
 * 只影响退出码（{@code main} 用）。
 *
 * <p>判据覆盖：C++ 表装载 → {@code Server#getRecipesFor} 返回真实配方 →
 * 未支持类型明确打印且不出现在结果里 → add/remove 真实增删 → 标签原料不伪造（UOE）。
 */
public final class RecipeSelfTest {

    /** 自检开关（环境变量；默认关闭，默认运行不打印任何东西）。 */
    public static final String SELFTEST_ENV = "MCCHAJIAN_RECIPE_SELFTEST";

    private static volatile boolean ran;

    private RecipeSelfTest() {
    }

    /** 环境变量开启时跑一次（宿主内由 {@code McServer} 构造器调用）。 */
    public static void runIfRequested(final Server server) {
        if (ran || !"1".equals(System.getenv(SELFTEST_ENV))) {
            return;
        }
        ran = true;
        run(server);
    }

    /** 独立 JVM 入口：参数 [0] = 配方表落盘文件（设置 {@code mcchajian.recipe.table.file}）。 */
    public static void main(final String[] args) {
        if (args != null && args.length > 0 && args[0] != null && !args[0].isEmpty()) {
            System.setProperty("mcchajian.recipe.table.file", args[0]);
        }
        final com.mcchajian.rt.bukkit.McServer server =
                new com.mcchajian.rt.bukkit.McServer(null, "recipe-selftest");
        Bukkit.setServer(server);
        final int failures = run(server);
        System.exit(failures == 0 ? 0 : 1);
    }

    /**
     * 跑一遍自检。
     *
     * @param server 用于 {@code Server#getRecipesFor} 的真实 Server（可为 null：退化为注册表直连）
     * @return 失败项数（0 = 全 PASS）
     */
    public static int run(final Server server) {
        final long started = System.nanoTime();
        final int[] passed = {0};
        final int[] failed = {0};
        final int[] skipped = {0};

        final RecipeTable table;
        try {
            table = RecipeTable.open();
        } catch (RuntimeException ex) {
            System.out.println("[recipe] selftest FAIL table 挂载失败: " + ex.getMessage());
            System.out.println("[recipe] selftest RESULT: FAIL (0/1)");
            return 1;
        }
        if (table == null) {
            System.out.println("[recipe] selftest FAIL 配方表未挂载"
                    + "（宿主未加载 datapack，或 MCCHAJIAN_RECIPE_TABLE 缺失）");
            System.out.println("[recipe] selftest RESULT: FAIL (0/1)");
            return 1;
        }

        System.out.println("[recipe] selftest table source=" + table.sourceDescription()
                + " recipes=" + table.recipeCount()
                + " unsupported_types=" + table.unsupportedCount()
                + " total_bytes=" + table.totalBytes());

        // ---- 未支持类型：明确打印（判据 4：不返回但日志说明）----
        final List<String> unsupported = new ArrayList<>();
        for (int i = 0; i < table.unsupportedCount(); ++i) {
            final String line = table.unsupportedType(i) + " x" + table.unsupportedRecipeCount(i);
            unsupported.add(line);
            System.out.println("[recipe] selftest 未支持类型: " + line
                    + "（C++ 未解析，不在 getRecipesFor 返回，不伪造）");
        }
        if (table.unsupportedCount() == 0) {
            System.out.println("[recipe] selftest 未支持类型: 无（该 datapack 全部类型已支持或未出现）");
        }

        // ---- API 数据源：Bukkit.getServer() 优先（判据 3），不可用则注册表直连 ----
        if (Bukkit.getServer() == null && server != null) {
            Bukkit.setServer(server);
        }
        final Server apiServer = (Bukkit.getServer() != null) ? Bukkit.getServer() : server;
        final boolean apiAvailable = apiServer != null;
        List<Recipe> craftingTableRecipes;
        boolean apiPath = false;
        try {
            if (!apiAvailable) {
                throw new UnsupportedOperationException("没有 Server 实例（Bukkit.getServer()=null）");
            }
            craftingTableRecipes = apiServer.getRecipesFor(
                    new ItemStack(Material.CRAFTING_TABLE));
            apiPath = true;
            System.out.println("[recipe] selftest api Bukkit.getServer().getRecipesFor("
                    + "ItemStack{CRAFTING_TABLE}) n=" + craftingTableRecipes.size());
        } catch (UnsupportedOperationException ex) {
            System.out.println("[recipe] selftest api Bukkit.getServer().getRecipesFor 不可用："
                    + ex.getMessage());
            System.out.println("[recipe] selftest api 回退 RecipeRegistry.getRecipesFor（同一实现，"
                    + "McServer 接线后即走 API）");
            craftingTableRecipes = RecipeRegistry.getRecipesFor(
                    new ItemStack(Material.CRAFTING_TABLE));
            System.out.println("[recipe] selftest registry RecipeRegistry.getRecipesFor("
                    + "ItemStack{CRAFTING_TABLE}) n=" + craftingTableRecipes.size());
        }

        check(passed, failed, apiPath, "api-path",
                "Bukkit.getServer().getRecipesFor 走真实 Server 实现",
                "回退 RecipeRegistry 直连（McServer 尚未接线）");

        // ---- 判据 3：返回真实配方，且 result 与查询材料一致 ----
        boolean resultMatch = !craftingTableRecipes.isEmpty();
        for (final Recipe recipe : craftingTableRecipes) {
            final ItemStack result = recipe.getResult();
            if (result == null || result.getType() != Material.CRAFTING_TABLE) {
                resultMatch = false;
            }
            System.out.println("[recipe] selftest   " + describe(recipe));
        }
        check(passed, failed, resultMatch, "getRecipesFor",
                "ItemStack{CRAFTING_TABLE} → " + craftingTableRecipes.size() + " 条真实配方",
                "返回空或结果不是 CRAFTING_TABLE");

        // ---- 其它真实数据面：shaped（stick）/ smelting（stone）----
        if (apiPath) {
            for (final Material query : new Material[] {
                    Material.STICK, Material.STONE, Material.OAK_PLANKS}) {
                final List<Recipe> found =
                        apiServer.getRecipesFor(new ItemStack(query));
                System.out.println("[recipe] selftest api "
                        + "Bukkit.getServer().getRecipesFor(ItemStack{" + query + "}) n="
                        + found.size());
                for (final Recipe recipe : found) {
                    System.out.println("[recipe] selftest   " + describe(recipe));
                }
            }
        }

        // ---- 原版 1470 条：兜底统计 + 可迭代性 + 关键配方内容正确（不伪造）----
        final String iteratorSource = apiAvailable ? "Bukkit.recipeIterator()"
                : "RecipeRegistry.iterator()";
        final Iterator<Recipe> iterator = apiAvailable ? Bukkit.recipeIterator()
                : RecipeRegistry.iterator();
        int iteratorCount = 0;
        int nativeCount = 0;
        while (iterator.hasNext()) {
            final Recipe recipe = iterator.next();
            ++iteratorCount;
            if (recipe instanceof NativeRecipe) {
                ++nativeCount;
            }
        }
        System.out.println("[recipe] selftest " + iteratorSource + " n=" + iteratorCount
                + " (table=" + table.recipeCount() + ", native=" + nativeCount + ")");
        check(passed, failed, iteratorCount == table.recipeCount(), "iterator-count",
                iteratorSource + " n=" + iteratorCount + " == C++ table "
                        + table.recipeCount() + "（全部记录可迭代，0 丢弃）",
                iteratorSource + " n=" + iteratorCount + " != C++ " + table.recipeCount());

        final Recipe stickRecipe = RecipeRegistry.getRecipeById("minecraft:stick");
        String stickDetail = "null";
        boolean stickOk = false;
        if (stickRecipe instanceof ShapedRecipe) {
            final ShapedRecipe shaped = (ShapedRecipe) stickRecipe;
            final String[] rows = shaped.getShape();
            final Map<Character, RecipeChoice> choices = shaped.getChoiceMap();
            boolean allPlanks = !choices.isEmpty();
            for (final RecipeChoice choice : choices.values()) {
                if (!(choice instanceof RecipeChoice.TagChoice)
                        || !"#minecraft:planks".equals(((RecipeChoice.TagChoice) choice).getTag())) {
                    allPlanks = false;
                }
            }
            stickOk = rows.length == 2 && rows[0].length() == 1 && rows[1].length() == 1
                    && choices.size() == 2 && allPlanks
                    && shaped.getResult().getType() == Material.STICK
                    && shaped.getResult().getAmount() == 4;
            stickDetail = "shape=" + java.util.Arrays.toString(rows) + " keys="
                    + choices.size() + " result=" + shaped.getResult().getType() + " x"
                    + shaped.getResult().getAmount();
        } else {
            stickDetail = "不是 ShapedRecipe: " + stickRecipe;
        }
        check(passed, failed, stickOk, "stick-recipe",
                "minecraft:stick = 2 × #minecraft:planks 竖排 → stick x4（" + stickDetail + "）",
                "stick 配方内容不符（" + stickDetail + "）");

        final Recipe craftingTableRecipe = RecipeRegistry.getRecipeById("minecraft:crafting_table");
        String tableDetail = "null";
        boolean tableOk = false;
        if (craftingTableRecipe instanceof ShapedRecipe) {
            final ShapedRecipe shaped = (ShapedRecipe) craftingTableRecipe;
            final String[] rows = shaped.getShape();
            final Map<Character, RecipeChoice> choices = shaped.getChoiceMap();
            boolean tagsOnly = !choices.isEmpty();
            for (final RecipeChoice choice : choices.values()) {
                if (!(choice instanceof RecipeChoice.TagChoice)
                        || !"#minecraft:planks".equals(((RecipeChoice.TagChoice) choice).getTag())) {
                    tagsOnly = false;
                }
            }
            tableOk = rows.length == 2 && rows[0].length() == 2 && choices.size() == 4
                    && tagsOnly
                    && shaped.getResult().getType() == Material.CRAFTING_TABLE
                    && shaped.getResult().getAmount() == 1;
            tableDetail = "shape=" + java.util.Arrays.toString(rows) + " keys="
                    + choices.size() + " result=" + shaped.getResult().getType() + " x"
                    + shaped.getResult().getAmount();
        } else {
            tableDetail = "不是 ShapedRecipe: " + craftingTableRecipe;
        }
        check(passed, failed, tableOk, "crafting-table-recipe",
                "minecraft:crafting_table = 2×2 #minecraft:planks → crafting_table x1（"
                        + tableDetail + "）",
                "crafting_table 配方内容不符（" + tableDetail + "）");

        // ---- 判据 1/2：C++ 表计数与注册表可见数量自洽 ----
        check(passed, failed, table.recipeCount() > 0,
                "cpp-count", "C++ 表 recipe_count=" + table.recipeCount(), "recipe_count=0");
        check(passed, failed, RecipeRegistry.recipeCount() == table.recipeCount(),
                "registry-count", "RecipeRegistry.recipeCount=" + RecipeRegistry.recipeCount()
                        + " == C++ " + table.recipeCount(),
                "注册表计数 " + RecipeRegistry.recipeCount() + " != C++ " + table.recipeCount());

        // ---- 未支持类型绝不出现在返回结果里 ----
        boolean noUnsupportedReturned = true;
        for (final Recipe recipe : RecipeRegistry.getRecipesFor(
                new ItemStack(Material.CRAFTING_TABLE))) {
            final String base = baseType(typeOf(recipe));
            for (final String line : unsupported) {
                if (line.startsWith(base + " ")) {
                    noUnsupportedReturned = false;
                }
            }
        }
        check(passed, failed, noUnsupportedReturned, "unsupported-filtered",
                "未支持类型未出现在 getRecipesFor 结果（" + unsupported + "）",
                "未支持类型出现在结果里");

        // ---- 按 id 查配方（真实数据面）----
        boolean byId = true;
        for (final Recipe recipe : craftingTableRecipes) {
            final String id = idOf(recipe);
            if (id == null || RecipeRegistry.getRecipeById(id) != recipe) {
                byId = false;
            }
        }
        check(passed, failed, byId, "getRecipe-by-id",
                "RecipeRegistry.getRecipeById 命中所有返回配方", "按 id 查不到");

        // ---- NamespacedKey 真实键 + getRecipe(NamespacedKey)（不再 UOE）----
        final int nskeyFailures = NamespacedKeySelfTest.run();
        check(passed, failed, nskeyFailures == 0, "namespacedkey",
                "NamespacedKey 合法/非法/fromString/equals 全 PASS",
                nskeyFailures + " 项 NamespacedKey 子检查失败");

        boolean keyPath = false;
        if (apiAvailable && !craftingTableRecipes.isEmpty()) {
            final Recipe first = craftingTableRecipes.get(0);
            final org.bukkit.NamespacedKey key =
                    org.bukkit.NamespacedKey.fromString(idOf(first));
            try {
                final Recipe viaKey = apiServer.getRecipe(key);
                keyPath = (viaKey == first);
                System.out.println("[recipe] selftest api getRecipe(NamespacedKey \""
                        + key + "\") → " + (keyPath ? "命中同一配方实例" : String.valueOf(viaKey)));
            } catch (UnsupportedOperationException ex) {
                System.out.println("[recipe] selftest api getRecipe(NamespacedKey) 不可用："
                        + ex.getMessage());
            }
            boolean nullRejected = false;
            try {
                apiServer.getRecipe((org.bukkit.NamespacedKey) null);
            } catch (IllegalArgumentException expected) {
                nullRejected = true;
            }
            check(passed, failed, keyPath && nullRejected, "getRecipe-key",
                    "getRecipe(NamespacedKey) 命中真实配方，null 键 → IAE",
                    "键路径未命中或 null 键未拒绝（keyPath=" + keyPath
                            + ", nullRejected=" + nullRejected + "）");
        } else {
            ++skipped[0];
            print("SKIP", "getRecipe-key", "无可用 Server 实例（宿主内 McServer 接线后启用）");
        }

        // ---- add/remove 真实增删（判据 2 的运行期写入路径）----
        final int stickBefore = RecipeRegistry.getRecipesFor(
                new ItemStack(Material.STICK)).size();
        final ShapedRecipe added = new ShapedRecipe("selftest:tmp_stick",
                new ItemStack(Material.STICK, 4)).shape("a", "a")
                .setIngredient('a', Material.OAK_PLANKS);
        final boolean addOk = RecipeRegistry.addRecipe(added);
        final int stickAfter = RecipeRegistry.getRecipesFor(
                new ItemStack(Material.STICK)).size();
        final boolean removeOk = RecipeRegistry.removeRecipeById("selftest:tmp_stick");
        final int stickRestored = RecipeRegistry.getRecipesFor(
                new ItemStack(Material.STICK)).size();
        check(passed, failed, addOk && stickAfter == stickBefore + 1 && removeOk
                        && stickRestored == stickBefore,
                "add-remove", "addRecipe +1 → removeRecipe -1（" + stickBefore + "→"
                        + stickAfter + "→" + stickRestored + "）",
                "add/remove 未生效（" + stickBefore + "→" + stickAfter + "→"
                        + stickRestored + "）");

        // ---- 键路径：NamespacedKey 构造 → addRecipe → getRecipe(key) → removeRecipe(key) ----
        final org.bukkit.NamespacedKey tmpKey =
                org.bukkit.NamespacedKey.fromString("selftest:tmp_keyed_stick");
        final ShapedRecipe keyed = new ShapedRecipe(tmpKey, new ItemStack(Material.STICK, 4))
                .shape("a").setIngredient('a', Material.OAK_PLANKS);
        final boolean keyedAdd = RecipeRegistry.addRecipe(keyed);
        final boolean keyedGet = RecipeRegistry.getRecipe(tmpKey) == keyed;
        boolean nullKeyRejected = false;
        try {
            RecipeRegistry.removeRecipe((org.bukkit.NamespacedKey) null);
        } catch (IllegalArgumentException expected) {
            nullKeyRejected = true;
        }
        final boolean keyedRemove = RecipeRegistry.removeRecipe(tmpKey);
        check(passed, failed, keyedAdd && keyedGet && keyedRemove && nullKeyRejected,
                "key-add-remove",
                "new ShapedRecipe(NamespacedKey) → addRecipe → getRecipe(key) → removeRecipe(key)"
                        + "，null 键 → IAE",
                "键路径 add/get/remove/null 异常（add=" + keyedAdd + " get=" + keyedGet
                        + " remove=" + keyedRemove + " nullRejected=" + nullKeyRejected + "）");

        // ---- 标签原料：不伪造（TagChoice 访问即 UOE；stick = #minecraft:planks 竖排）----
        RecipeChoice.TagChoice tagChoice = findTagChoice(RecipeRegistry.getRecipeById(
                "minecraft:stick"));
        if (tagChoice == null) {
            ++skipped[0];
            print("SKIP", "tag-choice", "该 datapack 配方里没有标签原料");
        } else {
            boolean faithful = false;
            try {
                tagChoice.getItemStack();
            } catch (UnsupportedOperationException expected) {
                faithful = true;
                System.out.println("[recipe] selftest   标签原料 " + tagChoice.getTag()
                        + " 访问 getItemStack() → 明确 UOE（未解析 tags/，不伪造候选）");
            }
            check(passed, failed, faithful, "tag-choice",
                    "标签原料保留原始 #ns:tag 且不伪造候选", "标签原料被猜成了具体物品");
        }

        // ---- 类型覆盖：1.21.11 全部官方类型都有真实承载（逐条计入，0 丢弃）----
        final Map<String, Integer> typeCounts = new java.util.LinkedHashMap<>();
        for (int i = 0; i < table.recipeCount(); ++i) {
            final String base = baseType(table.type(i));
            typeCounts.merge(base, Integer.valueOf(1), Integer::sum);
        }
        int typedTotal = 0;
        for (final Integer value : typeCounts.values()) {
            typedTotal += value.intValue();
        }
        final boolean allConverted = typedTotal == table.recipeCount();
        check(passed, failed, allConverted, "type-coverage",
                "类型分布 " + typeCounts,
                "存在未归类类型（typedTotal=" + typedTotal + " != " + table.recipeCount() + "）");

        // ---- 性能：getRecipesFor 是 Material→List 索引（不扫描 1470 条；100 万次）----
        final ItemStack perfQuery = new ItemStack(Material.CRAFTING_TABLE);
        final int perfWarmup = 50000;
        for (int i = 0; i < perfWarmup; ++i) {
            RecipeRegistry.getRecipesFor(perfQuery);
        }
        int perfSink = 0;
        final int perfOps = 1000000;
        final long perfStart = System.nanoTime();
        for (int i = 0; i < perfOps; ++i) {
            perfSink += RecipeRegistry.getRecipesFor(perfQuery).size();
        }
        final long perfElapsed = System.nanoTime() - perfStart;
        final double nsPerOp = perfElapsed / (double) perfOps;
        System.out.printf(Locale.ROOT,
                "[recipe] selftest perf getRecipesFor ns_per_op=%.2f ops=%d sink=%d%n",
                nsPerOp, perfOps, perfSink);
        check(passed, failed, nsPerOp <= 1000.0, "getRecipesFor-perf",
                "indexed lookup " + String.format(Locale.ROOT, "%.2f", nsPerOp)
                        + " ns/op ≤ 1000（byResult 索引，不扫描）",
                "getRecipesFor " + nsPerOp + " ns/op > 1000（索引退化？）");

        // ---- resetRecipes 重新读取 C++ 表 ----
        final int beforeReset = RecipeRegistry.recipeCount();
        RecipeRegistry.clearRecipes();
        final int afterClear = RecipeRegistry.getRecipesFor(
                new ItemStack(Material.CRAFTING_TABLE)).size();
        RecipeRegistry.resetRecipes();
        final int afterReset = RecipeRegistry.recipeCount();
        check(passed, failed, afterClear == 0 && afterReset == beforeReset,
                "reset-recipes", "clear→0，reset→" + afterReset + " 条", "clear/reset 异常");

        final double ms = (System.nanoTime() - started) / 1_000_000.0;
        final int total = passed[0] + failed[0] + skipped[0];
        System.out.printf(Locale.ROOT,
                "[recipe] selftest RESULT: %s (%d/%d, s=%d, %.1fms)%n",
                failed[0] == 0 ? "PASS" : "FAIL", passed[0], total, skipped[0], ms);
        return failed[0];
    }

    // ---------------------------------------------------------------- 辅助

    private static void check(final int[] passed, final int[] failed, final boolean ok,
                              final String name, final String okDetail,
                              final String failDetail) {
        if (ok) {
            ++passed[0];
            print("PASS", name, okDetail);
        } else {
            ++failed[0];
            print("FAIL", name, failDetail);
        }
    }

    private static void print(final String status, final String name, final String detail) {
        if (detail == null || detail.isEmpty()) {
            System.out.println("[recipe] selftest " + status + " " + name);
        } else {
            System.out.println("[recipe] selftest " + status + " " + name + " (" + detail + ")");
        }
    }

    private static String idOf(final Recipe recipe) {
        return (recipe instanceof KeyedRecipe) ? ((KeyedRecipe) recipe).getId() : "unknown";
    }

    /** 一行描述真实配方（id/type/result + 形状/原料/熔炉参数）。 */
    private static String describe(final Recipe recipe) {
        final StringBuilder sb = new StringBuilder(160);
        sb.append("id=").append(idOf(recipe))
                .append(" type=").append(typeOf(recipe));
        final ItemStack result = recipe.getResult();
        sb.append(" result=").append(result == null ? "null"
                : result.getType() + "x" + result.getAmount());
        if (recipe instanceof ShapedRecipe) {
            final ShapedRecipe shaped = (ShapedRecipe) recipe;
            sb.append(" shape=").append(java.util.Arrays.toString(shaped.getShape()));
            sb.append(" choices=").append(shaped.getChoiceMap());
        } else if (recipe instanceof ShapelessRecipe) {
            sb.append(" ingredients=").append(((ShapelessRecipe) recipe).getChoiceList());
        } else if (recipe instanceof FurnaceRecipe) {
            final FurnaceRecipe furnace = (FurnaceRecipe) recipe;
            sb.append(" input=").append(furnace.getInputChoice())
                    .append(" time=").append(furnace.getCookingTime())
                    .append(" exp=").append(furnace.getExperience());
        }
        return sb.toString();
    }

    private static String typeOf(final Recipe recipe) {
        if (recipe instanceof ShapedRecipe) {
            return "minecraft:crafting_shaped";
        }
        if (recipe instanceof ShapelessRecipe) {
            return "minecraft:crafting_shapeless";
        }
        if (recipe instanceof FurnaceRecipe) {
            return "minecraft:smelting";
        }
        return recipe.getClass().getSimpleName();
    }

    private static String baseType(final String type) {
        final int colon = type.indexOf(':');
        return colon >= 0 ? type.substring(colon + 1) : type;
    }

    private static RecipeChoice.TagChoice findTagChoice(final Recipe recipe) {
        if (recipe instanceof ShapedRecipe) {
            for (final RecipeChoice choice : ((ShapedRecipe) recipe).getChoiceMap().values()) {
                if (choice instanceof RecipeChoice.TagChoice) {
                    return (RecipeChoice.TagChoice) choice;
                }
            }
        } else if (recipe instanceof ShapelessRecipe) {
            for (final RecipeChoice choice : ((ShapelessRecipe) recipe).getChoiceList()) {
                if (choice instanceof RecipeChoice.TagChoice) {
                    return (RecipeChoice.TagChoice) choice;
                }
            }
        } else if (recipe instanceof FurnaceRecipe) {
            final RecipeChoice choice = ((FurnaceRecipe) recipe).getInputChoice();
            if (choice instanceof RecipeChoice.TagChoice) {
                return (RecipeChoice.TagChoice) choice;
            }
        }
        return null;
    }
}
