package com.mcchajian.rt.inventory;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import org.bukkit.Material;
import org.bukkit.inventory.ItemStack;

/**
 * 新玩家默认起始物品（可配置）。
 *
 * <p>首次生存登录默认空背包。显式配置的物品清单优先，已有玩家的存档在注册后恢复。
 * 其他模式和测试用的合成玩家保留原预设，热键栏第 1 格为 64 块石头，第 2 格为铁镐。
 *
 * <p><b>配置</b>（优先级：系统属性 &gt; 环境变量）：
 * <pre>
 *   -Dmcchajian.inventory.default=&lt;value&gt;      或
 *   MCCHAJIAN_INVENTORY_DEFAULT=&lt;value&gt;
 *
 *   &lt;value&gt;:
 *     default            默认预设（STONE x64 @0 + IRON_PICKAXE x1 @1）
 *     empty | none | off 空手（用于验证"空手放块被明确拒绝"）
 *     slot=MATERIAL:amount[;slot=MATERIAL:amount...]
 *                        显式槽位清单（slot 0..40；分隔符 ; 或 ,）
 *                        例：0=STONE:32;1=IRON_PICKAXE:1;39=IRON_HELMET:1;40=SHIELD:1
 *     slot=MATERIAL:amount|name=...|item_name=...|lore=a~b~c|ench=SHARPNESS:5+UNBREAKING:3
 *                        |damage=7|unbreakable=1|custom_model_data=42|max_stack=1
 *                        （P2-05：ItemMeta 真实组件；分隔符 |、lore 行用 ~、
 *                         附魔列表用 +。用于真机验证"带名字/附魔/Lore 的物品"。）
 * </pre>
 *
 * <p>槽位语义见 {@link InventoryLayout}。解析失败的条目<b>不被静默忽略</b>：
 * 写到 {@code System.err} 并计数，{@link #describe()} 会显示实际授予内容。
 *
 * <p>默认运行（无网络、无玩家查询）不会调用本类的 {@link #apply(PlayerInventoryImpl)}，
 * 因此不产生任何输出；只有创建玩家句柄时才应用（Bootstrap 启动时创建合成玩家）。
 */
public final class InventoryDefaults {

    private InventoryDefaults() {
    }

    /** 系统属性名（优先）。 */
    public static final String PROPERTY = "mcchajian.inventory.default";
    /** 环境变量名（宿主透传；属性未设置时生效）。 */
    public static final String ENVIRONMENT = "MCCHAJIAN_INVENTORY_DEFAULT";

    /** 预设名：默认给一套可玩的最小物品。 */
    public static final String PRESET_DEFAULT = "default";
    /** 预设名：空手。 */
    public static final String PRESET_EMPTY = "empty";

    /** 默认预设的槽位（布局见 InventoryLayout）。 */
    private static final int[] DEFAULT_SLOTS = {0, 1};
    /** 默认预设的材料名。 */
    private static final String[] DEFAULT_MATERIALS = {"STONE", "IRON_PICKAXE"};
    /** 默认预设的数量。 */
    private static final int[] DEFAULT_AMOUNTS = {64, 1};

    /** 最近一次 {@link #apply(PlayerInventoryImpl)} 的错误数（诊断用）。 */
    private static volatile int lastApplyErrors;
    /** 最近一次 {@link #apply(PlayerInventoryImpl)} 实际授予的物品数。 */
    private static volatile int lastApplyGranted;
    /** 最近一次 {@link #apply(PlayerInventoryImpl)} 用的配置文本（诊断用）。 */
    private static volatile String lastApplySpec = "";

    /** 当前配置原文（系统属性优先于环境变量；都没有返回 {@code ""}）。 */
    public static String configuredValue() {
        String value = System.getProperty(PROPERTY);
        if (value == null || value.trim().isEmpty()) {
            value = System.getenv(ENVIRONMENT);
        }
        return (value == null) ? "" : value.trim();
    }

    /**
     * 清空背包并授予默认物品。
     *
     * @param inventory 目标背包（非 null）
     */
    public static void apply(final PlayerInventoryImpl inventory) {
        apply(inventory, false);
    }

    /** An explicit "default" still requests the legacy kit in every game mode. */
    public static void apply(final PlayerInventoryImpl inventory, final boolean survivalStart) {
        if (inventory == null) {
            throw new IllegalArgumentException("inventory == null");
        }
        final String spec = configuredValue();
        lastApplySpec = spec;
        lastApplyErrors = 0;
        inventory.clear();

        if ((survivalStart && spec.isEmpty()) || spec.equalsIgnoreCase(PRESET_EMPTY) || spec.equalsIgnoreCase("none")
                || spec.equalsIgnoreCase("off")) {
            lastApplyGranted = 0;
            return;
        }
        if (spec.isEmpty() || spec.equalsIgnoreCase(PRESET_DEFAULT)) {
            int granted = 0;
            for (int i = 0; i < DEFAULT_SLOTS.length; i++) {
                granted += grant(inventory, DEFAULT_SLOTS[i], DEFAULT_MATERIALS[i],
                        DEFAULT_AMOUNTS[i]);
            }
            lastApplyGranted = granted;
            return;
        }
        lastApplyGranted = applyExplicit(inventory, spec);
    }

    /**
     * 解析 {@code slot=MATERIAL:amount;...} 并授予。
     *
     * @return 实际授予的物品数
     */
    private static int applyExplicit(final PlayerInventoryImpl inventory, final String spec) {
        int granted = 0;
        final String[] parts = spec.split("[;,]");
        for (final String rawPart : parts) {
            final String part = rawPart.trim();
            if (part.isEmpty()) {
                continue;
            }
            final int equals = part.indexOf('=');
            final int colon = part.indexOf(':');
            if (equals <= 0 || colon <= equals) {
                reportError("默认物品条目格式非法（期望 slot=MATERIAL:amount）: " + part);
                continue;
            }
            final String slotText = part.substring(0, equals).trim();
            final String materialText = part.substring(equals + 1, colon).trim();
            final int pipe = part.indexOf('|', colon);
            final String amountText = (pipe < 0 ? part.substring(colon + 1)
                    : part.substring(colon + 1, pipe)).trim();
            final Map<String, String> options = (pipe < 0) ? null : parseOptions(part.substring(pipe + 1));
            final int slot;
            final int amount;
            try {
                slot = Integer.parseInt(slotText);
                amount = Integer.parseInt(amountText);
            } catch (NumberFormatException notNumber) {
                reportError("默认物品条目数字非法: " + part);
                continue;
            }
            if (slot < 0 || slot >= InventoryLayout.SIZE) {
                reportError("默认物品槽位越界（0.." + (InventoryLayout.SIZE - 1) + "）: " + part);
                continue;
            }
            if (amount <= 0) {
                reportError("默认物品数量必须 > 0: " + part);
                continue;
            }
            granted += grant(inventory, slot, materialText, amount, options);
        }
        return granted;
    }

    /** 在指定槽放置一件物品；材料非法时明确报错并跳过（不伪造物品）。 */
    private static int grant(final PlayerInventoryImpl inventory, final int slot,
                             final String materialName, final int amount) {
        return grant(inventory, slot, materialName, amount, null);
    }

    /** 在指定槽放置一件物品（可带 ItemMeta 组件选项）。 */
    private static int grant(final PlayerInventoryImpl inventory, final int slot,
                             final String materialName, final int amount,
                             final Map<String, String> options) {
        final Material material;
        try {
            material = Material.valueOf(materialName.toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException notMaterial) {
            reportError("默认物品材料不存在: " + materialName);
            return 0;
        }
        if (material == Material.AIR) {
            reportError("默认物品不能是 AIR（槽 " + slot + "）");
            return 0;
        }
        final ItemStack stack = new ItemStack(material, amount);
        if (options != null && !options.isEmpty()) {
            applyMetaOptions(stack, options);
        }
        synchronized (inventory) {
            inventory.setInternalItem(slot, stack);
        }
        return 1;
    }

    /** 解析 {@code name=a|item_name=b|lore=l1~l2|ench=E:1+E2:2|...}。 */
    private static Map<String, String> parseOptions(final String text) {
        final Map<String, String> options = new java.util.LinkedHashMap<>();
        for (final String pair : text.split("\\|", -1)) {
            final String trimmed = pair.trim();
            if (trimmed.isEmpty()) {
                continue;
            }
            final int equals = trimmed.indexOf('=');
            if (equals <= 0) {
                reportError("默认物品选项格式非法（期望 key=value）: " + trimmed);
                continue;
            }
            options.put(trimmed.substring(0, equals).trim().toLowerCase(Locale.ROOT),
                    trimmed.substring(equals + 1));
        }
        return options;
    }

    /**
     * 应用 ItemMeta 组件选项（P2-05 真机验证用）。
     *
     * <p>支持的键与真实组件：{@code name}→custom_name、{@code item_name}→item_name、
     * {@code lore}→lore（{@code ~} 分行）、{@code ench}→enchantments（{@code +} 分项、
     * {@code :} 分级）、{@code damage}→damage、{@code unbreakable}→unbreakable、
     * {@code custom_model_data}→custom_model_data、{@code max_stack}→max_stack_size。
     */
    private static void applyMetaOptions(final ItemStack stack, final Map<String, String> options) {
        for (final Map.Entry<String, String> option : options.entrySet()) {
            final String value = option.getValue();
            switch (option.getKey()) {
                case "name":
                    applyDisplayName(stack, value);
                    break;
                case "item_name":
                    stack.getItemMeta().itemName(
                            net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer
                                    .legacySection().deserialize(value));
                    applyMeta(stack);
                    break;
                case "lore":
                    stack.setLore(java.util.Arrays.asList(value.split("~", -1)));
                    break;
                case "ench":
                    for (final String item : value.split("+")) {
                        final int colon = item.indexOf(':');
                        if (colon <= 0) {
                            reportError("默认物品附魔格式非法（期望 NAME:LEVEL）: " + item);
                            continue;
                        }
                        final org.bukkit.enchantments.Enchantment enchantment =
                                org.bukkit.enchantments.Enchantment.getByName(
                                        item.substring(0, colon).trim());
                        if (enchantment == null) {
                            reportError("默认物品附魔不存在: " + item);
                            continue;
                        }
                        final int level;
                        try {
                            level = Integer.parseInt(item.substring(colon + 1).trim());
                        } catch (NumberFormatException notNumber) {
                            reportError("默认物品附魔等级非法: " + item);
                            continue;
                        }
                        stack.addUnsafeEnchantment(enchantment, level);
                    }
                    break;
                case "damage":
                    try {
                        stack.setDurability((short) Integer.parseInt(value.trim()));
                    } catch (NumberFormatException notNumber) {
                        reportError("默认物品 damage 非法: " + value);
                    }
                    break;
                case "unbreakable":
                    if (value.equals("1") || value.equalsIgnoreCase("true")) {
                        applyUnbreakable(stack);
                    }
                    break;
                case "custom_model_data":
                    try {
                        applyCustomModelData(stack, Integer.parseInt(value.trim()));
                    } catch (NumberFormatException notNumber) {
                        reportError("默认物品 custom_model_data 非法: " + value);
                    }
                    break;
                case "max_stack":
                    try {
                        applyMaxStackSize(stack, Integer.parseInt(value.trim()));
                    } catch (NumberFormatException notNumber) {
                        reportError("默认物品 max_stack 非法: " + value);
                    }
                    break;
                default:
                    reportError("默认物品未知选项: " + option.getKey());
                    break;
            }
        }
    }

    /** 用 meta 副本写回（Bukkit 语义：getItemMeta 是副本）。 */
    private static void applyMeta(final ItemStack stack) {
        // setItemMeta 由各选项方法内部完成；此方法保留给需要"读取再写回"的选项。
        final org.bukkit.inventory.meta.ItemMeta meta = stack.getItemMeta();
        stack.setItemMeta(meta);
    }

    private static void applyDisplayName(final ItemStack stack, final String value) {
        final org.bukkit.inventory.meta.ItemMeta meta = stack.getItemMeta();
        meta.setDisplayName(value);
        stack.setItemMeta(meta);
    }

    private static void applyUnbreakable(final ItemStack stack) {
        final org.bukkit.inventory.meta.ItemMeta meta = stack.getItemMeta();
        meta.setUnbreakable(true);
        stack.setItemMeta(meta);
    }

    private static void applyCustomModelData(final ItemStack stack, final int value) {
        final org.bukkit.inventory.meta.ItemMeta meta = stack.getItemMeta();
        meta.setCustomModelData(value);
        stack.setItemMeta(meta);
    }

    private static void applyMaxStackSize(final ItemStack stack, final int value) {
        final org.bukkit.inventory.meta.ItemMeta meta = stack.getItemMeta();
        meta.setMaxStackSize(value);
        stack.setItemMeta(meta);
    }

    private static void reportError(final String message) {
        lastApplyErrors++;
        System.err.println("[inventory] WARN 默认物品配置: " + message);
    }

    /** 最近一次应用实际授予的物品数。 */
    public static int lastGrantedCount() {
        return lastApplyGranted;
    }

    /** 最近一次应用遇到的配置错误数（0 = 全部生效）。 */
    public static int lastErrorCount() {
        return lastApplyErrors;
    }

    /** 最近一次应用的配置原文。 */
    public static String lastAppliedSpec() {
        return lastApplySpec;
    }

    /** 诊断文本（ASCII；JNI 可直接返回）。 */
    public static String describe() {
        final String spec = lastApplySpec.isEmpty() ? "(unset -> default preset)" : lastApplySpec;
        return "spec=" + spec + " granted=" + lastApplyGranted + " errors=" + lastApplyErrors;
    }

    /** 默认预设的物品清单（诊断/测试用）。 */
    public static List<String> defaultPresetItems() {
        final List<String> items = new ArrayList<>(DEFAULT_SLOTS.length);
        for (int i = 0; i < DEFAULT_SLOTS.length; i++) {
            items.add(DEFAULT_SLOTS[i] + "=" + DEFAULT_MATERIALS[i] + ":"
                    + DEFAULT_AMOUNTS[i]);
        }
        return items;
    }
}
