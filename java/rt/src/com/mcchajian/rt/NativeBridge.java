package com.mcchajian.rt;

/**
 * P0 桥 JNI 面（冻结契约，见 docs/contracts/bridge-abi-v1.md §4）。
 *
 * <p><b>重要：</b>三个 native 方法由宿主通过 {@code RegisterNatives} 绑定，
 * 这里<b>绝不</b>调用 {@code System.loadLibrary}。
 *
 * <p>另外提供纯 Java + Unsafe 的 0-JNI 快路径：{@link #unsafeAbi()}、
 * {@link #unsafeTicks()}、{@link #submitUnsafe(long, long, long)}。
 * 快路径直接读写宿主映射的桥内存，不经过 JNI 调用。
 *
 * <p>P15（{@code docs/C++优先准则与搬运度矩阵.md} §8）：这里还承载
 * <b>Java→C++ 通知环</b>（SPSC，容量 16384 = 512 KiB）的追加逻辑。环基址由宿主在 JVM 创建前写入
 * 环境变量 {@code MCCHAJIAN_CMD_RING}（十进制地址；兼容 {@code -Dmcchajian.cmdRing}）。
 * 布局（冻结）：
 * <pre>
 *   +0  u64 magic   = 0x4D43434D44524731 ("MCCMDRG1")
 *   +8  u64 abi     = 1
 *   +16 u64 capacity = 16384（运行期从头部动态读取，Java 侧不写死）
 *   +24 u64 head    （C++ 消费推进）
 *   +32 u64 tail    （Java 生产推进）
 *   +40 u64 dropped （C++ 丢弃累计）
 *   +48/+56 reserved
 *   +64 起记录区，每条 32B：
 *     +0 u32 x  +4 u32 y  +8 u32 z
 *     +12 u32 newState  +16 u32 oldState  +20 u32 flags
 *     +24 u64 seq
 * </pre>
 * Java 是<b>唯一生产者</b>（只推进 tail），C++ 是唯一消费者（只推进 head），因此
 * {@link #cmdRingReserve()} 预留后 {@link #cmdRingPublish(long, int, int, int, int, int)}
 * 之间不可能被他人填满。记录字段用普通写、tail 用 volatile 写发布（release 语义；
 * x86-TSO 下普通写不会越过其后的 volatile 写），C++ 侧以 acquire 读 tail 后消费。
 */
public final class NativeBridge {

    private NativeBridge() {
    }

    // ==================================================================
    // JNI 面（宿主导入并 RegisterNatives 绑定；不要 System.loadLibrary）
    // ==================================================================

    /** {@code ()I} —— 返回 {@code MC_BRIDGE_ABI_VERSION}（应为 1）。 */
    public static native int abiVersion();

    /** {@code ()J} —— 返回 {@code header.tick_index}（JNI 下行，证明桥可达）。 */
    public static native long readTicks();

    /**
     * {@code (JJJ)J} —— 写一条命令到命令环，返回分配的 {@code seq}；环满返回 {@code -1}。
     */
    public static native long submit(long op, long a, long b);

    /**
     * {@code (IIII)I} —— P8b-4a 下调用：把一格的写入经 C++ store 覆盖层入队
     * （契约 {@code docs/contracts/store-set-jni-v1.md} §2）。返回 {@code 1}=入队成功，
     * {@code 0}=未挂载/越界/覆盖层满（失败不抛异常）。
     *
     * <p>宿主通过 {@code RegisterNatives} 绑定（host 第 4 个方法），这里<b>不</b>调用
     * {@code System.loadLibrary}。真正的落地与 {@code EV_BLOCK2} 事件由 host 每 tick 前的
     * {@code mc_store_commit} 统一提交。
     *
     * <p>P15：这是写路径的<b>慢路径/回退</b>——稳态写由 {@code StoreView.setState} 直写段内存
     * + 通知环完成（0 JNI）；只有"段未分配（ptr=0）"、"通知环未挂载"或"环满"时才回退到这里
     * （由 C++ 分配段并保证事件不丢）。
     */
    public static native int storeSet(int x, int y, int z, int state);

    /** Read the authoritative store outside the shared view, loading saved terrain if necessary. */
    public static native int storeGet(int x, int y, int z);

    /**
     * 第 134 轮：区块是否已在权威 store 中加载（含 forceload / 懒加载；不触发加载）。
     * 供命令位置校验（/fill|/setblock|/place|/fillbiome）替代启动时静态 StoreView 矩形。
     */
    public static native int storeChunkLoaded(int cx, int cz);

    /**
     * {@code ()V} —— P16（{@code docs/contracts/bridge-abi-v1.md} §4，宿主第 10 个方法）：
     * 把 Java 直写通知环里<b>本 tick 已发布</b>的记录交给 C++ 消费（发 {@code EV_BLOCK2}
     * 并标脏，1 次 JNI / tick）。
     *
     * <p>调用点固定在 {@code Bootstrap.onTick} 内：{@code plugin.onTick(tick)} <b>之后</b>、
     * {@link EventRing#drainRecords} 消费事件 <b>之前</b>。这样 tick N 内产生的直写事件
     * 在 tick N 的 {@code drainEvents()} 里就能被派发（消除"延迟一整 tick"），且最后一个
     * tick 的直写也会被排空（不再静默丢失）。
     *
     * <p>数据路径仍是 0 JNI：只有这条控制流每 tick 过桥一次。
     */
    public static native void drainWrites();

    /**
     * A-7：事件取消后的<b>静默回滚</b>——写 C++ store 段 + 只刷该指针表槽位，<b>不发事件</b>。
     * 取代原先 Java 侧 {@code StoreView.setState} 直写权威段（绕过 C++ 的做法）。
     *
     * @return 1 = 已写入；0 = 未挂载 / 越界 / 参数无效
     */
    public static native int storeApplySilent(int x, int y, int z, int state);

    /** Restore an ordinary block only while the proposed state is still live. */
    public static native int storeRollback(int x, int y, int z, int expected, int prior);

    /** The exact 1-based event ring sequence binds a listener result to one network action.
     * Decision 0 reads its component debit handle (0 plain, -1 unknown, -2 creative).
     * Decisions 1..4 settle the action at most once. */
    public static native long blockEventReceipt(long sequence, int decision);

    /** Queue an authoritative block update for the next packet flush. */
    public static native void queueBlockUpdate(int x, int y, int z, int state);

    /**
     * Notify the block-update/light/redstone tick pipeline about a Java-side store
     * write (StoreView fast path or storeSet): queues the old→new change for the next
     * tick's neighbour notifications and light rebuild.  Called by {@code McBlock}
     * after a committed {@code /setblock}/{@code /fill}/plugin write.
     */
    public static native void queueEngineChange(int x, int y, int z, int oldState, int newState);

    /**
     * {@code ()I} —— 先保存改动过的世界出生点，再把权威 store 的<b>脏区块</b>落盘
     * （worldsave 事务写回：只写脏区块、其余槽位逐字节保留、.tmp + fsync + rename
     * 原子替换；与停服清理链调用的是同一条路径）。
     *
     * <p>脏区块由方块写路径（放块/破块/红石交互/方块刻引擎）在写成功后登记，
     * 本调用<b>不在 tick 路径</b>逐块写盘。返回值：{@code >=0} = 本次写回的区块数
     * （0 表示未写区块，可能仅保存了出生点）；负值 = {@code MC_WS_ERR_*}
     * 落盘失败（{@code World.save()} 据此抛 {@code IllegalStateException}，绝不静默成功）。
     */
    public static native int worldSave();

    // ==================================================================
    // 运行时方块表：把 Java 注册表里登记的模组方块送进 C++ 世界层
    //
    // 背景：native/gen/block_registry.gen.cpp 冻结 1166 个原版方块，模组方块因此
    // 世界层不可用（/setblock 放不下、客户端看不见）。诊断见
    // docs/audits/2026-12-17-content-layer-diagnosis.md。
    //
    // 约定：**先查生成表、未命中再查运行时表**，原版 id 行为逐字不变。
    // 返回值 0 表示注册失败（原因已写 stderr），不做静默成功。
    // ==================================================================

    /** 注册一个运行时方块；成功返回其 block_index（&gt;0），失败返回 0。 */
    public static native int regRegisterRuntimeBlock(String name, int flags, int lightEmit,
                                                     int lightFilter);

    /** 已注册的运行时方块数。 */
    public static native int regRuntimeBlockCount();

    /** 按完整 id 查运行时方块索引；未注册返回 -1。 */
    public static native int regFindRuntimeBlock(String name);

    /**
     * 运行时方块的默认 state id（世界层写方块要的是 state，不是 block_index）。
     * 越界或属于生成表返回 0。
     */
    public static native int regRuntimeDefaultState(int blockIndex);

    // ==================================================================
    // /forceload：按坐标强制加载区块并记住
    //
    // store 没有卸载机制（已加载区块驻留到 4096 上限），所以「保持加载」天然满足；
    // 缺的是按坐标装载的入口与一份记录。记录是**进程内**的，重启恢复要写 level.dat，
    // 尚未实现 —— 不要声称重启后仍生效。
    // ==================================================================

    /** 强制加载区块并登记；返回 1 成功，0 失败。 */
    public static native int forceloadAdd(int cx, int cz);

    /** 取消登记；返回 1 = 原本已登记，0 = 原本未登记。**不会**卸载区块本身。 */
    public static native int forceloadRemove(int cx, int cz);

    /** 已 forceload 的区块数。 */
    public static native int forceloadCount();

    /** 取第 index 个已 forceload 区块（打包 cx<<32|cz）；越界返回 Long.MIN_VALUE。 */
    public static native long forceloadAt(int index);

    /**
     * 追加一条运行时注册表条目（模组登记的<b>动态</b>内容：biome / dimension_type /
     * damage_type / trim_* 等）。客户端按 config Registry Data 现建这些注册表，所以追加
     * 是真实可行的 —— 与静态注册表（item/block/entity_type）不同。
     *
     * <p>返回 1 = 追加成功，0 = 拒绝（参数非法或重复）。重复必须拒绝：同一
     * (registry, entry) 出现两次会让客户端看到重复条目。
     */
    public static native int regAddRuntimeRegistryEntry(String registryId, String entryId);

    /** 已追加运行时条目的注册表数（自检用）。 */
    public static native int regRuntimeRegistryTotal();

    /**
     * 登记一条运行时模组标签（第 32 轮）：registry key + tag id + 原始 values（"ns:path" 或
     * "#ns:tag"）+ replace。返回 1 = 已登记；0 = 参数非法。由 tags_runtime 合并进 Update Tags。
     */
    public static native int regAddRuntimeTag(String registryId, String tagId,
            String[] entries, boolean replace);

    /** 已登记的运行时模组标签总数（自检/日志用）。 */
    public static native int regRuntimeTagCount();

    /** 不在 23 个原版同步动态注册表内的运行时注册表数（自定义动态注册表，Registry Data 追加帧）。 */
    public static native int regRuntimeExtraRegistryCount();

    /**
     * 为一个运行时方块追加变体 state（第 34 轮）：返回 {@code (alloc << 16) | first_state}；
     * 低 16 位 = 首个新 state id（0 = 未分配），高 16 位 = 实际分配个数（15-bit state 空间内截断）。
     */
    public static native int regExtendRuntimeBlockStates(int blockIndex, int count);

    /** 运行时方块 state 总数（含默认 state；不含变体时 = 1）；越界返回 0。 */
    public static native int regRuntimeBlockStateCount(int blockIndex);

    /** 第 133 轮：生成表方块总数（mc_reg_block_count；运行时方块索引自此之后）。 */
    public static native int regBlockCount();

    /**
     * 第 133 轮：生成表方块 + 属性名/值名 → 精确 stateId（mc_reg_state_of）。
     * 未知属性/值按默认位处理（与 C++ 契约一致）；未知方块返回 0（air）。
     */
    public static native int regStateOf(int blockIndex, String[] keys, String[] vals);

    /**
     * 第 133 轮：以 baseStateId 的真实默认位为基线合并属性（增量 setValue 精确解析）。
     * baseStateId<=0 时以 blockIndex 的默认态为基线；未知方块/属性按原默认位。
     */
    public static native int regStateMerge(int baseStateId, int blockIndex, String[] keys, String[] vals);

    /** 第 133 轮：state 的实心碰撞/支撑模型（SOLID 且非 TRANSPARENT；越界/未知返回 0/false）。 */
    public static native int stateSupportFull(int stateId);

    // ==================================================================
    // 第9轮（A-4）：C++ 实体池写接口（契约 docs/contracts/entity-pool-v1.md §2.2）
    //
    // 血量/死亡计算全部在 C++ 侧；Java 只在<b>低频写</b>时过桥（spawn/damage/setHealth/
    // despawn 各 1 次 JNI），<b>读</b> health/dead 走 Unsafe 直读池（0 JNI，见 McEntity）。
    // 池基址由宿主在 JVM_Create 前写入环境变量 MCCHAJIAN_ENTITY_POOL（十进制）。
    // 宿主通过 RegisterNatives 绑定（host 第 5/6/7 个方法），这里同样不 loadLibrary。
    // ==================================================================

    /**
     * {@code (IDDDD)I} —— 在 C++ 实体池里占一个槽，返回 slot；池满返回 {@code -1}。
     *
     * @param type   实体类型（{@code 0}=PLAYER，{@code 1}=ZOMBIE）
     * @param x      世界坐标 X
     * @param y      世界坐标 Y
     * @param z      世界坐标 Z
     * @param health 初始血量（{@code <=0} 即死）
     */
    public static native int entitySpawn(int type, double x, double y, double z, double health);

    /**
     * {@code (ID)I} —— C++ 侧结算一次伤害，返回 {@code 1}=本次致死，{@code 0}=存活/未结算，
     * {@code -1}=无效 slot。只在 {@code amount > 0} 且未死亡时扣血。
     */
    public static native int entityDamage(int slot, double amount);

    /** {@code (ID)V} —— C++ 侧直接设置血量（{@code max(0,h)}，{@code <=0} 置死亡）。 */
    public static native void entitySetHealth(int slot, double health);

    /**
     * {@code (I)V} —— 释放一个池槽（槽泄漏整改 R1）：整槽清零、id=0，后续
     * {@link #entitySpawn} 可复用该槽；无效 slot 静默忽略。
     *
     * <p>由 {@code McEntity.remove()} 调用（1 次 JNI）；Java 侧 {@code removed} 标记
     * 保证 {@code remove() → isValid()==false} 语义不被槽复用翻转。
     */
    public static native void entityDespawn(int slot);

    /**
     * {@code (II)V} —— <b>网络玩家 entity_id → 该连接 McPlayer 的 C++ 实体池槽</b>绑定。
     *
     * <p>为什么需要：网络层（acceptor）只知道 Join Game 的 {@code entity_id}；玩家血量/
     * 死亡/无敌帧在 C++ 实体池槽里（{@link McEntity} 分配的那个槽）。真实客户端攻击
     * 实体（serverbound {@code Use Entity 0x19}, mouse=attack）要在 tick 线程用
     * {@code mc_combat_attack} 结算，必须先由 Java（唯一知道两者对应关系的一侧）在
     * {@code McPlayer} 构造时登记这张映射。
     *
     * <p>值 {@code -1} = 解绑（{@code McPlayer#remove()} 时调用，防止槽复用后误结算
     * 到别的实体）。线程安全（native 侧互斥表）；连接线程登记 / tick 线程读取。
     */
    public static native void playerBindSlot(int entityId, int poolSlot);

    /**
     * {@code (IDZ)V} —— 取消 {@code EntityDamageEvent} 后的<b>血量回滚</b>（C++ 结算的
     * 逆操作）。
     *
     * <p>C++ 在推 {@code EV_ENTITY_DAMAGE} 前已用 {@code mc_combat_attack} 结算（扣血/
     * 无敌帧/死亡/击退）。Java 派发事件后若插件 {@code setCancelled(true)}，用本入口把
     * 该玩家池槽恢复成事件前的血量：血量、死亡位（{@code wasKilled} 时清死亡并回退
     * 死亡计数）、无敌帧 {@code hurt_until_tick} 归零；击退速度**明确不回滚**（见报告
     * 限制说明）。
     *
     * <p>未知 entity id / 槽已回收 → 静默忽略（不写假值）。
     */
    public static native void combatRestoreHealth(int entityId, double health,
                                                 boolean wasKilled);

    // ==================================================================
    // P17：世界时间 / 天气（宿主 mc_worldtime 状态机，JNI 直调）
    //
    // 宿主在 bind_bridge 的 RegisterNatives 里把这 6 个方法绑定到进程内唯一的
    // mc_worldtime 状态机（native/src/host/main.cpp 的 world_time；单写者 = tick 线程）。
    //
    // **线程约束（硬）**：只允许在 **tick 线程** 调用 —— 即 Bootstrap.onTick /
    // 插件 tick 回调 / 由 tick 线程派发的命令执行所在的同一线程。mc_worldtime 是
    // 单写者无锁状态机（worldtime.h 头部契约），从连接线程 / Java 异步线程调用会被
    // native 侧以 IllegalStateException 明确拒绝（不产生数据竞争、不静默返回假时间）。
    //
    // 未接线（宿主未调用 set_host_worldtime / 未 RegisterNatives）时同样抛
    // IllegalStateException / UnsatisfiedLinkError；McWorld 仅在该场景回退到
    // level.dat / 命令覆盖值，并打印一次明确日志。
    // ==================================================================

    /** {@code (J)V} —— 设置当日时刻（Bukkit World#setTime；CraftWorld 语义：把总
     *  dayTime 前进到「当日时刻 = dayTime」）。 */
    public static native void worldtimeSetDayTime(long dayTime);

    /** {@code (J)V} —— 设置**总 dayTime**（Bukkit World#setFullTime；gameTime 不被改写）。 */
    public static native void worldtimeSetFullTime(long fullTime);

    /** {@code ()J} —— 当前当日时间（总 dayTime mod 24000；0..23999，真实 tick 值）。 */
    public static native long worldtimeDayTime();

    /** {@code ()J} —— 当前**总 dayTime**（Bukkit World#getFullTime / 日计数·月相；
     *  不是原版 gameTime）。 */
    public static native long worldtimeFullTime();

    /**
     * {@code ()J} —— 当前**原版 gameTime**（level.dat `Time`；Bukkit
     * {@code World#getGameTime()}）。
     *
     * <p>与 {@link #worldtimeFullTime()}（总 dayTime）是同一状态机的两个独立字段：
     * gameTime 每 tick 恒 +1、不受 {@code doDaylightCycle} 影响；total dayTime 仅在
     * daylight_cycle 时 +1。线程约束与其它 worldtime 入口相同（仅 tick 线程）。
     */
    public static native long worldtimeGameTime();

    public static native boolean worldtimeAdvanceTime();
    public static native void worldtimeSetAdvanceTime(boolean advance);

    /** doWeatherCycle：1/0 当前是否推进天气倒计时与自然切换（真实 mc_worldtime 状态机）。 */
    public static native boolean worldtimeWeatherCycle();
    public static native void worldtimeSetWeatherCycle(boolean enable);

    /** Live weather flags on the server tick thread. Bit 0 is rain and bit 1 is thunder. */
    public static native int worldtimeWeatherFlags();

    /** Remaining ticks for clear (0), rain (1), or thunder (2), or -1 for other modes. */
    public static native long worldtimeWeatherDuration(int mode);

    /** Submit one validated state after the weather and thunder events have both passed. */
    public static native boolean worldtimeApplyWeather(int flags, long clearTime, long rainTime, long thunderTime);

    /** Weather command modes: 0 clear, 1 rain, 2 thunder. */
    public static native void worldtimeCommandWeather(int mode, int durationTicks);

    public static native int worldDifficulty();
    public static native void worldSetDifficulty(int difficulty);

    /** One coherent overworld spawn snapshot: block x/y/z, yaw, pitch. */
    public static native double[] worldSpawn();
    public static native boolean worldSetSpawn(int x, int y, int z, float yaw, float pitch);

    /**
     * {@code (ZZJJ)V} —— 设置天气（weather_known 置 1；thundering 隐含 raining；
     * 倒计时 {@code <= 0} 表示"不定时"、保持当前天气）。
     */
    public static native void worldtimeSetWeather(boolean raining, boolean thundering,
                                                  long rainTime, long thunderTime);

    /** {@code ()V} —— 强制晴天（清雨清雷、倒计时清零）。 */
    public static native void worldtimeClearWeather();

    // ==================================================================
    // P1-12：世界群系 / 光照（宿主 store + attrs side 表 + light BFS 引擎）
    //
    // 数据源（native 真实数据，不是 Java 侧编造）：
    //   群系 = bridge/attrs.cpp 解析的区块 sections[].biomes（mc_attrs_biome）；
    //   光照 = world/light.cpp 的 mc_light_compute（读 store 已提交方块的 BFS，
    //          与 chunk_packet 发给客户端的光照同一引擎/同一数据源选择规则）。
    //
    // **线程约束（硬）**：只允许在 **tick 线程** 调用（与 worldtime 同款）。
    // attrs side 表 / store / 逐区块光照缓存都是 tick 线程独占（连接线程同时在
    // 读 store 段内存），从连接线程 / Java 异步线程调用会被 native 以
    // IllegalStateException 明确拒绝（不产生数据竞争、不返回假值）。
    // 未接线（默认无 --store-attach 运行）同样抛 IllegalStateException。
    //
    // 光照值返回约定（负值 = 错误，绝不混进 0..15）：
    //   -1 = y 越界（不在世界高度 -64..319）
    //   -2 = 该区块未装载 / 无光照数据（绝不返回 0 假装"黑"）
    //   -3 = native 内部失败（内存等）
    // ==================================================================

    /** {@code (III)I} —— 世界坐标群系数值 id；0 = 未知（无数据/越界），绝不返回编造 id。 */
    public static native int worldBiomeAt(int x, int y, int z);

    /** Effective wire ID in a loaded chunk, including /fillbiome. Missing data returns -1. */
    public static native int worldBiomeWireAt(int dimension, int x, int y, int z);

    /** Loaded position only. -1 unavailable, 0 dry or sheltered, 1 rain, 2 snow. */
    public static native int worldPrecipitation(int dimension, int x, int y, int z);

    /** Immutable [generation seed, possible wire IDs...] for a world's biome source. */
    public static native long[] worldBiomeSource(int dimension);
    public static native int worldSampleBiome(long seed, int dimension, int x, int z);
    /** Spiral search in generator space. Returns [x, z, wire ID], or null. */
    public static native int[] worldFindBiome(long seed, int dimension, int x, int z, int radius,
                                               int spacing, int[] candidates);

    /** 保留旧的主世界调用签名和四元素结果。 */
    public static int[] worldLocateBiome(int wireId, int originX, int originY,
                                         int originZ, int radius) {
        int[] result = worldLocateBiomeInDimension(wireId, originX, originY, originZ, radius, 0);
        return result == null ? null : java.util.Arrays.copyOf(result, 4);
    }

    /**
     * 群系定位结果为 {@code [found, x, z, flags, originWireId]}。
     * flags 的 1、2、4 位值分别表示启用世界生成、读过存档、读过运行期群系覆盖。
     */
    public static native int[] worldLocateBiomeInDimension(int wireId, int originX, int originY,
                                                            int originZ, int radius, int dimension);

    /** 协议群系 id 转 key，与存档 side 表的本地 id 分开。 */
    public static native String worldBiomeWireKey(int wireId);

    /**
     * 返回 {@code [found, x, z, flags]}。flags bit0=世界生成，bit1=维度匹配，
     * bits 8..9=目标结构的维度。无数据源时返回 null。
     */
    public static native int[] worldLocateStructure(int kind, int originX, int originZ,
                                                    int radius, int dimension);

    /**
     * {@code (I)Ljava/lang/String;} —— 群系数值 id → 命名空间 key（如
     * {@code "minecraft:plains"}）；未知 id 返回 {@code null}。
     *
     * <p>热路径纪律：id→key 只在**第一次**见到某个 id 时查一次（Java 侧有
     * id→Biome 实例缓存），不要每格调用。
     */
    public static native String worldBiomeKey(int biomeId);

    /** Canonical namespaced block state, including all properties, from the native registry. */
    public static native String blockStateString(int stateId);

    /** Immutable vanilla state metadata indexed by state id. The low nibble is emitted light. */
    public static native byte[] blockStateTraits();

    /**
     * 第 137 轮：stateId 的方块是否属于真实 vanilla block tag（如 "minecraft:logs"）。
     * 覆盖 minecraft 命名空间 204 个 block tag + 5 个 BlockTags 字段名别名；
     * 非 block 注册表 / 未知 tag / 运行时模组方块返回 0。
     */
    public static native int blockTagContains(int stateId, String tagId);

    /**
     * 第 138 轮（round 100）：完整物品 id（如 "minecraft:oak_log"）是否属于真实 vanilla
     * item tag（如 "minecraft:logs"）/ 影子 ItemTags 字段名别名（如 "minecraft:bow_enchantable"）。
     * 覆盖 minecraft 命名空间 198 个 core item tag + 22 个别名；非 item / 未知 tag /
     * 未知物品 / 24 个铜类未映射物品返回 0。
     */
    public static native int itemTagContains(String itemId, String tagId);

    /**
     * 第 139 轮（round 101）：Block.asItem() / Item.byBlock 的真实 block→item 映射。
     * blockIndex 为生成表方块索引（Block.shadowBlockIndex()）；返回完整物品 id
     * （"minecraft:oak_log"；无 BlockItem 的方块如 wall_torch/potted_* /water 返回
     * "minecraft:air"）；运行时模组方块/越界返回 null（调用方按真实语义回落 AIR 或
     * BlockItem 关联）。覆盖 1166 vanilla 方块（1025 BlockItem + 141 air）。
     */
    public static native String blockItemId(int blockIndex);

    /** Ask the host to stop at the next tick boundary and run normal cleanup. */
    public static native void requestShutdown();

    /**
     * {@code (Ljava/lang/String;DDD)I} —— /summon：在原生生物子系统生成一只生物。
     * 返回 &gt;0 = 网络实体 id；&lt;=0 = 失败（-1 类型未知 / -2 池满 / -3 参数非法 /
     * -4 未初始化 / -5 目标区块未装载），原因用 {@link #worldLastError()} 取回。
     * 只允许在 tick 线程调用（命令执行路径即 tick 线程）。
     */
    public static native int worldSummon(String type, double x, double y, double z);

    /** As worldSummon, with a validated command-source dimension (0, 1, 2). */
    public static native int worldSummonInDimension(String type, double x, double y, double z, int dimension);

    /** revision, stable UUID high/low, appearance, profession, level, XP, restocks. */
    public static native int[] witherState(int dimension, int wire);
    public static native boolean witherAction(int dimension, int wire, int op, int value);

    public static native long[] villagerInfo(int dimension, int wire);
    public static native long villagerMemory(int dimension, int wire, int key, int action, long position);
    public static native boolean villagerShake(int dimension, int wire);
    public static native boolean villagerTrading(int dimension, int wire, int playerWire);
    public static native int villagerWire(int dimension, long uuidHigh, long uuidLow);
    public static native byte[] villagerBook(int dimension, int wire, long revision);
    public static native long villagerEdit(int dimension, int wire, long revision, int appearance, int profession,
                                           int level, int experience, int restocks, byte[] book);

    /** Infested on an accepted hit (limit -1), or Oozing on death (max entity cramming). */
    public static native int trialOffspring(int dimension, int limit, double x, double y, double z,
                                            double width, double height, float yaw, float pitch);
    public static native double trialExposure(int dimension, double x, double y, double z,
                                              double px, double py, double pz, double width, double height);
    /** Unique x,y,z,state rows sampled by the trigger-only wind explosion. */
    public static native int[] trialWindBlocks(int dimension, double x, double y, double z, float radius, long seed);
    public static native boolean trialMobMotion(int dimension, int wire, double vx, double vy, double vz,
                                                double x, double y, double z);

    /** 最近一次 worldSummon 失败原因（无错误返回空串，绝不为 null）。 */
    public static native String worldLastError();

    /** doMobSpawning：当前是否允许自然刷怪（真实 mc_mobs 状态机；不影响 /summon）。 */
    public static native boolean mobsNaturalSpawning();
    public static native void mobsSetNaturalSpawning(boolean enable);

    /** doMobLoot：玩家击杀 mob 是否生成掉落物（真实 mc_mobs 掉落路径；不影响击杀/移除）。 */
    public static native boolean mobsLootEnabled();
    public static native void mobsSetLootEnabled(boolean enable);

    /** doFireTick：worldplay 火方块刻是否执行（真实火刻排程/老化/蔓延/烧尽门控）。 */
    public static native boolean worldplayDoFireTick();
    public static native void worldplaySetDoFireTick(boolean enable);
    /** Extra native simulation rules, keyed by canonical path. Negative means unavailable. */
    public static native int worldLiveRule(String path);
    public static native boolean worldSetLiveRule(String path, int value);
    public static native int worldplayFireSpreadRadius();
    public static native boolean worldplaySetFireSpreadRadius(int blocks);

    /** randomTickSpeed：worldplay 随机刻每段每 tick 采样数（0=停随机刻；默认 3）。 */
    public static native int worldplayRandomTickSpeed();
    public static native boolean worldplaySetRandomTickSpeed(int speed);

    /** pvp：是否允许玩家间近战（真实 combat 结算门控；mob→玩家与 /damage 不受影响）。 */
    public static native boolean worldPvpEnabled();
    public static native void worldSetPvp(boolean enable);

    /** doTileDrops：玩家破坏方块时是否产生方块本体掉落（容器内容物不受影响；默认 true）。 */
    public static native boolean worldDoTileDrops();
    public static native void worldSetDoTileDrops(boolean enable);

    /**
     * /data get block（round 134）：容器方块实体的只读 NBT 视图。
     * 返回 {@code "OK:<SNBT>"} / {@code "NOT_BE"} / {@code "UNSUPPORTED:<id>"} /
     * {@code "ERROR:<msg>"}；纯 JVM 未绑定 native 或宿主无 store 时抛错/返回 null。
     */
    public static native String worldBlockData(int x, int y, int z);

    /**
     * 读取与 worldBlockData 相同的容器快照，并写入 {@code version[2]={revision, slotCount}}。
     * 仅命令写入路径需要此版本凭据，单纯查询仍可用 worldBlockData。
     */
    public static native String worldContainerRead(int x, int y, int z, long[] version);

    /**
     * 原子提交一份完整的容器槽位表。空槽为 null/0，新物品的 source 为 -1，
     * 其余 source 指向同一快照里唯一的原槽，用于保留服务端物品组件（移动或调整数量）。
     * 返回 0 成功、-2 快照过期、-1 校验失败。失败不发布任何槽位变更。
     */
    public static native int worldContainerCommit(int x, int y, int z, long revision,
                                                   String[] ids, int[] counts, int[] sources);

    /** 读取已核对版本的单栈磁盘组件。空数组表示无组件，null 表示快照失效或请求不合法。 */
    public static native byte[] worldContainerPayload(int x, int y, int z, long revision, int slot);

    /** 仅写入服务端物品编码器生成的完整组件。0 成功，-2 快照过期，-1 参数或载荷无效。 */
    public static native int worldContainerReplace(int x, int y, int z, long revision, int slot,
                                                    String id, int count, byte[] payload);

    /** The dimension is fixed for a snapshot and every subsequent operation on its revision.
     * Pass a null version array for read-only SNBT, or a long[2] for a conditional edit. */
    /** Supplemental cooking data, fetched once when the recipe registry is built. */
    public static native byte[] cookingRecipes();
    public static native boolean canCook(int item, int kind);

    /** Null on invalid or stale access, empty on unchanged poll, otherwise a complete tile image. */
    public static native byte[] worldTileInventory(int dimension, int x, int y, int z, boolean joined,
                                                     long first, long second, byte[] changes);

    public static native String worldContainerReadInDimension(int dimension, int x, int y, int z, long[] version);
    public static native int worldContainerCommitInDimension(int dimension, int x, int y, int z,
            long revision, String[] ids, int[] counts, int[] sources);
    /** Full-revision edit. Per-slot NBT is only accepted for new, non-empty stacks. */
    public static native int worldContainerCommitWithPayloads(int dimension, int x, int y, int z,
            long revision, String[] ids, int[] counts, int[] sources, byte[][] payloads);
    public static native byte[] worldContainerPayloadInDimension(int dimension, int x, int y, int z,
            long revision, int slot);
    public static native int worldContainerReplaceInDimension(int dimension, int x, int y, int z,
            long revision, int slot, String id, int count, byte[] payload);
    public static native int worldContainerCopyInDimension(int dimension, int x, int y, int z,
            long revision, int slot, int sx, int sy, int sz, long sourceRevision, int sourceSlot);

    /** Static block tag registry. Unknown identifiers are rejected during command parsing. */
    public static native int blockTagKnown(String tagId);

    /** Row-major Y-Z-X pairs of state id and container revision. Never requests chunk generation. */
    public static native int worldReadCommandBlocks(int dimension,
            int x, int y, int z, int nx, int ny, int nz, long[] out);

    /** Conditional same-dimension block writes, including managed block entity snapshots. */
    public static native int worldApplyCommandBlocks(int dimension, long[] edits, int count, boolean destroy);
    /** Conditional block removal. Reserve all encoded drops before changing the cell. */
    public static native boolean worldBreakNaturally(int dimension, int x, int y, int z,
            int before, int after, long generation, int sibling, int[] stacks, byte[][] patches,
            int experience, int effect);
    /** Queue experience for a committed break. A zero UUID denotes a break without a player. */
    public static native boolean worldBlockExperience(int dimension, int x, int y, int z,
            int amount, long triggerMost, long triggerLeast);

    /** Atomically attach sorted [row, byte length, named NBT] records to the same block batch. */
    public static native int worldApplyCommandTemplate(int dimension, long[] edits, int count, byte[] entities);

    /** >=0 matched cells. -1 unequal, -2 invalid bounds, -3 unloaded, -4 unavailable container data. */
    public static native int worldCompareBlocks(int dimension,
            int sx, int sy, int sz, int dx, int dy, int dz, int nx, int ny, int nz, boolean masked);

    /** 两端都按快照版本核验，直接复制原生栈，不解码或截断未知组件。 */
    public static native int worldContainerCopy(int x, int y, int z, long revision, int slot,
                                                 int sx, int sy, int sz, long sourceRevision, int sourceSlot);


    /**
     * 区块 (cx, cz) 是否已在权威 store 加载（round 136；{@code /execute if loaded}）。
     * 不触发加载；tick 线程查询（无 store / 非 tick 线程抛 RuntimeException）。
     */
    public static native boolean worldChunkLoaded(int cx, int cz);

    /**
     * 向容器方块实体槽位写入物品（round 138；{@code /loot insert}）：真实走
     * {@code mc_container_set_slot}（repository commit + 脏区块）；返回 0 成功 / 负值失败。
     * tick 线程调用（无 store / 非 tick 线程抛 RuntimeException）。
     */
    public static native int worldContainerSetSlot(int x, int y, int z, int slot,
                                                   String itemId, int count);

    /**
     * {@code (Ljava/lang/String;FFFI)I} —— 把一个模组实体类型登记进原生生物子系统的运行时类型表。
     *
     * <p>返回分配的 network {@code entity_type} id（原版 157 个类型之后，从 157 起）；{@code <=0}
     * 失败（参数非法/空间耗尽）。同名重复登记幂等返回已有 id。默认碰撞箱/血量/敌对性由调用方给
     * （{@code RealShadowRuntime} 目前用 0.6×1.8、20 HP、被动），模组 AI/掉落/交易/繁殖未实现；
     * 实体只在进程内 mob 表，不写存档。
     */
    public static native int regRegisterRuntimeMobType(String entityTypeId, float width,
                                                       float height, float maxHealth, int hostile);

    /**
     * 第 51 轮：回填已登记模组实体类型的真实属性（Fabric {@code DefaultAttributes}）。
     * {@code (Ljava/lang/String;FF)I} —— {@code >0} 成功（1）；{@code <=0} 失败/未找到。
     * 在模组 initialize 收尾时调用（属性注册晚于实体类型注册）。
     */
    public static native int regRegisterRuntimeMobAttributes(String entityTypeId,
                                                             float maxHealth, float attackDamage);

    // ==================================================================
    //  /tick：世界 tick 冻结 / 单步 / 冲刺 / 目标速率（native/src/host/tick_control.*）
    // ==================================================================

    /** 1 = 世界 tick 已冻结；0 = 正常推进。 */
    public static native int worldTickFrozen();

    /** 目标 tick 速率（1..10000，默认 20）。 */
    public static native int worldTickRate();

    /** 冲刺还剩多少 tick（0 = 未冲刺）。 */
    public static native int worldTickSprintRemaining();

    /** 冻结期间还欠多少单步 tick（0 = 无）。 */
    public static native int worldTickPendingSteps();

    /** 设置冻结（1）或解冻（0）；解冻同时清空单步欠账与冲刺。 */
    public static native void worldTickFreeze(int frozen);

    /** 设置目标速率（夹取 1..10000）；返回实际生效值。 */
    public static native int worldTickSetRate(int rate);

    /** 安排连续 {@code ticks} 个不等待节拍的世界 tick（冻结时无效，由命令层先校验）。 */
    public static native void worldTickSprint(int ticks);

    /** 冻结期间追加 {@code ticks} 个单步世界 tick。 */
    public static native void worldTickStep(int ticks);

    // ==================================================================
    //  /setidletimeout：玩家空闲踢出阈值（分钟；0 = 关闭）
    // ==================================================================

    /** 设置空闲踢出阈值（分钟；0 = 关闭）；负值由调用方拒绝，native 侧按 0 处理。 */
    public static native void setIdleTimeoutMinutes(int minutes);

    // ==================================================================
    //  /fillbiome：群系覆盖（sparse cell overrides + biomes.dat + chunk resend）
    // ==================================================================

    /** 群系 key（namespace:path）→ 线缆 biome id（tag 生成注册表序）；未知返回 -1。 */
    public static native int worldBiomeWireId(String key);

    /**
     * 应用已量化（4 的倍数）的 /fillbiome 区域。
     *
     * @return 0=成功；-1=区域内有区块未装载；-2=参数/范围非法；-3=biomes.dat 写回失败，未应用
     */
    public static native int worldFillBiome(int minX, int minY, int minZ,
                                            int maxX, int maxY, int maxZ,
                                            int wireId, int[] outCounts);

    /**
     * 群系 tag 填充：区域量化/校验/持久化同 {@link #worldFillBiome}；每个 4×4×4 cell 从
     * {@code wireIds}（tag 的已注册群系 id 集合，1..65）以坐标确定性哈希选一个。
     *
     * @return 同 {@link #worldFillBiome}（0=成功；-1=未装载；-2=非法；-3=落盘失败，未应用）
     */
    public static native int worldFillBiomeTags(int minX, int minY, int minZ,
                                                int maxX, int maxY, int maxZ,
                                                int[] wireIds, int[] outCounts);

    /**
     * Fill the selected dimension. Empty or null filter means all cells.
     * outCounts contains matched cells and modified chunks. A failed save publishes nothing.
     * @return as for {@link #worldFillBiome}, or -4 when a filter cannot read source data
     */
    public static native int worldFillBiomeInDimension(int dimension,
            int minX, int minY, int minZ, int maxX, int maxY, int maxZ,
            int[] targets, int[] filter, int[] outCounts);

    /**
     * B2：/execute in &lt;dimension&gt; run tp 的跨维度传送请求。dim: 0=overworld /
     * 1=the_nether / 2=the_end。native 连接线程在下一次 ≤200ms 循环里发 Respawn +
     * 全量新区块 + Sync Position 完成切换。返回 true = 已登记请求。
     */
    public static native boolean dimensionTeleport(int entityId, int dimension,
                                                   double x, double y, double z);

    /** Same request with a validated explicit rotation, carried through the dimension sync packet. */
    public static native boolean dimensionTeleportFacing(int entityId, int dimension,
                                                         double x, double y, double z, float yaw, float pitch);

    /** Absolute target and orientation, with optional velocity retention bits 5..8. */
    public static native boolean dimensionTeleportRelative(int entityId, int dimension,
            double x, double y, double z, float yaw, float pitch, int velocityRelatives);

    /** B2：在线玩家当前维度（0=overworld / 1=the_nether / 2=the_end）；不在线 -1。 */
    public static native int playerDimension(int entityId);

    /** Synchronous playerdata operations on the server thread. */
    public static native int playerSaveData(int entityId, int dimension, double x, double y, double z,
                                            float yaw, float pitch, int mode, int held);
    public static native int playerLoadData(int entityId);

    /** Loaded states only. A missing dimension, unloaded chunk or out-of-bounds position returns -1. */
    public static native int worldStateInDimension(int dimension, int x, int y, int z);

    /** Bit n is set only if the native host attached a store for dimension n. */
    public static native int worldDimensionMask();
    public static native int worldRollbackInDimension(int dimension, int x, int y, int z,
                                                        int expected, int prior);
    public static native boolean worldChunkLoadedInDimension(int dimension, int cx, int cz);
    public static native int worldChunkCount(int dimension);
    public static native long[] worldLoadedChunks(int dimension);
    /** Packed section states and optional quart biomes (1) and light nibbles (2). */
    public static native short[] worldChunkSnapshot(int dimension, int cx, int cz, int flags);
    public static native int worldSaveInDimension(int dimension);
    public static native long[] worldForcedChunks(int dimension);
    public static native boolean worldChunkForced(int dimension, int cx, int cz);
    public static native boolean worldSetChunkForced(int dimension, int cx, int cz, boolean force);
    public static native byte[] worldPersistentData(int dimension);
    public static native boolean worldSetPersistentData(int dimension, byte[] namedCompound);
    public static native byte[] worldChunkData(int dimension, int cx, int cz);
    /** Publish one ordinary Eye of Ender. Called inside the validated hand transaction. */
    public static native boolean launchEnderEye(int entityId, int dimension, double x, double y, double z,
                                                int targetX, int targetY, int targetZ);
    /** Locate a map target. Returns [index into keys, block X, block Z]. */
    public static native int[] worldSearchStructures(int dimension, int x, int z, int chunkRadius,
                                                     boolean unexplored, String[] keys);

    /** Named structures document, or zero bytes when the chunk has no structures. */
    public static native byte[] worldChunkStructures(int dimension, int cx, int cz);
    /** A null document claims an unreferenced start. Otherwise replace only its plugin data. */
    public static native boolean worldSetStructureData(int dimension, int cx, int cz,
                                                       String key, boolean generated, byte[] document);
    public static native boolean worldSetChunkData(int dimension, int cx, int cz, byte[] namedCompound);
    public static native long worldChunkInhabitedTime(int dimension, int cx, int cz);
    public static native boolean worldSetChunkInhabitedTime(int dimension, int cx, int cz, long ticks);
    public static native byte[] worldHeightFlags();
    public static native int worldColumnHeightFor(int dimension, int x, int z, int mask);
    public static native boolean worldChunkGenerated(int dimension, int cx, int cz);
    public static native boolean worldLoadChunk(int dimension, int cx, int cz, boolean generate);
    public static native boolean playerSeesChunk(int player, int dimension, int cx, int cz);
    public static native long[] playerSentChunks(int player, int dimension);
    public static native int playerViewDistance(int player, boolean requested);

    /** Last on-ground flag from accepted movement for an online player. */
    public static native boolean playerOnGround(int entityId);
    public static native int serverViewDistance(boolean simulation);
    public static native int worldColumnHeight(int dimension, int x, int z);
    public static native int worldLightInDimension(int dimension, int x, int y, int z);

    /** Strict one-charge CAS. Returns the new state, or -1 on contention or invalid input. */
    public static native int worldAdjustRespawnAnchor(int dimension, int x, int y, int z,
                                                       int expectedState, int delta);

    /** Large item patches. The caller owns the claim sentinel or the exact live entity ID. */
    public static native boolean itemDropPatch(int slot, int expectedId, byte[] bytes, boolean write);

    /** Tag an unpublished non-overworld drop without extending the shared slot layout. */
    public static native boolean itemDropDimension(int slot, int entityId, int dimension);

    /** Set the UUID pickup target while claiming the row, or on an existing live handle. */
    public static native boolean itemDropOwner(int slot, int entityId, boolean claimed,
                                               boolean assigned, long most, long least);

    /** Native item identities in loaded chunks, optionally restricted to one wire ID. */
    public static native long[] itemDropSnapshot(int dimension, int entityId);

    /** Tick-thread attached rocket. Actions reserve, publish/update, discard and detonate (0..3). */
    public static native int fireworkBoost(int owner, int wire, int dimension, int action, int item);

    /** Main-thread fishing line. A zero wire allocates, hookedWire -1 removes, 0 detaches, positive attaches. */
    public static native int fishHookPublish(int owner, int wire, int dimension,
                                              double x, double y, double z,
                                              double vx, double vy, double vz,
                                              int hookedWire, boolean biting);
    /** Add a pull impulse to the owner's target in the same dimension. */
    public static native boolean fishHookPull(int owner, int target, double ax, double ay, double az);
    /** Award actual fishing experience orbs near the owner. */
    public static native boolean fishHookXp(int owner, int amount);

    /** Tick-thread admission. Every returned positive ID must be committed or cancelled. */
    public static native int reserveArrow();
    /** Packed registry ID, amplifier, remaining ticks (8/8/16). No allocation for untreated mobs. */
    public static native int[] mobPotionEffects(int wire);
    /** Effect ID (48..55), flags (40..42), amplifier (32..39) and signed duration. */
    public static native long mobPotionState(int dimension, int wire, int effect);
    public static native long[] mobPotionStates(int dimension, int wire);
    public static native boolean updateMobPotion(int dimension, int wire, int effect, long expected, long next);
    /** A plugin explicitly shattered a live thrown potion. Emit once, before removal. */
    public static native boolean splashPotion(int wire);
    /** Nonnegative registry ID, -1 instant healing or -2 instant harm. Rechecks both handles. */
    public static native boolean potionOnMob(int source, int target, int effect, int duration, int amplifier, double amount);
    /** Null cancels a reservation (launch=true) or removes a published arrow. */
    public static native boolean writeArrow(int id, boolean launch, long[] fields);
    /** 22 words per loaded arrow. ID 0 selects the dimension, dimension -1 selects all. */
    public static native long[] arrowSnapshot(int dimension, int entityId);
    public static native long[] projectileByUuid(int dimension, long high, long low);
    /** Chunk queries use half-open XZ anchors. Other queries intersect the complete projectile box. */
    public static native long[] projectilesInBox(int dimension, double x0, double y0, double z0,
                                                 double x1, double y1, double z1, boolean anchors);
    public static native int[] arrowTrackers(int dimension, int entityId);

    /** Thirteen words per loaded experience orb. entityId=0 lists a world. rowHint=-1 omits the lookup hint. */
    public static native long[] orbSnapshot(int dimension, int entityId, int rowHint);
    /** Filter before serialization. radius=height=0 selects only anchors in the half-open X/Z range. */
    public static native long[] orbsInBox(int dimension, double x0, double y0, double z0,
                                          double x1, double y1, double z1, double radius, double height);
    /** Active players already sent this orb's spawn in the requested dimension. */
    public static native int[] orbTrackers(int dimension, int entityId);

    /** Seven words per loaded mob. A zero entityId selects the dimension's entire active set. */
    public static native long[] mobSnapshot(int dimension, int entityId);
    /** Adds one packed lifecycle word while retaining the original seven-word endpoint. */
    public static native long[] mobSnapshotWithTraits(int dimension, int entityId);
    /** Remaining slowness, poison and weakness ticks packed into three consecutive 16-bit words. */
    public static native long mobArrowEffects(int wire);
    /** UUID of the original feeder for an active love period, even after logout. */
    public static native long[] mobBreedCause(int dimension, int entityId);
    /** Bound wire, previous kill, portal present, portal X/Y/Z, vanilla phase. Null outside a fight world. */
    public static native long[] endDragonBattle();
    /** Read with -1, set with a non-negative tick count. Returns -1 for a detached player. */
    public static native int playerPortalCooldown(int playerWire, int ticks);

    /** Mob head slot (0 read, 1 replace) or daylight sensitivity (2 read, 3 off, 4 on).
     * A missing mob returns null. Slots include count, registry ID and the component patch. */
    public static native byte[] mobHead(int dimension, int wire, int op, byte[] value);
    /** Five ints per entry: x, y, z, current state, proposed state. Interior first, frame last. */
    public static native int[] worldPortalFrame(int dimension, int x, int y, int z);
    /** Under one store lock, compare the entire frame and publish the interior only if unchanged. */
    public static native boolean worldIgnitePortal(int dimension, int[] frame);
    /** Read the named disk document. An instance survives edits but not replacement at the same cell. */
    public static native byte[] worldBeacon(int dimension, int x, int y, int z);
    public static native long worldBeaconInstance(int dimension, int x, int y, int z, boolean validateLevel);
    public static native boolean worldWriteBeacon(int dimension, int x, int y, int z, long instance,
                                                   byte[] expected, byte[] proposal);
    /** Physical End gateway or spawner identity. Zero if no supported tile is loaded. */
    public static native long worldTileInstance(int dimension, int x, int y, int z);
    /** Match both the original instance and named NBT in the same transaction. */
    public static native boolean worldWritePhysicalTile(int dimension, int x, int y, int z, long instance,
                                                        byte[] expected, byte[] proposal);
    /** Complete named NBT of a loaded End gateway, or null. No implicit chunk load. */
    public static native byte[] worldEndGateway(int dimension, int x, int y, int z);
    /** Compares the original document and writes the entire replacement under the same store lock. */
    public static native boolean worldWriteEndGateway(int dimension, int x, int y, int z,
                                                       byte[] expected, byte[] proposal);
    /** Loaded spawner's named disk NBT, including the current countdown. Never loads a chunk. */
    public static native byte[] worldSpawner(int dimension, int x, int y, int z);
    /** Stale NBT, invalid spawn templates and unloaded destinations must be rejected atomically. */
    public static native boolean worldWriteSpawner(int dimension, int x, int y, int z,
                                                   byte[] expected, byte[] proposal);
    /** Additional End fight state: respawn phase ordinal, generated gateways, remaining death ticks. */
    public static native int[] endState();
    /** Zero requests a nearby dragon cloud. A positive ID commits one bottle after revalidation. */
    public static native int dragonBreath(int actor, int expectedWire);
    /** Each row: entity ID, base block XYZ, flags, beam XYZ, spawn origin. ID 0 selects all. */
    public static native int[] crystalSnapshots(int dimension, int entityId);
    public static native int[] crystalTrackers(int dimension, int entityId);
    /** One loaded End-ship frame: wire, anchor x/y/z, item id and rotation. */
    public static native int[] shipFrameSnapshot(int dimension, int entityId);
    /** One row per fireball: id, dimension, owner, player flag, xyz, velocity, power, age, fire, type (52/118). */
    public static native double[] worldFireballs(int dimension, int entityId);
    /** Operations remove, velocity xyz, power + incendiary flag, and owner ID + player flag. */
    public static native boolean worldFireballAction(int entityId, int operation, double[] values);
    /** Host thread only. Target wire id, target velocity xyz, movement direction, remaining steps. */
    public static native double[] worldShulkerFlight(int entityId);
    public static native int[] worldFireballTrackers(int dimension, int entityId);
    /** Powered, maximum fuse, elapsed fuse, blast radius, ignited, igniter, swell direction and revision. */
    public static native int[] creeperState(int dimension, int entityId);
    /** Compare-and-apply a power, fuse, radius, ignition or forced explosion request on the world thread. */
    public static native boolean creeperAction(int dimension, int entityId, int operation, int value, int revision);
    /** Enderman flags (0 scream, 1 stared) or movement (2 random, 3 toward target wire). */
    public static native boolean endermanAction(int wire, int operation, int value);
    /** Server-thread transaction on the End fight or a specific crystal. */
    public static native boolean endAction(int action, int[] arguments);
    /** 0 reserve an unpublished wire ID, 1 revalidate and publish, 2 abandon the reservation. */
    public static native int placeCrystal(int operation, int actor, int dimension, int x, int y, int z,
                                          int expectedState, int wire, int flags, int beamX, int beamY, int beamZ);
    /** Eight consecutive x/y/z/width/height tuples for a specific loaded parent. */
    public static native double[] endDragonParts(int dimension, int entityId);
    /** Type name, with native width, height and maximum health written to the destination. */
    public static native String mobType(int networkType, float[] dimensions);
    /** IDs of players already tracking this exact wire entity in the requested dimension. */
    public static native int[] mobTrackers(int dimension, int entityId);

    /** Players actually sent this item's current generation, identified by network ID. */
    public static native int[] itemDropTrackers(int dimension, int entityId);

    /** Observers which have received this exact player generation. Excludes self. */
    public static native int[] playerTrackers(int entityId);
    /** Main hand (1), off hand (3) or released (0), including replay on a fresh pairing. */
    public static native boolean publishActiveHand(int entityId, int flags);
    /** Bukkit-driven swings are also sent to the player's own connection. */
    public static native boolean publishPlayerSwing(int entityId, boolean offHand);
    /** The two effective stance bits. A plugin setter also updates the player's own client. */
    public static native boolean publishPlayerMotion(int entityId, int flags, boolean echo);
    /** AABB check against loaded, living, hostile overworld mobs. */
    public static native boolean worldBedSafe(int x, int y, int z);
    /** Exact two-part overworld bed CAS. Zero reports an unloaded or changed pair. */
    public static native long worldSetBedOccupied(int x, int y, int z, int head, int foot, boolean occupied);
    /** Publish an optional sleeping BlockPos alongside the actual player pose. */
    public static native boolean publishPlayerBed(int entityId, long position, boolean sleeping);
    /** Keep visibility by player UUID so reconnecting with a new network ID cannot bypass hiding. */
    public static native boolean playerVisibility(int viewer, long most, long least, boolean visible);

    /** {@code (III)I} —— 天空光原始值 0..15（Bukkit {@code getLightFromSky} 语义）。 */
    public static native int worldSkyLightAt(int x, int y, int z);

    /** Current overworld sky darkening, independent of chunk and block position. */
    public static native int worldSkyDarken();

    /** {@code (III)I} —— 方块光原始值 0..15（Bukkit {@code getLightFromBlocks} 语义）。 */
    public static native int worldBlockLightAt(int x, int y, int z);

    /**
     * {@code (III)I} —— 一次取三要素（{@code Block#getLightLevel} 热路径，1 次 JNI）：
     * <pre>packed = sky | (block &lt;&lt; 4) | (skyDarken &lt;&lt; 8)</pre>
     * {@code skyDarken} ∈ 0..11 为当前日光衰减（vanilla
     * {@code Level#calculateSkylightSubtracted} 等价式），原始亮度 =
     * {@code max(sky - skyDarken, block)}。
     */
    public static native int worldLightAt(int x, int y, int z);

    /**
     * {@code ()J} —— 逐区块光照缓存统计（诊断/证据）：4 个 16 位计数打包：
     * {@code hits | misses&lt;&lt;16 | computes&lt;&lt;32 | from_save&lt;&lt;48}。
     */
    public static native long worldLightCacheStats();

    /**
     * {@code ()J} —— 光照缓存一致性自检（证据）：把缓存结果与一次**同源重算**
     * 逐 nibble 比对。返回 {@code (chunks << 32) | mismatchedCells}。
     */
    public static native long worldLightVerify();

    /**
     * {@code (II[B)I} —— P1-05：Java → C++ PLAY 发包（唯一接线点）。
     *
     * <p>Java 侧把 Adventure Component 编码成 774 网络 NBT 字节后传入，
     * native 只负责「加帧 + 写到连接」，让 Adventure 语义与帧格式各自单一真源。
     *
     * @param target   {@code 0} = 广播给所有 PLAY 连接；{@code >0} = 只发给该 entityId 的连接
     * @param packetId 774 PLAY 状态下的 clientbound 包 ID（不含长度前缀）
     * @param payload  已编码的包体（不含包 ID / 长度前缀）
     * @return 实际写出成功的连接数；{@code -1} = 参数或编码错误（不静默）
     */
    public static native int sendPlayPacket(int target, int packetId, byte[] payload);

    /** Show a temporary signed book and restore the selected slot in the same outbound write. */
    public static native int openBookPreview(int target, int registryId, byte[] patch);

    /** Single-target packet. Rechecks the dimension while enqueuing against respawn and travel. */
    public static native int sendPlayPacketInDimension(int target, int dimension, int packetId, byte[] payload);

    /** Single viewer. Its dimension and committed chunk view must match at enqueue. */
    public static native int sendPlayPacketInChunk(int target, int dimension, int cx, int cz,
                                                  int packetId, byte[] payload);

    /** Maximum recipients per frame. Mirrors mc::net::kPlayDimensionBatchLimit. */
    public static final int PLAY_DIMENSION_BATCH_LIMIT = 256;
    /** Send to the first count IDs, each unique online recipient at most once. Empty never means broadcast. */
    public static native int sendPlayPacketInDimensionBatch(int[] targets, int count, int dimension,
                                                            int packetId, byte[] payload);

    /** Publish the runtime's current set of incoming channels. */
    public static native void setPlayPluginChannels(String[] channels);

    /** Snapshot of the channels advertised by one current PLAY connection. */
    public static native String[] getPlayPluginChannels(int target);

    /** Send one PLAY payload if the target connection has advertised the channel. */
    public static native void sendPlayPluginMessage(int target, String channel, byte[] payload);

    /** Queue 0x46 and publish the same position and confirmation id to the connection. */
    public static native int sendServerTeleport(int entityId, int teleportId, double x, double y,
                                                double z, float yaw, float pitch, int relatives);

    /** Compatibility entry for a runtime that writes its own position packet. */
    public static native void serverTeleport(int entityId, double x, double y, double z,
                                             double yaw, double pitch);

    /**
     * {@code doImmediateRespawn}（round 144）：Java 死亡处理（掉落/清背包/清 XP/清效果）
     * 完成后请求自动重生。native 置位连接槽的待处理标志；连接线程在确认本命 0x42
     * 死亡事件已写出后，合成 PERFORM_RESPAWN 走既有重生帧（0x50/0x46/0x66/0x65/0x3E），
     * 不等待客户端点死亡屏/发 0x0B。
     */
    public static native void requestImmediateRespawn(int entityId);

    /**
     * 运行期 gamerules 持久化（round 145）：把 Java 侧 {@code keepInventory} /
     * {@code doImmediateRespawn} 运行期标志镜像到 native（关停写 level.dat 用）。
     * 查询权威仍在 Java（PlayerDeathHandler）；纯 JVM 无 native 库时调用方忽略异常。
     */
    public static native void mirrorDeathRules(boolean keepInventory,
                                               boolean immediateRespawn);

    /** Mark a changed natural_health_regeneration rule for World.save() / shutdown. */
    public static native void mirrorNaturalRegeneration(boolean enabled);

    /**
     * 运行期 gamerules 持久化（round 146）：把 Java 侧 {@code max_block_modifications}
     * 覆盖值镜像到 native（关停写 level.dat 用）。下限 1；纯 JVM 无 native 库时调用方忽略异常。
     */
    public static native void mirrorMaxBlockModifications(int limit);

    // ==================================================================
    // 0-JNI 快路径（Unsafe 直读直写桥内存）
    // ==================================================================

    /** 直接读头部 {@code abi_version}（offset 0）。 */
    public static int unsafeAbi() {
        return (int) UnsafeAccess.getLong(requireBase() + BridgeLayout.ABI_VERSION);
    }

    /** 直接读头部 {@code tick_index}（offset 16，volatile 获取）。 */
    public static long unsafeTicks() {
        return UnsafeAccess.getLongVolatile(requireBase() + BridgeLayout.TICK_INDEX);
    }

    /**
     * 直接写一条命令记录到命令环（单生产者）。
     *
     * <p>步骤：读 {@code ring_capacity} / {@code ring_offset} / {@code ring_record_size} 与
     * 当前 {@code commands_pushed}（即 tail）。若 {@code tail - commands_consumed >= capacity}
     * 则背压返回 {@code -1}。否则记录地址 =
     * {@code base + ring_offset + ((tail & (capacity-1)) * record_size)}，依次写
     * {@code op/a/b/seq}，随后 {@code Unsafe.putLongVolatile(base + 32, tail + 1)} 发布。
     *
     * @return 分配的 {@code seq}（= 发布前的 tail），环满返回 {@code -1}
     */
    public static long submitUnsafe(long op, long a, long b) {
        final long base = requireBase();

        final long capacity = UnsafeAccess.getLong(base + BridgeLayout.RING_CAPACITY);
        if (capacity <= 0L || (capacity & (capacity - 1L)) != 0L) {
            // 容量为 0 或非 2 的幂：布局非法，直接背压
            return -1L;
        }
        long recordSize = UnsafeAccess.getLong(base + BridgeLayout.RING_RECORD_SIZE);
        if (recordSize <= 0L) {
            recordSize = BridgeLayout.RECORD_BYTES;
        }
        final long ringOffset = UnsafeAccess.getLong(base + BridgeLayout.RING_OFFSET);

        final long tail = UnsafeAccess.getLongVolatile(base + BridgeLayout.COMMANDS_PUSHED);
        final long consumed = UnsafeAccess.getLongVolatile(base + BridgeLayout.COMMANDS_CONSUMED);
        if (tail - consumed >= capacity) {
            return -1L; // 环满：不阻塞、不覆盖
        }

        final long recordAddr = base + ringOffset + ((tail & (capacity - 1L)) * recordSize);
        UnsafeAccess.putLong(recordAddr + BridgeLayout.REC_OP, op);
        UnsafeAccess.putLong(recordAddr + BridgeLayout.REC_A, a);
        UnsafeAccess.putLong(recordAddr + BridgeLayout.REC_B, b);
        UnsafeAccess.putLong(recordAddr + BridgeLayout.REC_SEQ, tail);

        // 记录写完后 release 发布：commands_pushed = tail + 1
        UnsafeAccess.putLongVolatile(base + BridgeLayout.COMMANDS_PUSHED, tail + 1L);
        return tail;
    }

    // ==================================================================
    // P15：Java→C++ 通知环（0-JNI 写路径的通知通道）
    // ==================================================================

    /** 通知环 magic："MCCMDRG1"（与 C++ 侧冻结值一致）。 */
    public static final long CMD_RING_MAGIC = 0x4D43434D44524731L;
    /** 通知环 abi（冻结）。 */
    public static final long CMD_RING_ABI = 1L;
    /**
     * 通知记录 flags（w2 高 32 位）：{@code BlockBreakEvent#setDropItems(false)} 抑制掉落。
     * 与 C++ {@code mc::net::kCmdRingFlagDropGuard} 逐位一致（"DRG\0"）。
     */
    public static final long CMD_RING_FLAG_DROP_GUARD = 0x44524700L;

    /** 通知环头字段偏移（相对环基址）。 */
    static final long CR_MAGIC    = 0L;
    static final long CR_ABI      = 8L;
    static final long CR_CAPACITY = 16L;
    static final long CR_HEAD     = 24L;
    static final long CR_TAIL     = 32L;
    static final long CR_DROPPED  = 40L;
    /** 记录区起点偏移（相对环基址）。 */
    static final long CR_RECORDS  = 64L;
    /** 单条记录字节数（冻结 32B）。 */
    static final int CR_RECORD_BYTES = 32;
    /** 记录内 u64 序号字段偏移（其余字段按 4×u64 打包，见 {@link #cmdRingPublish}）。 */
    static final long CR_REC_SEQ  = 24L;

    /** 通知环是否已挂载（magic/abi/capacity 全部校验通过）。 */
    private static volatile boolean cmdRingReady = false;
    private static long crHeadAddr;
    private static long crTailAddr;
    private static long crDroppedAddr;
    private static long crRecordBase;
    private static long crCapacity;
    private static long crCapacityMask;

    /** 热路径计数（单线程 Java，非 volatile；仅供诊断/证据，不影响语义）。 */
    private static long cmdRingWrites;
    private static long cmdRingFallbacks;

    /**
     * 读环境变量 {@code MCCHAJIAN_CMD_RING}（十进制地址；兼容
     * {@code -Dmcchajian.cmdRing}）→ 校验 magic/abi/capacity。
     *
     * <p>由 {@code StoreView.init()} 在挂载 store 视图后调用（环境变量缺失 = 正常，
     * 返回 {@code false} 并保持慢路径）。地址存在但头非法时抛
     * {@link IllegalStateException}（不静默降级）。
     *
     * @return {@code true} 通知环已就绪；{@code false} 未提供地址（保持 JNI 慢路径）
     */
    public static synchronized boolean initCmdRing() {
        cmdRingReady = false;
        String v = System.getenv("MCCHAJIAN_CMD_RING");
        if (v == null || v.trim().isEmpty()) {
            v = System.getProperty("mcchajian.cmdRing");
        }
        if (v == null || v.trim().isEmpty()) {
            return false;
        }
        final long addr;
        try {
            addr = Long.parseUnsignedLong(v.trim());
        } catch (NumberFormatException e) {
            throw new IllegalStateException("MCCHAJIAN_CMD_RING 非法地址: " + v, e);
        }
        if (addr == 0L) {
            return false;
        }
        final long magic = UnsafeAccess.getLong(addr + CR_MAGIC);
        if (magic != CMD_RING_MAGIC) {
            throw new IllegalStateException(String.format(
                    "cmd ring magic=0x%016x expected 0x%016x (base=0x%x)",
                    magic, CMD_RING_MAGIC, addr));
        }
        final long hAbi = UnsafeAccess.getLong(addr + CR_ABI);
        if (hAbi != CMD_RING_ABI) {
            throw new IllegalStateException(String.format(
                    "cmd ring abi=%d expected %d (base=0x%x)", hAbi, CMD_RING_ABI, addr));
        }
        final long cap = UnsafeAccess.getLong(addr + CR_CAPACITY);
        if (cap <= 0L || (cap & (cap - 1L)) != 0L) {
            throw new IllegalStateException(String.format(
                    "cmd ring capacity=%d 非法（须为正的 2 的幂）", cap));
        }
        crHeadAddr = addr + CR_HEAD;
        crTailAddr = addr + CR_TAIL;
        crDroppedAddr = addr + CR_DROPPED;
        crRecordBase = addr + CR_RECORDS;
        crCapacity = cap;
        crCapacityMask = cap - 1L;
        cmdRingWrites = 0L;
        cmdRingFallbacks = 0L;
        cmdRingReady = true;
        return true;
    }

    /** 通知环是否已挂载。 */
    public static boolean cmdRingReady() {
        return cmdRingReady;
    }

    /**
     * 预留一个记录槽（0 JNI）：若 {@code tail - head >= capacity} 返回 {@code -1}
     * （环满，调用方须回退 {@link #storeSet} 保证事件不丢），否则返回当前 tail
     * （单调递增的 seq，也是记录环槽位）。
     *
     * <p>Java 是唯一生产者，预留后到 {@link #cmdRingPublish} 之间环只可能变空，
     * 因此预留成功即保证 publish 成功。
     *
     * @return 预留的 tail（&ge; 0）或 {@code -1}（未挂载/环满）
     */
    public static long cmdRingReserve() {
        if (!cmdRingReady) {
            return -1L;
        }
        final long head = UnsafeAccess.getLongVolatile(crHeadAddr);
        final long tail = UnsafeAccess.getLongVolatile(crTailAddr);
        if (tail - head >= crCapacity) {
            return -1L;
        }
        return tail;
    }

    /**
     * 发布一条写通知（0 JNI）：写记录 {@code {x,y,z,newState,oldState,flags=0,seq}}，
     * 随后以 volatile 写推进 tail（release 发布）。
     *
     * <p>调用前必须已用同一条路径成功 {@link #cmdRingReserve()} 拿到 {@code tail}。
     */
    public static void cmdRingPublish(final long tail, final int x, final int y, final int z,
                                      final int newState, final int oldState) {
        final long rec = crRecordBase + ((tail & crCapacityMask) * CR_RECORD_BYTES);
        // 记录按 4×u64 打包（与 C++ 侧 w0/w1/w2/w3 一致），4 次 putLong 完成整条记录，
        // 比逐 u32 写少 3 次 Unsafe 调用（热路径）。
        UnsafeAccess.putLong(rec, ((long) x & 0xFFFFFFFFL) | (((long) y & 0xFFFFFFFFL) << 32));
        UnsafeAccess.putLong(rec + 8L,
                ((long) z & 0xFFFFFFFFL) | (((long) newState & 0xFFFFL) << 32));
        UnsafeAccess.putLong(rec + 16L, (long) oldState & 0xFFFFL); // flags=0
        UnsafeAccess.putLong(rec + CR_REC_SEQ, tail);
        // 记录写完后再 release 发布 tail（C++ 侧 acquire 后消费）
        UnsafeAccess.putLongVolatile(crTailAddr, tail + 1L);
        cmdRingWrites++;
    }

    /**
     * P0：{@code BlockBreakEvent#setDropItems(false)} 的**纯 Java 0-JNI 下行通知**。
     *
     * <p>写一条 flags 通知记录（{@code w2} 高 32 位 = {@link #CMD_RING_FLAG_DROP_GUARD}）：
     * C++ {@code store.cpp} 的 {@code cmd_ring_drain} 识别后登记"该坐标网络破块不掉落"，
     * 连接线程 sweep 确认掉落前消费登记项（不 spawn item entity）。
     * 与普通直写通知记录共用同一个环/记录布局，但**不落 store、不发 EV_BLOCK2**
     * （C++ 侧对 flags 记录直接 {@code continue}）。
     *
     * @return {@code true} = 已发布；{@code false} = 通知环未挂载/环满（不改语义，掉落按默认）
     */
    public static boolean cmdRingPublishDropGuard(final int x, final int y, final int z) {
        return cmdRingPublishDropGuard(0, x, y, z);
    }

    public static boolean cmdRingPublishDropGuard(int dimension, int x, int y, int z) {
        if (dimension < 0 || dimension > 2) return false;
        final long tail = cmdRingReserve();
        if (tail < 0L) {
            return false;
        }
        final long rec = crRecordBase + ((tail & crCapacityMask) * CR_RECORD_BYTES);
        UnsafeAccess.putLong(rec, ((long) x & 0xFFFFFFFFL) | (((long) y & 0xFFFFFFFFL) << 32));
        UnsafeAccess.putLong(rec + 8L, ((long) z & 0xFFFFFFFFL));  // newState 不用（=0）
        // w2 = flags<<32 | oldState(0)：C++ 读 w2 高 32 位为通知种类。
        UnsafeAccess.putLong(rec + 16L, (CMD_RING_FLAG_DROP_GUARD | dimension) << 32);
        UnsafeAccess.putLong(rec + CR_REC_SEQ, tail);
        UnsafeAccess.putLongVolatile(crTailAddr, tail + 1L);
        cmdRingWrites++;
        return true;
    }

    /** 记录一次"因环满/未挂载而回退 JNI storeSet"（诊断/证据用）。 */
    public static void noteCmdFallback() {
        cmdRingFallbacks++;
    }

    /** 通知环累计发布条数（诊断/证据用）。 */
    public static long cmdRingWrites() {
        return cmdRingWrites;
    }

    /** 通知环累计回退 JNI storeSet 次数（诊断/证据用）。 */
    public static long cmdRingFallbacks() {
        return cmdRingFallbacks;
    }

    /** 通知环累计丢弃数（C++ 侧写 +40；正常路径恒 0，防御性越界/dropped 计数）。 */
    public static long cmdRingDropped() {
        return cmdRingReady ? UnsafeAccess.getLong(crDroppedAddr) : 0L;
    }

    private static long requireBase() {
        final long base = Bootstrap.baseAddress();
        if (base == 0L) {
            throw new IllegalStateException("Bootstrap.start 尚未调用：桥基址 base=0");
        }
        return base;
    }
}
