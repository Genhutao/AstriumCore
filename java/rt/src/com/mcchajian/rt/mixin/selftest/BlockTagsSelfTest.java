package com.mcchajian.rt.mixin.selftest;

import java.nio.file.Path;

import com.mcchajian.rt.NativeBridge;
import com.mcchajian.rt.mixin.MixinRegistry;
import com.mcchajian.rt.mixin.ShadowClassLoader;
import com.mcchajian.rt.mixin.ShadowSource;

/**
 * 第 137 轮（round 99）：真实 block tag 成员语义自测（独立 JVM，无宿主进程）。
 *
 * <p>加载当前影子树（build/fabric-r12z/classes-real-intermediary），用真实生成的
 * {@code net.minecraft.class_4970$class_4971#method_26164(TagKey)}（curated java_native →
 * {@code ShadowBlockTags.is}）调用手工构造的真实 {@code TagKey}/{@code BlockState}，
 * 经 {@code RealShadowRuntime.shadowBlockStateInTag} → {@code NativeBridge.blockTagContains}
 * → bridge DLL 导出的 JNI 符号 → C++ {@code block_tags_data.cpp}（204 tag + 5 别名）。
 *
 * <p>stateId 由 {@code NativeBridge.blockStateString} 扫描真实生成表得到（不硬编码 id）；
 * 测试覆盖：LOGS/LEAVES/FIRE/STONE_BRICKS/CROPS/DIRT/REPLACEABLE、mineable_with_* 别名、
 * 非 block 注册表、未知 tag、越界 state。
 *
 * <p>运行：
 * {@code java -Dblocktags.shadowDir=build/fabric-r12z/classes-real-intermediary
 * -Dblocktags.bridge=build/native/msvc-x64-rel/mcchajian_bridge.dll -cp ... BlockTagsSelfTest}
 */
public final class BlockTagsSelfTest {
    private static int passed;
    private static int failed;

    private BlockTagsSelfTest() {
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

    private static String baseName(final String s) {
        if (s == null) {
            return null;
        }
        final int b = s.indexOf('[');
        return b < 0 ? s : s.substring(0, b);
    }

    public static void main(final String[] args) throws Exception {
        final String shadowDir = System.getProperty("blocktags.shadowDir",
                "build/fabric-r12z/classes-real-intermediary");
        final String bridge = System.getProperty("blocktags.bridge",
                "build/native/msvc-x64-rel/mcchajian_bridge.dll");
        System.load(Path.of(bridge).toAbsolutePath().toString());
        final ShadowSource full = ShadowSource.open(Path.of(shadowDir).toAbsolutePath());
        // gen_nms/shadow/* (ShadowMemory/ShadowDispatch/ShadowBase) 交给 app classloader：
        // 独立 JVM 里 bridge DLL 由本测试的 app loader System.load，只有 app loader 定义的
        // ShadowMemory 才能解析到 Java_gen_nms_shadow_ShadowMemory_* 导出符号；net.minecraft.*
        // （含 ShadowBlockTags/ShadowBlockItems）仍由 ShadowClassLoader 从影子树定义。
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
                BlockTagsSelfTest.class.getClassLoader(), true);
        try {
            final Class<?> stateCls = loader.loadShadowClass("net.minecraft.class_2680");
            final Class<?> tagCls = loader.loadShadowClass("net.minecraft.class_6862");
            final Class<?> idCls = loader.loadShadowClass("net.minecraft.class_2960");
            final Class<?> rkCls = loader.loadShadowClass("net.minecraft.class_5321");
            final java.lang.reflect.Constructor<?> idCtor =
                    idCls.getConstructor(String.class, String.class);
            final java.lang.reflect.Constructor<?> rkCtor =
                    rkCls.getConstructor(idCls, idCls);
            final java.lang.reflect.Constructor<?> tagCtor =
                    tagCls.getConstructor(rkCls, idCls);
            final java.lang.reflect.Method isMethod =
                    stateCls.getMethod("method_26164", tagCls);
            final java.lang.reflect.Method setStateId =
                    stateCls.getMethod("shadowStateId", int.class);
            final java.lang.reflect.Constructor<?> stateCtor =
                    stateCls.getDeclaredConstructor();

            // 1) 扫描真实生成表，找到测试方块的 stateId（不硬编码 id）。
            final String[] wanted = {
                "minecraft:oak_log", "minecraft:oak_leaves", "minecraft:fire",
                "minecraft:stone_bricks", "minecraft:stone", "minecraft:air",
            };
            final java.util.Map<String, Integer> stateIds = new java.util.HashMap<>();
            for (int i = 0; i < 65536 && stateIds.size() < wanted.length; i++) {
                final String s = NativeBridge.blockStateString(i);
                final String base = baseName(s);
                if (base == null) {
                    continue;
                }
                for (final String w : wanted) {
                    if (w.equals(base) && !stateIds.containsKey(w)) {
                        stateIds.put(w, Integer.valueOf(i));
                    }
                }
            }
            for (final String w : wanted) {
                check("stateId found " + w, stateIds.containsKey(w), stateIds);
            }
            check("air stateId == 0", Integer.valueOf(0).equals(stateIds.get("minecraft:air")),
                    stateIds.get("minecraft:air"));

            // 2) 手工构造真实 TagKey(ResourceKey("minecraft:root", "<registry>"), Identifier)。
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

            Object oakLogState = stateCtor.newInstance();
            setStateId.invoke(oakLogState, stateIds.get("minecraft:oak_log"));
            Object oakLeavesState = stateCtor.newInstance();
            setStateId.invoke(oakLeavesState, stateIds.get("minecraft:oak_leaves"));
            Object fireState = stateCtor.newInstance();
            setStateId.invoke(fireState, stateIds.get("minecraft:fire"));
            Object bricksState = stateCtor.newInstance();
            setStateId.invoke(bricksState, stateIds.get("minecraft:stone_bricks"));
            Object stoneState = stateCtor.newInstance();
            setStateId.invoke(stoneState, stateIds.get("minecraft:stone"));
            Object airState = stateCtor.newInstance();
            setStateId.invoke(airState, stateIds.get("minecraft:air"));

            // 3) 真实 BlockTags 语义（单段路径，与种子化 BlockTags.* 同名）。
            check("oak_log is minecraft:logs",
                    Boolean.TRUE.equals(isMethod.invoke(oakLogState, tag.apply("block", "logs"))),
                    "");
            check("oak_log is minecraft:oak_logs",
                    Boolean.TRUE.equals(isMethod.invoke(oakLogState, tag.apply("block", "oak_logs"))),
                    "");
            check("oak_log is NOT minecraft:leaves",
                    Boolean.FALSE.equals(isMethod.invoke(oakLogState, tag.apply("block", "leaves"))),
                    "");
            check("oak_log is NOT minecraft:fire",
                    Boolean.FALSE.equals(isMethod.invoke(oakLogState, tag.apply("block", "fire"))),
                    "");
            check("oak_log is minecraft:mineable_with_axe (field-name alias)",
                    Boolean.TRUE.equals(isMethod.invoke(oakLogState,
                            tag.apply("block", "mineable_with_axe"))), "");
            check("oak_log is NOT minecraft:mineable_with_pickaxe",
                    Boolean.FALSE.equals(isMethod.invoke(oakLogState,
                            tag.apply("block", "mineable_with_pickaxe"))), "");
            check("oak_leaves is minecraft:leaves",
                    Boolean.TRUE.equals(isMethod.invoke(oakLeavesState,
                            tag.apply("block", "leaves"))), "");
            check("oak_leaves is NOT minecraft:logs",
                    Boolean.FALSE.equals(isMethod.invoke(oakLeavesState,
                            tag.apply("block", "logs"))), "");
            check("oak_leaves is minecraft:mineable_with_hoe",
                    Boolean.TRUE.equals(isMethod.invoke(oakLeavesState,
                            tag.apply("block", "mineable_with_hoe"))), "");
            check("fire is minecraft:fire",
                    Boolean.TRUE.equals(isMethod.invoke(fireState, tag.apply("block", "fire"))),
                    "");
            check("fire is minecraft:replaceable",
                    Boolean.TRUE.equals(isMethod.invoke(fireState,
                            tag.apply("block", "replaceable"))), "");
            check("fire is NOT minecraft:logs",
                    Boolean.FALSE.equals(isMethod.invoke(fireState, tag.apply("block", "logs"))),
                    "");
            check("stone_bricks is minecraft:stone_bricks",
                    Boolean.TRUE.equals(isMethod.invoke(bricksState,
                            tag.apply("block", "stone_bricks"))), "");
            check("stone_bricks is minecraft:mineable_with_pickaxe",
                    Boolean.TRUE.equals(isMethod.invoke(bricksState,
                            tag.apply("block", "mineable_with_pickaxe"))), "");
            check("stone is NOT minecraft:stone_bricks",
                    Boolean.FALSE.equals(isMethod.invoke(stoneState,
                            tag.apply("block", "stone_bricks"))), "");
            check("stone is NOT minecraft:dirt",
                    Boolean.FALSE.equals(isMethod.invoke(stoneState, tag.apply("block", "dirt"))),
                    "");
            check("air is minecraft:replaceable",
                    Boolean.TRUE.equals(isMethod.invoke(airState,
                            tag.apply("block", "replaceable"))), "");
            check("air is NOT minecraft:logs",
                    Boolean.FALSE.equals(isMethod.invoke(airState, tag.apply("block", "logs"))),
                    "");
            // 4) 边界：非 block 注册表 / 未知 tag / 越界 state。
            check("item-registry tag (minecraft:item, logs) -> false",
                    Boolean.FALSE.equals(isMethod.invoke(oakLogState,
                            tag.apply("item", "logs"))), "");
            check("unknown block tag -> false",
                    Boolean.FALSE.equals(isMethod.invoke(oakLogState,
                            tag.apply("block", "does_not_exist"))), "");
            Object outOfRange = stateCtor.newInstance();
            setStateId.invoke(outOfRange, 60000);
            check("out-of-range stateId -> false",
                    Boolean.FALSE.equals(isMethod.invoke(outOfRange, tag.apply("block", "logs"))),
                    "");
            Object unresolved = stateCtor.newInstance();
            setStateId.invoke(unresolved, -1);
            check("unresolved stateId (-1) -> false",
                    Boolean.FALSE.equals(isMethod.invoke(unresolved, tag.apply("block", "logs"))),
                    "");
        } finally {
            loader.close();
            registry.close();
            source.close();
        }
        System.out.println("[blocktags] " + passed + " passed, " + failed + " failed");
        if (failed == 0) {
            System.out.println("BLOCKTAGS RESULT: PASS (" + passed + " checks)");
        } else {
            System.out.println("BLOCKTAGS RESULT: FAIL (" + failed + " failed, " + passed + " passed)");
            System.exit(1);
        }
    }
}
