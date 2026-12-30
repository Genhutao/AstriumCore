package com.mcchajian.rt.bukkit;

import com.mcchajian.rt.NativeBridge;
import com.mcchajian.rt.inventory.McPersistentDataContainer;
import com.mcchajian.rt.inventory.Nbt;
import com.mcchajian.rt.player.PlayerDeathHandler;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import org.bukkit.Chunk;
import org.bukkit.GameRule;
import org.bukkit.FeatureFlag;

/**
 * P6d：{@link org.bukkit.World} 的<b>真实类</b>实现（取代返回 {@code null} 的代理）。
 *
 * <p>契约：{@code docs/contracts/handle-unify-v1.md}。
 * {@code getName()="world"}、{@code getUID()} 固定 UUID、
 * {@code getSpawnLocation()} 读取原生实时出生点（无 JNI 时仅读取 level.dat 快照）、
 * {@code getMinHeight()=-64}、{@code getMaxHeight()=320}、{@code getSeaLevel()=63}；
 * {@code getBlockAt(...)} 返回 {@link McBlock}。
 *
 * <p><b>Task-121 返回值策略</b>（遵守 {@code docs/C++优先准则与搬运度矩阵.md} §9.2
 * 「永远禁止返回编造的值」）：
 * <ul>
 *   <li><b>能真实实现</b> → 读 native/store 真实数据（方块 state、C++ 实体池、store 头）；</li>
 *   <li><b>不能实现</b> → 抛 {@link UnsupportedOperationException}（消息写明缺什么），
 *       不再返回"看起来合理但错误"的 null / 0 / false / 空集合；</li>
 *   <li><b>空集合确实正确</b>（例如本实现无自定义生成器 → 无 populator）→ 保留并就地注释。</li>
 * </ul>
 * <p><b>遗留清零（2026-12-10，ADR-6 口径）</b>：原先「126 处静默假值 + 144 处空实现」已逐方法清零，
 * 判定结果只有三类（分类明细见 {@code build/tmp/mcworld-truth/CLASSIFY.md}）：
 * <ul>
 *   <li><b>A 类 15 个 → 真实现</b>：读取真实数据源（level.dat 元数据 / store 方块 state /
 *       C++ 实体池 / 世界对象图 / Java 侧权威状态）；</li>
 *   <li><b>B 类 237 个 → 诚实 UOE</b>：消息写明缺哪个子系统、缺什么数据通道，绝不静默假装成功；</li>
 *   <li><b>C 类 18 个 → 保留空值 + 就地注释</b>：注释说明「为什么这个空集合/0/false 是正确的」。</li>
 * </ul>
 * 静态门禁 {@code build/tmp/mcworld-truth/lint_no_silent_fake.py} 断言本文件
 * **0 个无注释静默假值 + 0 个空实现**。本类显式实现 {@code org.bukkit.World} 的 413 个方法
 * （5 个 Adventure 默认方法改为继承库默认实现，不再用 {@code null} 覆盖真实的默认语义）。
 */
public final class McWorld implements org.bukkit.World {
    private static final String[] WORLD_NAMES = {"world", "world_nether", "world_the_end"};
    private static final String[] DIMENSION_KEYS = {"overworld", "the_nether", "the_end"};
    private final int dimension;
    private final java.util.UUID uid;
    private final org.bukkit.NamespacedKey key;
    private final ChunkTickets tickets = new ChunkTickets(this);
    private final WorldStructures structures = new WorldStructures(this);
    private final java.util.Map<Long, McPersistentDataContainer> chunkData = new java.util.HashMap<>();

    public McWorld() { this(0); }

    McWorld(int dimension) {
        if (dimension < 0 || dimension >= WORLD_NAMES.length) {
            throw new IllegalArgumentException("Invalid dimension " + dimension);
        }
        this.dimension = dimension;
        this.uid = new java.util.UUID(0L, 0xd1L + dimension);
        // Retain the historical primary key. Lookup also accepts minecraft:overworld.
        this.key = org.bukkit.NamespacedKey.minecraft(dimension == 0 ? "world" : DIMENSION_KEYS[dimension]);
    }

    public int dimensionId() { return dimension; }

    boolean matchesKey(net.kyori.adventure.key.Key other) {
        return "minecraft".equals(other.namespace()) &&
                (key.getKey().equals(other.value()) || DIMENSION_KEYS[dimension].equals(other.value()));
    }

    /**
     * 世界级元数据表（{@link org.bukkit.metadata.Metadatable} 的真实实现）。
     *
     * <p>元数据是<b>纯 Java 侧状态</b>（Bukkit 的 MetadataStore 语义也只存在于进程内），
     * 不需要 native 子系统 —— 因此按 {@code McEntity} 的同一实现口径落地，
     * 而不是返回空集合伪装「没有元数据」。
     */
    private final java.util.Map<String, java.util.List<org.bukkit.metadata.MetadataValue>> metadata
            = new java.util.LinkedHashMap<>();

    /**
     * P1-14：世界边界（懒创建后缓存 —— 不每次新建）。
     *
     * <p>唯一实例：{@code getWorldBorder()} 的返回值、{@code Bootstrap.onTick} 的初始
     * 边界同步、本类其它边界相关调用看到的都是同一份状态（vanilla {@code ServerLevel}
     * 也是每世界单一边界对象）。状态/发包实现见 {@link McWorldBorder}。
     */
    private volatile McWorldBorder worldBorder;
    private volatile McPersistentDataContainer worldData;

    // ================================================================
    //  P17：世界时间（宿主 mc_worldtime 状态机的 JNI 直连）
    //
    //  数据流（宿主运行时 = 真实路径）：
    //    /time set|add / 插件 World#setTime|setFullTime
    //      → NativeBridge.worldtimeSetDayTime/SetFullTime（JNI）
    //      → 宿主 tick 线程唯一的 mc_worldtime 状态机（native/src/world/worldtime.h）
    //      → 下一 tick Acceptor::tick_world 检测 change_seq → 广播 Set Time(0x6F)
    //      → 客户端时钟真实变化；
    //    World#getTime/getFullTime 同源读该状态机（真实 tick 值，随时间推进）。
    //
    //  线程约束：状态机是 tick 线程独占的单写者（worldtime.h 头部契约）。上述方法
    //  只允许在 tick 线程调用（插件 onTick / 命令执行）；连接线程/异步线程调用会被
    //  native 侧以 IllegalStateException 明确拒绝（不产生数据竞争）。
    //
    //  回退（仅 native 未绑定：纯 JVM 自检 / 无宿主场景）：
    //    getTime/getFullTime 未写过时读真实 level.dat；写入落在下面 fallback 字段，
    //    并在首次回退时打印一次明确日志。宿主运行时**永不**走回退路径。
    // ================================================================
    /** "回退字段从未被写过"的哨兵（真实 level.dat 的 Time/DayTime 可以取任意 long）。 */
    private static final long FALLBACK_UNSET = Long.MIN_VALUE;
    /** 回退的当日时间（0..23999；仅 native 未绑定 = 纯 JVM 时使用）。 */
    private volatile long fallbackDayTime = FALLBACK_UNSET;
    /** 回退的世界总时间（仅 native 未绑定 = 纯 JVM 时使用）。 */
    private volatile long fallbackFullTime = FALLBACK_UNSET;

    /**
     * 运行期可写且<b>真实生效</b>的 gamerule 覆盖值（规范规则 ID → 十进制/布尔文本）。
     *
     * <p>目前只有 {@code max_block_modifications}（{@code /fill} 的方块上限）：写入后
     * 立即作用于 {@link #maxBlockModifications()}，/gamerule 查询同源返回该值。
     * <b>round 146</b>：写入同时经 {@code NativeBridge.mirrorMaxBlockModifications} 镜像到
     * native 并在关停时写回 level.dat（{@code minecraft:max_block_modifications}），
     * 重启后由存档值恢复（覆盖表为空时直接读 level.dat）。纯 JVM/无原生库时仍仅进程内生效。
     * 没有真实行为的规则不在此表。
     */
    private final java.util.Map<String, String> liveGameRuleOverrides =
            new java.util.concurrent.ConcurrentHashMap<>();

    /** worldtime native 绑定状态：0 = 未探测，1 = 已绑定（真实状态机），2 = 未绑定（纯 JVM）。 */
    private static volatile int worldtimeNativeState;
    /** 回退日志只打一次。 */
    private static final java.util.concurrent.atomic.AtomicBoolean worldtimeFallbackLogged =
            new java.util.concurrent.atomic.AtomicBoolean();

    /**
     * 探测宿主是否已 RegisterNatives 绑定 worldtime native（进程内恒定，只探一次）。
     *
     * <p>探测 = 真调一次 {@link com.mcchajian.rt.NativeBridge#worldtimeDayTime()}：
     * <ul>
     *   <li>正常返回 → 已绑定（state=1，之后直接走 JNI 热路径；首调用多 1 次 JNI）；</li>
     *   <li>{@link UnsatisfiedLinkError} → 纯 JVM（无宿主，例如 CommandExecutionSelfTest）
     *       → state=2 + 打印一次回退日志；</li>
     *   <li>{@link IllegalStateException} → 已绑定但调用线程/宿主状态非法 →
     *       <b>不吞</b>、不回退，原样抛给调用方（明确报错，绝不假装成功）。</li>
     * </ul>
     *
     * @return true = native 真实状态机可用
     */
    private static boolean worldtimeNative() {
        int state = worldtimeNativeState;
        if (state != 0) {
            return state == 1;
        }
        synchronized (McWorld.class) {
            state = worldtimeNativeState;
            if (state == 0) {
                try {
                    com.mcchajian.rt.NativeBridge.worldtimeDayTime(); // 能返回 = 已绑定
                    state = 1;
                } catch (UnsatisfiedLinkError unbound) {
                    state = 2;
                }
                worldtimeNativeState = state;
                if (state == 2) {
                    logWorldtimeFallback();
                }
            }
            return state == 1;
        }
    }

    /** 首次回退时打印一次明确日志（不刷屏）。 */
    private static void logWorldtimeFallback() {
        if (worldtimeFallbackLogged.compareAndSet(false, true)) {
            System.err.println("[world] worldtime native 未绑定（宿主未 RegisterNatives）："
                    + "getTime/setTime 回退到 level.dat / 命令覆盖值；"
                    + "这不是真实 tick 同步（仅纯 JVM 自检场景）");
        }
    }

    // ================================================================
    //  P1-12：群系/光照 native 绑定探测 + 纯 JVM 回退（对齐 worldtime 模式）
    //
    //  宿主运行：bind_bridge 的 RegisterNatives 已绑定 7 个 world* native 方法，
    //  探测一次成功后所有查询直连 native（真实存档数据）。
    //  纯 JVM 自检（无宿主，例如 CommandExecutionSelfTest）：探测抛
    //  UnsatisfiedLinkError → 记一次状态 + 打印一次明确日志，之后所有群系/光照
    //  调用抛**带原因的 UOE**（不是裸 UnsatisfiedLinkError，避免被误判成构建坏了）。
    //  宿主已绑定但未接线（默认无 --store-attach 运行）：native 侧抛
    //  IllegalStateException（真实运行期错误）——原样上抛，不吞、不回退。
    // ================================================================
    /** worldData native 绑定状态：0 = 未探测，1 = 已绑定，2 = 未绑定（纯 JVM）。 */
    private static volatile int worldDataNativeState;
    /** 回退日志只打一次。 */
    private static final java.util.concurrent.atomic.AtomicBoolean worldDataFallbackLogged =
            new java.util.concurrent.atomic.AtomicBoolean();

    /** 探测/缓存"群系+光照 native 是否已绑定"（只探一次；纯 JVM 返回 false）。 */
    private static boolean worldDataNative() {
        int state = worldDataNativeState;
        if (state != 0) {
            return state == 1;
        }
        synchronized (McWorld.class) {
            state = worldDataNativeState;
            if (state == 0) {
                try {
                    // 探测 = 真调一次 native（无副作用、不触发 attrs 装载）；
                    // 已绑定但宿主未接线会抛 ISE（下面原样上抛）。
                    com.mcchajian.rt.NativeBridge.worldLightCacheStats();
                    state = 1;
                } catch (UnsatisfiedLinkError unbound) {
                    state = 2;
                } catch (IllegalStateException hostedButUnwired) {
                    throw hostedButUnwired; // 已绑定：真实运行期错误，不吞
                }
                worldDataNativeState = state;
                if (state == 2) {
                    logWorldDataFallback();
                }
            }
            return state == 1;
        }
    }

    /** 纯 JVM 回退日志（只打一次，写明缺什么/怎么恢复）。 */
    private static void logWorldDataFallback() {
        if (worldDataFallbackLogged.compareAndSet(false, true)) {
            System.err.println("[world] world biomes/light native 未绑定（宿主未 RegisterNatives："
                    + "worldBiomeAt/worldBiomeKey/worldSkyLightAt/worldBlockLightAt/worldLightAt）："
                    + "getBiome/getLightLevel 在纯 JVM 下抛明确 UnsupportedOperationException；"
                    + "宿主运行请确认 bind_bridge 成功并用 --store-attach 提供数据源");
        }
    }

    /** 群系/光照 native 不可用时的统一异常（带原因，不是裸 UnsatisfiedLinkError）。 */
    private static UnsupportedOperationException worldDataUnavailable(final String what) {
        return new UnsupportedOperationException(
                "not implemented: " + what + "（native 未绑定：纯 JVM 运行没有宿主 "
                + "RegisterNatives 的 worldBiomeAt/worldBiomeKey/world*LightAt；"
                + "宿主运行请用 --store-attach 接线，数据源 = 已装载区块）");
    }
    @Override public <T extends org.bukkit.entity.Entity> T addEntity(T p0) {
        throw new UnsupportedOperationException(
                "not implemented: addEntity（缺实体生成网络下发：C++ 实体池可分配槽，但 Add Entity(0x01) 未实现（L-P0-01），spawn 出的实体客户端不可见；且无逐类型工厂/尺寸表）");
    }
    @Override public boolean addPluginChunkTicket(int x, int z, org.bukkit.plugin.Plugin plugin) {
        return tickets.add(x, z, plugin);
    }
    @Override public java.lang.Iterable<? extends net.kyori.adventure.audience.Audience> audiences() {
        // Task-121 真实实现：世界的 audience 即世界内在线玩家（McPlayer 实现 Audience）
        return getPlayers();
    }
    @Override public boolean canGenerateStructures() {
        // 真实数据源：level.dat 的 WorldGenSettings.generate_features（CraftWorld 同语义）。
        final LevelDat.Snapshot s = LevelDat.require("canGenerateStructures");
        if (!s.genSettingsKnown) {
            throw new UnsupportedOperationException(
            "not implemented: canGenerateStructures（level.dat 缺 WorldGenSettings."
            + "generate_features：无法判定是否允许结构生成）");
        }
        return s.generateFeatures;
    }
    @Override public void clearResourcePacks() {
        throw new UnsupportedOperationException(
                "not implemented: clearResourcePacks（缺资源包下发通道：Java 无 resource pack 请求/移除包发送路径）");
    }
    @Override public void clearTitle() {
        throw new UnsupportedOperationException(
                "not implemented: clearTitle（缺标题客户端发包通道：Java 无 title/subtitle/actionbar 包发送路径）");
    }
    @Override public void closeDialog() {
        throw new UnsupportedOperationException(
                "not implemented: closeDialog（缺 Dialog 客户端下发通道：Paper Dialog 包未实现）");
    }
    @Override public <T extends org.bukkit.entity.Entity> T createEntity(org.bukkit.Location p0, java.lang.Class<T> p1) {
        throw new UnsupportedOperationException(
                "not implemented: createEntity（缺实体生成网络下发：C++ 实体池可分配槽，但 Add Entity(0x01) 未实现（L-P0-01），spawn 出的实体客户端不可见；且无逐类型工厂/尺寸表）");
    }
    @Override public boolean createExplosion(org.bukkit.Location p0, float p1) {
        throw new UnsupportedOperationException(
                "not implemented: createExplosion（缺爆炸子系统：native/Java 均无爆炸规则（方块破坏、实体伤害、粒子、击退），也无 Explosion 事件承载；返回 false 会伪装「爆炸成功但什么都没发生」）");
    }
    @Override public boolean createExplosion(org.bukkit.entity.Entity p0, float p1) {
        throw new UnsupportedOperationException(
                "not implemented: createExplosion（缺爆炸子系统：native/Java 均无爆炸规则（方块破坏、实体伤害、粒子、击退），也无 Explosion 事件承载；返回 false 会伪装「爆炸成功但什么都没发生」）");
    }
    @Override public boolean createExplosion(org.bukkit.Location p0, float p1, boolean p2) {
        throw new UnsupportedOperationException(
                "not implemented: createExplosion（缺爆炸子系统：native/Java 均无爆炸规则（方块破坏、实体伤害、粒子、击退），也无 Explosion 事件承载；返回 false 会伪装「爆炸成功但什么都没发生」）");
    }
    @Override public boolean createExplosion(org.bukkit.entity.Entity p0, org.bukkit.Location p1, float p2) {
        throw new UnsupportedOperationException(
                "not implemented: createExplosion（缺爆炸子系统：native/Java 均无爆炸规则（方块破坏、实体伤害、粒子、击退），也无 Explosion 事件承载；返回 false 会伪装「爆炸成功但什么都没发生」）");
    }
    @Override public boolean createExplosion(org.bukkit.entity.Entity p0, float p1, boolean p2) {
        throw new UnsupportedOperationException(
                "not implemented: createExplosion（缺爆炸子系统：native/Java 均无爆炸规则（方块破坏、实体伤害、粒子、击退），也无 Explosion 事件承载；返回 false 会伪装「爆炸成功但什么都没发生」）");
    }
    @Override public boolean createExplosion(org.bukkit.Location p0, float p1, boolean p2, boolean p3) {
        throw new UnsupportedOperationException(
                "not implemented: createExplosion（缺爆炸子系统：native/Java 均无爆炸规则（方块破坏、实体伤害、粒子、击退），也无 Explosion 事件承载；返回 false 会伪装「爆炸成功但什么都没发生」）");
    }
    @Override public boolean createExplosion(double p0, double p1, double p2, float p3) {
        throw new UnsupportedOperationException(
                "not implemented: createExplosion（缺爆炸子系统：native/Java 均无爆炸规则（方块破坏、实体伤害、粒子、击退），也无 Explosion 事件承载；返回 false 会伪装「爆炸成功但什么都没发生」）");
    }
    @Override public boolean createExplosion(org.bukkit.entity.Entity p0, org.bukkit.Location p1, float p2, boolean p3) {
        throw new UnsupportedOperationException(
                "not implemented: createExplosion（缺爆炸子系统：native/Java 均无爆炸规则（方块破坏、实体伤害、粒子、击退），也无 Explosion 事件承载；返回 false 会伪装「爆炸成功但什么都没发生」）");
    }
    @Override public boolean createExplosion(org.bukkit.entity.Entity p0, float p1, boolean p2, boolean p3) {
        throw new UnsupportedOperationException(
                "not implemented: createExplosion（缺爆炸子系统：native/Java 均无爆炸规则（方块破坏、实体伤害、粒子、击退），也无 Explosion 事件承载；返回 false 会伪装「爆炸成功但什么都没发生」）");
    }
    @Override public boolean createExplosion(org.bukkit.Location p0, float p1, boolean p2, boolean p3, org.bukkit.entity.Entity p4) {
        throw new UnsupportedOperationException(
                "not implemented: createExplosion（缺爆炸子系统：native/Java 均无爆炸规则（方块破坏、实体伤害、粒子、击退），也无 Explosion 事件承载；返回 false 会伪装「爆炸成功但什么都没发生」）");
    }
    @Override public boolean createExplosion(double p0, double p1, double p2, float p3, boolean p4) {
        throw new UnsupportedOperationException(
                "not implemented: createExplosion（缺爆炸子系统：native/Java 均无爆炸规则（方块破坏、实体伤害、粒子、击退），也无 Explosion 事件承载；返回 false 会伪装「爆炸成功但什么都没发生」）");
    }
    @Override public boolean createExplosion(org.bukkit.entity.Entity p0, org.bukkit.Location p1, float p2, boolean p3, boolean p4) {
        throw new UnsupportedOperationException(
                "not implemented: createExplosion（缺爆炸子系统：native/Java 均无爆炸规则（方块破坏、实体伤害、粒子、击退），也无 Explosion 事件承载；返回 false 会伪装「爆炸成功但什么都没发生」）");
    }
    @Override public boolean createExplosion(double p0, double p1, double p2, float p3, boolean p4, boolean p5) {
        throw new UnsupportedOperationException(
                "not implemented: createExplosion（缺爆炸子系统：native/Java 均无爆炸规则（方块破坏、实体伤害、粒子、击退），也无 Explosion 事件承载；返回 false 会伪装「爆炸成功但什么都没发生」）");
    }
    @Override public boolean createExplosion(org.bukkit.entity.Entity p0, org.bukkit.Location p1, float p2, boolean p3, boolean p4, boolean p5) {
        throw new UnsupportedOperationException(
                "not implemented: createExplosion（缺爆炸子系统：native/Java 均无爆炸规则（方块破坏、实体伤害、粒子、击退），也无 Explosion 事件承载；返回 false 会伪装「爆炸成功但什么都没发生」）");
    }
    @Override public boolean createExplosion(double p0, double p1, double p2, float p3, boolean p4, boolean p5, org.bukkit.entity.Entity p6) {
        throw new UnsupportedOperationException(
                "not implemented: createExplosion（缺爆炸子系统：native/Java 均无爆炸规则（方块破坏、实体伤害、粒子、击退），也无 Explosion 事件承载；返回 false 会伪装「爆炸成功但什么都没发生」）");
    }
    @Override public void deleteMessage(net.kyori.adventure.chat.SignedMessage.Signature p0) {
        throw new UnsupportedOperationException(
                "not implemented: deleteMessage（缺聊天签名/删除消息发包通道：无 SignedMessage 承载与客户端下发）");
    }
    @Override public void deleteMessage(net.kyori.adventure.chat.SignedMessage p0) {
        throw new UnsupportedOperationException(
                "not implemented: deleteMessage（缺聊天签名/删除消息发包通道：无 SignedMessage 承载与客户端下发）");
    }
    /**
     * 在指定位置生成一个掉落物实体（P1-10：C++ ITEMDROP 侧车，真实体而不是"直接进背包"）。
     *
     * <p>写路径 **0 JNI**：Java 直接认领 C++ 侧车槽并写字段（见
     * {@link com.mcchajian.rt.entity.McItem#spawn}）；之后重力/落地/合并/超时由 C++
     * {@code mc_itemdrop_tick} 推进，拾取由 {@code mc_itemdrop_pickup} 判定。
     *
     * @param location 生成位置（{@code null} 抛异常——没有位置就没有实体）
     * @param item     物品栈（空栈抛异常，不生成"空掉落物"）
     * @return 真实 {@link org.bukkit.entity.Item} 句柄（{@code getEntityId()} 与 C++ wire id 一致）
     */
    @Override public org.bukkit.entity.Item dropItem(org.bukkit.Location location, org.bukkit.inventory.ItemStack item) {
        return com.mcchajian.rt.entity.McItem.spawn(item, location, this);
    }
    /**
     * 同 {@link #dropItem(org.bukkit.Location, org.bukkit.inventory.ItemStack)}，
     * 生成后把句柄交给 {@code consumer}（Bukkit 语义）。
     */
    @Override public org.bukkit.entity.Item dropItem(org.bukkit.Location location, org.bukkit.inventory.ItemStack item, java.util.function.Consumer<? super org.bukkit.entity.Item> consumer) {
        final org.bukkit.entity.Item dropped = com.mcchajian.rt.entity.McItem.spawn(item, location, this);
        if (consumer != null) {
            consumer.accept(dropped);
        }
        return dropped;
    }
    /**
     * 自然掉落：在 {@code location} 附近做确定性散布（与 vanilla 的随机偏移同量级）。
     *
     * <p>确定性：偏移量由实体 wire id 派生（同一场景两次运行结果一致，便于门禁比对），
     * 不使用全局随机源。
     */
    @Override public org.bukkit.entity.Item dropItemNaturally(org.bukkit.Location location, org.bukkit.inventory.ItemStack item) {
        return com.mcchajian.rt.entity.McItem.spawn(item, spreadLocation(location), this);
    }
    /** @see #dropItemNaturally(org.bukkit.Location, org.bukkit.inventory.ItemStack) */
    @Override public org.bukkit.entity.Item dropItemNaturally(org.bukkit.Location location, org.bukkit.inventory.ItemStack item, java.util.function.Consumer<? super org.bukkit.entity.Item> consumer) {
        final org.bukkit.entity.Item dropped =
                com.mcchajian.rt.entity.McItem.spawn(item, spreadLocation(location), this);
        if (consumer != null) {
            consumer.accept(dropped);
        }
        return dropped;
    }
    /** Resolve the effective sender before publishing the item. */
    public static org.bukkit.entity.Item dropForSender(org.bukkit.World world, org.bukkit.Location location,
            org.bukkit.inventory.ItemStack stack, org.bukkit.command.CommandSender sender) {
        final int dim = sender instanceof org.bukkit.entity.Player player
                ? com.mcchajian.rt.NativeBridge.playerDimension(player.getEntityId()) : 0;
        return dropForDimension(world, location, stack, dim);
    }

    /** A command cursor can target another dimension while its player remains in place. */
    public static org.bukkit.entity.Item dropForDimension(org.bukkit.World world, org.bukkit.Location location,
            org.bukkit.inventory.ItemStack stack, int dimension) {
        if (dimension == 0 && !(world instanceof McWorld)) return world.dropItemNaturally(location, stack);
        if (dimension < 0 || dimension > 2 || !(world instanceof McWorld runtime)) {
            throw new IllegalArgumentException("No item drop store for the command dimension");
        }
        return com.mcchajian.rt.entity.McItem.spawnInDimension(
                stack, spreadLocation(location), runtime, 10, dimension);
    }

    /** Publish overflow directly with its pickup target, before any player can collect it. */
    public static org.bukkit.entity.Item dropForPlayer(org.bukkit.World world, org.bukkit.Location location,
            org.bukkit.inventory.ItemStack stack, org.bukkit.entity.Player owner) {
        if (!(world instanceof McWorld runtime) || owner == null || owner.getUniqueId() == null) {
            throw new IllegalArgumentException("A live world and player are required for an owned drop");
        }
        final int dimension = com.mcchajian.rt.NativeBridge.playerDimension(owner.getEntityId());
        if (dimension < 0 || dimension > 2) {
            throw new IllegalStateException("Player is not in a live dimension");
        }
        return com.mcchajian.rt.entity.McItem.spawnInDimension(stack, spreadLocation(location),
                runtime, 10, dimension, owner.getUniqueId());
    }

    /** 自然掉落的确定性散布（±0.15 格，水平面；y 不变——tas 与 vanilla 同量级）。 */
    private static org.bukkit.Location spreadLocation(final org.bukkit.Location location) {
        if (location == null) {
            return null;
        }
        final int seed = location.hashCode() * 31 + System.identityHashCode(location.getWorld());
        final double dx = (((seed >>> 8) & 0xFF) / 255.0d - 0.5d) * 0.3d;
        final double dz = (((seed >>> 16) & 0xFF) / 255.0d - 0.5d) * 0.3d;
        return new org.bukkit.Location(location.getWorld(), location.getX() + dx,
                location.getY(), location.getZ() + dz);
    }
    @Override public org.bukkit.Location findLightningRod(org.bukkit.Location p0) {
        throw new UnsupportedOperationException(
                "not implemented: findLightningRod（缺避雷针检索子系统：需要 128 格半径的方块扫描与避雷针状态判定，native 无该查询）");
    }
    @Override public org.bukkit.Location findLightningTarget(org.bukkit.Location p0) {
        throw new UnsupportedOperationException(
                "not implemented: findLightningTarget（缺雷击落点计算：需要 MOTION_BLOCKING 高度图与逐状态碰撞形状（native 只解析 WORLD_SURFACE 高度图））");
    }
    @Override public void forEachAudience(java.util.function.Consumer<? super net.kyori.adventure.audience.Audience> p0) {
        // Task-121 真实实现：对世界内每个在线玩家（Audience）回调，不再静默丢弃
        for (final org.bukkit.entity.Player player : getPlayers()) {
            p0.accept(player);
        }
    }
    @Override public boolean generateTree(org.bukkit.Location p0, org.bukkit.TreeType p1) {
        throw new UnsupportedOperationException(
                "not implemented: generateTree（缺树木生成子系统：native 无 TreeType→结构模板数据/生成器；返回 false 会伪装「已生成」）");
    }
    @Override public boolean generateTree(org.bukkit.Location p0, java.util.Random p1, org.bukkit.TreeType p2) {
        throw new UnsupportedOperationException(
                "not implemented: generateTree（缺树木生成子系统：native 无 TreeType→结构模板数据/生成器；返回 false 会伪装「已生成」）");
    }
    @Override public boolean generateTree(org.bukkit.Location p0, org.bukkit.TreeType p1, org.bukkit.BlockChangeDelegate p2) {
        throw new UnsupportedOperationException(
                "not implemented: generateTree（缺树木生成子系统：native 无 TreeType→结构模板数据/生成器；返回 false 会伪装「已生成」）");
    }
    @Override public boolean generateTree(org.bukkit.Location p0, java.util.Random p1, org.bukkit.TreeType p2, java.util.function.Consumer<? super org.bukkit.block.BlockState> p3) {
        throw new UnsupportedOperationException(
                "not implemented: generateTree（缺树木生成子系统：native 无 TreeType→结构模板数据/生成器；返回 false 会伪装「已生成」）");
    }
    @Override public boolean generateTree(org.bukkit.Location p0, java.util.Random p1, org.bukkit.TreeType p2, java.util.function.Predicate<? super org.bukkit.block.BlockState> p3) {
        throw new UnsupportedOperationException(
                "not implemented: generateTree（缺树木生成子系统：native 无 TreeType→结构模板数据/生成器；返回 false 会伪装「已生成」）");
    }
    @Override public boolean getAllowAnimals() {
        throw new UnsupportedOperationException("not implemented: getAllowAnimals（缺服务器配置源：全仓无 server.properties 解析）");
    }
    @Override public boolean getAllowMonsters() {
        throw new UnsupportedOperationException("not implemented: getAllowMonsters（缺服务器配置源：全仓无 server.properties 解析）");
    }
    @Override public int getAmbientSpawnLimit() {
        throw new UnsupportedOperationException("not implemented: getAmbientSpawnLimit（缺刷怪配置源：server.properties 未解析，native 无刷怪限流子系统）");
    }
    @Override public int getAnimalSpawnLimit() {
        throw new UnsupportedOperationException("not implemented: getAnimalSpawnLimit（缺刷怪配置源：server.properties 未解析，native 无刷怪限流子系统）");
    }

    // ================================================================
    //  P1-12：真实生物群系 / 光照（native 存档数据 → Bukkit API）
    //
    //  数据流（全部 native 真实数据，不是 Java 编造）：
    //    world.getBiome(x,y,z)
    //      → NativeBridge.worldBiomeAt（JNI，(III)I）
    //      → bridge/attrs.cpp mc_attrs_biome()（mc_attrs_load 解析的
    //        sections[].biomes 4×4×4 单元；first-seen 数值 id）
    //      → 第一次见到该 id 时 worldBiomeKey(id) 取 minecraft key（1 JNI/id）
    //      → McBiome 注册表 → 唯一 Biome 实例（与 Biome.PLAINS 是同一对象）
    //    block.getLightLevel()
    //      → NativeBridge.worldLightAt（JNI，1 次拿 sky/block/skyDarken）
    //      → world/light.cpp mc_light_compute BFS（与 chunk_packet 发给客户端的
    //        光照同一引擎；存档 26+26 段完整时直接用存档）
    //
    //  线程约束：上述 JNI 只允许 tick 线程（与 worldtime 同款；native 侧对非
    //  tick 线程抛 IllegalStateException，不产生数据竞争、不返回假值）。
    // ================================================================

    /** 群系数值 id -> Biome 实例缓存（native id 从 1 连续分配；懒增长）。 */
    private static volatile org.bukkit.block.Biome[] biomeByIdCache = new org.bukkit.block.Biome[16];

    private volatile GeneratorBiomes generatorBiomes;
    private volatile BiomeZoom biomeZoom;

    private GeneratorBiomes generatorBiomes() {
        GeneratorBiomes provider = generatorBiomes;
        if (provider == null) {
            if (!worldDataNative()) throw worldDataUnavailable("vanillaBiomeProvider()");
            generatorBiomes = provider = new GeneratorBiomes(this);
        }
        return provider;
    }

    /**
     * native 群系数值 id → {@link org.bukkit.block.Biome}（每个 id 只查一次 key，之后
     * 是一次数组读）。
     *
     * @throws UnsupportedOperationException id 未知（native 装载表里没有该 id 的 key）
     */
    private static org.bukkit.block.Biome biomeOfNativeId(final int id) {
        org.bukkit.block.Biome[] cache = biomeByIdCache;
        if (id >= 0 && id < cache.length) {
            final org.bukkit.block.Biome hit = cache[id];
            if (hit != null) {
                return hit;
            }
        }
        synchronized (McWorld.class) {
            cache = biomeByIdCache;
            if (id >= cache.length) {
                cache = java.util.Arrays.copyOf(cache, id + 16);
                biomeByIdCache = cache;
            }
            org.bukkit.block.Biome found = cache[id];
            if (found == null) {
                final String key = com.mcchajian.rt.NativeBridge.worldBiomeKey(id);
                if (key == null || key.isEmpty()) {
                    throw new UnsupportedOperationException(
                            "not implemented: getBiome（native 群系 id=" + id
                            + " 无 key：attrs 装载表里没有该 id，不编造群系）");
                }
                found = McBiome.byKey(key);
                cache[id] = found;
            }
            return found;
        }
    }

    /** Loaded chunks include edits. A cold read samples the generator without loading terrain. */
    private org.bukkit.block.Biome requireBiomeAt(int x, int y, int z) {
        if (!worldDataNative()) throw worldDataUnavailable("getBiome(" + x + "," + y + "," + z + ")");
        final int height = Math.clamp(y, getMinHeight(), getMaxHeight() - 1);
        if (dimension == 0) {
            final int id = NativeBridge.worldBiomeAt(x, height, z);
            if (id > 0) return biomeOfNativeId(id);
        } else {
            final int wire = NativeBridge.worldBiomeWireAt(dimension, x, height, z);
            if (wire >= 0) return McBiome.byKey(NativeBridge.worldBiomeWireKey(wire));
        }
        if (!isChunkLoaded(x >> 4, z >> 4)) return generatorBiomes().getBiome(this, x, height, z);
        throw new UnsupportedOperationException("No biome data in " + getName() + " at " + x + "," + y + "," + z);
    }

    /** 光照错误码 → 明确异常（绝不把错误码当 0 返回）。 */
    private static UnsupportedOperationException lightError(final String what, final int x,
            final int y, final int z, final int code) {
        final String reason;
        if (code == -1) {
            reason = "y 越界（世界高度 -64..319）";
        } else if (code == -2) {
            reason = "该区块未装载 / 无光照数据（native 不返回假 0/15）";
        } else {
            reason = "native 内部失败（code=" + code + "）";
        }
        return new UnsupportedOperationException(
                "not implemented: " + what + "(" + x + "," + y + "," + z + ")："
                + reason + "；光照数据源 = store 已装载区块的 BFS/存档光照");
    }

    /**
     * {@link org.bukkit.RegionAccessor#getBiome(org.bukkit.Location)} 真实实现。
     * <p>P1-12：native 群系数据（{@link #requireBiomeAt}）。
     */
    @Override public org.bukkit.block.Biome getBiome(final org.bukkit.Location p0) {
        if (p0 == null) {
            throw new IllegalArgumentException("location cannot be null");
        }
        return requireBiomeAt(p0.getBlockX(), p0.getBlockY(), p0.getBlockZ());
    }

    /**
     * 2 参版本（deprecated）：与 CraftWorld 一致按 {@code (x, 0, z)} 取；y=0 在世界
     * 高度 -64..319 内，返回的是该列 y=0 处真实群系。
     */
    @Override public org.bukkit.block.Biome getBiome(final int p0, final int p1) {
        return requireBiomeAt(p0, 0, p1);
    }

    /** 3 参版本：真实群系（存档 sections[].biomes 的 4×4×4 单元）。 */
    @Override public org.bukkit.block.Biome getBiome(final int p0, final int p1, final int p2) {
        return requireBiomeAt(p0, p1, p2);
    }

    @Override public org.bukkit.block.Biome getComputedBiome(int x, int y, int z) {
        BiomeZoom zoom = biomeZoom;
        if (zoom == null) biomeZoom = zoom = new BiomeZoom(getSeed());
        return zoom.at(this, x, y, z);
    }

    @Override public org.bukkit.generator.BiomeProvider getBiomeProvider() {
        return generatorBiomes();
    }

    @Override public org.bukkit.generator.BiomeProvider vanillaBiomeProvider() {
        return generatorBiomes();
    }

    // ---- 光照：运行期真实读取 API（Bukkit World 接口没有这三个方法） ----

    /**
     * 天空光原始值（0..15；Bukkit {@code Block#getLightFromSky} 语义）。
     *
     * @throws UnsupportedOperationException 该区块未装载 / y 越界（不返回假 0）
     */
    public int getSkyLightAt(final int x, final int y, final int z) {
        if (!worldDataNative()) {
            throw worldDataUnavailable("getSkyLightAt(" + x + "," + y + "," + z + ")");
        }
        if (dimension != 0) {
            final int value = NativeBridge.worldLightInDimension(dimension, x, y, z);
            if (value < 0) throw lightError("getSkyLightAt", x, y, z, value);
            return value & 15;
        }
        final int v = NativeBridge.worldSkyLightAt(x, y, z);
        if (v < 0) {
            throw lightError("getSkyLightAt", x, y, z, v);
        }
        return v;
    }

    /** 方块光原始值（0..15；Bukkit {@code Block#getLightFromBlocks} 语义）。 */
    public int getBlockLightAt(final int x, final int y, final int z) {
        if (!worldDataNative()) {
            throw worldDataUnavailable("getBlockLightAt(" + x + "," + y + "," + z + ")");
        }
        if (dimension != 0) {
            final int value = NativeBridge.worldLightInDimension(dimension, x, y, z);
            if (value < 0) throw lightError("getBlockLightAt", x, y, z, value);
            return (value >> 4) & 15;
        }
        final int v = NativeBridge.worldBlockLightAt(x, y, z);
        if (v < 0) {
            throw lightError("getBlockLightAt", x, y, z, v);
        }
        return v;
    }

    /**
     * 本地原始亮度（Bukkit {@code Block#getLightLevel} 语义：
     * {@code max(sky - skyDarken, block)}；skyDarken 由 native 按当前时间/天气算）。
     */
    public int getLightLevelAt(final int x, final int y, final int z) {
        if (!worldDataNative()) {
            throw worldDataUnavailable("getLightLevelAt(" + x + "," + y + "," + z + ")");
        }
        final int packed = dimension == 0 ? NativeBridge.worldLightAt(x, y, z)
                : NativeBridge.worldLightInDimension(dimension, x, y, z);
        if (packed < 0) {
            throw lightError("getLightLevelAt", x, y, z, packed);
        }
        final int sky = packed & 0x0F;
        final int block = (packed >> 4) & 0x0F;
        final int skyDarken = (packed >> 8) & 0x0F;
        return Math.max(sky - skyDarken, block);
    }

    // ================================================================
    //  P1-12：--world-probe 自检（由宿主 native/src/host/main.cpp 在 tick 线程
    //  上调用一次；输出全部为真实读数，不做任何伪造/截断）
    //
    //  输出行（供验收贴证据）：
    //    [worlddata] biome ...      真实群系（数值 id + minecraft key + 常量名）
    //    [worlddata] light ...      真实光照（sky/block/level，贴世界坐标）
    //    [worlddata] bfs ...        缓存 vs mc_light_compute 逐 nibble 一致性
    //    [worlddata] thread ...     非 tick 线程调用 -> IllegalStateException
    //    [worlddata] perf ...       ns/op（含 1 次 JNI 地板价，用于算差距）
    //    [worlddata] WORLD-API-PROBE-OK / FAIL
    // ================================================================

    /** 有失败的检查数（自检结束据此决定 OK/FAIL）。 */
    private static int worldProbeFailures;

    private static void worldProbeCheck(final boolean ok, final String what) {
        if (!ok) {
            ++worldProbeFailures;
            System.out.println("[worlddata] CHECK-FAIL " + what);
        }
    }

    /**
     * P1-12 世界群系 / 光照 API 自检（只在 tick 线程调用；由 --world-probe 触发）。
     */
    public static void worldApiSelfTest() {
        worldProbeFailures = 0;
        final McWorld world = BukkitBridge.world();
        System.out.println("[worlddata] world=" + (world == null ? "null" : world.getName())
                + " biome-registry=" + McBiome.count()
                + " store-view=" + com.mcchajian.rt.store.StoreView.isAttached());

        // ---------------- 1) 真实群系（数值 id + key + 常量名） ----------------
        final int[][] biomeSamples = {
            {0, 64, 0},   // P1-12 验收坐标
            {0, 0, 0},    // attrs 采样坐标
            {5, -59, 5},  // P8b seed 坐标
            {15, -60, 15}, {16, 64, 16}, {63, 63, 63},
        };
        int biomeOk = 0;
        for (final int[] c : biomeSamples) {
            final int x = c[0];
            final int y = c[1];
            final int z = c[2];
            final int id = com.mcchajian.rt.NativeBridge.worldBiomeAt(x, y, z);
            if (id <= 0) {
                System.out.println("[worlddata] biome (" + x + "," + y + "," + z
                        + ") native-id=0 (无该列群系数据)");
                continue;
            }
            final org.bukkit.block.Biome biome = world.getBiome(x, y, z);
            final String key = biome.getKey().asString();
            final org.bukkit.block.Biome viaApi = com.mcchajian.rt.NativeBridge
                    .worldBiomeKey(id) != null ? McBiome.getBiome(
                            com.mcchajian.rt.NativeBridge.worldBiomeKey(id)) : null;
            System.out.println("[worlddata] biome (" + x + "," + y + "," + z + ") native-id="
                    + id + " key=" + key + " name=" + biome.name()
                    + " translation=" + biome.translationKey()
                    + " registry-identical=" + (biome == viaApi));
            worldProbeCheck(biome == viaApi, "biome registry identity at (" + x + "," + y + "," + z + ")");
            ++biomeOk;
        }
        System.out.println("[worlddata] biome-samples-with-data=" + biomeOk + "/" + biomeSamples.length);

        // ---------------- 2) 真实光照（露天 / 地下，贴坐标） ----------------
        final int[][] lightSamples = {
            {0, 63, 0},    // P1-12 验收：露天（sky=15）
            {0, -64, 0},   // 世界底部（石头内，sky/block=0）
            {0, -60, 0},   // 地下
            {5, -59, 5},
            {15, -60, 15}, {63, 63, 63},
        };
        for (final int[] c : lightSamples) {
            final int x = c[0];
            final int y = c[1];
            final int z = c[2];
            final int sky = world.getSkyLightAt(x, y, z);
            final int block = world.getBlockLightAt(x, y, z);
            final int level = world.getLightLevelAt(x, y, z);
            final org.bukkit.block.Block b = world.getBlockAt(x, y, z);
            System.out.println("[worlddata] light (" + x + "," + y + "," + z + ") sky=" + sky
                    + " block=" + block + " level=" + level
                    + " block.getLightLevel=" + (b.getLightLevel() & 0xFF)
                    + " block.getLightFromSky=" + (b.getLightFromSky() & 0xFF)
                    + " block.getLightFromBlocks=" + (b.getLightFromBlocks() & 0xFF));
            worldProbeCheck((b.getLightLevel() & 0xFF) == level, "Block.getLightLevel == world.getLightLevelAt at " + x + "," + y + "," + z);
            worldProbeCheck((b.getLightFromSky() & 0xFF) == sky, "Block.getLightFromSky at " + x + "," + y + "," + z);
            worldProbeCheck((b.getLightFromBlocks() & 0xFF) == block, "Block.getLightFromBlocks at " + x + "," + y + "," + z);
        }

        // 露天 = 15、地下 = 0（P1-12 验收判据；坐标固定、值真实，不是常量）
        final int openLevel = world.getLightLevelAt(0, 63, 0);
        final int underLevel = world.getLightLevelAt(0, -60, 0);
        System.out.println("[worlddata] acceptance open(0,63,0)=" + openLevel
                + " underground(0,-60,0)=" + underLevel);
        worldProbeCheck(openLevel == 15, "露天 (0,63,0) getLightLevel == 15");
        worldProbeCheck(underLevel == 0, "地下 (0,-60,0) getLightLevel == 0");

        // 无数据语义（不伪造）：未装载区块 / y 越界 -> 明确 UOE
        boolean uoeBiome = false;
        boolean uoeLight = false;
        boolean uoeY = false;
        try {
            world.getBiome(1000, 64, 1000); // 区块 (62,62) 未装载
        } catch (UnsupportedOperationException expected) {
            uoeBiome = true;
        }
        try {
            world.getLightLevelAt(1000, 64, 1000); // 未装载区块
        } catch (UnsupportedOperationException expected) {
            uoeLight = true;
        }
        try {
            world.getLightLevelAt(0, 400, 0); // y 越界（世界高度 -64..319）
        } catch (UnsupportedOperationException expected) {
            uoeY = true;
        }
        System.out.println("[worlddata] unavailable biome(unloaded-chunk)->UOE=" + uoeBiome
                + " light(unloaded-chunk)->UOE=" + uoeLight + " light(y-oob)->UOE=" + uoeY);
        worldProbeCheck(uoeBiome, "未装载区块 getBiome 抛 UOE（不返回假群系）");
        worldProbeCheck(uoeLight, "未装载区块 getLightLevel 抛 UOE（不返回假 0/15）");
        worldProbeCheck(uoeY, "y 越界 getLightLevel 抛 UOE");

        // ---------------- 3) 与 light-engine BFS 逐 nibble 一致 ----------------
        final long verify = com.mcchajian.rt.NativeBridge.worldLightVerify();
        final long verifyChunks = verify >>> 32;
        final long verifyMismatch = verify & 0xFFFFFFFFL;
        System.out.println("[worlddata] bfs-consistency chunks=" + verifyChunks
                + " mismatched-cells=" + verifyMismatch);
        worldProbeCheck(verify >= 0 && verifyChunks > 0 && verifyMismatch == 0,
                "cache == mc_light_compute(BFS) 逐 nibble");

        // ---------------- 4) 线程约束（非 tick 线程必须抛 IllegalStateException） ----------------
        final java.util.concurrent.atomic.AtomicReference<Throwable> asyncError =
                new java.util.concurrent.atomic.AtomicReference<>();
        final Thread async = new Thread(() -> {
            try {
                com.mcchajian.rt.NativeBridge.worldLightAt(0, 63, 0);
                asyncError.set(new IllegalStateException("没有抛异常（违反线程约束）"));
            } catch (IllegalStateException expected) {
                asyncError.set(expected);
            } catch (Throwable other) {
                asyncError.set(other);
            }
        }, "worlddata-non-tick");
        async.start();
        try {
            async.join();
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
        }
        final Throwable te = asyncError.get();
        final boolean threadOk = te instanceof IllegalStateException
                && te.getMessage() != null && te.getMessage().contains("tick 线程");
        System.out.println("[worlddata] thread non-tick-thread -> "
                + (te == null ? "null" : te.getClass().getSimpleName())
                + " ok=" + threadOk + " msg=" + (te == null ? "null" : te.getMessage()));
        worldProbeCheck(threadOk, "非 tick 线程抛 IllegalStateException");

        // ---------------- 5) 性能（ns/op；真实热路径，非空转） ----------------
        // 本机可能与其它 agent 的构建/门禁并发：每个指标测 3 轮取**最小值**
        // （共享负载下微基准的标准做法；单轮最大值会被调度抖动污染）。
        // 每次迭代经一次 functional-interface 调用（≈1~2 ns，已计入 ns/op）。
        // (a) getLightLevel：64 个跨区块坐标（缓存命中态；先预热让每区块完成 BFS）
        final int[] lx = new int[64];
        final int[] ly = new int[64];
        final int[] lz = new int[64];
        for (int k = 0; k < 64; ++k) {
            lx[k] = (k & 3) * 16 + ((k * 7) & 15);
            lz[k] = ((k >> 2) & 3) * 16 + ((k * 11) & 15);
            ly[k] = 63;
            world.getLightLevelAt(lx[k], ly[k], lz[k]); // 预热（含逐区块 BFS）
        }
        final org.bukkit.block.Block[] blocks = new org.bukkit.block.Block[64];
        for (int k = 0; k < 64; ++k) {
            blocks[k] = world.getBlockAt(lx[k], ly[k], lz[k]);
        }
        final int lightOps = 4_000_000;
        final double jniNanos = benchMin(3, 2_000_000,
                i -> com.mcchajian.rt.NativeBridge.abiVersion());
        final double lightNanos = benchMin(3, lightOps, i -> blocks[i & 63].getLightLevel());
        final double skyNanos = benchMin(3, lightOps,
                i -> world.getSkyLightAt(lx[i & 63], ly[i & 63], lz[i & 63]));
        final double blockNanos = benchMin(3, lightOps,
                i -> world.getBlockLightAt(lx[i & 63], ly[i & 63], lz[i & 63]));
        final double rawLightNanos = benchMin(3, 2_000_000,
                i -> com.mcchajian.rt.NativeBridge.worldLightAt(lx[i & 63], ly[i & 63],
                        lz[i & 63]));

        // (b) getBiome：64 个跨区块坐标（id→Biome 已缓存；只对**有真实群系数据**的
        //     坐标计时，无数据的坐标会明确 UOE，不计入性能样本）
        final int[] biomeX = new int[64];
        final int[] biomeZ = new int[64];
        int biomeN = 0;
        for (int k = 0; k < 64; ++k) {
            final int x = (k & 3) * 16 + ((k * 5) & 15);
            final int z = ((k >> 2) & 3) * 16 + ((k * 3) & 15);
            try {
                world.getBiome(x, 0, z);
            } catch (RuntimeException noData) {
                continue; // 该列无群系数据：不纳入样本
            }
            biomeX[biomeN] = x;
            biomeZ[biomeN] = z;
            ++biomeN;
        }
        final int biomeOps = 1_000_000;
        final int biomeCount = biomeN; // lambda 捕获要求 effectively final
        double biomeNanos = Double.NaN;
        double rawBiomeNanos = Double.NaN;
        if (biomeCount > 0) {
            // 样本数一般恰为 2 的幂（64）；非 2 的幂时退化为 %（会略增误差，备注在此）。
            final boolean pow2 = (biomeCount & (biomeCount - 1)) == 0;
            final int biomeMask = biomeCount - 1;
            biomeNanos = benchMin(3, biomeOps, i -> {
                final int k = pow2 ? (i & biomeMask) : (i % biomeCount);
                return world.getBiome(biomeX[k], 0, biomeZ[k]).ordinal();
            });
            rawBiomeNanos = benchMin(3, 2_000_000, i -> {
                final int k = pow2 ? (i & biomeMask) : (i % biomeCount);
                return com.mcchajian.rt.NativeBridge.worldBiomeAt(biomeX[k], 0, biomeZ[k]);
            });
        }

        final long stats = com.mcchajian.rt.NativeBridge.worldLightCacheStats();
        System.out.println("[worlddata] cache hits=" + (stats & 0xFFFF)
                + " misses=" + ((stats >> 16) & 0xFFFF)
                + " computes=" + ((stats >> 32) & 0xFFFF)
                + " from-save=" + ((stats >> 48) & 0xFFFF));
        System.out.println("[worlddata] perf jni-floor ns_per_op=" + fmt(jniNanos)
                + " (best-of-3)");
        System.out.println("[worlddata] perf raw-jni getLightAt ns_per_op=" + fmt(rawLightNanos)
                + " getBiomeAt ns_per_op="
                + (biomeN > 0 ? fmt(rawBiomeNanos) : "n/a"));
        System.out.println("[worlddata] perf getLightLevel ns_per_op=" + fmt(lightNanos)
                + " ops=" + lightOps + " (best-of-3)");
        System.out.println("[worlddata] perf getLightFromSky ns_per_op=" + fmt(skyNanos)
                + " ops=" + lightOps);
        System.out.println("[worlddata] perf getLightFromBlocks ns_per_op=" + fmt(blockNanos)
                + " ops=" + lightOps);
        System.out.println("[worlddata] perf getBiome ns_per_op="
                + (biomeN > 0 ? fmt(biomeNanos) : "n/a") + " ops=" + biomeOps
                + " samples-with-data=" + biomeN + " (best-of-3)");
        worldProbeCheck(biomeN > 0, "至少一个坐标有真实群系数据（getBiome 可返回真实值）");
        if (biomeN > 0) {
            worldProbeCheck(biomeNanos <= 100.0, "getBiome ns/op <= 100");
        }
        // 理论下限：1 次 JNI（实测地板价）+ 槽位比较 + 段指针 + nibble 解包（约 8 ns）
        final double bound = jniNanos + 8.0;
        System.out.println("[worlddata] perf lower-bound ≈ 1 JNI(" + fmt(jniNanos)
                + ") + 8.0 = " + fmt(bound) + " ns; getLightLevel gap="
                + fmt(lightNanos - bound) + " ns (+" + fmt(100.0 * (lightNanos - bound) / bound) + "%)"
                + "; getBiome gap=" + (biomeN > 0
                        ? fmt(biomeNanos - bound) + " ns (+"
                                + fmt(100.0 * (biomeNanos - bound) / bound) + "%)"
                        : "n/a"));
        worldProbeCheck(lightNanos <= 100.0, "getLightLevel ns/op <= 100");
        System.out.println("[worlddata] perf-sink=" + worldProbeChecksum);

        // ---------------- 5b) P0 持久化自检（env 门控；默认不执行/不输出） --------
        // MCCHAJIAN_WORDPROBE_SAVE=1：Bukkit 直写一格 -> World.save() -> 底层
        // worldsave 事务写回（只写脏区块）。用于证明 McWorld.save() 是**真实落盘**
        // 而不是静默成功。默认关闭 → 门禁/默认输出逐字不变。
        if (System.getenv("MCCHAJIAN_WORDPROBE_SAVE") != null) {
            final org.bukkit.block.Block probeBlock = world.getBlockAt(0, 63, 0);
            final org.bukkit.Material beforeType = probeBlock.getType();
            probeBlock.setType(org.bukkit.Material.STONE);
            final int saveRc = com.mcchajian.rt.NativeBridge.worldSave();
            System.out.println("[worlddata] save selftest: block(0,63,0) " + beforeType
                    + " -> STONE, save_rc=" + saveRc + " readback="
                    + world.getBlockAt(0, 63, 0).getType());
            worldProbeCheck(saveRc >= 0, "World.save() 真实落盘（rc>=0；负值 = MC_WS_ERR_*）");
        }

        // ---------------- 6) 汇总 ----------------
        if (worldProbeFailures == 0) {
            System.out.println("[worlddata] WORLD-API-PROBE-OK");
        } else {
            System.out.println("[worlddata] WORLD-API-PROBE-FAIL failures=" + worldProbeFailures);
            throw new IllegalStateException("world-api probe failed: " + worldProbeFailures);
        }
    }

    /** 微基准累加校验和（防止 JIT 把"只累加不输出"的循环优化掉；末行打印）。 */
    private static long worldProbeChecksum;

    /** 单次基准迭代（可抛 RuntimeException: 无数据 UOE 由调用方保证不会发生）。 */
    private interface BenchOp {
        long run(int i);
    }

    /**
     * 微基准：跑 {@code rounds} 轮、每轮 {@code ops} 次，返回**最小** ns/op。
     *
     * <p>共享机器（多 agent 并发跑门禁）上单轮最大值会被调度抖动污染，最小值是
     * 微基准的标准统计量（HotSpot 微基准常用 best-of-N）。每轮结果累加进
     * {@link #worldProbeChecksum} 防止 JIT 消除。
     */
    private static double benchMin(final int rounds, final int ops, final BenchOp op) {
        double best = Double.POSITIVE_INFINITY;
        long checksum = 0L;
        for (int r = 0; r < rounds; ++r) {
            final long t0 = System.nanoTime();
            long acc = 0L;
            for (int i = 0; i < ops; ++i) {
                acc += op.run(i);
            }
            final double ns = (System.nanoTime() - t0) / (double) ops;
            checksum += acc;
            if (ns < best) {
                best = ns;
            }
        }
        worldProbeChecksum += checksum;
        return best;
    }

    /** ns/op 格式化（3 位小数，稳定输出便于门禁比对）。 */
    private static String fmt(final double v) {
        return String.format(java.util.Locale.ROOT, "%.3f", v);
    }


    @Override public org.bukkit.block.Block getBlockAt(org.bukkit.Location p0) {
        // implemented: Location → 方块坐标；返回带本世界句柄的 McBlock（getWorld() 不再 null）
        return p0 == null ? null : new com.mcchajian.rt.bukkit.McBlock(this,
                p0.getBlockX(), p0.getBlockY(), p0.getBlockZ());
    }
    @Override public org.bukkit.block.Block getBlockAt(int p0, int p1, int p2) {
        // implemented: 世界直读句柄（读 type 走 StoreView/WorldView 0-JNI；坐标即入参）
        return new com.mcchajian.rt.bukkit.McBlock(this, p0, p1, p2);
    }
    @Override public org.bukkit.block.Block getBlockAtKey(long key) {
        return getBlockAt(org.bukkit.block.Block.getBlockKeyX(key), org.bukkit.block.Block.getBlockKeyY(key),
                org.bukkit.block.Block.getBlockKeyZ(key));
    }
    @Override public org.bukkit.block.data.BlockData getBlockData(org.bukkit.Location p0) {
        // implemented: 位置 → 坐标 → 同一 0-JNI state 直读 + 最小只读 BlockData 壳
        return p0 == null ? null : getBlockData(p0.getBlockX(), p0.getBlockY(), p0.getBlockZ());
    }
    @Override public org.bukkit.block.data.BlockData getBlockData(int p0, int p1, int p2) {
        return BukkitBridge.blockDataOf(stateAt(p0, p1, p2));
    }
    @Override public org.bukkit.block.BlockState getBlockState(org.bukkit.Location p0) {
        // 真实实现：与 getBlockAt 同一句柄 → McBlock.getState()（McBlockState 承载真实 stateId）
        return p0 == null ? null : getBlockAt(p0).getState();
    }
    @Override public org.bukkit.block.BlockState getBlockState(int p0, int p1, int p2) {
        // 真实实现：同上（快照对象持有 world/xyz/stateId，见 McBlockState）
        return getBlockAt(p0, p1, p2).getState();
    }
    // Handles are cheap world + coordinate values. Looking up a handle for a
    // sent chunk, a box or generate=false must not fill the resident store.
    // The native store owns the durable document. All handles in one world share
    // one mutable plugin view per loaded chunk. Access is confined to the tick thread.
    McPersistentDataContainer chunkData(int x, int z) {
        if (!org.bukkit.Bukkit.isPrimaryThread()) {
            throw new IllegalStateException("Chunk data requires the primary thread");
        }
        return chunkData.computeIfAbsent(Chunk.getChunkKey(x, z), ignored -> {
            final byte[] bytes = NativeBridge.worldChunkData(dimension, x, z);
            if (bytes == null) throw new IllegalStateException("Unavailable ChunkBukkitValues at " + x + "," + z);
            final Nbt.CompoundTag root = bytes.length == 0 ? new Nbt.CompoundTag()
                    : McPersistentDataContainer.decode(bytes);
            return new McPersistentDataContainer(root, next -> {
                final byte[] document = next.isEmpty() ? new byte[0]
                        : McPersistentDataContainer.encodeStored(next, "ChunkBukkitValues");
                if (!NativeBridge.worldSetChunkData(dimension, x, z, document)) {
                    throw new IllegalStateException("Failed to update ChunkBukkitValues at " + x + "," + z);
                }
            });
        });
    }

    McChunk chunkHandle(int x, int z) {
        return new McChunk(this, x, z);
    }

    @Override public Chunk getChunkAt(org.bukkit.Location location) {
        return getChunkAt(location.getBlockX() >> 4, location.getBlockZ() >> 4);
    }
    @Override public Chunk getChunkAt(org.bukkit.block.Block block) {
        return getChunkAt(block.getX() >> 4, block.getZ() >> 4);
    }
    @Override public Chunk getChunkAt(long key) { return getChunkAt(key, true); }
    @Override public Chunk getChunkAt(int x, int z) { return getChunkAt(x, z, true); }
    @Override public Chunk getChunkAt(long key, boolean generate) {
        return getChunkAt((int) key, (int) (key >>> 32), generate);
    }
    @Override public Chunk getChunkAt(int x, int z, boolean generate) {
        if (generate) loadChunk(x, z);
        return chunkHandle(x, z);
    }

    @Override public CompletableFuture<Chunk> getChunkAtAsync(org.bukkit.Location location) {
        return getChunkAtAsync(location, true);
    }
    @Override public CompletableFuture<Chunk> getChunkAtAsync(org.bukkit.block.Block block) {
        return getChunkAtAsync(block, true);
    }
    @Override public CompletableFuture<Chunk> getChunkAtAsync(org.bukkit.Location location, boolean generate) {
        return getChunkAtAsync(location.getBlockX() >> 4, location.getBlockZ() >> 4, generate);
    }
    @Override public CompletableFuture<Chunk> getChunkAtAsync(org.bukkit.block.Block block, boolean generate) {
        return getChunkAtAsync(block.getX() >> 4, block.getZ() >> 4, generate);
    }
    @Override public CompletableFuture<Chunk> getChunkAtAsync(int x, int z) {
        return getChunkAtAsync(x, z, true);
    }
    @Override public CompletableFuture<Chunk> getChunkAtAsync(int x, int z, boolean generate) {
        return getChunkAtAsync(x, z, generate, false);
    }
    @Override public CompletableFuture<Chunk> getChunkAtAsync(int x, int z, boolean generate, boolean urgent) {
        return ChunkRequests.submit(this, x, z, generate, urgent);
    }
    @Override public void getChunkAtAsync(org.bukkit.Location location, Consumer<? super Chunk> callback) {
        getChunkAtAsync(location, true, callback);
    }
    @Override public void getChunkAtAsync(org.bukkit.block.Block block, Consumer<? super Chunk> callback) {
        getChunkAtAsync(block, true, callback);
    }
    @Override public void getChunkAtAsync(org.bukkit.Location location, boolean generate, Consumer<? super Chunk> callback) {
        getChunkAtAsync(location.getBlockX() >> 4, location.getBlockZ() >> 4, generate, callback);
    }
    @Override public void getChunkAtAsync(org.bukkit.block.Block block, boolean generate, Consumer<? super Chunk> callback) {
        getChunkAtAsync(block.getX() >> 4, block.getZ() >> 4, generate, callback);
    }
    @Override public void getChunkAtAsync(int x, int z, Consumer<? super Chunk> callback) {
        getChunkAtAsync(x, z, true, callback);
    }
    @Override public void getChunkAtAsync(int x, int z, boolean generate, Consumer<? super Chunk> callback) {
        getChunkAtAsync(x, z, generate, false, callback);
    }
    @Override public void getChunkAtAsync(int x, int z, boolean generate, boolean urgent,
                                         Consumer<? super Chunk> callback) {
        java.util.Objects.requireNonNull(callback, "callback");
        ChunkRequests.deliver(getChunkAtAsync(x, z, generate, urgent), callback);
    }
    @Override public void getChunkAtAsync(org.bukkit.Location location, ChunkLoadCallback callback) {
        getChunkAtAsync(location, true, callback::onLoad);
    }
    @Override public void getChunkAtAsync(org.bukkit.block.Block block, ChunkLoadCallback callback) {
        getChunkAtAsync(block, true, callback::onLoad);
    }
    @Override public void getChunkAtAsync(int x, int z, ChunkLoadCallback callback) {
        getChunkAtAsync(x, z, true, callback::onLoad);
    }
    @Override public CompletableFuture<Chunk> getChunkAtAsyncUrgently(org.bukkit.Location location) {
        return getChunkAtAsyncUrgently(location, true);
    }
    @Override public CompletableFuture<Chunk> getChunkAtAsyncUrgently(org.bukkit.block.Block block) {
        return getChunkAtAsyncUrgently(block, true);
    }
    @Override public CompletableFuture<Chunk> getChunkAtAsyncUrgently(int x, int z) {
        return getChunkAtAsync(x, z, true, true);
    }
    @Override public CompletableFuture<Chunk> getChunkAtAsyncUrgently(org.bukkit.Location location, boolean generate) {
        return getChunkAtAsync(location.getBlockX() >> 4, location.getBlockZ() >> 4, generate, true);
    }
    @Override public CompletableFuture<Chunk> getChunkAtAsyncUrgently(org.bukkit.block.Block block, boolean generate) {
        return getChunkAtAsync(block.getX() >> 4, block.getZ() >> 4, generate, true);
    }
    @Override public int getChunkCount() {
        return dimension != 0 || com.mcchajian.rt.store.StoreView.isAttached()
                ? NativeBridge.worldChunkCount(dimension) : 0;
    }
    @Override public void getChunksAtAsync(int minX, int minZ, int maxX, int maxZ,
                                           boolean urgent, Runnable callback) {
        ChunkRequests.area(this, minX, minZ, maxX, maxZ, urgent, callback);
    }
    @Override public int getClearWeatherDuration() {
        if (worldtimeNative()) return Math.clamp(NativeBridge.worldtimeWeatherDuration(0), 0, Integer.MAX_VALUE);
        return LevelDat.require("getClearWeatherDuration").clearWeatherTime;
    }
    @Override public double getCoordinateScale() {
        return dimension == 1 ? 8.0 : 1.0;
    }
    @Override public org.bukkit.Difficulty getDifficulty() {
        // 真实数据源：level.dat 的 Data.Difficulty（0..3，顺序与 vanilla 枚举一致）。
        try {
            return org.bukkit.Difficulty.getByValue(com.mcchajian.rt.NativeBridge.worldDifficulty());
        } catch (UnsatisfiedLinkError unbound) {
            // Standalone world readers use the saved value.
        }
        final LevelDat.Snapshot s = LevelDat.require("getDifficulty");
        final org.bukkit.Difficulty d = org.bukkit.Difficulty.getByValue(s.difficulty);
        if (d == null) {
            throw new UnsupportedOperationException(
            "not implemented: getDifficulty（level.dat 无有效 Difficulty 字段：值="
            + s.difficulty + "）");
        }
        return d;
    }
    @Override public org.bukkit.ChunkSnapshot getEmptyChunkSnapshot(int x, int z, boolean biomes, boolean climate) {
        return McChunkSnapshot.empty(this, x, z, biomes || climate);
    }
    @Override public org.bukkit.boss.DragonBattle getEnderDragonBattle() {
        throw new UnsupportedOperationException(
                "not implemented: getEnderDragonBattle（缺末影龙战斗子系统：native/Java 均无 DragonBattle 状态）");
    }
    static void requireEntityThread() {
        if (BukkitBridge.pluginManager() != null && !org.bukkit.Bukkit.isPrimaryThread()) {
            throw new IllegalStateException("World entity queries require the primary thread");
        }
    }

    @Override public java.util.List<org.bukkit.entity.Entity> getEntities() {
        requireEntityThread();
        var base = com.mcchajian.rt.entity.McEntity.snapshotInWorld(this);
        var drops = com.mcchajian.rt.entity.McItem.snapshotInWorld(this);
        var result = new java.util.ArrayList<org.bukkit.entity.Entity>(base.size() + drops.size());
        result.addAll(base);
        result.addAll(drops);
        return result;
    }

    @Override public <T extends org.bukkit.entity.Entity> java.util.Collection<T> getEntitiesByClass(java.lang.Class<T>[] p0) {
        // Task-121 真实实现：多类型过滤（null / 空数组 ⇒ 空集合，符合 Bukkit 契约）
        final java.util.List<T> out = new java.util.ArrayList<>();
        if (p0 == null || p0.length == 0) {
            return out;
        }
        for (final org.bukkit.entity.Entity e : getEntities()) {
            for (final java.lang.Class<T> c : p0) {
                if (c != null && c.isInstance(e)) {
                    out.add(c.cast(e));
                    break;
                }
            }
        }
        return out;
    }
    @Override public <T extends org.bukkit.entity.Entity> java.util.Collection<T> getEntitiesByClass(java.lang.Class<T> p0) {
        // Task-121 真实实现：按类型过滤活实体快照（不再无条件空集合）
        final java.util.List<T> out = new java.util.ArrayList<>();
        if (p0 == null) {
            return out;
        }
        for (final org.bukkit.entity.Entity e : getEntities()) {
            if (p0.isInstance(e)) {
                out.add(p0.cast(e));
            }
        }
        return out;
    }
    @Override public java.util.Collection<org.bukkit.entity.Entity> getEntitiesByClasses(java.lang.Class<?>[] p0) {
        // Task-121 真实实现：多类型过滤（null / 空数组 ⇒ 空集合，符合 Bukkit 契约）
        final java.util.List<org.bukkit.entity.Entity> out = new java.util.ArrayList<>();
        if (p0 == null || p0.length == 0) {
            return out;
        }
        for (final org.bukkit.entity.Entity e : getEntities()) {
            for (final java.lang.Class<?> c : p0) {
                if (c != null && c.isInstance(e)) {
                    out.add(e);
                    break;
                }
            }
        }
        return out;
    }
    @Override public org.bukkit.entity.Entity getEntity(java.util.UUID id) {
        if (id == null) return null;
        requireEntityThread();
        var drop = com.mcchajian.rt.entity.McItem.byUuid(this, id);
        if (drop != null) return drop;
        for (var entity : com.mcchajian.rt.entity.McEntity.snapshotInWorld(this)) {
            if (id.equals(entity.getUniqueId())) return entity;
        }
        return null;
    }

    @Override public int getEntityCount() {
        // implemented: 与 getEntities() 同源的活实体计数（避免"列表非空而计数 0"的自相矛盾）
        return getEntities().size();
    }
    @Override public org.bukkit.World.Environment getEnvironment() {
        return switch (dimension) {
            case 1 -> org.bukkit.World.Environment.NETHER;
            case 2 -> org.bukkit.World.Environment.THE_END;
            default -> org.bukkit.World.Environment.NORMAL;
        };
    }
    @Override public java.util.Set<org.bukkit.FeatureFlag> getFeatureFlags() {
        var snapshot = LevelDat.snapshot();
        return snapshot == null ? java.util.Set.of(FeatureFlag.VANILLA) : snapshot.flags;
    }
    @Override public io.papermc.paper.block.fluid.FluidData getFluidData(org.bukkit.Location p0) {
        throw new UnsupportedOperationException(
                "not implemented: getFluidData（缺 FluidData 实现：生成壳 FluidData 无真实实现类，native 无 waterlogged/流体态数据）");
    }
    @Override public io.papermc.paper.block.fluid.FluidData getFluidData(io.papermc.paper.math.Position p0) {
        throw new UnsupportedOperationException(
                "not implemented: getFluidData（缺 FluidData 实现：生成壳 FluidData 无真实实现类，native 无 waterlogged/流体态数据）");
    }
    @Override public io.papermc.paper.block.fluid.FluidData getFluidData(int p0, int p1, int p2) {
        throw new UnsupportedOperationException(
                "not implemented: getFluidData（缺 FluidData 实现：生成壳 FluidData 无真实实现类，native 无 waterlogged/流体态数据）");
    }
    @Override public java.util.Collection<org.bukkit.Chunk> getForceLoadedChunks() {
        return tickets.forced();
    }
    @Override public long getFullTime() {
        // Bukkit 语义：World#getFullTime() 返回 CraftWorld.getFullTime() =
        // ServerLevel.getDayTime() = **总 dayTime**（NBT Data.DayTime），不是 gameTime。
        // P17：宿主运行时直读 mc_worldtime 的 day_time_total（1 次 JNI）；
        // 仅 native 未绑定（纯 JVM）时回退 level.dat 的 Data.DayTime 原始值 / 覆盖值。
        if (worldtimeNative()) {
            return com.mcchajian.rt.NativeBridge.worldtimeFullTime();
        }
        final long fallback = fallbackFullTime;
        return (fallback != FALLBACK_UNSET) ? fallback : LevelDat.require("getFullTime").dayTimeRaw;
    }
    @Override public <T> T getGameRuleDefault(GameRule<T> rule) {
        return McGameRule.require(rule).defaultValue();
    }

    private static volatile boolean naturalRegeneration = true;

    static boolean naturalRegeneration() { return naturalRegeneration; }

    private static volatile int acceptorNativeState;

    /** 探测 combat PvP JNI 是否已绑定（进程内恒定，只探一次；与 worldtimeNative 同模式）。 */
    private static boolean acceptorNative() {
        int state = acceptorNativeState;
        if (state != 0) {
            return state == 1;
        }
        try {
            com.mcchajian.rt.NativeBridge.worldPvpEnabled();
            acceptorNativeState = 1;
            return true;
        } catch (final LinkageError | RuntimeException unbound) {
            acceptorNativeState = 2;
            return false;
        }
    }

    private static volatile int worldplayNativeState;

    /** 探测 worldplay JNI 是否已绑定（进程内恒定，只探一次；与 worldtimeNative 同模式）。 */
    private static boolean worldplayNative() {
        int state = worldplayNativeState;
        if (state != 0) {
            return state == 1;
        }
        try {
            com.mcchajian.rt.NativeBridge.worldplayDoFireTick();
            worldplayNativeState = 1;
            return true;
        } catch (final LinkageError | RuntimeException unbound) {
            worldplayNativeState = 2;
            return false;
        }
    }

    private static volatile int mobsNativeState;

    /** 探测天然刷怪 JNI 是否已绑定（进程内恒定，只探一次；与 worldtimeNative 同模式）。 */
    private static boolean mobsNative() {
        int state = mobsNativeState;
        if (state != 0) {
            return state == 1;
        }
        try {
            com.mcchajian.rt.NativeBridge.mobsNaturalSpawning();
            mobsNativeState = 1;
            return true;
        } catch (final LinkageError | RuntimeException unbound) {
            mobsNativeState = 2;
            return false;
        }
    }

    /**
     * 把运行期 {@code max_block_modifications} 镜像到 native（关停写 level.dat；round 146）。
     * 纯 JVM/无 native 库时忽略异常：覆盖值仍在本进程生效（仅不持久化）。
     */
    private static void mirrorMaxBlockModificationsToNative(final int limit) {
        try {
            com.mcchajian.rt.NativeBridge.mirrorMaxBlockModifications(limit);
        } catch (final RuntimeException | LinkageError unavailable) {
            // 纯 JVM/无原生库：覆盖值照常生效（不持久化）。
        }
    }

    /**
     * {@code /fill} 当前生效的方块修改上限（gamerule {@code max_block_modifications}；
     * vanilla 注册默认值 32768）。数据源：运行期覆盖（{@link #setGameRuleValue}）→
     * level.dat 的 {@code max_block_modifications} / 别名 → 32768 默认。
     * 关停时写入 level.dat（round 146），重启后 level.dat 值恢复为生效上限。
     */
    public int maxBlockModifications() {
        String raw = null;
        try {
            raw = getGameRuleValue("max_block_modifications");
            if (raw == null) {
                raw = getGameRuleValue("commandModificationBlockLimit");
            }
        } catch (final UnsupportedOperationException noLevelDat) {
            raw = null; // 纯 JVM 无 level.dat：使用 vanilla 默认值（fill 在无世界时本就会先报错）
        }
        if (raw == null) {
            return 32768;
        }
        try {
            return Math.max(1, Integer.parseInt(raw.trim()));
        } catch (final NumberFormatException invalid) {
            return 32768;
        }
    }

    @Override public String getGameRuleValue(String name) {
        GameRule<?> rule = GameRuleBindings.find(name);
        if (rule != null) return getGameRuleValue(rule).toString();
        return savedGameRuleValue(name);
    }

    private static String savedGameRuleValue(String name) {
        LevelDat.Snapshot snapshot = LevelDat.snapshot();
        if (snapshot == null) return null;
        LevelDat.GameRuleVal value = snapshot.gameRules.get(LevelDat.gameRuleKey(name));
        return value == null ? null : String.valueOf(value.value);
    }

    // Live sources take precedence over the snapshot taken at world load.
    private String gameRuleStorage(String id) {
        String live = switch (id) {
            case "advance_time" -> worldtimeNative()
                    ? Boolean.toString(NativeBridge.worldtimeAdvanceTime()) : null;
            case "advance_weather" -> worldtimeNative()
                    ? Boolean.toString(NativeBridge.worldtimeWeatherCycle()) : null;
            case "spawn_mobs" -> mobsNative()
                    ? Boolean.toString(NativeBridge.mobsNaturalSpawning()) : null;
            case "mob_drops" -> mobsNative()
                    ? Boolean.toString(NativeBridge.mobsLootEnabled()) : null;
            case "fire_spread_radius_around_player" -> worldplayNative()
                    ? Integer.toString(NativeBridge.worldplayFireSpreadRadius()) : null;
            case "random_tick_speed" -> worldplayNative()
                    ? Integer.toString(NativeBridge.worldplayRandomTickSpeed()) : null;
            case "pvp" -> acceptorNative()
                    ? Boolean.toString(NativeBridge.worldPvpEnabled()) : null;
            case "block_drops" -> acceptorNative()
                    ? Boolean.toString(NativeBridge.worldDoTileDrops()) : null;
            case "natural_health_regeneration" -> Boolean.toString(naturalRegeneration);
            case "keep_inventory" -> Boolean.toString(PlayerDeathHandler.keepInventory());
            case "immediate_respawn" -> Boolean.toString(PlayerDeathHandler.immediateRespawn());
            default -> liveGameRuleOverrides.get(id);
        };
        return live != null ? live : savedGameRuleValue(id);
    }

    @Override public <T> T getGameRuleValue(GameRule<T> rule) {
        var binding = McGameRule.require(rule);
        String path = binding.getKey().getKey();
        if (GameRuleBindings.isSimulationRule(path)) {
            int live = GameRuleBindings.liveValue(path);
            if (live >= 0) {
                return binding.fromStorage(binding.getType() == Boolean.class
                        ? Boolean.toString(live != 0) : Integer.toString(live));
            }
        }
        return binding.fromStorage(gameRuleStorage(path));
    }

    @Override public String[] getGameRules() {
        var names = new java.util.TreeSet<String>();
        for (GameRule<?> rule : GameRule.values()) {
            if (isEnabled(rule)) names.add(LevelDat.bukkitGameRuleName(rule.getName()));
        }
        var snapshot = LevelDat.snapshot();
        if (snapshot != null) {
            for (var value : snapshot.gameRules.values()) names.add(value.bukkitName);
        }
        return names.toArray(String[]::new);
    }

    @Override public long getGameTime() {
        // Bukkit 语义：World#getGameTime() = CraftWorld.getGameTime() =
        // ServerLevel.getGameTime() = level.dat 的 NBT `Time`（**不是**总 dayTime）。
        // 低危 #1 修复：宿主运行时直读 mc_worldtime 的 game_time 字段（1 次 JNI，
        // native/src/host/jvm_host.cpp 的 mc_jni_worldtimeGameTime）；与 getFullTime()
        // 是同一状态机的**两个独立字段**（Time 每 tick +1、不受 doDaylightCycle 影响，
        // DayTime 只在 daylight_cycle 时 +1）。
        // 仅 native 未绑定（纯 JVM）时回退 level.dat 的 Data.Time 原始值 —— 真实数据，
        // 不编造；该回退不随 setTime/setFullTime 变化（两个 setter 都不改 gameTime）。
        if (worldtimeNative()) {
            return com.mcchajian.rt.NativeBridge.worldtimeGameTime();
        }
        return LevelDat.require("getGameTime").time;
    }
    @Override public org.bukkit.generator.ChunkGenerator getGenerator() {
        throw new UnsupportedOperationException("not implemented: getGenerator（缺区块生成子系统：store 只装载已生成区块，native 无 ChunkGenerator）");
    }
    @Override public org.bukkit.block.Block getHighestBlockAt(org.bukkit.Location p0) {
        if (p0 == null) {
            throw new java.lang.IllegalArgumentException("location cannot be null");
        }
        return getHighestBlockAt(p0.getBlockX(), p0.getBlockZ());
    }
    @Override public org.bukkit.block.Block getHighestBlockAt(org.bukkit.Location p0, org.bukkit.HeightMap p1) {
        if (p0 == null) {
            throw new java.lang.IllegalArgumentException("location cannot be null");
        }
        return getHighestBlockAt(p0.getBlockX(), p0.getBlockZ(), p1);
    }
    @Override public org.bukkit.block.Block getHighestBlockAt(int p0, int p1) {
        // implemented: 真实方块 state 逐列扫描（WORLD_SURFACE）；返回值 = 最高非空气方块的 y
        return new com.mcchajian.rt.bukkit.McBlock(this, p0, highestBlockYAt(p0, p1, null), p1);
    }
    @Override public org.bukkit.block.Block getHighestBlockAt(int p0, int p1, org.bukkit.HeightMap p2) {
        return new com.mcchajian.rt.bukkit.McBlock(this, p0, highestBlockYAt(p0, p1, p2), p1);
    }
    @Override public int getHighestBlockYAt(org.bukkit.Location p0) {
        if (p0 == null) {
            throw new java.lang.IllegalArgumentException("location cannot be null");
        }
        return highestBlockYAt(p0.getBlockX(), p0.getBlockZ(), null);
    }
    @Override public int getHighestBlockYAt(org.bukkit.Location p0, org.bukkit.HeightMap p1) {
        if (p0 == null) {
            throw new java.lang.IllegalArgumentException("location cannot be null");
        }
        return highestBlockYAt(p0.getBlockX(), p0.getBlockZ(), p1);
    }
    @Override public int getHighestBlockYAt(int p0, int p1) {
        return highestBlockYAt(p0, p1, null);
    }
    @Override public int getHighestBlockYAt(int p0, int p1, org.bukkit.HeightMap p2) {
        return highestBlockYAt(p0, p1, p2);
    }

    /**
     * 列最高非空气方块 y（真实数据：已挂载存档镜像时扫 store 真实 state；否则扫 64³ 视图）。
     *
     * <p>语义对齐 {@code native/src/bridge/attrs.cpp} 的 {@code mc_attrs_height}：
     * 返回最高<b>非空气</b>方块的世界 y；整列为空返回世界最低 y（-64）。
     *
     * <p>{@link org.bukkit.HeightMap} 只支持 {@code WORLD_SURFACE}：native 的区块 NBT
     * 解析只解了 {@code Heightmaps.WORLD_SURFACE}（见 world-attrs-v1 §1），
     * OCEAN_FLOOR / MOTION_BLOCKING 需要流体/碰撞逐状态数据，当前不可得 → 明确 UOE。
     */
    private int highestBlockYAt(final int x, final int z, final org.bukkit.HeightMap map) {
        if (dimension != 0 || com.mcchajian.rt.store.StoreView.isAttached()) {
            if (map == null || map == org.bukkit.HeightMap.WORLD_SURFACE || map == org.bukkit.HeightMap.WORLD_SURFACE_WG) {
                return NativeBridge.worldColumnHeight(dimension, x, z);
            }
            int mask = switch (map) {
                case MOTION_BLOCKING -> 2;
                case MOTION_BLOCKING_NO_LEAVES -> 6;
                case OCEAN_FLOOR, OCEAN_FLOOR_WG -> 8;
                default -> throw new IllegalArgumentException("Unknown height map " + map);
            };
            return NativeBridge.worldColumnHeightFor(dimension, x, z, mask);
        }
        if (map != null && map != org.bukkit.HeightMap.WORLD_SURFACE) throw worldDataUnavailable("heightmap " + map);
        if (com.mcchajian.rt.WorldView.isReady()) {
            for (int y = com.mcchajian.rt.WorldView.DIM - 1; y >= 0; y--) {
                final int state = com.mcchajian.rt.WorldView.rawState(x, y, z);
                if (state != 0 && !BukkitBridge.materialOfState(state).isAir()) {
                    return y;
                }
            }
            return getMinHeight();
        }
        throw new UnsupportedOperationException(
                "not implemented: getHighestBlockYAt（缺世界方块数据源：store 未挂载且 64³ 视图未就绪）");
    }
    @Override public double getHumidity(int x, int z) {
        return getHumidity(x, 0, z);
    }
    @Override public double getHumidity(int x, int y, int z) {
        return BiomeClimate.humidity(getBiome(x, y, z));
    }
    @Override public java.util.Collection<org.bukkit.Material> getInfiniburn() {
        throw new UnsupportedOperationException("not implemented: getInfiniburn（缺 gamerule 的 infiniburn 标签：native 无 gamerule，datapack tag 未解析）");
    }
    @Override public java.util.Collection<Chunk> getIntersectingChunks(org.bukkit.util.BoundingBox box) {
        final int x1 = (int) Math.floor(box.getMinX()) >> 4;
        final int z1 = (int) Math.floor(box.getMinZ()) >> 4;
        final int x2 = (int) Math.floor(box.getMaxX()) >> 4;
        final int z2 = (int) Math.floor(box.getMaxZ()) >> 4;
        final int depth = z2 - z1 + 1;
        final int count = Math.toIntExact((long) (x2 - x1 + 1) * depth);
        return new java.util.AbstractList<>() {
            @Override public int size() { return count; }
            @Override public Chunk get(int i) {
                java.util.Objects.checkIndex(i, count);
                return chunkHandle(x1 + i / depth, z1 + i % depth);
            }
        };
    }
    @Override public boolean getKeepSpawnInMemory() {
        throw new UnsupportedOperationException("not implemented: getKeepSpawnInMemory（缺服务器配置源：全仓无 server.properties 解析（且 1.21.9 起原版已无 spawn chunk 概念））");
    }
    @Override public org.bukkit.NamespacedKey getKey() {
        return key;
    }
    @Override public java.util.Set<java.lang.String> getListeningPluginChannels() {
        // 合理空集合：World 不是插件消息通道载体（与 CraftBukkit 一致：
        // CraftWorld.getListeningPluginChannels 亦为空集），通道能力在 Player/Server 侧。
        return java.util.Collections.emptySet();
    }
    @Override public java.util.List<org.bukkit.entity.LivingEntity> getLivingEntities() {
        // Task-121 真实实现：活实体快照中筛 LivingEntity（McEntity 句柄，不新造对象）
        final java.util.List<org.bukkit.entity.LivingEntity> out = new java.util.ArrayList<>();
        for (final org.bukkit.entity.Entity e : getEntities()) {
            if (e instanceof org.bukkit.entity.LivingEntity) {
                out.add((org.bukkit.entity.LivingEntity) e);
            }
        }
        return out;
    }
    @Override public Chunk[] getLoadedChunks() {
        if (dimension == 0 && !com.mcchajian.rt.store.StoreView.isAttached()) return new Chunk[0];
        final long[] keys = NativeBridge.worldLoadedChunks(dimension);
        final Chunk[] chunks = new Chunk[keys.length];
        for (int i = 0; i < keys.length; ++i) {
            chunks[i] = chunkHandle((int) keys[i], (int) (keys[i] >>> 32));
        }
        return chunks;
    }
    @Override public org.bukkit.Location getLocationAtKey(long p0) {
        throw new UnsupportedOperationException(
                "not implemented: getLocationAtKey（缺位置反解语义：该 key 为 Paper 内部打包格式，本运行时无对应实现）");
    }
    @Override public int getLogicalHeight() {
        return dimension == 1 ? 128 : getMaxHeight() - getMinHeight();
    }
    @Override public int getMaxHeight() { return dimension == 0 ? 320 : 256; }
    @Override public java.util.List<org.bukkit.metadata.MetadataValue> getMetadata(java.lang.String p0) {
        // 真实实现：世界级元数据表（纯 Java 状态，与 McEntity 同实现口径）。
        // 无该 key 时返回空列表 = Bukkit Metadatable 的正确语义，不是静默假值。
        synchronized (this.metadata) {
            final java.util.List<org.bukkit.metadata.MetadataValue> values = this.metadata.get(p0);
            return values == null
            ? java.util.Collections.<org.bukkit.metadata.MetadataValue>emptyList()
            : new java.util.ArrayList<>(values);
        }
    }
    @Override public int getMinHeight() { return dimension == 0 ? -64 : 0; }
    @Override public int getMonsterSpawnLimit() {
        throw new UnsupportedOperationException("not implemented: getMonsterSpawnLimit（缺刷怪配置源：server.properties 未解析，native 无刷怪限流子系统）");
    }
    @Override public io.papermc.paper.world.MoonPhase getMoonPhase() {
        // Bukkit 语义（CraftWorld.getMoonPhase）：day = getFullTime() / 24000，
        // moonPhase = day % 8；MoonPhase 枚举顺序即 vanilla 0..7。
        // 真实数据源：level.dat 的 Time（getFullTime 同源）。
        final long day = java.lang.Math.floorDiv(getFullTime(), 24000L);
        final int index = (int) java.lang.Math.floorMod(day, 8L);
        return io.papermc.paper.world.MoonPhase.values()[index];
    }
    @Override public java.lang.String getName() { return WORLD_NAMES[dimension]; }
    @Override public java.util.Collection<org.bukkit.entity.Entity> getNearbyEntities(org.bukkit.util.BoundingBox p0) {
        // Query against entity bounds, including partially overlapping bodies.
        return nearbyBounds(p0, null);
    }
    @Override public java.util.Collection<org.bukkit.entity.Entity> getNearbyEntities(org.bukkit.util.BoundingBox p0, java.util.function.Predicate<? super org.bukkit.entity.Entity> p1) {
        // Task-121 真实实现：BoundingBox 范围过滤 + 谓词（真实 C++ 池坐标）
        return nearbyBounds(p0, p1);
    }
    @Override public java.util.Collection<org.bukkit.entity.Entity> getNearbyEntities(org.bukkit.Location p0, double p1, double p2, double p3) {
        // Task-121 真实实现：以 loc 为中心 ±x/±y/±z 的包围盒过滤（真实 C++ 池坐标）
        return nearbyBox(p0, p1, p2, p3, null);
    }
    @Override public java.util.Collection<org.bukkit.entity.Entity> getNearbyEntities(org.bukkit.Location p0, double p1, double p2, double p3, java.util.function.Predicate<? super org.bukkit.entity.Entity> p4) {
        // Task-121 真实实现：以 loc 为中心 ±x/±y/±z 的包围盒过滤 + 谓词（真实 C++ 池坐标）
        return nearbyBox(p0, p1, p2, p3, p4);
    }
    @Override public <T extends org.bukkit.entity.Entity> java.util.Collection<T> getNearbyEntitiesByType(java.lang.Class<? extends T> p0, org.bukkit.Location p1, double p2) {
        // Task-121 真实实现：radius 三轴相同的包围盒 + 类型过滤（真实 C++ 池坐标）
        return typedFrom(p0, nearbyBox(p1, p2, p2, p2, null), null);
    }
    @Override public <T extends org.bukkit.entity.Entity> java.util.Collection<T> getNearbyEntitiesByType(java.lang.Class<? extends T> p0, org.bukkit.Location p1, double p2, double p3) {
        // Task-121 真实实现：xzRadius / yRadius 包围盒 + 类型过滤（真实 C++ 池坐标）
        return typedFrom(p0, nearbyBox(p1, p2, p3, p2, null), null);
    }
    @Override public <T extends org.bukkit.entity.Entity> java.util.Collection<T> getNearbyEntitiesByType(java.lang.Class<? extends T> p0, org.bukkit.Location p1, double p2, java.util.function.Predicate<? super T> p3) {
        // Task-121 真实实现：radius 包围盒 + 类型过滤 + 谓词（真实 C++ 池坐标）
        return typedFrom(p0, nearbyBox(p1, p2, p2, p2, null), p3);
    }
    @Override public <T extends org.bukkit.entity.Entity> java.util.Collection<T> getNearbyEntitiesByType(java.lang.Class<? extends T> p0, org.bukkit.Location p1, double p2, double p3, double p4) {
        // Task-121 真实实现：xRadius / yRadius / zRadius 包围盒 + 类型过滤
        return typedFrom(p0, nearbyBox(p1, p2, p3, p4, null), null);
    }
    @Override public <T extends org.bukkit.entity.Entity> java.util.Collection<T> getNearbyEntitiesByType(java.lang.Class<? extends T> p0, org.bukkit.Location p1, double p2, double p3, java.util.function.Predicate<? super T> p4) {
        // Task-121 真实实现：xzRadius / yRadius 包围盒 + 类型过滤 + 谓词
        return typedFrom(p0, nearbyBox(p1, p2, p3, p2, null), p4);
    }
    @Override public <T extends org.bukkit.entity.Entity> java.util.Collection<T> getNearbyEntitiesByType(java.lang.Class<? extends T> p0, org.bukkit.Location p1, double p2, double p3, double p4, java.util.function.Predicate<? super T> p5) {
        // Task-121 真实实现：xRadius / yRadius / zRadius 包围盒 + 类型过滤 + 谓词
        return typedFrom(p0, nearbyBox(p1, p2, p3, p4, null), p5);
    }
    @Override public java.util.Collection<org.bukkit.entity.LivingEntity> getNearbyLivingEntities(org.bukkit.Location p0, double p1) {
        // Task-121 真实实现：radius 包围盒 + LivingEntity 过滤（真实 C++ 池坐标）
        return typedFrom(org.bukkit.entity.LivingEntity.class,
                nearbyBox(p0, p1, p1, p1, null), null);
    }
    @Override public java.util.Collection<org.bukkit.entity.LivingEntity> getNearbyLivingEntities(org.bukkit.Location p0, double p1, double p2) {
        // Task-121 真实实现：xzRadius / yRadius 包围盒 + LivingEntity 过滤
        return typedFrom(org.bukkit.entity.LivingEntity.class,
                nearbyBox(p0, p1, p2, p1, null), null);
    }
    @Override public java.util.Collection<org.bukkit.entity.LivingEntity> getNearbyLivingEntities(org.bukkit.Location p0, double p1, java.util.function.Predicate<? super org.bukkit.entity.LivingEntity> p2) {
        // Task-121 真实实现：radius 包围盒 + LivingEntity 过滤 + 谓词
        return typedFrom(org.bukkit.entity.LivingEntity.class,
                nearbyBox(p0, p1, p1, p1, null), p2);
    }
    @Override public java.util.Collection<org.bukkit.entity.LivingEntity> getNearbyLivingEntities(org.bukkit.Location p0, double p1, double p2, double p3) {
        // Task-121 真实实现：xRadius / yRadius / zRadius 包围盒 + LivingEntity 过滤
        return typedFrom(org.bukkit.entity.LivingEntity.class,
                nearbyBox(p0, p1, p2, p3, null), null);
    }
    @Override public java.util.Collection<org.bukkit.entity.LivingEntity> getNearbyLivingEntities(org.bukkit.Location p0, double p1, double p2, java.util.function.Predicate<? super org.bukkit.entity.LivingEntity> p3) {
        // Task-121 真实实现：xzRadius / yRadius 包围盒 + LivingEntity 过滤 + 谓词
        return typedFrom(org.bukkit.entity.LivingEntity.class,
                nearbyBox(p0, p1, p2, p1, null), p3);
    }
    @Override public java.util.Collection<org.bukkit.entity.LivingEntity> getNearbyLivingEntities(org.bukkit.Location p0, double p1, double p2, double p3, java.util.function.Predicate<? super org.bukkit.entity.LivingEntity> p4) {
        // Task-121 真实实现：xRadius / yRadius / zRadius 包围盒 + LivingEntity 过滤 + 谓词
        return typedFrom(org.bukkit.entity.LivingEntity.class,
                nearbyBox(p0, p1, p2, p3, null), p4);
    }
    @Override public java.util.Collection<org.bukkit.entity.Player> getNearbyPlayers(org.bukkit.Location p0, double p1) {
        // Task-121 真实实现：radius 包围盒 + Player 过滤（真实 C++ 池坐标）
        return typedFrom(org.bukkit.entity.Player.class,
                nearbyBox(p0, p1, p1, p1, null), null);
    }
    @Override public java.util.Collection<org.bukkit.entity.Player> getNearbyPlayers(org.bukkit.Location p0, double p1, double p2) {
        // Task-121 真实实现：xzRadius / yRadius 包围盒 + Player 过滤
        return typedFrom(org.bukkit.entity.Player.class,
                nearbyBox(p0, p1, p2, p1, null), null);
    }
    @Override public java.util.Collection<org.bukkit.entity.Player> getNearbyPlayers(org.bukkit.Location p0, double p1, java.util.function.Predicate<? super org.bukkit.entity.Player> p2) {
        // Task-121 真实实现：radius 包围盒 + Player 过滤 + 谓词
        return typedFrom(org.bukkit.entity.Player.class,
                nearbyBox(p0, p1, p1, p1, null), p2);
    }
    @Override public java.util.Collection<org.bukkit.entity.Player> getNearbyPlayers(org.bukkit.Location p0, double p1, double p2, double p3) {
        // Task-121 真实实现：xRadius / yRadius / zRadius 包围盒 + Player 过滤
        return typedFrom(org.bukkit.entity.Player.class,
                nearbyBox(p0, p1, p2, p3, null), null);
    }
    @Override public java.util.Collection<org.bukkit.entity.Player> getNearbyPlayers(org.bukkit.Location p0, double p1, double p2, java.util.function.Predicate<? super org.bukkit.entity.Player> p3) {
        // Task-121 真实实现：xzRadius / yRadius 包围盒 + Player 过滤 + 谓词
        return typedFrom(org.bukkit.entity.Player.class,
                nearbyBox(p0, p1, p2, p1, null), p3);
    }
    @Override public java.util.Collection<org.bukkit.entity.Player> getNearbyPlayers(org.bukkit.Location p0, double p1, double p2, double p3, java.util.function.Predicate<? super org.bukkit.entity.Player> p4) {
        // Task-121 真实实现：xRadius / yRadius / zRadius 包围盒 + Player 过滤 + 谓词
        return typedFrom(org.bukkit.entity.Player.class,
                nearbyBox(p0, p1, p2, p3, null), p4);
    }
    @Override public int getNoTickViewDistance() {
        return org.bukkit.Bukkit.getServer().getViewDistance();
    }
    @Override public boolean getPVP() {
        throw new UnsupportedOperationException("not implemented: getPVP（缺服务器配置源：全仓无 server.properties 解析，native 无 PVP 状态）");
    }
    @Override public org.bukkit.persistence.PersistentDataContainer getPersistentDataContainer() {
        McPersistentDataContainer cached = worldData;
        if (cached != null) return cached;
        if (!org.bukkit.Bukkit.isPrimaryThread()) {
            throw new IllegalStateException("Load world data on the primary thread");
        }
        String key = switch (dimension) {
            case 0 -> "BukkitValues";
            case 1 -> "AstriumNetherBukkitValues";
            case 2 -> "AstriumEndBukkitValues";
            default -> throw new IllegalStateException("Unsupported dimension " + dimension);
        };
        byte[] bytes = NativeBridge.worldPersistentData(dimension);
        if (bytes == null) throw new IllegalStateException("Unavailable " + key + " in level.dat");
        Nbt.CompoundTag initial = bytes.length == 0
                ? new Nbt.CompoundTag() : McPersistentDataContainer.decode(bytes);
        worldData = cached = new McPersistentDataContainer(initial, next -> {
            if (!org.bukkit.Bukkit.isPrimaryThread()) {
                throw new IllegalStateException("Change world data on the primary thread");
            }
            byte[] document = next.isEmpty() ? new byte[0] : McPersistentDataContainer.encodeStored(next, key);
            if (!NativeBridge.worldSetPersistentData(dimension, document)) {
                throw new IllegalStateException("Failed to update " + key);
            }
        });
        return cached;
    }
    @Override public int getPlayerCount() {
        // implemented: 与 getPlayers() 同源的在线玩家计数
        return getPlayers().size();
    }
    @Override public java.util.List<org.bukkit.entity.Player> getPlayers() {
        // L-P2-04：真实在线玩家来源 = PlayerRegistry（每连接一个独立 McPlayer）；
        // 无真实连接时回退到活实体快照（合成玩家），单连接/无连接行为逐字不变。
        final java.util.List<com.mcchajian.rt.bukkit.McPlayer> registered =
                com.mcchajian.rt.player.PlayerRegistry.online();
        if (!registered.isEmpty()) {
            final java.util.List<org.bukkit.entity.Player> players =
                    new java.util.ArrayList<>(registered.size());
            for (final com.mcchajian.rt.bukkit.McPlayer player : registered) {
                if (player.getWorld() == this) {
                    players.add(player);
                }
            }
            return players;
        }
        // implemented: 从活实体快照中筛 Player 句柄（真实 McPlayer 实例，不新造）
        final java.util.List<org.bukkit.entity.Player> out = new java.util.ArrayList<>();
        for (final com.mcchajian.rt.entity.McEntity e : com.mcchajian.rt.entity.McEntity.snapshotInWorld(this)) {
            if (e instanceof org.bukkit.entity.Player) {
                out.add((org.bukkit.entity.Player) e);
            }
        }
        return out;
    }
    @Override public java.util.Collection<org.bukkit.entity.Player> getPlayersSeeingChunk(Chunk chunk) {
        return chunk != null && chunk.getWorld() == this
                ? getPlayersSeeingChunk(chunk.getX(), chunk.getZ()) : java.util.List.of();
    }
    @Override public java.util.Collection<org.bukkit.entity.Player> getPlayersSeeingChunk(int x, int z) {
        final var viewers = new java.util.ArrayList<org.bukkit.entity.Player>();
        for (McPlayer player : com.mcchajian.rt.player.PlayerRegistry.online()) {
            if (player.seesChunk(this, x, z)) viewers.add(player);
        }
        return java.util.List.copyOf(viewers);
    }
    @Override public java.util.Map<org.bukkit.plugin.Plugin, java.util.Collection<org.bukkit.Chunk>> getPluginChunkTickets() {
        return tickets.snapshot();
    }
    @Override public java.util.Collection<org.bukkit.plugin.Plugin> getPluginChunkTickets(int x, int z) {
        return tickets.owners(x, z);
    }
    // 合理空集合：本轮普查确认：本实现没有自定义 ChunkGenerator（getGenerator 抛 UOE），因此确实没有任何 BlockPopulator。
    @Override public java.util.List<org.bukkit.generator.BlockPopulator> getPopulators() {
        // 合理空集合：本实现没有自定义 ChunkGenerator（getGenerator 抛 UOE）→
        // 世界里确实没有任何 BlockPopulator，空集正确。
        return java.util.Collections.emptyList();
    }
    // 合理空集合：本轮普查确认：合理 null：本实现没有袭击（Raid）子系统，任何区块都没有 Raid 对象。
    @Override public org.bukkit.Raid getRaid(int p0) {
        // 合理 null：本运行时无袭击（Raid）子系统，世界对象图里不存在 Raid 对象。
        return null;
    }
    // 合理空集合：本轮普查确认：本实现没有袭击（Raid）子系统，世界模型里确实不存在 Raid 对象。
    @Override public java.util.List<org.bukkit.Raid> getRaids() {
        // 合理空集合：无 Raid 子系统 → 世界里没有 Raid 对象，空集正确。
        return java.util.Collections.emptyList();
    }
    @Override public int getSeaLevel() { return dimension == 1 ? 32 : dimension == 2 ? 0 : 63; }
    @Override public long getSeed() {
        final LevelDat.Snapshot s = LevelDat.require("getSeed");
        if (!s.seedKnown) {
            throw new UnsupportedOperationException(
                    "not implemented: getSeed（level.dat（" + LevelDat.configuredPath()
                    + "）里既无 RandomSeed 也无 WorldGenSettings.seed）");
        }
        return s.seed;
    }
    @Override public int getSendViewDistance() {
        return org.bukkit.Bukkit.getServer().getViewDistance();
    }
    @Override public int getSimulationDistance() {
        return org.bukkit.Bukkit.getServer().getSimulationDistance();
    }
    @Override public int getSpawnLimit(org.bukkit.entity.SpawnCategory p0) {
        throw new UnsupportedOperationException("not implemented: getSpawnLimit（缺刷怪配置源：server.properties 未解析，native 无刷怪限流子系统）");
    }
    @Override public org.bukkit.Location getSpawnLocation() {
        try {
            final double[] spawn = com.mcchajian.rt.NativeBridge.worldSpawn();
            return new org.bukkit.Location(this, spawn[0], spawn[1], spawn[2],
                    (float) spawn[3], (float) spawn[4]);
        } catch (UnsatisfiedLinkError unbound) {
            // Standalone JVM/older test hosts: read-only snapshot. Never emulate writes.
        }
        final LevelDat.Snapshot s = LevelDat.snapshot();
        if (s == null || !s.spawnKnown) {
            return new org.bukkit.Location(this, 0.0d, 64.0d, 0.0d);
        }
        return new org.bukkit.Location(this, (double) s.spawnX, (double) s.spawnY,
                (double) s.spawnZ, s.spawnYaw, 0.0f);
    }
    @Override public java.util.Collection<org.bukkit.generator.structure.GeneratedStructure> getStructures(
            int chunkX, int chunkZ) {
        return structures.query(chunkX, chunkZ, null);
    }
    @Override public java.util.Collection<org.bukkit.generator.structure.GeneratedStructure> getStructures(
            int chunkX, int chunkZ, org.bukkit.generator.structure.Structure structure) {
        if (structure == null) throw new IllegalArgumentException("Structure cannot be null");
        return structures.query(chunkX, chunkZ, structure);
    }
    @Override public double getTemperature(int x, int z) {
        return getTemperature(x, 0, z);
    }
    @Override public double getTemperature(int x, int y, int z) {
        return BiomeClimate.temperature(getBiome(x, y, z), x, y, z, getSeaLevel());
    }
    @Override public int getThunderDuration() {
        if (worldtimeNative()) return Math.clamp(NativeBridge.worldtimeWeatherDuration(2), 0, Integer.MAX_VALUE);
        return LevelDat.require("getThunderDuration").thunderTime;
    }
    @Override public int getTickableTileEntityCount() {
        // 合理 0：同上（无 TileEntity 模型 → 没有可 tick 的方块实体）。
        return 0;
    }
    @Override public long getTicksPerAmbientSpawns() {
        throw new UnsupportedOperationException("not implemented: getTicksPerAmbientSpawns（缺刷怪配置源：server.properties 未解析，native 无刷怪调度）");
    }
    @Override public long getTicksPerAnimalSpawns() {
        throw new UnsupportedOperationException("not implemented: getTicksPerAnimalSpawns（缺刷怪配置源：server.properties 未解析，native 无刷怪调度）");
    }
    @Override public long getTicksPerMonsterSpawns() {
        throw new UnsupportedOperationException("not implemented: getTicksPerMonsterSpawns（缺刷怪配置源：server.properties 未解析，native 无刷怪调度）");
    }
    @Override public long getTicksPerSpawns(org.bukkit.entity.SpawnCategory p0) {
        throw new UnsupportedOperationException("not implemented: getTicksPerSpawns（缺刷怪配置源：server.properties 未解析，native 无刷怪调度）");
    }
    @Override public long getTicksPerWaterAmbientSpawns() {
        throw new UnsupportedOperationException("not implemented: getTicksPerWaterAmbientSpawns（缺刷怪配置源：server.properties 未解析，native 无刷怪调度）");
    }
    @Override public long getTicksPerWaterSpawns() {
        throw new UnsupportedOperationException("not implemented: getTicksPerWaterSpawns（缺刷怪配置源：server.properties 未解析，native 无刷怪调度）");
    }
    @Override public long getTicksPerWaterUndergroundCreatureSpawns() {
        throw new UnsupportedOperationException("not implemented: getTicksPerWaterUndergroundCreatureSpawns（缺刷怪配置源：server.properties 未解析，native 无刷怪调度）");
    }
    @Override public int getTileEntityCount() {
        // 合理 0：本运行时不建模 TileEntity（方块实体 NBT 未解析）→ 世界对象图里确实 0 个。
        // 注意：不要据此推断世界里没有箱子/告示牌（那些方块存在，只是没有对应对象）。
        return 0;
    }
    @Override public long getTime() {
        // Bukkit 语义：World#getTime() = fullTime % 24000（CraftWorld.getTime 反汇编：
        // getFullTime() % 24000 + 负数补偿），即**当日相位** 0..23999。
        // P17：宿主运行时直读 mc_worldtime 的 day_time（= 总 dayTime mod 24000，1 次 JNI）；
        // 仅 native 未绑定（纯 JVM）时回退 level.dat / 命令覆盖值。
        if (worldtimeNative()) {
            return com.mcchajian.rt.NativeBridge.worldtimeDayTime();
        }
        final long fallback = fallbackDayTime;
        if (fallback != FALLBACK_UNSET) {
            return java.lang.Math.floorMod(fallback, 24000L);
        }
        return (long) LevelDat.require("getTime").dayTime;
    }
    @Override public org.bukkit.Material getType(org.bukkit.Location p0) {
        // Task-121 真实实现：与 getBlockData/getBlockAt 同源（store 优先，否则 64³ WorldView）
        return p0 == null ? null : getType(p0.getBlockX(), p0.getBlockY(), p0.getBlockZ());
    }
    @Override public org.bukkit.Material getType(int p0, int p1, int p2) {
        // Task-121 真实实现（0-JNI）：读真实方块 state → Material，不再返回 null
        return BukkitBridge.materialOfState(stateAt(p0, p1, p2));
    }
    @Override public java.util.UUID getUID() { return uid; }
    @Override public int getViewDistance() {
        return org.bukkit.Bukkit.getServer().getViewDistance();
    }
    @Override public float getVoidDamageAmount() {
        throw new UnsupportedOperationException("not implemented: getVoidDamageAmount（缺 Paper 世界配置源：全仓无 PaperWorldConfig / server.properties 解析）");
    }
    @Override public double getVoidDamageMinBuildHeightOffset() {
        throw new UnsupportedOperationException("not implemented: getVoidDamageMinBuildHeightOffset（缺 Paper 世界配置源：全仓无 PaperWorldConfig 解析）");
    }
    @Override public int getWaterAmbientSpawnLimit() {
        throw new UnsupportedOperationException("not implemented: getWaterAmbientSpawnLimit（缺刷怪配置源：server.properties 未解析，native 无刷怪限流子系统）");
    }
    @Override public int getWaterAnimalSpawnLimit() {
        throw new UnsupportedOperationException("not implemented: getWaterAnimalSpawnLimit（缺刷怪配置源：server.properties 未解析，native 无刷怪限流子系统）");
    }
    @Override public int getWaterUndergroundCreatureSpawnLimit() {
        throw new UnsupportedOperationException("not implemented: getWaterUndergroundCreatureSpawnLimit（缺刷怪配置源：server.properties 未解析，native 无刷怪限流子系统）");
    }
    @Override public int getWeatherDuration() {
        if (worldtimeNative()) return Math.clamp(NativeBridge.worldtimeWeatherDuration(1), 0, Integer.MAX_VALUE);
        return LevelDat.require("getWeatherDuration").rainTime;
    }
    @Override public org.bukkit.WorldBorder getWorldBorder() {
        // P1-14 真实实现：懒创建 + 缓存唯一实例（初始化读真实存档 border 设置，
        // 见 McWorldBorder 构造器与 LevelDat.border()）；setter 触发 774 边界包广播。
        final McWorldBorder cached = worldBorder;
        if (cached != null) {
            return cached;
        }
        synchronized (this) {
            if (worldBorder == null) {
                worldBorder = new McWorldBorder(this);
            }
            return worldBorder;
        }
    }
    @Override public java.io.File getWorldFolder() {
        // 真实数据源：宿主导出的 level.dat 路径 → 世界目录 = 其父目录（见 worldFolder()）。
        return worldFolder("getWorldFolder");
    }
    @Override public java.nio.file.Path getWorldPath() {
        // 真实数据源：同 getWorldFolder（世界目录 = level.dat 的父目录）。
        return worldFolder("getWorldPath").toPath();
    }
    @Override public org.bukkit.WorldType getWorldType() {
        throw new UnsupportedOperationException("not implemented: getWorldType（缺世界类型信息：native 未解析 level.dat（store 视图头只有区块 origin / 尺寸））");
    }
    @Override public boolean hasBonusChest() {
        // 真实数据源：level.dat 的 WorldGenSettings.bonus_chest。
        final LevelDat.Snapshot s = LevelDat.require("hasBonusChest");
        if (!s.genSettingsKnown) {
            throw new UnsupportedOperationException(
            "not implemented: hasBonusChest（level.dat 缺 WorldGenSettings.bonus_chest）");
        }
        return s.bonusChest;
    }
    @Override public boolean hasCeiling() {
        return dimension == 1;
    }
    @Override public boolean hasCollisionsIn(org.bukkit.util.BoundingBox p0) {
        throw new UnsupportedOperationException(
                "not implemented: hasCollisionsIn（缺碰撞形状子系统（L-P1-03）：blocks.json 未生成 boundingBox，无法判定盒内是否有碰撞；返回 false 会伪装「无碰撞」）");
    }
    @Override public boolean hasMetadata(java.lang.String p0) {
        // 真实实现：查世界级元数据表（该 key 下确实没有值 = false 是真实答案）
        synchronized (this.metadata) {
            final java.util.List<org.bukkit.metadata.MetadataValue> values = this.metadata.get(p0);
            return values != null && !values.isEmpty();
        }
    }
    @Override public boolean hasRaids() {
        // 合理 false：无 Raid 子系统 → 世界里没有任何袭击。
        return false;
    }
    @Override public boolean hasSkyLight() {
        return dimension == 0;
    }
    private static WeatherChanges liveWeather() {
        if (!worldtimeNative()) throw new IllegalStateException("World weather is unavailable.");
        return WeatherChanges.current();
    }

    /** Command transitions use COMMAND causes and report cancellation to /execute store. */
    public boolean commandWeather(int mode, int duration) {
        return WeatherChanges.command(this, mode, duration);
    }

    @Override public boolean hasStorm() {
        if (worldtimeNative()) return (NativeBridge.worldtimeWeatherFlags() & 1) != 0;
        return LevelDat.require("hasStorm").raining;
    }
    @Override public boolean hasStructureAt(io.papermc.paper.math.Position p0, org.bukkit.generator.structure.Structure p1) {
        return structures.contains(p0, p1);
    }
    @Override public void hideBossBar(net.kyori.adventure.bossbar.BossBar p0) {
        throw new UnsupportedOperationException(
                "not implemented: hideBossBar（缺 BossBar 子系统与 BossEvent 网络下发：C++ 无 BossBar 状态，Java 无存储/发包）");
    }
    @Override public boolean isAutoSave() {
        throw new UnsupportedOperationException("not implemented: isAutoSave（缺服务器配置源：全仓无 server.properties 解析，native 无自动保存状态）");
    }
    @Override public boolean isBedWorks() {
        return dimension == 0;
    }
    @Override public boolean isChunkForceLoaded(int x, int z) {
        return tickets.forced(x, z);
    }
    @Override public boolean isChunkGenerated(long key) {
        return isChunkGenerated((int) key, (int) (key >>> 32));
    }
    @Override public boolean isChunkGenerated(int x, int z) {
        return (dimension != 0 || com.mcchajian.rt.store.StoreView.isAttached())
                && NativeBridge.worldChunkGenerated(dimension, x, z);
    }
    @Override public boolean isChunkInUse(int x, int z) {
        return isChunkLoaded(x, z);
    }
    @Override public boolean isChunkLoaded(org.bukkit.Chunk chunk) {
        return chunk != null && chunk.getWorld() == this && isChunkLoaded(chunk.getX(), chunk.getZ());
    }
    @Override public boolean isChunkLoaded(int cx, int cz) {
        return (dimension != 0 || com.mcchajian.rt.store.StoreView.isAttached())
                && NativeBridge.worldChunkLoadedInDimension(dimension, cx, cz);
    }
    @Override public boolean isClearWeather() {
        if (worldtimeNative()) return NativeBridge.worldtimeWeatherFlags() == 0;
        final LevelDat.Snapshot s = LevelDat.require("isClearWeather");
        return !s.raining && !s.thundering;
    }
    @Override public boolean isDayTime() {
        // Bukkit 语义（CraftWorld.isDayTime）：time = getTime()（0..23999 当日时间），
        // 白天 = time < 12300 || time > 23850。真实数据源：level.dat 的 DayTime。
        final long time = getTime();
        return time < 12300L || time > 23850L;
    }
    @Override public boolean isEnabled(io.papermc.paper.world.flag.FeatureDependant feature) {
        var required = feature.requiredFeatures();
        return required.isEmpty() || getFeatureFlags().containsAll(required);
    }
    @Override public boolean isFixedTime() {
        throw new UnsupportedOperationException("not implemented: isFixedTime（缺服务器配置源：time / fixed-time 未维护，未解析 server.properties）");
    }
    @Override public boolean isGameRule(String name) {
        var rule = GameRuleBindings.find(name);
        return rule != null ? isEnabled(rule) : savedGameRuleValue(name) != null;
    }

    @Override public boolean isHardcore() {
        // 真实数据源：level.dat 的 Data.hardcore（1.21 起才有该字段）。
        final LevelDat.Snapshot s = LevelDat.require("isHardcore");
        if (!s.hardcoreKnown) {
            throw new UnsupportedOperationException(
            "not implemented: isHardcore（level.dat 无 hardcore 字段：该字段 1.21 起才有，"
            + "旧存档不写它，不能假设 false）");
        }
        return s.hardcore;
    }
    @Override public boolean isNatural() {
        return dimension == 0;
    }
    @Override public boolean isPiglinSafe() {
        return dimension == 1;
    }
    @Override public boolean isPositionLoaded(io.papermc.paper.math.Position pos) {
        return isChunkLoaded(pos.blockX() >> 4, pos.blockZ() >> 4);
    }
    @Override public boolean isRespawnAnchorWorks() {
        return dimension == 1;
    }
    @Override public boolean isThundering() {
        if (worldtimeNative()) return (NativeBridge.worldtimeWeatherFlags() & 2) != 0;
        return LevelDat.require("isThundering").thundering;
    }
    @Override public boolean isUltraWarm() {
        return dimension == 1;
    }
    @Override public boolean isVoidDamageEnabled() {
        throw new UnsupportedOperationException("not implemented: isVoidDamageEnabled（缺 Paper 世界配置源：全仓无 PaperWorldConfig 解析）");
    }
    @Override public net.kyori.adventure.key.Key key() {
        return key;
    }
    @Override public boolean lineOfSightExists(org.bukkit.Location p0, org.bukkit.Location p1) {
        throw new UnsupportedOperationException(
                "not implemented: lineOfSightExists（缺碰撞/视线子系统：需要逐状态碰撞形状与方块射线（L-P1-03））");
    }
    @Override public void loadChunk(Chunk chunk) {
        if (chunk.getWorld() != this) throw new IllegalArgumentException("Chunk belongs to another world");
        loadChunk(chunk.getX(), chunk.getZ());
    }
    @Override public void loadChunk(int x, int z) {
        if (!loadChunk(x, z, true)) {
            throw new IllegalStateException("Cannot load " + getName() + " chunk " + x + "," + z);
        }
    }
    @Override public boolean loadChunk(int x, int z, boolean generate) {
        return (dimension != 0 || com.mcchajian.rt.store.StoreView.isAttached())
                && NativeBridge.worldLoadChunk(dimension, x, z, generate);
    }
    @Override public org.bukkit.util.BiomeSearchResult locateNearestBiome(org.bukkit.Location origin,
            int radius, org.bukkit.block.Biome... biomes) {
        return locateNearestBiome(origin, radius, 32, 64, biomes);
    }

    @Override public org.bukkit.Location locateNearestBiome(org.bukkit.Location origin,
            org.bukkit.block.Biome biome, int radius) {
        return locateNearestBiome(origin, biome, radius, 8);
    }

    @Override public org.bukkit.Location locateNearestBiome(org.bukkit.Location origin,
            org.bukkit.block.Biome biome, int radius, int interval) {
        final var hit = locateNearestBiome(origin, radius, interval, interval, biome);
        return hit == null ? null : hit.getLocation();
    }

    @Override public org.bukkit.util.BiomeSearchResult locateNearestBiome(org.bukkit.Location origin,
            int radius, int horizontal, int vertical, org.bukkit.block.Biome... biomes) {
        return generatorBiomes().find(origin, radius, horizontal, vertical, biomes);
    }

    @Override public org.bukkit.Raid locateNearestRaid(org.bukkit.Location p0, int p1) {
        // 合理 null：无 Raid 子系统 → 世界里不存在任何袭击，「最近袭击」= 无。
        return null;
    }
    @Override public org.bukkit.Location locateNearestStructure(org.bukkit.Location origin,
            org.bukkit.StructureType type, int radius, boolean unexplored) {
        return structures.locate(origin, type, radius, unexplored);
    }
    @Override public org.bukkit.util.StructureSearchResult locateNearestStructure(org.bukkit.Location origin,
            org.bukkit.generator.structure.Structure structure, int radius, boolean unexplored) {
        return structures.locate(origin, radius, unexplored, java.util.List.of(structure));
    }
    @Override public org.bukkit.util.StructureSearchResult locateNearestStructure(org.bukkit.Location origin,
            org.bukkit.generator.structure.StructureType type, int radius, boolean unexplored) {
        return structures.locate(origin, type, radius, unexplored);
    }
    @Override public void openBook(net.kyori.adventure.inventory.Book.Builder p0) {
        throw new UnsupportedOperationException(
                "not implemented: openBook（缺客户端界面发包通道：open_book 包未实现）");
    }
    @Override public void openBook(net.kyori.adventure.inventory.Book p0) {
        throw new UnsupportedOperationException(
                "not implemented: openBook（缺客户端界面发包通道：open_book 包未实现）");
    }
    @Override public <T> void playEffect(org.bukkit.Location p0, org.bukkit.Effect p1, T p2) {
        WorldEffects.level(this, null, p0, p1, WorldEffects.levelData(p1, p2), 64);
    }
    @Override public void playEffect(org.bukkit.Location p0, org.bukkit.Effect p1, int p2) {
        WorldEffects.level(this, null, p0, p1, p2, 64);
    }
    @Override public <T> void playEffect(org.bukkit.Location p0, org.bukkit.Effect p1, T p2, int p3) {
        WorldEffects.level(this, null, p0, p1, WorldEffects.levelData(p1, p2), p3);
    }
    @Override public void playEffect(org.bukkit.Location p0, org.bukkit.Effect p1, int p2, int p3) {
        WorldEffects.level(this, null, p0, p1, p2, p3);
    }
    @Override public void playNote(org.bukkit.Location position, org.bukkit.Instrument instrument, org.bukkit.Note note) {
        WorldEffects.note(this, null, position, instrument, note);
    }
    @Override public void playSound(net.kyori.adventure.sound.Sound p0) {
        WorldEffects.adventure(this, null, p0, null, null);
    }
    @Override public void playSound(net.kyori.adventure.sound.Sound p0, net.kyori.adventure.sound.Sound.Emitter p1) {
        WorldEffects.adventure(this, null, p0, null, p1);
    }
    @Override public void playSound(org.bukkit.Location p0, java.lang.String p1, float p2, float p3) {
        if (p0 == null || p1 == null) return;
        WorldEffects.play(this, null, p0, null, p1,
                org.bukkit.SoundCategory.MASTER, p2, p3, WorldEffects.seed());
    }
    @Override public void playSound(org.bukkit.Location p0, org.bukkit.Sound p1, float p2, float p3) {
        if (p0 == null || p1 == null) return;
        WorldEffects.play(this, null, p0, null, p1.getKey().toString(),
                org.bukkit.SoundCategory.MASTER, p2, p3, WorldEffects.seed());
    }
    @Override public void playSound(net.kyori.adventure.sound.Sound p0, double p1, double p2, double p3) {
        WorldEffects.adventure(this, null, p0, new org.bukkit.Location(this, p1, p2, p3), null);
    }
    @Override public void playSound(org.bukkit.entity.Entity p0, java.lang.String p1, float p2, float p3) {
        if (p0 == null || p1 == null) return;
        WorldEffects.play(this, null, p0.getLocation(), p0, p1,
                org.bukkit.SoundCategory.MASTER, p2, p3, WorldEffects.seed());
    }
    @Override public void playSound(org.bukkit.entity.Entity p0, org.bukkit.Sound p1, float p2, float p3) {
        if (p0 == null || p1 == null) return;
        WorldEffects.play(this, null, p0.getLocation(), p0, p1.getKey().toString(),
                org.bukkit.SoundCategory.MASTER, p2, p3, WorldEffects.seed());
    }
    @Override public void playSound(org.bukkit.Location p0, java.lang.String p1, org.bukkit.SoundCategory p2, float p3, float p4) {
        if (p0 == null || p1 == null) return;
        WorldEffects.play(this, null, p0, null, p1,
                p2, p3, p4, WorldEffects.seed());
    }
    @Override public void playSound(org.bukkit.Location p0, org.bukkit.Sound p1, org.bukkit.SoundCategory p2, float p3, float p4) {
        if (p0 == null || p1 == null) return;
        WorldEffects.play(this, null, p0, null, p1.getKey().toString(),
                p2, p3, p4, WorldEffects.seed());
    }
    @Override public void playSound(org.bukkit.entity.Entity p0, java.lang.String p1, org.bukkit.SoundCategory p2, float p3, float p4) {
        if (p0 == null || p1 == null) return;
        WorldEffects.play(this, null, p0.getLocation(), p0, p1,
                p2, p3, p4, WorldEffects.seed());
    }
    @Override public void playSound(org.bukkit.entity.Entity p0, org.bukkit.Sound p1, org.bukkit.SoundCategory p2, float p3, float p4) {
        if (p0 == null || p1 == null) return;
        WorldEffects.play(this, null, p0.getLocation(), p0, p1.getKey().toString(),
                p2, p3, p4, WorldEffects.seed());
    }
    @Override public void playSound(org.bukkit.Location p0, java.lang.String p1, org.bukkit.SoundCategory p2, float p3, float p4, long p5) {
        if (p0 == null || p1 == null) return;
        WorldEffects.play(this, null, p0, null, p1,
                p2, p3, p4, p5);
    }
    @Override public void playSound(org.bukkit.Location p0, org.bukkit.Sound p1, org.bukkit.SoundCategory p2, float p3, float p4, long p5) {
        if (p0 == null || p1 == null) return;
        WorldEffects.play(this, null, p0, null, p1.getKey().toString(),
                p2, p3, p4, p5);
    }
    @Override public void playSound(org.bukkit.entity.Entity p0, java.lang.String p1, org.bukkit.SoundCategory p2, float p3, float p4, long p5) {
        if (p0 == null || p1 == null) return;
        WorldEffects.play(this, null, p0.getLocation(), p0, p1,
                p2, p3, p4, p5);
    }
    @Override public void playSound(org.bukkit.entity.Entity p0, org.bukkit.Sound p1, org.bukkit.SoundCategory p2, float p3, float p4, long p5) {
        if (p0 == null || p1 == null) return;
        WorldEffects.play(this, null, p0.getLocation(), p0, p1.getKey().toString(),
                p2, p3, p4, p5);
    }
    @Override public org.bukkit.util.RayTraceResult rayTrace(java.util.function.Consumer<io.papermc.paper.raytracing.PositionedRayTraceConfigurationBuilder> p0) {
        return WorldRays.configured(this, p0);
    }
    @Override public org.bukkit.util.RayTraceResult rayTrace(org.bukkit.Location p0, org.bukkit.util.Vector p1, double p2, org.bukkit.FluidCollisionMode p3, boolean p4, double p5, java.util.function.Predicate<? super org.bukkit.entity.Entity> p6) {
        return rayTrace(p0, p1, p2, p3, p4, p5, p6, null);
    }
    @Override public org.bukkit.util.RayTraceResult rayTrace(io.papermc.paper.math.Position p0, org.bukkit.util.Vector p1, double p2, org.bukkit.FluidCollisionMode p3, boolean p4, double p5, java.util.function.Predicate<? super org.bukkit.entity.Entity> p6, java.util.function.Predicate<? super org.bukkit.block.Block> p7) {
        return WorldRays.combined(this, p0, p1, p2, p3, WorldRays.mode(p4), p5, p6, p7);
    }
    @Override public org.bukkit.util.RayTraceResult rayTraceBlocks(org.bukkit.Location p0, org.bukkit.util.Vector p1, double p2) {
        return rayTraceBlocks(p0, p1, p2, org.bukkit.FluidCollisionMode.NEVER);
    }
    @Override public org.bukkit.util.RayTraceResult rayTraceBlocks(org.bukkit.Location p0, org.bukkit.util.Vector p1, double p2, org.bukkit.FluidCollisionMode p3) {
        return rayTraceBlocks(p0, p1, p2, p3, false);
    }
    @Override public org.bukkit.util.RayTraceResult rayTraceBlocks(org.bukkit.Location p0, org.bukkit.util.Vector p1, double p2, org.bukkit.FluidCollisionMode p3, boolean p4) {
        return rayTraceBlocks(p0, p1, p2, p3, p4, null);
    }
    @Override public org.bukkit.util.RayTraceResult rayTraceBlocks(io.papermc.paper.math.Position p0, org.bukkit.util.Vector p1, double p2, org.bukkit.FluidCollisionMode p3, boolean p4, java.util.function.Predicate<? super org.bukkit.block.Block> p5) {
        return WorldRays.blocks(this, p0, p1, p2, p3, WorldRays.mode(p4), p5, null);
    }
    @Override public org.bukkit.util.RayTraceResult rayTraceEntities(org.bukkit.Location p0, org.bukkit.util.Vector p1, double p2) {
        return rayTraceEntities(p0, p1, p2, 0, null);
    }
    @Override public org.bukkit.util.RayTraceResult rayTraceEntities(org.bukkit.Location p0, org.bukkit.util.Vector p1, double p2, double p3) {
        return rayTraceEntities(p0, p1, p2, p3, null);
    }
    @Override public org.bukkit.util.RayTraceResult rayTraceEntities(org.bukkit.Location p0, org.bukkit.util.Vector p1, double p2, java.util.function.Predicate<? super org.bukkit.entity.Entity> p3) {
        return rayTraceEntities(p0, p1, p2, 0, p3);
    }
    @Override public org.bukkit.util.RayTraceResult rayTraceEntities(org.bukkit.Location p0, org.bukkit.util.Vector p1, double p2, double p3, java.util.function.Predicate<? super org.bukkit.entity.Entity> p4) {
        return WorldRays.entities(this, p0, p1, p2, p3, p4);
    }
    @Override public org.bukkit.util.RayTraceResult rayTraceEntities(io.papermc.paper.math.Position p0, org.bukkit.util.Vector p1, double p2, double p3, java.util.function.Predicate<? super org.bukkit.entity.Entity> p4) {
        return WorldRays.entities(this, p0, p1, p2, p3, p4);
    }
    @Override public boolean refreshChunk(int p0, int p1) {
        throw new UnsupportedOperationException(
                "not implemented: refreshChunk（缺区块重发子系统：native 无区块级重发接口）");
    }
    @Override public boolean regenerateChunk(int p0, int p1) {
        throw new UnsupportedOperationException(
                "not implemented: regenerateChunk（缺区块重新生成子系统：native 无区块生成器）");
    }
    @Override public void removeMetadata(java.lang.String p0, org.bukkit.plugin.Plugin p1) {
        // 真实实现：只移除该插件拥有的元数据（Bukkit MetadataStore 语义）
        synchronized (this.metadata) {
            final java.util.List<org.bukkit.metadata.MetadataValue> values = this.metadata.get(p0);
            if (values == null) {
                return;
            }
            values.removeIf(v -> v != null && v.getOwningPlugin() == p1);
            if (values.isEmpty()) {
                this.metadata.remove(p0);
            }
        }
    }
    @Override public boolean removePluginChunkTicket(int x, int z, org.bukkit.plugin.Plugin plugin) {
        return tickets.remove(x, z, plugin);
    }
    @Override public void removePluginChunkTickets(org.bukkit.plugin.Plugin plugin) {
        tickets.removeAll(plugin);
    }
    @Override public void removeResourcePacks(java.lang.Iterable<java.util.UUID> p0) {
        throw new UnsupportedOperationException(
                "not implemented: removeResourcePacks（缺资源包下发通道：Java 无 resource pack 请求/移除包发送路径）");
    }
    @Override public void removeResourcePacks(net.kyori.adventure.resource.ResourcePackRequestLike p0) {
        throw new UnsupportedOperationException(
                "not implemented: removeResourcePacks（缺资源包下发通道：Java 无 resource pack 请求/移除包发送路径）");
    }
    @Override public void removeResourcePacks(net.kyori.adventure.resource.ResourcePackRequest p0) {
        throw new UnsupportedOperationException(
                "not implemented: removeResourcePacks（缺资源包下发通道：Java 无 resource pack 请求/移除包发送路径）");
    }
    @Override public void removeResourcePacks(java.util.UUID p0, java.util.UUID[] p1) {
        throw new UnsupportedOperationException(
                "not implemented: removeResourcePacks（缺资源包下发通道：Java 无 resource pack 请求/移除包发送路径）");
    }
    @Override public void removeResourcePacks(net.kyori.adventure.resource.ResourcePackInfoLike p0, net.kyori.adventure.resource.ResourcePackInfoLike[] p1) {
        throw new UnsupportedOperationException(
                "not implemented: removeResourcePacks（缺资源包下发通道：Java 无 resource pack 请求/移除包发送路径）");
    }
    @Override public void resetTitle() {
        throw new UnsupportedOperationException(
                "not implemented: resetTitle（缺标题客户端发包通道：Java 无 title/subtitle/actionbar 包发送路径）");
    }
    @Override public void save() {
        saveRegionDirtyChunks();
        saveWorldBorder();
    }
    @Override public void save(boolean full) {
        save();
    }

    public void saveWorldBorder() {
        final McWorldBorder border = worldBorder;
        if (border != null) {
            border.save();
        }
    }
    // World.save() 选择这个世界的存储，主世界也保存改动过的出生点，
    // 再把权威 store 里脏区块（放块/破块/红石/方块刻引擎改过的区块）经
    // worldsave 事务写回落到 .mca（只写脏区块、其余槽位逐字节保留、原子替换）。
    // 与停服清理链用的是同一条 native 路径，不是另一套"写盘"。
    // 失败（MC_WS_ERR_*）抛 IllegalStateException：绝不静默成功让调用者以为已保存。
    private void saveRegionDirtyChunks() {
        final int rc;
        try {
            rc = dimension == 0 && !com.mcchajian.rt.store.StoreView.isAttached()
                    ? NativeBridge.worldSave() : NativeBridge.worldSaveInDimension(dimension);
        } catch (final UnsatisfiedLinkError e) {
            throw new IllegalStateException(
                    "World.save() 不可用：native worldSave 未绑定（当前 JVM 不是宿主运行时）");
        }
        if (rc < 0) {
            throw new IllegalStateException("World.save() 落盘失败 rc=" + rc
                    + "（详见宿主 stderr：[worldsave] World.save() 写回失败）");
        }
    }
    @Override public void sendActionBar(net.kyori.adventure.text.ComponentLike p0) {
        throw new UnsupportedOperationException(
                "not implemented: sendActionBar（缺标题客户端发包通道：Java 无 title/subtitle/actionbar 包发送路径）");
    }
    @Override public void sendActionBar(net.kyori.adventure.text.Component p0) {
        throw new UnsupportedOperationException(
                "not implemented: sendActionBar（缺标题客户端发包通道：Java 无 title/subtitle/actionbar 包发送路径）");
    }
    @Override public void sendGameEvent(org.bukkit.entity.Entity p0, org.bukkit.GameEvent p1, org.bukkit.util.Vector p2) {
        throw new UnsupportedOperationException(
                "not implemented: sendGameEvent（缺 GameEvent 客户端下发通道）");
    }
    @Override public void sendMessage(net.kyori.adventure.text.ComponentLike p0) {
        throw new UnsupportedOperationException(
                "not implemented: sendMessage（缺 Java→客户端发包通道：世界广播需逐玩家下发 SystemChat（0x77 在 C++ 网络层已实现，但 Java 无发包 API；McPlayer.sendMessage 亦 UOE））");
    }
    @Override public void sendMessage(net.kyori.adventure.text.Component p0) {
        throw new UnsupportedOperationException(
                "not implemented: sendMessage（缺 Java→客户端发包通道：世界广播需逐玩家下发 SystemChat（0x77 在 C++ 网络层已实现，但 Java 无发包 API；McPlayer.sendMessage 亦 UOE））");
    }
    @Override public void sendMessage(net.kyori.adventure.chat.SignedMessage p0, net.kyori.adventure.chat.ChatType.Bound p1) {
        throw new UnsupportedOperationException(
                "not implemented: sendMessage（缺 Java→客户端发包通道：世界广播需逐玩家下发 SystemChat（0x77 在 C++ 网络层已实现，但 Java 无发包 API；McPlayer.sendMessage 亦 UOE））");
    }
    @Override public void sendMessage(net.kyori.adventure.identity.Identified p0, net.kyori.adventure.text.ComponentLike p1) {
        throw new UnsupportedOperationException(
                "not implemented: sendMessage（缺 Java→客户端发包通道：世界广播需逐玩家下发 SystemChat（0x77 在 C++ 网络层已实现，但 Java 无发包 API；McPlayer.sendMessage 亦 UOE））");
    }
    @Override public void sendMessage(net.kyori.adventure.identity.Identified p0, net.kyori.adventure.text.Component p1) {
        throw new UnsupportedOperationException(
                "not implemented: sendMessage（缺 Java→客户端发包通道：世界广播需逐玩家下发 SystemChat（0x77 在 C++ 网络层已实现，但 Java 无发包 API；McPlayer.sendMessage 亦 UOE））");
    }
    @Override public void sendMessage(net.kyori.adventure.identity.Identity p0, net.kyori.adventure.text.ComponentLike p1) {
        throw new UnsupportedOperationException(
                "not implemented: sendMessage（缺 Java→客户端发包通道：世界广播需逐玩家下发 SystemChat（0x77 在 C++ 网络层已实现，但 Java 无发包 API；McPlayer.sendMessage 亦 UOE））");
    }
    @Override public void sendMessage(net.kyori.adventure.identity.Identity p0, net.kyori.adventure.text.Component p1) {
        throw new UnsupportedOperationException(
                "not implemented: sendMessage（缺 Java→客户端发包通道：世界广播需逐玩家下发 SystemChat（0x77 在 C++ 网络层已实现，但 Java 无发包 API；McPlayer.sendMessage 亦 UOE））");
    }
    @Override public void sendMessage(net.kyori.adventure.text.Component p0, net.kyori.adventure.audience.MessageType p1) {
        throw new UnsupportedOperationException(
                "not implemented: sendMessage（缺 Java→客户端发包通道：世界广播需逐玩家下发 SystemChat（0x77 在 C++ 网络层已实现，但 Java 无发包 API；McPlayer.sendMessage 亦 UOE））");
    }
    @Override public void sendMessage(net.kyori.adventure.text.Component p0, net.kyori.adventure.chat.ChatType.Bound p1) {
        throw new UnsupportedOperationException(
                "not implemented: sendMessage（缺 Java→客户端发包通道：世界广播需逐玩家下发 SystemChat（0x77 在 C++ 网络层已实现，但 Java 无发包 API；McPlayer.sendMessage 亦 UOE））");
    }
    @Override public void sendMessage(net.kyori.adventure.text.ComponentLike p0, net.kyori.adventure.audience.MessageType p1) {
        throw new UnsupportedOperationException(
                "not implemented: sendMessage（缺 Java→客户端发包通道：世界广播需逐玩家下发 SystemChat（0x77 在 C++ 网络层已实现，但 Java 无发包 API；McPlayer.sendMessage 亦 UOE））");
    }
    @Override public void sendMessage(net.kyori.adventure.text.ComponentLike p0, net.kyori.adventure.chat.ChatType.Bound p1) {
        throw new UnsupportedOperationException(
                "not implemented: sendMessage（缺 Java→客户端发包通道：世界广播需逐玩家下发 SystemChat（0x77 在 C++ 网络层已实现，但 Java 无发包 API；McPlayer.sendMessage 亦 UOE））");
    }
    @Override public void sendMessage(net.kyori.adventure.identity.Identified p0, net.kyori.adventure.text.Component p1, net.kyori.adventure.audience.MessageType p2) {
        throw new UnsupportedOperationException(
                "not implemented: sendMessage（缺 Java→客户端发包通道：世界广播需逐玩家下发 SystemChat（0x77 在 C++ 网络层已实现，但 Java 无发包 API；McPlayer.sendMessage 亦 UOE））");
    }
    @Override public void sendMessage(net.kyori.adventure.identity.Identified p0, net.kyori.adventure.text.ComponentLike p1, net.kyori.adventure.audience.MessageType p2) {
        throw new UnsupportedOperationException(
                "not implemented: sendMessage（缺 Java→客户端发包通道：世界广播需逐玩家下发 SystemChat（0x77 在 C++ 网络层已实现，但 Java 无发包 API；McPlayer.sendMessage 亦 UOE））");
    }
    @Override public void sendMessage(net.kyori.adventure.identity.Identity p0, net.kyori.adventure.text.Component p1, net.kyori.adventure.audience.MessageType p2) {
        throw new UnsupportedOperationException(
                "not implemented: sendMessage（缺 Java→客户端发包通道：世界广播需逐玩家下发 SystemChat（0x77 在 C++ 网络层已实现，但 Java 无发包 API；McPlayer.sendMessage 亦 UOE））");
    }
    @Override public void sendMessage(net.kyori.adventure.identity.Identity p0, net.kyori.adventure.text.ComponentLike p1, net.kyori.adventure.audience.MessageType p2) {
        throw new UnsupportedOperationException(
                "not implemented: sendMessage（缺 Java→客户端发包通道：世界广播需逐玩家下发 SystemChat（0x77 在 C++ 网络层已实现，但 Java 无发包 API；McPlayer.sendMessage 亦 UOE））");
    }
    @Override public void sendPlayerListFooter(net.kyori.adventure.text.ComponentLike p0) {
        throw new UnsupportedOperationException(
                "not implemented: sendPlayerListFooter（缺 PlayerList Header/Footer 客户端下发包）");
    }
    @Override public void sendPlayerListFooter(net.kyori.adventure.text.Component p0) {
        throw new UnsupportedOperationException(
                "not implemented: sendPlayerListFooter（缺 PlayerList Header/Footer 客户端下发包）");
    }
    @Override public void sendPlayerListHeader(net.kyori.adventure.text.ComponentLike p0) {
        throw new UnsupportedOperationException(
                "not implemented: sendPlayerListHeader（缺 PlayerList Header/Footer 客户端下发包）");
    }
    @Override public void sendPlayerListHeader(net.kyori.adventure.text.Component p0) {
        throw new UnsupportedOperationException(
                "not implemented: sendPlayerListHeader（缺 PlayerList Header/Footer 客户端下发包）");
    }
    @Override public void sendPlayerListHeaderAndFooter(net.kyori.adventure.text.Component p0, net.kyori.adventure.text.Component p1) {
        throw new UnsupportedOperationException(
                "not implemented: sendPlayerListHeaderAndFooter（缺 PlayerList Header/Footer 客户端下发包）");
    }
    @Override public void sendPlayerListHeaderAndFooter(net.kyori.adventure.text.ComponentLike p0, net.kyori.adventure.text.ComponentLike p1) {
        throw new UnsupportedOperationException(
                "not implemented: sendPlayerListHeaderAndFooter（缺 PlayerList Header/Footer 客户端下发包）");
    }
    @Override public void sendPluginMessage(org.bukkit.plugin.Plugin p0, java.lang.String p1, byte[] p2) {
        throw new UnsupportedOperationException(
                "not implemented: sendPluginMessage（World 不是插件消息通道载体（与 CraftBukkit 一致：CraftWorld.sendPluginMessage 亦抛 UOE）；通道能力在 Player/Server 侧）");
    }
    @Override public void sendResourcePacks(net.kyori.adventure.resource.ResourcePackRequestLike p0) {
        throw new UnsupportedOperationException(
                "not implemented: sendResourcePacks（缺资源包下发通道：Java 无 resource pack 请求/移除包发送路径）");
    }
    @Override public void sendResourcePacks(net.kyori.adventure.resource.ResourcePackRequest p0) {
        throw new UnsupportedOperationException(
                "not implemented: sendResourcePacks（缺资源包下发通道：Java 无 resource pack 请求/移除包发送路径）");
    }
    @Override public void sendResourcePacks(net.kyori.adventure.resource.ResourcePackInfoLike p0, net.kyori.adventure.resource.ResourcePackInfoLike[] p1) {
        throw new UnsupportedOperationException(
                "not implemented: sendResourcePacks（缺资源包下发通道：Java 无 resource pack 请求/移除包发送路径）");
    }
    @Override public <T> void sendTitlePart(net.kyori.adventure.title.TitlePart<T> p0, T p1) {
        throw new UnsupportedOperationException(
                "not implemented: sendTitlePart（缺标题客户端发包通道：Java 无 title/subtitle/actionbar 包发送路径）");
    }
    @Override public void setAmbientSpawnLimit(int p0) {
        throw new UnsupportedOperationException(
                "not implemented: setAmbientSpawnLimit（缺刷怪配置源：server.properties 未解析，native 无刷怪限流/调度状态；静默成功会伪装「已生效」）");
    }
    @Override public void setAnimalSpawnLimit(int p0) {
        throw new UnsupportedOperationException(
                "not implemented: setAnimalSpawnLimit（缺刷怪配置源：server.properties 未解析，native 无刷怪限流/调度状态；静默成功会伪装「已生效」）");
    }
    @Override public void setAutoSave(boolean p0) {
        throw new UnsupportedOperationException(
                "not implemented: setAutoSave（缺服务器配置源（server.properties / Paper 配置未解析）+ native 无对应状态；静默成功会伪装「已生效」）");
    }
    @Override public void setBiome(org.bukkit.Location pos, org.bukkit.block.Biome value) {
        setBiome(pos.getBlockX(), pos.getBlockY(), pos.getBlockZ(), value);
    }
    @Override public void setBiome(int x, int z, org.bukkit.block.Biome value) {
        changeBiome(x, getMinHeight(), getMaxHeight() - 1, z, value);
    }
    @Override public void setBiome(int x, int y, int z, org.bukkit.block.Biome value) {
        if (y < getMinHeight() || y >= getMaxHeight()) throw new IllegalArgumentException("Biome height " + y);
        changeBiome(x, y, y, z, value);
    }

    private void changeBiome(int x, int minY, int maxY, int z, org.bukkit.block.Biome biome) {
        java.util.Objects.requireNonNull(biome, "biome");
        final int wire = NativeBridge.worldBiomeWireId(biome.getKey().toString());
        if (wire < 0) throw new IllegalArgumentException("Unknown biome " + biome.getKey());
        if (!isChunkLoaded(x >> 4, z >> 4)) loadChunk(x >> 4, z >> 4);
        // The storage and network biome lattice is 4 x 4 x 4, including
        // negative coordinates. Use floor alignment on both inclusive ends.
        final int rc = NativeBridge.worldFillBiomeInDimension(dimension,
                x & ~3, minY & ~3, z & ~3, x & ~3, maxY & ~3, z & ~3, new int[]{wire}, null, null);
        if (rc != 0) throw new IllegalStateException("Cannot set biome in " + getName() + ", status " + rc);
    }
    @Override public void setBlockData(org.bukkit.Location p0, org.bukkit.block.data.BlockData p1) {
        // 真实实现：委托 McBlock.setBlockData（state 落到 store/WorldView + BlockPlaceEvent）
        if (p0 == null) {
            throw new java.lang.IllegalArgumentException("location cannot be null");
        }
        getBlockAt(p0).setBlockData(p1);
    }
    @Override public void setBlockData(int p0, int p1, int p2, org.bukkit.block.data.BlockData p3) {
        // 真实实现：委托 McBlock.setBlockData
        getBlockAt(p0, p1, p2).setBlockData(p3);
    }
    @Override public void setChunkForceLoaded(int x, int z, boolean forced) {
        tickets.force(x, z, forced);
    }
    @Override public void setClearWeatherDuration(int p0) {
        liveWeather().duration(this, 0, p0);
    }
    @Override public void setDifficulty(org.bukkit.Difficulty difficulty) {
        java.util.Objects.requireNonNull(difficulty, "difficulty");
        try {
            com.mcchajian.rt.NativeBridge.worldSetDifficulty(difficulty.getValue());
        } catch (UnsatisfiedLinkError unbound) {
            throw new UnsupportedOperationException("World difficulty requires a running host", unbound);
        }
    }
    private boolean skippingTime;

    @Override public void setFullTime(final long target) {
        applyTime(target, org.bukkit.event.world.TimeSkipEvent.SkipReason.CUSTOM);
    }

    /** Command, plugin, and night-skip writes share one event and one clock. */
    public boolean applyTime(long target, org.bukkit.event.world.TimeSkipEvent.SkipReason reason) {
        var manager = BukkitBridge.pluginManager();
        if (manager != null && org.bukkit.event.world.TimeSkipEvent.getHandlerList()
                .getRegisteredListeners().length != 0) {
            if (!org.bukkit.Bukkit.isPrimaryThread()) throw new IllegalStateException("Time changes require the primary thread");
            if (skippingTime) return false;
            long old = getFullTime();
            var event = new org.bukkit.event.world.TimeSkipEvent(this, reason, Math.subtractExact(target, old));
            skippingTime = true;
            try {
                manager.call(event);
            } finally {
                skippingTime = false;
            }
            if (event.isCancelled() || getFullTime() != old) return false;
            target = Math.addExact(old, event.getSkipAmount());
        }
        storeFullTime(target);
        return true;
    }

    private void storeFullTime(final long p0) {
        // Bukkit 语义：World#setFullTime(long) → CraftWorld.setFullTime →
        // ServerLevel.setDayTime：**只写总 dayTime**（= getFullTime 的数据源），
        // 原版 gameTime（NBT `Time`）绝不被改写。
        // P17：写进宿主 mc_worldtime 状态机 → 下一 tick 广播 Set Time(0x6F)。
        if (worldtimeNative()) {
            com.mcchajian.rt.NativeBridge.worldtimeSetFullTime(p0);
            return;
        }
        this.fallbackFullTime = p0;
        this.fallbackDayTime = java.lang.Math.floorMod(p0, 24000L);
    }
    @Override public <T> boolean setGameRule(GameRule<T> rule, T value) {
        var entry = McGameRule.require(rule);
        return writeGameRule(entry, entry.toStorage(value));
    }

    @Override public boolean setGameRuleValue(String name, String value) {
        GameRule<?> rule = GameRuleBindings.find(name);
        return rule != null && writeGameRule(rule, GameRuleBindings.toStorage(rule, value));
    }

    private boolean writeGameRule(GameRule<?> rule, String text) {
        if (text == null || !GameRuleBindings.writable(rule)) return false;
        String id = rule.getKey().getKey();
        if (GameRuleBindings.isSimulationRule(id)) return GameRuleBindings.setLiveValue(id, text);
        // The legacy fire booleans have already been projected to an integer radius.
        if (!"true".equals(text) && !"false".equals(text)) {
            int value = Integer.parseInt(text);
            if (!GameRuleBindings.valid(id, value)) return false;
            if ("max_block_modifications".equals(id)) {
                liveGameRuleOverrides.put(id, text);
                mirrorMaxBlockModificationsToNative(value);
                return true;
            }
            if (!worldplayNative()) return false;
            return switch (id) {
                case "fire_spread_radius_around_player" -> NativeBridge.worldplaySetFireSpreadRadius(value);
                case "random_tick_speed" -> NativeBridge.worldplaySetRandomTickSpeed(value);
                default -> false;
            };
        }
        boolean enabled = Boolean.parseBoolean(text);
        switch (id) {
            case "advance_time", "advance_weather" -> {
                if (!worldtimeNative()) return false;
                if ("advance_time".equals(id)) NativeBridge.worldtimeSetAdvanceTime(enabled);
                else NativeBridge.worldtimeSetWeatherCycle(enabled);
            }
            case "spawn_mobs", "mob_drops" -> {
                if (!mobsNative()) return false;
                if ("spawn_mobs".equals(id)) NativeBridge.mobsSetNaturalSpawning(enabled);
                else NativeBridge.mobsSetLootEnabled(enabled);
            }
            case "pvp", "block_drops" -> {
                if (!acceptorNative()) return false;
                if ("pvp".equals(id)) NativeBridge.worldSetPvp(enabled);
                else NativeBridge.worldSetDoTileDrops(enabled);
            }
            case "natural_health_regeneration" -> {
                naturalRegeneration = enabled;
                try {
                    NativeBridge.mirrorNaturalRegeneration(enabled);
                } catch (UnsatisfiedLinkError unbound) {
                    // The pure Java food simulation still observes the same value.
                }
            }
            case "keep_inventory" -> PlayerDeathHandler.setKeepInventory(enabled);
            case "immediate_respawn" -> PlayerDeathHandler.setImmediateRespawn(enabled);
            default -> { return false; }
        }
        return true;
    }

    @Override public void setHardcore(boolean p0) {
        throw new UnsupportedOperationException(
                "not implemented: setHardcore（缺服务器配置源：hardcore 是服务器级配置（server.properties），native 无该状态；静默成功会伪装「已生效」）");
    }
    @Override public void setKeepSpawnInMemory(boolean p0) {
        throw new UnsupportedOperationException(
                "not implemented: setKeepSpawnInMemory（缺服务器配置源（server.properties / Paper 配置未解析）+ native 无对应状态；静默成功会伪装「已生效」）");
    }
    @Override public void setMetadata(java.lang.String p0, org.bukkit.metadata.MetadataValue p1) {
        // 真实实现：写入世界级元数据表（同 key 追加，与 McEntity.setMetadata 同语义）
        if (p0 == null || p1 == null) {
            throw new java.lang.IllegalArgumentException("setMetadata: key/value 不能为 null");
        }
        synchronized (this.metadata) {
            this.metadata.computeIfAbsent(p0, k -> new java.util.ArrayList<>()).add(p1);
        }
    }
    @Override public void setMonsterSpawnLimit(int p0) {
        throw new UnsupportedOperationException(
                "not implemented: setMonsterSpawnLimit（缺刷怪配置源：server.properties 未解析，native 无刷怪限流/调度状态；静默成功会伪装「已生效」）");
    }
    @Override public void setNoTickViewDistance(int p0) {
        throw new UnsupportedOperationException(
                "not implemented: setNoTickViewDistance（缺服务器配置源（server.properties / Paper 配置未解析）+ native 无对应状态；静默成功会伪装「已生效」）");
    }
    @Override public void setPVP(boolean p0) {
        throw new UnsupportedOperationException(
                "not implemented: setPVP（缺服务器配置源（server.properties / Paper 配置未解析）+ native 无对应状态；静默成功会伪装「已生效」）");
    }
    @Override public void setSendViewDistance(int p0) {
        throw new UnsupportedOperationException(
                "not implemented: setSendViewDistance（缺服务器配置源（server.properties / Paper 配置未解析）+ native 无对应状态；静默成功会伪装「已生效」）");
    }
    @Override public void setSimulationDistance(int p0) {
        throw new UnsupportedOperationException(
                "not implemented: setSimulationDistance（缺服务器配置源（server.properties / Paper 配置未解析）+ native 无对应状态；静默成功会伪装「已生效」）");
    }
    @Override public void setSpawnFlags(boolean p0, boolean p1) {
        throw new UnsupportedOperationException(
                "not implemented: setSpawnFlags（缺服务器配置源（server.properties / Paper 配置未解析）+ native 无对应状态；静默成功会伪装「已生效」）");
    }
    @Override public void setSpawnLimit(org.bukkit.entity.SpawnCategory p0, int p1) {
        throw new UnsupportedOperationException(
                "not implemented: setSpawnLimit（缺刷怪配置源：server.properties 未解析，native 无刷怪限流/调度状态；静默成功会伪装「已生效」）");
    }
    @Override public boolean setSpawnLocation(org.bukkit.Location location) {
        if (location == null || location.getWorld() != this) {
            throw new IllegalArgumentException("Spawn location must belong to this world");
        }
        // The host currently has one persistent server spawn (overworld).
        if (dimension != 0) return false;
        if (!Double.isFinite(location.getX()) || !Double.isFinite(location.getY())
                || !Double.isFinite(location.getZ())) return false;
        try {
            return com.mcchajian.rt.NativeBridge.worldSetSpawn(location.getBlockX(),
                    location.getBlockY(), location.getBlockZ(), location.getYaw(), location.getPitch());
        } catch (UnsatisfiedLinkError unbound) {
            throw new IllegalStateException("World spawn JNI is unavailable", unbound);
        }
    }
    @Override public boolean setSpawnLocation(int x, int y, int z) {
        return setSpawnLocation(x, y, z, 0.0f);
    }
    @Override public boolean setSpawnLocation(int x, int y, int z, float yaw) {
        return setSpawnLocation(new org.bukkit.Location(this, x, y, z, yaw, 0.0f));
    }
    @Override public void setStorm(boolean p0) {
        liveWeather().storm(this, p0);
    }
    @Override public void setThunderDuration(int p0) {
        liveWeather().duration(this, 2, p0);
    }
    @Override public void setThundering(boolean p0) {
        liveWeather().thunder(this, p0);
    }
    @Override public void setTicksPerAmbientSpawns(int p0) {
        throw new UnsupportedOperationException(
                "not implemented: setTicksPerAmbientSpawns（缺刷怪配置源：server.properties 未解析，native 无刷怪限流/调度状态；静默成功会伪装「已生效」）");
    }
    @Override public void setTicksPerAnimalSpawns(int p0) {
        throw new UnsupportedOperationException(
                "not implemented: setTicksPerAnimalSpawns（缺刷怪配置源：server.properties 未解析，native 无刷怪限流/调度状态；静默成功会伪装「已生效」）");
    }
    @Override public void setTicksPerMonsterSpawns(int p0) {
        throw new UnsupportedOperationException(
                "not implemented: setTicksPerMonsterSpawns（缺刷怪配置源：server.properties 未解析，native 无刷怪限流/调度状态；静默成功会伪装「已生效」）");
    }
    @Override public void setTicksPerSpawns(org.bukkit.entity.SpawnCategory p0, int p1) {
        throw new UnsupportedOperationException(
                "not implemented: setTicksPerSpawns（缺刷怪配置源：server.properties 未解析，native 无刷怪限流/调度状态；静默成功会伪装「已生效」）");
    }
    @Override public void setTicksPerWaterAmbientSpawns(int p0) {
        throw new UnsupportedOperationException(
                "not implemented: setTicksPerWaterAmbientSpawns（缺刷怪配置源：server.properties 未解析，native 无刷怪限流/调度状态；静默成功会伪装「已生效」）");
    }
    @Override public void setTicksPerWaterSpawns(int p0) {
        throw new UnsupportedOperationException(
                "not implemented: setTicksPerWaterSpawns（缺刷怪配置源：server.properties 未解析，native 无刷怪限流/调度状态；静默成功会伪装「已生效」）");
    }
    @Override public void setTicksPerWaterUndergroundCreatureSpawns(int p0) {
        throw new UnsupportedOperationException(
                "not implemented: setTicksPerWaterUndergroundCreatureSpawns（缺刷怪配置源：server.properties 未解析，native 无刷怪限流/调度状态；静默成功会伪装「已生效」）");
    }
    @Override public void setTime(final long p0) {
        // setTime advances to the requested phase without rewinding the day.
        final long full = getFullTime();
        final long delta = Math.floorMod(p0 % 24000L - full % 24000L, 24000L);
        setFullTime(Math.addExact(full, delta));
    }
    @Override public void setType(org.bukkit.Location p0, org.bukkit.Material p1) {
        // 真实实现：委托 McBlock.setType —— 写 store/WorldView 并派发 BlockPlaceEvent，
        // 与 Bukkit World.setType 语义一致（CraftWorld 同样是 getBlockAt(...).setType(...)）。
        if (p0 == null) {
            throw new java.lang.IllegalArgumentException("location cannot be null");
        }
        getBlockAt(p0).setType(p1);
    }
    @Override public void setType(int p0, int p1, int p2, org.bukkit.Material p3) {
        // 真实实现：委托 McBlock.setType（真实方块写入 + BlockPlaceEvent）
        getBlockAt(p0, p1, p2).setType(p3);
    }
    @Override public void setViewDistance(int p0) {
        throw new UnsupportedOperationException(
                "not implemented: setViewDistance（缺服务器配置源（server.properties / Paper 配置未解析）+ native 无对应状态；静默成功会伪装「已生效」）");
    }
    @Override public void setVoidDamageAmount(float p0) {
        throw new UnsupportedOperationException(
                "not implemented: setVoidDamageAmount（缺 Paper 世界配置源：全仓无 PaperWorldConfig 解析；静默成功会伪装「已生效」）");
    }
    @Override public void setVoidDamageEnabled(boolean p0) {
        throw new UnsupportedOperationException(
                "not implemented: setVoidDamageEnabled（缺 Paper 世界配置源：全仓无 PaperWorldConfig 解析；静默成功会伪装「已生效」）");
    }
    @Override public void setVoidDamageMinBuildHeightOffset(double p0) {
        throw new UnsupportedOperationException(
                "not implemented: setVoidDamageMinBuildHeightOffset（缺 Paper 世界配置源：全仓无 PaperWorldConfig 解析；静默成功会伪装「已生效」）");
    }
    @Override public void setWaterAmbientSpawnLimit(int p0) {
        throw new UnsupportedOperationException(
                "not implemented: setWaterAmbientSpawnLimit（缺刷怪配置源：server.properties 未解析，native 无刷怪限流/调度状态；静默成功会伪装「已生效」）");
    }
    @Override public void setWaterAnimalSpawnLimit(int p0) {
        throw new UnsupportedOperationException(
                "not implemented: setWaterAnimalSpawnLimit（缺刷怪配置源：server.properties 未解析，native 无刷怪限流/调度状态；静默成功会伪装「已生效」）");
    }
    @Override public void setWaterUndergroundCreatureSpawnLimit(int p0) {
        throw new UnsupportedOperationException(
                "not implemented: setWaterUndergroundCreatureSpawnLimit（缺刷怪配置源：server.properties 未解析，native 无刷怪限流/调度状态；静默成功会伪装「已生效」）");
    }
    @Override public void setWeatherDuration(int p0) {
        liveWeather().duration(this, 1, p0);
    }
    @Override public void showBossBar(net.kyori.adventure.bossbar.BossBar p0) {
        throw new UnsupportedOperationException(
                "not implemented: showBossBar（缺 BossBar 子系统与 BossEvent 网络下发：C++ 无 BossBar 状态，Java 无存储/发包）");
    }
    @Override public void showDialog(net.kyori.adventure.dialog.DialogLike p0) {
        throw new UnsupportedOperationException(
                "not implemented: showDialog（缺 Dialog 客户端下发通道：Paper Dialog 包未实现）");
    }
    @Override public void showTitle(net.kyori.adventure.title.Title p0) {
        throw new UnsupportedOperationException(
                "not implemented: showTitle（缺标题客户端发包通道：Java 无 title/subtitle/actionbar 包发送路径）");
    }
    @Override public <T extends org.bukkit.entity.Entity> T spawn(org.bukkit.Location p0, java.lang.Class<T> p1) throws java.lang.IllegalArgumentException {
        throw new UnsupportedOperationException(
                "not implemented: spawn（缺实体生成网络下发：C++ 实体池可分配槽，但 Add Entity(0x01) 未实现（L-P0-01），spawn 出的实体客户端不可见；且无逐类型工厂/尺寸表）");
    }
    @Override public <T extends org.bukkit.entity.Entity> T spawn(org.bukkit.Location p0, java.lang.Class<T> p1, org.bukkit.event.entity.CreatureSpawnEvent.SpawnReason p2) throws java.lang.IllegalArgumentException {
        throw new UnsupportedOperationException(
                "not implemented: spawn（缺实体生成网络下发：C++ 实体池可分配槽，但 Add Entity(0x01) 未实现（L-P0-01），spawn 出的实体客户端不可见；且无逐类型工厂/尺寸表）");
    }
    @Override public <T extends org.bukkit.entity.Entity> T spawn(org.bukkit.Location p0, java.lang.Class<T> p1, java.util.function.Consumer<? super T> p2) throws java.lang.IllegalArgumentException {
        throw new UnsupportedOperationException(
                "not implemented: spawn（缺实体生成网络下发：C++ 实体池可分配槽，但 Add Entity(0x01) 未实现（L-P0-01），spawn 出的实体客户端不可见；且无逐类型工厂/尺寸表）");
    }
    @Override public <T extends org.bukkit.entity.Entity> T spawn(org.bukkit.Location p0, java.lang.Class<T> p1, boolean p2, java.util.function.Consumer<? super T> p3) throws java.lang.IllegalArgumentException {
        throw new UnsupportedOperationException(
                "not implemented: spawn（缺实体生成网络下发：C++ 实体池可分配槽，但 Add Entity(0x01) 未实现（L-P0-01），spawn 出的实体客户端不可见；且无逐类型工厂/尺寸表）");
    }
    @Override public <T extends org.bukkit.entity.Entity> T spawn(org.bukkit.Location p0, java.lang.Class<T> p1, org.bukkit.event.entity.CreatureSpawnEvent.SpawnReason p2, java.util.function.Consumer<? super T> p3) throws java.lang.IllegalArgumentException {
        throw new UnsupportedOperationException(
                "not implemented: spawn（缺实体生成网络下发：C++ 实体池可分配槽，但 Add Entity(0x01) 未实现（L-P0-01），spawn 出的实体客户端不可见；且无逐类型工厂/尺寸表）");
    }
    @Override public <T extends org.bukkit.entity.Entity> T spawn(org.bukkit.Location p0, java.lang.Class<T> p1, java.util.function.Consumer<? super T> p2, org.bukkit.event.entity.CreatureSpawnEvent.SpawnReason p3) throws java.lang.IllegalArgumentException {
        throw new UnsupportedOperationException(
                "not implemented: spawn（缺实体生成网络下发：C++ 实体池可分配槽，但 Add Entity(0x01) 未实现（L-P0-01），spawn 出的实体客户端不可见；且无逐类型工厂/尺寸表）");
    }
    @Override public <T extends org.bukkit.entity.LivingEntity> T spawn(org.bukkit.Location p0, java.lang.Class<T> p1, org.bukkit.event.entity.CreatureSpawnEvent.SpawnReason p2, boolean p3, java.util.function.Consumer<? super T> p4) throws java.lang.IllegalArgumentException {
        throw new UnsupportedOperationException(
                "not implemented: spawn（缺实体生成网络下发：C++ 实体池可分配槽，但 Add Entity(0x01) 未实现（L-P0-01），spawn 出的实体客户端不可见；且无逐类型工厂/尺寸表）");
    }
    @Override public org.bukkit.entity.Arrow spawnArrow(org.bukkit.Location p0, org.bukkit.util.Vector p1, float p2, float p3) {
        throw new UnsupportedOperationException(
                "not implemented: spawnArrow（缺实体生成网络下发：C++ 实体池可分配槽，但 Add Entity(0x01) 未实现（L-P0-01），spawn 出的实体客户端不可见；且无逐类型工厂/尺寸表）");
    }
    @Override public <T extends org.bukkit.entity.AbstractArrow> T spawnArrow(org.bukkit.Location p0, org.bukkit.util.Vector p1, float p2, float p3, java.lang.Class<T> p4) {
        throw new UnsupportedOperationException(
                "not implemented: spawnArrow（缺实体生成网络下发：C++ 实体池可分配槽，但 Add Entity(0x01) 未实现（L-P0-01），spawn 出的实体客户端不可见；且无逐类型工厂/尺寸表）");
    }
    @Override public org.bukkit.entity.Entity spawnEntity(org.bukkit.Location p0, org.bukkit.entity.EntityType p1) {
        throw new UnsupportedOperationException(
                "not implemented: spawnEntity（缺实体生成网络下发：C++ 实体池可分配槽，但 Add Entity(0x01) 未实现（L-P0-01），spawn 出的实体客户端不可见；且无逐类型工厂/尺寸表）");
    }
    @Override public org.bukkit.entity.Entity spawnEntity(org.bukkit.Location p0, org.bukkit.entity.EntityType p1, boolean p2) {
        throw new UnsupportedOperationException(
                "not implemented: spawnEntity（缺实体生成网络下发：C++ 实体池可分配槽，但 Add Entity(0x01) 未实现（L-P0-01），spawn 出的实体客户端不可见；且无逐类型工厂/尺寸表）");
    }
    @Override public org.bukkit.entity.Entity spawnEntity(org.bukkit.Location p0, org.bukkit.entity.EntityType p1, org.bukkit.event.entity.CreatureSpawnEvent.SpawnReason p2) {
        throw new UnsupportedOperationException(
                "not implemented: spawnEntity（缺实体生成网络下发：C++ 实体池可分配槽，但 Add Entity(0x01) 未实现（L-P0-01），spawn 出的实体客户端不可见；且无逐类型工厂/尺寸表）");
    }
    @Override public org.bukkit.entity.Entity spawnEntity(org.bukkit.Location p0, org.bukkit.entity.EntityType p1, org.bukkit.event.entity.CreatureSpawnEvent.SpawnReason p2, java.util.function.Consumer<? super org.bukkit.entity.Entity> p3) {
        throw new UnsupportedOperationException(
                "not implemented: spawnEntity（缺实体生成网络下发：C++ 实体池可分配槽，但 Add Entity(0x01) 未实现（L-P0-01），spawn 出的实体客户端不可见；且无逐类型工厂/尺寸表）");
    }
    @Override public org.bukkit.entity.FallingBlock spawnFallingBlock(org.bukkit.Location p0, org.bukkit.material.MaterialData p1) throws java.lang.IllegalArgumentException {
        throw new UnsupportedOperationException(
                "not implemented: spawnFallingBlock（缺实体生成网络下发：C++ 实体池可分配槽，但 Add Entity(0x01) 未实现（L-P0-01），spawn 出的实体客户端不可见；且无逐类型工厂/尺寸表）");
    }
    @Override public org.bukkit.entity.FallingBlock spawnFallingBlock(org.bukkit.Location p0, org.bukkit.block.data.BlockData p1) throws java.lang.IllegalArgumentException {
        throw new UnsupportedOperationException(
                "not implemented: spawnFallingBlock（缺实体生成网络下发：C++ 实体池可分配槽，但 Add Entity(0x01) 未实现（L-P0-01），spawn 出的实体客户端不可见；且无逐类型工厂/尺寸表）");
    }
    @Override public org.bukkit.entity.FallingBlock spawnFallingBlock(org.bukkit.Location p0, org.bukkit.Material p1, byte p2) throws java.lang.IllegalArgumentException {
        throw new UnsupportedOperationException(
                "not implemented: spawnFallingBlock（缺实体生成网络下发：C++ 实体池可分配槽，但 Add Entity(0x01) 未实现（L-P0-01），spawn 出的实体客户端不可见；且无逐类型工厂/尺寸表）");
    }
    @Override public void spawnParticle(org.bukkit.Particle p0, org.bukkit.Location p1, int p2) {
        WorldEffects.spawn(this, null, null, null, p0, p1,
                p2, 0.0, 0.0, 0.0, 1.0, null, false);
    }
    @Override public <T> void spawnParticle(org.bukkit.Particle p0, org.bukkit.Location p1, int p2, T p3) {
        WorldEffects.spawn(this, null, null, null, p0, p1,
                p2, 0.0, 0.0, 0.0, 1.0, p3, false);
    }
    @Override public void spawnParticle(org.bukkit.Particle p0, double p1, double p2, double p3, int p4) {
        WorldEffects.spawn(this, null, null, null, p0, new org.bukkit.Location(this, p1, p2, p3),
                p4, 0.0, 0.0, 0.0, 1.0, null, false);
    }
    @Override public void spawnParticle(org.bukkit.Particle p0, org.bukkit.Location p1, int p2, double p3, double p4, double p5) {
        WorldEffects.spawn(this, null, null, null, p0, p1,
                p2, p3, p4, p5, 1.0, null, false);
    }
    @Override public <T> void spawnParticle(org.bukkit.Particle p0, double p1, double p2, double p3, int p4, T p5) {
        WorldEffects.spawn(this, null, null, null, p0, new org.bukkit.Location(this, p1, p2, p3),
                p4, 0.0, 0.0, 0.0, 1.0, p5, false);
    }
    @Override public <T> void spawnParticle(org.bukkit.Particle p0, org.bukkit.Location p1, int p2, double p3, double p4, double p5, T p6) {
        WorldEffects.spawn(this, null, null, null, p0, p1,
                p2, p3, p4, p5, 1.0, p6, false);
    }
    @Override public void spawnParticle(org.bukkit.Particle p0, org.bukkit.Location p1, int p2, double p3, double p4, double p5, double p6) {
        WorldEffects.spawn(this, null, null, null, p0, p1,
                p2, p3, p4, p5, p6, null, false);
    }
    @Override public <T> void spawnParticle(org.bukkit.Particle p0, org.bukkit.Location p1, int p2, double p3, double p4, double p5, double p6, T p7) {
        WorldEffects.spawn(this, null, null, null, p0, p1,
                p2, p3, p4, p5, p6, p7, false);
    }
    @Override public void spawnParticle(org.bukkit.Particle p0, double p1, double p2, double p3, int p4, double p5, double p6, double p7) {
        WorldEffects.spawn(this, null, null, null, p0, new org.bukkit.Location(this, p1, p2, p3),
                p4, p5, p6, p7, 1.0, null, false);
    }
    @Override public <T> void spawnParticle(org.bukkit.Particle p0, org.bukkit.Location p1, int p2, double p3, double p4, double p5, double p6, T p7, boolean p8) {
        WorldEffects.spawn(this, null, null, null, p0, p1,
                p2, p3, p4, p5, p6, p7, p8);
    }
    @Override public <T> void spawnParticle(org.bukkit.Particle p0, double p1, double p2, double p3, int p4, double p5, double p6, double p7, T p8) {
        WorldEffects.spawn(this, null, null, null, p0, new org.bukkit.Location(this, p1, p2, p3),
                p4, p5, p6, p7, 1.0, p8, false);
    }
    @Override public void spawnParticle(org.bukkit.Particle p0, double p1, double p2, double p3, int p4, double p5, double p6, double p7, double p8) {
        WorldEffects.spawn(this, null, null, null, p0, new org.bukkit.Location(this, p1, p2, p3),
                p4, p5, p6, p7, p8, null, false);
    }
    @Override public <T> void spawnParticle(org.bukkit.Particle p0, double p1, double p2, double p3, int p4, double p5, double p6, double p7, double p8, T p9) {
        WorldEffects.spawn(this, null, null, null, p0, new org.bukkit.Location(this, p1, p2, p3),
                p4, p5, p6, p7, p8, p9, false);
    }
    @Override public <T> void spawnParticle(org.bukkit.Particle p0, double p1, double p2, double p3, int p4, double p5, double p6, double p7, double p8, T p9, boolean p10) {
        WorldEffects.spawn(this, null, null, null, p0, new org.bukkit.Location(this, p1, p2, p3),
                p4, p5, p6, p7, p8, p9, p10);
    }
    @Override public <T> void spawnParticle(org.bukkit.Particle p0, java.util.List<org.bukkit.entity.Player> p1, org.bukkit.entity.Player p2, double p3, double p4, double p5, int p6, double p7, double p8, double p9, double p10, T p11) {
        WorldEffects.spawn(this, null, p1, p2, p0, new org.bukkit.Location(this, p3, p4, p5),
                p6, p7, p8, p9, p10, p11, false);
    }
    @Override public <T> void spawnParticle(org.bukkit.Particle p0, java.util.List<org.bukkit.entity.Player> p1, org.bukkit.entity.Player p2, double p3, double p4, double p5, int p6, double p7, double p8, double p9, double p10, T p11, boolean p12) {
        WorldEffects.spawn(this, null, p1, p2, p0, new org.bukkit.Location(this, p3, p4, p5),
                p6, p7, p8, p9, p10, p11, p12);
    }
    @Override public org.bukkit.World.Spigot spigot() {
        // 合理空视图：生成壳 org.bukkit.World.Spigot 无任何成员（没有配置 getter 可返回错值），
        // 返回其实例即真实语义；返回 null 只会让插件在调用点 NPE。
        return new org.bukkit.World.Spigot();
    }
    @Override public void stopSound(net.kyori.adventure.sound.SoundStop p0) {
        WorldEffects.stop(this, null, p0);
    }
    @Override public void stopSound(net.kyori.adventure.sound.Sound p0) {
        WorldEffects.stop(this, null, p0.asStop());
    }
    @Override public org.bukkit.entity.LightningStrike strikeLightning(org.bukkit.Location p0) {
        throw new UnsupportedOperationException(
                "not implemented: strikeLightning（缺雷击子系统：无 LightningStrike 实体承载、无雷击伤害/火/音效规则，也无 Add Entity 下发（L-P0-01））");
    }
    @Override public org.bukkit.entity.LightningStrike strikeLightningEffect(org.bukkit.Location p0) {
        throw new UnsupportedOperationException(
                "not implemented: strikeLightningEffect（缺雷击子系统：无 LightningStrike 实体承载、无雷击伤害/火/音效规则，也无 Add Entity 下发（L-P0-01））");
    }
    @Override public boolean unloadChunk(org.bukkit.Chunk p0) {
        throw new UnsupportedOperationException(
                "not implemented: unloadChunk（缺 Chunk 生命周期子系统：返回 false 会伪装「卸载失败」，调用方无法区分）");
    }
    @Override public boolean unloadChunk(int p0, int p1) {
        throw new UnsupportedOperationException(
                "not implemented: unloadChunk（缺 Chunk 生命周期子系统：返回 false 会伪装「卸载失败」，调用方无法区分）");
    }
    @Override public boolean unloadChunk(int p0, int p1, boolean p2) {
        throw new UnsupportedOperationException(
                "not implemented: unloadChunk（缺 Chunk 生命周期子系统：返回 false 会伪装「卸载失败」，调用方无法区分）");
    }
    @Override public boolean unloadChunkRequest(int p0, int p1) {
        throw new UnsupportedOperationException(
                "not implemented: unloadChunkRequest（缺 Chunk 生命周期子系统：返回 false 会伪装「卸载失败」，调用方无法区分）");
    }

    // ==================================================================
    // Task-121：真实实现的私有辅助（全部 0 JNI；数据来自 store 视图 + C++ 实体池）
    // ==================================================================

    /**
     * 世界目录（level.dat 的父目录）。
     *
     * <p>真实数据源：宿主导出的 {@code MCCHAJIAN_LEVEL_DAT}（native {@code main.cpp} 在
     * {@code --store-attach}/{@code --load-world} 且 {@code <world>/level.dat} 存在时导出）。
     * 未配置或文件不可读时抛 UOE（写明缺什么），绝不返回 {@code null} 让调用方 NPE。
     */
    private java.io.File worldFolder(final String method) {
        final String path = LevelDat.configuredPath();
        if (path == null || LevelDat.snapshot() == null) {
            throw new UnsupportedOperationException("not implemented: " + method
                    + "（缺世界目录：宿主未导出 level.dat 路径或文件不可读；宿主在 "
                    + "--store-attach/--load-world 且 <world>/level.dat 存在时会导出 "
                    + "MCCHAJIAN_LEVEL_DAT，也可用 -Dmcchajian.levelDat=... 指定）");
        }
        final var root = new java.io.File(path).getParentFile();
        return dimension == 0 ? root : new java.io.File(root, dimension == 1 ? "DIM-1" : "DIM1");
    }

    /** 边界持久化设置（{@link McWorldBorder} 构造时读一次；{@code null} = 用 vanilla 默认值）。 */
    static double[] levelDatBorderSettings() {
        return LevelDat.border();
    }

    /** 读 (x,y,z) 的真实 state：store 挂载优先，否则 64³ WorldView（与 getBlockData 同源）。 */
    int stateAt(final int x, final int y, final int z) {
        if (dimension != 0) return Math.max(0, NativeBridge.worldStateInDimension(dimension, x, y, z));
        return com.mcchajian.rt.store.StoreView.isAttached()
                ? com.mcchajian.rt.store.StoreView.getState(x, y, z)
                : com.mcchajian.rt.WorldView.rawState(x, y, z);
    }

    /** Use the same entity bounds for nearby and ray queries. */
    private java.util.List<org.bukkit.entity.Entity> nearbyBox(final org.bukkit.Location loc,
            final double dx, final double dy, final double dz,
            final java.util.function.Predicate<? super org.bukkit.entity.Entity> filter) {
        if (loc == null || (loc.getWorld() != null && loc.getWorld() != this)) {
            return new java.util.ArrayList<>();
        }
        return nearbyBounds(new org.bukkit.util.BoundingBox(
                loc.getX() - dx, loc.getY() - dy, loc.getZ() - dz,
                loc.getX() + dx, loc.getY() + dy, loc.getZ() + dz), filter);
    }

    private java.util.List<org.bukkit.entity.Entity> nearbyBounds(final org.bukkit.util.BoundingBox box,
            final java.util.function.Predicate<? super org.bukkit.entity.Entity> filter) {
        final java.util.List<org.bukkit.entity.Entity> out = new java.util.ArrayList<>();
        if (box == null) {
            return out;
        }
        for (final org.bukkit.entity.Entity e : getEntities()) {
            if (!e.isValid() || !box.overlaps(e.getBoundingBox())) continue;
            if (filter != null && !filter.test(e)) {
                continue;
            }
            out.add(e);
        }
        return out;
    }

    /** 从已筛出的实体列表按类型 / 谓词收敛（{@code type == null} = 不过滤类型）。 */
    @SuppressWarnings("unchecked")
    private static <T extends org.bukkit.entity.Entity> java.util.Collection<T> typedFrom(
            final java.lang.Class<? extends T> type,
            final java.util.List<org.bukkit.entity.Entity> found,
            final java.util.function.Predicate<? super T> filter) {
        final java.util.List<T> out = new java.util.ArrayList<>();
        for (final org.bukkit.entity.Entity e : found) {
            if (type != null && !type.isInstance(e)) {
                continue;
            }
            final T t = (T) e;
            if (filter != null && !filter.test(t)) {
                continue;
            }
            out.add(t);
        }
        return out;
    }

    // ================================================================
    //  level.dat 真实数据源（世界时间 / 天气 / 出生点 / 种子）
    //
    //  为什么在 Java 侧读文件：native 侧解析器 mc_leveldat_load()（native/src/world/
    //  leveldat.{h,cpp}）已实现完整 gzip+NBT 解析并有独立自测；但把解析结果送进 JVM
    //  需要新增 JNI 导出 + 宿主 RegisterNatives（native/include/mcchajian/bridge/
    //  natives.h、native/src/host/**），不在本文件写域内。因此这里按"真实数据源、
    //  不返回编造值"的同一口径，直接读同一份 level.dat（gzip NBT）：
    //    - 配了路径（-Dmcchajian.levelDat / MCCHAJIAN_LEVEL_DAT，或
    //      -Dmcchajian.worldDir / MCCHAJIAN_WORLD_DIR + /level.dat）→ 读真实值；
    //    - 未配置或读/解析失败 → getTime/getFullTime/hasStorm/isThundering/getSeed
    //      抛 UOE 说明缺什么（不返回 0/false 冒充数据）；getSpawnLocation 因为
    //      McPlayer 构造器会调用它，回退到 handle-unify-v1 契约既有默认 (0,64,0)。
    //  缓存：按 path + size + mtime 失效，文件未变时不重复解析。
    //  注意：这里读到的是磁盘快照（存档最后保存值），不是每 tick 的实时值；
    //  实时值需要宿主把 native mc_worldtime_* 查询接到 JVM（见交付报告"待接线"）。
    // ================================================================
    /**
     * 运行期 gamerules 持久化（round 145）：启动时从 level.dat 的 {@code game_rules}
     * 恢复 Java 侧运行期规则 {@code keepInventory} / {@code doImmediateRespawn}。
     * 由 {@code Bootstrap.start} 调用；native 侧在宿主启动时同步加载其它规则
     * （pvp/block_drops/mob_drops/spawn_mobs/random_tick_speed/advance_weather/fire_tick）。
     *
     * <p>无 level.dat 路径/读取失败/纯 JVM 时保持默认 {@code false}（不猜）。新式
     * {@code minecraft:keep_inventory} / {@code minecraft:immediate_respawn} 与旧式
     * {@code keepInventory} / {@code doImmediateRespawn} 键均识别（由 LevelDat 快照归一化）。
     */
    public static void initRuntimeGamerulesFromLevelDat() {
        try {
            final LevelDat.Snapshot s = LevelDat.snapshot();
            if (s == null) {
                return;
            }
            final Boolean regen = boolGameRule(s, "naturalhealthregeneration", "naturalregeneration");
            naturalRegeneration = regen == null || regen;
            final Boolean keep = boolGameRule(s, "keepinventory", "keep_inventory");
            if (keep != null) {
                com.mcchajian.rt.player.PlayerDeathHandler.setKeepInventory(
                        keep.booleanValue());
            }
            final Boolean immediate =
                    boolGameRule(s, "immediaterespawn", "doimmediaterespawn");
            if (immediate != null) {
                com.mcchajian.rt.player.PlayerDeathHandler.setImmediateRespawn(
                        immediate.booleanValue());
            }
        } catch (final RuntimeException | LinkageError unavailable) {
            // 缺 level.dat/解析失败/纯 JVM：保持默认 false（不伪造已加载值）。
        }
    }

    private static Boolean boolGameRule(final LevelDat.Snapshot s, final String... keys) {
        for (final String key : keys) {
            final LevelDat.GameRuleVal v = s.gameRules.get(key);
            if (v != null && v.value instanceof Boolean) {
                return (Boolean) v.value;
            }
        }
        return null;
    }

    private static final class LevelDat {

        private static final long NONE = Long.MIN_VALUE;
        private static final Object LOCK = new Object();

        private static boolean cacheValid;
        private static String cachePath;
        private static long cacheSize = -1L;
        private static long cacheMtime = NONE;
        private static Snapshot cache;

        private LevelDat() {
        }

        /** 单条 gamerule：Bukkit camelCase 名 + 原始值（Boolean / Integer / String）。 */
        static final class GameRuleVal {
            final String bukkitName;
            final Object value;

            GameRuleVal(final String bukkitName, final Object value) {
                this.bukkitName = bukkitName;
                this.value = value;
            }
        }

        /**
         * level.dat 的 gamerule 键（{@code minecraft:do_daylight_cycle} / {@code doDaylightCycle}）
         * → Bukkit camelCase 名（{@code doDaylightCycle}）。
         */
        static String bukkitGameRuleName(final String raw) {
            if (raw == null || raw.isEmpty()) {
                return "";
            }
            final String n = raw.startsWith("minecraft:")
                    ? raw.substring("minecraft:".length()) : raw;
            final StringBuilder sb = new StringBuilder(n.length());
            boolean upper = false;
            for (int i = 0; i < n.length(); i++) {
                final char c = n.charAt(i);
                if (c == '_' || c == '-' || c == ' ') {
                    upper = true;
                    continue;
                }
                sb.append(upper ? java.lang.Character.toUpperCase(c) : c);
                upper = false;
            }
            return sb.toString();
        }

        /** gamerule 归一化键：Bukkit camelCase 名再转小写（与 level.dat 键无关地可比）。 */
        static String gameRuleKey(final String name) {
            return bukkitGameRuleName(name).toLowerCase(java.util.Locale.ROOT);
        }

        /** NBT TAG_Byte 承载：与 TAG_Int 区分（gamerule 的布尔/整数类型靠它判定）。 */
        static final class ByteVal extends Number {
            private static final long serialVersionUID = 1L;
            final int v;

            ByteVal(final int v) {
                this.v = v;
            }

            @Override public int intValue() {
                return v;
            }

            @Override public long longValue() {
                return v;
            }

            @Override public float floatValue() {
                return v;
            }

            @Override public double doubleValue() {
                return v;
            }
        }

        /** 解析结果快照（{@link Snapshot#from} 里一次性赋值，之后只读）。 */
        static final class Snapshot {
            final long time;
            /** Data.DayTime 的**原始值**（未取模；Bukkit World#getFullTime() 的磁盘值）。 */
            final long dayTimeRaw;
            /** Data.DayTime 归一化到 0..23999（Bukkit World#getTime()）。 */
            final long dayTime;
            final boolean raining;
            final boolean thundering;
            final boolean daylightCycle;
            final boolean spawnKnown;
            final int spawnX;
            final int spawnY;
            final int spawnZ;
            final float spawnYaw;
            final boolean seedKnown;
            final long seed;

            // ---- Task-121 扩展字段（在 from() 里一次性赋值，之后只读）----
            /** Data.rainTime：距下次下雨/放晴的 tick 数。 */
            int rainTime;
            /** Data.thunderTime：距下次打雷/停雷的 tick 数。 */
            int thunderTime;
            /** Data.clearWeatherTime：强制晴天的剩余 tick 数。 */
            int clearWeatherTime;
            /** Data.Difficulty：0..3（PEACEFUL/EASY/NORMAL/HARD）；-1 = 字段缺失。 */
            int difficulty = -1;
            /** Data.hardcore 是否存在（1.21 起才有该字段）。 */
            boolean hardcoreKnown;
            /** Data.hardcore 的值。 */
            boolean hardcore;
            /** WorldGenSettings 是否含 bonus_chest + generate_features 两个开关。 */
            boolean genSettingsKnown;
            /** WorldGenSettings.bonus_chest。 */
            boolean bonusChest;
            /** WorldGenSettings.generate_features（= Bukkit canGenerateStructures）。 */
            boolean generateFeatures;
            java.util.Set<FeatureFlag> flags = java.util.Set.of(FeatureFlag.VANILLA);
            /** gamerule 归一化键 → 单条规则（两代存档布局合并后的真实值）。 */
            java.util.Map<String, GameRuleVal> gameRules = java.util.Collections.emptyMap();

            Snapshot(final long time, final long dayTimeRaw, final long dayTime,
                     final boolean raining,
                     final boolean thundering, final boolean daylightCycle, final boolean spawnKnown,
                     final int spawnX, final int spawnY, final int spawnZ, final float spawnYaw,
                     final boolean seedKnown, final long seed) {
                this.time = time;
                this.dayTimeRaw = dayTimeRaw;
                this.dayTime = dayTime;
                this.raining = raining;
                this.thundering = thundering;
                this.daylightCycle = daylightCycle;
                this.spawnKnown = spawnKnown;
                this.spawnX = spawnX;
                this.spawnY = spawnY;
                this.spawnZ = spawnZ;
                this.spawnYaw = spawnYaw;
                this.seedKnown = seedKnown;
                this.seed = seed;
            }

            static Snapshot from(final java.util.Map<?, ?> data) {
                // ------------------------------------------------ 时间
                final long time = num(data.get("Time"), 0L);
                final boolean hasDayTime = data.containsKey("DayTime");
                final long dayTimeRaw = hasDayTime ? num(data.get("DayTime"), 0L) : time;
                final long dayTime = Math.floorMod(dayTimeRaw, 24000L);

                // ------------------------------------------------ 昼夜规则
                // 经典 GameRules.doDaylightCycle（String）优先，其次新式
                // game_rules.minecraft:advance_time（Byte）。
                boolean daylightCycle = true;
                final Object gameRules = data.get("GameRules");
                if (gameRules instanceof java.util.Map) {
                    final Boolean b = boolOf(((java.util.Map<?, ?>) gameRules).get("doDaylightCycle"));
                    if (b != null) {
                        daylightCycle = b.booleanValue();
                    }
                }
                final Object newRules = data.get("game_rules");
                if (newRules instanceof java.util.Map) {
                    final java.util.Map<?, ?> rules = (java.util.Map<?, ?>) newRules;
                    final String[] keys = {"minecraft:advance_time", "advance_time",
                            "minecraft:do_daylight_cycle", "do_daylight_cycle", "doDaylightCycle"};
                    for (final String key : keys) {
                        final Boolean b = boolOf(rules.get(key));
                        if (b != null) {
                            daylightCycle = b.booleanValue();
                            break;
                        }
                    }
                }

                // ------------------------------------------------ 天气
                final boolean raining = num(data.get("raining"), 0L) != 0L;
                final boolean thundering = num(data.get("thundering"), 0L) != 0L;

                // ------------------------------------------------ 出生点
                int spawnX = 0;
                int spawnY = 0;
                int spawnZ = 0;
                boolean spawnKnown = false;
                if (data.containsKey("SpawnX") && data.containsKey("SpawnY")
                        && data.containsKey("SpawnZ")) {
                    spawnX = (int) num(data.get("SpawnX"), 0L);
                    spawnY = (int) num(data.get("SpawnY"), 0L);
                    spawnZ = (int) num(data.get("SpawnZ"), 0L);
                    spawnKnown = true;
                } else {
                    final Object spawn = data.get("spawn");
                    if (spawn instanceof java.util.Map) {
                        final Object pos = ((java.util.Map<?, ?>) spawn).get("pos");
                        if (pos instanceof int[] && ((int[]) pos).length >= 3) {
                            final int[] p = (int[]) pos;
                            spawnX = p[0];
                            spawnY = p[1];
                            spawnZ = p[2];
                            spawnKnown = true;
                        }
                    }
                }
                float spawnYaw = 0.0f;
                if (data.containsKey("SpawnAngle")) {
                    final Object a = data.get("SpawnAngle");
                    if (a instanceof Number) {
                        spawnYaw = ((Number) a).floatValue();
                    }
                } else {
                    final Object spawn = data.get("spawn");
                    if (spawn instanceof java.util.Map) {
                        final Object yaw = ((java.util.Map<?, ?>) spawn).get("yaw");
                        if (yaw instanceof Number) {
                            spawnYaw = ((Number) yaw).floatValue();
                        }
                    }
                }

                // ------------------------------------------------ 种子
                boolean seedKnown = data.containsKey("RandomSeed");
                long seed = num(data.get("RandomSeed"), 0L);
                if (!seedKnown) {
                    final Object gen = data.get("WorldGenSettings");
                    if (gen instanceof java.util.Map) {
                        final Object v = ((java.util.Map<?, ?>) gen).get("seed");
                        if (v instanceof Number) {
                            seed = ((Number) v).longValue();
                            seedKnown = true;
                        }
                    }
                }

                // ------------------------------------------------ 天气计时 / 难度 / 极限
                final int rainTime = (int) num(data.get("rainTime"), 0L);
                final int thunderTime = (int) num(data.get("thunderTime"), 0L);
                final int clearWeatherTime = (int) num(data.get("clearWeatherTime"), 0L);
                final Object diffObj = data.get("Difficulty");
                final int difficulty = (diffObj instanceof Number)
                        ? (int) ((Number) diffObj).longValue() : -1;
                final Object hcObj = data.get("hardcore");
                final boolean hardcoreKnown = hcObj instanceof Number;
                final boolean hardcore = hardcoreKnown && ((Number) hcObj).longValue() != 0L;

                // ------------------------------------------------ 世界生成开关
                boolean genSettingsKnown = false;
                boolean bonusChest = false;
                boolean generateFeatures = false;
                final Object genObj = data.get("WorldGenSettings");
                if (genObj instanceof java.util.Map) {
                    final java.util.Map<?, ?> gen = (java.util.Map<?, ?>) genObj;
                    final Object bc = gen.get("bonus_chest");
                    final Object gf = gen.get("generate_features");
                    if (bc instanceof Number && gf instanceof Number) {
                        genSettingsKnown = true;
                        bonusChest = ((Number) bc).longValue() != 0L;
                        generateFeatures = ((Number) gf).longValue() != 0L;
                    }
                }

                // ------------------------------------------------ game rules（两代布局合并）
                final java.util.LinkedHashMap<String, GameRuleVal> rules = new java.util.LinkedHashMap<>();
                final Object oldRules = data.get("GameRules");
                if (oldRules instanceof java.util.Map) {
                    for (final java.util.Map.Entry<?, ?> e
                            : ((java.util.Map<?, ?>) oldRules).entrySet()) {
                        if (e.getKey() == null) {
                            continue;
                        }
                        final String name = bukkitGameRuleName(java.lang.String.valueOf(e.getKey()));
                        final Object v = e.getValue();
                        if (v instanceof String text) {
                            var rule = GameRuleBindings.find(name);
                            String path = rule == null ? name : rule.getKey().getKey();
                            String value = rule == null ? text : GameRuleBindings.toStorage(rule, text);
                            if (value == null) continue;
                            Object parsed = ("true".equals(value) || "false".equals(value))
                                    ? Boolean.valueOf(value) : value;
                            rules.put(gameRuleKey(path), new GameRuleVal(bukkitGameRuleName(path), parsed));
                        }
                    }
                }
                final Object newRuleTable = data.get("game_rules");
                if (newRuleTable instanceof java.util.Map) {
                    for (final java.util.Map.Entry<?, ?> e
                            : ((java.util.Map<?, ?>) newRuleTable).entrySet()) {
                        if (e.getKey() == null || e.getValue() == null) {
                            continue;
                        }
                        final String name = bukkitGameRuleName(java.lang.String.valueOf(e.getKey()));
                        final Object v = e.getValue();
                        // TAG_Byte = 布尔规则（"true"/"false"）；TAG_Int = 整数规则。
                        final Object value = (v instanceof ByteVal)
                                ? Boolean.valueOf(((ByteVal) v).v != 0) : v;
                        rules.put(gameRuleKey(name), new GameRuleVal(name, value));
                    }
                }

                final Snapshot snap = new Snapshot(time, dayTimeRaw, dayTime, raining, thundering,
                        daylightCycle,
                        spawnKnown, spawnX, spawnY, spawnZ, spawnYaw, seedKnown, seed);
                snap.rainTime = rainTime;
                snap.thunderTime = thunderTime;
                snap.clearWeatherTime = clearWeatherTime;
                snap.difficulty = difficulty;
                snap.hardcoreKnown = hardcoreKnown;
                snap.hardcore = hardcore;
                snap.genSettingsKnown = genSettingsKnown;
                snap.bonusChest = bonusChest;
                snap.generateFeatures = generateFeatures;
                snap.gameRules = rules;
                if (data.get("enabled_features") instanceof java.util.List<?> features) {
                    var active = new java.util.LinkedHashSet<FeatureFlag>();
                    for (var flag : FeatureFlag.ALL_FLAGS.values()) {
                        if (features.contains(flag.getKey().toString())) active.add(flag);
                    }
                    snap.flags = java.util.Set.copyOf(active);
                }
                return snap;
            }
        }

        /** 取快照；未配置路径 / 文件不可读 / 解析失败 → null（不返回编造值）。 */
        static Snapshot snapshot() {
            final String path = configuredPath();
            if (path == null) {
                return null;
            }
            final java.io.File file = new java.io.File(path);
            synchronized (LOCK) {
                final long size = file.length();
                final long mtime = file.lastModified();
                if (cacheValid && path.equals(cachePath) && size == cacheSize && mtime == cacheMtime) {
                    return cache;
                }
                final Snapshot parsed = parse(path);
                cacheValid = true;
                cachePath = path;
                cacheSize = size;
                cacheMtime = mtime;
                cache = parsed;
                return parsed;
            }
        }

        /** 取快照；不可用则抛 UOE（消息写明缺的是 level.dat 路径/内容）。 */
        static Snapshot require(final String method) {
            final Snapshot s = snapshot();
            if (s == null) {
                throw new UnsupportedOperationException("not implemented: " + method
                        + "（缺世界元数据：未配置 level.dat 路径，可用系统属性 "
                        + "-Dmcchajian.levelDat=... 或环境变量 MCCHAJIAN_LEVEL_DAT=... 指向 "
                        + "<world>/level.dat；native 侧 mc_leveldat_load 已实现，待宿主接线）");
            }
            return s;
        }

        static String configuredPath() {
            final String explicit = firstNonEmpty(System.getProperty("mcchajian.levelDat"),
                    System.getenv("MCCHAJIAN_LEVEL_DAT"));
            if (explicit != null) {
                return explicit;
            }
            final String worldDir = firstNonEmpty(System.getProperty("mcchajian.worldDir"),
                    System.getenv("MCCHAJIAN_WORLD_DIR"));
            if (worldDir != null) {
                return worldDir + java.io.File.separator + "level.dat";
            }
            return null;
        }

        private static String firstNonEmpty(final String a, final String b) {
            if (a != null && !a.isEmpty()) {
                return a;
            }
            if (b != null && !b.isEmpty()) {
                return b;
            }
            return null;
        }

        private static long num(final Object v, final long fallback) {
            return v instanceof Number ? ((Number) v).longValue() : fallback;
        }

        private static Boolean boolOf(final Object v) {
            if (v instanceof Number) {
                return Boolean.valueOf(((Number) v).longValue() != 0L);
            }
            if (v instanceof String) {
                if ("true".equals(v)) {
                    return Boolean.TRUE;
                }
                if ("false".equals(v)) {
                    return Boolean.FALSE;
                }
            }
            return null;
        }

        /** 读 + 解 gzip + 解 NBT + 取 Data；任何结构问题返回 null。 */
        private static Snapshot parse(final String path) {
            final byte[] raw;
            try {
                final java.io.File file = new java.io.File(path);
                if (!file.isFile() || file.length() <= 0L) {
                    return null;
                }
                try (java.util.zip.GZIPInputStream in =
                             new java.util.zip.GZIPInputStream(new java.io.FileInputStream(file))) {
                    raw = in.readAllBytes();
                }
            } catch (java.io.IOException ex) {
                return null;
            }
            if (raw.length < 3 || raw.length > 64 * 1024 * 1024) {
                return null;
            }
            try {
                final Reader r = new Reader(raw);
                if (r.u8() != 10) {  // 根必须是 TAG_Compound
                    return null;
                }
                r.str();  // 根名（level.dat 通常为空串）
                final java.util.Map<String, Object> root = r.compound(0);
                final Object dataObj = root.get("Data");
                if (!(dataObj instanceof java.util.Map)) {
                    return null;
                }
                final java.util.Map<?, ?> data = (java.util.Map<?, ?>) dataObj;
                if (data.isEmpty()) {
                    return null;
                }
                return Snapshot.from(data);
            } catch (RuntimeException ex) {
                return null;  // 损坏 NBT：按"不可用"处理（不抛给插件）
            }
        }

        /** 极简大端 NBT reader（只服务于 level.dat；未识别类型直接判损坏）。 */
        private static final class Reader {
            private final byte[] b;
            private int p;

            Reader(final byte[] bytes) {
                this.b = bytes;
            }

            private void need(final long n) {
                if (n < 0L || n > (long) b.length - (long) p) {
                    throw new IllegalStateException("nbt truncated at " + p);
                }
            }

            int u8() {
                need(1);
                return b[p++] & 0xFF;
            }

            int u16() {
                need(2);
                final int v = ((b[p] & 0xFF) << 8) | (b[p + 1] & 0xFF);
                p += 2;
                return v;
            }

            int i32() {
                need(4);
                final int v = ((b[p] & 0xFF) << 24) | ((b[p + 1] & 0xFF) << 16)
                        | ((b[p + 2] & 0xFF) << 8) | (b[p + 3] & 0xFF);
                p += 4;
                return v;
            }

            long i64() {
                final long hi = ((long) i32()) & 0xFFFFFFFFL;
                final long lo = ((long) i32()) & 0xFFFFFFFFL;
                return (hi << 32) | lo;
            }

            String str() {
                final int n = u16();
                need(n);
                final String s = new String(b, p, n, java.nio.charset.StandardCharsets.UTF_8);
                p += n;
                return s;
            }

            java.util.Map<String, Object> compound(final int depth) {
                if (depth > 512) {
                    throw new IllegalStateException("nbt too deep");
                }
                final java.util.LinkedHashMap<String, Object> out = new java.util.LinkedHashMap<>();
                while (true) {
                    final int type = u8();
                    if (type == 0) {
                        return out;
                    }
                    final String name = str();
                    out.put(name, payload(type, depth + 1));
                }
            }

            Object payload(final int type, final int depth) {
                switch (type) {
                    case 1:
                        return new ByteVal(u8());
                    case 2:
                        return Integer.valueOf((short) u16());
                    case 3:
                        return Integer.valueOf(i32());
                    case 4:
                        return Long.valueOf(i64());
                    case 5:
                        return Float.valueOf(Float.intBitsToFloat(i32()));
                    case 6:
                        return Double.valueOf(Double.longBitsToDouble(i64()));
                    case 7: {  // ByteArray：不需要内容，按长度跳过
                        final int n = i32();
                        need(n);
                        p += n;
                        return null;
                    }
                    case 8:
                        return str();
                    case 9: {  // List
                        final int elem = u8();
                        final int n = i32();
                        if (n < 0) {
                            throw new IllegalStateException("negative list length");
                        }
                        need(n);  // 每个元素至少 1 字节
                        final java.util.ArrayList<Object> list = new java.util.ArrayList<>(n);
                        for (int i = 0; i < n; ++i) {
                            list.add(payload(elem, depth + 1));
                        }
                        return list;
                    }
                    case 10:
                        return compound(depth);
                    case 11: {  // IntArray
                        final int n = i32();
                        if (n < 0) {
                            throw new IllegalStateException("negative int array length");
                        }
                        need(4L * (long) n);
                        final int[] v = new int[n];
                        for (int i = 0; i < n; ++i) {
                            v[i] = i32();
                        }
                        return v;
                    }
                    case 12: {  // LongArray
                        final int n = i32();
                        if (n < 0) {
                            throw new IllegalStateException("negative long array length");
                        }
                        need(8L * (long) n);
                        final long[] v = new long[n];
                        for (int i = 0; i < n; ++i) {
                            v[i] = i64();
                        }
                        return v;
                    }
                    default:
                        throw new IllegalStateException("bad nbt tag type " + type);
                }
            }
        }

        // ================================================================
        //  P1-14：边界持久化（真实存档读取；只读一次，无写通道）
        //
        //  1.21.2 起世界边界是独立 SavedData：<world>/data/world_border.dat
        //  （键 center_x/size/...，本仓 _testserver/world 的真实文件实测）；
        //  1.21.2 之前存在 level.dat 的 Data.Border* 键，作为回退保留。
        //  两者都没有 → null（调用方用 vanilla WorldBorder.Settings.DEFAULT）。
        // ================================================================

        /**
         * 读边界设置；返回 10 元素数组（缺项 = {@code NaN}）：
         * [centerX, centerZ, size, lerpTarget, lerpTime, absoluteMaxSize,
         *  warningBlocks, warningTimeTicks, damagePerBlock, safeZone]。
         */
        static double[] border() {
            final String path = configuredPath();
            if (path == null) {
                return null;
            }
            final java.io.File level = new java.io.File(path);
            final java.io.File parent = level.getParentFile();
            if (parent != null) {
                final double[] saved = borderFromFile(
                        new java.io.File(parent, "data/world_border.dat"), true);
                if (saved != null) {
                    return saved;
                }
            }
            return borderFromFile(level, false);
        }

        /** 从 gzip NBT 文件读边界设置；文件不存在/损坏/无边界字段 → null。 */
        private static double[] borderFromFile(final java.io.File file,
                                               final boolean savedData) {
            if (file == null || !file.isFile() || file.length() <= 0L) {
                return null;
            }
            final byte[] raw;
            try (java.util.zip.GZIPInputStream in =
                         new java.util.zip.GZIPInputStream(new java.io.FileInputStream(file))) {
                raw = in.readAllBytes();
            } catch (java.io.IOException ex) {
                return null;
            }
            if (raw.length < 3 || raw.length > 64 * 1024 * 1024) {
                return null;
            }
            try {
                final Reader r = new Reader(raw);
                if (r.u8() != 10) {   // 根必须是 TAG_Compound
                    return null;
                }
                r.str();              // 根名（level.dat 为空串，SavedData 为 "world_border"）
                final java.util.Map<String, Object> root = r.compound(0);
                final Object holder = root.get(savedData ? "data" : "Data");
                if (!(holder instanceof java.util.Map)) {
                    return null;
                }
                final java.util.Map<?, ?> data = (java.util.Map<?, ?>) holder;
                final double[] out = new double[10];
                java.util.Arrays.fill(out, Double.NaN);
                boolean any = false;
                if (savedData) {
                    any |= putNumber(out, 0, data.get("center_x"));
                    any |= putNumber(out, 1, data.get("center_z"));
                    any |= putNumber(out, 2, data.get("size"));
                    any |= putNumber(out, 3, data.get("lerp_target"));
                    any |= putNumber(out, 4, data.get("lerp_time"));
                    any |= putNumber(out, 6, data.get("warning_blocks"));
                    any |= putNumber(out, 7, data.get("warning_time"));
                    any |= putNumber(out, 8, data.get("damage_per_block"));
                    any |= putNumber(out, 9, data.get("safe_zone"));
                } else {
                    any |= putNumber(out, 0, data.get("BorderCenterX"));
                    any |= putNumber(out, 1, data.get("BorderCenterZ"));
                    any |= putNumber(out, 2, data.get("BorderSize"));
                    any |= putNumber(out, 3, data.get("BorderSizeLerpTarget"));
                    any |= putNumber(out, 4, data.get("BorderSizeLerpTime"));
                    any |= putNumber(out, 6, data.get("BorderWarningBlocks"));
                    any |= putNumber(out, 7, data.get("BorderWarningTime"));
                    any |= putNumber(out, 8, data.get("BorderDamagePerBlock"));
                    any |= putNumber(out, 9, data.get("BorderSafeZone"));
                }
                return any ? out : null;
            } catch (RuntimeException ex) {
                return null;   // 损坏 NBT：按"不可用"处理（不抛给插件）
            }
        }

        /** 写一个数值字段；缺失/非数值 → false（保留 NaN = 用默认值）。 */
        private static boolean putNumber(final double[] out, final int index,
                                         final Object value) {
            if (!(value instanceof Number)) {
                return false;
            }
            out[index] = ((Number) value).doubleValue();
            return true;
        }
    }

}
