package com.mcchajian.rt.inventory;

import java.util.HashMap;

import org.bukkit.Material;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;

import com.mcchajian.rt.BlockRegistry;

/**
 * 背包单元自检（在宿主进程内运行，可访问 C++ 注册表镜像 → 放块 state 解析也真实执行）。
 *
 * <p><b>触发方式</b>（默认完全关闭，默认 {@code 40 --fast} 输出不变）：
 * <pre>
 *   MCCHAJIAN_INVENTORY_SELFTEST=1 build/native/msvc-x64-debug/mcchajian_host.exe 40 --fast
 * </pre>
 * 由 {@link InventoryBridge#runSelfTestIfRequested()} 在创建玩家背包时调用一次。
 *
 * <p>覆盖：41 槽布局 / set-get / addItem 合并与剩余 / removeItem 扣减 /
 * firstEmpty / contains / 护甲 / 副手 / held slot / clear / 默认物品（default + empty 预设）/
 * 主手方块 state 解析（真实 C++ 注册表）/ 空手与非方块拒绝 / 消耗 /
 * 破块掉落进背包 / item registry id 表（items.json 全量 1505 项 vs Material 枚举）。
 *
 * <p>输出格式：{@code [inventory] selftest NN <name> PASS|FAIL|SKIP (detail)}，
 * 末行 {@code [inventory] selftest RESULT: PASS (n/n, s=skip)}；失败数非 0 时
 * 额外打印 {@code RESULT: FAIL}。失败不抛异常（不打断宿主），但会写 stdout。
 */
public final class InventorySelfTest {

    private InventorySelfTest() {
    }

    /** 已跑标记（一次进程只跑一次，避免同一进程重复 start 时刷屏）。 */
    private static volatile boolean ran;

    /**
     * 跑一遍自检。
     *
     * @param registered 当前玩家背包（可为 null：则先造一个本地测试背包跑模型子项）
     */
    public static synchronized void run(final PlayerInventoryImpl registered) {
        if (ran) {
            return;
        }
        ran = true;

        final long started = System.nanoTime();
        final Test t = new Test();
        final PlayerInventoryImpl inventory =
                (registered != null) ? registered : new PlayerInventoryImpl(null);
        final boolean registryAttached =
                BlockRegistry.hasTable() && BlockRegistry.hasDefaultTable();

        // ---------------------------------------------------------- 1 布局
        t.check("layout.size==41", InventoryLayout.SIZE == 41, "got " + InventoryLayout.SIZE);
        t.check("layout.storage==36", InventoryLayout.STORAGE_SIZE == 36, "");
        t.check("layout.hotbar==9", InventoryLayout.HOTBAR_SIZE == 9, "");
        t.check("layout.armor==4", InventoryLayout.ARMOR_SIZE == 4, "");
        t.check("layout.offhand==1", InventoryLayout.OFFHAND_SIZE == 1, "");
        t.check("getSize()==41", inventory.getSize() == 41, "got " + inventory.getSize());

        // ---------------------------------------------------------- 1b 菜单槽映射（0x12 containerId=0）
        t.check("menu: size==46", InventoryLayout.MENU_SIZE == 46,
                "got " + InventoryLayout.MENU_SIZE);
        t.check("menu: 本地 0(hotbar[0]) -> 36",
                InventoryLayout.menuSlotOf(0) == 36, "got " + InventoryLayout.menuSlotOf(0));
        t.check("menu: 本地 8(hotbar[8]) -> 44",
                InventoryLayout.menuSlotOf(8) == 44, "got " + InventoryLayout.menuSlotOf(8));
        t.check("menu: 本地 9(主背包[0]) -> 9",
                InventoryLayout.menuSlotOf(9) == 9, "got " + InventoryLayout.menuSlotOf(9));
        t.check("menu: 本地 35(主背包[26]) -> 35",
                InventoryLayout.menuSlotOf(35) == 35, "got " + InventoryLayout.menuSlotOf(35));
        t.check("menu: 本地 36(靴) -> 8",
                InventoryLayout.menuSlotOf(InventoryLayout.SLOT_BOOTS) == 8, "");
        t.check("menu: 本地 37(腿) -> 7",
                InventoryLayout.menuSlotOf(InventoryLayout.SLOT_LEGGINGS) == 7, "");
        t.check("menu: 本地 38(胸) -> 6",
                InventoryLayout.menuSlotOf(InventoryLayout.SLOT_CHESTPLATE) == 6, "");
        t.check("menu: 本地 39(头) -> 5",
                InventoryLayout.menuSlotOf(InventoryLayout.SLOT_HELMET) == 5, "");
        t.check("menu: 本地 40(副手) -> 45",
                InventoryLayout.menuSlotOf(InventoryLayout.SLOT_OFFHAND) == 45, "");
        {
            // 逐槽双向表验证：41 个本地槽 -> 菜单槽必须两两不同且落在 5..45，
            // 反向 localSlotOf(menuSlotOf(local)) == local；menu 0..4 恒空。
            final boolean[] used = new boolean[InventoryLayout.MENU_SIZE];
            boolean bijective = true;
            String firstBad = "";
            for (int local = 0; local < InventoryLayout.SIZE; local++) {
                final int menu = InventoryLayout.menuSlotOf(local);
                if (menu < 5 || menu >= InventoryLayout.MENU_SIZE || used[menu]
                        || InventoryLayout.localSlotOf(menu) != local) {
                    bijective = false;
                    if (firstBad.isEmpty()) {
                        firstBad = "local=" + local + " menu=" + menu;
                    }
                    used[menu] = true;
                    continue;
                }
                used[menu] = true;
            }
            boolean emptySlotsOk = true;
            for (int menu = 0; menu < InventoryLayout.MENU_SIZE; menu++) {
                if (InventoryLayout.isMenuSlotAlwaysEmpty(menu)) {
                    if (menu >= InventoryLayout.MENU_CRAFT_SLOT_END) {
                        emptySlotsOk = false;
                    }
                }
            }
            t.check("menu: 41 本地槽 -> 菜单槽双向表逐槽一致(双射)", bijective, firstBad);
            t.check("menu: 0..4 恒空(合成输出/输入) 且无本地槽映射到此", emptySlotsOk
                    && used.length == 46, "");
        }
        {
            boolean rejected = false;
            try {
                InventoryLayout.localSlotOf(0);
            } catch (IllegalArgumentException expected) {
                rejected = true;
            }
            t.check("menu: localSlotOf(0 合成输出) 明确拒绝", rejected, "");
        }

        // ---------------------------------------------------------- 2 清空 + set/get
        inventory.clear();
        t.check("clear() -> isEmpty", inventory.isEmpty(), "");
        final ItemStack stoneStack = new ItemStack(Material.STONE, 5);
        inventory.setItem(0, stoneStack);
        t.check("set/get slot0", inventory.getItem(0) == stoneStack, "identity");
        inventory.setItem(35, new ItemStack(Material.DIRT, 2));
        inventory.setItem(InventoryLayout.SLOT_HELMET, new ItemStack(Material.IRON_HELMET, 1));
        inventory.setItem(InventoryLayout.SLOT_OFFHAND, new ItemStack(Material.SHIELD, 1));
        t.check("set/get slot35", inventory.getItem(35) != null
                && inventory.getItem(35).getType() == Material.DIRT, "");
        t.check("getContents().length==41", inventory.getContents().length == 41,
                "got " + inventory.getContents().length);
        t.check("getStorageContents().length==36",
                inventory.getStorageContents().length == 36,
                "got " + inventory.getStorageContents().length);
        t.check("getArmorContents().length==4", inventory.getArmorContents().length == 4,
                "got " + inventory.getArmorContents().length);
        t.check("getExtraContents().length==1", inventory.getExtraContents().length == 1,
                "got " + inventory.getExtraContents().length);
        t.check("setItem(null) clears", clearAndCheck(inventory, 0), "");

        // ---------------------------------------------------------- 3 护甲 / 副手 / 手持
        inventory.setHelmet(new ItemStack(Material.IRON_HELMET, 1));
        inventory.setChestplate(new ItemStack(Material.IRON_CHESTPLATE, 1));
        inventory.setLeggings(new ItemStack(Material.IRON_LEGGINGS, 1));
        inventory.setBoots(new ItemStack(Material.IRON_BOOTS, 1));
        t.check("armor helmet", inventory.getHelmet() != null
                && inventory.getHelmet().getType() == Material.IRON_HELMET, "");
        t.check("armor chestplate", inventory.getChestplate() != null
                && inventory.getChestplate().getType() == Material.IRON_CHESTPLATE, "");
        t.check("armor leggings", inventory.getLeggings() != null
                && inventory.getLeggings().getType() == Material.IRON_LEGGINGS, "");
        t.check("armor boots", inventory.getBoots() != null
                && inventory.getBoots().getType() == Material.IRON_BOOTS, "");
        inventory.setItemInOffHand(new ItemStack(Material.SHIELD, 1));
        t.check("offhand set/get", inventory.getItemInOffHand() != null
                && inventory.getItemInOffHand().getType() == Material.SHIELD, "");
        t.check("EquipmentSlot.HEAD == helmet",
                inventory.getItem(EquipmentSlot.HEAD) == inventory.getHelmet(), "");
        t.check("EquipmentSlot.OFF_HAND == offhand",
                inventory.getItem(EquipmentSlot.OFF_HAND) == inventory.getItemInOffHand(), "");
        inventory.setHeldItemSlot(4);
        inventory.setItemInMainHand(new ItemStack(Material.STONE, 3));
        t.check("held slot set 4", inventory.getHeldItemSlot() == 4, "");
        t.check("held slot 4 -> main hand", inventory.getItemInMainHand() != null
                && inventory.getItemInMainHand().getType() == Material.STONE, "");
        inventory.setItem(4, new ItemStack(Material.DIRT, 1));
        t.check("main hand follows held slot",
                inventory.getItemInMainHand().getType() == Material.DIRT, "");
        t.check("getItemInHand() == main hand",
                inventory.getItemInHand() == inventory.getItemInMainHand(), "");
        boolean rejectedBadHeld = false;
        try {
            inventory.setHeldItemSlot(9);
        } catch (IllegalArgumentException expected) {
            rejectedBadHeld = true;
        }
        t.check("setHeldItemSlot(9) rejected", rejectedBadHeld, "");
        t.check("held slot unchanged after reject", inventory.getHeldItemSlot() == 4, "");
        inventory.setHeldItemSlot(0);

        // ---------------------------------------------------------- 4 addItem
        inventory.clear();
        inventory.setItem(0, new ItemStack(Material.STONE, 60));
        final HashMap<Integer, ItemStack> noLeftover =
                inventory.addItem(new ItemStack(Material.STONE, 10));
        t.check("addItem merges into partial stack", noLeftover.isEmpty(),
                "leftover=" + noLeftover.size());
        t.check("addItem merge -> slot0=64", inventory.getItem(0) != null
                && inventory.getItem(0).getAmount() == 64, "got " + itemAmount(inventory, 0));
        t.check("addItem spill -> slot1=6", inventory.getItem(1) != null
                && inventory.getItem(1).getAmount() == 6, "got " + itemAmount(inventory, 1));
        // 塞满全部 41 槽后再加 → 返回剩余
        for (int s = 0; s < InventoryLayout.SIZE; s++) {
            inventory.setItem(s, new ItemStack(Material.COBBLESTONE, 64));
        }
        final HashMap<Integer, ItemStack> leftover =
                inventory.addItem(new ItemStack(Material.COBBLESTONE, 3));
        t.check("addItem full -> leftover", leftover.size() == 1
                && leftover.get(Integer.valueOf(0)).getAmount() == 3,
                "leftover=" + leftover.size());

        // ---------------------------------------------------------- 5 removeItem
        inventory.clear();
        inventory.setItem(0, new ItemStack(Material.STONE, 10));
        inventory.setItem(InventoryLayout.SLOT_OFFHAND, new ItemStack(Material.STONE, 2));
        final HashMap<Integer, ItemStack> removed =
                inventory.removeItem(new ItemStack(Material.STONE, 4));
        t.check("removeItem storage only", removed.isEmpty()
                && inventory.getItem(0).getAmount() == 6, "slot0=" + itemAmount(inventory, 0));
        t.check("removeItem leaves offhand", inventory.getItemInOffHand() != null
                && inventory.getItemInOffHand().getAmount() == 2, "");
        inventory.removeItem(new ItemStack(Material.STONE, 6));
        t.check("removeItem consumes stack", inventory.getItem(0) == null, "");
        final HashMap<Integer, ItemStack> removedAny =
                inventory.removeItemAnySlot(new ItemStack(Material.STONE, 2));
        t.check("removeItemAnySlot hits offhand", removedAny.isEmpty()
                && inventory.getItemInOffHand() == null, "");
        t.check("removeItem missing -> leftover",
                inventory.removeItem(new ItemStack(Material.DIAMOND, 1)).size() == 1, "");

        // ---------------------------------------------------------- 6 查询
        inventory.clear();
        inventory.setItem(3, new ItemStack(Material.GOLD_INGOT, 2));
        inventory.setItem(20, new ItemStack(Material.GOLD_INGOT, 3));
        t.check("firstEmpty()==0", inventory.firstEmpty() == 0,
                "got " + inventory.firstEmpty());
        t.check("contains(GOLD_INGOT)", inventory.contains(Material.GOLD_INGOT), "");
        t.check("contains(GOLD_INGOT,5)", inventory.contains(Material.GOLD_INGOT, 5), "");
        t.check("contains(GOLD_INGOT,6)==false",
                !inventory.contains(Material.GOLD_INGOT, 6), "");
        t.check("first(GOLD_INGOT)==3", inventory.first(Material.GOLD_INGOT) == 3,
                "got " + inventory.first(Material.GOLD_INGOT));
        t.check("all(GOLD_INGOT).size==2", inventory.all(Material.GOLD_INGOT).size() == 2,
                "got " + inventory.all(Material.GOLD_INGOT).size());
        t.check("contains(ItemStack DIAMOND)==false",
                !inventory.contains(new ItemStack(Material.DIAMOND, 1)), "");
        inventory.clear();
        t.check("clear() empties", inventory.isEmpty() && inventory.firstEmpty() == 0, "");

        // ---------------------------------------------------------- 7 默认物品
        final String saved = System.getProperty(InventoryDefaults.PROPERTY);
        try {
            System.clearProperty(InventoryDefaults.PROPERTY);
            if (InventoryDefaults.configuredValue().isEmpty()) {
                InventoryDefaults.apply(inventory, true);
                t.check("survival without a kit starts empty",
                        inventory.isEmpty() && InventoryDefaults.lastGrantedCount() == 0, "");
            }
            System.setProperty(InventoryDefaults.PROPERTY, "default");
            InventoryDefaults.apply(inventory, true);
            t.check("defaults: default preset granted",
                    InventoryDefaults.lastGrantedCount() == 2, "granted="
                            + InventoryDefaults.lastGrantedCount());
            t.check("defaults: stone x64 @0", inventory.getItem(0) != null
                    && inventory.getItem(0).getType() == Material.STONE
                    && inventory.getItem(0).getAmount() == 64,
                    "slot0=" + inventory.getItem(0));
            t.check("defaults: iron_pickaxe @1", inventory.getItem(1) != null
                    && inventory.getItem(1).getType() == Material.IRON_PICKAXE,
                    "slot1=" + inventory.getItem(1));

            System.setProperty(InventoryDefaults.PROPERTY, "empty");
            InventoryDefaults.apply(inventory);
            t.check("defaults: empty preset -> 空手",
                    inventory.isEmpty() && InventoryDefaults.lastGrantedCount() == 0, "");

            System.setProperty(InventoryDefaults.PROPERTY, "0=DIRT:3;39=IRON_HELMET:1");
            InventoryDefaults.apply(inventory, true);
            t.check("defaults: explicit spec", inventory.getItem(0) != null
                    && inventory.getItem(0).getType() == Material.DIRT
                    && inventory.getItem(0).getAmount() == 3
                    && inventory.getHelmet() != null
                    && inventory.getHelmet().getType() == Material.IRON_HELMET, "");

            System.setProperty(InventoryDefaults.PROPERTY, "0=NOT_A_MATERIAL:1");
            InventoryDefaults.apply(inventory);
            t.check("defaults: 非法材料明确报错",
                    InventoryDefaults.lastErrorCount() == 1 && inventory.isEmpty(),
                    "errors=" + InventoryDefaults.lastErrorCount());
        } finally {
            if (saved == null) {
                System.clearProperty(InventoryDefaults.PROPERTY);
            } else {
                System.setProperty(InventoryDefaults.PROPERTY, saved);
            }
            InventoryDefaults.apply(inventory);
        }

        // ---------------------------------------------------------- 8 放块 state 解析（真实注册表）
        inventory.setHeldItemSlot(0);
        if (registryAttached) {
            final int expectedStone = BlockRegistry.stateOfMaterial(Material.STONE);
            final int heldState = InventoryBridge.heldItemBlockState();
            t.check("place: stone -> stone state",
                    heldState == expectedStone && heldState != 0
                            && BlockRegistry.materialOfState(heldState) == Material.STONE,
                    "state=" + heldState + " expected=" + expectedStone);
            inventory.setHeldItemSlot(1);  // iron pickaxe：非方块
            t.check("place: non-block -> 0 (明确拒绝)",
                    InventoryBridge.heldItemBlockState() == 0,
                    "debug=" + InventoryBridge.heldItemDebug());
            inventory.setHeldItemSlot(2);  // 空槽
            t.check("place: empty hand -> 0 (明确拒绝)",
                    InventoryBridge.heldItemBlockState() == 0,
                    "debug=" + InventoryBridge.heldItemDebug());
            inventory.setHeldItemSlot(0);

            // 消耗
            final int before = inventory.getItemInMainHand().getAmount();
            final int left = InventoryBridge.consumeHeldItem(1);
            t.check("consume: 64 -> 63", before == 64 && left == 63
                    && inventory.getItemInMainHand().getAmount() == 63,
                    "before=" + before + " left=" + left);
            inventory.setItem(0, new ItemStack(Material.STONE, 1));
            final int left2 = InventoryBridge.consumeHeldItem(1);
            t.check("consume: 1 -> empty", left2 == 0
                    && inventory.getItemInMainHand() == null, "left=" + left2);
            t.check("consume: 空手 -> -1", InventoryBridge.consumeHeldItem(1) == -1, "");

            // ---- 审计 #3：原子放块事务（placeHeldBlock / rollbackHeldBlock）----
            inventory.clear();
            inventory.setItem(0, new ItemStack(Material.STONE, 64));
            inventory.setHeldItemSlot(0);
            {
                final long packed = InventoryBridge.placeHeldBlock();
                final int packedState = InventoryBridge.placeState(packed);
                t.check("place-tx: placeHeldBlock 返回 state/剩余/槽",
                        packed != 0L
                                && packedState == BlockRegistry.stateOfMaterial(Material.STONE)
                                && InventoryBridge.placeRemaining(packed) == 63
                                && InventoryBridge.placeSlot(packed) == 0,
                        "packed=" + packed + " state=" + packedState
                                + " left=" + InventoryBridge.placeRemaining(packed)
                                + " slot=" + InventoryBridge.placeSlot(packed));
                t.check("place-tx: 扣 1 后主手=63",
                        inventory.getItemInMainHand() != null
                                && inventory.getItemInMainHand().getAmount() == 63,
                        "got " + itemAmount(inventory, 0));
                final int refunded = InventoryBridge.rollbackHeldBlock(
                        InventoryBridge.placeSlot(packed), packedState);
                t.check("place-tx: rollbackHeldBlock 精确退还 1 个",
                        refunded == 1 && itemAmount(inventory, 0) == 64,
                        "refunded=" + refunded + " amount=" + itemAmount(inventory, 0));
            }
            inventory.setItem(1, new ItemStack(Material.IRON_PICKAXE, 1));
            inventory.setHeldItemSlot(1);  // 非方块：不能放置、不能扣
            {
                final long packed = InventoryBridge.placeHeldBlock();
                t.check("place-tx: 非方块 -> 0（不消耗）",
                        packed == 0L && inventory.getItem(1) != null
                                && inventory.getItem(1).getAmount() == 1,
                        "packed=" + packed + " pickaxe=" + itemAmount(inventory, 1));
            }
            inventory.setHeldItemSlot(2);  // 空手
            t.check("place-tx: 空手 -> 0", InventoryBridge.placeHeldBlock() == 0L, "");
            inventory.setHeldItemSlot(0);

            // ---- 审计 #2：两线程并发放块 1000 次，消耗数必须精确 == 成功数 ----
            inventory.clear();
            inventory.setItem(0, new ItemStack(Material.STONE, 1000));
            inventory.setHeldItemSlot(0);
            {
                final int threadsCount = 2;
                final int perThread = 500;
                final java.util.concurrent.atomic.AtomicInteger ok =
                        new java.util.concurrent.atomic.AtomicInteger();
                final java.util.concurrent.atomic.AtomicInteger failed =
                        new java.util.concurrent.atomic.AtomicInteger();
                final Thread[] workers = new Thread[threadsCount];
                final long t0 = System.nanoTime();
                for (int i = 0; i < threadsCount; i++) {
                    workers[i] = new Thread(new Runnable() {
                        @Override
                        public void run() {
                            for (int n = 0; n < perThread; n++) {
                                if (InventoryBridge.placeHeldBlock() != 0L) {
                                    ok.incrementAndGet();
                                } else {
                                    failed.incrementAndGet();
                                }
                            }
                        }
                    }, "place-race-" + i);
                }
                for (final Thread worker : workers) {
                    worker.start();
                }
                try {
                    for (final Thread worker : workers) {
                        worker.join();
                    }
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                }
                final long elapsedMs = (System.nanoTime() - t0) / 1_000_000L;
                final int finalAmount = itemAmount(inventory, 0);
                final int total = threadsCount * perThread;
                t.check("concurrent: 并发 placeHeldBlock 1000 次无丢更新",
                        ok.get() == total && failed.get() == 0 && finalAmount == 0,
                        "ok=" + ok.get() + " failed=" + failed.get()
                                + " remaining=" + finalAmount + " expect=0 ("
                                + elapsedMs + "ms)");
                t.check("concurrent: 消耗数 == 成功数 == 1000",
                        (1000 - finalAmount) == ok.get(), "consumed="
                                + (1000 - finalAmount) + " ok=" + ok.get());
            }

            // 破块掉落进背包
            inventory.clear();
            final int dirtState = BlockRegistry.stateOfMaterial(Material.DIRT);
            final int added = InventoryBridge.collectBlockDrop(dirtState, 1);
            t.check("drop: dirt state -> 1 进背包", added == 1
                    && inventory.contains(Material.DIRT, 1), "added=" + added);
            t.check("drop: air -> -1", InventoryBridge.collectBlockDrop(0, 1) == -1, "");
        } else {
            t.skip("place: registry not attached (skipped)");
            t.skip("consume: registry not attached (skipped)");
            t.skip("drop: registry not attached (skipped)");
        }

        // ---------------------------------------------------------- 9 网络 item id 表
        t.check("itemids: STONE==1", ItemRegistryIds.idOf(Material.STONE) == 1,
                "got " + ItemRegistryIds.idOf(Material.STONE));
        t.check("itemids: IRON_PICKAXE==933", ItemRegistryIds.idOf(Material.IRON_PICKAXE) == 933,
                "got " + ItemRegistryIds.idOf(Material.IRON_PICKAXE));
        t.check("itemids: AIR==0", ItemRegistryIds.idOf(Material.AIR) == 0,
                "got " + ItemRegistryIds.idOf(Material.AIR));
        t.check("itemids: CAVE_AIR not an item (-1)",
                ItemRegistryIds.idOf(Material.CAVE_AIR) == -1,
                "got " + ItemRegistryIds.idOf(Material.CAVE_AIR));
        int resolvable = 0;
        for (final Material material : Material.values()) {
            if (ItemRegistryIds.idOf(material) >= 0) {
                ++resolvable;
            }
        }
        t.check("itemids: 1505 items resolve from Material enum",
                resolvable == ItemRegistryIds.COUNT && ItemRegistryIds.COUNT == 1505,
                "resolvable=" + resolvable + " table=" + ItemRegistryIds.COUNT);
        inventory.setItem(0, new ItemStack(Material.STONE, 64));
        t.check("sync: networkItemId(0)==1", InventoryBridge.networkItemId(0) == 1,
                "got " + InventoryBridge.networkItemId(0));
        t.check("sync: itemCount(0)==64", InventoryBridge.itemCount(0) == 64,
                "got " + InventoryBridge.itemCount(0));
        t.check("sync: empty slot -> 0", InventoryBridge.networkItemId(2) == 0, "");
        t.check("sync: 越界槽 -> -2", InventoryBridge.networkItemId(41) == -2,
                "got " + InventoryBridge.networkItemId(41));

        // ---------------------------------------------------------- 9b 手持/hotbar 桥
        t.check("bridge: setHeldSlot(3)==1", InventoryBridge.setHeldSlot(3) == 1
                && InventoryBridge.heldSlot() == 3, "");
        t.check("bridge: setHeldSlot(9)==0 (拒绝)",
                InventoryBridge.setHeldSlot(9) == 0 && InventoryBridge.heldSlot() == 3, "");
        InventoryBridge.setHeldSlot(0);
        t.check("bridge: inventorySummary 非空",
                InventoryBridge.inventorySummary().length() > 0, "");

        // 恢复默认物品（网络路径继续用默认背包）
        InventoryDefaults.apply(inventory);
        inventory.setHeldItemSlot(0);

        // ---------------------------------------------------------- 汇总
        final long elapsedMs = (System.nanoTime() - started) / 1_000_000L;
        System.out.println("[inventory] selftest RESULT: " + (t.failed == 0 ? "PASS" : "FAIL")
                + " (" + t.passed + "/" + (t.passed + t.failed) + ", skip=" + t.skipped
                + ", " + elapsedMs + "ms)");
    }

    private static boolean clearAndCheck(final PlayerInventoryImpl inventory, final int slot) {
        inventory.setItem(slot, new ItemStack(Material.STONE, 1));
        inventory.setItem(slot, null);
        return inventory.getItem(slot) == null;
    }

    private static int itemAmount(final PlayerInventoryImpl inventory, final int slot) {
        final ItemStack item = inventory.getItem(slot);
        return (item == null) ? 0 : item.getAmount();
    }

    /** 极简断言器（不依赖 JUnit：宿主进程里直接跑）。 */
    private static final class Test {
        int passed;
        int failed;
        int skipped;
        private int index;

        void check(final String name, final boolean ok, final String detail) {
            ++index;
            if (ok) {
                ++passed;
                System.out.println("[inventory] selftest " + index + " " + name + " PASS");
            } else {
                ++failed;
                System.out.println("[inventory] selftest " + index + " " + name + " FAIL"
                        + (detail.isEmpty() ? "" : " (" + detail + ")"));
            }
        }

        void skip(final String name) {
            ++index;
            ++skipped;
            System.out.println("[inventory] selftest " + index + " " + name + " SKIP");
        }
    }
}
