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
 * <p>Bukkit 物品可在背包锁之外被修改。容器点击只读独立快照，发布前复核受影响的
 * 物品。未变化的槽保留 Bukkit 引用，未解码存档和自定义物品子类不参与事务。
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
    private EquipmentFrame equipmentFrame;
    private InventoryFrame inventoryFrame;

    synchronized byte[] wireSnapshot(int request, long acknowledged) {
        if (request != InventoryFrame.ALL) return InventoryFrame.one(this, heldSlot, request);
        if (inventoryFrame == null) inventoryFrame = new InventoryFrame();
        return inventoryFrame.poll(this, heldSlot, acknowledged);
    }

    synchronized byte[] equipmentSnapshot(long acknowledged) {
        if (equipmentFrame == null) equipmentFrame = new EquipmentFrame();
        return equipmentFrame.poll(this, heldSlot, acknowledged);
    }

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
    /** Publish a private, completely decoded load in one inventory lock.
     * Opaque item projections and their originals must always move together. */
    public synchronized void installLoadedInventory(PlayerInventoryImpl decoded) {
        if (decoded == this || decoded.holder != holder) throw new IllegalArgumentException("Inventory owner");
        System.arraycopy(decoded.slots, 0, slots, 0, slots.length);
        System.arraycopy(decoded.unverified, 0, unverified, 0, slots.length);
        System.arraycopy(decoded.opaqueOrigins, 0, opaqueOrigins, 0, slots.length);
        heldSlot = decoded.heldSlot;
    }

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

    /** Id/count projection for commands. No mutable ItemStack or opaque payload escapes. */
    public record CommandItem(String id, int count) {}

    public synchronized CommandItem commandItem(final int index) {
        final int slot = index == -1 ? heldSlot : InventoryLayout.checkSlot(index);
        final ItemStack item = slots[slot];
        final OpaqueOrigin origin = opaqueOrigins[slot];
        if (origin != null) {
            if (!origin.matches(item)) {
                throw new IllegalArgumentException("Cannot read changed opaque stack: " + origin.id());
            }
            return new CommandItem(origin.id(), origin.count());
        }
        if (isEmpty(item)) return null;
        return new CommandItem(item.isModItem() ? item.getModItemId()
                : item.getType().getKey().toString(), item.getAmount());
    }

    /** Copy a command source without turning the backing slot into a Bukkit alias. */
    public synchronized ItemStack copyForCommand(final int index) {
        final int slot = index == -1 ? heldSlot : InventoryLayout.checkSlot(index);
        if (opaqueOrigins[slot] != null) {
            throw new IllegalArgumentException("Cannot copy opaque item components in slot " + slot);
        }
        return isEmpty(slots[slot]) ? null : slots[slot].clone();
    }

    // Project cursor and unpaid inputs into storage without modifying any
    // live stack. Both a forced close and saveData use exactly this packing
    // order. A failed insert leaves the entire input for native fallback.
    private ItemStack[] stageMenuReturns(List<ItemStack> inputs) {
        final ItemStack[] next = slots.clone();
        for (final ItemStack input : inputs) {
            if (isEmpty(input)) return null;
            int left = input.getAmount();
            final int cap = Math.min(maxStackSize, input.getMaxStackSize());
            for (int pass = 0; pass < 2 && left > 0; ++pass) {
                for (int slot = 0; slot < InventoryLayout.STORAGE_SIZE && left > 0; ++slot) {
                    if (opaqueOrigins[slot] != null || unverified[slot]) continue;
                    final ItemStack old = next[slot];
                    if (pass == 0 ? old == null || !sameKind(old, input) : old != null) continue;
                    final int count = old == null ? 0 : old.getAmount();
                    final int amount = Math.min(cap - count, left);
                    if (amount <= 0) continue;
                    final ItemStack replacement = (old == null ? input : old).clone();
                    replacement.setAmount(count + amount);
                    next[slot] = replacement;
                    left -= amount;
                }
            }
            if (left != 0) return null;
        }
        return next;
    }

    synchronized boolean returnMenuItem(ItemStack item) {
        final ItemStack[] borrowed = snapshotContainerAliases();
        long committed = 0;
        try {
            final var next = stageMenuReturns(List.of(item));
            if (next == null) return false;
            long changed = 0;
            for (int i = 0; i < InventoryLayout.STORAGE_SIZE; i++) {
                if (next[i] != slots[i]) changed |= 1L << i;
            }
            if (!unchangedContainerAliases(borrowed, changed)) return false;
            committed = changed;
            publishContainerItems(next, changed);
            return true;
        } finally {
            restoreContainerAliases(borrowed, committed);
        }
    }

    /** Returns a complete disk projection, with no changes to live menu or borrowed stacks. */
    public synchronized SavedItem[] savedWithMenu(List<ItemStack> inputs) {
        final ItemStack[] borrowed = snapshotContainerAliases();
        try {
            final var next = stageMenuReturns(inputs);
            if (next == null) throw new IllegalStateException("Insufficient inventory space for open menu");
            final var output = new SavedItem[slots.length];
            for (int i = 0; i < next.length; i++) output[i] = savedItem(i, next[i]);
            if (!unchangedContainerAliases(borrowed, -1L)) {
                throw new IllegalStateException("Inventory changed during open-menu save");
            }
            return output;
        } finally {
            restoreContainerAliases(borrowed, 0);
        }
    }

    /** The preview used by pickup events mirrors giveToStorage without exposing slots. */
    public synchronized int storageCapacityFor(ItemStack input) {
        if (isEmpty(input)) return 0;
        int limit = Math.min(maxStackSize, input.getMaxStackSize());
        int remaining = input.getAmount();
        for (int i = 0; i < InventoryLayout.STORAGE_SIZE && remaining > 0; ++i) {
            if (opaqueOrigins[i] != null) continue;
            var stack = slots[i];
            if (stack == null) remaining -= limit;
            else if (sameKind(stack, input)) remaining -= Math.max(0, limit - stack.getAmount());
        }
        return input.getAmount() - Math.max(0, remaining);
    }

    /** Command insertion never equips a spare armour or offhand slot, or merges into opaque data.
     * @return number that still needs to be delivered to the recipient
     */
    public synchronized int giveToStorage(final ItemStack input) {
        if (isEmpty(input)) throw new IllegalArgumentException("Cannot give an empty item stack");
        return addInternal(input, true);
    }

    /** Stage all independent copies before publishing any of a player's replacement slots. */
    public synchronized void replaceCommandSlots(final int first, final int count,
                                                  final List<ItemStack> values) {
        final int start = first == -1 ? heldSlot : InventoryLayout.checkSlot(first);
        if (count < 0 || count > (first == -1 ? 1 : slots.length - start)) {
            throw new IllegalArgumentException("Invalid slot range: " + first + " + " + count);
        }
        final ItemStack[] prepared = new ItemStack[count];
        for (int i = 0; i < Math.min(count, values.size()); ++i) {
            final ItemStack item = values.get(i);
            if (isEmpty(item) || item.getAmount() > item.getMaxStackSize()) {
                throw new IllegalArgumentException("Invalid replacement stack at slot " + (start + i));
            }
            prepared[i] = item.clone();
        }
        for (int i = 0; i < count; ++i) replaceInternalItem(start + i, prepared[i]);
        for (final ItemStack item : prepared) stackCommitted(item);
    }

    /** Only generated, independently owned copies can enter this package-local publication path. */
    synchronized void publishLoot(int[] indices, ItemStack[] additions) {
        if (indices.length != additions.length) throw new IllegalArgumentException("Loot slot count mismatch");
        long used = 0;
        for (int i = 0; i < indices.length; ++i) {
            int slot = indices[i];
            if (slot < 0 || slot >= InventoryLayout.STORAGE_SIZE || (used & (1L << slot)) != 0
                    || commandItem(slot) != null || isEmpty(additions[i])) {
                throw new IllegalStateException("Player inventory changed while filling loot");
            }
            used |= 1L << slot;
        }
        for (int i = 0; i < indices.length; ++i) replaceInternalItem(indices[i], additions[i]);
        for (ItemStack item : additions) stackCommitted(item);
    }

    /** Read without exporting stack aliases or marking a saved slot unverified.
     * Dye and other components do not change the leather armor material. */
    public synchronized boolean hasFreezeProtection() {
        for (int i = InventoryLayout.SLOT_BOOTS; i <= InventoryLayout.SLOT_HELMET; ++i) {
            final ItemStack item = slots[i];
            if (item == null || item.getAmount() <= 0) continue;
            final Material type = item.getType();
            if (type == Material.LEATHER_BOOTS || type == Material.LEATHER_LEGGINGS
                    || type == Material.LEATHER_CHESTPLATE || type == Material.LEATHER_HELMET) return true;
        }
        return false;
    }

    /** Encodes the slot without exposing its mutable stack or weakening container reliability. */
    public synchronized SavedItem getSavedItem(final int index) {
        final int slot = InventoryLayout.checkSlot(index);
        return savedItem(slot, slots[slot]);
    }

    private SavedItem savedItem(int slot, ItemStack item) {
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

    /**
     * Independent copies for PlayerDeathEvent. Reading a normal inventory through
     * getContents would expose mutable references and disable later container writes.
     * Unprojected disk stacks are left in their original slots on death.
     */
    public synchronized ItemStack[] deathSnapshot() {
        final ItemStack[] copy = new ItemStack[slots.length];
        for (int slot = 0; slot < slots.length; ++slot) {
            if (opaqueOrigins[slot] == null && !isEmpty(slots[slot])) {
                copy[slot] = slots[slot].clone();
            }
        }
        return copy;
    }

    private static final EquipmentSlot[] MENDABLE = {EquipmentSlot.HAND, EquipmentSlot.OFF_HAND,
            EquipmentSlot.HEAD, EquipmentSlot.CHEST, EquipmentSlot.LEGS, EquipmentSlot.FEET};

    /** Equipment snapshot for a single attack. A listener may replace any slot before wear commits. */
    public record CombatItem(int index, ItemStack before) {
        public CombatEquipmentData data() {
            return CombatEquipmentData.at(before.getType(), index < InventoryLayout.HOTBAR_SIZE ? -1 : index);
        }
    }

    /**
     * Multiple breaks can arrive before the next host tick. Only wear committed
     * through this path carries the token forward. Even an identical replacement
     * supplied by a plugin is a different stack and must never inherit a debit.
     */
    public record MiningHand(Object token, CombatItem item) {}
    private MiningHand miningHand;
    private ItemStack miningSource;

    synchronized MiningHand captureMiningHand() {
        final ItemStack held = slots[heldSlot];
        if (isEmpty(held)) {
            miningSource = null;
            return miningHand = null;
        }
        if (miningHand == null || held != miningSource || miningHand.item.index != heldSlot
                || !miningHand.item.before.equals(held)) {
            miningHand = new MiningHand(new Object(), new CombatItem(heldSlot, held.clone()));
            miningSource = held;
        }
        return miningHand;
    }

    public synchronized CombatItem currentMiningTool(MiningHand capture) {
        return capture != null && miningHand != null && capture.token == miningHand.token
                && miningSource == slots[heldSlot] && matchesEquipment(miningHand.item)
                ? miningHand.item : null;
    }

    public synchronized boolean commitMiningWear(MiningHand capture, CombatItem current, ItemStack next) {
        if (current == null || current != currentMiningTool(capture) || !publishCombatWear(current, next)) {
            return false;
        }
        miningSource = slots[current.index];
        miningHand = next == null ? null : new MiningHand(capture.token, new CombatItem(current.index, next));
        return true;
    }

    /** An owned value snapshot, never a plugin alias to the backing stack. */
    public record HandSlot(int index, int selected, ItemStack before) {
        public ItemStack proposal() { return before == null ? ItemStack.empty() : before.clone(); }
    }

    /** Null denotes an unrepresentable slot, a HandSlot with null before is empty. */
    public synchronized HandSlot handSlot(int index) {
        final int slot = index == -1 ? heldSlot : InventoryLayout.checkSlot(index);
        if (opaqueOrigins[slot] != null) return null;
        return new HandSlot(slot, heldSlot, isEmpty(slots[slot]) ? null : slots[slot].clone());
    }

    public synchronized HandSlot handSlot(EquipmentSlot equipment) {
        return handSlot(indexOf(equipment));
    }

    public synchronized boolean currentHandSlot(HandSlot slot) {
        if (slot == null || slot.selected != heldSlot || opaqueOrigins[slot.index] != null) return false;
        return slot.before == null ? isEmpty(slots[slot.index]) : slot.before.equals(slots[slot.index]);
    }

    /** Also detect replacement by an equal clone without handing out a mutable inventory reference. */
    public synchronized java.util.function.BooleanSupplier watchHand(HandSlot hand) {
        if (!currentHandSlot(hand)) return () -> false;
        var original = slots[hand.index];
        return () -> {
            synchronized (this) {
                return slots[hand.index] == original && currentHandSlot(hand);
            }
        };
    }

    /** Publish exactly one reserved throw against the hand captured before listener dispatch. */
    public synchronized boolean commitThrow(CombatItem current, boolean consume,
                                            java.util.function.BooleanSupplier publish) {
        if (!matchesEquipment(current) || (current.before.getType() != Material.ENDER_PEARL &&
                current.before.getType() != Material.EXPERIENCE_BOTTLE &&
                current.before.getType() != Material.FIREWORK_ROCKET &&
                current.before.getType() != Material.SPLASH_POTION &&
                current.before.getType() != Material.LINGERING_POTION &&
                current.before.getType() != Material.SNOWBALL && current.before.getType() != Material.EGG &&
                current.before.getType() != Material.BLUE_EGG && current.before.getType() != Material.BROWN_EGG) ||
                (current.index != heldSlot && current.index != InventoryLayout.SLOT_OFFHAND)) return false;
        return publishThrow(current.index, current.before, consume, publish);
    }

    /** The eye may be dropped back into the world as a plain item. Keep custom components in hand. */
    public synchronized boolean commitEnderEye(HandSlot hand, boolean consume,
                                               java.util.function.BooleanSupplier publish) {
        if (hand == null || (hand.index != heldSlot && hand.index != InventoryLayout.SLOT_OFFHAND)
                || !currentHandSlot(hand) || !plainEnderEye(slots[hand.index])) return false;
        return publishThrow(hand.index, hand.before, consume, publish);
    }

    /** The native row contains no ItemStack. Never discard a custom component patch. */
    public synchronized boolean commitEndCrystal(HandSlot hand, boolean consume,
                                                java.util.function.BooleanSupplier publish) {
        if (hand == null || (hand.index != heldSlot && hand.index != InventoryLayout.SLOT_OFFHAND)
                || !currentHandSlot(hand) || !plainEndCrystal(slots[hand.index])) return false;
        return publishThrow(hand.index, hand.before, consume, publish);
    }

    public static boolean plainEnderEye(ItemStack item) { return plainStack(item, Material.ENDER_EYE); }
    public static boolean plainEndCrystal(ItemStack item) { return plainStack(item, Material.END_CRYSTAL); }
    public static boolean plainGlassBottle(ItemStack item) { return plainStack(item, Material.GLASS_BOTTLE); }

    private static boolean plainStack(ItemStack item, Material material) {
        return item != null && item.getClass() == ItemStack.class && item.getType() == material
                && !item.isModItem() && !item.hasItemMeta() && item.getAmount() > 0
                && item.getAmount() <= item.getMaxStackSize();
    }

    private boolean publishThrow(int index, ItemStack before, boolean consume,
                                 java.util.function.BooleanSupplier publish) {
        ItemStack remaining = null;
        if (consume && before.getAmount() > 1) {
            remaining = before.clone();
            remaining.setAmount(remaining.getAmount() - 1);
        }
        if (!publish.getAsBoolean()) return false;
        if (consume) setInternalItem(index, remaining);
        return true;
    }

    private static boolean supportedArrow(Material type) {
        return type == Material.ARROW || type == Material.SPECTRAL_ARROW;
    }

    /** Fire only lossless stacks. Never discard an opaque slot or a custom projectile patch. */
    public synchronized java.util.List<HandSlot> plainArrows(CombatItem bow) {
        if (!matchesEquipment(bow)) return java.util.List.of();
        var result = new java.util.ArrayList<HandSlot>();
        final ItemStack plain = new ItemStack(Material.ARROW, 1);
        ItemStack spectral = null;
        for (int order = -2; order < 36; order++) {
            final int slot = order == -2 ? InventoryLayout.SLOT_OFFHAND : order == -1 ? heldSlot : order;
            if (slot == bow.index || (order >= 0 && slot == heldSlot) || opaqueOrigins[slot] != null ||
                    isEmpty(slots[slot])) continue;
            final ItemStack item = slots[slot];
            if (!supportedArrow(item.getType())) continue;
            if (item.getType() == Material.SPECTRAL_ARROW && spectral == null)
                spectral = new ItemStack(Material.SPECTRAL_ARROW, 1);
            if (!(item.getType() == Material.ARROW ? plain : spectral).isSimilar(item)) continue;
            result.add(handSlot(slot));
        }
        return result;
    }

    /**
     * Listener dispatch, wear calculation and native slot reservation happen before entry.
     * The publisher only consumes the ticket, without calling plugins or touching slots.
     */
    public synchronized boolean commitBow(CombatItem bow, HandSlot ammo, boolean consume,
                                          ItemStack replacement, java.util.function.BooleanSupplier publish) {
        if (!matchesEquipment(bow) ||
                (bow.before.getType() != Material.BOW && bow.before.getType() != Material.CROSSBOW) ||
                (bow.index != heldSlot && bow.index != InventoryLayout.SLOT_OFFHAND) ||
                (ammo != null && (ammo.index == bow.index || !currentHandSlot(ammo) ||
                        ammo.before == null || !supportedArrow(ammo.before.getType()))) ||
                (consume && ammo == null)) return false;
        ItemStack remaining = null;
        if (consume && ammo.before.getAmount() > 1) {
            remaining = ammo.before.clone();
            remaining.setAmount(remaining.getAmount() - 1);
        }
        if (!publish.getAsBoolean()) return false;
        if (replacement != bow.before) setInternalItem(bow.index, replacement);
        if (consume) setInternalItem(ammo.index, remaining);
        return true;
    }

    public synchronized HandSlot liquidContainerInHand(EquipmentSlot hand) {
        var held = targetedUseInHand(hand);
        return held != null && held.before.getType() != Material.ENDER_EYE ? held : null;
    }

    /** Avoid copying arbitrary item components on every ordinary 0x40 packet. */
    public synchronized HandSlot targetedUseInHand(EquipmentSlot hand) {
        int index = indexOf(hand);
        var item = slots[index];
        if (isEmpty(item) || item.isModItem() || opaqueOrigins[index] != null) return null;
        return switch (item.getType()) {
            case BUCKET, WATER_BUCKET, LAVA_BUCKET, POWDER_SNOW_BUCKET, GLASS_BOTTLE, ENDER_EYE -> handSlot(index);
            default -> null;
        };
    }

    /**
     * Stage both item writes before the block CAS. A full inventory returns -1
     * so the caller can reserve a pending drop before retrying without extra.
     * worldCommit cannot invoke plugin code. 0 denotes a rejected or stale use.
     */
    public synchronized int commitBucket(HandSlot hand, ItemStack replacement, ItemStack extra,
                                         java.util.function.BooleanSupplier worldCommit) {
        if (!currentHandSlot(hand) || hand.before == null ||
                (hand.index != heldSlot && hand.index != InventoryLayout.SLOT_OFFHAND)) return 0;
        var next = isEmpty(replacement) ? null : replacement.clone();
        if (next != null && ((!next.isModItem() && !canProject(next.getType()))
                || next.getAmount() > next.getMaxStackSize())) return 0;
        int dest = -1;
        ItemStack added = null;
        if (!isEmpty(extra)) {
            int limit = Math.min(extra.getMaxStackSize(), maxStackSize);
            if ((!extra.isModItem() && !canProject(extra.getType())) || extra.getAmount() > limit) return 0;
            for (int i = 0; i < InventoryLayout.STORAGE_SIZE; ++i) {
                if (i == hand.index || opaqueOrigins[i] != null) continue;
                ItemStack old = slots[i];
                if (isEmpty(old)) {
                    if (dest < 0) dest = i;
                } else if (sameKind(old, extra) && old.getAmount() <= limit - extra.getAmount()) {
                    dest = i;
                    break;
                }
            }
            if (dest < 0) return -1;
            added = extra.clone();
            if (!isEmpty(slots[dest])) added.setAmount(added.getAmount() + slots[dest].getAmount());
        }
        if (!worldCommit.getAsBoolean()) return 0;
        replaceInternalItem(hand.index, next);
        if (dest >= 0) replaceInternalItem(dest, added);
        stackCommitted(next);
        stackCommitted(added);
        return 1;
    }

    public synchronized boolean selectIfCurrent(int previous, int selected) {
        if (heldSlot != previous) return false;
        heldSlot = InventoryLayout.checkHeldSlot(selected);
        return true;
    }

    /** Validate both proposals and both input slots before writing either hand. */
    public synchronized boolean swapIfCurrent(HandSlot main, HandSlot off, ItemStack nextMain, ItemStack nextOff) {
        if (!currentHandSlot(main) || !currentHandSlot(off) || main.index != heldSlot
                || off.index != InventoryLayout.SLOT_OFFHAND) return false;
        final var left = isEmpty(nextMain) ? null : nextMain.clone();
        final var right = isEmpty(nextOff) ? null : nextOff.clone();
        if ((left != null && !left.isModItem() && !canProject(left.getType()))
                || (right != null && !right.isModItem() && !canProject(right.getType()))) return false;
        replaceInternalItem(main.index, left);
        replaceInternalItem(off.index, right);
        stackCommitted(left);
        stackCommitted(right);
        return true;
    }

    /** The corresponding item entity is still reserved. No plugin callbacks after this debit. */
    public synchronized boolean dropIfCurrent(HandSlot slot, int amount) {
        if (!currentHandSlot(slot) || slot.before == null || amount <= 0 || amount > slot.before.getAmount()) {
            return false;
        }
        int remaining = slot.before.getAmount() - amount;
        var next = remaining == 0 ? null : slot.before.clone();
        if (next != null) next.setAmount(remaining);
        replaceInternalItem(slot.index, next);
        return true;
    }

    /**
     * Only a glider in its own equippable slot can supply flight. Pick one
     * uniformly for the periodic durability cost when several are equipped.
     * No mutable stack alias is exported or unrecognized component discarded.
     */
    public synchronized int gliderSlot(boolean selectForWear) {
        int found = -1, count = 0;
        for (int i = InventoryLayout.SLOT_BOOTS; i <= InventoryLayout.SLOT_OFFHAND; ++i) {
            final ItemStack item = slots[i];
            if (opaqueOrigins[i] != null || isEmpty(item) || item.isModItem() ||
                    !item.hasData(io.papermc.paper.datacomponent.DataComponentTypes.GLIDER)) continue;
            int expected = i == InventoryLayout.SLOT_OFFHAND ? 5 : InventoryLayout.SLOT_HELMET - i + 1;
            if (ContainerStackCodec.prototypeEquipment(ItemRegistryIds.idOf(item.getType())) != expected) continue;
            int limit = ItemComponentDefaults.maxDamage(item.getType());
            if (limit > 0 && item.getDurability() >= limit - 1) continue;
            if (!selectForWear) return i;
            if (++count == 1 || java.util.concurrent.ThreadLocalRandom.current().nextInt(count) == 0) found = i;
        }
        return found;
    }

    /** Read without exposing the backing slot or cloning a plugin-owned helmet on each breath. */
    public synchronized int respirationLevel() {
        var helmet = slots[InventoryLayout.SLOT_HELMET];
        if (opaqueOrigins[InventoryLayout.SLOT_HELMET] != null || isEmpty(helmet) || helmet.isModItem()) return 0;
        return Math.clamp(helmet.getEnchantmentLevel(org.bukkit.enchantments.Enchantment.RESPIRATION), 0, 255);
    }

    public synchronized CombatItem combatItem(int index) {
        final int slot = index == -1 ? heldSlot : InventoryLayout.checkSlot(index);
        final ItemStack stack = slots[slot];
        if (opaqueOrigins[slot] != null || isEmpty(stack) || stack.isModItem()) return null;
        return new CombatItem(slot, stack.clone());
    }

    /** Idle fishing ticks check both hands without cloning metadata or exposing live slot aliases. */
    public synchronized boolean hasFishingRod() {
        return isFishingRod(heldSlot) || isFishingRod(InventoryLayout.SLOT_OFFHAND);
    }

    private boolean isFishingRod(int slot) {
        var item = slots[slot];
        return opaqueOrigins[slot] == null && !isEmpty(item) && !item.isModItem()
                && item.getType() == org.bukkit.Material.FISHING_ROD;
    }

    public synchronized CombatEquipmentData heldCombatData() {
        final ItemStack stack = slots[heldSlot];
        if (opaqueOrigins[heldSlot] != null || isEmpty(stack) || stack.isModItem()) {
            return CombatEquipmentData.at(null, -1);
        }
        return CombatEquipmentData.at(stack.getType(), -1);
    }

    public synchronized boolean matchesEquipment(CombatItem item) {
        final int slot = item.index();
        return slot >= 0 && slot < slots.length && (slot >= InventoryLayout.HOTBAR_SIZE || heldSlot == slot)
                && opaqueOrigins[slot] == null && item.before().equals(slots[slot]);
    }

    /**
     * Apply one completed use against the exact selected hand after the plugin callback.
     * A single extra bottle or bowl is all-or-nothing. On overflow, the caller can
     * reserve a protected ground drop outside the monitor and retry without it.
     * @return 1 committed, 0 stale hand, -1 extra would not fit
     */
    public synchronized int finishConsumption(CombatItem item, ItemStack result, ItemStack extra) {
        final int slot = item.index();
        if ((slot != InventoryLayout.SLOT_OFFHAND && slot != heldSlot) || !matchesEquipment(item)) return 0;
        final ItemStack next = isEmpty(result) ? null : result.clone();
        if (extra != null) {
            if (extra.getAmount() != 1) throw new IllegalArgumentException("Expected one use remainder");
            if (giveToStorage(extra) != 0) return -1;
        }
        setInternalItem(slot, next);
        return 1;
    }

    public synchronized boolean publishCombatWear(CombatItem item, ItemStack replacement) {
        final int slot = item.index();
        if (!matchesEquipment(item)) return false;
        setInternalItem(slot, replacement == null ? null : replacement.clone());
        return true;
    }

    public record RepairTarget(int index, EquipmentSlot equipment, ItemStack before) {}

    /** Randomly choose a damaged equipped item without exposing the live inventory to plugins. */
    public synchronized RepairTarget randomMendingTarget() {
        int matches = 0;
        EquipmentSlot chosen = null;
        for (final EquipmentSlot equipment : MENDABLE) {
            final int index = indexOf(equipment);
            final var stack = slots[index];
            if (opaqueOrigins[index] != null || isEmpty(stack) || stack.getDurability() <= 0 ||
                    !stack.containsEnchantment(org.bukkit.enchantments.Enchantment.MENDING)) continue;
            if (++matches == 1 || java.util.concurrent.ThreadLocalRandom.current().nextInt(matches) == 0) {
                chosen = equipment;
            }
        }
        if (chosen == null) return null;
        final int index = indexOf(chosen);
        return new RepairTarget(index, chosen, slots[index].clone());
    }

    /** A listener may have swapped or consumed the item. Never overwrite the replacement. */
    public synchronized boolean publishMend(RepairTarget target, ItemStack repaired) {
        if (target.index != indexOf(target.equipment) || opaqueOrigins[target.index] != null ||
                !target.before.equals(slots[target.index])) return false;
        setInternalItem(target.index, repaired.clone());
        return true;
    }

    /** Keep one matching slot for each entry (including armour and offhand). */
    public synchronized void clearForDeath(final List<ItemStack> keep) {
        final List<ItemStack> remaining = new ArrayList<>(keep);
        final ItemStack[] staged = slots.clone();
        for (int slot = 0; slot < slots.length; ++slot) {
            if (opaqueOrigins[slot] != null || isEmpty(slots[slot])) continue;
            if (!remaining.remove(slots[slot])) staged[slot] = null;
        }
        // Listeners may insert extra kept items. Validate and allocate all of
        // them before making *any* inventory change. A null disk projection is
        // still an occupied slot when the original stack could not be decoded.
        for (final ItemStack stack : remaining) {
            if (isEmpty(stack)) continue;
            int left = stack.getAmount();
            final int limit = Math.min(maxStackSize, stack.getMaxStackSize());
            for (int pass = 0; pass < 2 && left > 0; pass++) {
                for (int slot = 0; slot < InventoryLayout.STORAGE_SIZE && left > 0; ++slot) {
                    if (opaqueOrigins[slot] != null) continue;
                    final var current = staged[slot];
                    final boolean empty = isEmpty(current);
                    if (pass == 0 ? empty || !sameKind(stack, current) : !empty) continue;
                    final int present = empty ? 0 : current.getAmount();
                    final int added = Math.min(left, limit - present);
                    if (added <= 0) continue;
                    staged[slot] = stack.clone();
                    staged[slot].setAmount(present + added);
                    left -= added;
                }
            }
            if (left > 0) throw new IllegalStateException("No storage for plugin keep entry: " + stack);
        }
        for (int slot = 0; slot < slots.length; ++slot) {
            if (staged[slot] != slots[slot]) setInternalItem(slot, staged[slot]);
        }
    }

    // Synchronous native callbacks re-enter this monitor for source payloads.
    // Give them the very same private values as the descriptor planner, while
    // keeping Bukkit's original references alive for unchanged slots.
    ItemStack[] snapshotContainerAliases() {
        ItemStack[] copies = null;
        for (int i = 0; i < slots.length; i++) {
            final ItemStack stack = slots[i];
            if (!unverified[i] || opaqueOrigins[i] != null || stack == null
                    || stack.getClass() != ItemStack.class || stack.isEmpty()) continue;
            if (copies == null) copies = new ItemStack[slots.length];
            try {
                final ItemStack copy = new ItemStack(stack);
                if (copy.equals(stack)) copies[i] = copy;
            } catch (RuntimeException unstable) {
                // A concurrently changing value cannot supply an authoritative descriptor.
            }
        }
        if (copies != null) {
            for (int i = 0; i < slots.length; i++) {
                if (copies[i] == null) continue;
                final ItemStack old = slots[i];
                slots[i] = copies[i];
                unverified[i] = false;
                copies[i] = old;
            }
        }
        return copies;
    }

    boolean unchangedContainerAliases(final ItemStack[] borrowed, final long changed) {
        if (borrowed == null) return true;
        for (int i = 0; i < slots.length; ++i) {
            if (borrowed[i] != null && (changed & (1L << i)) != 0 && !borrowed[i].equals(slots[i])) {
                return false;
            }
        }
        return true;
    }

    void restoreContainerAliases(final ItemStack[] borrowed, final long committed) {
        if (borrowed == null) return;
        for (int i = 0; i < slots.length; ++i) {
            if (borrowed[i] != null && (committed & (1L << i)) == 0) {
                slots[i] = borrowed[i];
                unverified[i] = true;
            }
        }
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
        return addInternal(input, false);
    }

    private int addInternal(final ItemStack input, final boolean command) {
        int remaining = input.getAmount();
        if (remaining <= 0) {
            return 0;  // 0/负数数量：无物可加（保持 Bukkit 宽容语义）
        }
        final int max = command ? Math.min(maxStackSize, input.getMaxStackSize()) : input.getMaxStackSize();
        final int end = command ? InventoryLayout.STORAGE_SIZE : InventoryLayout.SIZE;
        // 1) 先并入已有的同种未满堆叠（存储 + 护甲 + 副手，与 CraftInventory 遍历 41 槽一致）。
        for (int s = 0; s < end && remaining > 0; s++) {
            final ItemStack existing = slots[s];
            if ((command && opaqueOrigins[s] != null) || !sameKind(existing, input)) {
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
        for (int s = 0; s < end && remaining > 0; s++) {
            if (slots[s] != null || opaqueOrigins[s] != null) {
                continue;
            }
            final int moved = Math.min(max, remaining);
            final ItemStack placed = input.clone();
            placed.setAmount(moved);
            // A foreign clone may still alias the input.
            setInternalItem(s, placed);
            unverified[s] = input.getClass() != ItemStack.class;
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
        return consumeHandSlot(heldSlot, amount);
    }

    synchronized int consumeHandSlot(final int index, final int amount) {
        if (index != heldSlot && index != InventoryLayout.SLOT_OFFHAND) return -1;
        final ItemStack stack = slots[index];
        if (stack == null || stack.isEmpty()) {
            return -1;
        }
        final int consume = Math.max(1, amount);
        final int left = stack.getAmount() - consume;
        if (left <= 0) {
            setInternalItem(index, null);
            return 0;
        }
        stack.setAmount(left);
        return left;
    }

    /** Validate the exact hand and commit the block CAS before consuming its glowstone. */
    public synchronized int tryChargeRespawnAnchor(int hand, boolean creative, boolean sneaking,
                                                   int dimension, int x, int y, int z, int state) {
        final int slot = hand == 0 ? heldSlot : InventoryLayout.SLOT_OFFHAND;
        final ItemStack item = slots[slot];
        if (sneaking && !isEmpty(item)) return 0;
        if (isEmpty(item) || item.getType() != Material.GLOWSTONE || item.isModItem()) {
            // A main-hand pass must not set the spawn before the offhand can charge it.
            final ItemStack other = slots[InventoryLayout.SLOT_OFFHAND];
            if (hand == 0 && !isEmpty(other) && other.getType() == Material.GLOWSTONE) return 1;
            return -1;
        }
        if (!creative && opaqueOrigins[slot] != null) return 1;
        final int updated = com.mcchajian.rt.NativeBridge.worldAdjustRespawnAnchor(
                dimension, x, y, z, state, 1);
        if (updated < 0) return 1;
        if (creative) return 1;
        if (item.getAmount() == 1) setInternalItem(slot, null);
        else item.setAmount(item.getAmount() - 1);
        return 2;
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
