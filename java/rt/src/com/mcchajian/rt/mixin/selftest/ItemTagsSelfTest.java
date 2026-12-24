package com.mcchajian.rt.mixin.selftest;

import java.nio.file.Path;

import com.mcchajian.rt.NativeBridge;
import com.mcchajian.rt.mixin.MixinRegistry;
import com.mcchajian.rt.mixin.ShadowClassLoader;
import com.mcchajian.rt.mixin.ShadowItemNames;
import com.mcchajian.rt.mixin.ShadowSource;

/**
 * 第 138 轮（round 100）：真实 item tag 成员语义自测（独立 JVM，无宿主进程）。
 *
 * <p>加载当前影子树（build/fabric-r12z/classes-real-intermediary），加载真实 {@code Items}
 * (class_1802) 触发种子（ShadowClassLoader → RealShadowRuntime.registerShadowItem 登记
 * Item 对象 → 物品 id identity 表），用真实生成的 {@code ItemStack#method_31573(TagKey)}
 * 查询手工构造的真实 TagKey。真实 intermediary 树加载期由 {@code RealShadowSemantics.rewriteItemStack}
 * 把 method_31573 改写到 {@code RealShadowRuntime.itemStackIsTag}：{@code itemStackIsTag →
 * NativeBridge.itemTagContains → bridge DLL 导出 JNI → C++ item_tags_data}（198 core item tag
 * + 22 个 ItemTags 字段名别名）；{@code ShadowItemTags.isStack → shadowItemStackInTag} 是非真实树
 * 回退入口（真实树不走）。
 *
 * <p>ItemStack 用无参构造 + field_8038/field_8031 直接装配（独立 JVM 下 ShadowDispatch 未绑定，
 * 不能走 ItemStack(Item) 构造器的 asItem 调用）；被测的 getItem()/is(TagKey) 是真实生成代码。
 * 测试同时覆盖：嵌套展开（logs→#oak_logs、enchantable/armor→#head_armor→iron_helmet）、
 * 影子字段别名（head_armor_enchantable/bow_enchantable/note_block_top_instruments）、
 * 非 item 注册表、未知 tag、未映射物品（裸 Item）、空堆叠等边界。
 *
 * <p>运行：
 * {@code java -Ditemtags.shadowDir=build/fabric-r12z/classes-real-intermediary
 * -Ditemtags.bridge=build/native/msvc-x64-rel/mcchajian_bridge.dll -cp ... ItemTagsSelfTest}
 */
public final class ItemTagsSelfTest {
    private static int passed;
    private static int failed;

    private ItemTagsSelfTest() {
    }

    private static void check(final String label, final boolean ok, final Object detail) {
        if (ok) {
            passed++;
            System.out.println("PASS " + label);
        } else {
            failed++;
            System.out.println("FAIL " + label + " :: " + detail);
        }
    }

    public static void main(final String[] args) throws Exception {
        final String shadowDir = System.getProperty("itemtags.shadowDir",
                "build/fabric-r12z/classes-real-intermediary");
        final String bridge = System.getProperty("itemtags.bridge",
                "build/native/msvc-x64-rel/mcchajian_bridge.dll");
        System.load(Path.of(bridge).toAbsolutePath().toString());
        final ShadowSource full = ShadowSource.open(Path.of(shadowDir).toAbsolutePath());
        ShadowSource source = new ShadowSource() {
            @Override public byte[] readClass(String n) { return full.readClass(n); }
            @Override public boolean has(String n) {
                return !(n.startsWith("gen_nms/shadow/")) && full.has(n);
            }
            @Override public java.util.List<String> classNames() { return full.classNames(); }
            @Override public String description() { return "filtered(" + full.description() + ")"; }
            @Override public java.nio.file.Path rootPath() { return full.rootPath(); }
            @Override public void close() throws java.io.IOException { full.close(); }
        };
        MixinRegistry registry = new MixinRegistry();
        ShadowClassLoader loader = new ShadowClassLoader(source, registry,
                ItemTagsSelfTest.class.getClassLoader(), true);
        try {
            final Class<?> itemsCls = loader.loadShadowClass("net.minecraft.class_1802");
            final Class<?> stackCls = loader.loadShadowClass("net.minecraft.class_1799");
            final Class<?> itemCls = loader.loadShadowClass("net.minecraft.class_1792");
            final Class<?> tagCls = loader.loadShadowClass("net.minecraft.class_6862");
            final Class<?> idCls = loader.loadShadowClass("net.minecraft.class_2960");
            final Class<?> rkCls = loader.loadShadowClass("net.minecraft.class_5321");
            final java.lang.reflect.Constructor<?> idCtor =
                    idCls.getConstructor(String.class, String.class);
            final java.lang.reflect.Constructor<?> rkCtor =
                    rkCls.getConstructor(idCls, idCls);
            final java.lang.reflect.Constructor<?> tagCtor =
                    tagCls.getConstructor(rkCls, idCls);
            final java.lang.reflect.Method isTag =
                    stackCls.getMethod("method_31573", tagCls);
            final java.lang.reflect.Constructor<?> stackCtor =
                    stackCls.getDeclaredConstructor();
            final java.lang.reflect.Method setItem =
                    stackCls.getMethod("setField_8038", itemCls);
            // 生成方法的 setter 只写 ShadowMemory 槽；curated isEmpty/getItem 读 plain 字段，
            // 宿主构造器 ShadowStacks.init 会同时写两者；测试直接装配时也必须写 plain 字段。
            final java.lang.reflect.Field plainItemField = stackCls.getField("field_8038");
            final java.lang.reflect.Field countField = stackCls.getField("field_8031");

            Object rootId = idCtor.newInstance("minecraft", "root");
            java.util.function.BiFunction<String, String, Object> tag =
                    (registryPath, tagPath) -> {
                        try {
                            Object regId = idCtor.newInstance("minecraft", registryPath);
                            Object rk = rkCtor.newInstance(rootId, regId);
                            Object loc = idCtor.newInstance("minecraft", tagPath);
                            return tagCtor.newInstance(rk, loc);
                        } catch (final ReflectiveOperationException e) {
                            throw new IllegalStateException(e);
                        }
                    };

            // Items 种子：fieldForItem → class_1802 字段（plain 静态字段由种子写入）。
            final java.util.Map<String, Object> itemCache = new java.util.HashMap<>();
            java.util.function.Function<String, Object> item = itemId -> itemCache.computeIfAbsent(itemId, key -> {
                try {
                    final String field = ShadowItemNames.fieldForItem(key);
                    if (field == null) {
                        return null;
                    }
                    final Object value = itemsCls.getField(field).get(null);
                    return value;
                } catch (final ReflectiveOperationException e) {
                    throw new IllegalStateException(e);
                }
            });
            java.util.function.Function<String, Object> stackOf = itemId -> {
                try {
                    final Object it = item.apply(itemId);
                    if (it == null) {
                        return null;
                    }
                    final Object st = stackCtor.newInstance();
                    setItem.invoke(st, it);
                    plainItemField.set(st, it);
                    countField.setInt(st, 1);
                    return st;
                } catch (final ReflectiveOperationException e) {
                    throw new IllegalStateException(e);
                }
            };

            for (final String id : new String[]{
                "minecraft:oak_log", "minecraft:oak_planks", "minecraft:arrow", "minecraft:bow",
                "minecraft:iron_helmet", "minecraft:zombie_head", "minecraft:cobblestone",
                "minecraft:sweet_berries", "minecraft:air",
            }) {
                check("Items seed mapped " + id,
                        ShadowItemNames.fieldForItem(id) != null && item.apply(id) != null,
                        ShadowItemNames.fieldForItem(id));
            }

            // 1) 基本成员/非成员
            check("oak_log is minecraft:logs (nested #oak_logs)",
                    Boolean.TRUE.equals(isTag.invoke(stackOf.apply("minecraft:oak_log"),
                            tag.apply("item", "logs"))), "");
            check("oak_log is minecraft:oak_logs",
                    Boolean.TRUE.equals(isTag.invoke(stackOf.apply("minecraft:oak_log"),
                            tag.apply("item", "oak_logs"))), "");
            check("oak_log is minecraft:logs_that_burn",
                    Boolean.TRUE.equals(isTag.invoke(stackOf.apply("minecraft:oak_log"),
                            tag.apply("item", "logs_that_burn"))), "");
            check("oak_log is NOT minecraft:planks",
                    Boolean.FALSE.equals(isTag.invoke(stackOf.apply("minecraft:oak_log"),
                            tag.apply("item", "planks"))), "");
            check("oak_log is NOT minecraft:arrows",
                    Boolean.FALSE.equals(isTag.invoke(stackOf.apply("minecraft:oak_log"),
                            tag.apply("item", "arrows"))), "");
            check("oak_log is NOT minecraft:fox_food",
                    Boolean.FALSE.equals(isTag.invoke(stackOf.apply("minecraft:oak_log"),
                            tag.apply("item", "fox_food"))), "");
            check("oak_planks is minecraft:planks",
                    Boolean.TRUE.equals(isTag.invoke(stackOf.apply("minecraft:oak_planks"),
                            tag.apply("item", "planks"))), "");
            check("oak_planks is NOT minecraft:logs",
                    Boolean.FALSE.equals(isTag.invoke(stackOf.apply("minecraft:oak_planks"),
                            tag.apply("item", "logs"))), "");
            check("arrow is minecraft:arrows",
                    Boolean.TRUE.equals(isTag.invoke(stackOf.apply("minecraft:arrow"),
                            tag.apply("item", "arrows"))), "");
            check("cobblestone is minecraft:stone_tool_materials",
                    Boolean.TRUE.equals(isTag.invoke(stackOf.apply("minecraft:cobblestone"),
                            tag.apply("item", "stone_tool_materials"))), "");
            check("sweet_berries is minecraft:fox_food",
                    Boolean.TRUE.equals(isTag.invoke(stackOf.apply("minecraft:sweet_berries"),
                            tag.apply("item", "fox_food"))), "");

            // 2) 影子 ItemTags 字段名别名 + 深层嵌套
            check("bow is minecraft:enchantable/bow",
                    Boolean.TRUE.equals(isTag.invoke(stackOf.apply("minecraft:bow"),
                            tag.apply("item", "enchantable/bow"))), "");
            check("bow is minecraft:bow_enchantable (field-name alias)",
                    Boolean.TRUE.equals(isTag.invoke(stackOf.apply("minecraft:bow"),
                            tag.apply("item", "bow_enchantable"))), "");
            check("iron_helmet is minecraft:enchantable/head_armor",
                    Boolean.TRUE.equals(isTag.invoke(stackOf.apply("minecraft:iron_helmet"),
                            tag.apply("item", "enchantable/head_armor"))), "");
            check("iron_helmet is minecraft:head_armor_enchantable (field-name alias)",
                    Boolean.TRUE.equals(isTag.invoke(stackOf.apply("minecraft:iron_helmet"),
                            tag.apply("item", "head_armor_enchantable"))), "");
            check("iron_helmet is minecraft:enchantable/armor (3-level nested)",
                    Boolean.TRUE.equals(isTag.invoke(stackOf.apply("minecraft:iron_helmet"),
                            tag.apply("item", "enchantable/armor"))), "");
            check("iron_helmet is minecraft:armor_enchantable (field-name alias)",
                    Boolean.TRUE.equals(isTag.invoke(stackOf.apply("minecraft:iron_helmet"),
                            tag.apply("item", "armor_enchantable"))), "");
            check("zombie_head is minecraft:noteblock_top_instruments",
                    Boolean.TRUE.equals(isTag.invoke(stackOf.apply("minecraft:zombie_head"),
                            tag.apply("item", "noteblock_top_instruments"))), "");
            check("zombie_head is minecraft:note_block_top_instruments (field-name alias)",
                    Boolean.TRUE.equals(isTag.invoke(stackOf.apply("minecraft:zombie_head"),
                            tag.apply("item", "note_block_top_instruments"))), "");

            // 3) 边界：非 item 注册表 / 未知 tag / 未映射物品 / 空堆叠
            check("oak_log with block-registry logs tag -> false",
                    Boolean.FALSE.equals(isTag.invoke(stackOf.apply("minecraft:oak_log"),
                            tag.apply("block", "logs"))), "");
            check("oak_log with unknown item tag -> false",
                    Boolean.FALSE.equals(isTag.invoke(stackOf.apply("minecraft:oak_log"),
                            tag.apply("item", "does_not_exist"))), "");
            check("air stack is NOT minecraft:logs",
                    Boolean.FALSE.equals(isTag.invoke(stackOf.apply("minecraft:air"),
                            tag.apply("item", "logs"))), "");
            final Object bareItem = itemCls.getDeclaredConstructor().newInstance();
            final Object bareStack = stackCtor.newInstance();
            setItem.invoke(bareStack, bareItem);
            plainItemField.set(bareStack, bareItem);
            countField.setInt(bareStack, 1);
            check("unmapped bare Item stack -> false",
                    Boolean.FALSE.equals(isTag.invoke(bareStack, tag.apply("item", "logs"))), "");
            final Object emptyStack = stackOf.apply("minecraft:oak_log");
            countField.setInt(emptyStack, 0);
            check("zero-count stack (isEmpty) -> false",
                    Boolean.FALSE.equals(isTag.invoke(emptyStack, tag.apply("item", "logs"))), "");
        } finally {
            loader.close();
            registry.close();
            source.close();
        }
        System.out.println("[itemtags] " + passed + " passed, " + failed + " failed");
        if (failed == 0) {
            System.out.println("ITEMTAGS RESULT: PASS (" + passed + " checks)");
        } else {
            System.out.println("ITEMTAGS RESULT: FAIL (" + failed + " failed, " + passed + " passed)");
            System.exit(1);
        }
    }
}
