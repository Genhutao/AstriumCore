package com.mcchajian.rt.inventory;

/**
 * 玩家背包布局常量（原版 {@code PlayerInventory} / Bukkit {@code PlayerInventory} 冻结布局）。
 *
 * <p>本地槽位（与服务端 NMS {@code PlayerInventory} 一致，也被 Bukkit 插件直接使用）：
 * <pre>
 *   0..8    热键栏 hotbar（9）
 *   9..35   主背包（27）
 *   36      靴子   FEET
 *   37      护腿   LEGS
 *   38      胸甲   CHEST
 *   39      头盔   HEAD
 *   40      副手   OFF_HAND
 * </pre>
 * 总槽数 41 = 36 主背包 + 4 护甲 + 1 副手。
 *
 * <p><b>注意：774 {@code Container Set Content(0x12)} 的 {@code containerId=0} 是
 * {@code InventoryMenu} 的“菜单槽序”，与本地背包槽序<b>不同</b></b>（旧实现按本地序平铺 =
 * 高危错位）。反汇编实证（真实 1.21.11 {@code InventoryMenu}，{@code javap -constants/-c}）：
 * <pre>
 *   menu 0      = 合成输出 (RESULT_SLOT)
 *   menu 1..4   = 合成输入 (CRAFT_SLOT_START..END)
 *   menu 5..8   = 护甲：头盔 / 胸甲 / 护腿 / 靴子 (ARMOR_SLOT_START..END)
 *   menu 9..35  = 主背包 (INV_SLOT_START..END)
 *   menu 36..44 = 热键栏 hotbar（对应本地 0..8；USE_ROW_SLOT_START..END）
 *   menu 45     = 副手 (SHIELD_SLOT)
 * </pre>
 * 本地 → 菜单映射（{@link #menuSlotOf(int)}）：
 * {@code 0..8 → 36..44}、{@code 9..35 → 9..35}、{@code 36→8(靴)}、{@code 37→7(腿)}、
 * {@code 38→6(胸)}、{@code 39→5(头)}、{@code 40→45(副手)}；menu 0..4 恒空（无合成界面）。
 *
 * <p><b>而 {@code Set Player Inventory(0x6A)} 的 slot 是本地背包槽序</b>（0..40，
 * 客户端 handler 直接 {@code player.getInventory().setItem(slot, stack)}），不要把它也映射成菜单槽。
 */
public final class InventoryLayout {

    private InventoryLayout() {
    }

    /** 热键栏槽数。 */
    public static final int HOTBAR_SIZE = 9;
    /** 主背包（含热键栏）槽数。 */
    public static final int STORAGE_SIZE = 36;
    /** 护甲槽数。 */
    public static final int ARMOR_SIZE = 4;
    /** 副手槽数。 */
    public static final int OFFHAND_SIZE = 1;
    /** 总槽数 = 36 + 4 + 1。 */
    public static final int SIZE = STORAGE_SIZE + ARMOR_SIZE + OFFHAND_SIZE;

    /** 靴子槽（{@code EquipmentSlot.FEET}）。 */
    public static final int SLOT_BOOTS = 36;
    /** 护腿槽（{@code EquipmentSlot.LEGS}）。 */
    public static final int SLOT_LEGGINGS = 37;
    /** 胸甲槽（{@code EquipmentSlot.CHEST}）。 */
    public static final int SLOT_CHESTPLATE = 38;
    /** 头盔槽（{@code EquipmentSlot.HEAD}）。 */
    public static final int SLOT_HELMET = 39;
    /** 副手槽（{@code EquipmentSlot.OFF_HAND}）。 */
    public static final int SLOT_OFFHAND = 40;

    /** 774 {@code Container Set Content} 的玩家背包窗口槽数：41 本地槽 + 4 合成输入 + 1 合成输出。 */
    public static final int NETWORK_WINDOW_SIZE = 46;
    /** 774 玩家背包窗口的窗口 id（原版 {@code AbstractContainerMenu} 玩家背包 = 0）。 */
    public static final int NETWORK_WINDOW_ID = 0;

    // ==================================================================
    // 774 Container Set Content(0x12) containerId=0 = InventoryMenu 菜单槽序
    // （反汇编真实 1.21.11 InventoryMenu 常量/构造器，见类注释）
    // ==================================================================

    /** 菜单槽数（46 = 1 合成输出 + 4 合成输入 + 4 护甲 + 27 主背包 + 9 hotbar + 1 副手）。 */
    public static final int MENU_SIZE = 46;
    /** 合成输出槽（本运行时无合成 → 恒空）。 */
    public static final int MENU_RESULT_SLOT = 0;
    /** 合成输入槽起点（1..4）。 */
    public static final int MENU_CRAFT_SLOT_START = 1;
    /** 合成输入槽终点（不含）。 */
    public static final int MENU_CRAFT_SLOT_END = 5;
    /** 护甲槽起点（5..8 = 头盔/胸甲/护腿/靴子）。 */
    public static final int MENU_ARMOR_SLOT_START = 5;
    /** 护甲槽终点（不含）。 */
    public static final int MENU_ARMOR_SLOT_END = 9;
    /** 主背包槽起点（9..35）。 */
    public static final int MENU_INV_SLOT_START = 9;
    /** 主背包槽终点（不含）。 */
    public static final int MENU_INV_SLOT_END = 36;
    /** 热键栏槽起点（36..44，对应本地 0..8）。 */
    public static final int MENU_HOTBAR_SLOT_START = 36;
    /** 热键栏槽终点（不含）。 */
    public static final int MENU_HOTBAR_SLOT_END = 45;
    /** 副手槽（45，对应本地 40）。 */
    public static final int MENU_SHIELD_SLOT = 45;

    /**
     * 本地背包槽（0..40）→ 774 {@code Container Set Content(0x12)} 菜单槽（0..45）。
     *
     * @throws ArrayIndexOutOfBoundsException 本地槽越界
     */
    public static int menuSlotOf(final int localSlot) {
        checkSlot(localSlot);
        if (localSlot < HOTBAR_SIZE) {
            return MENU_HOTBAR_SLOT_START + localSlot;           // 0..8 -> 36..44
        }
        if (localSlot < STORAGE_SIZE) {
            return MENU_INV_SLOT_START + (localSlot - HOTBAR_SIZE); // 9..35 -> 9..35
        }
        switch (localSlot) {
            case SLOT_HELMET:
                return 5;   // ARMOR_SLOT_START + 0
            case SLOT_CHESTPLATE:
                return 6;   // +1
            case SLOT_LEGGINGS:
                return 7;   // +2
            case SLOT_BOOTS:
                return 8;   // +3
            case SLOT_OFFHAND:
                return MENU_SHIELD_SLOT;
            default:
                // 41 槽布局只有上面这些；不可达。
                throw new IllegalArgumentException("no menu slot for local slot " + localSlot);
        }
    }

    /**
     * 774 菜单槽（0..45）→ 本地背包槽（0..40）。
     *
     * @throws IllegalArgumentException menu 0..4（合成输出/输入，本运行时恒空，无本地槽）或越界
     */
    public static int localSlotOf(final int menuSlot) {
        if (menuSlot < 0 || menuSlot >= MENU_SIZE) {
            throw new IllegalArgumentException(
                    "menu slot 必须在 0.." + (MENU_SIZE - 1) + ": " + menuSlot);
        }
        if (menuSlot < MENU_CRAFT_SLOT_END) {
            throw new IllegalArgumentException("menu slot " + menuSlot
                    + " 是合成输出/输入槽（本运行时无合成，恒空），没有对应本地槽");
        }
        if (menuSlot < MENU_ARMOR_SLOT_END) {
            switch (menuSlot) {
                case 5:
                    return SLOT_HELMET;
                case 6:
                    return SLOT_CHESTPLATE;
                case 7:
                    return SLOT_LEGGINGS;
                case 8:
                    return SLOT_BOOTS;
                default:
                    throw new IllegalArgumentException("bad armor menu slot " + menuSlot);
            }
        }
        if (menuSlot < MENU_INV_SLOT_END) {
            return menuSlot;                                      // 9..35 -> 9..35
        }
        if (menuSlot < MENU_HOTBAR_SLOT_END) {
            return menuSlot - MENU_HOTBAR_SLOT_START;             // 36..44 -> 0..8
        }
        return SLOT_OFFHAND;                                      // 45 -> 40
    }

    /** 该菜单槽是否恒空（menu 0..4：合成输出 + 合成输入；本运行时无合成）。 */
    public static boolean isMenuSlotAlwaysEmpty(final int menuSlot) {
        return menuSlot >= MENU_RESULT_SLOT && menuSlot < MENU_CRAFT_SLOT_END;
    }

    /** 校验并返回本地槽位；越界抛 {@link ArrayIndexOutOfBoundsException}（与 NMS 行为一致）。 */
    public static int checkSlot(final int slot) {
        if (slot < 0 || slot >= SIZE) {
            throw new ArrayIndexOutOfBoundsException("slot " + slot + " (expected 0.." + (SIZE - 1) + ")");
        }
        return slot;
    }

    /** 校验 hotbar 索引并返回；越界抛 {@link IllegalArgumentException}（Bukkit {@code setHeldItemSlot} 语义）。 */
    public static int checkHeldSlot(final int slot) {
        if (slot < 0 || slot >= HOTBAR_SIZE) {
            throw new IllegalArgumentException("held slot 必须在 0.." + (HOTBAR_SIZE - 1) + ": " + slot);
        }
        return slot;
    }
}
