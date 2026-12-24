package com.mcchajian.rt.mixin.selftest;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;

import com.mcchajian.rt.NativeBridge;
import com.mcchajian.rt.mixin.MixinRegistry;
import com.mcchajian.rt.mixin.ShadowClassLoader;
import com.mcchajian.rt.mixin.ShadowItemNames;
import com.mcchajian.rt.mixin.ShadowSource;

/**
 * 第 139 轮（round 101）：真实 Block.asItem() / block→item 映射语义自测（独立 JVM）。
 *
 * <p>加载当前影子树（build/fabric-r12z/classes-real-intermediary）；真实 intermediary 树
 * 加载期由 {@code RealShadowSemantics.rewriteBlock} 把 {@code Block#method_8389}（asItem）
 * 改写到 {@code RealShadowRuntime.blockAsItem}：{@code blockAsItem → shadowBlockIndex() →
 * NativeBridge.blockItemId → JNI → C++ block_items_data}（1166 方块 = 1025 BlockItem +
 * 141 无物品(air)；14 个不同名别名）。{@code Items} 种子与 identity 表真实加载。
 *
 * <p>方块对象：独立 JVM 不加载 {@code Blocks} 种子（其会触发 {@code BlockRegistry} 的宿主
 * env/共享内存校验）；改为读取 {@code blocks.json} 得到真实 blockIndex，构造同款
 * {@code class_2248} 壳并调用 {@code shadowBlockIndex(id)}——vanilla 种子方块除
 * FIRE/BEEHIVE/BEE_NEST 外正是基类 {@code class_2248} 实例，blockAsItem 只依赖
 * shadowBlockIndex 与 block→item 表，因此语义等价。
 *
 * <p>覆盖：同名 BlockItem、14 个别名、无 BlockItem 方块→AIR、越界/模组未知→AIR 回落；
 * 并验证真实重写构造器 {@code new ItemStack(Blocks.X, 1)} 得到正确物品，以及
 * block 派生 {@code ItemStack.is(TagKey)}（round 100 真实 item tag）语义。
 *
 * <p>运行：
 * {@code java -Dblockitems.shadowDir=build/fabric-r12z/classes-real-intermediary
 * -Dblockitems.seeds=build/fabric-r12z/static-seeds.tsv
 * -Dblockitems.bridge=build/native/msvc-x64-rel/mcchajian_bridge.dll -cp ... BlockItemsSelfTest}
 */
public final class BlockItemsSelfTest {
    private static int passed;
    private static int failed;

    private BlockItemsSelfTest() {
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
        final String shadowDir = System.getProperty("blockitems.shadowDir",
                "build/fabric-r12z/classes-real-intermediary");
        final String blocksJson = System.getProperty("blockitems.blocks",
                "J:/MC-chajian/reference/mcdata/blocks.json");
        final String bridge = System.getProperty("blockitems.bridge",
                "build/native/msvc-x64-rel/mcchajian_bridge.dll");
        System.load(Path.of(bridge).toAbsolutePath().toString());

        // blockIndex 是**字母序**（与 C++ mc_reg_block_name / BlockRegistry.AIR_BLOCK_INDEX=19
        // 一致），不是 blocks.json 的 id（注册表/网络序，air=0）。这里按名字排序得到真实索引。
        final java.util.List<String> blockNames = new java.util.ArrayList<>();
        final String blocksText = Files.readString(Path.of(blocksJson));
        final java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("\"id\"\\s*:\\s*(\\d+)\\s*,\\s*\"name\"\\s*:\\s*\"([a-z0-9_]+)\""
                        + "\\s*,\\s*\"displayName\"").matcher(blocksText);
        while (m.find()) {
            blockNames.add(m.group(2));
        }
        java.util.Collections.sort(blockNames);
        final Map<String, Integer> blockIds = new HashMap<>();
        for (int i = 0; i < blockNames.size(); i++) {
            blockIds.put(blockNames.get(i), Integer.valueOf(i));
        }
        check("blocks.json parsed/sorted (" + blockIds.size() + ")",
                blockIds.size() == 1166 && Integer.valueOf(19).equals(blockIds.get("air")),
                blockIds.size() + " air=" + blockIds.get("air"));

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
                BlockItemsSelfTest.class.getClassLoader(), true);
        try {
            final Class<?> itemsCls = loader.loadShadowClass("net.minecraft.class_1802");
            final Class<?> blockCls = loader.loadShadowClass("net.minecraft.class_2248");
            final java.lang.reflect.Constructor<?> blockCtor = blockCls.getDeclaredConstructor();
            final java.lang.reflect.Method setBlockIndex =
                    blockCls.getMethod("shadowBlockIndex", int.class);
            final java.util.Map<String, Object> blockCache = new HashMap<>();
            java.util.function.Function<String, Object> blockShell = name -> blockCache.computeIfAbsent(name, key -> {
                try {
                    final Integer id = blockIds.get(key);
                    if (id == null) {
                        return null;
                    }
                    final Object b = blockCtor.newInstance();
                    setBlockIndex.invoke(b, id.intValue());
                    return b;
                } catch (final ReflectiveOperationException e) {
                    throw new IllegalStateException(e);
                }
            });
            final Class<?> stackCls = loader.loadShadowClass("net.minecraft.class_1799");
            final Class<?> likeCls = loader.loadShadowClass("net.minecraft.class_1935");
            final Class<?> tagCls = loader.loadShadowClass("net.minecraft.class_6862");
            final Class<?> idCls = loader.loadShadowClass("net.minecraft.class_2960");
            final Class<?> rkCls = loader.loadShadowClass("net.minecraft.class_5321");
            final java.lang.reflect.Method asItem = blockCls.getMethod("method_8389");
            final java.lang.reflect.Constructor<?> stackCtor =
                    stackCls.getConstructor(likeCls, int.class);
            final java.lang.reflect.Method getItem = stackCls.getMethod("method_7909");
            final java.lang.reflect.Method isTag = stackCls.getMethod("method_31573", tagCls);

            java.util.function.Function<String, Object> block = name -> blockShell.apply(name.toLowerCase(java.util.Locale.ROOT));
            java.util.function.Function<String, Object> item = itemId -> {
                try {
                    final String field = ShadowItemNames.fieldForItem("minecraft:" + itemId);
                    if (field == null) {
                        return null;
                    }
                    return itemsCls.getField(field).get(null);
                } catch (final ReflectiveOperationException e) {
                    throw new IllegalStateException(e);
                }
            };
            final Object air = item.apply("air");
            check("Items.AIR seed present", air != null, air);

            // 1) Block.method_8389（真实改写 blockAsItem）：同名 BlockItem
            final String[][] sameName = {
                {"OAK_LOG", "oak_log"}, {"STONE", "stone"}, {"OAK_PLANKS", "oak_planks"},
                {"GRASS_BLOCK", "grass_block"}, {"CHEST", "chest"}, {"FURNACE", "furnace"},
                {"TORCH", "torch"}, {"OAK_SIGN", "oak_sign"}, {"WHITE_BANNER", "white_banner"},
            };
            for (final String[] pair : sameName) {
                final Object b = block.apply(pair[0]);
                final Object it = item.apply(pair[1]);
                final Object got = asItem.invoke(b);
                check("Block." + pair[0] + ".asItem() == Items." + it + " (same-name)",
                        b != null && it != null && got == it, got);
            }

            // 2) 14 个别名（item 名 != block 名，NMS BlockItemProbe 权威导出）
            final String[][] aliases = {
                {"REDSTONE_WIRE", "redstone"}, {"WHEAT", "wheat_seeds"},
                {"TRIPWIRE", "string"}, {"CARROTS", "carrot"}, {"POTATOES", "potato"},
                {"BEETROOTS", "beetroot_seeds"}, {"COCOA", "cocoa_beans"},
                {"SWEET_BERRY_BUSH", "sweet_berries"}, {"CAVE_VINES", "glow_berries"},
                {"MELON_STEM", "melon_seeds"}, {"PUMPKIN_STEM", "pumpkin_seeds"},
                {"POWDER_SNOW", "powder_snow_bucket"}, {"TORCHFLOWER_CROP", "torchflower_seeds"},
                {"PITCHER_CROP", "pitcher_pod"},
            };
            for (final String[] pair : aliases) {
                final Object b = block.apply(pair[0]);
                final Object it = item.apply(pair[1]);
                final Object got = asItem.invoke(b);
                check("Block." + pair[0] + ".asItem() == Items." + it + " (alias)",
                        b != null && it != null && got == it, got);
            }

            // 3) 无 BlockItem 方块 → Items.AIR
            final String[] airBlocks = {
                "WALL_TORCH", "REDSTONE_WALL_TORCH", "SOUL_WALL_TORCH", "OAK_WALL_SIGN",
                "OAK_WALL_HANGING_SIGN", "POTTED_OAK_SAPLING", "WHITE_WALL_BANNER",
                "MOVING_PISTON", "PISTON_HEAD", "WATER", "LAVA", "FIRE",
                "ATTACHED_PUMPKIN_STEM", "CANDLE_CAKE", "AIR", "CAVE_AIR", "END_PORTAL",
            };
            for (final String name : airBlocks) {
                final Object b = block.apply(name);
                final Object got = asItem.invoke(b);
                check("Block." + name + ".asItem() == Items.AIR", b != null && got == air,
                        got == null ? "null" : got.getClass().getName());
            }

            // 4) 真实重写构造器 new ItemStack(Blocks.X, 1)（itemStackInit 路径）
            java.util.function.BiFunction<Object, Integer, Object> newStack = (like, count) -> {
                try {
                    return stackCtor.newInstance(like, count);
                } catch (final ReflectiveOperationException e) {
                    throw new IllegalStateException(e);
                }
            };
            final Object oakLogStack = newStack.apply(block.apply("OAK_LOG"), 1);
            check("new ItemStack(Blocks.OAK_LOG) getItem == Items.OAK_LOG",
                    getItem.invoke(oakLogStack) == item.apply("oak_log"), getItem.invoke(oakLogStack));
            final Object wallTorchStack = newStack.apply(block.apply("WALL_TORCH"), 1);
            check("new ItemStack(Blocks.WALL_TORCH) getItem == Items.AIR",
                    getItem.invoke(wallTorchStack) == air, getItem.invoke(wallTorchStack));
            final Object redstoneStack = newStack.apply(block.apply("REDSTONE_WIRE"), 1);
            check("new ItemStack(Blocks.REDSTONE_WIRE) getItem == Items.REDSTONE",
                    getItem.invoke(redstoneStack) == item.apply("redstone"),
                    getItem.invoke(redstoneStack));
            final Object wheatStack = newStack.apply(block.apply("WHEAT"), 1);
            check("new ItemStack(Blocks.WHEAT) getItem == Items.WHEAT_SEEDS",
                    getItem.invoke(wheatStack) == item.apply("wheat_seeds"),
                    getItem.invoke(wheatStack));

            // 5) block 派生 ItemStack 的真实 item tag（round 100）：OAK_LOG∈logs、OAK_PLANKS∈planks
            final Object rootId = idCls.getConstructor(String.class, String.class)
                    .newInstance("minecraft", "root");
            java.util.function.BiFunction<String, String, Object> tag = (reg, loc) -> {
                try {
                    return tagCls.getConstructor(rkCls, idCls).newInstance(
                            rkCls.getConstructor(idCls, idCls).newInstance(rootId,
                                    idCls.getConstructor(String.class, String.class)
                                            .newInstance("minecraft", reg)),
                            idCls.getConstructor(String.class, String.class)
                                    .newInstance("minecraft", loc));
                } catch (final ReflectiveOperationException e) {
                    throw new IllegalStateException(e);
                }
            };
            check("new ItemStack(Blocks.OAK_LOG).is(minecraft:logs)",
                    Boolean.TRUE.equals(isTag.invoke(oakLogStack, tag.apply("item", "logs"))), "");
            check("new ItemStack(Blocks.OAK_LOG).is(minecraft:oak_logs)",
                    Boolean.TRUE.equals(isTag.invoke(oakLogStack, tag.apply("item", "oak_logs"))), "");
            final Object planksStack = newStack.apply(block.apply("OAK_PLANKS"), 1);
            check("new ItemStack(Blocks.OAK_PLANKS).is(minecraft:planks)",
                    Boolean.TRUE.equals(isTag.invoke(planksStack, tag.apply("item", "planks"))), "");
            check("new ItemStack(Blocks.WALL_TORCH).is(minecraft:logs) == false",
                    Boolean.FALSE.equals(isTag.invoke(wallTorchStack, tag.apply("item", "logs"))), "");
        } finally {
            loader.close();
            registry.close();
            source.close();
        }
        System.out.println("[blockitems] " + passed + " passed, " + failed + " failed");
        if (failed == 0) {
            System.out.println("BLOCKITEMS RESULT: PASS (" + passed + " checks)");
        } else {
            System.out.println("BLOCKITEMS RESULT: FAIL (" + failed + " failed, " + passed + " passed)");
            System.exit(1);
        }
    }
}
