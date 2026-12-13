package com.mcchajian.rt.bukkit;

import com.mcchajian.rt.BlockRegistry;
import com.mcchajian.rt.NativeBridge;
import com.mcchajian.rt.WorldView;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReferenceArray;
import java.util.logging.Logger;

import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Server;
import org.bukkit.block.Block;
import org.bukkit.block.data.BlockData;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.PluginManager;
import org.bukkit.plugin.SimplePluginManager;

/**
 * P5b：把 C++ {@code EV_BLOCK} 桥接到原生 Bukkit 事件子集所需的运行时工厂。
 *
 * <p>契约 {@code docs/contracts/bukkit-event-subset-v1.md} §1/§3 允许
 * {@link Block} 与 {@link Server} 用 {@link Proxy} 动态代理实现，从而避免手写大量
 * stub。{@code Event} 家族与 {@link PluginManager} 是真实类（由 org.bukkit 子集提供）。
 *
 * <p><b>状态映射</b>：方块类型统一走
 * {@code WorldView.rawState(x,y,z)} → {@link BlockRegistry#blockOfState(int)} →
 * 方块名 → {@code Material.valueOf(NAME.toUpperCase())}；任意失败回退
 * {@link Material#AIR}，绝不把异常抛给 Bukkit 监听器。
 */
public final class BukkitBridge {

    /** Server.getLogger() 的简单实现（v1 仅需可用）。 */
    private static final Logger LOGGER = Logger.getLogger("mcchajian");

    private BukkitBridge() {
    }

    /** Player 代理固定 UUID（契约 v2：getUniqueId 固定）。 */
    public static final UUID PLAYER_UUID =
            UUID.fromString("00000000-0000-0000-0000-000000000001");

    /** Player 代理显示名（契约 v2：getName()="McPlayer"）。 */
    public static final String PLAYER_NAME = "McPlayer";

    /**
     * P6b：当前进程的 Bukkit 插件管理器（由 {@code Bootstrap.start} 注入）。
     * 供 {@link McBlock#setType} 合成 {@code BlockPlaceEvent} 时同步派发使用。
     */
    private static volatile SimplePluginManager runtimePluginManager;

    /** P6b：当前进程的 Player 代理（BlockPlaceEvent 的玩家上下文）。 */
    private static volatile Player runtimePlayer;

    /**
     * P5：当前进程的 {@link McWorld} 句柄（{@link #createPlayer(McWorld)} 时注入）。
     *
     * <p>用途：{@link #createBlock(int, int, int)} 的调用点（{@code Bootstrap}/{@code DemoPlugin}）
     * 只传坐标、不传世界，但 {@link McBlock#getWorld()}/{@link McBlock#getLocation()} 需要真实
     * 世界句柄。这里存的是 {@code Bootstrap} 创建的唯一 {@link McWorld} 单例（绝不新造世界）。
     */
    private static volatile McWorld runtimeWorld;

    /**
     * P6b：由 {@code Bootstrap.start} 在创建好插件管理器与 Player 代理后注入。
     *
     * <p>之所以放在静态槽位：{@link McBlock} 由 {@code createBlock} 构造，本身不持有
     * 插件上下文；{@code setType} 需要 {@code PluginManager} 与 {@code Player} 才能
     * 合成并派发 {@code BlockPlaceEvent}。
     */
    public static void installRuntime(final SimplePluginManager pm, final Player p) {
        runtimePluginManager = pm;
        runtimePlayer = p;
    }

    /** 当前 Bukkit 插件管理器（未启动时 {@code null}）。 */
    public static SimplePluginManager pluginManager() {
        return runtimePluginManager;
    }

    /** 当前 Player 代理（未启动时 {@code null}）。 */
    public static Player player() {
        return runtimePlayer;
    }

    /**
     * P5：当前世界句柄（{@code Bootstrap} 创建的唯一 {@link McWorld} 单例；未启动时 {@code null}）。
     *
     * <p>{@link #createPlayer(McWorld)} 时注入，供 {@link #createBlock(int, int, int)} 使用。
     */
    public static McWorld world() {
        return runtimeWorld;
    }

    /** Player 代理所在地坐标（契约 v3：对应世界坐标 (3,5,5)）。 */
    private static final double PLAYER_X = 3.5d;
    private static final double PLAYER_Y = 5.0d;
    private static final double PLAYER_Z = 5.5d;

    /**
     * 在 {@code (x,y,z)} 处创建一个 {@link Block} <b>真实类</b> {@link McBlock}。
     *
     * <p>P6a 起由动态代理改为真实类（契约 v2 §1）。{@code getType()} 实时读世界状态
     * （{@code rawState}，即已提交 blocks），{@code setType(...)} 通过
     * {@link WorldView#setState} 写入覆盖层（B 类原语，下一 tick 提交）。
     */
    public static Block createBlock(final int x, final int y, final int z) {
        // P5：带世界上下文——getWorld()/getLocation() 不再返回 null（世界句柄来自 Bootstrap 单例）。
        return new McBlock(runtimeWorld, x, y, z);
    }

    /** 创建一个 {@link Server} <b>真实类</b> {@link McServer}；{@code getPluginManager()} 返回给定实例。 */
    public static Server createServer(final PluginManager pluginManager, final String serverName) {
        return new McServer(pluginManager, serverName);
    }

    /**
     * 创建一个最小的 {@link Player} <b>真实类</b> {@link McPlayer}（P6d：不再是代理）。
     *
     * <p>提供 {@code getName()="McPlayer"}、{@code isOnline()=true}、
     * {@code getWorld()} 返回注入的 {@link McWorld}、{@code getLocation()} 的 world
     * 非 null（坐标为 (3.5,5,5.5)），其余方法按返回类型给出安全默认值。
     *
     * @param world 玩家所属世界（{@code Bootstrap} 创建的 {@code McWorld} 单例）
     * @return 新的 {@link McPlayer}
     */
    public static McPlayer createPlayer(final McWorld world) {
        // P5：注入世界句柄（仅记录 Bootstrap 传入的 McWorld 单例，不新造世界）。
        runtimeWorld = world;
        return new McPlayer(world);
    }

    /** 为一个插件创建最小的 {@link Plugin} 代理（供 {@code registerEvents(listener, plugin)} 使用）。 */
    public static Plugin createPlugin(final String pluginName, final Server server) {
        return (Plugin) Proxy.newProxyInstance(
                Plugin.class.getClassLoader(),
                new Class<?>[] {Plugin.class},
                new PluginHandler(pluginName, server));
    }

    /**
     * state → Material：直接委托 {@link BlockRegistry#materialOfState(int)}
     * （state 表 1 次 u16 读 + {@code MATERIALS[]} 1 次引用读，0 JNI、0 分配）。
     *
     * <p>B-1：已删除原 state→Material 记忆化缓存（{@code Material[29671]}，≈232 KiB 惰性）。
     * {@code BlockRegistry.materialOfState} 本身即 O(1)、0 分配，这层缓存纯冗余。
     */
    public static Material materialOfState(final int state) {
        return BlockRegistry.materialOfState(state);
    }

    /**
     * Material → 默认 state（用于 {@code Block.setType}）；未知材料回 0（air）。
     *
     * <p>#10：直接走 {@link BlockRegistry#stateOfMaterial(Material)}（ordinal 数组 + default
     * 表各一次读，O(1)、0 分配），**不再**拼 {@code material.name().toLowerCase(...)} 字符串
     * （改前 21.2 ns / 48 B/次）。
     */
    public static int stateOfMaterial(final Material material) {
        return BlockRegistry.stateOfMaterial(material);
    }

    /** 代理未实现方法时按返回类型给出默认值（void→null，boolean→false，数值→0，引用→null）。 */
    private static Object defaultValue(final Class<?> type) {
        if (type == void.class) {
            return null;
        }
        if (type == boolean.class) {
            return Boolean.FALSE;
        }
        if (type == byte.class) {
            return Byte.valueOf((byte) 0);
        }
        if (type == short.class) {
            return Short.valueOf((short) 0);
        }
        if (type == int.class) {
            return Integer.valueOf(0);
        }
        if (type == long.class) {
            return Long.valueOf(0L);
        }
        if (type == float.class) {
            return Float.valueOf(0.0f);
        }
        if (type == double.class) {
            return Double.valueOf(0.0d);
        }
        if (type == char.class) {
            return Character.valueOf('\0');
        }
        return null;
    }

    // ------------------------------------------------------------------
    // Block 动态代理
    // ------------------------------------------------------------------

    private static final class BlockHandler implements InvocationHandler {

        private final int x;
        private final int y;
        private final int z;

        BlockHandler(final int x, final int y, final int z) {
            this.x = x;
            this.y = y;
            this.z = z;
        }

        @Override
        public Object invoke(final Object proxy, final Method method, final Object[] args) {
            switch (method.getName()) {
                case "getX":
                    return Integer.valueOf(x);
                case "getY":
                    return Integer.valueOf(y);
                case "getZ":
                    return Integer.valueOf(z);
                case "getType":
                    return materialOfState(WorldView.rawState(x, y, z));
                case "setType": {
                    // setType(Material) 与 default setType(Material, boolean) 都落到这里
                    if (args != null && args.length >= 1 && args[0] instanceof Material) {
                        WorldView.setState(x, y, z, stateOfMaterial((Material) args[0]));
                    }
                    return null;
                }
                case "getWorld":
                    return null;
                case "toString":
                    return "Block{" + x + "," + y + "," + z + "}";
                case "hashCode":
                    return Integer.valueOf(System.identityHashCode(proxy));
                case "equals":
                    return Boolean.valueOf(proxy == (args != null && args.length == 1 ? args[0] : null));
                default:
                    throw new UnsupportedOperationException(
                            "Block." + method.getName() + " not supported in v1");
            }
        }
    }

    // ------------------------------------------------------------------
    // Server 动态代理
    // ------------------------------------------------------------------

    private static final class ServerHandler implements InvocationHandler {

        private final PluginManager pluginManager;
        private final String serverName;

        ServerHandler(final PluginManager pluginManager, final String serverName) {
            this.pluginManager = pluginManager;
            this.serverName = serverName;
        }

        @Override
        public Object invoke(final Object proxy, final Method method, final Object[] args) {
            switch (method.getName()) {
                case "getPluginManager":
                    return pluginManager;
                case "getName":
                    return serverName;
                case "getLogger":
                    return LOGGER;
                case "toString":
                    return "Server{" + serverName + "}";
                case "hashCode":
                    return Integer.valueOf(System.identityHashCode(proxy));
                case "equals":
                    return Boolean.valueOf(proxy == (args != null && args.length == 1 ? args[0] : null));
                default:
                    return defaultValue(method.getReturnType());
            }
        }
    }

    // ------------------------------------------------------------------
    // Plugin 动态代理（registerEvents 的第二参数）
    // ------------------------------------------------------------------

    private static final class PluginHandler implements InvocationHandler {

        private final String pluginName;
        private final Server server;

        PluginHandler(final String pluginName, final Server server) {
            this.pluginName = pluginName;
            this.server = server;
        }

        @Override
        public Object invoke(final Object proxy, final Method method, final Object[] args) {
            switch (method.getName()) {
                case "getName":
                    return pluginName;
                case "getServer":
                    return server;
                case "isEnabled":
                    return Boolean.TRUE;
                case "getLogger":
                    return LOGGER;
                case "toString":
                    return "Plugin{" + pluginName + "}";
                case "hashCode":
                    return Integer.valueOf(System.identityHashCode(proxy));
                case "equals":
                    return Boolean.valueOf(proxy == (args != null && args.length == 1 ? args[0] : null));
                default:
                    return defaultValue(method.getReturnType());
            }
        }
    }

    // ------------------------------------------------------------------
    // P6d：Player 已由真实类 {@link McPlayer} 承载（本类不再提供 Player 代理 / PlayerHandler）
    // ------------------------------------------------------------------

    // ------------------------------------------------------------------
    // P5：最小只读 BlockData 壳（Block.getBlockData / World.getBlockData）
    // ------------------------------------------------------------------

    /** Read-only Bukkit view of the exact registered block state. */
    public static BlockData blockDataOf(final int stateId) {
        return (BlockData) Proxy.newProxyInstance(
                BlockData.class.getClassLoader(),
                new Class<?>[] {BlockData.class},
                new BlockDataHandler(stateId, materialOfState(stateId)));
    }

    // Constructed only when a plugin requests serialization. The native registry is immutable.
    private static final class BlockStateStrings {
        private static final AtomicReferenceArray<String> CACHE =
                new AtomicReferenceArray<>(BlockRegistry.STATE_COUNT);

        private static String get(final int stateId) {
            if (stateId < 0 || stateId >= CACHE.length()) {
                return get(0); // Same out-of-range AIR fallback as BlockRegistry.
            }
            final String cached = CACHE.get(stateId);
            if (cached != null) {
                return cached;
            }
            final String text = NativeBridge.blockStateString(stateId);
            if (text == null) {
                throw new IllegalStateException("Cannot serialize registered block state " + stateId);
            }
            return CACHE.compareAndSet(stateId, null, text) ? text : CACHE.get(stateId);
        }
    }

    /** Existing write-side compatibility: foreign BlockData is read through its Bukkit API. */
    public static Material materialOfData(final BlockData data) {
        if (data == null) {
            throw new IllegalArgumentException("data == null");
        }
        return data.getMaterial();
    }

    private static final class BlockDataHandler implements InvocationHandler {

        private final int stateId;
        private final Material material;

        BlockDataHandler(final int stateId, final Material material) {
            this.stateId = stateId;
            this.material = material;
        }

        @Override
        public Object invoke(final Object proxy, final Method method, final Object[] args) {
            switch (method.getName()) {
                case "getMaterial":
                    return material;
                case "clone":
                    return blockDataOf(stateId);
                case "getAsString":
                    // World states are complete snapshots, not partially specified text parses.
                    return BlockStateStrings.get(stateId);
                case "toString":
                    return "McBlockData{" + material + "}";
                case "hashCode":
                    return Integer.valueOf(material.hashCode());
                case "equals":
                    return Boolean.valueOf(proxy == (args != null && args.length == 1 ? args[0] : null));
                default:
                    throw new UnsupportedOperationException("not implemented: BlockData." + method.getName());
            }
        }
    }

    // ------------------------------------------------------------------
    // P5：真实 41 槽玩家背包（Player.getInventory）
    // ------------------------------------------------------------------
    //
    // 布局（原版 PlayerInventory 冻结布局）：
    //   0..35  主背包（含 0..8 热键栏）  36 靴  37 腿  38 胸甲  39 头盔  40 副手
    // 语义来源：Bukkit PlayerInventory 契约（getSize()==41、getStorageContents()==36、
    // getArmorContents()==4、getExtraContents()==1）。这是<b>玩家状态的真实存储</b>
    // （Java 侧拥有，不复制任何世界数据），不是编造：初始 41 槽全 null = 真空背包。
    //
    // B2（task-115）起 org.bukkit.inventory.ItemStack 是手写真实类（type/amount/
    // durability/clone/equals/isSimilar/getMaxStackSize 全部真实），因此背包的
    // addItem/removeItem/contains/all/first/remove 也改为真实实现（按最大堆叠合并、
    // 按 type+amount 扣减）。仍不能实现的只有装备槽 BODY（玩家背包无该槽位）及
    // ItemMeta/NBT 相关语义 —— 那些仍然诚实地抛 UOE。

    /**
     * P5：为 {@code holder} 创建<b>真实 41 槽</b>{@link PlayerInventory}（初始全空）。
     *
     * <p>每个玩家句柄应只创建一个实例（{@link McPlayer} 在构造时缓存），否则写入会
     * 落到不同实例。读写槽位（{@code getItem}/{@code setItem}/{@code getContents}/
     * {@code getArmorContents}/{@code getHeldItemSlot}/…）都是真实存储操作，不做假。
     *
     * @param holder 背包持有者（{@link McPlayer}）
     * @return 真实 41 槽 PlayerInventory（永不 null）
     */
    public static PlayerInventory playerInventory(final Player holder) {
        return (PlayerInventory) Proxy.newProxyInstance(
                PlayerInventory.class.getClassLoader(),
                new Class<?>[] {PlayerInventory.class},
                new PlayerInventoryHandler(holder));
    }

    /** 真实背包存储（41 槽）+ 诚实 UOE 边界。 */
    private static final class PlayerInventoryHandler implements InvocationHandler {

        /** 主背包槽数（含热键栏）。 */
        private static final int STORAGE = 36;
        /** 总槽数 = 36 主背包 + 4 护甲 + 1 副手。 */
        private static final int SIZE = 41;

        private final Player holder;
        /** 41 个真实槽位（null = 空槽）。 */
        private final ItemStack[] slots = new ItemStack[SIZE];
        private int heldSlot;
        private int maxStackSize = 64;

        PlayerInventoryHandler(final Player holder) {
            this.holder = holder;
        }

        private ItemStack get(final int index) {
            if (index < 0 || index >= SIZE) {
                throw new ArrayIndexOutOfBoundsException("slot " + index);
            }
            return slots[index];
        }

        private void set(final int index, final ItemStack item) {
            if (index < 0 || index >= SIZE) {
                throw new ArrayIndexOutOfBoundsException("slot " + index);
            }
            slots[index] = item;
        }

        private int equipmentIndex(final org.bukkit.inventory.EquipmentSlot slot) {
            if (slot == null) {
                throw new IllegalArgumentException("slot == null");
            }
            switch (slot) {
                case HAND:
                    return heldSlot;
                case OFF_HAND:
                    return 40;
                case HEAD:
                    return 39;
                case CHEST:
                    return 38;
                case LEGS:
                    return 37;
                case FEET:
                    return 36;
                default:
                    throw new UnsupportedOperationException(
                            "not implemented: PlayerInventory slot " + slot
                                    + " (玩家背包只有主手/副手/4 护甲槽)");
            }
        }

        @Override
        public Object invoke(final Object proxy, final Method method, final Object[] args) {
            switch (method.getName()) {
                case "getSize":
                    return Integer.valueOf(SIZE);
                case "getMaxStackSize":
                    return Integer.valueOf(maxStackSize);
                case "setMaxStackSize":
                    maxStackSize = Math.max(1, ((Integer) args[0]).intValue());
                    return null;
                case "getItem":
                    if (args[0] instanceof Integer) {
                        return get(((Integer) args[0]).intValue());
                    }
                    return get(equipmentIndex((org.bukkit.inventory.EquipmentSlot) args[0]));
                case "setItem":
                    if (args[0] instanceof Integer) {
                        set(((Integer) args[0]).intValue(), (ItemStack) args[1]);
                    } else {
                        set(equipmentIndex((org.bukkit.inventory.EquipmentSlot) args[0]),
                                (ItemStack) args[1]);
                    }
                    return null;
                case "getContents":
                    return slots.clone();
                case "getStorageContents":
                    return java.util.Arrays.copyOfRange(slots, 0, STORAGE);
                case "getArmorContents":
                    return java.util.Arrays.copyOfRange(slots, STORAGE, STORAGE + 4);
                case "getExtraContents":
                    return java.util.Arrays.copyOfRange(slots, 40, 41);
                case "setContents": {
                    final ItemStack[] in = (ItemStack[]) args[0];
                    java.util.Arrays.fill(slots, null);
                    if (in != null) {
                        System.arraycopy(in, 0, slots, 0, Math.min(in.length, SIZE));
                    }
                    return null;
                }
                case "setStorageContents": {
                    final ItemStack[] in = (ItemStack[]) args[0];
                    copyInto(in, 0, STORAGE);
                    return null;
                }
                case "setArmorContents": {
                    final ItemStack[] in = (ItemStack[]) args[0];
                    copyInto(in, STORAGE, STORAGE + 4);
                    return null;
                }
                case "setExtraContents": {
                    final ItemStack[] in = (ItemStack[]) args[0];
                    copyInto(in, 40, 41);
                    return null;
                }
                case "isEmpty":
                    for (final ItemStack s : slots) {
                        if (s != null) {
                            return Boolean.FALSE;
                        }
                    }
                    return Boolean.TRUE;
                case "firstEmpty":
                    for (int i = 0; i < SIZE; i++) {
                        if (slots[i] == null) {
                            return Integer.valueOf(i);
                        }
                    }
                    return Integer.valueOf(-1);
                case "clear":
                    if (args == null || args.length == 0) {
                        java.util.Arrays.fill(slots, null);
                    } else {
                        set(((Integer) args[0]).intValue(), null);
                    }
                    return null;
                case "close":
                    return Integer.valueOf(0);
                case "getViewers":
                    // 无 Craft 玩家查看服务（本宿主没有真实网络玩家），明确空列表。
                    return java.util.Collections.emptyList();
                case "iterator": {
                    final java.util.List<ItemStack> view = java.util.Arrays.asList(slots.clone());
                    final int from = (args != null && args.length == 1)
                            ? ((Integer) args[0]).intValue() : 0;
                    return view.listIterator(from);
                }
                case "getHolder":
                    return holder;
                case "getType":
                    return org.bukkit.event.inventory.InventoryType.PLAYER;
                case "getLocation":
                    return holder == null ? null : holder.getLocation();
                case "getItemInMainHand":
                    return get(heldSlot);
                case "setItemInMainHand":
                    set(heldSlot, (ItemStack) args[0]);
                    return null;
                case "getItemInOffHand":
                    return get(40);
                case "setItemInOffHand":
                    set(40, (ItemStack) args[0]);
                    return null;
                case "getItemInHand":
                    return get(heldSlot);
                case "setItemInHand":
                    set(heldSlot, (ItemStack) args[0]);
                    return null;
                case "getHelmet":
                    return get(39);
                case "setHelmet":
                    set(39, (ItemStack) args[0]);
                    return null;
                case "getChestplate":
                    return get(38);
                case "setChestplate":
                    set(38, (ItemStack) args[0]);
                    return null;
                case "getLeggings":
                    return get(37);
                case "setLeggings":
                    set(37, (ItemStack) args[0]);
                    return null;
                case "getBoots":
                    return get(36);
                case "setBoots":
                    set(36, (ItemStack) args[0]);
                    return null;
                case "getHeldItemSlot":
                    return Integer.valueOf(heldSlot);
                case "setHeldItemSlot": {
                    final int slot = ((Integer) args[0]).intValue();
                    if (slot < 0 || slot > 8) {
                        throw new IllegalArgumentException("held slot 必须在 0..8: " + slot);
                    }
                    heldSlot = slot;
                    return null;
                }
                case "toString":
                    return "McPlayerInventory{slots=" + SIZE + ",held=" + heldSlot + "}";
                case "hashCode":
                    return Integer.valueOf(System.identityHashCode(proxy));
                case "equals":
                    return Boolean.valueOf(proxy == (args != null && args.length == 1 ? args[0] : null));
                // ---- B2（task-115）：基于手写真实 ItemStack 的背包操作 ----
                case "addItem":
                    return addItem((ItemStack[]) args[0]);
                case "removeItem":
                    return removeItems((ItemStack[]) args[0], false);
                case "removeItemAnySlot":
                    return removeItems((ItemStack[]) args[0], true);
                case "contains": {
                    final Object first = args[0];
                    if (first instanceof Material) {
                        final int count = countMaterial((Material) first);
                        final int need = (args.length >= 2) ? ((Integer) args[1]).intValue() : 1;
                        return Boolean.valueOf(count >= need);
                    }
                    final ItemStack item = (ItemStack) first;
                    if (item == null) {
                        throw new IllegalArgumentException("Item cannot be null");
                    }
                    final int need = (args.length >= 2)
                            ? ((Integer) args[1]).intValue() : item.getAmount();
                    return Boolean.valueOf(countSimilar(item) >= need);
                }
                case "containsAtLeast": {
                    final ItemStack item = (ItemStack) args[0];
                    if (item == null) {
                        throw new IllegalArgumentException("Item cannot be null");
                    }
                    return Boolean.valueOf(countSimilar(item) >= ((Integer) args[1]).intValue());
                }
                case "all": {
                    final Object first = args[0];
                    final java.util.HashMap<Integer, ItemStack> found = new java.util.HashMap<>();
                    if (first instanceof Material) {
                        final Material material = (Material) first;
                        for (int i = 0; i < SIZE; i++) {
                            final ItemStack s = slots[i];
                            if (s != null && s.getType() == material) {
                                found.put(Integer.valueOf(i), s);
                            }
                        }
                    } else {
                        final ItemStack item = (ItemStack) first;
                        if (item == null) {
                            throw new IllegalArgumentException("Item cannot be null");
                        }
                        for (int i = 0; i < SIZE; i++) {
                            final ItemStack s = slots[i];
                            if (s != null && s.isSimilar(item)) {
                                found.put(Integer.valueOf(i), s);
                            }
                        }
                    }
                    return found;
                }
                case "first": {
                    final Object first = args[0];
                    if (first instanceof Material) {
                        final Material material = (Material) first;
                        for (int i = 0; i < SIZE; i++) {
                            final ItemStack s = slots[i];
                            if (s != null && s.getType() == material) {
                                return Integer.valueOf(i);
                            }
                        }
                    } else {
                        final ItemStack item = (ItemStack) first;
                        if (item == null) {
                            throw new IllegalArgumentException("Item cannot be null");
                        }
                        for (int i = 0; i < SIZE; i++) {
                            final ItemStack s = slots[i];
                            if (s != null && s.isSimilar(item)) {
                                return Integer.valueOf(i);
                            }
                        }
                    }
                    return Integer.valueOf(-1);
                }
                case "remove": {
                    final Object first = args[0];
                    if (first instanceof Material) {
                        final Material material = (Material) first;
                        for (int i = 0; i < SIZE; i++) {
                            final ItemStack s = slots[i];
                            if (s != null && s.getType() == material) {
                                slots[i] = null;
                            }
                        }
                    } else {
                        final ItemStack item = (ItemStack) first;
                        if (item == null) {
                            throw new IllegalArgumentException("Item cannot be null");
                        }
                        for (int i = 0; i < SIZE; i++) {
                            final ItemStack s = slots[i];
                            if (s != null && s.isSimilar(item)) {
                                slots[i] = null;
                            }
                        }
                    }
                    return null;
                }
                default:
                    // 仍未实现的 Inventory 成员：装备槽 BODY（玩家背包无该槽）等。
                    throw new UnsupportedOperationException(
                            "not implemented: PlayerInventory." + method.getName()
                                    + " (玩家背包最小实现：主手/副手/4 护甲 + 36 主背包；"
                                    + "ItemMeta/NBT 语义未实现)");
            }
        }

        // ---------------------------------------------------------------- 背包操作真实实现

        /** 统计全 41 槽里某 Material 的总数量（忽略耐久，Material 语义如此）。 */
        private int countMaterial(final Material material) {
            int count = 0;
            for (int i = 0; i < SIZE; i++) {
                final ItemStack s = slots[i];
                if (s != null && s.getType() == material) {
                    count += s.getAmount();
                }
            }
            return count;
        }

        /** 统计全 41 槽里与 {@code item} 相似（type+durability）的总数量。 */
        private int countSimilar(final ItemStack item) {
            int count = 0;
            for (int i = 0; i < SIZE; i++) {
                final ItemStack s = slots[i];
                if (s != null && s.isSimilar(item)) {
                    count += s.getAmount();
                }
            }
            return count;
        }

        /**
         * Paper {@code Inventory.addItem}：先并入已有未满堆叠，再占用空槽，只写 36 格主背包；
         * 放不下的部分按入参下标放进返回 Map，并把入参数量改成剩余量（与 CraftBukkit 一致）。
         */
        private java.util.HashMap<Integer, ItemStack> addItem(final ItemStack[] items) {
            if (items == null) {
                throw new IllegalArgumentException("Items cannot be null");
            }
            final java.util.HashMap<Integer, ItemStack> leftover = new java.util.HashMap<>();
            for (int i = 0; i < items.length; i++) {
                final ItemStack input = items[i];
                if (input == null) {
                    throw new IllegalArgumentException("Item at index " + i + " cannot be null");
                }
                int remaining = input.getAmount();
                if (remaining <= 0) {
                    input.setAmount(0);
                    continue;
                }
                final int itemMax = Math.max(1, Math.min(input.getMaxStackSize(), maxStackSize));
                // 1) 合并进已有同种堆叠
                for (int slot = 0; slot < STORAGE && remaining > 0; slot++) {
                    final ItemStack existing = slots[slot];
                    if (existing == null || !existing.isSimilar(input)) {
                        continue;
                    }
                    final int cap = Math.max(1, Math.min(existing.getMaxStackSize(), maxStackSize));
                    final int space = cap - existing.getAmount();
                    if (space <= 0) {
                        continue;
                    }
                    final int moved = Math.min(space, remaining);
                    existing.setAmount(existing.getAmount() + moved);
                    remaining -= moved;
                }
                // 2) 占用空槽
                for (int slot = 0; slot < STORAGE && remaining > 0; slot++) {
                    if (slots[slot] != null) {
                        continue;
                    }
                    final int moved = Math.min(itemMax, remaining);
                    final ItemStack placed = input.clone();
                    placed.setAmount(moved);
                    slots[slot] = placed;
                    remaining -= moved;
                }
                input.setAmount(remaining);
                if (remaining > 0) {
                    leftover.put(Integer.valueOf(i), input);
                }
            }
            return leftover;
        }

        /**
         * Paper {@code Inventory.removeItem}/{@code removeItemAnySlot}：按 type+durability+amount
         * 扣减，返回没能扣掉的剩余量；{@code anySlot=false} 只看 36 格主背包，
         * {@code true} 看全部 41 槽。
         */
        private java.util.HashMap<Integer, ItemStack> removeItems(final ItemStack[] items,
                final boolean anySlot) {
            if (items == null) {
                throw new IllegalArgumentException("Items cannot be null");
            }
            final int from = 0;
            final int to = anySlot ? SIZE : STORAGE;
            final java.util.HashMap<Integer, ItemStack> leftover = new java.util.HashMap<>();
            for (int i = 0; i < items.length; i++) {
                final ItemStack input = items[i];
                if (input == null) {
                    throw new IllegalArgumentException("Item at index " + i + " cannot be null");
                }
                int remaining = input.getAmount();
                for (int slot = from; slot < to && remaining > 0; slot++) {
                    final ItemStack existing = slots[slot];
                    if (existing == null || !existing.isSimilar(input)) {
                        continue;
                    }
                    final int take = Math.min(existing.getAmount(), remaining);
                    existing.setAmount(existing.getAmount() - take);
                    remaining -= take;
                    if (existing.getAmount() <= 0) {
                        slots[slot] = null;
                    }
                }
                input.setAmount(remaining);
                if (remaining > 0) {
                    leftover.put(Integer.valueOf(i), input);
                }
            }
            return leftover;
        }

        private void copyInto(final ItemStack[] in, final int from, final int to) {
            for (int i = from; i < to; i++) {
                slots[i] = (in != null && i - from < in.length) ? in[i - from] : null;
            }
        }
    }
}
