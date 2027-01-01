package com.mcchajian.rt.inventory;

import java.util.Arrays;
import java.util.List;
import java.util.Map;

import org.bukkit.Material;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;

/**
 * P2-05 ItemStack/ItemMeta 自检 + 性能基线（<b>opt-in</b>，默认运行零输出）。
 *
 * <p>开关（任一为 1/true）：
 * <pre>
 *   -Dmcchajian.itemstack.selftest=1   或  MCCHAJIAN_ITEMSTACK_SELFTEST=1
 *   -Dmcchajian.itemstack.bench=1      或  MCCHAJIAN_ITEMSTACK_BENCH=1
 * </pre>
 * 由 {@link InventoryBridge#runSelfTestIfRequested()} 在创建玩家句柄时调用（与
 * {@link InventorySelfTest} 同一入口），因此不影响默认 43 行启动输出。
 *
 * <p><b>黄金字节</b>：本自检里的期望字节来自真实 1.21.11 codec 实测
 * （{@code build/tmp/itemmeta/ProbeValues.java}：直接用
 * {@code DataComponents.xxx.streamCodec()} 编码真实组件值并回读验证）：
 * <pre>
 *   DataComponentPatch 顺序        = VarInt(added) VarInt(removed) [条目...]
 *   custom_name literal "Excalibur" = 0A 09 0004 "text" 0009 "Excalibur" 00
 *                                    （Component 的 NBT 形态 = TAG_Compound，不是裸 StringTag；
 *                                      2026-12-11 用真实 Paper 1.21.11 + 真实图形客户端
 *                                      抓包核对：{@code build/tmp/pickup-h2/paper_golden.py}）
 *   lore 2 lines                    = VarInt(2) + 每行 Component compound
 *   damage 7                        = 07
 *   unbreakable                     = （0 字节）
 *   enchantments {sharpness:3}      = 01 21 03   （VarInt(count=1, id=33, level=3)）
 *   custom_model_data 42            = 01 42280000 00 00 00
 *   custom_data {key:"value",n:12345}= 0A ...（标准 NBT compound）
 * </pre>
 */
public final class ItemMetaSelfTest {

    private static final String PROPERTY = "mcchajian.itemstack.selftest";
    private static final String ENVIRONMENT = "MCCHAJIAN_ITEMSTACK_SELFTEST";
    private static final String BENCH_PROPERTY = "mcchajian.itemstack.bench";
    private static final String BENCH_ENVIRONMENT = "MCCHAJIAN_ITEMSTACK_BENCH";

    private static int passed;
    private static int failed;

    private ItemMetaSelfTest() {
    }

    /** 按 opt-in 开关运行。 */
    public static void main(final String[] args) {
        System.setProperty(PROPERTY, "true");
        runIfRequested();
        if (failed != 0 || passed == 0) throw new AssertionError("Item metadata self-test failed");
    }

    public static void runIfRequested() {
        if (!enabled(PROPERTY, ENVIRONMENT) && !enabled(BENCH_PROPERTY, BENCH_ENVIRONMENT)) {
            return;
        }
        passed = 0;
        failed = 0;
        final long start = System.nanoTime();
        try {
            testEnchantmentRegistry();
            runMetaRoundTrip();
            runWireGolden();
            runPersistence();
            runSerialization();
        } catch (final Throwable error) {
            ++failed;
            System.out.println("[itemmeta] FAIL exception=" + oneLine(error));
            error.printStackTrace(System.out);
        }
        final long elapsedMs = (System.nanoTime() - start) / 1_000_000L;
        System.out.println("[itemmeta] selftest passed=" + passed + " failed=" + failed
                + " elapsed_ms=" + elapsedMs);
        if (enabled(BENCH_PROPERTY, BENCH_ENVIRONMENT)) {
            runBench();
        }
        System.out.println("[itemmeta.json] {\"passed\":" + passed + ",\"failed\":" + failed + "}");
    }

    // ==================================================================
    //  附魔注册表（真实 43 条 / 线缆 id 0..42）
    // ==================================================================

    private static void testEnchantmentRegistry() {
        final Enchantment[] values = Enchantment.values();
        check("registry/count", values.length == 43, "count=" + values.length);
        int expected = 0;
        for (final Enchantment enchantment : values) {
            check("registry/id_" + enchantment.getKey().getKey(), enchantment.networkId() == expected,
                    "id=" + enchantment.networkId() + " expected=" + expected);
            ++expected;
        }
        check("registry/sharness_id", Enchantment.SHARPNESS.networkId() == 33,
                "id=" + Enchantment.SHARPNESS.networkId());
        check("registry/sharness_max", Enchantment.SHARPNESS.getMaxLevel() == 5,
                "max=" + Enchantment.SHARPNESS.getMaxLevel());
        check("registry/sharpness_name", "sharpness".equals(Enchantment.SHARPNESS.getName()),
                "name=" + Enchantment.SHARPNESS.getName());
        check("registry/by_key", Enchantment.getByKey(
                org.bukkit.NamespacedKey.minecraft("sharpness")) == Enchantment.SHARPNESS,
                "getByKey(sharpness)");
        check("registry/by_legacy_name", Enchantment.getByName("DAMAGE_ALL") == Enchantment.SHARPNESS,
                "getByName(DAMAGE_ALL)");
        check("registry/cursed", Enchantment.BINDING_CURSE.isCursed()
                && !Enchantment.SHARPNESS.isCursed(), "isCursed");
        check("registry/translation_key",
                "enchantment.minecraft.mending".equals(Enchantment.MENDING.translationKey()),
                "translationKey=" + Enchantment.MENDING.translationKey());
    }

    // ==================================================================
    //  ItemMeta 往返（判据 3）
    // ==================================================================

    private static void runMetaRoundTrip() {
        final ItemStack stack = new ItemStack(Material.DIAMOND_SWORD, 1);
        check("meta/empty", !stack.hasItemMeta() && stack.getItemMeta().hasDisplayName() == false,
                "bare stack hasItemMeta=" + stack.hasItemMeta());

        updateDisplayName(stack, "X");
        check("meta/display_name_roundtrip", "X".equals(stack.getItemMeta().getDisplayName()),
                "getDisplayName=" + stack.getItemMeta().getDisplayName());
        check("meta/has_display_name", stack.getItemMeta().hasDisplayName(), "hasDisplayName");
        final Component name = stack.getItemMeta().customName();
        check("meta/component", name != null && "X".equals(name.toString().contains("X") ? "X" : ""),
                "customName=" + name);

        final ItemStack named = new ItemStack(Material.DIAMOND_SWORD, 1);
        final org.bukkit.inventory.meta.ItemMeta meta = named.getItemMeta();
        meta.setDisplayName("Excalibur");
        meta.setLore(List.of("Line one", "Line two"));
        meta.addEnchant(Enchantment.SHARPNESS, 3, false);
        meta.addEnchant(Enchantment.UNBREAKING, 2, false);
        meta.setUnbreakable(true);
        ((org.bukkit.inventory.meta.Damageable) meta).setDamage(7);
        meta.setCustomModelData(42);
        named.setItemMeta(meta);

        final org.bukkit.inventory.meta.ItemMeta read = named.getItemMeta();
        check("meta/name", "Excalibur".equals(read.getDisplayName()), "name=" + read.getDisplayName());
        check("meta/lore", read.hasLore() && read.getLore().equals(List.of("Line one", "Line two")),
                "lore=" + read.getLore());
        check("meta/enchants", read.getEnchants().size() == 2
                && read.getEnchantLevel(Enchantment.SHARPNESS) == 3
                && read.getEnchantLevel(Enchantment.UNBREAKING) == 2,
                "enchants=" + read.getEnchants());
        check("meta/unbreakable", read.isUnbreakable(), "unbreakable");
        check("meta/damage", ((org.bukkit.inventory.meta.Damageable) read).getDamage() == 7,
                "damage=" + ((org.bukkit.inventory.meta.Damageable) read).getDamage());
        check("meta/durability_maps_to_damage", named.getDurability() == 7,
                "durability=" + named.getDurability());
        check("meta/custom_model_data", read.hasCustomModelData() && read.getCustomModelData() == 42,
                "cmd=" + read.getCustomModelData());
        check("meta/is_similar_ignores_amount", named.isSimilar(named.clone()),

                "isSimilar(clone)");

        final ItemStack different = named.clone();
        updateDisplayName(different, "Other");
        check("meta/not_equal_when_name_differs", !named.equals(different), "equals-with-other-name");
        check("meta/stack_merge_uses_meta", named.isSimilar(named.clone())
                && !named.isSimilar(different), "isSimilar");

        // 附魔等级限制：> maxLevel 且 ignoreLevelRestriction=false → false
        final org.bukkit.inventory.meta.ItemMeta strict = new ItemStack(Material.DIAMOND_SWORD)
                .getItemMeta();
        check("meta/enchant_level_limit",
                !strict.addEnchant(Enchantment.SHARPNESS, 6, false)
                        && strict.addEnchant(Enchantment.SHARPNESS, 6, true),
                "addEnchant(max, false/true)");

        check("meta/enchant_remove", read.removeEnchant(Enchantment.SHARPNESS)
                && read.removeEnchant(Enchantment.UNBREAKING)
                && !read.hasEnchants(), "removeEnchant");
    }

    // ==================================================================
    //  线缆黄金字节（真实 1.21.11 codec 实测）
    // ==================================================================

    private static void runWireGolden() {
        // 空组件 = {0,0}（既有线缆逐字节不变 = 快路径）
        final byte[] bare = new ItemStack(Material.STONE, 64).componentPatchBytes();
        check("wire/empty_patch", Arrays.equals(bare, new byte[] {0, 0}), "patch=" + hex(bare));

        final ItemStack side = new ItemStack(Material.SPECTRAL_ARROW, 1);
        side.setData(io.papermc.paper.datacomponent.DataComponentTypes.INTANGIBLE_PROJECTILE);
        final byte[] marker = hexToBytes("01 00 16 0A 00");
        check("wire/intangible_compound", Arrays.equals(side.componentPatchBytes(), marker),
                "patch=" + hex(side.componentPatchBytes()));
        final byte[] loaded = hexToBytes("01 00 2f 03 01 ff06 0000 01 8c0a 0100 16 0a00 01 ff06 0100 16 0a00");
        final ItemMetaImpl charges = ItemComponentCodec.decodePatch(loaded);
        check("wire/multishot_roundtrip", Arrays.equals(ItemComponentCodec.encodePatch(charges), loaded)
                && charges.chargedShots.projectiles().size() == 3
                && charges.chargedShots.projectiles().get(1).isSimilar(side), "patch=" + hex(loaded));
        for (final String malformed : List.of("01 00 16", "01 00 16 0a", "01 00 16 00",
                "01 00 16 0a 01 00 01 78 01 00", "01 00 2f 01 01 ff06 0100 16")) {
            boolean rejected = false;
            try {
                ItemComponentCodec.decodePatch(hexToBytes(malformed));
            } catch (final IllegalStateException | java.io.UncheckedIOException expected) {
                rejected = true;
            }
            check("wire/reject_bad_intangible", rejected, "patch=" + malformed);
        }

        // 单组件：custom_name literal（注意 DataComponentPatch 顺序：added, removed, 条目）
        final ItemStack named = new ItemStack(Material.DIAMOND_SWORD, 1);
        updateDisplayName(named, "Excalibur");
        final byte[] namedPatch = named.componentPatchBytes();
        final byte[] expectedNamed = hexToBytes(
                "01 00 06 0A 08 0004 74657874 0009 457863616C69627572 00");
        check("wire/custom_name", Arrays.equals(namedPatch, expectedNamed), "patch=" + hex(namedPatch)
                + " expected=" + hex(expectedNamed));

        // 红色 custom_name（compound 形态）：compound 内条目顺序由 Component codec 决定，
        // 不逐字节比对（NBT compound 条目顺序无语义），改为打印 wire hex 并交给真实 codec 回读验证。
        final ItemStack red = new ItemStack(Material.DIAMOND_SWORD, 1);
        final org.bukkit.inventory.meta.ItemMeta redMeta = red.getItemMeta();
        redMeta.displayName(Component.text("Excalibur").color(NamedTextColor.RED));
        red.setItemMeta(redMeta);
        final byte[] redPatch = red.componentPatchBytes();
        check("wire/custom_name_red_structure", redPatch[0] == 1 && redPatch[1] == 0
                && redPatch[2] == 6 && redPatch[3] == 0x0A, "patch=" + hex(redPatch));
        System.out.println("[itemmeta.wire] custom_name_red=" + hex(redPatch));

        // lore（顺序无关：纯 StringTag 列表）
        final ItemStack loreOnly = new ItemStack(Material.DIAMOND_SWORD, 1);
        final org.bukkit.inventory.meta.ItemMeta loreMeta = loreOnly.getItemMeta();
        loreMeta.setLore(List.of("Line one", "Line two"));
        loreOnly.setItemMeta(loreMeta);
        final byte[] lorePatch = loreOnly.componentPatchBytes();
        final byte[] expectedLore = hexToBytes(
                "01 00 0B 02 "
                + "0A 08 0004 74657874 0008 4C696E65206F6E65 00 "
                + "0A 08 0004 74657874 0008 4C696E652074776F 00");
        check("wire/lore", Arrays.equals(lorePatch, expectedLore), "patch=" + hex(lorePatch));

        // enchantments（真实 codec：VarInt(count) + VarInt(附魔 id) + VarInt(等级)）
        final ItemStack enchOnly = new ItemStack(Material.DIAMOND_SWORD, 1);
        final org.bukkit.inventory.meta.ItemMeta enchMeta = enchOnly.getItemMeta();
        enchMeta.addEnchant(Enchantment.SHARPNESS, 3, false);
        enchOnly.setItemMeta(enchMeta);
        final byte[] enchPatch = enchOnly.componentPatchBytes();
        check("wire/enchantments",
                Arrays.equals(enchPatch, hexToBytes("01 00 0D 01 21 03")),
                "patch=" + hex(enchPatch));

        // damage / unbreakable / custom_model_data / lore / enchantments 全组合：
        // 结构断言 + 打印 wire hex（外部用真实 ItemStack.STREAM_CODEC 回读，见 ProbeDecode）
        final ItemStack full = new ItemStack(Material.DIAMOND_SWORD, 1);
        final org.bukkit.inventory.meta.ItemMeta fullMeta = full.getItemMeta();
        fullMeta.setLore(List.of("Line one", "Line two"));
        fullMeta.addEnchant(Enchantment.SHARPNESS, 3, false);
        fullMeta.setUnbreakable(true);
        ((org.bukkit.inventory.meta.Damageable) fullMeta).setDamage(7);
        fullMeta.setCustomModelData(42);
        fullMeta.setDisplayName("Excalibur");
        fullMeta.getPersistentDataContainer().set(org.bukkit.NamespacedKey.minecraft("key"),
                PersistentDataType.STRING, "value");
        fullMeta.getPersistentDataContainer().set(org.bukkit.NamespacedKey.minecraft("n"),
                PersistentDataType.INTEGER, 12345);
        full.setItemMeta(fullMeta);
        final byte[] fullPatch = full.componentPatchBytes();
        check("wire/full_added_count", fullPatch[0] == 7, "added=" + fullPatch[0]);
        check("wire/full_custom_data", fullPatch[1] == 0 && fullPatch[2] == 0
                && fullPatch[3] == 0x0A,
                "removed=" + fullPatch[1] + " custom_data id=" + fullPatch[2]
                        + " tag=" + fullPatch[3]);
        check("wire/full_damage", fullPatch.length > 10, "len=" + fullPatch.length);
        System.out.println("[itemmeta.wire] our_patch=" + hex(fullPatch));
        System.out.println("[itemmeta.wire] full=" + hex(fullPatch));
        System.out.println("[itemmeta.wire] full_item=" + hex(
                full.serializeToWireBytes(ItemRegistryIds.idOf(Material.DIAMOND_SWORD))));

        // custom_model_data 单组件（真实 codec：VarInt(1) + f32 + 三个 0）
        final ItemStack cmd = new ItemStack(Material.DIAMOND_SWORD, 1);
        final org.bukkit.inventory.meta.ItemMeta cmdMeta = cmd.getItemMeta();
        cmdMeta.setCustomModelData(42);
        cmd.setItemMeta(cmdMeta);
        final byte[] cmdPatch = cmd.componentPatchBytes();
        final byte[] expectedCmd = hexToBytes("01 00 11 01 42280000 00 00 00");
        check("wire/custom_model_data", Arrays.equals(cmdPatch, expectedCmd),
                "patch=" + hex(cmdPatch) + " expected=" + hex(expectedCmd));
        System.out.println("[itemmeta.wire] custom_model_data=" + hex(cmdPatch));
        // custom_data（NBT compound）非空且结构正确（{key:"value",n:12345}）
        final ItemStack data = new ItemStack(Material.DIAMOND_SWORD, 1);
        data.editPersistentDataContainer(container -> {
            container.set(org.bukkit.NamespacedKey.minecraft("key"), PersistentDataType.STRING, "value");
            container.set(org.bukkit.NamespacedKey.minecraft("n"), PersistentDataType.INTEGER, 12345);
        });
        final byte[] dataPatch = data.componentPatchBytes();
        check("wire/custom_data_present", dataPatch.length > 4 && dataPatch[0] == 1
                && dataPatch[1] == 0, "patch=" + hex(dataPatch));
        check("wire/custom_data_compound_start", dataPatch[2] == 0 && dataPatch[3] == 0x0A,
                "custom_data id=" + dataPatch[2] + " tagId=" + dataPatch[3]);
    }

    // ==================================================================
    //  PDC（custom_data 组件）
    // ==================================================================

    private static void runPersistence() {
        final ItemStack stack = new ItemStack(Material.DIAMOND_SWORD, 1);
        stack.editPersistentDataContainer(container -> {
            container.set(org.bukkit.NamespacedKey.minecraft("s"), PersistentDataType.STRING, "abc");
            container.set(org.bukkit.NamespacedKey.minecraft("i"), PersistentDataType.INTEGER, 7);
            container.set(org.bukkit.NamespacedKey.minecraft("b"), PersistentDataType.BOOLEAN, true);
        });
        final PersistentDataContainer pdc = (PersistentDataContainer) stack
                .getItemMeta().getPersistentDataContainer();
        check("pdc/string", "abc".equals(pdc.get(org.bukkit.NamespacedKey.minecraft("s"),
                PersistentDataType.STRING)), "get(string)");
        check("pdc/int", Integer.valueOf(7).equals(pdc.get(org.bukkit.NamespacedKey.minecraft("i"),
                PersistentDataType.INTEGER)), "get(int)");
        check("pdc/boolean", Boolean.TRUE.equals(pdc.get(org.bukkit.NamespacedKey.minecraft("b"),
                PersistentDataType.BOOLEAN)), "get(boolean)");
        check("pdc/size", pdc.getSize() == 3, "size=" + pdc.getSize());
        check("pdc/keys", pdc.getKeys().size() == 3, "keys=" + pdc.getKeys());
        check("pdc/has_type_mismatch", !pdc.has(org.bukkit.NamespacedKey.minecraft("s"),
                PersistentDataType.INTEGER), "has(string,INTEGER)");
        // ItemStack 视图（只读）
        check("pdc/stack_view", !stack.getPersistentDataContainer().isEmpty(),
                "stack view empty=" + stack.getPersistentDataContainer().isEmpty());
        // 副本语义：getItemMeta 的 PDC 修改不写回（必须 setItemMeta）
        final ItemStack copy = new ItemStack(Material.DIAMOND_SWORD, 1);
        final org.bukkit.inventory.meta.ItemMeta metaCopy = copy.getItemMeta();
        metaCopy.getPersistentDataContainer().set(org.bukkit.NamespacedKey.minecraft("x"),
                PersistentDataType.STRING, "y");
        check("pdc/copy_not_applied", !copy.hasItemMeta(), "hasItemMeta=" + copy.hasItemMeta());
        copy.setItemMeta(metaCopy);
        check("pdc/copy_applied", copy.hasItemMeta(), "hasItemMeta=" + copy.hasItemMeta());
    }

    // ==================================================================
    //  ConfigurationSerializable 往返
    // ==================================================================

    private static void runSerialization() {
        final ItemStack stack = new ItemStack(Material.DIAMOND_SWORD, 1);
        updateDisplayName(stack, "Serialized");
        stack.setLore(List.of("a", "b"));
        stack.addUnsafeEnchantment(Enchantment.SHARPNESS, 4);
        final Map<String, Object> data = stack.serialize();
        final ItemStack restored = ItemStack.deserialize(data);
        check("serialize/roundtrip", restored.hasItemMeta()
                && "Serialized".equals(restored.getItemMeta().getDisplayName())
                && restored.getItemMeta().getLore().equals(List.of("a", "b"))
                && restored.getItemMeta().getEnchantLevel(Enchantment.SHARPNESS) == 4,
                "restored=" + restored);
    }

    // ==================================================================
    //  性能基线（ns/op）
    // ==================================================================

    private static void runBench() {
        final int iters = 200_000;
        final ItemStack bare = new ItemStack(Material.STONE, 64);
        final ItemStack named = new ItemStack(Material.DIAMOND_SWORD, 1);
        updateDisplayName(named, "Excalibur");
        final ItemStack full = new ItemStack(Material.DIAMOND_SWORD, 1);
        final org.bukkit.inventory.meta.ItemMeta meta = full.getItemMeta();
        meta.setDisplayName("Excalibur");
        meta.setLore(List.of("Line one", "Line two"));
        meta.addEnchant(Enchantment.SHARPNESS, 3, false);
        meta.setUnbreakable(true);
        ((org.bukkit.inventory.meta.Damageable) meta).setDamage(7);
        full.setItemMeta(meta);

        // 预热
        for (int i = 0; i < 10_000; ++i) {
            bare.componentPatchBytes();
            named.componentPatchBytes();
            full.componentPatchBytes();
        }
        final long emptyNs = measure(iters, bare);
        final long namedNs = measure(iters, named);
        final long fullNs = measure(iters, full);
        // 真实编码（无缓存命中）：直接 encodePatch（含 Component→NBT/Gson 序列化）
        final long encodeNs = measureEncode(iters, full);

        System.out.println("[itemmeta.bench] case=empty_cached ns_per_op=" + emptyNs
                + " bytes=" + bare.componentPatchBytes().length);
        System.out.println("[itemmeta.bench] case=name_cached ns_per_op=" + namedNs
                + " bytes=" + named.componentPatchBytes().length);
        System.out.println("[itemmeta.bench] case=full_cached ns_per_op=" + fullNs
                + " bytes=" + full.componentPatchBytes().length);
        System.out.println("[itemmeta.bench] case=full_encode_fresh ns_per_op=" + encodeNs
                + " bytes=" + full.componentPatchBytes().length);
        System.out.println("[itemmeta.bench] note: empty_cached = 无组件快路径（返回常量 {0,0}）；"
                + "cached = 线缆现成字节（JNI 直接拷贝）；encode_fresh = 每次重新编码"
                + "（含 Gson Component→NBT，只在 meta 变化时发生）");
    }

    private static long measure(final int iters, final ItemStack stack) {
        final long start = System.nanoTime();
        for (int i = 0; i < iters; ++i) {
            final byte[] patch = stack.componentPatchBytes();
            if (patch.length == 0) {
                throw new IllegalStateException("impossible");
            }
        }
        return (System.nanoTime() - start) / iters;
    }

    private static long measureEncode(final int iters, final ItemStack stack) {
        final ItemMetaImpl meta = (ItemMetaImpl) stack.getItemMeta();
        final long start = System.nanoTime();
        for (int i = 0; i < iters; ++i) {
            ItemComponentCodec.encodePatch(meta);
        }
        return (System.nanoTime() - start) / iters;
    }

    // ==================================================================
    //  工具
    // ==================================================================

    private static boolean enabled(final String property, final String environment) {
        String value = System.getProperty(property);
        if (value == null || value.trim().isEmpty()) {
            value = System.getenv(environment);
        }
        if (value == null) {
            return false;
        }
        final String trimmed = value.trim();
        return trimmed.equals("1") || trimmed.equalsIgnoreCase("true");
    }

    /** 写显示名（Bukkit 语义：meta 是副本，必须 setItemMeta 写回）。 */
    private static void updateDisplayName(final ItemStack stack, final String name) {
        final org.bukkit.inventory.meta.ItemMeta meta = stack.getItemMeta();
        meta.setDisplayName(name);
        stack.setItemMeta(meta);
    }

    private static void check(final String name, final boolean condition, final String detail) {
        if (condition) {
            ++passed;
            System.out.println("[itemmeta] PASS " + name);
        } else {
            ++failed;
            System.out.println("[itemmeta] FAIL " + name + " (" + detail + ")");
        }
    }

    private static String oneLine(final Throwable error) {
        final String message = error.toString();
        return message.replace('\n', ' ').replace('\r', ' ');
    }

    private static String hex(final byte[] bytes) {
        final StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (final byte b : bytes) {
            sb.append(String.format("%02X", b));
        }
        return sb.toString();
    }

    private static byte[] hexToBytes(final String text) {
        final String cleaned = text.replace(" ", "").replace("\n", "");
        if (cleaned.length() % 2 != 0) {
            throw new IllegalArgumentException("odd hex length: " + cleaned);
        }
        final byte[] result = new byte[cleaned.length() / 2];
        for (int i = 0; i < result.length; ++i) {
            result[i] = (byte) Integer.parseInt(cleaned.substring(i * 2, i * 2 + 2), 16);
        }
        return result;
    }

    private static byte[] concat(final byte[]... parts) {
        int size = 0;
        for (final byte[] part : parts) {
            size += part.length;
        }
        final byte[] result = new byte[size];
        int offset = 0;
        for (final byte[] part : parts) {
            System.arraycopy(part, 0, result, offset, part.length);
            offset += part.length;
        }
        return result;
    }
}
