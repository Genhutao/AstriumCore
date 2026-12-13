package com.mcchajian.rt.recipe;

import java.util.HashSet;
import java.util.Set;

import org.bukkit.NamespacedKey;

/**
 * {@link NamespacedKey} 单元自检（合法/非法/fromString/equals/静态工厂）。
 *
 * <p>独立运行：
 * <pre>
 *   java -cp "java/rt/build/classes;..." com.mcchajian.rt.recipe.NamespacedKeySelfTest
 * </pre>
 * 输出 {@code [nskey] selftest ... PASS|FAIL}，末行 {@code RESULT: PASS (n/n)}；
 * 也可由 {@link RecipeSelfTest} 在宿主内调用（{@link #run()} 返回失败项数）。
 */
public final class NamespacedKeySelfTest {

    private NamespacedKeySelfTest() {
    }

    /** 独立入口；失败返回 exit 1。 */
    public static void main(final String[] args) {
        final int failures = run();
        System.exit(failures == 0 ? 0 : 1);
    }

    /**
     * 跑一遍键自检。
     *
     * @return 失败项数（0 = 全 PASS）
     */
    public static int run() {
        final int[] passed = {0};
        final int[] failed = {0};

        // ---- 合法构造 ----
        final NamespacedKey key = new NamespacedKey("test", "crafting_table");
        check(passed, failed, "legal", "test:crafting_table".equals(key.toString()), key.toString());
        check(passed, failed, "legal.getKey", "crafting_table".equals(key.getKey()), key.getKey());
        check(passed, failed, "legal.getNamespace", "test".equals(key.getNamespace()),
                key.getNamespace());

        // ---- 非法构造（必须 IAE，不静默接受）----
        check(passed, failed, "illegal.namespace.uppercase",
                throwsIae(() -> new NamespacedKey("BAD", "x")), "BAD 命名空间应被拒绝");
        check(passed, failed, "illegal.namespace.empty",
                throwsIae(() -> new NamespacedKey("", "x")), "空命名空间应被拒绝");
        check(passed, failed, "illegal.key.space",
                throwsIae(() -> new NamespacedKey("ok", "bad key")), "键含空格应被拒绝");
        check(passed, failed, "illegal.key.empty",
                throwsIae(() -> new NamespacedKey("ok", "")), "空键应被拒绝");
        check(passed, failed, "illegal.null.namespace",
                throwsIae(() -> new NamespacedKey((String) null, "x")), "null 命名空间应被拒绝");

        // ---- fromString ----
        final NamespacedKey parsed = NamespacedKey.fromString("test:crafting_table");
        check(passed, failed, "fromString.ns", "test".equals(parsed.getNamespace()), parsed.toString());
        check(passed, failed, "fromString.equals", parsed.equals(key), parsed + " vs " + key);
        final NamespacedKey defaultNs = NamespacedKey.fromString("stone");
        check(passed, failed, "fromString.default",
                "minecraft".equals(defaultNs.getNamespace()) && "stone".equals(defaultNs.getKey()),
                defaultNs.toString());
        check(passed, failed, "fromString.twoColons",
                throwsIae(() -> NamespacedKey.fromString("a:b:c")), "两个冒号应被拒绝");

        // ---- equals / hashCode ----
        final NamespacedKey same = new NamespacedKey("test", "crafting_table");
        check(passed, failed, "equals.same", key.equals(same) && same.equals(key), "");
        check(passed, failed, "hashCode.same", key.hashCode() == same.hashCode(),
                key.hashCode() + " vs " + same.hashCode());
        check(passed, failed, "equals.different",
                !key.equals(new NamespacedKey("test", "other")), "");
        check(passed, failed, "equals.otherType", !key.equals("test:crafting_table"), "不应等于 String");
        final Set<NamespacedKey> set = new HashSet<>();
        set.add(key);
        set.add(same);
        check(passed, failed, "set.dedup", set.size() == 1, "set.size=" + set.size());

        // ---- 静态工厂 ----
        final NamespacedKey mc = NamespacedKey.minecraft("dirt");
        check(passed, failed, "factory.minecraft",
                "minecraft:dirt".equals(mc.toString()), mc.toString());
        final NamespacedKey random = NamespacedKey.randomKey();
        check(passed, failed, "factory.random",
                "minecraft".equals(random.getNamespace()) && random.getKey().length() == 24,
                random.toString());

        final int total = passed[0] + failed[0];
        System.out.printf("[nskey] selftest RESULT: %s (%d/%d)%n",
                failed[0] == 0 ? "PASS" : "FAIL", passed[0], total);
        return failed[0];
    }

    private static boolean throwsIae(final Runnable action) {
        try {
            action.run();
            return false;
        } catch (IllegalArgumentException expected) {
            return true;
        }
    }

    private static void check(final int[] passed, final int[] failed, final String name,
                              final boolean ok, final String detail) {
        if (ok) {
            ++passed[0];
            System.out.println("[nskey] selftest PASS " + name
                    + (detail.isEmpty() ? "" : " (" + detail + ")"));
        } else {
            ++failed[0];
            System.out.println("[nskey] selftest FAIL " + name + " (" + detail + ")");
        }
    }
}
