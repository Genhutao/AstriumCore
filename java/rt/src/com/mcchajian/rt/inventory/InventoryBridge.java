package com.mcchajian.rt.inventory;

import java.util.Objects;

import org.bukkit.Material;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.inventory.ItemStack;

import com.mcchajian.rt.BlockRegistry;

import io.papermc.paper.datacomponent.DataComponentTypes;

/**
 * 背包系统对<b>网络层（C++）</b>暴露的静态入口（JNI 面）。
 *
 * <p><b>背景</b>：网络协议栈在 C++（{@code native/src/net}），玩家背包在 Java 运行时
 * （本类所在包）。放块/破块/进服同步需要 C++ 在连接线程上<b>同步读取/修改</b>真实
 * 背包，因此这里提供一组"纯 int/String" 的静态方法（不涉及对象生命周期，JNI 调用
 * 简单、不会泄漏局部引用）：
 *
 * <table border="1">
 *   <caption>JNI 面（C++ 侧调用点见 {@code native/src/net/acceptor.cpp}）</caption>
 *   <tr><th>Java 方法</th><th>JNI 签名</th><th>语义</th></tr>
 *   <tr><td>{@link #heldItemBlockState()}</td><td>{@code ()I}</td>
 *       <td>主手物品对应的方块 default state；0 = 不能放置（空手/非方块/注册表未挂载）</td></tr>
 *   <tr><td>{@link #heldItemDebug()}</td><td>{@code ()Ljava/lang/String;}</td>
 *       <td>主手物品日志文本（ASCII，含槽位/材料/数量/state 或拒绝原因）</td></tr>
 *   <tr><td>{@link #heldSlot()}</td><td>{@code ()I}</td><td>当前 hotbar 索引（0..8）</td></tr>
 *   <tr><td>{@link #setHeldSlot(int)}</td><td>{@code (I)I}</td>
 *       <td>设置 hotbar 索引；1=接受，0=越界拒绝（客户端 0x34 包用）</td></tr>
 *   <tr><td>{@link #consumeHeldItem(int)}</td><td>{@code (I)I}</td>
 *       <td>放置成功后扣减主手数量；返回剩余数量（0=已空），-1=主手无物品</td></tr>
 *   <tr><td>{@link #networkItemId(int)}</td><td>{@code (I)I}</td>
 *       <td>本地槽 → 网络 item registry id；0=空槽，-1=该 Material 无 item 形态，-2=槽越界</td></tr>
 *   <tr><td>{@link #itemCount(int)}</td><td>{@code (I)I}</td><td>本地槽数量；-1=槽越界</td></tr>
 *   <tr><td>{@link #collectBlockDrop(int,int)}</td><td>{@code (II)I}</td>
 *       <td>把破块产物直接放进背包；返回实际放入数量，-1=该 state 不是方块，-2=背包未就绪</td></tr>
 *   <tr><td>{@link #materialNameOfState(int)}</td><td>{@code (I)Ljava/lang/String;}</td>
 *       <td>state → 方块名（破块掉落日志用）</td></tr>
 *   <tr><td>{@link #networkItemIdOfState(int)}</td><td>{@code (I)I}</td>
 *       <td>方块 state → 网络 item registry id（掉落物实体 Add Entity/Set Entity Data 用）</td></tr>
 *   <tr><td>{@link #inventorySummary()}</td><td>{@code ()Ljava/lang/String;}</td>
 *       <td>背包概览（进服/断线日志用）</td></tr>
 * </table>
 *
 * <p><b>线程模型</b>：C++ 连接线程与 Java tick 线程会并发调用；{@link PlayerInventoryImpl}
 * 的槽位方法全部 {@code synchronized}，因此这里不额外加锁，读到/写入的都是某一时刻的
 * 一致状态。
 *
 * <p><b>不伪造边界</b>：注册表（{@code BlockRegistry}）未挂载时 {@link #heldItemBlockState()}
 * 返回 0 并在 {@link #heldItemDebug()} 里写明原因 —— 调用方据此<b>明确拒绝放块</b>，
 * 绝不回退到"默认 stone"。{@link #networkItemId(int)} 对无法编码的 Material 返回 -1
 * 而不是 0（0 会被客户端显示成空槽 = 静默丢物品）。
 */
public final class InventoryBridge {

    private InventoryBridge() {
    }

    /** 自检开关（环境变量；默认关闭，默认运行不打印任何东西）。 */
    public static final String SELFTEST_ENV = "MCCHAJIAN_INVENTORY_SELFTEST";

    /**
     * 拾取路由诊断开关（环境变量；默认关闭 = 默认运行/热路径 0 输出）。
     *
     * <p>{@code MCCHAJIAN_PICKUP_TRACE=1} 时每次 {@code collectItem} upcall 打印
     * "哪个 entity_id 的背包被写 + 所有已登记背包的该材料总量"，用于多真实客户端
     * 验收贴背包数字；不参与任何逻辑判定，也不改变返回值。
     */
    public static final String PICKUP_TRACE_ENV = "MCCHAJIAN_PICKUP_TRACE";

    /** 拾取路由诊断是否开启（类初始化时读一次环境变量；默认 false）。 */
    private static final boolean PICKUP_TRACE = pickupTraceFromEnv();

    /**
     * 合成玩家（无连接、{@code entityId == 0}）的默认背包实例。
     *
     * <p><b>审计 P0 修复后的语义</b>：这里只允许 {@link #register(PlayerInventoryImpl)}
     * （entityId&lt;=0 的合成/兼容路径）写入；<b>真实连接玩家不再覆盖它</b>——
     * {@link #registerForPlayer(int, PlayerInventoryImpl)} 只写按 entity_id 隔离的表。
     * 这样 {@link #current()} 永远指向"合成玩家背包"，不会变成"最近登记玩家"，
     * 从根上消除"A 捡的物品进 B 背包 / 写离线玩家背包"的单例串台入口。
     */
    private static volatile PlayerInventoryImpl registered;

    /**
     * 登记合成玩家（{@code entityId<=0}）的默认背包（{@code McPlayer} 构造时调用一次）。
     *
     * <p>仅供 entityId=0 兼容路径使用；真实连接玩家走
     * {@link #registerForPlayer(int, PlayerInventoryImpl)}。
     *
     * @param inventory 新背包（{@code null} 视为注销）
     */
    public static void register(final PlayerInventoryImpl inventory) {
        registered = inventory;
    }

    /**
     * 合成玩家（{@code entityId=0}）的默认背包；未注册返回 {@code null}。
     *
     * <p><b>禁止</b>用于"由某玩家触发"的操作（拾取/放块/破块/同步）：那些路径必须用
     * {@link #inventoryOf(int)} 按 entity_id 路由，否则多玩家会串台。保留本方法只为
     * 合成玩家兼容与诊断（{@code McItem.ready()} / 自测探针）。
     */
    public static PlayerInventoryImpl current() {
        return registered;
    }

    /**
     * 按网络实体 id 登记的背包表（L-P2-04 多连接隔离；{@code McPlayer} 构造时写入，
     * 断线时由 {@code PlayerRegistry} 注销）。
     *
     * <p>语义：{@code entityId > 0} 的背包按实体 id 隔离（不同连接互不串台）；
     * 合成回退玩家（无连接、{@code entityId == 0}）仍走 {@link #registered} 默认实例。
     */
    private static final java.util.concurrent.ConcurrentHashMap<Integer, PlayerInventoryImpl>
            BY_ENTITY_ID = new java.util.concurrent.ConcurrentHashMap<>();

    /**
     * 按实体 id 登记真实玩家背包（{@code McPlayer} 构造时调用；{@code entityId <= 0}
     * 等价 {@link #register(PlayerInventoryImpl)}）。
     *
     * <p><b>不写 {@link #registered}</b>（审计 P0）：真实连接只进入隔离表；默认实例
     * 留给合成玩家。这样即便多连接先后进服，{@code current()} 也不会漂移到"最后进服者"。
     */
    public static void registerForPlayer(final int entityId, final PlayerInventoryImpl inventory) {
        if (entityId <= 0 || inventory == null) {
            register(inventory);
            return;
        }
        final Integer key = Integer.valueOf(entityId);
        for (;;) {
            final PlayerInventoryImpl previous = BY_ENTITY_ID.putIfAbsent(key, inventory);
            if (previous == null || previous == inventory) {
                return;
            }
            synchronized (previous) {
                if (BY_ENTITY_ID.replace(key, previous, inventory)) {
                    PlacementDebit.release(previous);
                    return;
                }
            }
        }
    }

    /**
     * 注销某实体 id 的背包（断线；重复注销幂等）。
     *
     * <p><b>审计 P0 / §1.10</b>：若 {@link #registered} 恰好指向被注销的实例（历史兼容
     * 路径或外部直接 {@link #register} 的情况），同步清空，**绝不留下指向离线玩家背包
     * 的悬垂引用**。真实连接不写 {@code registered}，所以正常情况下这里是 no-op。
     *
     * @param entityId 网络实体 id（{@code <=0} 视为注销默认实例）
     */
    public static void unregisterForPlayer(final int entityId) {
        if (entityId <= 0) {
            if (registered != null) {
                registered = null;
            }
            return;
        }
        final Integer key = Integer.valueOf(entityId);
        for (;;) {
            final PlayerInventoryImpl inventory = BY_ENTITY_ID.get(key);
            if (inventory == null) {
                return;
            }
            synchronized (inventory) {
                if (BY_ENTITY_ID.remove(key, inventory)) {
                    PlacementDebit.release(inventory);
                    if (registered == inventory) {
                        registered = null;
                    }
                    return;
                }
            }
        }
    }

    /**
     * 按实体 id 取背包：{@code entityId > 0} 查隔离表；{@code <= 0} 返回默认实例。
     *
     * <p><b>严格路由（审计 P0）</b>：entityId&gt;0 且未登记时返回 {@code null}，
     * 调用方必须明确拒绝（返回"未放入/未执行"）。<b>没有回退到默认实例</b>——
     * 旧实现的回退会把 A 连接的操作落到 B（或合成玩家）背包，是多连接串台入口。
     *
     * @return 该玩家的背包；未登记返回 {@code null}（绝不编造、绝不回退）
     */
    public static PlayerInventoryImpl inventoryOf(final int entityId) {
        if (entityId <= 0) {
            return registered;
        }
        return BY_ENTITY_ID.get(Integer.valueOf(entityId));
    }

    /** 当前已登记实体背包数（诊断/自检用）。 */
    public static int registeredPlayerCount() {
        return BY_ENTITY_ID.size();
    }

    /** 是否已有可用背包（C++ 侧快速判断，避免每次调用都读字符串）。 */
    public static int hasInventory() {
        return (registered != null) ? 1 : 0;
    }

    /** L-P2-04：该网络实体是否有可用背包（{@code >0} = 该 entity id 已登记）。 */
    public static int hasInventory(final int entityId) {
        return (inventoryOf(entityId) != null) ? 1 : 0;
    }

    // Fixed per-player ABI, in InventoryLayout local order. See native container_slots.h.
    private static final int CONTAINER_DESCRIPTOR_WIDTH = 6;
    private static final int CONTAINER_EDIT_WIDTH = 5;
    private static final int COMPONENT_PROTOTYPE = 0;
    private static final int COMPONENT_KNOWN = 1;
    private static final int COMPONENT_UNKNOWN = 2;
    private static final int OWNER_UNCHANGED = -1;
    private static final int OWNER_NONE = 0;
    private static final int OWNER_PLAYER = 1;
    private static final int OWNER_TOP = 2;
    private static final int OWNER_CURSOR = 3;
    private static final int EQUIPMENT_MASK = 0xff;
    private static final int STACKABLE = 0x100;
    private static final int EMPTY_BUCKET = 0x200;
    private static final int CUSTOM_PICKUP = 0x400;
    static final int GRINDABLE = 0x4000;
    private static final int BINDING_CURSE = 0x800;
    private static final int UNRELIABLE_SLOT = 0x1000;
    private static final int HAS_RAW_PATCH = 0x2000;

    /**
     * Synchronous upcall for a registered, real player. The native token is owned by the
     * calling thread and is valid only for this upcall. No network I/O may run under this lock.
     */
    public static boolean containerClick(final int entityId, final long transaction) {
        if (entityId <= 0 || transaction == 0) {
            return false;
        }
        final PlayerInventoryImpl inventory = inventoryOf(entityId);
        if (inventory == null) {
            return false;
        }
        ensureItemTables();
        synchronized (inventory) {
            if (inventoryOf(entityId) != inventory) {
                return false;
            }
            final ItemStack[] borrowed = inventory.snapshotContainerAliases();
            long committed = 0;
            try {
                final int playerLimit = inventory.getMaxStackSize();
                final ItemStack[] originals = new ItemStack[InventoryLayout.SIZE];
                final int[] descriptors = describeContainerItems(inventory, originals);
                final int[] edits = new int[InventoryLayout.SIZE * CONTAINER_EDIT_WIDTH];
                if (!prepareContainerClick(transaction, inventory.getHeldItemSlot(), playerLimit,
                                           descriptors, edits)) {
                    return false;
                }
                final ItemStack[] after = new ItemStack[InventoryLayout.SIZE];
                final long changed = prepareContainerItems(transaction, descriptors, originals, edits, after, playerLimit);
                if (changed < 0 || !inventory.unchangedContainerAliases(borrowed, changed)
                        || !commitContainerClick(transaction)) {
                    return false;
                }
                // CAS has published the native side. Only prevalidated reference stores remain.
                inventory.publishContainerItems(after, changed);
                committed = changed;
                return true;
            } finally {
                inventory.restoreContainerAliases(borrowed, committed);
            }
        }
    }

    /** 第 51 轮：运行时模组物品 id → 完整 id（native 容器 top 槽回写名字）；未知返回 null。 */
    public static String modItemName(final int runtimeId) {
        return ModItemRegistry.nameOf(runtimeId);
    }

    /** descriptors: [id,count,max,componentKind,identity,equipment|flags].
     * edits: [sourceOwner,sourceIndex,id,count,identity]; unchanged uses owner -1.
     * The native planner validates the original source (including top/cursor payload) and
     * fills every edit row before returning true. */
    private static native boolean prepareContainerClick(long transaction, int selectedHotbar,
                                                        int playerLimit, int[] descriptors,
                                                        int[] edits);

    /** The native revision CAS and cursor publication. True must return after publication. */
    private static native boolean commitContainerClick(long transaction);

    static native byte[] readMenu(int entity);
    static native boolean editMenu(int entity, byte[] expected, byte[] edits);
    static native boolean closeMenu(int entity, long generation);
    static native boolean openCustom(int entity, long generation, int type, byte[] title);
    static native boolean titleMenu(int entity, long generation, byte[] title);
    static native boolean propertyMenu(int entity, long generation, int id, int value);

    private static boolean observesDrag() {
        return org.bukkit.event.inventory.InventoryDragEvent.getHandlerList().getRegisteredListeners().length != 0;
    }

    private static long previewDrag(int entity, long transaction) {
        var inventory = inventoryOf(entity);
        if (inventory == null) return -1;
        ensureItemTables();
        synchronized (inventory) {
            if (inventoryOf(entity) != inventory) return -1;
            var frame = inventory.wireSnapshot(InventoryFrame.ALL, 0);
            long revision = java.nio.ByteBuffer.wrap(frame).getLong();
            final ItemStack[] borrowed = inventory.snapshotContainerAliases();
            try {
                int[] descriptors = describeContainerItems(inventory, new ItemStack[InventoryLayout.SIZE]);
                int[] edits = new int[InventoryLayout.SIZE * CONTAINER_EDIT_WIDTH];
                return prepareContainerClick(transaction, inventory.getHeldItemSlot(),
                        inventory.getMaxStackSize(), descriptors, edits) ? revision : -1;
            } finally {
                inventory.restoreContainerAliases(borrowed, 0);
            }
        }
    }

    private static byte[] beforeMenuDrag(int entity, int window, int state, int kind, int remaining,
                                         int[] changes, long revision) {
        return MenuActions.drag(entity, window, state, kind, remaining, changes, revision);
    }

    private static boolean observesOpen() { return PlayerMenus.observesOpen(); }
    private static byte[] beforeMenuOpen(int entity, byte[] proposal) {
        return PlayerMenus.beforeOpen(entity, proposal);
    }
    private static void finishMenuOpen(int entity, long generation, boolean success) {
        PlayerMenus.finishOpen(entity, generation, success);
    }

    private static byte[] readCustom(int entity, long previous) {
        var top = PlayerMenus.attached(entity);
        return top == null ? null : top.snapshot(previous);
    }

    private static boolean editCustom(int entity, long revision, byte[] edits) {
        var top = PlayerMenus.attached(entity);
        return top != null && top.commit(revision, edits);
    }

    private static void closeCustom(int entity) { PlayerMenus.detach(entity); }

    private static byte[] readMerchant(int entity, long previous, byte[] inputs) throws java.io.IOException {
        return TradeMenu.read(entity, previous, inputs);
    }
    private static void closeMerchant(int entity) { TradeMenu.detach(entity); }
    private static boolean selectTrade(int entity, int index) { return TradeMenu.select(entity, index); }
    private static boolean selectBeacon(int entity, long generation, int primary, int secondary) {
        return BeaconMenu.select(entity, generation, primary, secondary);
    }
    static native boolean settleBeacon(int entity, byte[] menu, long instance, byte[] before, byte[] next, boolean pay);
    static native boolean exchange(int entity, byte[] expected, byte[] edits, Object plan, int experience);
    private static boolean commitTrade(Object plan) { return ((TradePlan) plan).commit(); }

    private static boolean clickCustom(int entity, long transaction) {
        var inventory = inventoryOf(entity);
        var top = PlayerMenus.attached(entity);
        if (inventory == null || top == null) return false;
        synchronized (inventory) {
            synchronized (top) {
                return PlayerMenus.attached(entity) == top && containerClick(entity, transaction);
            }
        }
    }

    private static long beforeMenuClick(int entity, int window, int state, int slot, int button, int mode) {
        return PlayerMenus.beforeClick(entity, window, state, slot, button, mode);
    }

    private static void beforeMenuClose(int entity, int window) {
        PlayerMenus.beforeClose(entity, window);
    }

    private static EnderChestInventory ender(final int id) {
        var player = com.mcchajian.rt.player.PlayerRegistry.get(id);
        return player == null ? null : player.personalStorage();
    }

    private static byte[] openEnder(int id, int x, int y, int z) {
        var chest = ender(id);
        return chest == null ? null : chest.open(x, y, z);
    }

    private static byte[] readEnder(int id, long previous) {
        var chest = ender(id);
        return chest == null ? null : chest.snapshot(previous);
    }

    private static void closeEnder(int id) {
        var chest = ender(id);
        if (chest != null) chest.close();
    }

    private static boolean editEnder(int id, long revision, byte[] edits) {
        var chest = ender(id);
        return chest != null && chest.commit(revision, edits);
    }

    private static boolean clickEnder(int id, long token) {
        var inventory = inventoryOf(id);
        var chest = ender(id);
        if (inventory == null || chest == null) return false;
        // Use the same order as checkpoint publication. Retain both monitors
        // through the final top revision check and the bottom-slot publication.
        synchronized (inventory) {
            synchronized (chest) {
                return containerClick(id, token);
            }
        }
    }

    // Available only while the prepared transaction still owns its immutable source snapshot.
    private static native byte[] readContainerTopPayload(long transaction, int slot, int itemId, int identity);

    // Native container snapshots use a fixed big-endian header followed by the wire patch.
    private static byte[] encodeStoredStack(final String id, final int count, final byte[] payload) {
        final ContainerStackCodec.Encoded encoded;
        try {
            encoded = ContainerStackCodec.encode(id, count, payload);
        } catch (IllegalArgumentException unsupported) {
            return null;
        }
        final byte[] patch = encoded.wirePatch();
        final byte[] result = new byte[6 + patch.length];
        final int item = encoded.itemId();
        if (item <= 0 || item > 0xffff) return null; // stored-window header uses an unsigned short
        final int traits = encoded.traits();
        result[0] = (byte) (item >>> 8);
        result[1] = (byte) item;
        result[2] = (byte) encoded.maxStackSize();
        result[3] = (byte) (traits >>> 8);
        result[4] = (byte) traits;
        result[5] = 0;
        System.arraycopy(patch, 0, result, 6, patch.length);
        return result;
    }

    // Called re-entrantly by the native planner under this inventory's monitor. Never
    // reconstruct a clicked player stack from the client's prediction or a registry id.
    private static byte[] playerMenuPayload(int entityId, int index) {
        var inventory = inventoryOf(entityId);
        if (inventory == null || !Thread.holdsLock(inventory) || index < 0 || index >= inventory.getSize()
                || !inventory.isContainerItemReliable(index)) return null;
        return ContainerStackCodec.encodeDiskStack(inventory.internalItem(index));
    }

    private static byte[] playerPotionPayload(int entityId, int index, int id) {
        PlayerInventoryImpl inventory = inventoryOf(entityId);
        if (inventory == null || !Thread.holdsLock(inventory) || index < 0 || index >= InventoryLayout.SIZE
                || !inventory.isContainerItemReliable(index)) return null;
        ItemStack stack = inventory.internalItem(index);
        if (stack == null || stack.getAmount() != 1 || stack.getMaxStackSize() != 1
                || ItemRegistryIds.idOf(stack.getType()) != id || !isPotion(stack.getType())) return null;
        return ContainerStackCodec.encodeDiskStack(stack);
    }

    private static boolean isPotion(Material type) {
        return type == Material.POTION || type == Material.SPLASH_POTION || type == Material.LINGERING_POTION;
    }

    // Only the connected player's creative-mode handler passes delimited
    // patches here. Validate the entire stack before any event or mutation.
    private static int setCreativePatch(int entityId, int menuSlot, int count, int itemId, byte[] patch) {
        PlayerInventoryImpl inventory = inventoryOf(entityId);
        if (inventory == null) return CREATIVE_SET_NO_INVENTORY;
        ensureItemTables();
        if (itemId <= 0 || itemId >= itemMaterials.length) return CREATIVE_SET_BAD_ITEM;
        try {
            int slot = InventoryLayout.localSlotOf(menuSlot);
            ItemStack stack = CreativeStackCodec.decode(itemMaterials[itemId], count, patch);
            if (MenuActions.observesCreative()) return MenuActions.creative(entityId, menuSlot, stack);
            synchronized (inventory) {
                if (inventoryOf(entityId) != inventory || !inventory.isContainerItemReliable(slot)) {
                    return CREATIVE_SET_BAD_SLOT;
                }
                inventory.setInternalItem(slot, stack);
            }
            return CREATIVE_SET_APPLIED;
        } catch (IllegalArgumentException invalid) {
            return CREATIVE_SET_BAD_ITEM;
        }
    }

    // No partial insertion: the native caller drops the complete cursor if storage is full.
    private static boolean returnMenuCursor(int entityId, String id, int count, byte[] payload) {
        PlayerInventoryImpl inventory = inventoryOf(entityId);
        if (inventory == null) return false;
        ItemStack stack = ContainerStackCodec.decodeDiskStack(id, count, payload);
        synchronized (inventory) {
            if (inventoryOf(entityId) != inventory) return false;
            return inventory.returnMenuItem(stack);
        }
    }

    private static String storedPrototypeId(final int id) {
        if (ModItemRegistry.isRuntimeId(id)) {
            final String modId = ModItemRegistry.nameOf(id);
            if (modId != null) {
                return modId;
            }
        }
        ensureItemTables();
        if (id <= 0 || id >= itemMaterials.length || itemMaterials[id] == null) return null;
        return itemMaterials[id].getKey().toString();
    }

    private static int[] describeContainerItems(final PlayerInventoryImpl inventory,
                                                final ItemStack[] originals) {
        final int[] descriptors = new int[InventoryLayout.SIZE * CONTAINER_DESCRIPTOR_WIDTH];
        final ItemMetaImpl[] effective = new ItemMetaImpl[InventoryLayout.SIZE];
        for (int slot = 0; slot < InventoryLayout.SIZE; slot++) {
            final int row = slot * CONTAINER_DESCRIPTOR_WIDTH;
            final ItemStack stack = inventory.internalItem(slot);
            if (!inventory.isContainerItemReliable(slot)) {
                // An alias may run arbitrary overrides or change outside the monitor, even
                // from an empty amount. Publish only the explicit unavailable-slot marker.
                markUnknown(descriptors, row);
                continue;
            }
            if (stack == null || stack.isEmpty()) {
                continue;
            }
            // 第 51 轮（B3-4b）：模组物品也参与容器点击事务（此前一律 unknown → 模组
            // 物品在合成格/熔炉输入/箱子里无法拿起/放下）。运行时 item id 作为 descriptor
            // item_id；prototype-only（空组件 patch）。
            if (stack.isModItem()) {
                final int modId = stack.getModItemRuntimeId() > 0
                        ? stack.getModItemRuntimeId()
                        : ModItemRegistry.runtimeIdFor(stack.getModItemId());
                final int modMax = stack.getMaxStackSize();
                if (modId <= 0 || modMax <= 0 || stack.getClass() != ItemStack.class) {
                    markUnknown(descriptors, row);
                    continue;
                }
                descriptors[row] = modId;
                descriptors[row + 1] = stack.getAmount();
                descriptors[row + 2] = modMax;
                descriptors[row + 3] = COMPONENT_PROTOTYPE;
                descriptors[row + 5] = modMax > 1 ? STACKABLE : 0;
                originals[slot] = stack;
                continue;
            }
            final Material material = stack.getType();
            final int id = ItemRegistryIds.idOf(material);
            final int prototype = ItemComponentDefaults.indexOf(material);
            final int max = stack.getMaxStackSize();
            if (id <= 0 || prototype < 0 || max <= 0 || stack.getClass() != ItemStack.class) {
                markUnknown(descriptors, row);
                continue;
            }
            descriptors[row] = id;
            descriptors[row + 1] = stack.getAmount();
            descriptors[row + 2] = max;
            descriptors[row + 3] = COMPONENT_PROTOTYPE;
            int flags = containerEquipment(material, prototype);
            if (ItemComponentDefaults.has(prototype, ItemComponentCodec.MAX_DAMAGE)) flags |= GRINDABLE;
            if (max > 1 && (!ItemComponentDefaults.has(prototype, ItemComponentCodec.MAX_DAMAGE)
                    || stack.getDurability() == 0)) {
                flags |= STACKABLE;
            }
            if (material == Material.BUCKET) {
                flags |= EMPTY_BUCKET;
            }
            if (stack.hasData(DataComponentTypes.BUNDLE_CONTENTS)) {
                flags |= CUSTOM_PICKUP;
            }
            if (stack.hasItemMeta()) {
                flags |= HAS_RAW_PATCH;
                final ItemMetaImpl normalized = (ItemMetaImpl) stack.getItemMeta();
                if (normalized.isUnbreakable()) flags &= ~GRINDABLE;
                if (normalized.hasEnchants() || normalized.storedEnchantments != null) flags |= GRINDABLE;
                if (normalized.hasEnchant(Enchantment.BINDING_CURSE)) {
                    flags |= BINDING_CURSE;
                }
                normalizeContainerPatch(normalized, prototype);
                if (!normalized.isEmpty()) {
                    // The one cross-owner exception is an unstackable, non-default potion.
                    // It cannot be consumed by a merge, and playerPotionPayload round-trips
                    // its original, unnormalized patch before either inventory is changed.
                    if (isPotion(material) && normalized.potionContents != null && max == 1
                            && stack.getAmount() == 1) flags &= ~HAS_RAW_PATCH;
                    descriptors[row + 3] = COMPONENT_KNOWN;
                    int identity = slot + 1;
                    for (int prior = 0; prior < slot; prior++) {
                        if (effective[prior] != null
                                && descriptors[prior * CONTAINER_DESCRIPTOR_WIDTH] == id
                                && equalContainerPatches(effective[prior], normalized)) {
                            identity = descriptors[prior * CONTAINER_DESCRIPTOR_WIDTH + 4];
                            break;
                        }
                    }
                    effective[slot] = normalized;
                    descriptors[row + 4] = identity;
                }
            }
            descriptors[row + 5] = flags;
            originals[slot] = stack;
        }
        return descriptors;
    }

    private static void markUnknown(final int[] descriptors, final int row) {
        descriptors[row + 3] = COMPONENT_UNKNOWN;
        descriptors[row + 5] = UNRELIABLE_SLOT;
    }

    private static final int[] CONTAINER_PATCH_TYPES = {
        ItemComponentCodec.CUSTOM_DATA, ItemComponentCodec.MAX_STACK_SIZE, ItemComponentCodec.DAMAGE,
        ItemComponentCodec.UNBREAKABLE, ItemComponentCodec.CUSTOM_NAME, ItemComponentCodec.ITEM_NAME,
        ItemComponentCodec.LORE, ItemComponentCodec.ENCHANTMENTS, ItemComponentCodec.CUSTOM_MODEL_DATA,
        ItemComponentCodec.REPAIR_COST, ItemComponentCodec.ENCHANTMENT_GLINT_OVERRIDE,
        ItemComponentCodec.INTANGIBLE_PROJECTILE, ItemComponentCodec.STORED_ENCHANTMENTS,
        ItemComponentCodec.CHARGED_PROJECTILES, ItemComponentCodec.POTION_CONTENTS,
        ItemComponentCodec.CONTAINER
    };

    private static void normalizeContainerPatch(final ItemMetaImpl patch, final int prototype) {
        for (final int type : CONTAINER_PATCH_TYPES) {
            final Object value = patch.runtimeDataComponent(type);
            if (value == null) {
                continue;
            }
            if (ItemComponentDefaults.isImplemented(prototype, type)
                    && Objects.equals(value, ItemComponentDefaults.value(prototype, type))) {
                patch.runtimeSetDataComponent(type, null);
            }
        }
        if (patch.customData != null && patch.customData.isEmpty()) {
            patch.customData = null;
        }
        if (patch.lore != null && patch.lore.isEmpty()
                && ItemComponentDefaults.isImplemented(prototype, ItemComponentCodec.LORE)) {
            patch.lore = null;
        }
        if (patch.enchantments != null && patch.enchantments.isEmpty()
                && ItemComponentDefaults.isImplemented(prototype, ItemComponentCodec.ENCHANTMENTS)) {
            patch.enchantments = null;
        }
    }

    private static boolean equalContainerPatches(final ItemMetaImpl a, final ItemMetaImpl b) {
        // Compare runtime values, without the codec's lossy int-to-float custom_model_data
        // conversion or a hash collision. In particular, numerically equal boxed ints can
        // have different references.
        for (final int type : CONTAINER_PATCH_TYPES) {
            if (type == ItemComponentCodec.CUSTOM_DATA) {
                if (!equalContainerNbt(a.customData, b.customData)) {
                    return false;
                }
            } else if (!Objects.equals(a.runtimeDataComponent(type), b.runtimeDataComponent(type))) {
                return false;
            }
        }
        return true;
    }

    private static boolean equalContainerNbt(final Nbt.Tag a, final Nbt.Tag b) {
        if (a == b) {
            return true;
        }
        if (a == null || b == null || a.id() != b.id()) {
            return false;
        }
        if (a instanceof Nbt.CompoundTag ca && b instanceof Nbt.CompoundTag cb) {
            if (ca.entries().size() != cb.entries().size()) {
                return false;
            }
            for (final var entry : ca.entries().entrySet()) {
                if (!equalContainerNbt(entry.getValue(), cb.get(entry.getKey()))) {
                    return false;
                }
            }
            return true;
        }
        if (a instanceof Nbt.ListTag la && b instanceof Nbt.ListTag lb) {
            if (la.elementId() != lb.elementId() || la.values().size() != lb.values().size()) {
                return false;
            }
            for (int i = 0; i < la.values().size(); i++) {
                if (!equalContainerNbt(la.values().get(i), lb.values().get(i))) {
                    return false;
                }
            }
            return true;
        }
        return java.util.Arrays.equals(Nbt.toBytes(a), Nbt.toBytes(b));
    }

    /** Values match container_slots::Equipment. The prototype table supplies component
     * presence, while the runtime currently lacks the equippable value codec. */
    private static int containerEquipment(final Material material, final int prototype) {
        if (!ItemComponentDefaults.has(prototype, 32)) {
            return 0;
        }
        final String name = material.name();
        if (name.endsWith("_HELMET") || name.endsWith("_HEAD") || name.endsWith("_SKULL")
                || material == Material.CARVED_PUMPKIN) {
            return 1;
        }
        if (name.endsWith("_CHESTPLATE") || material == Material.ELYTRA) {
            return 2;
        }
        if (name.endsWith("_LEGGINGS")) {
            return 3;
        }
        if (name.endsWith("_BOOTS")) {
            return 4;
        }
        return material == Material.SHIELD ? 5 : 0;
    }

    private static long prepareContainerItems(final long transaction, final int[] descriptors,
                                              final ItemStack[] originals,
                                              final int[] edits, final ItemStack[] after,
                                              final int playerLimit) {
        long changed = 0L;
        for (int slot = 0; slot < InventoryLayout.SIZE; slot++) {
            final int edit = slot * CONTAINER_EDIT_WIDTH;
            final int owner = edits[edit];
            if (owner == OWNER_UNCHANGED) {
                continue;
            }
            final int target = slot * CONTAINER_DESCRIPTOR_WIDTH;
            if (descriptors[target + 3] == COMPONENT_UNKNOWN) {
                return -1L;
            }
            final int index = edits[edit + 1];
            final int id = edits[edit + 2];
            final int count = edits[edit + 3];
            final int identity = edits[edit + 4];
            changed |= 1L << slot;
            if (owner == OWNER_NONE) {
                if (index != 0 || id != 0 || count != 0 || identity != 0 || originals[slot] == null) {
                    return -1L;
                }
                continue;
            }
            if (id <= 0 || count <= 0 || count > playerLimit) {
                return -1L;
            }
            final ItemStack replacement;
            final int equipment;
            if (owner == OWNER_PLAYER) {
                if (index < 0 || index >= originals.length) {
                    return -1L;
                }
                final int source = index * CONTAINER_DESCRIPTOR_WIDTH;
                if (originals[index] == null || descriptors[source] != id
                        || descriptors[source + 3] == COMPONENT_UNKNOWN
                        || descriptors[source + 4] != identity) {
                    return -1L;
                }
                final ItemStack original = originals[index];
                if (original.isModItem()) {
                    final String modId = original.getModItemId();
                    final int origRuntime = original.getModItemRuntimeId() > 0
                            ? original.getModItemRuntimeId() : ModItemRegistry.runtimeIdFor(modId);
                    if (origRuntime != id) {
                        return -1L;
                    }
                    replacement = ItemStack.modItem(modId, id, count);
                } else {
                    replacement = new ItemStack(original.getType(), count);
                    if (original.hasItemMeta()) {
                        final ItemMetaImpl meta = (ItemMetaImpl) original.getItemMeta();
                        replacement.setItemMeta(meta);
                    }
                }
                equipment = descriptors[source + 5] & EQUIPMENT_MASK;
            } else if (owner == OWNER_TOP || owner == OWNER_CURSOR) {
                if (owner == OWNER_TOP ? index < 0 || index >= 54 : index != 0) {
                    return -1L;
                }
                final Material material = id < itemMaterials.length ? itemMaterials[id] : null;
                if (material == null) {
                    // 第 51 轮：运行时模组物品（prototype-only，无组件）进出顶槽/光标。
                    final String modId = ModItemRegistry.nameOf(id);
                    if (modId == null || identity != 0) {
                        return -1L;
                    }
                    replacement = ItemStack.modItem(modId, id, count);
                    equipment = 0;
                } else {
                    final int prototype = ItemComponentDefaults.indexOf(material);
                    if (prototype < 0) {
                        return -1L;
                    }
                    if (identity == 0) {
                        replacement = new ItemStack(material, count);
                    } else {
                        if (identity < 0) return -1L;
                        final byte[] payload = readContainerTopPayload(transaction,
                                owner == OWNER_CURSOR ? -1 : index, id, identity);
                        if (payload == null) {
                            return -1L;
                        }
                        try {
                            replacement = ContainerStackCodec.decodeDiskStack(material.getKey().toString(), count, payload);
                        } catch (final IllegalArgumentException incompatible) {
                            return -1L;
                        }
                    }
                    equipment = ContainerStackCodec.prototypeEquipment(id);
                }
            } else {
                return -1L;
            }
            if (count > replacement.getMaxStackSize()
                    || (slot >= InventoryLayout.SLOT_BOOTS && slot <= InventoryLayout.SLOT_HELMET
                    && (count != 1 || equipment != InventoryLayout.SLOT_HELMET - slot + 1))) {
                return -1L;
            }
            after[slot] = replacement;
        }
        return changed;
    }

    private static byte[] craftingResultPayload(String item, int count, byte[] source, byte[] components) {
        return RecipeComponents.apply(item, count, source, components);
    }

    // ==================================================================
    // 锻造台：盔甲纹饰组件
    // ==================================================================

    /**
     * 把 {@code minecraft:trim} 组件写进盔甲栈的磁盘组件（task-224 固定接口）。
     *
     * <p>锻造不改变物品 id，所以这是对现有栈的组件补丁，不是物品变换。返回的字节是完整的
     * 替换用磁盘 payload（其余组件原样保留），由调用方原子地替换基座槽位的组件。
     *
     * @param baseId   基座物品 id（{@code minecraft:iron_chestplate}）
     * @param payload  当前磁盘组件 payload（无组件传 null 或空数组）
     * @param material {@code trim_material} 线缆表零基索引（0..10）
     * @param pattern  {@code trim_pattern} 线缆表零基索引（0..17）
     * @return 非空 = 新的磁盘组件补丁；空数组 = 同纹饰（无操作，不消耗）；{@code null} = 拒绝
     */
    public static byte[] smithingTrimPayload(final String baseId, final byte[] payload,
                                            final int material, final int pattern) {
        return SmithingTrim.smithingTrimPayload(baseId, payload, material, pattern);
    }

    // ------------------------------------------------------------------
    //  B1b：附魔台回调（native EnchantingWindow 同步调用；见 EnchantingRules）
    // ------------------------------------------------------------------

    /**
     * 附魔台报价回调：返回 9 个 int：{cost0,clue0,level0, cost1,clue1,level1, cost2,clue2,level2}；
     * clue = 附魔线缆注册表 id（-1 无报价），cost=0 表示无报价。
     */
    public static int[] enchantingOffers(final int entityId, final int itemId, final byte[] payload,
                                         final long seed, final int power) {
        try {
            return EnchantingRules.offers(itemId, payload, power, seed);
        } catch (final RuntimeException | LinkageError failure) {
            System.err.println("[enchanting] offers failed: " + failure);
            return new int[] {0, -1, -1, 0, -1, -1, 0, -1, -1};
        }
    }

    /**
     * 附魔台按钮应用回调：返回 5 字节头 + 新物品 payload（头 = BE32 结果物品 id + u8 是否消耗青金石）；
     * 返回 null = 拒绝（等级/经验不足、非可附魔物品、附魔列表为空、编码失败）。
     */
    public static byte[] enchantingApply(final int entityId, final int slot, final int itemId,
                                         final byte[] payload, final long seed, final int cost) {
        try {
            return EnchantingRules.apply(entityId, slot, itemId, payload, seed, cost);
        } catch (final RuntimeException | LinkageError failure) {
            System.err.println("[enchanting] apply failed: " + failure);
            return null;
        }
    }

    /**
     * B1c：药水物品的 `potion_contents` → 真实基础药水效果列表
     * （{@code PotionType.getPotionEffects()}，无 potion_contents 返回空列表）。供
     * {@code Bootstrap.networkPlayerUseItem} 的饮用路径使用。
     */
    public static java.util.List<org.bukkit.potion.PotionEffect> potionEffects(
            final ItemStack held) {
        try {
            final org.bukkit.inventory.meta.ItemMeta meta = held == null ? null : held.getItemMeta();
            if (!(meta instanceof ItemMetaImpl impl) || impl.potionContents == null) {
                return java.util.List.of();
            }
            final org.bukkit.potion.PotionType potion = impl.potionContents.potion();
            return potion == null ? java.util.List.of() : potion.getPotionEffects();
        } catch (final RuntimeException | LinkageError failure) {
            System.err.println("[play] potionEffects failed: " + failure);
            return java.util.List.of();
        }
    }

    // ------------------------------------------------------------------
    //  B1b：铁砧回调（native AnvilWindow 同步调用；见 AnvilRules）
    // ------------------------------------------------------------------

    /**
     * 铁砧求值回调：返回 13 字节头 + 结果 payload
     * （BE32 结果物品 id / BE32 cost / BE32 右槽消耗数 / u8 flags；无结果 item=0,cost=-1）。
     */
    public static byte[] anvilEvaluate(final int leftId, final byte[] leftPayload,
                                       final int rightId, final byte[] rightPayload,
                                       final int rightCount, final String rename,
                                       final boolean hasName, final boolean creative) {
        try {
            return AnvilRules.evaluate(leftId, leftPayload, rightId, rightPayload, rightCount,
                    rename, hasName, creative);
        } catch (final RuntimeException | LinkageError failure) {
            System.err.println("[anvil] evaluate failed: " + failure);
            return null;
        }
    }

    /** Header cost holds the sum of removed enchantment costs, never a level debit. */
    public static byte[] grindstoneEvaluate(final int leftId, final byte[] leftPayload,
                                            final int rightId, final byte[] rightPayload,
                                            final int rightCount) {
        try {
            return GrindstoneRules.evaluate(leftId, leftPayload, rightId, rightPayload, rightCount);
        } catch (final RuntimeException | LinkageError failure) {
            System.err.println("[grindstone] evaluate failed: " + failure);
            return null;
        }
    }

    /** 铁砧取走结果前的等级检查（创造或 level >= cost）。 */
    public static boolean anvilCanTake(final int entityId, final int cost) {
        try {
            return AnvilRules.canTake(entityId, cost);
        } catch (final RuntimeException | LinkageError failure) {
            return false;
        }
    }

    /** 铁砧取走结果：扣等级（非创造）。 */
    public static boolean anvilTake(final int entityId, final int cost) {
        try {
            return AnvilRules.take(entityId, cost);
        } catch (final RuntimeException | LinkageError failure) {
            return false;
        }
    }

    /** {@code trim_material} 线缆表长度（11）。 */
    public static int smithingTrimMaterialCount() {
        return SmithingTrim.materialCount();
    }

    /** {@code trim_pattern} 线缆表长度（18）。 */
    public static int smithingTrimPatternCount() {
        return SmithingTrim.patternCount();
    }

    // ==================================================================
    // 放块：主手装备
    // ==================================================================

    /**
     * 主手物品可放置方块的真实 default state（经 C++ 注册表镜像，0 JNI）。
     *
     * @return 方块 default state（&gt;0）；0 = <b>不能放置</b>：空手 / 非方块物品 /
     *         背包未登记 / 注册表未挂载。0 时调用方必须明确拒绝放块并记录
     *         {@link #heldItemDebug()}。
     */
    public static int heldItemBlockState() {
        return heldItemBlockState(0);
    }

    /**
     * L-P2-04：该网络实体自己的主手可放置方块 state（{@code entityId<=0} = 默认背包）。
     *
     * @param entityId 网络实体 id
     * @return 方块 default state（&gt;0）；0 = 不能放置/该玩家背包未登记
     */
    public static int heldItemBlockState(final int entityId) {
        return placementState(entityId, false);
    }

    private static int offhandBlockState(int entityId) {
        return placementState(entityId, true);
    }

    private static int placementState(int entityId, boolean offhand) {
        final PlayerInventoryImpl inventory = inventoryOf(entityId);
        if (inventory == null) {
            return 0;
        }
        // 审计 #2：主手槽的真实引用在锁外读 type/amount 同样有竞态；读快照必须在同一把锁内。
        synchronized (inventory) {
            final ItemStack stack = inventory.internalItem(offhand ? InventoryLayout.SLOT_OFFHAND : inventory.getHeldItemSlot());
            if (stack == null || stack.isEmpty()) {
                return 0;
            }
            if (stack.isModItem()) {
                if (offhand) return 0;
                // 模组方块物品：主手可放置的 state 来自运行时方块表（镜像时记录的 default state；
                // 模组方块目前无属性，统一 default state）。
                return com.mcchajian.rt.mixin.RealShadowRuntime
                        .runtimeBlockDefaultState(stack.getModItemId());
            }
            final Material type = stack.getType();
            if (type == null || type == Material.AIR) {
                return 0;
            }
            if (!BlockRegistry.hasTable() || !BlockRegistry.hasDefaultTable()) {
                return 0;
            }
            final int blockIndex = BlockRegistry.blockIndexOf(type);
            if (blockIndex < 0) {
                return 0;
            }
            return BlockRegistry.defaultState(blockIndex);
        }
    }

    /** 主手物品的方块 blockIndex（C++ 注册表的方块序号）；-1 = 不是方块/无物品/注册表未挂载。 */
    public static int heldItemBlockIndex() {
        return heldItemBlockIndex(0);
    }

    /** L-P2-04：该网络实体自己的主手方块 blockIndex；-1 = 非方块/无物品/背包未登记。 */
    public static int heldItemBlockIndex(final int entityId) {
        final PlayerInventoryImpl inventory = inventoryOf(entityId);
        if (inventory == null) {
            return -1;
        }
        synchronized (inventory) {
            final ItemStack stack = inventory.internalItem(inventory.getHeldItemSlot());
            if (stack == null || stack.isEmpty()) {
                return -1;
            }
            if (stack.isModItem()) {
                return com.mcchajian.rt.mixin.RealShadowRuntime
                        .runtimeBlockIndex(stack.getModItemId());
            }
            final Material type = stack.getType();
            if (type == null || type == Material.AIR || !BlockRegistry.hasTable()) {
                return -1;
            }
            return BlockRegistry.blockIndexOf(type);
        }
    }

    /**
     * 主手物品日志文本（ASCII；放块/拒绝日志用，避免 C++ 侧再拼一堆判断）。
     *
     * <p>形态：{@code slot=0 STONE x64 state=1} / {@code slot=0 empty(空手)}
     * / {@code slot=0 IRON_PICKAXE x1 non-block(不可放置)} / 注册表未挂载原因。
     */
    public static String heldItemDebug() {
        return heldItemDebug(0);
    }

    /** L-P2-04：该网络实体自己的主手日志文本（拒绝放块日志用）。 */
    public static String heldItemDebug(final int entityId) {
        final PlayerInventoryImpl inventory = inventoryOf(entityId);
        if (inventory == null) {
            return "inventory=<not registered>";
        }
        synchronized (inventory) {
            final int held = inventory.getHeldItemSlot();
            final ItemStack stack = inventory.internalItem(inventory.getHeldItemSlot());
            if (stack == null || stack.isEmpty()) {
                return "slot=" + held + " empty(空手)";
            }
            if (stack.isModItem()) {
                final int state = com.mcchajian.rt.mixin.RealShadowRuntime
                        .runtimeBlockDefaultState(stack.getModItemId());
                return "slot=" + held + " mod:" + stack.getModItemId() + " x"
                        + stack.getAmount() + (state > 0 ? " state=" + state
                                : " non-block(不可放置)");
            }
            final Material type = stack.getType();
            final String base = "slot=" + held + " " + type + " x" + stack.getAmount();
            if (type == null || type == Material.AIR) {
                return base + " air(不可放置)";
            }
            if (!BlockRegistry.hasTable() || !BlockRegistry.hasDefaultTable()) {
                return base + " registry=<not attached: 无法解析方块 state>";
            }
            final int blockIndex = BlockRegistry.blockIndexOf(type);
            if (blockIndex < 0) {
                return base + " non-block(不可放置)";
            }
            return base + " state=" + BlockRegistry.defaultState(blockIndex);
        }
    }

    // ==================================================================
    // 放块：hotbar 选择（客户端 Serverbound Set Carried Item 0x34）
    // ==================================================================

    /** 当前 hotbar 索引（0..8）；背包未登记返回 -1。 */
    public static int heldSlot() {
        return heldSlot(0);
    }

    /** L-P2-04：该网络实体自己的 hotbar 索引（0..8）；背包未登记返回 -1。 */
    public static int heldSlot(final int entityId) {
        final PlayerInventoryImpl inventory = inventoryOf(entityId);
        return (inventory == null) ? -1 : inventory.getHeldItemSlot();
    }

    /**
     * 设置 hotbar 索引（客户端切槽）。
     *
     * @param slot 0..8
     * @return 1 = 接受；0 = 越界/非法（保持原值，不伪造）
     */
    public static int setHeldSlot(final int slot) {
        return setHeldSlot(0, slot);
    }

    /** L-P2-04：按网络实体 id 设置该玩家自己的 hotbar 索引（1 = 接受，0 = 越界/未登记）。 */
    public static int setHeldSlot(final int entityId, final int slot) {
        final PlayerInventoryImpl inventory = inventoryOf(entityId);
        if (inventory == null) {
            return 0;
        }
        if (slot < 0 || slot >= InventoryLayout.HOTBAR_SIZE) {
            return 0;
        }
        inventory.setHeldItemSlot(slot);
        return 1;
    }

    // ==================================================================
    // 放块：消耗
    // ==================================================================

    /**
     * 放置成功后扣减主手物品数量（生存语义；本运行时网络放块统一扣减，见
     * {@code acceptor.cpp} 说明：当前 Join Game 写 creative，但放块消耗按任务判据统一执行）。
     *
     * @param amount 扣减数量（&gt;0）
     * @return 剩余数量（0 = 已用完、槽已清空）；-1 = 主手没有物品（不改动）
     */
    public static int consumeHeldItem(final int amount) {
        return consumeHeldItem(0, amount);
    }

    /** L-P2-04：扣该网络实体自己主手的物品数量；返回剩余数量，-1 = 无物品/背包未登记。 */
    public static int consumeHeldItem(final int entityId, final int amount) {
        final PlayerInventoryImpl inventory = inventoryOf(entityId);
        if (inventory == null) {
            return -1;
        }
        // 审计 #2：读数量/递减/判空必须在 PlayerInventoryImpl 的同一把锁内完成。
        return inventory.consumeMainHand(amount);
    }

    // ==================================================================
    // 放块事务：解析主手方块 state + 扣 1（原子）
    //
    // 为什么合成一个 JNI 调用（审计 #3）：
    //   旧实现「先写 store/广播，再 consume」—— JNI 失败或主手被并发清空时方块已落地、
    //   物品没扣 = 无限免费放块。现在 native 侧流程是：
    //     ① 校验交互目标 → ② placeHeldBlock()（**原子**：读主手 + 解析 state + 扣 1）
    //     → ③ 扣成功才写 store → ④ 写失败则由 ② 返回的 slot/state 调 rollbackHeldBlock() 退还。
    //   ② 返回 0 = 不能放置（空手/非方块/注册表未挂载/JNI 不可用），此时 native 明确拒绝，
    //   store 一个字节都不写。
    // ==================================================================

    /** placeHeldBlock 打包字段：state 占低 16 位（注册表 state 上限 29671）。 */
    public static final int PLACE_STATE_BITS = 16;
    /** placeHeldBlock 打包字段：剩余数量占 16..27 位（最多 4095，超出截断仅影响日志）。 */
    public static final int PLACE_REMAINING_SHIFT = 16;
    /** placeHeldBlock 打包字段：数量掩码。 */
    public static final int PLACE_REMAINING_MASK = 0xFFF;
    /** placeHeldBlock 打包字段：被消耗的本地槽占 28..33 位（0..40）。 */
    public static final int PLACE_SLOT_SHIFT = 28;
    /** placeHeldBlock 打包字段：槽掩码。 */
    public static final int PLACE_SLOT_MASK = 0x3F;
    /**
     * placeHeldBlock 打包字段：主手物品**网络 item registry id** 占 34..49 位（P1-14）。
     *
     * <p>用途：网络放块的 {@code EV_BLOCK_PLACE} 事件要携带"用什么放的"（真实 Bukkit
     * {@code ItemStack itemInHand}）；item id 在扣减之前从同一把锁内的 ItemStack 取得，
     * 因此与本次放置严格对应（扣完再读槽可能已空，那样读不到）。
     * {@link #PLACE_ITEM_ID_UNKNOWN} = 该 Material 没有 item 形态（如 LEGACY_*），
     * 此时事件携带"未知"而不是伪造 0 = air。
     */
    public static final int PLACE_ITEM_ID_SHIFT = 34;
    /** placeHeldBlock 打包字段：item id 掩码（16 位，registry id 上限 1504）。 */
    public static final int PLACE_ITEM_ID_MASK = 0xFFFF;
    /** placeHeldBlock 打包字段：item id 未知哨兵（=2026-12 的全量 item 表上限之外）。 */
    public static final int PLACE_ITEM_ID_UNKNOWN = 0xFFFF;

    /**
     * <b>原子</b>放块事务：主手是可放置方块则解析其 default state 并扣 1 个。
     *
     * <p>“读 held slot / 读 ItemStack / 判方块 / 解析 state / 扣 1”全部在
     * {@code synchronized (inventory)} 内完成（与 {@link PlayerInventoryImpl} 的方法同一把锁），
     * 因此并发放块不会丢更新，也不会出现“读到 A 方块却扣了 B 槽”的中间态。
     *
     * @return 打包 {@code long}（见 {@link #placeState(long)} 等）：
     *         <b>0</b> = 不能放置（空手 / 非方块 / 注册表未挂载 / 背包未登记），<b>未扣任何物品</b>；
     *         非 0 = 已扣 1 个，调用方必须随后写块；写块失败要调 {@link #rollbackHeldBlock(int,int)} 退还。
     */
    public static long placeHeldBlock() {
        return placeHeldBlock(0);
    }

    /**
     * L-P2-04：<b>原子</b>放块事务（该网络实体自己的主手）。
     *
     * @param entityId 网络实体 id
     * @return 打包 {@code long}（语义同无参版本）；0 = 不能放置（未扣任何物品）
     */
    public static long placeHeldBlock(final int entityId) {
        return placeHeldBlock(entityId, -1, 0.0F);
    }

    /**
     * 面向「点击面 + 玩家朝向」的<b>原子</b>放块事务（网络 {@code Use Item On(0x3F)} 用）。
     *
     * <p>用户实测 bug：旧实现只取 {@link BlockRegistry#defaultState(int)}（= 立地火把），
     * 完全忽略 {@code clickedFace} / {@code playerYaw} → 对墙/天花板放火把也得到立地火把。
     * 本方法按 <b>NMS 探针导出的权威放置规则</b>（{@code reference/mcdata/placement_rules.json}
     * → 生成的 {@link PlacementStateTable}）解析 state：
     * <ul>
     *   <li>① 该物品有精确规则 → 用 NMS 导出的权威 stateId（如 wall_torch[facing=east]）；</li>
     *   <li>② 规则明确「该面/该角度 vanilla 放不上」→ 返回 0（明确拒绝、<b>不扣物品</b>）；</li>
     *   <li>③ 没有精确规则 → 回退 {@link BlockRegistry#defaultState(int)}（与旧行为一致），
     *       并记一条「未精确」诊断（{@link PlacementStateTable#fallbackCount()}），<b>不伪造</b>。</li>
     * </ul>
     *
     * @param entityId    网络实体 id
     * @param clickedFace 点击面（{@code Direction.get3DDataValue()}：0=DOWN 1=UP 2=NORTH
     *                    3=SOUTH 4=WEST 5=EAST；<b>-1</b> = 旧调用方，按 defaultState）
     * @param playerYaw   玩家 yaw（MC 约定 0=南 90=西 180=北 270=东）
     * @return 打包 {@code long}（语义同 {@link #placeHeldBlock(int)}）；0 = 不能放置（未扣物品）
     */
    public static long placeHeldBlock(final int entityId, final int clickedFace,
                                      final float playerYaw) {
        return placeHeldBlock(entityId, clickedFace, playerYaw, false);
    }

    /**
     * A2 真 bug 修复（创造模式放块不扣物品）：{@code instabuild} 版本。
     *
     * <p>vanilla 创造模式（{@code Abilities.instabuild}）放置方块**不消耗**物品
     * （{@code Inventory} 层对 creative 走"不消耗"分支），因此当
     * {@code instabuild == true} 时本事务只解析 state、**不调用 consumeMainHand**，
     * 返回的"剩余数量"= 当前数量（调用方据此不发扣减同步包、不登记退款观察）。
     *
     * <p>与 3 参版本一样，"读 held slot / 读 ItemStack / 判方块 / 解析 state（+ 扣 1）"
     * 全在 {@code synchronized (inventory)} 内完成，保持原子事务语义。
     *
     * @param entityId    网络实体 id
     * @param clickedFace 点击面（{@code Direction.get3DDataValue()}；-1 = 旧调用方）
     * @param playerYaw   玩家 yaw（MC 约定 0=南 90=西 180=北 270=东）
     * @param instabuild  true = 创造模式：不消耗主手物品
     * @return 打包 {@code long}（语义同 {@link #placeHeldBlock(int, int, float)}）
     */
    public static long placeHeldBlock(final int entityId, final int clickedFace,
                                      final float playerYaw, final boolean instabuild) {
        final PlayerInventoryImpl inventory = inventoryOf(entityId);
        if (inventory == null) {
            return 0L;
        }
        synchronized (inventory) {
            final int held = inventory.getHeldItemSlot();
            final ItemStack stack = inventory.internalItem(held);
            if (stack == null || stack.isEmpty()) {
                return 0L;
            }
            if (stack.isModItem()) {
                // 模组方块物品：default state 来自运行时方块表（无属性；不适用原版放置规则表）。
                // 语义与下方原版路径一致：未镜像的模组物品/非法 state -> 0（不扣物品）；
                // 成功则扣 1（创造 instabuild 不扣）并打包 state/remaining/slot/itemId。
                final String modId = stack.getModItemId();
                final int modState = com.mcchajian.rt.mixin.RealShadowRuntime
                        .runtimeBlockDefaultState(modId);
                if (modState <= 0 || modState > 0xFFFF) {
                    return 0L;
                }
                final int modItemId = stack.getModItemRuntimeId() > 0
                        ? stack.getModItemRuntimeId() : ModItemRegistry.runtimeIdFor(modId);
                final int modLeft;
                if (instabuild) {
                    modLeft = stack.getAmount();
                } else {
                    final int consumed = inventory.consumeMainHand(1);
                    if (consumed < 0) {
                        return 0L;
                    }
                    modLeft = consumed;
                }
                final int packedRemaining = Math.min(modLeft, PLACE_REMAINING_MASK);
                final int packedItemId = (modItemId < 0) ? PLACE_ITEM_ID_UNKNOWN : modItemId;
                return ((long) modState & 0xFFFFL)
                        | (((long) packedRemaining & PLACE_REMAINING_MASK) << PLACE_REMAINING_SHIFT)
                        | (((long) held & PLACE_SLOT_MASK) << PLACE_SLOT_SHIFT)
                        | (((long) packedItemId & PLACE_ITEM_ID_MASK) << PLACE_ITEM_ID_SHIFT);
            }
            if (!BlockRegistry.hasTable() || !BlockRegistry.hasDefaultTable()) {
                return 0L;
            }
            final Material type = stack.getType();
            if (type == null || type == Material.AIR) {
                return 0L;
            }
            final int blockIndex = BlockRegistry.blockIndexOf(type);
            if (blockIndex < 0) {
                return 0L;  // 非方块物品不可放置（明确拒绝，不是伪造）
            }
            int state;
            if (clickedFace >= 0) {
                // 网络路径：先查 NMS 权威放置规则（面 + yaw 分桶）。
                final int rule = HeadPlacement.stateFor(type, clickedFace, playerYaw);
                if (rule == PlacementStateTable.NOT_PLACEABLE) {
                    // vanilla 在该面/该角度放不上（如天花板火把）：明确拒绝，不消耗物品。
                    PlacementStateTable.noteNotPlaceable();
                    return 0L;
                }
                if (rule > 0) {
                    state = rule;  // 权威 state（如 wall_torch[facing=east]）
                } else {
                    // 没有精确规则：回退 defaultState（旧行为），并记“未精确”诊断。
                    state = BlockRegistry.defaultState(blockIndex);
                    PlacementStateTable.noteFallback();
                }
            } else {
                // 旧调用方（自检/无面语义）：保持 defaultState 行为，不计入“未精确”。
                state = BlockRegistry.defaultState(blockIndex);
            }
            if (state <= 0 || state > 0xFFFF) {
                return 0L;  // air / 非法 state：不可放置
            }
            // P1-14：事件用的主手物品 registry id（扣减前读，保证与本次放置对应）。
            final int itemId = ItemRegistryIds.idOf(type);
            final int left;
            if (instabuild) {
                // A2：创造模式不消耗（vanilla Abilities.instabuild 分支）。剩余数量 =
                // 当前数量；本次事务没有扣减，调用方不得再调 rollbackHeldBlock 退还。
                left = stack.getAmount();
            } else {
                final int consumed = inventory.consumeMainHand(1);
                if (consumed < 0) {
                    return 0L;  // 理论不可达（上面已判非空）；双保险：没扣成功就当不能放置
                }
                left = consumed;
            }
            final int packedRemaining = Math.min(left, PLACE_REMAINING_MASK);
            final int packedItemId = (itemId < 0) ? PLACE_ITEM_ID_UNKNOWN : itemId;
            return ((long) state & 0xFFFFL)
                    | (((long) packedRemaining & PLACE_REMAINING_MASK) << PLACE_REMAINING_SHIFT)
                    | (((long) held & PLACE_SLOT_MASK) << PLACE_SLOT_SHIFT)
                    | (((long) packedItemId & PLACE_ITEM_ID_MASK) << PLACE_ITEM_ID_SHIFT);
        }
    }

    /**
     * 第 49 轮（B3-3）：带目标坐标的原子放块事务（网络 Use Item On 走这里）。
     *
     * <p>模组方块物品按 {@link ModBlockPlacement} 解析真实放置状态（楼梯 facing/half、柱 axis、
     * 台阶 type、活板门 facing/half、栅栏门 facing、门两格、栅栏/墙连接）；目标被挡（如门上方
     * 不可替换）返回 0（不扣物品）。原版物品沿用既有 {@link PlacementStateTable} 规则。
     * 门的伴随上半格经 {@link #placeSecondary()} 取走；相邻模组栅栏/墙的形状更新经
     * {@link #modNeighborUpdates} 提供。
     */
    public static long placeHeldBlock(final int entityId, final int clickedFace,
                                      final float playerYaw, final boolean instabuild,
                                      final int tx, final int ty, final int tz,
                                      final float clickOffsetY) {
        return resolveHeldBlock(entityId, clickedFace, playerYaw, instabuild, tx, ty, tz, clickOffsetY, false, 0, 0, false, false);
    }

    // Fields 0..49 retain the frozen placement layout. Checked hosts use bit 50 for a preview and 51 for a debit copy.
    private static final long CHECK_SUPPORT = 1L << 50;

    private static long prepareCheckedPlacement(int entityId, int clickedFace, float playerYaw,
                                                 boolean instabuild, int x, int y, int z, float offsetY) {
        return resolveHeldBlock(entityId, clickedFace, playerYaw, instabuild, x, y, z, offsetY, true, 0, 0, false, false);
    }

    /** The host has already computed an orientation in the protocol's palette. Re-check the hand under lock. */
    /** Non-profile placement in the hit cell (grass, snow, vines). Keep normal face/yaw resolution. */
    private static long previewReplacingPlacement(int entityId, int expected, int face, float yaw) {
        if (expected <= 0 || face < 0 || face > 5) return 0L;
        return resolveHeldBlock(entityId, face, yaw, true, 0, 0, 0, 0, true, expected, 0, true, false);
    }

    private static long prepareResolvedPlacement(int entityId, int expected, int resolved,
                                                  boolean instabuild, boolean combined) {
        if (resolved <= 0 || resolved >= BlockRegistry.STATE_COUNT) return 0L;
        return resolveHeldBlock(entityId, -1, 0, instabuild, 0, 0, 0, 0, true, expected, resolved, combined, false);
    }

    // A secondary-hand request always waits for the tick. The item must still match the
    // material observed by the packet reader, even when no directional profile was needed.
    private static long previewOffhandPlacement(int entityId, int expected, int resolved, int face, float yaw) {
        if (expected <= 0 || resolved < 0) return 0;
        return resolveHeldBlock(entityId, face, yaw, true, 0, 0, 0, 0, true, expected, resolved, false, true);
    }

    private static long resolveHeldBlock(int entityId, int clickedFace, float playerYaw, boolean instabuild,
                                         int tx, int ty, int tz, float clickOffsetY, boolean checkSupport,
                                         int expected, int resolved, boolean combined, boolean offhand) {
        final PlayerInventoryImpl inventory = inventoryOf(entityId);
        if (inventory == null) {
            return 0L;
        }
        synchronized (inventory) {
            final int held = offhand ? InventoryLayout.SLOT_OFFHAND : inventory.getHeldItemSlot();
            final ItemStack stack = inventory.internalItem(held);
            if (inventoryOf(entityId) != inventory || stack == null || stack.getClass() != ItemStack.class
                    || stack.isEmpty() || (!inventory.isContainerItemReliable(held)
                    && inventory.handSlot(held) == null)) {
                return 0L;
            }
            int state;
            int itemId;
            if (stack.isModItem()) {
                if (offhand || expected != 0 || resolved != 0) return 0L;
                final String modId = stack.getModItemId();
                final int modDefault = com.mcchajian.rt.mixin.RealShadowRuntime
                        .runtimeBlockDefaultState(modId);
                if (modDefault <= 0 || modDefault > 0xFFFF) {
                    return 0L;
                }
                state = ModBlockPlacement.resolve(modId, modDefault, tx, ty, tz,
                        clickedFace, playerYaw, clickOffsetY);
                if (state <= 0 || state > 0xFFFF) {
                    return 0L;  // 目标不可放（如门上方被挡）：不扣物品
                }
                itemId = stack.getModItemRuntimeId() > 0
                        ? stack.getModItemRuntimeId() : ModItemRegistry.runtimeIdFor(modId);
            } else {
                final Material type = stack.getType();
                if (type == null || type == Material.AIR
                        || !BlockRegistry.hasTable() || !BlockRegistry.hasDefaultTable()) {
                    return 0L;
                }
                final int blockIndex = BlockRegistry.blockIndexOf(type);
                if (blockIndex < 0) {
                    return 0L;
                }
                state = BlockRegistry.defaultState(blockIndex);
                if ((offhand || expected != 0 || resolved != 0) && expected != state) return 0L;
                if (resolved != 0) {
                    if (BlockRegistry.blockOfState(resolved) != blockIndex) return 0L;
                    state = resolved;
                } else if (clickedFace >= 0) {
                    final int rule = ContainerContents.isShulker(type)
                            ? ShulkerBoxes.orientation(blockIndex, state, clickedFace)
                            : HeadPlacement.stateFor(type, clickedFace, playerYaw);
                    if (rule == PlacementStateTable.NOT_PLACEABLE) {
                        PlacementStateTable.noteNotPlaceable();
                        return 0L;
                    }
                    if (rule > 0) {
                        state = rule;
                    } else {
                        PlacementStateTable.noteFallback();
                    }
                }
                if (state <= 0 || state > 0xFFFF) {
                    return 0L;
                }
                itemId = ItemRegistryIds.idOf(type);
            }
            // Event listeners need the original stack and a cancellable preview, including for
            // otherwise self-supporting profiles. HandlerList returns a cached volatile array.
            boolean preview = checkSupport && !stack.isModItem()
                    && (offhand || combined || (instabuild && stack.hasItemMeta())
                    || com.mcchajian.rt.bukkit.BlockPlacementSupport.requiresCheck(state)
                    || resolved != 0 && (org.bukkit.event.player.PlayerInteractEvent.getHandlerList()
                            .getRegisteredListeners().length != 0 || org.bukkit.event.block.BlockPlaceEvent
                            .getHandlerList().getRegisteredListeners().length != 0));
            long flags = preview ? CHECK_SUPPORT : 0L;
            final int left;
            if (instabuild || preview) {
                left = stack.getAmount();
            } else {
                if (checkSupport && (stack.isModItem() || stack.hasItemMeta()
                        || stack.getType() != BlockRegistry.materialOfState(state))) {
                    if (!PlacementDebit.stage(entityId, inventory, held, state, stack)) return 0L;
                    flags |= PlacementDebit.FLAG;
                }
                final int consumed = inventory.consumeMainHand(1);
                if (consumed < 0) {
                    return 0L;
                }
                left = consumed;
            }
            final int packedRemaining = Math.min(left, PLACE_REMAINING_MASK);
            final int packedItemId = (itemId < 0) ? PLACE_ITEM_ID_UNKNOWN : itemId;
            return flags | ((long) state & 0xFFFFL)
                    | (((long) packedRemaining & PLACE_REMAINING_MASK) << PLACE_REMAINING_SHIFT)
                    | (((long) held & PLACE_SLOT_MASK) << PLACE_SLOT_SHIFT)
                    | (((long) packedItemId & PLACE_ITEM_ID_MASK) << PLACE_ITEM_ID_SHIFT);
        }
    }

    /** 第 49 轮：取走最近一次 {@link #placeHeldBlock(int,int,float,boolean,int,int,int,float)} 的伴随块。 */
    public static long placeSecondary() {
        return ModBlockPlacement.takeSecondary();
    }

    /** 第 49 轮：方块变化后的模组形状更新（扁平 x,y,z,newState；不含原版方块）。 */
    public static int[] modNeighborUpdates(final int oldState, final int newState,
                                           final int x, final int y, final int z) {
        try {
            return ModBlockPlacement.neighborUpdates(oldState, newState, x, y, z);
        } catch (final RuntimeException | LinkageError ex) {
            System.out.println("[modplacement] neighborUpdates failed at " + x + "," + y + ","
                    + z + ": " + ex);
            return new int[0];
        }
    }

    /** Called only on the server tick, before the native compare-and-set of an openable block. */
    private static boolean allowBlockOpen(int entityId, int dimension, int x, int y, int z,
                                          int face, int hand, float hitX, float hitY, float hitZ) {
        var player = com.mcchajian.rt.player.PlayerRegistry.get(entityId);
        var world = com.mcchajian.rt.bukkit.BukkitBridge.world(dimension);
        if (player == null || world == null || !player.isOnline() || player.getWorld() != world
                || player.getGameMode() == org.bukkit.GameMode.SPECTATOR || player.isDead()) return false;
        if (org.bukkit.event.player.PlayerInteractEvent.getHandlerList().getRegisteredListeners().length == 0) {
            return true;
        }
        var manager = com.mcchajian.rt.bukkit.BukkitBridge.pluginManager();
        if (manager == null) return false;
        var direction = switch (face) {
            case 0 -> org.bukkit.block.BlockFace.DOWN;
            case 1 -> org.bukkit.block.BlockFace.UP;
            case 2 -> org.bukkit.block.BlockFace.NORTH;
            case 3 -> org.bukkit.block.BlockFace.SOUTH;
            case 4 -> org.bukkit.block.BlockFace.WEST;
            case 5 -> org.bukkit.block.BlockFace.EAST;
            default -> null;
        };
        if (direction == null || (hand != 0 && hand != 1)) return false;
        var inventory = player.getInventory();
        var stack = hand == 0 ? inventory.getItemInMainHand() : inventory.getItemInOffHand();
        var event = new org.bukkit.event.player.PlayerInteractEvent(player,
                org.bukkit.event.block.Action.RIGHT_CLICK_BLOCK,
                stack == null || stack.isEmpty() ? null : stack.clone(), world.getBlockAt(x, y, z), direction,
                hand == 0 ? org.bukkit.inventory.EquipmentSlot.HAND : org.bukkit.inventory.EquipmentSlot.OFF_HAND,
                new org.bukkit.util.Vector(hitX, hitY, hitZ));
        manager.call(event);
        // Denying just the held item still permits activation of the clicked block.
        return event.useInteractedBlock() != org.bukkit.event.Event.Result.DENY
                && player.isOnline() && !player.isDead() && player.getWorld() == world
                && player.getGameMode() != org.bukkit.GameMode.SPECTATOR;
    }

    // The preview uses the same placement rules without consuming the held item.
    private static long previewManagedPlacement(final int entityId, final int face,
                                                final float yaw) {
        return placeHeldBlock(entityId, face, yaw, true);
    }

    // 第 147 轮（round 109）：仅测试注入——首次 commit 强制失败一次（验证 native 侧
    // "事件已通过但 commit 失败 → 延迟重试一次" 路径；正常 host 不设该 env 时无影响）。
    private static boolean testManagedCommitFailUsed = false;

    // Re-read support after listeners, also on a retry where callbacks must not be repeated.
    private static boolean commitCheckedPlacement(int entityId, long preview, boolean creative, long token,
                                                   int x, int y, int z) {
        var player = com.mcchajian.rt.player.PlayerRegistry.get(entityId);
        if ((preview & CHECK_SUPPORT) == 0 || player == null
                || !(player.getWorld() instanceof com.mcchajian.rt.bukkit.McWorld world)
                || !com.mcchajian.rt.bukkit.BlockPlacementSupport.mayPlace(placeState(preview), world, x, y, z)) {
            return false;
        }
        return commitManagedPlacement(entityId, preview, creative, token);
    }

    private static boolean commitManagedPlacement(final int entityId, final long preview,
                                                  final boolean creative, final long token) {
        final PlayerInventoryImpl inventory = inventoryOf(entityId);
        final org.bukkit.entity.Player player = com.mcchajian.rt.player.PlayerRegistry.get(entityId);
        if (inventory == null || player == null || token == 0L
                || player.getGameMode() != (creative ? org.bukkit.GameMode.CREATIVE
                                                     : org.bukkit.GameMode.SURVIVAL)) {
            System.out.printf("[managed] commit rejected: inventory=%s player=%s token=%d "
                    + "mode=%s creative=%s entity=%d%n",
                    inventory == null ? "null" : "present", player == null ? "null" : "present",
                    token, player == null ? "-" : String.valueOf(player.getGameMode()),
                    creative, entityId);
            return false;
        }
        synchronized (inventory) {
            final int slot = placeSlot(preview);
            final boolean offhand = slot == InventoryLayout.SLOT_OFFHAND;
            if (inventoryOf(entityId) != inventory || (!offhand && inventory.getHeldItemSlot() != slot)
                    || (offhand && inventory.handSlot(slot) == null)) {
                System.out.printf("[managed] commit rejected: slot/held changed want=%d "
                        + "held=%d entity=%d%n", slot, inventory.getHeldItemSlot(), entityId);
                return false;
            }
            final ItemStack stack = inventory.internalItem(slot);
            if (stack == null || stack.getClass() != ItemStack.class || stack.isEmpty()
                    || stack.getAmount() != placeRemaining(preview)
                    || ItemRegistryIds.idOf(stack.getType()) != placeItemId(preview)) {
                System.out.printf("[managed] commit rejected: stack mismatch amount=%s/%d "
                        + "id=%s/%d entity=%d%n",
                        stack == null ? "null" : String.valueOf(stack.getAmount()),
                        placeRemaining(preview),
                        stack == null ? "null" : String.valueOf(ItemRegistryIds.idOf(stack.getType())),
                        placeItemId(preview), entityId);
                return false;
            }
            if (!testManagedCommitFailUsed
                    && "1".equals(System.getenv("MCCHAJIAN_TEST_MANAGED_COMMIT_FALSE_ONCE"))) {
                testManagedCommitFailUsed = true;
                System.out.printf("[managed] test hook: simulated commit failure once entity=%d%n",
                        entityId);
                return false;
            }
            boolean applied;
            if (ContainerContents.isShulker(stack.getType())) {
                final byte[] contents;
                try {
                    contents = ShulkerBoxes.placement(stack);
                } catch (IllegalArgumentException | IllegalStateException | UnsupportedOperationException invalid) {
                    return false;
                }
                applied = applyShulkerPlacement(token, contents);
            } else {
                applied = applyManagedPlacement(token);
            }
            if (!applied) {
                System.out.printf("[managed] commit rejected: applyManagedPlacement false "
                        + "entity=%d pos=%d%n", entityId, token);
                return false;
            }
            if (!creative) inventory.consumeHandSlot(slot, 1);
            return true;
        }
    }

    // Use the placement packing for a hand snapshot, without a block state.
    private static long animalFood(int entityId, int hand) {
        final var inventory = inventoryOf(entityId);
        if (inventory == null || (hand != 0 && hand != 1)) return 0;
        synchronized (inventory) {
            if (inventoryOf(entityId) != inventory) return 0;
            final int slot = hand == 1 ? InventoryLayout.SLOT_OFFHAND : inventory.getHeldItemSlot();
            final ItemStack stack = inventory.internalItem(slot);
            if (stack == null || stack.getClass() != ItemStack.class || stack.isEmpty()
                    || stack.getAmount() > PLACE_REMAINING_MASK) return 0;
            final int id = ItemRegistryIds.idOf(stack.getType());
            if (id <= 0 || id >= PLACE_ITEM_ID_UNKNOWN) return 0;
            return ((long) id << PLACE_ITEM_ID_SHIFT) | ((long) slot << PLACE_SLOT_SHIFT)
                    | ((long) stack.getAmount() << PLACE_REMAINING_SHIFT);
        }
    }

    private static boolean commitAnimalFood(int entityId, int hand, long expected, boolean creative) {
        final var inventory = inventoryOf(entityId);
        if (inventory == null || expected == 0) return false;
        synchronized (inventory) {
            if (inventoryOf(entityId) != inventory || animalFood(entityId, hand) != expected
                    || !applyAnimalFood()) return false;
            if (!creative) inventory.consumeHandSlot(placeSlot(expected), 1);
            return true;
        }
    }

    private static native boolean applyAnimalFood();

    private static native boolean applyManagedPlacement(long token);
    private static native boolean applyShulkerPlacement(long token, byte[] contents);

    private static byte[] shulkerDrop(int dimension, int x, int y, int z, int state, long revision) {
        try {
            return ShulkerBoxes.dropPatch(dimension, x, y, z, state, revision);
        } catch (IllegalArgumentException | IllegalStateException | UnsupportedOperationException invalid) {
            return null;
        }
    }

    /** 取 {@link #placeHeldBlock()} 打包结果里的方块 default state（0 = 无）。 */
    public static int placeState(final long packed) {
        return (int) (packed & 0xFFFFL);
    }

    /** 取打包结果里"扣减后剩余数量"。 */
    public static int placeRemaining(final long packed) {
        return (int) ((packed >>> PLACE_REMAINING_SHIFT) & PLACE_REMAINING_MASK);
    }

    /** 取打包结果里被扣减的本地槽（0..40）。 */
    public static int placeSlot(final long packed) {
        return (int) ((packed >>> PLACE_SLOT_SHIFT) & PLACE_SLOT_MASK);
    }

    /**
     * 取打包结果里主手物品的网络 item registry id（P1-14）。
     *
     * @return registry id（&gt;0）；-1 = 该 Material 没有 item 形态 / 未知
     *         （{@link #PLACE_ITEM_ID_UNKNOWN} 哨兵）
     */
    public static int placeItemId(final long packed) {
        final int raw = (int) ((packed >>> PLACE_ITEM_ID_SHIFT) & PLACE_ITEM_ID_MASK);
        return (raw == PLACE_ITEM_ID_UNKNOWN) ? -1 : raw;
    }

    /**
     * 放块失败补偿：把 {@link #placeHeldBlock()} 扣掉的 1 个物品退还到原槽。
     *
     * <p>用于"已扣物品但 store 写入失败"（审计 #3 的补偿路径）。state 用于还原物品材料
     * （{@code materialOfState(state)} 对"按 defaultState 放置的方块"是精确逆映射）。
     *
     * @param slot  被扣减的本地槽（{@link #placeSlot(long)}）
     * @param state 被放置方块的 default state（{@link #placeState(long)}）
     * @return 1 = 已退还；0 = 无法退还（槽越界 / 注册表不可用 / 材料未知）
     */
    public static int rollbackHeldBlock(final int slot, final int state) {
        return rollbackHeldBlock(0, slot, state);
    }

    /** L-P2-04：退还该网络实体自己被扣的 1 个物品（1 = 已退还，0 = 无法退还）。 */
    public static int rollbackHeldBlock(final int entityId, final int slot, final int state) {
        return finishPlacementDebit(entityId, slot, state, 0, true) > 0 ? 1 : 0;
    }

    static long takePlacementDebit(int entityId, long packed) {
        return PlacementDebit.take(entityId, packed);
    }

    /** Detached event item. Simple placements use the packed type instead of a handle. */
    public static ItemStack placementSource(int entityId, long handle) {
        return PlacementDebit.source(entityId, handle);
    }

    /** 1 = selected slot or release, 2 = resync inventory, 3 = owned drop, -1 = retry, 0 = invalid. */
    static int finishPlacementDebit(int entityId, int slot, int state, long handle, boolean refund) {
        if (slot < 0 || slot >= InventoryLayout.SIZE || state <= 0 || state > 0xffff || handle < 0) return 0;
        ItemStack plain = null;
        if (refund && handle == 0) {
            final String modId = com.mcchajian.rt.mixin.RealShadowRuntime.runtimeBlockIdOfState(state);
            if (modId != null) {
                final int runtimeId = ModItemRegistry.runtimeIdFor(modId);
                if (runtimeId <= 0) return 0;
                plain = ItemStack.modItem(modId, runtimeId, 1);
            } else {
                if (!BlockRegistry.hasTable()) return 0;
                final Material material = itemMaterialOfState(state);
                if (material == null || material == Material.AIR) return 0;
                plain = new ItemStack(material, 1);
            }
        }
        return PlacementDebit.finish(entityId, slot, state, handle, refund, plain);
    }

    /**
     * 放置失败退还用的「物品材料」：墙上变体（wall_torch / oak_wall_sign /
     * red_wall_banner 等）在物品注册表里**没有同名 item**（它们由基础物品放置产生），
     * 直接退还 WALL_* 会退成客户端不认识的 item。这里按 NMS 命名规则回到基础物品
     * （WALL_TORCH→TORCH、OAK_WALL_SIGN→OAK_SIGN、RED_WALL_BANNER→RED_BANNER），
     * 且只有候选**确实有 item 形态**时才采用；否则退 BlockRegistry 的真实材料。
     */
    static Material itemMaterialOfState(final int state) {
        final Material blockMaterial = BlockRegistry.materialOfState(state);
        if (blockMaterial == null || blockMaterial == Material.AIR) {
            return blockMaterial;
        }
        final String name = blockMaterial.name();
        String candidate = null;
        if (name.startsWith("WALL_")) {
            candidate = name.substring(5);  // "WALL_".length()
        } else if (name.contains("_WALL_")) {
            candidate = name.replace("_WALL_", "_");
        }
        if (candidate != null) {
            try {
                final Material item = Material.valueOf(candidate);
                if (ItemRegistryIds.idOf(item) >= 0) {
                    return item;
                }
            } catch (final IllegalArgumentException ignored) {
                // 没有该 Material：按真实材料退还（不伪造）
            }
        }
        return blockMaterial;
    }

    // ==================================================================
    // 创造模式：Serverbound Set Creative Mode Slot(0x37)
    //
    // 客户端在创造模式物品栏里选中物品时，会发 0x37 告知"客户端本地背包这一格
    // 变成了什么"。不处理它就会出现实测 bug：服务端背包仍是进服夹具（STONE x64），
    // 放块写进 store 的 state 变成 1(stone)，再被 0x6A/0x12 同步回客户端，手里也变回
    // stone。这里只做"把选中物品写进该玩家自己的服务端背包"，不做创造物品栏同步
    // （客户端自己管理）；生存/旁观模式由 native 侧直接拒绝，不会调用到这里。
    //
    // 返回码（native 侧据此写日志并明确拒绝，绝不伪造）：
    //    1 = 已写入物品；2 = 已清空该槽（count <= 0）
    //   -1 = entityId 的背包未登记；-2 = 菜单槽非法（合成槽 0..4 / 越界）
    //   -3 = itemId 不在物品注册表；-4 = count 超过 maxStackSize
    // 组件补丁：首版在 native 侧显式拒绝（不伪造），因此本方法只接受无组件栈。
    // ==================================================================

    /** 创造模式槽写入结果：已写入物品。 */
    public static final int CREATIVE_SET_APPLIED = 1;
    /** 创造模式槽写入结果：已清空该槽。 */
    public static final int CREATIVE_SET_CLEARED = 2;
    /** 创造模式槽写入结果：该 player entityId 的背包未登记。 */
    public static final int CREATIVE_SET_NO_INVENTORY = -1;
    /** 创造模式槽写入结果：菜单槽非法（0..4 合成槽或 0..45 之外）。 */
    public static final int CREATIVE_SET_BAD_SLOT = -2;
    /** 创造模式槽写入结果：itemId 不在物品注册表（或不是 item 形态）。 */
    public static final int CREATIVE_SET_BAD_ITEM = -3;
    /** 创造模式槽写入结果：count 超过该物品 maxStackSize（选择拒绝而非夹取）。 */
    public static final int CREATIVE_SET_BAD_COUNT = -4;

    /** itemId → Material 反查表（懒构建；null = 未构建，0 = air/未知）。 */
    private static volatile Material[] itemMaterials;
    /** itemId → maxStackSize 表（懒构建；0 = 未填充）。 */
    private static volatile int[] itemMaxStacks;

    /** Look up the held item, whose material can differ from the resulting block (e.g. wall torch). */
    public static Material placementMaterial(int itemId) {
        if (itemId <= 0 || itemId >= ItemRegistryIds.COUNT) return null;
        if (itemMaterials == null) ensureItemTables();
        return itemMaterials[itemId];
    }

    /**
     * 构建 itemId → Material / maxStackSize 反查表。
     *
     * <p>1505 项一次构建（{@code Material.values()} × {@code ItemRegistryIds.idOf}
     * 二分 ≈ 1ms），之后每次 0x37 处理是 O(1) 数组索引；不在热路径上做名字匹配或
     * {@code new ItemStack().getMaxStackSize()} 这类会分配的动作。
     */
    private static synchronized void ensureItemTables() {
        if (itemMaterials != null && itemMaxStacks != null) {
            return;
        }
        final Material[] materials = new Material[ItemRegistryIds.COUNT];
        final int[] maxStacks = new int[ItemRegistryIds.COUNT];
        for (final Material material : Material.values()) {
            final int id = ItemRegistryIds.idOf(material);
            if (id <= 0 || id >= ItemRegistryIds.COUNT) {
                continue;   // 0 = air（空栈走 count <= 0 分支）；legacy 等 = -1
            }
            materials[id] = material;
            maxStacks[id] = material.getMaxStackSize();
        }
        itemMaxStacks = maxStacks;
        itemMaterials = materials;
    }

    /**
     * 创造模式 Set Creative Mode Slot(0x37)：把客户端选中的物品写进该玩家的服务端背包。
     *
     * @param entityId 网络实体 id（{@code PlaySlot::entity_id}，&gt;0）
     * @param menuSlot 774 {@code InventoryMenu} 菜单槽序（1..45 有效；0..4 是合成槽）
     * @param count    ItemStack 数量；{@code <= 0} = 清空该槽
     * @param itemId   网络 item registry id（来自客户端 ItemStack，非 0 且 &lt; 1505）
     * @return 见 {@link #CREATIVE_SET_APPLIED} 等返回码常量
     */
    public static int setCreativeItem(final int entityId, final int menuSlot,
                                      final int count, final int itemId) {
        final PlayerInventoryImpl inventory = inventoryOf(entityId);
        if (inventory == null) {
            return CREATIVE_SET_NO_INVENTORY;
        }
        final int localSlot;
        try {
            localSlot = InventoryLayout.localSlotOf(menuSlot);
        } catch (final IllegalArgumentException badSlot) {
            return CREATIVE_SET_BAD_SLOT;
        }
        if (count <= 0) {
            if (MenuActions.observesCreative()) return MenuActions.creative(entityId, menuSlot, null);
            // 客户端"清手/清槽"：真实写空，不是伪造一个 air 物品。
            synchronized (inventory) {
                inventory.setInternalItem(localSlot, null);
            }
            return CREATIVE_SET_CLEARED;
        }
        ensureItemTables();
        final Material[] materials = itemMaterials;
        final int[] maxStacks = itemMaxStacks;
        final Material material = (itemId > 0 && itemId < ItemRegistryIds.COUNT)
                ? materials[itemId] : null;
        if (material == null || material == Material.AIR) {
            return CREATIVE_SET_BAD_ITEM;
        }
        final int maxStack = maxStacks[itemId];
        if (maxStack <= 0) {
            return CREATIVE_SET_BAD_ITEM;   // 表未覆盖（理论不可达：上面已取到 material）
        }
        if (count > maxStack) {
            return CREATIVE_SET_BAD_COUNT;
        }
        final var stack = new ItemStack(material, count);
        if (MenuActions.observesCreative()) return MenuActions.creative(entityId, menuSlot, stack);
        synchronized (inventory) {
            inventory.setInternalItem(localSlot, stack);
        }
        return CREATIVE_SET_APPLIED;
    }

    /**
     * 兼容旧 JNI 面（无 entityId 参数）：写到"最近登记"的当前背包。
     *
     * <p>与既有 {@code placeHeldBlock()}/{@code setHeldSlot(int)} 的无参重载同语义；
     * 单连接路径与 {@link #setCreativeItem(int,int,int,int)} 等价。
     */
    public static int setCreativeItem(final int menuSlot, final int count, final int itemId) {
        final PlayerInventoryImpl inventory = registered;
        if (inventory == null) {
            return CREATIVE_SET_NO_INVENTORY;
        }
        final int localSlot;
        try {
            localSlot = InventoryLayout.localSlotOf(menuSlot);
        } catch (final IllegalArgumentException badSlot) {
            return CREATIVE_SET_BAD_SLOT;
        }
        if (count <= 0) {
            synchronized (inventory) {
                inventory.setInternalItem(localSlot, null);
            }
            return CREATIVE_SET_CLEARED;
        }
        ensureItemTables();
        final Material[] materials = itemMaterials;
        final int[] maxStacks = itemMaxStacks;
        final Material material = (itemId > 0 && itemId < ItemRegistryIds.COUNT)
                ? materials[itemId] : null;
        if (material == null || material == Material.AIR) {
            return CREATIVE_SET_BAD_ITEM;
        }
        final int maxStack = maxStacks[itemId];
        if (maxStack <= 0) {
            return CREATIVE_SET_BAD_ITEM;
        }
        if (count > maxStack) {
            return CREATIVE_SET_BAD_COUNT;
        }
        synchronized (inventory) {
            inventory.setInternalItem(localSlot, new ItemStack(material, count));
        }
        return CREATIVE_SET_APPLIED;
    }

    // ==================================================================
    // 进服/放置后同步：网络槽 → item registry id
    // ==================================================================

    /**
     * 本地槽（0..40）内容 → 774 网络 item registry id。
     *
     * @param slot 本地槽 0..40（0..8 hotbar、9..35 主背包、36 靴、37 腿、38 胸、39 头、40 副手）
     * @return 0 = 空槽 / {@code minecraft:air}；&gt;0 = registry id；-1 = 该 Material 没有
     *         item 形态（调用方不得当空槽静默丢弃，应记录"无法编码"）；-2 = 槽越界/背包未登记
     */
    public static int networkItemId(final int slot) {
        return networkItemId(0, slot);
    }

    /** L-P2-04：该网络实体自己的本地槽 → 网络 item registry id（语义同无参版本）。 */
    public static int networkItemId(final int entityId, final int slot) {
        final PlayerInventoryImpl inventory = inventoryOf(entityId);
        if (inventory == null || slot < 0 || slot >= InventoryLayout.SIZE) {
            return -2;
        }
        synchronized (inventory) {
            return itemWireId(inventory.internalItem(slot));
        }
    }

    static int itemWireId(final ItemStack stack) {
        if (stack == null || stack.isEmpty()) return 0;
        if (stack.isModItem()) {
            final int runtimeId = stack.getModItemRuntimeId() > 0
                    ? stack.getModItemRuntimeId() : ModItemRegistry.runtimeIdFor(stack.getModItemId());
            return runtimeId > 0 ? runtimeId : -1;
        }
        final Material type = stack.getType();
        return type == null || type == Material.AIR ? 0 : ItemRegistryIds.idOf(type);
    }

    /** Null until registration, zero bytes for an acknowledged unchanged frame. */
    public static byte[] equipmentSnapshot(int entityId, long acknowledged) {
        if (entityId <= 0) return null;
        final var inventory = inventoryOf(entityId);
        return inventory == null ? null : inventory.equipmentSnapshot(acknowledged);
    }

    /** JNI only. The byte array is immutable and may be reused across calls. */
    static byte[] inventorySnapshot(int entityId, int request, long acknowledged) {
        var inventory = inventoryOf(entityId);
        if (inventory == null) return null;
        synchronized (inventory) {
            if (inventoryOf(entityId) != inventory) return null;
            return inventory.wireSnapshot(request, acknowledged);
        }
    }

    /**
     * 本地槽（0..40）物品的 {@code DataComponentPatch} 字节（协议 774 真实格式）。
     *
     * <p><b>P2-05</b>：网络层（C++）在编码 ItemStack 的 count+itemId 之后直接追加本字节：
     * <pre>
     *   VarInt(addedCount) + [VarInt(组件 id) + 组件值]* + VarInt(removedCount=0)
     * </pre>
     * 无组件时返回 {@code {0,0}}（与既有"无组件"线缆逐字节一致 = 零成本快路径）；
     * 结果在 {@link org.bukkit.inventory.ItemStack} 内缓存（meta 整体替换才失效）。
     *
     * @param slot 本地槽 0..40（**不是** 0x12 的菜单槽序）
     * @return 补丁字节（永不 null）；{@code null} = 槽越界/背包未登记（调用方回退 0,0）
     */
    public static byte[] itemComponents(final int slot) {
        return itemComponents(0, slot);
    }

    /**
     * L-P2-04：该网络实体自己的本地槽组件补丁字节（每玩家背包独立）。
     *
     * @param entityId 网络实体 id
     * @param slot     本地槽 0..40
     * @return 补丁字节；{@code null} = 槽越界/该玩家背包未登记（调用方回退 0,0）
     */
    public static byte[] itemComponents(final int entityId, final int slot) {
        final PlayerInventoryImpl inventory = inventoryOf(entityId);
        if (inventory == null || slot < 0 || slot >= InventoryLayout.SIZE) {
            return null;
        }
        synchronized (inventory) {
            final ItemStack stack = inventory.internalItem(slot);
            if (stack == null || stack.isEmpty()) {
                return EMPTY_COMPONENTS;
            }
            return stack.componentPatchBytes();
        }
    }

    /**
     * 774 {@code Container Set Content(0x12)} 的**菜单槽**（0..45）→ 组件补丁字节。
     *
     * <p>菜单槽 0..4（合成输出/输入）恒空 → {@code {0,0}}；其余经
     * {@link InventoryLayout#localSlotOf(int)} 映射到本地槽后取真实补丁。
     *
     * @param menuSlot 菜单槽 0..45
     * @return 补丁字节（永不 null）；{@code null} = 菜单槽越界（调用方回退 0,0）
     */
    public static byte[] itemComponentsOfMenu(final int menuSlot) {
        return itemComponentsOfMenu(0, menuSlot);
    }

    /** L-P2-04：该网络实体自己的菜单槽组件补丁字节（语义同无参版本）。 */
    public static byte[] itemComponentsOfMenu(final int entityId, final int menuSlot) {
        if (menuSlot < 0 || menuSlot >= InventoryLayout.MENU_SIZE) {
            return null;
        }
        if (InventoryLayout.isMenuSlotAlwaysEmpty(menuSlot)) {
            return EMPTY_COMPONENTS;
        }
        return itemComponents(entityId, InventoryLayout.localSlotOf(menuSlot));
    }

    /** 无组件补丁（{@code DataComponentPatch.EMPTY} 的真实线缆字节：added=0, removed=0）。 */
    public static final byte[] EMPTY_COMPONENTS = {0, 0};

    /**
     * 本地槽（0..40）数量。
     *
     * @return 数量（&gt;0）；0 = 空槽；-1 = 槽越界/背包未登记
     */
    public static int itemCount(final int slot) {
        return itemCount(0, slot);
    }

    /** L-P2-04：该网络实体自己的本地槽数量（语义同无参版本）。 */
    public static int itemCount(final int entityId, final int slot) {
        final PlayerInventoryImpl inventory = inventoryOf(entityId);
        if (inventory == null || slot < 0 || slot >= InventoryLayout.SIZE) {
            return -1;
        }
        synchronized (inventory) {
            final ItemStack stack = inventory.internalItem(slot);
            if (stack == null || stack.isEmpty()) {
                return 0;
            }
            return stack.getAmount();
        }
    }

    // ==================================================================
    // 破块：掉落物进背包（**兼容/回退路径**）
    //
    // P1-10 接线后，正常破块掉落走"C++ 掉落物实体 + 玩家走近拾取"（Add Entity /
    // Set Entity Data / Remove Entities，见 native/src/net/acceptor.cpp）。本组方法
    // 只服务于两种没有实体通道的场景：
    //   · 桥/事件通道不可用（无 JVM）时的"兼容旧行为立即入包"；
    //   · 其它需要把方块 state 直接折成物品放进背包的调试/回退路径。
    // ==================================================================

    /**
     * 破块产物直接放进背包（<b>兼容/回退路径</b>；背包满时明确记日志，不静默丢失）。
     *
     * @param blockState 被破坏方块的 state（来自 store 写前读值）
     * @param amount     掉落数量（通常 1）
     * @return 实际放入数量；-1 = 该 state 不对应可掉落方块（air/越界）；-2 = 背包/注册表未就绪
     */
    public static int collectBlockDrop(final int blockState, final int amount) {
        return collectBlockDrop(0, blockState, amount);
    }

    /** L-P2-04：该网络实体自己的背包收破块产物（语义同无参版本）。 */
    public static int collectBlockDrop(final int entityId, final int blockState,
                                       final int amount) {
        final long detailed = collectBlockDropDetailed(entityId, blockState, amount);
        if (detailed < 0L) {
            return (int) detailed;  // -1 = 该 state 无物品 / -2 = 背包或注册表未就绪
        }
        return (int) (detailed & 0xFFFFL);
    }

    /**
     * 破块掉落放进背包，并报告<b>第一件落位的本地槽</b>（兼容/回退路径；
     * 只发单槽 0x6A 而非整包）。
     *
     * @return 打包 {@code long}：低 16 位 = 实际放入数量（0 = 没放下，背包满）；
     *         16..22 位 = 第一件落位槽（0..40）；<b>-1</b> = 该 state 不是可掉落方块；
     *         <b>-2</b> = 背包/注册表未就绪。调用方对 slot 未知（-1）时回退整包同步。
     */
    public static long collectBlockDropDetailed(final int blockState, final int amount) {
        return collectBlockDropDetailed(0, blockState, amount);
    }

    /** L-P2-04：该网络实体自己的背包收破块产物（语义同无参版本）。 */
    public static long collectBlockDropDetailed(final int entityId, final int blockState,
                                                final int amount) {
        final PlayerInventoryImpl inventory = inventoryOf(entityId);
        if (inventory == null || !BlockRegistry.hasTable()) {
            return -2L;
        }
        if (amount <= 0) {
            return 0L;
        }
        final String modBlockId = com.mcchajian.rt.mixin.RealShadowRuntime
                .runtimeBlockIdOfState(blockState);
        if (modBlockId != null) {
            // 模组方块破坏产物：按运行时 item id 构造模组物品栈放入背包（与掉落物实体同源）。
            final int runtimeId = ModItemRegistry.runtimeIdFor(modBlockId);
            if (runtimeId <= 0) {
                return -1L;
            }
            final long packed;
            synchronized (inventory) {
                packed = inventory.addItemReportSlot(ItemStack.modItem(modBlockId, runtimeId, amount));
            }
            final int added = (int) (packed & 0xFFFFL);
            final int slot = (int) ((packed >>> 16) & 0x3FL);
            if (added < amount) {
                System.out.println("[inventory] 背包已满: 破块掉落 mod:" + modBlockId + " x"
                        + (amount - added) + " 未能放入");
            }
            return packed;
        }
        if (!BlockRegistry.hasTable()) {
            return -1L;
        }
        final Material material = BlockRegistry.materialOfState(blockState);
        if (material == null || material == Material.AIR) {
            return -1L;
        }
        final long packed;
        synchronized (inventory) {
            packed = inventory.addItemReportSlot(new ItemStack(material, amount));
        }
        final int added = (int) (packed & 0xFFFFL);
        final int slot = (int) ((packed >>> 16) & 0x3FL);
        if (added < amount) {
            System.out.println("[inventory] 背包已满: 破块掉落 " + material + " x"
                    + (amount - added) + " 未能放入（兼容/回退路径；正常路径走掉落物实体）");
        }
        return packed;
    }

    /**
     * 生存手持破块的真实战利品表求值（第 31 轮）：按被破坏方块的旧 state 解析方块 id
     * （运行时模组方块 / 原版 Material），查 {@code data/<ns>/loot_table/blocks/<path>.json}
     * （世界数据包 + 模组 jar）。
     *
     * @param blockState 被破坏方块的 state
     * @return 交替的 {@code {itemId, count, ...}}（网络 item id：模组物品为运行时 id）；空数组 =
     *         表求值为无掉落；{@code null} = 无方块 id / 无表 / 表含不支持条件函数 / 注册表未挂载
     *         → 调用方回退到旧的"方块自身物品"掉落路径（不静默丢掉落）。
     */
    public static int[] evaluateBlockDrop(final int blockState) {
        return evaluateBlockDrop(blockState, 0);
    }

    /** 主手物品栈（不复制；调用方只在同步块内读取）；无背包/空手/异常返回 null。 */
    private static ItemStack heldItemOf(final int entityId) {
        try {
            final PlayerInventoryImpl inventory = inventoryOf(entityId);
            if (inventory == null) {
                return null;
            }
            synchronized (inventory) {
                final ItemStack stack = inventory.internalItem(inventory.getHeldItemSlot());
                return stack == null || stack.isEmpty() ? null : stack;
            }
        } catch (final RuntimeException | LinkageError ex) {
            return null;
        }
    }

    /** Pose and scale determine the eye level at which the native connection samples fluid. */
    public static double breakEyeHeight(int entityId) {
        var player = com.mcchajian.rt.player.PlayerRegistry.get(entityId);
        return player == null ? -1 : player.getEyeHeight();
    }

    /** No thread-bound world JNI calls are made by the connection-thread animation path. */
    public static int breakTicks(int blockState, int entityId, boolean grounded,
                                 double eyeY, int eyeState, int aboveState) {
        if (entityId > 0 && blockState >= 0 && blockState < BlockRegistry.STATE_COUNT && BlockRegistry.hasTable()) {
            var player = com.mcchajian.rt.player.PlayerRegistry.get(entityId);
            if (player != null) {
                return com.mcchajian.rt.bukkit.BlockMining.expectedTicks(
                        blockState, player, grounded, eyeY, eyeState, aboveState);
            }
        }
        return breakTicks(blockState, entityId);
    }

    /**
     * 第 48 轮（B3-2）：主手挖掘该方块的真实预期耗时（tick）；供 0x05 挖掘进度动画按
     * 真实硬度 + 工具速度推进。{@code -1} = 不可破坏；{@code -2} = 未知/不可用（native 回退
     * 旧 1.8 s 近似）。
     */
    public static int breakTicks(final int blockState, final int entityId) {
        try {
            if (!BlockRegistry.hasTable()) {
                return -2;
            }
            final String blockId = com.mcchajian.rt.command.builtin.BlockStates
                    .blockIdOfState(blockState);
            if (blockId == null || blockId.isEmpty()) {
                return -2;
            }
            final ItemStack held = entityId > 0 ? heldItemOf(entityId) : null;
            return BlockHarvest.breakTicks(blockId, blockState, BlockHarvest.heldOf(held));
        } catch (final RuntimeException | LinkageError ex) {
            return -2;
        }
    }

    /** 主手物品 → 方块破坏/战利品工具上下文（原版 Material 名或模组物品 id + 附魔）。 */
    public static com.mcchajian.rt.command.LootTables.ToolInfo heldToolInfo(final int entityId) {
        try {
            final PlayerInventoryImpl inventory = inventoryOf(entityId);
            if (inventory == null) {
                return null;
            }
            synchronized (inventory) {
                return com.mcchajian.rt.command.LootTables.ToolInfo.of(
                        inventory.internalItem(inventory.getHeldItemSlot()));
            }
        } catch (final RuntimeException | LinkageError ex) {
            return null;
        }
    }

    /**
     * 生存破块真实方块战利品表（第 31/34 轮）：按被破坏方块旧 state 解析方块 id + 真实属性，
     * 并带入破坏者主手工具上下文（shears / 时运 / 精准采集 / 工具类型）。
     */
    public static int[] evaluateBlockDrop(final int blockState, final int entityId) {
        return evaluateBlockDrop(blockState, entityId, null);
    }

    /** Fast gate for use-on-block packets. Never clone component payloads for unrelated items. */
    public static boolean hasBlockAction(int actor, int hand) {
        var inventory = actor > 0 ? inventoryOf(actor) : null;
        if (inventory == null || hand < 0 || hand > 1) return false;
        synchronized (inventory) {
            int slot = hand == 0 ? inventory.getHeldItemSlot() : InventoryLayout.SLOT_OFFHAND;
            var stack = inventory.internalItem(slot);
            return stack != null && !stack.isEmpty() && !stack.isModItem() &&
                    com.mcchajian.rt.bukkit.PlayerFieldItems.accepts(stack.getType());
        }
    }

    /** Network thread: no world lookups, plugin callbacks or durability changes here. */
    public static void captureBreakTool(int actor, int dimension, int x, int y, int z, int state) {
        MiningBreak.capture(actor, dimension, x, y, z, state);
    }

    public static int[] evaluateBlockDrop(int state, int actor, int dimension, int x, int y, int z) {
        return evaluateBlockDrop(state, actor, MiningBreak.forDrop(actor, dimension, x, y, z, state));
    }

    private static int[] evaluateBlockDrop(int blockState, int entityId, MiningBreak snapshot) {
        try {
            if (!BlockRegistry.hasTable()) {
                return null;
            }
            final String blockId = com.mcchajian.rt.command.builtin.BlockStates
                    .blockIdOfState(blockState);
            if (blockId == null || blockId.isEmpty()) {
                return null;
            }
            // 第 48 轮（B3-2）：真实正确工具门控——requiresCorrectToolForDrops 且主手工具
            // 不对时**不掉落**（返回空数组而非 null：不落回"方块自身物品"的旧回退路径）。
            // 模组方块（含无战利品表者）同样门控；entityId <= 0 的旧无操作者调用不门控。
            if (entityId > 0
                    && BlockHarvest.requiresCorrectTool(blockId, blockState)
                    && !BlockHarvest.isCorrectTool(blockId, blockState,
                            BlockHarvest.heldOf(snapshot == null ? heldItemOf(entityId) : snapshot.original()))) {
                return new int[0];
            }
            final java.util.Map<String, String> props =
                    com.mcchajian.rt.command.builtin.BlockStates.statePropsOf(blockState);
            final boolean propsKnown =
                    com.mcchajian.rt.command.builtin.BlockStates.statePropsKnown(blockState);
            final com.mcchajian.rt.command.LootTables.ToolInfo tool =
                    snapshot != null ? com.mcchajian.rt.command.LootTables.ToolInfo.of(snapshot.original())
                            : entityId > 0 ? heldToolInfo(entityId) : null;
            final java.util.List<ItemStack> loot = com.mcchajian.rt.command.LootTables
                    .evaluateBlock(blockId, props, tool, propsKnown,
                            entityId > 0 ? "minecraft:player" : null, false, null);
            if (loot == null) {
                return null;
            }
            final int[] out = new int[loot.size() * 2];
            int n = 0;
            for (final ItemStack stack : loot) {
                if (stack == null || stack.isEmpty() || stack.getAmount() <= 0) {
                    continue;
                }
                final int itemId = stack.isModItem()
                        ? stack.getModItemRuntimeId()
                        : ItemRegistryIds.idOf(stack.getType());
                if (itemId <= 0) {
                    continue;
                }
                out[n++] = itemId;
                out[n++] = stack.getAmount();
            }
            return java.util.Arrays.copyOf(out, n);
        } catch (final RuntimeException | LinkageError ex) {
            System.out.println("[loot] hand-break block table fallback for state=" + blockState
                    + ": " + ex.getMessage());
            return null;
        }
    }

    /**
     * 玩家主手击杀上下文（第 33 轮）：低 8 位 = 抢夺等级（{@code minecraft:looting}），
     * 第 8 位（0x100）= 主手带 {@code #minecraft:smelts_loot} 附魔（1.21.11 = 火焰附加）。
     * 无背包/空手/异常返回 0。
     */
    public static int heldLootContext(final int entityId) {
        try {
            final PlayerInventoryImpl inventory = inventoryOf(entityId);
            if (inventory == null) {
                return 0;
            }
            synchronized (inventory) {
                final ItemStack stack = inventory.internalItem(inventory.getHeldItemSlot());
                if (stack == null || stack.isEmpty()) {
                    return 0;
                }
                final int looting = Math.max(0, Math.min(255,
                        stack.getEnchantmentLevel(org.bukkit.enchantments.Enchantment.LOOTING)));
                final int fire = stack.getEnchantmentLevel(
                        org.bukkit.enchantments.Enchantment.FIRE_ASPECT) > 0 ? 0x100 : 0;
                return looting | fire;
            }
        } catch (final RuntimeException | LinkageError ex) {
            return 0;
        }
    }

    /** state → 方块名（掉落日志用）；注册表未挂载/越界返回 {@code ""}。 */
    public static String materialNameOfState(final int blockState) {
        final String modBlockId = com.mcchajian.rt.mixin.RealShadowRuntime
                .runtimeBlockIdOfState(blockState);
        if (modBlockId != null) {
            return modBlockId;
        }
        if (!BlockRegistry.hasTable()) {
            return "";
        }
        final Material material = BlockRegistry.materialOfState(blockState);
        return (material == null) ? "" : material.name();
    }

    /**
     * 方块 state → 网络 item registry id（P1-10 掉落物实体用：Add Entity +
     * Set Entity Data(0x61) 的 ItemStack 需要真实 itemId）。
     *
     * @param blockState 被破坏方块的 state（来自 store 写前读值）
     * @return item registry id（&gt;0）；-1 = air/该 state 无对应物品/注册表未挂载
     *         （调用方据此**不生成**掉落物，绝不编造 item id）
     */
    public static int networkItemIdOfState(final int blockState) {
        final String modBlockId = com.mcchajian.rt.mixin.RealShadowRuntime
                .runtimeBlockIdOfState(blockState);
        if (modBlockId != null) {
            return ModItemRegistry.runtimeIdFor(modBlockId);
        }
        if (!BlockRegistry.hasTable()) {
            return -1;
        }
        final Material material = BlockRegistry.materialOfState(blockState);
        if (material == null || material == Material.AIR) {
            return -1;
        }
        return ItemRegistryIds.idOf(material);
    }

    // ==================================================================
    // 诊断
    // ==================================================================

    /** 背包概览（进服/断线日志用；ASCII）。 */
    public static String inventorySummary() {
        return inventorySummary(0);
    }

    /** L-P2-04：该网络实体自己的背包概览（进服/断线日志用）。 */
    public static String inventorySummary(final int entityId) {
        final PlayerInventoryImpl inventory = inventoryOf(entityId);
        if (inventory == null) {
            return "inventory=<not registered>";
        }
        return inventory.describe() + " defaults={" + InventoryDefaults.describe() + "}";
    }

    /** 读环境变量 {@value #PICKUP_TRACE_ENV}：1/true 开启拾取路由诊断，其余关闭。 */
    private static boolean pickupTraceFromEnv() {
        final String value = System.getenv(PICKUP_TRACE_ENV);
        if (value == null) {
            return false;
        }
        final String trimmed = value.trim();
        return trimmed.equals("1") || trimmed.equalsIgnoreCase("true");
    }

    /**
     * 拾取路由诊断（默认关闭）：打印本次 upcall 的 playerEntityId / itemId / count /
     * 实际放入件数，以及**每个已登记玩家背包**中该材料的总量（验收证据：A 捡 → 只有
     * A 的数字变化，B 不变）。{@code placed == -2} 表示没有该玩家背包（明确未放入）。
     *
     * <p>只在 {@value #PICKUP_TRACE_ENV}=1 时输出；不参与路由/返回值。
     */
    public static void tracePickupRoute(final int playerEntityId, final int itemId,
                                        final int count, final int placed,
                                        final org.bukkit.Material material) {
        if (!PICKUP_TRACE) {
            return;
        }
        final String materialName = (material == null) ? "<null>" : material.name();
        System.out.println("[inventory-trace] pickup playerEntityId=" + playerEntityId
                + " itemId=" + itemId + " count=" + count + " placed=" + placed
                + " material=" + materialName);
        final java.util.TreeMap<Integer, PlayerInventoryImpl> snapshot =
                new java.util.TreeMap<>(BY_ENTITY_ID);
        for (final java.util.Map.Entry<Integer, PlayerInventoryImpl> entry : snapshot.entrySet()) {
            final PlayerInventoryImpl inventory = entry.getValue();
            if (inventory == null) {
                continue;
            }
            System.out.println("[inventory-trace]  entityId=" + entry.getKey()
                    + " materialTotal=" + inventory.totalAmount(material)
                    + " " + inventory.describe());
        }
        final PlayerInventoryImpl fallback = registered;
        System.out.println("[inventory-trace]  default="
                + (fallback == null ? "<null>" : fallback.describe()));
    }

    /**
     * 若设置了 {@value #SELFTEST_ENV}，跑一遍背包自检（默认关闭、默认运行零输出）。
     *
     * <p>由 {@code McPlayer} 构造时调用一次（此时 C++ 注册表镜像已由宿主注入，
     * 放块 state 解析子项可以真实执行）。
     */
    public static void runSelfTestIfRequested() {
        final String value = System.getenv(SELFTEST_ENV);
        if (value == null) {
            return;
        }
        final String trimmed = value.trim();
        if (!trimmed.equals("1") && !trimmed.equalsIgnoreCase("true")) {
            return;
        }
        InventorySelfTest.run(registered);
        com.mcchajian.rt.inventory.ItemMetaSelfTest.runIfRequested();
    }
}
