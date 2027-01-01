package com.mcchajian.rt.player;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

import org.bukkit.Material;
import org.bukkit.advancement.Advancement;
import org.bukkit.advancement.AdvancementProgress;
import org.bukkit.inventory.ItemStack;

import com.mcchajian.rt.advancement.AdvancementService;

import com.mcchajian.rt.bukkit.BukkitBridge;
import com.mcchajian.rt.bukkit.McPlayer;
import com.mcchajian.rt.bukkit.McWorld;
import com.mcchajian.rt.inventory.ContainerStackCodec;
import com.mcchajian.rt.inventory.InventoryBridge;
import com.mcchajian.rt.inventory.InventoryLayout;
import com.mcchajian.rt.inventory.PlayerInventoryImpl;

/**
 * L-P2-04：<b>每连接玩家身份/状态</b>注册表（网络 {@code entity_id} → {@link McPlayer}）。
 *
 * <h2>为什么需要</h2>
 * 网络协议栈在 C++（{@code native/src/net}），每个 PLAY 连接有真实
 * {@code PlaySlot::entity_id}；而 Java 侧此前只有<b>一个合成</b> {@link McPlayer} 句柄，
 * 多连接共享同一份背包/位置/gamemode，且 {@code event.getPlayer()} 永远返回同一句柄
 * （L-P2-04 遗留）。本类把「连接身份」建成 Java 侧的<b>真实对象图</b>：
 * <ul>
 *   <li>每个在线连接一个独立 {@link McPlayer}（各自真实 {@code PlayerInventoryImpl}、
 *       位置（C++ 实体池槽）、经验/游戏模式等 Java 侧状态字段）；</li>
 *   <li>{@code entityId → McPlayer} 映射是发包定向（{@code MessageBridge.sendTo}）、
 *       {@code event.getPlayer()} 解析、{@code Server#getOnlinePlayers()} 的唯一数据源；</li>
 *   <li>断线时移除并 despawn 该玩家实体池槽（槽不泄漏、不出现幽灵玩家）。</li>
 * </ul>
 *
 * <h2>数据从哪来（不轮询、不猜）</h2>
 * C++ 在<b>真实时间点</b>回调本类（JNI upcall，与 {@code InventoryBridge} 同一模式）：
 * <ul>
 *   <li>{@link #onJoin(int, String, byte[], double, double, double)} —— 进入 PLAY 且登录名
 *       合法（真实 name/uuid/首帧坐标）；</li>
 *   <li>{@link #onMove(int, double, double, double, float, float)} —— serverbound 移动包被
 *       接受后的真实服务端位置/朝向（写入该玩家自己的 C++ 实体池槽，0 JNI）；</li>
 *   <li>{@link #onLeave(int)} —— 断线（连接线程在注销 PlaySlot 前调用）。</li>
 * </ul>
 * 启动竞态（JVM/BootStrap 尚未就绪时已有连接进 PLAY）由 {@link #onJoin} 的 pending 队列
 * + {@link #onServerReady()} 兜底：{@code Bootstrap.start} 建好世界/合成回退句柄后 drain，
 * 一条都不丢。
 *
 * <h2>线程模型</h2>
 * upcall 来自 C++ 连接线程（每连接 1 线程），读取来自 Java tick 线程（事件派发/命令/插件）。
 * 映射是 {@link ConcurrentHashMap}，顺序快照是 {@link CopyOnWriteArrayList}，因此
 * <b>读（tick 线程）永远不加锁</b>；写（join/leave）用一把创建锁串行化
 * {@link McPlayer} 构造（{@code McEntity.spawn} 的 Java 侧 id 计数不是原子的）。
 *
 * <h2>回退（无真实连接时行为逐字不变）</h2>
 * 默认运行（无客户端）仍由 {@code Bootstrap} 创建<b>合成</b> {@link McPlayer}（name=
 * {@code McPlayer}、loc=(3.5,5,5.5)），作为 {@link #fallback()}；{@code Server#getOnlinePlayers()}
 * 在注册表为空时回退到它 —— 因此单连接/无连接行为与改造前完全一致。
 *
 * @see com.mcchajian.rt.bukkit.McPlayer
 * @see com.mcchajian.rt.inventory.InventoryBridge
 */
public final class PlayerRegistry {

    /** 网络 entity id → 在线玩家（热路径：一次 CHM get，~10–20 ns）。 */
    private static final ConcurrentHashMap<Integer, McPlayer> BY_ENTITY_ID =
            new ConcurrentHashMap<>();

    /** 玩家名 → 在线玩家（{@code Bukkit.getPlayer(String)}）。 */
    private static final ConcurrentHashMap<String, McPlayer> BY_NAME = new ConcurrentHashMap<>();

    /** 玩家 UUID → 在线玩家（{@code Bukkit.getPlayer(UUID)}）。 */
    private static final ConcurrentHashMap<UUID, McPlayer> BY_UUID = new ConcurrentHashMap<>();

    /** 在线玩家顺序快照（进服顺序；tick 线程只读、无锁）。 */
    private static final CopyOnWriteArrayList<McPlayer> ONLINE = new CopyOnWriteArrayList<>();

    /** 创建锁：串行化 {@link McPlayer} 构造 + pending drain（连接线程并发 join）。 */
    private static final Object CREATE_LOCK = new Object();
    private static final java.util.Map<Integer, java.util.concurrent.CountDownLatch> QUITTING = new java.util.HashMap<>();
    // Created for native inventory/stat restoration, not yet visible to plugins.
    private static final java.util.Set<Integer> JOINING = new java.util.HashSet<>();
    private static boolean stopping;

    /** Bootstrap 就绪前的待处理 join（连接可能早于 {@code Bootstrap.start} 进 PLAY）。 */
    private static final List<PendingJoin> PENDING = new ArrayList<>();

    /** 合成回退玩家（{@code Bootstrap.start} 创建；注册表为空时的 Bukkit 语义回退）。 */
    private static volatile McPlayer fallback;

    /** Bootstrap 是否已建好世界/回退句柄（= {@link #onServerReady()} 已调用）。 */
    private static volatile boolean ready;

    /** upcall 失败日志只打一次（不刷屏）。 */
    private static volatile boolean failureLogged;

    private PlayerRegistry() {
    }

    // ==================================================================
    // BootStrap 接线
    // ==================================================================

    /**
     * 登记合成回退玩家（{@code Bootstrap.start} 在创建 {@code McWorld}/{@code McPlayer}
     * 之后、任何 tick/插件逻辑之前调用）。
     *
     * @param player 合成玩家句柄（{@code null} 表示清除）
     */
    public static void setFallback(final McPlayer player) {
        fallback = player;
    }

    /** 合成回退玩家；未启动返回 {@code null}（调用方据此回退到旧路径）。 */
    public static McPlayer fallback() {
        return fallback;
    }

    /** Bootstrap 是否已就绪（世界/回退句柄已创建）。 */
    public static boolean ready() {
        return ready;
    }

    /**
     * Bootstrap 就绪：{@code Bootstrap.start} 建好 {@link McWorld} 与合成回退句柄后调用。
     *
     * <p>把就绪前到达的真实连接 join 全部 drain 成 {@link McPlayer}（不丢、不伪造），
     * 之后 upcall 直接创建。
     */
    public static void onServerReady() {
        synchronized (CREATE_LOCK) {
            stopping = false;
            ready = true;
            if (PENDING.isEmpty()) {
                return;
            }
            final List<PendingJoin> batch = new ArrayList<>(PENDING);
            PENDING.clear();
            for (final PendingJoin pending : batch) {
                createLocked(pending);
            }
            if (!batch.isEmpty()) {
                System.out.println("[players] pending joins drained=" + batch.size());
            }
        }
    }

    // ==================================================================
    // C++ upcall 入口（连接线程调用）
    // ==================================================================

    /**
     * 真实玩家进入 PLAY（C++ 连接线程 upcall）。
     *
     * @param entityId 网络实体 id（{@code PlaySlot::entity_id}，&gt;0）
     * @param name     登录验证过的玩家名（ASCII [A-Za-z0-9_]）
     * @param uuid     16 字节 UUID（离线派生或正版认证；{@code null}/{@code 长度!=16} = 不可用）
     * @param x        首帧服务端坐标 X
     * @param y        首帧服务端坐标 Y
     * @param z        首帧服务端坐标 Z
     */
    public static void onJoin(final int entityId, final String name, final byte[] uuid,
                              final double x, final double y, final double z) {
        onJoin(entityId, name, uuid, x, y, z, 0);
    }

    public static void onJoin(final int entityId, final String name, final byte[] uuid,
                              final double x, final double y, final double z, final int gameMode) {
        onJoin(entityId, name, uuid, x, y, z, gameMode, 0, 0);
    }

    /** Keep the exact PLAY start rotation (world spawn or returning player), even before the first move. */
    public static void onJoin(final int entityId, final String name, final byte[] uuid,
                              final double x, final double y, final double z, final int gameMode,
                              final float yaw, final float pitch) {
        onJoin(entityId, name, uuid, x, y, z, gameMode, yaw, pitch, null);
    }

    public static int[] savedPoints(final int entityId) {
        final McPlayer player = get(entityId);
        return player == null ? null : player.savedPoints();
    }

    public static void onJoin(final int entityId, final String name, final byte[] uuid,
                              final double x, final double y, final double z, final int gameMode,
                              final float yaw, final float pitch, final int[] points) {
        // Legacy callers do not send a separate ready notification.
        beginJoin(entityId, name, uuid, x, y, z, gameMode, yaw, pitch, points, new byte[0], new byte[0], new byte[0], false);
    }

    public static byte[] savedAbilities(final int entityId) {
        final McPlayer player = get(entityId);
        return player == null ? null : player.savedAbilities();
    }

    public static byte[] savedPersistentData(final int entityId) {
        final McPlayer player = get(entityId);
        return player == null ? null : player.savedPersistentData();
    }

    public static void onJoin(final int entityId, final String name, final byte[] uuid,
                              final double x, final double y, final double z, final int gameMode,
                              final float yaw, final float pitch, final int[] points, final byte[] values, final byte[] abilities) {
        onJoin(entityId, name, uuid, x, y, z, gameMode, yaw, pitch, points, values, abilities, null);
    }

    public static void onJoin(int entityId, String name, byte[] uuid, double x, double y, double z,
                              int gameMode, float yaw, float pitch, int[] points, byte[] values,
                              byte[] abilities, byte[] ender) {
        beginJoin(entityId, name, uuid, x, y, z, gameMode, yaw, pitch, points, values, abilities, ender, true);
    }

    public static byte[] savedEnderItems(int entityId) {
        final McPlayer player = get(entityId);
        return player == null ? null : player.personalStorage().save();
    }

    private static void beginJoin(int entityId, String name, byte[] uuid,
                                  double x, double y, double z, int gameMode,
                                  float yaw, float pitch, int[] points, byte[] values,
                                  byte[] abilities, byte[] ender, boolean waitForPlay) {
        if (entityId <= 0 || name == null || name.isEmpty()) {
            return;
        }
        final PendingJoin pending =
                new PendingJoin(entityId, name, uuidFrom(uuid), x, y, z, gameMode, yaw, pitch, points, values, abilities, ender);
        synchronized (CREATE_LOCK) {
            if (stopping) return;
            if (waitForPlay) JOINING.add(entityId);
            if (!ready) {
                PENDING.add(pending);   // 启动竞态窗口：就绪后统一创建
                return;
            }
            createLocked(pending);
        }
    }

    /** Loads the native session's validated vanilla recipeBook compound before PLAY sync. */
    public static void applySavedRecipeBook(final int entityId, final byte[] payload) {
        final McPlayer player = get(entityId);
        if (player != null) {
            PlayerProgression.load(player, payload);
        }
    }

    /** Connection-thread replay before the first player profiles. No plugin calls. */
    public static void onViewReady(final int entityId) {
        final McPlayer player = get(entityId);
        if (player != null) player.publishHiddenPlayers();
    }

    /** Called after the native PLAY slot is ready to accept targeted packets. */
    public static void onPlayReady(final int entityId) {
        synchronized (CREATE_LOCK) {
            if (stopping) return;
            PlayerProgression.ready(entityId);
            if (!JOINING.remove(entityId)) return;
            final McPlayer player = get(entityId);
            if (player != null) publishLocked(player);
        }
    }

    /** A live checkpoint never seals the progression session. */
    public static byte[] checkpointBook(int entityId) {
        return PlayerProgression.checkpointBook(entityId);
    }

    /** All input is from a bounded, verified native playerdata session.
     * Stage the full inventory and recipe book before changing live state. */
    public static boolean applyCheckpoint(int id, int dimension, double x, double y, double z,
                                          float yaw, float pitch, int mode, int held,
                                          String entries, String stats, int[] points,
                                          byte[] values, byte[] abilities, byte[] recipes, byte[] ender) {
        final McPlayer player = get(id);
        final var inventory = InventoryBridge.inventoryOf(id);
        if (player == null || inventory == null || held < 0 || held > 8) return false;
        final var chest = new com.mcchajian.rt.inventory.EnderChestInventory(player);
        if (!chest.restore(ender, false)) return false;
        final var staged = new PlayerInventoryImpl(player);
        staged.setHeldItemSlot(held);
        if (!entries.isEmpty()) {
            for (String row : entries.split(INVENTORY_ENTRY_SEP)) {
                if (!applySavedInventoryRow(staged, row)) return false;
            }
        }
        final var book = new com.mcchajian.rt.recipe.RecipeBook();
        book.loadPayload(recipes);
        if (!player.restoreCheckpoint(dimension, x, y, z, yaw, pitch, mode, points, values, abilities)) {
            return false;
        }
        synchronized (inventory) {
            inventory.installLoadedInventory(staged);
            player.personalStorage().installLoaded(chest);
        }
        if (applySavedStats(id, stats) != 1) throw new IllegalStateException("Player left during load");
        PlayerProgression.reloadBook(id, book);
        player.syncLoadedState();
        return true;
    }

    public static byte[] savedRecipeBook(final int entityId) {
        return PlayerProgression.savedRecipeBook(entityId);
    }

    public static void updateRecipeBookSettings(final int entityId, final int bookType,
                                                final boolean open, final boolean filtering) {
        PlayerProgression.updateSettings(entityId, bookType, open, filtering);
    }

    public static void markRecipeBookSeen(final int entityId, final int displayId) {
        PlayerProgression.markSeen(entityId, displayId);
    }

    /** Protocol 774 advancement screen selection, published on the server tick thread. */
    public static void requestAdvancementTab(final int entityId, final String id) {
        PlayerProgression.requestTab(entityId, id);
    }

    public record AdvancementDefinition(String id, String parent, List<String> criteria) {
    }

    public static List<AdvancementDefinition> advancementDefinitions() {
        return AdvancementDefinitionIndex.DEFINITIONS;
    }

    private static final class AdvancementDefinitionIndex {
        private static final List<AdvancementDefinition> DEFINITIONS = load();

        private static List<AdvancementDefinition> load() {
            List<AdvancementDefinition> definitions = new ArrayList<>();
            AdvancementService.advancementIterator().forEachRemaining(advancement -> {
                Advancement parent = advancement.getParent();
                definitions.add(new AdvancementDefinition(advancement.getKey().toString(),
                        parent == null ? null : parent.getKey().toString(), List.copyOf(advancement.getCriteria())));
            });
            return List.copyOf(definitions);
        }
    }

    public static boolean isAdvancementDone(UUID uuid, String id) {
        return uuid != null && PlayerProgression.isDone(uuid, id);
    }

    public static boolean changeAdvancementCriterion(UUID uuid, String id, String criterion, boolean grant) {
        return uuid != null && PlayerProgression.changeCriterion(uuid, id, criterion, grant);
    }

    public static AdvancementProgress getAdvancementProgress(McPlayer player, Advancement advancement) {
        return PlayerProgression.progress(player, advancement);
    }

    public static void tickProgression() {
        PlayerProgression.tick();
        com.mcchajian.rt.bukkit.PlayerSleep.tick();
    }

    public static void shutdownProgression() {
        com.mcchajian.rt.bukkit.PlayerSleep.shutdown();
        com.mcchajian.rt.bukkit.PlayerTeleports.shutdown();
        PlayerProgression.shutdown();
    }

    /**
     * 真实玩家移动（C++ 连接线程 upcall，服务端接受该移动包后调用）。
     *
     * <p>同步写该玩家<b>自己的</b> C++ 实体池槽（{@link McPlayer#applyNetworkPosition}，
     * 0 JNI），因此不同玩家的 {@code getLocation()} 互不影响 —— 这是「单 Java 玩家 ↔
     * 多网络连接共享同一位置」的修复点。未知 entity id（刚断开）直接返回"未取消"。
     *
     * <p><b>PlayerMoveEvent 取消语义（审计 §1.11 P1 修复）</b>：与 CraftBukkit
     * {@code ServerGamePacketListenerImpl#handleMovePlayer} 一致 —— 先写位置、在
     * <b>同一移动包处理路径上同步派发</b>事件，取消则立即用 {@code before} 回写实体池
     * 坐标并把 {@code true} 返回给 C++（C++ 再回退服务端位置 + 发
     * {@code Teleport Entity(0x7B)} 回拉客户端）。取消不再"只暴露状态、不回滚"。
     *
     * @param entityId 网络实体 id
     * @param x        服务端权威坐标 X
     * @param y        服务端权威坐标 Y
     * @param z        服务端权威坐标 Z
     * @param yaw      朝向 yaw（度；{@code NaN} = 该包不带朝向，保持原值）
     * @param pitch    朝向 pitch（度；{@code NaN} = 保持原值）
     * @return {@code true} = 插件取消了本次移动（实体池坐标已回滚到写前位置）
     */
    public static boolean onMove(final int entityId, final double x, final double y,
                                 final double z, final float yaw, final float pitch) {
        final McPlayer player = (entityId > 0) ? BY_ENTITY_ID.get(Integer.valueOf(entityId)) : null;
        if (player == null) {
            return false;
        }
        // 先取"写前"快照（位置 + 朝向），再写池槽；派发在同一线程同步完成。
        // 不能用 getLocation() 当快照：它返回的 Location 只带 x/y/z（yaw/pitch 为 0），
        // 会让 PlayerMoveEvent.from 的朝向失真、取消回滚把朝向清零。
        final double beforeX = player.getX();
        final double beforeY = player.getY();
        final double beforeZ = player.getZ();
        final float beforeYaw = player.getYaw();
        final float beforePitch = player.getPitch();
        player.applyNetworkPosition(x, y, z, yaw, pitch);
        final org.bukkit.Location before = new org.bukkit.Location(player.getWorld(),
                beforeX, beforeY, beforeZ, beforeYaw, beforePitch);
        final boolean cancelled =
                com.mcchajian.rt.event.PlayerEventDispatcher.dispatchMove(player, before);
        if (cancelled) {
            // 回滚实体池坐标 + 朝向（该玩家自己的槽；0 JNI 直写）——取消后必须是原状态。
            player.applyNetworkPosition(beforeX, beforeY, beforeZ, beforeYaw, beforePitch);
        }
        return cancelled;
    }

    /** Connection callback after Respawn has installed the actual dimension.
     * There is no second cancellable move and no plugin call on this thread. */
    public static void onWorldArrival(int entityId, double x, double y, double z, float yaw, float pitch) {
        McPlayer player = get(entityId);
        if (player == null) return;
        onWorldSwitch(entityId);
        player.applyNetworkPosition(x, y, z, yaw, pitch);
    }

    public static void onWorldReady(int entityId, int from, int to) {
        com.mcchajian.rt.bukkit.PlayerTeleports.arrived(get(entityId), from, to);
    }

    /** A client discards the mounted entity tree on respawn into a different dimension. */
    public static void onWorldSwitch(final int entityId) {
        final McPlayer player = get(entityId);
        if (player != null) {
            player.invalidateActiveHand();
            player.detachPassengers();
        }
    }

    /**
     * 真实玩家断线（C++ 连接线程在注销 PlaySlot 前 upcall）。
     *
     * <p>从映射/顺序表移除 → 标记离线 → 注销背包 → despawn 该玩家实体池槽（槽复用）。
     * 幂等：未知 id / 已移除直接返回。
     *
     * @param entityId 网络实体 id
     */
    private static java.util.concurrent.CountDownLatch queueQuit(final McPlayer player) {
        return QUITTING.computeIfAbsent(player.getNetworkEntityId(), ignored -> {
            var ready = new java.util.concurrent.CountDownLatch(1);
            com.mcchajian.rt.event.PlayerEventDispatcher.enqueueQuit(player, ready);
            return ready;
        });
    }

    /** Connection thread. No registry or network lock is held while waiting for the tick thread. */
    public static void beforeDisconnect(final int entityId) {
        final java.util.concurrent.CountDownLatch events;
        synchronized (CREATE_LOCK) {
            final McPlayer player = get(entityId);
            if (player == null || JOINING.contains(entityId)) return;
            events = queueQuit(player);
        }
        try {
            if (!events.await(5, java.util.concurrent.TimeUnit.SECONDS)) {
                System.err.println("[players] tick stalled before quit save for entityId=" + entityId);
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
    }

    /** Optional JNI notification. The same connection stays registered through both calls. */
    private static void onDisconnectSave(int entityId, boolean completed, int result) {
        McPlayer player = get(entityId);
        if (player != null) player.recordDisconnectSave(completed, result);
    }

    /** Last tick. Dispatch outstanding plugin changes before native workers flush their snapshots. */
    public static void beforeNetworkShutdown() {
        synchronized (CREATE_LOCK) {
            stopping = true;
            for (McPlayer player : ONLINE) queueQuit(player);
        }
        com.mcchajian.rt.event.PlayerEventDispatcher.finishPending();
    }

    public static void onLeave(final int entityId) {
        synchronized (CREATE_LOCK) {
            final boolean wasJoining = JOINING.remove(entityId);
            PlayerProgression.leave(entityId);
            for (int i = PENDING.size() - 1; i >= 0; i--) {
                if (PENDING.get(i).entityId == entityId) {
                    PENDING.remove(i);
                }
            }
            final McPlayer player = BY_ENTITY_ID.remove(Integer.valueOf(entityId));
            com.mcchajian.rt.Bootstrap.forgetPlayerSync(entityId);
            // 审计 P0：背包注销必须无条件执行（幂等），不能因为 McPlayer 句柄已缺失就
            // 跳过 —— 否则 InventoryBridge 的 BY_ENTITY_ID / registered 会留下离线玩家
            // 背包（后续拾取可能仍写进去）。先注销，再处理玩家句柄。
            InventoryBridge.unregisterForPlayer(entityId);
            // 仲裁真错误 #5：BossBar 断线清理 —— 退服玩家必须从所有 BossBar 的
            // 玩家集合移除（否则离线句柄永久残留，之后每次 bar update 都向失效
            // entity_id 发空包 = 小泄漏 + 语义错误）。按 entity_id 通配所有 bar。
            final int bossBarSlotsRemoved =
                    com.mcchajian.rt.boss.BossRegistry.instance().onPlayerLeave(entityId);
            if (bossBarSlotsRemoved > 0
                    && com.mcchajian.rt.boss.BossBridge.statsEnabled()) {
                System.err.println("[boss] onLeave entity_id=" + entityId
                        + " removed from " + bossBarSlotsRemoved
                        + " BossBar player slot(s) (no REMOVE packet: connection closed)");
            }
            if (player == null) {
                return;
            }
            // 事件派发接线（handlerlist 任务）：入队真实 PlayerQuitEvent（tick 线程派发；
            // 本任务只加事件派发，不改动原有接线/清理顺序）。
            if (QUITTING.remove(entityId) == null && !wasJoining) {
                com.mcchajian.rt.event.PlayerEventDispatcher.onQuit(player);
            }
            BY_NAME.remove(player.getName(), player);
            BY_UUID.remove(player.getUniqueId(), player);
            ONLINE.remove(player);
            player.markOffline();
            // 背包注销已在函数开头无条件执行（幂等）；这里不再重复调用。不可留悬垂引用，
            // 见 InventoryBridge.unregisterForPlayer 的 registered 清理。
            try {
                player.remove();   // despawn C++ 实体池槽 + 从活实体表摘除
            } catch (Throwable ignored) {
                // 池不可用（纯 JVM 自检）时 remove 会抛；已离线，不影响注册表一致性。
            }
        }
    }

    // ==================================================================
    // fix-reconnect-state（A3）：playerdata 背包 ↔ Java 真实背包
    //
    // 流转方向（都在 C++ 连接线程的真实时间点，零轮询）：
    //   · 进服（PLAY 首屏发包**之前**）→ applySavedInventory：把 playerdata 的
    //     Inventory 条目写进该玩家自己的 PlayerInventoryImpl，随后首屏
    //     Container Set Content(0x12) 自然带上真实物品（不再是默认创造栏）；
    //   · 退服（playerdata 写回**之前**）→ savedInventory：把 Java 背包读成
    //     playerdata 需要的形式，C++ 写回 NBT。
    // 条目的物品名用 vanilla NBT 的注册表名（"minecraft:stone"），与
    // Material#getKey()/Material#matchMaterial 同一命名空间，避免自己造映射表。
    // ==================================================================

    /** 条目分隔符（物品名/数字里不可能出现；用换行而不是正则元字符）。 */
    private static final String INVENTORY_ENTRY_SEP = "\n";
    /** 条目内字段分隔符：本地槽 | 物品名 | 数量 | 载荷标记。 */
    private static final char INVENTORY_FIELD_SEP = '|';
    private static final HexFormat INVENTORY_HEX = HexFormat.of();
    private static final byte[] PROTOTYPE_PAYLOAD = {};

    /**
     * 用 playerdata 的 Inventory 列表替换该玩家的服务端背包（包括明确的空列表）。
     *
     * @param entityId 网络实体 id（{@code PlaySlot::entity_id}，&gt;0）
     * @param entries  换行分隔的 {@code slot|id|count|marker}。{@code 1} = 原型，{@code 0} =
     *                 未解码存档（也接受旧三字段格式），{@code h<hex>} = 带根名的磁盘 NBT。
     *                 {@code null} 表示未提供列表。
     * @return 成功写入条数；{@code -1} = 该 entityId 没有登记的在线玩家/背包
     */
    public static int applySavedInventory(final int entityId, final String entries) {
        final PlayerInventoryImpl inventory = InventoryBridge.inventoryOf(entityId);
        if (inventory == null) {
            return -1;
        }
        if (entries == null) {
            return 0;
        }
        synchronized (inventory) {
            inventory.clear();
            int applied = 0;
            for (final String line : entries.split(INVENTORY_ENTRY_SEP)) {
                if (applySavedInventoryRow(inventory, line)) {
                    ++applied;
                }
            }
            return applied;
        }
    }

    private static boolean applySavedInventoryRow(final PlayerInventoryImpl inventory,
                                                  final String line) {
        final String[] fields = line.split("\\|", -1);
        if (fields.length != 3 && fields.length != 4) {
            return false;
        }
        final int slot;
        final int count;
        try {
            slot = Integer.parseInt(fields[0]);
            count = Integer.parseInt(fields[2]);
        } catch (final NumberFormatException badNumber) {
            return false;
        }
        final String id = fields[1];
        if (slot < 0 || slot >= InventoryLayout.SIZE || count <= 0 || id.isEmpty()) {
            return false;
        }
        final String marker = fields.length == 3 ? "0" : fields[3];
        if (!marker.equals("0")) {
            try {
                final byte[] payload;
                if (marker.equals("1")) {
                    payload = PROTOTYPE_PAYLOAD;
                } else if (marker.startsWith("h") && marker.length() > 1) {
                    payload = INVENTORY_HEX.parseHex(marker, 1, marker.length());
                } else {
                    return false;
                }
                final ItemStack decoded = ContainerStackCodec.decodeDiskStack(id, count, payload);
                if (inventory.setLoadedItem(slot, decoded)) {
                    return true;
                }
            } catch (final IllegalArgumentException unsupportedPayload) {
                // Native keeps the original bytes. Java can still display the legacy projection.
            }
        }
        // Mod items have no legacy Material projection. Native playerdata stores prototype
        // items without a payload marker (3-field rows), so a mod row arrives here with
        // marker "0": rebuild the prototype mod stack from its namespaced id. If the mod item
        // is not registered in this session it stays an opaque (unprojected) slot, exactly like
        // an unknown vanilla payload — never silently turned into a vanilla item.
        if (com.mcchajian.rt.inventory.ModItemRegistry.isModNamespace(id)) {
            try {
                final ItemStack decoded = ContainerStackCodec.decodeDiskStack(
                        id, count, PROTOTYPE_PAYLOAD);
                if (inventory.setLoadedItem(slot, decoded)) {
                    return true;
                }
            } catch (final IllegalArgumentException unsupportedModItem) {
                // fall through to the opaque origin (keeps the original id on disk)
            }
        }
        return inventory.setLoadedOpaqueItem(slot, id, Material.matchMaterial(id), count);
    }

    /**
     * 退服时读该玩家背包（41 个本地槽，空槽跳过）→ playerdata Inventory 条目。
     *
     * @param entityId 网络实体 id
     * @return 换行分隔的 {@code slot|id|count|marker}；{@code null} = 无该玩家
     * @throws IllegalStateException 非空槽无法无损编码，整个背包快照失败
     */
    public static String savedInventory(final int entityId) {
        return savedInventoryWithMenu(entityId, null);
    }

    public static String savedInventoryWithMenu(final int entityId, final byte[] pending) {
        final PlayerInventoryImpl inventory = InventoryBridge.inventoryOf(entityId);
        if (inventory == null) {
            return null;
        }
        final StringBuilder out = new StringBuilder(64);
        synchronized (inventory) {
            final var projected = pending == null ? null : inventory.savedWithMenu(
                    com.mcchajian.rt.inventory.MenuItems.decode(pending));
            for (int slot = 0; slot < InventoryLayout.SIZE; slot++) {
                final PlayerInventoryImpl.SavedItem item;
                try {
                    item = projected == null ? inventory.getSavedItem(slot) : projected[slot];
                } catch (final IllegalArgumentException invalidStack) {
                    throw new IllegalStateException("Cannot save player " + entityId
                            + " inventory slot " + slot, invalidStack);
                }
                if (item == null) {
                    continue;
                }
                if (out.length() > 0) {
                    out.append(INVENTORY_ENTRY_SEP);
                }
                out.append(slot).append(INVENTORY_FIELD_SEP)
                        .append(item.id()).append(INVENTORY_FIELD_SEP)
                        .append(item.count()).append(INVENTORY_FIELD_SEP);
                final byte[] payload = item.payload();
                if (payload == null) {
                    out.append('0');
                } else if (payload.length == 0) {
                    out.append('1');
                } else {
                    INVENTORY_HEX.formatHex(out.append('h'), payload);
                }
            }
        }
        return out.toString();
    }

    // ==================================================================
    // fix-reconnect-state（a2-dead-v2）：playerdata 血量/饥饿/经验 ↔ Java 真实状态
    //
    // 与背包同一条"真实时间点"事件：
    //   · 进服（首屏 Set Health(0x66)/Set Experience(0x65) 之前）→ applySavedStats；
    //   · 退服（playerdata 写回之前）→ Bootstrap.networkPlayerStats 读回（native 侧
    //     已有该桥）→ native 写 .dat。
    // 只回填不加载会让每次进服都把存档血量/等级重置成默认值 —— 必须成对做。
    // ==================================================================

    /**
     * 进服时用 playerdata 的血量/饥饿/经验初始化该玩家的 Java 真实状态。
     *
     * <p>格式与 {@code Bootstrap.networkPlayerStats} 相同（同一个分隔符）：
     * {@code "health|food|saturation|progress|level|total"}。
     * 非法/非有限值不应用（保持默认，不伪造）。
     *
     * @param entityId 网络实体 id
     * @param stats    状态串（{@code null}/空串 = 无存档值）
     * @return 1 = 已应用；0 = 无/非法（保持默认值）；{@code -1} = 无该玩家
     */
    public static int applySavedStats(final int entityId, final String stats) {
        final McPlayer player = BY_ENTITY_ID.get(Integer.valueOf(entityId));
        if (player == null) {
            return -1;
        }
        if (stats == null || stats.isEmpty()) {
            return 0;
        }
        final String[] fields = stats.split("\\|", -1);
        if (fields.length != 6 && fields.length != 8) return 0;
        final double health;
        final int food;
        final float saturation;
        final float exhaustion;
        final int timer;
        final float progress;
        final int level;
        final int total;
        try {
            health = Double.parseDouble(fields[0]);
            food = Integer.parseInt(fields[1]);
            saturation = Float.parseFloat(fields[2]);
            progress = Float.parseFloat(fields[3]);
            level = Integer.parseInt(fields[4]);
            total = Integer.parseInt(fields[5]);
            exhaustion = fields.length == 8 ? Float.parseFloat(fields[6]) : 0f;
            timer = fields.length == 8 ? Integer.parseInt(fields[7]) : 0;
        } catch (final NumberFormatException badNumber) {
            return 0;
        }
        if (!Double.isFinite(health) || health < 0.0d) {
            return 0;
        }
        player.setHealth(health);
        if (food >= 0) {
            player.setFoodLevel(food);
        }
        if (Float.isFinite(saturation)) {
            player.setSaturation(saturation);
        }
        player.setExhaustion(exhaustion);
        player.loadFoodTimer(timer);
        if (level >= 0 && total >= 0 && Float.isFinite(progress)) {
            // Restore the independent bar and XpTotal without emitting a level-change event on login.
            player.loadExperience(level, progress, total);
        }
        return 1;
    }

    // ==================================================================
    // 查询（Java tick 线程 / 插件；读锁无、O(1)）
    // ==================================================================

    /**
     * {@code entityId → McPlayer}（热路径，目标 ≤50 ns/op）。
     *
     * @param entityId 网络实体 id
     * @return 在线玩家；未在线/{@code entityId<=0} 返回 {@code null}
     */
    public static McPlayer get(final int entityId) {
        if (entityId <= 0) {
            return null;
        }
        return BY_ENTITY_ID.get(Integer.valueOf(entityId));
    }

    /** 按精确玩家名查在线玩家（Bukkit 语义：无此人 = null）。 */
    public static McPlayer byName(final String name) {
        if (name == null || name.isEmpty()) {
            return null;
        }
        return BY_NAME.get(name);
    }

    /** 按 UUID 查在线玩家（Bukkit 语义：无此人 = null）。 */
    public static McPlayer byUuid(final UUID uuid) {
        if (uuid == null) {
            return null;
        }
        return BY_UUID.get(uuid);
    }

    /** 在线玩家顺序快照（进服顺序；只读，可能为空）。 */
    public static List<McPlayer> online() {
        if (ONLINE.isEmpty()) {
            return Collections.emptyList();
        }
        return new ArrayList<>(ONLINE);
    }

    /** 当前真实在线玩家数。 */
    public static int onlineCount() {
        return ONLINE.size();
    }

    /** 是否登记了真实在线玩家（{@code false} = Server 应回退到合成玩家）。 */
    public static boolean hasRealPlayers() {
        return !ONLINE.isEmpty();
    }

    /**
     * 事件 {@code getPlayer()} 解析：真实 {@code entityId} 优先，否则回退合成句柄。
     *
     * @param entityId  事件携带的网络实体 id（{@code -1} = 未知）
     * @param fallbackIfUnknown 未知时的回退句柄（Bootstrap 的合成玩家，可为 null）
     * @return 解析出的玩家句柄（可能为 {@code null}，调用方需处理）
     */
    public static McPlayer resolve(final int entityId, final McPlayer fallbackIfUnknown) {
        final McPlayer real = get(entityId);
        return (real != null) ? real : fallbackIfUnknown;
    }

    // ==================================================================
    // 创建 / 待处理
    // ==================================================================

    /** 待处理 join（启动竞态窗口用）。 */
    private static final class PendingJoin {
        final int entityId;
        final String name;
        final UUID uuid;
        final double x;
        final double y;
        final double z;
        final int gameMode;
        final float yaw;
        final float pitch;
        final int[] points;
        final byte[] values;
        final byte[] abilities;
        final byte[] ender;

        PendingJoin(final int entityId, final String name, final UUID uuid,
                    final double x, final double y, final double z, final int gameMode,
                    final float yaw, final float pitch, final int[] points, final byte[] values, final byte[] abilities, final byte[] ender) {
            this.ender = ender == null ? null : ender.clone();
            this.values = values == null ? null : values.clone();
            this.abilities = abilities == null ? null : abilities.clone();
            this.points = points == null ? null : points.clone();
            this.entityId = entityId;
            this.name = name;
            this.uuid = uuid;
            this.x = x;
            this.y = y;
            this.z = z;
            this.gameMode = gameMode;
            this.yaw = yaw;
            this.pitch = pitch;
        }
    }

    /** 在创建锁内创建 {@link McPlayer} 并登记（重复 entityId 先清理旧句柄）。 */
    private static void createLocked(final PendingJoin pending) {
        final McWorld world = BukkitBridge.world();
        if (world == null) {
            // 理论不可达（ready=true 之前已建世界）；保守：保留待处理，下一次就绪再试。
            PENDING.add(pending);
            return;
        }
        final McPlayer previous = BY_ENTITY_ID.remove(Integer.valueOf(pending.entityId));
        if (previous != null) {
            BY_NAME.remove(previous.getName(), previous);
            BY_UUID.remove(previous.getUniqueId(), previous);
            ONLINE.remove(previous);
            previous.markOffline();
            InventoryBridge.unregisterForPlayer(pending.entityId);
            try {
                previous.remove();
            } catch (Throwable ignored) {
                // 同上：池不可用时忽略
            }
        }
        final McPlayer player;
        try {
            player = new McPlayer(world, pending.entityId, pending.name, pending.uuid,
                    pending.x, pending.y, pending.z, pending.gameMode == 0);
        } catch (Throwable failure) {
            if (!failureLogged) {
                failureLogged = true;
                System.err.println("[players] McPlayer create failed for entityId="
                        + pending.entityId + " name=" + pending.name + ": " + failure);
            }
            return;
        }
        player.personalStorage().restore(pending.ender, true);
        player.restorePersistentData(pending.values);
        player.restorePoints(pending.points);
        player.initializeNetworkGameMode(pending.gameMode);
        player.restoreSavedAbilities(pending.abilities);
        player.setRotation(pending.yaw, pending.pitch);
        BY_ENTITY_ID.put(Integer.valueOf(pending.entityId), player);
        if (!JOINING.contains(pending.entityId)) publishLocked(player);
    }

    private static void publishLocked(McPlayer player) {
        BY_NAME.put(player.getName(), player);
        if (player.getUniqueId() != null) {
            BY_UUID.put(player.getUniqueId(), player);
        }
        ONLINE.add(player);
        // 事件派发接线（handlerlist 任务）：入队真实 PlayerJoinEvent（tick 线程派发；
        // 不改动原有接线，连接线程只做无锁入队）。
        com.mcchajian.rt.event.PlayerEventDispatcher.onJoin(player);
        // fix-ui-packets：真实连接进服 → 重放「创建于合成回退句柄阶段」的 BossBar ADD。
        // 这些 bar 的 ADD 早于任何 PLAY 连接（写出 0 连接），真实客户端进服后不会自动
        // 收到 → BossBar 不显示。每次连接只走 1 次（低频），非 tick 热路径；bar 集合
        // 不含回退句柄时该方法 O(1) 直接返回，正常单连接/无连接行为逐字不变。
        try {
            com.mcchajian.rt.boss.BossRegistry.instance().onPlayerJoin(player);
        } catch (Throwable ignored) {
            // BossBar 重放失败不能阻断玩家注册（与上面 remove() 的护栏同理）。
        }
    }

    /** 16 字节 UUID → {@link UUID}；长度非法返回 null（不伪造 UUID）。 */
    private static UUID uuidFrom(final byte[] raw) {
        if (raw == null || raw.length != 16) {
            return null;
        }
        long most = 0L;
        long least = 0L;
        for (int i = 0; i < 8; i++) {
            most = (most << 8) | (raw[i] & 0xFFL);
            least = (least << 8) | (raw[i + 8] & 0xFFL);
        }
        return new UUID(most, least);
    }

    // ==================================================================
    // 自测 / 性能探针（默认零输出；仅 MCCHAJIAN_PLAYER_BENCH=1 时运行）
    // ==================================================================

    /** 性能探针开关（环境变量；默认关闭，默认运行 0 输出）。 */
    public static final String BENCH_ENV = "MCCHAJIAN_PLAYER_BENCH";

    /**
     * {@code entityId → McPlayer} 查找性能探针（opt-in；由 {@code Bootstrap.start} 调用）。
     *
     * <p>测的是<b>真实热路径</b> {@link #get(int)}：两个真实 entity id 在注册表中交替命中
     * 1,000,000 次（同一 CHM/Integer 装箱/对象图），输出
     * {@code [players] lookup n=1000000 ns_per_op=<x> hit=1}。用合成回退玩家做值（不新造
     * 玩家、不污染在线列表），跑完立即移除临时映射；默认（未设环境变量）完全不执行。
     */
    public static void runLookupBenchIfRequested() {
        final String raw = System.getenv(BENCH_ENV);
        if (raw == null || raw.trim().isEmpty() || "0".equals(raw.trim())) {
            return;
        }
        final McPlayer value = fallback;
        if (value == null) {
            System.out.println("[players] lookup bench skipped: no fallback player");
            return;
        }
        final int idA = Integer.MAX_VALUE - 1;
        final int idB = Integer.MAX_VALUE - 2;
        BY_ENTITY_ID.put(Integer.valueOf(idA), value);
        BY_ENTITY_ID.put(Integer.valueOf(idB), value);
        final int iterations = 1_000_000;
        long sink = 0L;
        // 预热：让 CHM/Integer 缓存/JIT 达到稳态（预热不计入结果）。
        for (int i = 0; i < 200_000; i++) {
            sink += (get((i & 1) == 0 ? idA : idB) != null) ? 1 : 0;
        }
        final long t0 = System.nanoTime();
        for (int i = 0; i < iterations; i++) {
            sink += (get((i & 1) == 0 ? idA : idB) != null) ? 1 : 0;
        }
        final long elapsed = System.nanoTime() - t0;
        BY_ENTITY_ID.remove(Integer.valueOf(idA));
        BY_ENTITY_ID.remove(Integer.valueOf(idB));
        final double nsPerOp = (double) elapsed / (double) iterations;
        System.out.printf(java.util.Locale.ROOT,
                "[players] lookup n=%d ns_per_op=%.1f sink=%d%n", iterations, nsPerOp, sink);
    }

    /** 诊断文本（交付报告用）：在线数 + 每个玩家的 entityId/name/uuid。 */
    public static String describe() {
        final StringBuilder sb = new StringBuilder();
        sb.append("online=").append(ONLINE.size()).append(' ');
        final List<McPlayer> snapshot = online();
        for (int i = 0; i < snapshot.size(); i++) {
            final McPlayer p = snapshot.get(i);
            if (i > 0) {
                sb.append(';');
            }
            sb.append(p.getNetworkEntityId()).append(':').append(p.getName())
                    .append(':').append(p.getUniqueId());
        }
        return sb.toString();
    }

    /** 自检用：清空注册表（不动合成回退玩家；仅纯 JVM 自测调用）。 */
    static void clearForTest() {
        synchronized (CREATE_LOCK) {
            for (final McPlayer player : new ArrayList<>(BY_ENTITY_ID.values())) {
                BY_ENTITY_ID.remove(Integer.valueOf(player.getNetworkEntityId()));
                BY_NAME.remove(player.getName(), player);
                BY_UUID.remove(player.getUniqueId(), player);
                player.markOffline();
                try {
                    player.remove();
                } catch (Throwable ignored) {
                    // 纯 JVM：无池
                }
            }
            ONLINE.clear();
            QUITTING.clear();
            JOINING.clear();
            stopping = false;
            PENDING.clear();
        }
    }

    /** 仅诊断用：名字 → 字节数组（避免调用方在每次查询时分配）。 */
    static byte[] utf8(final String text) {
        return (text == null) ? new byte[0] : text.getBytes(StandardCharsets.UTF_8);
    }
}
