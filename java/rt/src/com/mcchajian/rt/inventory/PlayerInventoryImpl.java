package com.mcchajian.rt.inventory;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.ListIterator;
import java.util.Map;
import java.util.function.Consumer;

import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.entity.HumanEntity;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;

/**
 * 玩家背包的<b>真实实现类</b>（取代 P5 的动态代理壳）。
 *
 * <p>存储是 41 个真实 {@link ItemStack} 槽位（布局见 {@link InventoryLayout}）：
 * 36 主背包（0..8 热键栏、9..35 背包）+ 4 护甲（36 靴 / 37 腿 / 38 胸甲 / 39 头盔）
 * + 1 副手（40）。所有读写都是真实内存操作；没有"看起来合理的假值"：
 * <ul>
 *   <li>空槽 = {@code null}（与 CraftBukkit {@code getItem} 的空槽语义一致）；</li>
 *   <li>Bukkit 明确要求"不支持"的槽（{@link EquipmentSlot#BODY}/{@link EquipmentSlot#SADDLE}，
 *       玩家背包没有这些槽）→ 抛 {@link UnsupportedOperationException} 写清缺什么；</li>
 *   <li>{@link #getViewers()} 恒空列表：本运行时没有"谁打开了此背包"的查看者跟踪，
 *       空列表是真实状态（不是编造）；</li>
 *   <li>{@link #getLocation()} = 持有者位置；无持有者时返回 {@code null}（不编造坐标）。</li>
 * </ul>
 *
 * <p><b>线程安全</b>：本运行时同一背包会被 Java tick 线程（插件）与网络连接线程
 * （C++ 经 JNI 调用 {@link InventoryBridge}）同时访问，因此所有公开方法都
 * {@code synchronized}。操作都很短（数组读写/小循环），不会引入可观察的停顿。
 *
 * <p>Bukkit 单槽和批量 API 保留可变物品的对象身份。容器事务会跳过暴露给 Bukkit 的槽，
 * 因为外部可在背包锁之外修改这些物品。
 */
public final class PlayerInventoryImpl implements PlayerInventory {

    /** 持有者（玩家）；允许 {@code null}（离线/测试用背包）。 */
    private final HumanEntity holder;

    /** 41 个真实槽位。{@code null} 表示空槽或无法投影为 Bukkit 物品。 */
    private final ItemStack[] slots = new ItemStack[InventoryLayout.SIZE];

    /** 槽里的对象已交给外部，或是组件尚未解码的存档投影。仅在背包 monitor 内访问。 */
    private final boolean[] unverified = new boolean[InventoryLayout.SIZE];

    /** 原槽的未解码存档来源。普通 Bukkit 对象别名不具备这个来源。 */
    private final OpaqueOrigin[] opaqueOrigins = new OpaqueOrigin[InventoryLayout.SIZE];

    private record OpaqueOrigin(String id, int count, Material material, ItemStack projection) {
        boolean matches(final ItemStack current) {
            return current == projection && (current == null || (current.getType() == material
                    && current.getAmount() == count && !current.hasItemMeta()));
        }
    }

    /** 磁盘存档快照，payload 为 null 时由 native 保留原槽的存档数据。 */
    public record SavedItem(String id, int count, byte[] payload) {}

    /** 当前 hotbar 索引（0..8）。 */
    private int heldSlot;

    private Consumer<Material> committedStackListener;

    /** The runtime listener only queues events. It must not send packets or call plugins under this lock. */
    public synchronized void setCommittedStackListener(final Consumer<Material> listener) {
        committedStackListener = listener;
    }

    private void stackCommitted(final ItemStack item) {
        if (committedStackListener != null && !isEmpty(item)) {
            committedStackListener.accept(item.getType());
        }
    }

    /** 单槽最大堆叠数（Bukkit 默认 64；{@link #setMaxStackSize(int)} 可改）。 */
    private int maxStackSize = 64;

    /**
     * 创建一个空背包（41 槽全空）。
     *
     * @param holder 背包持有者（玩家句柄；可为 {@code null}，表示无持有者上下文）
     */
    public PlayerInventoryImpl(final HumanEntity holder) {
        this.holder = holder;
    }

    // ==================================================================
    // 槽位原语
    // ==================================================================

    private ItemStack exposeSlot(final int index) {
        final ItemStack item = slots[index];
        if (item != null) {
            unverified[index] = true;
        }
        return item;
    }

    private ItemStack[] exposeSlots(final int from, final int to) {
        final ItemStack[] result = Arrays.copyOfRange(slots, from, to);
        for (int index = from; index < to; index++) {
            if (slots[index] != null) {
                unverified[index] = true;
            }
        }
        return result;
    }

    private void setAliasedSlot(final int index, final ItemStack item) {
        final OpaqueOrigin origin = opaqueOrigins[index];
        if (origin != null && (item == null || item != origin.projection())) {
            opaqueOrigins[index] = null;
        }
        slots[index] = item;
        unverified[index] = item != null;
        stackCommitted(item);
    }

    /** 调用方持有背包 monitor。引用只供运行时同步读取或锁内修改。 */
    ItemStack internalItem(final int index) {
        return slots[index];
    }

    /** 调用方持有背包 monitor。写入独占的值或清空槽。 */
    void setInternalItem(final int index, final ItemStack item) {
        replaceInternalItem(index, item);
        stackCommitted(item);
    }

    /**
     * 命令类写回（B1b）：把命令自己创建/克隆的独占栈写入并标记为容器事务可信
     * （unverified=false）。公开 Bukkit setter 无法证明调用方不保留别名，因此会保持
     * unverified；这里调用方显式传 clone，故可安全进入容器事务。
     */
    public void setVerifiedItem(final int index, final ItemStack item) {
        synchronized (this) {
            if (index < 0 || index >= slots.length) {
                return;
            }
            setInternalItem(index, item);
        }
    }

    private void replaceInternalItem(final int index, final ItemStack item) {
        slots[index] = item;
        unverified[index] = false;
        opaqueOrigins[index] = null;
    }

    private static boolean canProject(final Material material) {
        return material != null && !material.isAir() && ItemRegistryIds.idOf(material) > 0;
    }

    /** Installs an exclusively owned stack decoded from disk, including its components. */
    public synchronized boolean setLoadedItem(final int index, final ItemStack item) {
        if (index < 0 || index >= slots.length || isEmpty(item)
                || (!item.isModItem() && !canProject(item.getType()))) {
            return false;
        }
        replaceInternalItem(index, item);
        return true;
    }

    /** Loads a legacy prototype projection without exposing it to container transactions. */
    public synchronized boolean setLoadedItem(final int index, final Material material,
                                               final int count, final boolean confirmedPrototype) {
        if (index < 0 || index >= slots.length || count <= 0 || !canProject(material)) {
            return false;
        }
        if (confirmedPrototype) {
            return setLoadedItem(index, new ItemStack(material, count));
        }
        return setLoadedOpaqueItem(index, material.getKey().toString(), material, count);
    }

    /** Retains the disk identity even when no Bukkit stack can represent the item. */
    public synchronized boolean setLoadedOpaqueItem(final int index, final String id,
                                                     final Material material, final int count) {
        if (index < 0 || index >= slots.length || count <= 0 || id == null || id.isEmpty()) {
            return false;
        }
        final ItemStack projection = canProject(material) ? new ItemStack(material, count) : null;
        slots[index] = projection;
        unverified[index] = true;
        opaqueOrigins[index] = new OpaqueOrigin(id, count, material, projection);
        return true;
    }

    /** Encodes the slot without exposing its mutable stack or weakening container reliability. */
    public synchronized SavedItem getSavedItem(final int index) {
        final int slot = InventoryLayout.checkSlot(index);
        final ItemStack item = slots[slot];
        final OpaqueOrigin origin = opaqueOrigins[slot];
        if (origin != null) {
            if (!origin.matches(item)) {
                throw new IllegalArgumentException("Modified opaque item cannot be saved losslessly: "
                        + origin.id());
            }
            return new SavedItem(origin.id(), origin.count(), null);
        }
        if (isEmpty(item)) {
            return null;
        }
        if (item.isModItem()) {
            // Mod items persist by namespaced id with the prototype payload marker ("1").
            return new SavedItem(item.getModItemId(), item.getAmount(), new byte[0]);
        }
        final Material material = item.getType();
        if (!canProject(material)) {
            throw new IllegalArgumentException("Item has no disk registry ID: " + material);
        }
        final byte[] payload = ContainerStackCodec.encodeDiskStack(item);
        if (payload == null) {
            throw new IllegalArgumentException("Item has no disk encoding: " + material);
        }
        return new SavedItem(material.getKey().toString(), item.getAmount(), payload);
    }

    /** 读取槽的所有权/存档来源是否已确认，且不暴露物品对象。 */
    public synchronized boolean isContainerItemReliable(final int index) {
        return !unverified[InventoryLayout.checkSlot(index)];
    }

    /** 同一 monitor 下使用。替换数组来自已经验证和分配完毕的事务。 */
    void publishContainerItems(final ItemStack[] after, final long changed) {
        for (int index = 0; index < InventoryLayout.SIZE; index++) {
            if ((changed & (1L << index)) != 0) {
                setInternalItem(index, after[index]);
            }
        }
    }

    /** 把 {@link EquipmentSlot} 映射成 0..40 的本地槽号；玩家没有的槽明确抛 UOE。 */
    private int indexOf(final EquipmentSlot equipmentSlot) {
        if (equipmentSlot == null) {
            throw new IllegalArgumentException("EquipmentSlot == null");
        }
        switch (equipmentSlot) {
            case HAND:
                return heldSlot;
            case OFF_HAND:
                return InventoryLayout.SLOT_OFFHAND;
            case HEAD:
                return InventoryLayout.SLOT_HELMET;
            case CHEST:
                return InventoryLayout.SLOT_CHESTPLATE;
            case LEGS:
                return InventoryLayout.SLOT_LEGGINGS;
            case FEET:
                return InventoryLayout.SLOT_BOOTS;
            default:
                throw new UnsupportedOperationException(
                        "not implemented: PlayerInventory.slot " + equipmentSlot
                                + "（玩家背包只有主手/副手/4 护甲槽，没有 "
                                + equipmentSlot + " 槽）");
        }
    }

    /** 槽是否算空（{@code null} / AIR / amount<=0）。 */
    private static boolean isEmpty(final ItemStack item) {
        return item == null || item.isEmpty();
    }

    /** 两件物品能否合并（{@link ItemStack#isSimilar(ItemStack)}，与 Bukkit 堆叠语义一致）。 */
    private static boolean sameKind(final ItemStack a, final ItemStack b) {
        return a != null && b != null && a.isSimilar(b);
    }

    // ==================================================================
    // Inventory：尺寸 / 上限
    // ==================================================================

    @Override
    public synchronized int getSize() {
        return InventoryLayout.SIZE;
    }

    @Override
    public synchronized int getMaxStackSize() {
        return maxStackSize;
    }

    @Override
    public synchronized void setMaxStackSize(final int size) {
        if (size <= 0) {
            throw new IllegalArgumentException("maxStackSize 必须 > 0: " + size);
        }
        this.maxStackSize = size;
    }

    // ==================================================================
    // Inventory：单槽读写
    // ==================================================================

    @Override
    public synchronized ItemStack getItem(final int slot) {
        return exposeSlot(InventoryLayout.checkSlot(slot));
    }

    @Override
    public synchronized void setItem(final int slot, final ItemStack item) {
        setAliasedSlot(InventoryLayout.checkSlot(slot), item);
    }

    @Override
    public synchronized ItemStack getItem(final EquipmentSlot equipmentSlot) {
        return exposeSlot(indexOf(equipmentSlot));
    }

    @Override
    public synchronized void setItem(final EquipmentSlot equipmentSlot, final ItemStack item) {
        setAliasedSlot(indexOf(equipmentSlot), item);
    }

    // ==================================================================
    // Inventory：整体内容
    // ==================================================================

    @Override
    public synchronized ItemStack[] getContents() {
        return exposeSlots(0, InventoryLayout.SIZE);
    }

    @Override
    public synchronized void setContents(final ItemStack[] items) {
        if (items == null) {
            throw new IllegalArgumentException("items == null");
        }
        copyInto(items, 0, InventoryLayout.SIZE);
    }

    @Override
    public synchronized ItemStack[] getStorageContents() {
        return exposeSlots(0, InventoryLayout.STORAGE_SIZE);
    }

    @Override
    public synchronized void setStorageContents(final ItemStack[] items) {
        if (items == null) {
            throw new IllegalArgumentException("items == null");
        }
        copyInto(items, 0, InventoryLayout.STORAGE_SIZE);
    }

    @Override
    public synchronized ItemStack[] getArmorContents() {
        return exposeSlots(InventoryLayout.STORAGE_SIZE,
                InventoryLayout.STORAGE_SIZE + InventoryLayout.ARMOR_SIZE);
    }

    @Override
    public synchronized void setArmorContents(final ItemStack[] items) {
        if (items == null) {
            throw new IllegalArgumentException("items == null");
        }
        copyInto(items, InventoryLayout.STORAGE_SIZE,
                InventoryLayout.STORAGE_SIZE + InventoryLayout.ARMOR_SIZE);
    }

    @Override
    public synchronized ItemStack[] getExtraContents() {
        return exposeSlots(InventoryLayout.SLOT_OFFHAND,
                InventoryLayout.SLOT_OFFHAND + InventoryLayout.OFFHAND_SIZE);
    }

    @Override
    public synchronized void setExtraContents(final ItemStack[] items) {
        if (items == null) {
            throw new IllegalArgumentException("items == null");
        }
        copyInto(items, InventoryLayout.SLOT_OFFHAND,
                InventoryLayout.SLOT_OFFHAND + InventoryLayout.OFFHAND_SIZE);
    }

    /** 语义同 Bukkit：只覆盖给定区间，缺省槽清空，多余元素忽略。 */
    private void copyInto(final ItemStack[] items, final int from, final int to) {
        for (int i = from; i < to; i++) {
            final int rel = i - from;
            setAliasedSlot(i, (rel < items.length) ? items[rel] : null);
        }
    }

    // ==================================================================
    // Inventory：addItem / removeItem（真实堆叠/扣减）
    // ==================================================================

    @Override
    public synchronized HashMap<Integer, ItemStack> addItem(final ItemStack... items) {
        if (items == null) {
            throw new IllegalArgumentException("items == null");
        }
        final HashMap<Integer, ItemStack> leftover = new HashMap<>();
        for (int i = 0; i < items.length; i++) {
            final ItemStack input = items[i];
            if (input == null) {
                throw new IllegalArgumentException("items[" + i + "] == null");
            }
            final int remaining = addInternal(input);
            if (remaining > 0) {
                final ItemStack rest = input.clone();
                rest.setAmount(remaining);
                leftover.put(Integer.valueOf(i), rest);
            }
        }
        return leftover;
    }

    /**
     * 真实"加物品"核心（先并同种未满堆叠，再填空槽），返回未能放下的剩余数量。
     *
     * <p>与 {@link #addItem(ItemStack...)} 同一套语义；拆出来是为了让"掉落入包"知道
     * <b>第一件物品落到哪个槽</b>（{@link #addItemReportSlot(ItemStack)}），从而只发
     * 单槽 {@code Set Player Inventory(0x6A)} 而不是整包 46 槽（破块热路径优化）。
     */
    private int addInternal(final ItemStack input) {
        int remaining = input.getAmount();
        if (remaining <= 0) {
            return 0;  // 0/负数数量：无物可加（保持 Bukkit 宽容语义）
        }
        final int max = input.getMaxStackSize();
        // 1) 先并入已有的同种未满堆叠（存储 + 护甲 + 副手，与 CraftInventory 遍历 41 槽一致）。
        for (int s = 0; s < InventoryLayout.SIZE && remaining > 0; s++) {
            final ItemStack existing = slots[s];
            if (!sameKind(existing, input)) {
                continue;
            }
            final int space = max - existing.getAmount();
            if (space <= 0) {
                continue;
            }
            final int moved = Math.min(space, remaining);
            existing.setAmount(existing.getAmount() + moved);
            stackCommitted(existing);
            remaining -= moved;
        }
        // 2) 再放进空槽。
        for (int s = 0; s < InventoryLayout.SIZE && remaining > 0; s++) {
            if (slots[s] != null || opaqueOrigins[s] != null) {
                continue;
            }
            final int moved = Math.min(max, remaining);
            final ItemStack placed = input.clone();
            placed.setAmount(moved);
            // A foreign clone can alias the input. The runtime clone also shares nested PDC
            // payloads and its network-byte cache with the input supplied by the caller.
            setInternalItem(s, placed);
            unverified[s] = input.getClass() != ItemStack.class
                    || (input.hasItemMeta()
                    && ((ItemMetaImpl) input.getItemMeta()).customData != null);
            remaining -= moved;
        }
        return remaining;
    }

    /**
     * 与 {@link #addItem(ItemStack...)} 相同地加入一件物品，并报告第一件落位的本地槽。
     *
     * <p>返回打包 {@code long}：低 16 位 = 实际放入数量（0 = 没放下），
     * 16..22 位 = 第一件落位槽（0..40，-1/全 0 表示未知/未放入）。
     * 用于破块掉落只同步变化的槽（审计性能优化：避免每次破块都发 46 槽整包）。
     */
    public synchronized long addItemReportSlot(final ItemStack item) {
        if (item == null) {
            throw new IllegalArgumentException("item == null");
        }
        final int before = item.getAmount();
        if (before <= 0) {
            return 0L;
        }
        final int oldFirstEmpty = firstEmpty();
        // 预测落位槽：先找可合并的同种未满堆叠，否则第一个空槽（与 addInternal 顺序一致）。
        int slot = -1;
        final int max = item.getMaxStackSize();
        for (int s = 0; s < InventoryLayout.SIZE; s++) {
            final ItemStack existing = slots[s];
            if (sameKind(existing, item) && existing.getAmount() < max) {
                slot = s;
                break;
            }
        }
        if (slot < 0) {
            slot = oldFirstEmpty;
        }
        final int remaining = addInternal(item);
        final int added = before - remaining;
        if (added <= 0) {
            return 0L;
        }
        return ((long) added & 0xFFFFL) | (((long) slot & 0x3FL) << 16);
    }

    @Override
    public synchronized HashMap<Integer, ItemStack> removeItem(final ItemStack... items) {
        return removeItems(0, InventoryLayout.STORAGE_SIZE, items);
    }

    @Override
    public synchronized HashMap<Integer, ItemStack> removeItemAnySlot(final ItemStack... items) {
        return removeItems(0, InventoryLayout.SIZE, items);
    }

    /**
     * 从 {@code [from,to)} 槽扣减给定物品（按 type+durability 相似，忽略数量）。
     * 返回"没扣掉的部分"（Bukkit 语义：key = 入参下标，value = 剩余数量）。
     */
    private HashMap<Integer, ItemStack> removeItems(final int from, final int to,
                                                     final ItemStack... items) {
        if (items == null) {
            throw new IllegalArgumentException("items == null");
        }
        final HashMap<Integer, ItemStack> leftover = new HashMap<>();
        for (int i = 0; i < items.length; i++) {
            final ItemStack input = items[i];
            if (input == null) {
                throw new IllegalArgumentException("items[" + i + "] == null");
            }
            int remaining = input.getAmount();
            if (remaining <= 0) {
                continue;
            }
            for (int s = from; s < to && remaining > 0; s++) {
                final ItemStack existing = slots[s];
                if (!sameKind(existing, input)) {
                    continue;
                }
                final int taken = Math.min(existing.getAmount(), remaining);
                final int left = existing.getAmount() - taken;
                remaining -= taken;
                if (left <= 0) {
                    setInternalItem(s, null);
                } else {
                    existing.setAmount(left);
                }
            }
            if (remaining > 0) {
                final ItemStack rest = input.clone();
                rest.setAmount(remaining);
                leftover.put(Integer.valueOf(i), rest);
            }
        }
        return leftover;
    }

    // ==================================================================
    // Inventory：查询
    // ==================================================================

    @Override
    public synchronized boolean contains(final Material material) {
        if (material == null) {
            throw new IllegalArgumentException("material == null");
        }
        for (final ItemStack item : slots) {
            if (item != null && item.getType() == material) {
                return true;
            }
        }
        return false;
    }

    @Override
    public synchronized boolean contains(final ItemStack item) {
        if (item == null) {
            throw new IllegalArgumentException("item == null");
        }
        return countSimilar(item, 0, InventoryLayout.SIZE) >= item.getAmount();
    }

    @Override
    public synchronized boolean contains(final Material material, final int amount) {
        if (material == null) {
            throw new IllegalArgumentException("material == null");
        }
        return countMaterial(material, 0, InventoryLayout.SIZE) >= amount;
    }

    @Override
    public synchronized boolean contains(final ItemStack item, final int amount) {
        if (item == null) {
            throw new IllegalArgumentException("item == null");
        }
        return countSimilar(item, 0, InventoryLayout.SIZE) >= amount;
    }

    @Override
    public synchronized boolean containsAtLeast(final ItemStack item, final int amount) {
        if (item == null) {
            throw new IllegalArgumentException("item == null");
        }
        return countSimilar(item, 0, InventoryLayout.SIZE) >= amount;
    }

    @Override
    public synchronized HashMap<Integer, ? extends ItemStack> all(final Material material) {
        if (material == null) {
            throw new IllegalArgumentException("material == null");
        }
        final HashMap<Integer, ItemStack> found = new HashMap<>();
        for (int s = 0; s < InventoryLayout.SIZE; s++) {
            final ItemStack item = slots[s];
            if (item != null && item.getType() == material) {
                found.put(Integer.valueOf(s), exposeSlot(s));
            }
        }
        return found;
    }

    @Override
    public synchronized HashMap<Integer, ? extends ItemStack> all(final ItemStack item) {
        if (item == null) {
            throw new IllegalArgumentException("item == null");
        }
        final HashMap<Integer, ItemStack> found = new HashMap<>();
        for (int s = 0; s < InventoryLayout.SIZE; s++) {
            if (sameKind(slots[s], item)) {
                found.put(Integer.valueOf(s), exposeSlot(s));
            }
        }
        return found;
    }

    @Override
    public synchronized int first(final Material material) {
        if (material == null) {
            throw new IllegalArgumentException("material == null");
        }
        for (int s = 0; s < InventoryLayout.SIZE; s++) {
            final ItemStack item = slots[s];
            if (item != null && item.getType() == material) {
                return s;
            }
        }
        return -1;
    }

    @Override
    public synchronized int first(final ItemStack item) {
        if (item == null) {
            throw new IllegalArgumentException("item == null");
        }
        for (int s = 0; s < InventoryLayout.SIZE; s++) {
            if (sameKind(slots[s], item)) {
                return s;
            }
        }
        return -1;
    }

    @Override
    public synchronized int firstEmpty() {
        for (int s = 0; s < InventoryLayout.SIZE; s++) {
            if (slots[s] == null && opaqueOrigins[s] == null) {
                return s;
            }
        }
        return -1;
    }

    @Override
    public synchronized boolean isEmpty() {
        for (final ItemStack item : slots) {
            if (item != null && !item.isEmpty()) {
                return false;
            }
        }
        return true;
    }

    // ==================================================================
    // Inventory：删除 / 清空
    // ==================================================================

    @Override
    public synchronized void remove(final Material material) {
        if (material == null) {
            throw new IllegalArgumentException("material == null");
        }
        for (int s = 0; s < InventoryLayout.SIZE; s++) {
            final ItemStack item = slots[s];
            if (item != null && item.getType() == material) {
                setInternalItem(s, null);
            }
        }
    }

    @Override
    public synchronized void remove(final ItemStack item) {
        if (item == null) {
            throw new IllegalArgumentException("item == null");
        }
        for (int s = 0; s < InventoryLayout.SIZE; s++) {
            if (sameKind(slots[s], item)) {
                setInternalItem(s, null);
            }
        }
    }

    @Override
    public synchronized void clear(final int slot) {
        setInternalItem(InventoryLayout.checkSlot(slot), null);
    }

    @Override
    public synchronized void clear() {
        Arrays.fill(slots, null);
        Arrays.fill(unverified, false);
        Arrays.fill(opaqueOrigins, null);
    }

    // ==================================================================
    // Inventory：其余接口
    // ==================================================================

    @Override
    public synchronized int close() {
        // 本运行时没有容器界面会话需要关闭：返回 0（真实无副作用）。
        return 0;
    }

    @Override
    public synchronized List<HumanEntity> getViewers() {
        // 本运行时没有"谁正在查看此背包"的跟踪（无 GUI/InventoryView 子系统），
        // 空列表是真实状态，不是编造的假值。
        return Collections.emptyList();
    }

    @Override
    public InventoryType getType() {
        return InventoryType.PLAYER;
    }

    @Override
    public HumanEntity getHolder() {
        return holder;
    }

    @Override
    public InventoryHolder getHolder(final boolean useSnapshot) {
        // 持有者是玩家句柄本身，快照/非快照没有区别（不复制玩家对象）。
        return holder;
    }

    @Override
    public synchronized ListIterator<ItemStack> iterator() {
        return Arrays.asList(getContents()).listIterator();
    }

    @Override
    public synchronized ListIterator<ItemStack> iterator(final int index) {
        return Arrays.asList(getContents()).listIterator(index);
    }

    @Override
    public Location getLocation() {
        return (holder == null) ? null : holder.getLocation();
    }

    // ==================================================================
    // PlayerInventory：主手 / 副手 / 护甲 / hotbar
    // ==================================================================

    /**
     * <b>原子</b>扣减主手物品（读数量 + 递减 + 判空全部在同一把锁内）。
     *
     * <p>正确性（审计 #2 高危）：调用方**不能**先 {@link #getItemInMainHand()} 再在锁外改
     * {@code ItemStack.setAmount()} —— 那返回的是内部槽的真实引用，锁外的 read-modify-write
     * 会在两个网络连接线程并发放块时丢更新（1 个物品放 2 个方块）。所有"读+改"必须走这里。
     *
     * @param amount 扣减数量（&gt;0）
     * @return 扣减后剩余数量；0 = 已用完且槽已清空；-1 = 主手本来就没有物品（不改动）
     */
    public synchronized int consumeMainHand(final int amount) {
        final ItemStack stack = slots[heldSlot];
        if (stack == null || stack.isEmpty()) {
            return -1;
        }
        final int consume = Math.max(1, amount);
        final int left = stack.getAmount() - consume;
        if (left <= 0) {
            setInternalItem(heldSlot, null);
            return 0;
        }
        stack.setAmount(left);
        return left;
    }

    @Override
    public synchronized ItemStack getItemInMainHand() {
        return exposeSlot(heldSlot);
    }

    @Override
    public synchronized void setItemInMainHand(final ItemStack item) {
        setAliasedSlot(heldSlot, item);
    }

    @Override
    public synchronized ItemStack getItemInOffHand() {
        return exposeSlot(InventoryLayout.SLOT_OFFHAND);
    }

    @Override
    public synchronized void setItemInOffHand(final ItemStack item) {
        setAliasedSlot(InventoryLayout.SLOT_OFFHAND, item);
    }

    /** Bukkit 旧 API：等价于 {@link #getItemInMainHand()}（1.9+ 主手）。 */
    @Override
    public synchronized ItemStack getItemInHand() {
        return getItemInMainHand();
    }

    /** Bukkit 旧 API：等价于 {@link #setItemInMainHand(ItemStack)}。 */
    @Override
    public synchronized void setItemInHand(final ItemStack item) {
        setItemInMainHand(item);
    }

    @Override
    public synchronized ItemStack getHelmet() {
        return exposeSlot(InventoryLayout.SLOT_HELMET);
    }

    @Override
    public synchronized void setHelmet(final ItemStack item) {
        setAliasedSlot(InventoryLayout.SLOT_HELMET, item);
    }

    @Override
    public synchronized ItemStack getChestplate() {
        return exposeSlot(InventoryLayout.SLOT_CHESTPLATE);
    }

    @Override
    public synchronized void setChestplate(final ItemStack item) {
        setAliasedSlot(InventoryLayout.SLOT_CHESTPLATE, item);
    }

    @Override
    public synchronized ItemStack getLeggings() {
        return exposeSlot(InventoryLayout.SLOT_LEGGINGS);
    }

    @Override
    public synchronized void setLeggings(final ItemStack item) {
        setAliasedSlot(InventoryLayout.SLOT_LEGGINGS, item);
    }

    @Override
    public synchronized ItemStack getBoots() {
        return exposeSlot(InventoryLayout.SLOT_BOOTS);
    }

    @Override
    public synchronized void setBoots(final ItemStack item) {
        setAliasedSlot(InventoryLayout.SLOT_BOOTS, item);
    }

    @Override
    public synchronized int getHeldItemSlot() {
        return heldSlot;
    }

    @Override
    public synchronized void setHeldItemSlot(final int slot) {
        this.heldSlot = InventoryLayout.checkHeldSlot(slot);
    }

    // ==================================================================
    // 内部辅助（诊断/自检用；不是 Bukkit API 面）
    // ==================================================================

    /** 统计 {@code [from,to)} 槽里某 {@link Material} 的总数量（Material 语义忽略耐久）。 */
    synchronized int countMaterial(final Material material, final int from, final int to) {
        int count = 0;
        for (int s = from; s < to; s++) {
            final ItemStack item = slots[s];
            if (item != null && item.getType() == material) {
                count += item.getAmount();
            }
        }
        return count;
    }

    /** 统计 {@code [from,to)} 槽里与 {@code item} 相似（type+durability）的总数量。 */
    synchronized int countSimilar(final ItemStack item, final int from, final int to) {
        int count = 0;
        for (int s = from; s < to; s++) {
            if (sameKind(slots[s], item)) {
                count += slots[s].getAmount();
            }
        }
        return count;
    }

    /** 背包概览（日志/诊断用；ASCII，JNI NewStringUTF 可直接返回）。 */
    public synchronized String describe() {
        final StringBuilder text = new StringBuilder(160);
        text.append("size=").append(InventoryLayout.SIZE)
                .append(" held=").append(heldSlot);
        int used = 0;
        for (int s = 0; s < InventoryLayout.SIZE; s++) {
            final ItemStack item = slots[s];
            if (isEmpty(item)) {
                continue;
            }
            if (used == 0) {
                text.append(" items=");
            } else {
                text.append(',');
            }
            if (used < 8) {
                text.append(s).append(':').append(item.isModItem()
                                ? item.getModItemId() : String.valueOf(item.getType()))
                        .append('x').append(item.getAmount());
            }
            used++;
        }
        if (used > 8) {
            text.append(",...(").append(used).append(" stacks)");
        } else if (used == 0) {
            text.append(" items=<empty>");
        }
        return text.toString();
    }

    /** 诊断：全部槽中指定材料的总数量（拾取路由验收用；不参与背包逻辑）。 */
    public synchronized int totalAmount(final Material material) {
        if (material == null || material == Material.AIR) {
            return 0;
        }
        int total = 0;
        for (final ItemStack item : slots) {
            if (isEmpty(item)) {
                continue;
            }
            if (item.getType() == material) {
                total += item.getAmount();
            }
        }
        return total;
    }

    /** 全部槽的只读视图（测试用；返回的是数组快照，元素仍是真实存储引用）。 */
    synchronized List<ItemStack> slotList() {
        return new ArrayList<>(Arrays.asList(getContents()));
    }

    /** 诊断：内部 {@code slots} 数组长度（应恒为 41）。 */
    synchronized int slotArrayLength() {
        return slots.length;
    }

    /** 诊断：某序号槽是否为 {@code null}（不是"空物品"，是真正的空槽）。 */
    synchronized boolean isSlotNull(final int slot) {
        return slots[InventoryLayout.checkSlot(slot)] == null;
    }

    /** 诊断：{@link Map} 版全部内容（测试断言方便）。 */
    synchronized Map<Integer, ItemStack> asMap() {
        final Map<Integer, ItemStack> map = new HashMap<>();
        for (int s = 0; s < InventoryLayout.SIZE; s++) {
            if (slots[s] != null) {
                map.put(Integer.valueOf(s), exposeSlot(s));
            }
        }
        return map;
    }
}
