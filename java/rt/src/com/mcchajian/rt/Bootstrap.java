package com.mcchajian.rt;

import com.mcchajian.rt.bukkit.BukkitBridge;
import com.mcchajian.rt.bukkit.McBlockPlaceEvent;
import com.mcchajian.rt.bukkit.McBlockState;
import com.mcchajian.rt.bukkit.McPluginManager;
import com.mcchajian.rt.bukkit.McWorld;
import com.mcchajian.rt.capability.AstriumNativeCapability;
import com.mcchajian.rt.capability.BukkitPluginsCapability;
import com.mcchajian.rt.capability.CapabilityRegistry;
import com.mcchajian.rt.capability.FabricModsCapability;
import com.mcchajian.rt.capability.ShadowLayerCapability;
import com.mcchajian.rt.entity.EntityProbe;
import com.mcchajian.rt.event.BlockEvent;
import com.mcchajian.rt.event.EventBus;
import com.mcchajian.rt.event.TickEvent;
import com.mcchajian.rt.inventory.MiningBreak;
import com.mcchajian.rt.store.StoreView;

import org.bukkit.Bukkit;
import org.bukkit.Server;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.block.BlockState;
import org.bukkit.entity.Player;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.server.ServerLoadEvent;
import org.bukkit.event.world.WorldLoadEvent;
import org.bukkit.event.world.WorldSaveEvent;
import org.bukkit.event.world.WorldUnloadEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.SimplePluginManager;

/**
 * Java 侧启动/节拍入口（冻结契约，见 docs/contracts/bridge-abi-v1.md §5）。
 *
 * <p>宿主调用顺序：
 * {@code bridge_create -> RegisterNatives -> Bootstrap.start(base) ->
 * 循环{ begin_tick; Bootstrap.onTick; drain_commands } -> Bootstrap.shutdown -> destroy}。
 */
public final class Bootstrap {

    private Bootstrap() {
    }

    private static final int  DEFAULT_TICKS = 40;
    private static final String DEFAULT_PLUGIN = "com.mcchajian.demo.DemoPlugin";

    // ---- 诊断探针开关（默认关闭；不改变任何玩法/契约行为）----
    /** 探针系统属性：{@code 1} = 开，{@code 0} = 强制关（旧语义，优先级最高）。 */
    private static final String PROBE_PROP = "mcchajian.probe";
    /** 探针环境变量：宿主 {@code --probe} 在 JVM 创建前设为 {@code 1}（额外 [perf] 诊断）。 */
    private static final String PROBE_ENV = "MCCHAJIAN_PROBE";
    /** 生产裁剪开关：宿主 {@code --no-probe} 在 JVM 创建前设为 {@code 1}（跳过全部诊断探针）。 */
    private static final String NO_PROBE_ENV = "MCCHAJIAN_NO_PROBE";

    private static long base = 0L;
    private static boolean started = false;

    private static McPlugin plugin;
    private static String   pluginName = "";

    private static volatile long tickCount = 0L;

    /** Monotonic host tick for player cooldowns. No JNI poll per player. */
    public static long playerTick() { return tickCount; }
    private static long lastNativeTicks = -1L;
    private static long lastUnsafeTicks = -1L;
    /**
     * P15/P16：A/B 校准得到的 {@code nativeReadTicks - unsafeTicks} 差值。
     *
     * <p>P16：校准从"tick 0 之前"移到<b>首个 tick&gt;0</b>（见 {@link #initTickCalibration()}）；
     * 校准之后 tick 循环里不再调用 JNI {@code readTicks}，汇总行的 {@code nativeReadTicks}
     * 用 {@code unsafeTicks + 本差值} 推导。
     */
    private static long tickNativeDelta = 0L;

    /** P16：readTicks A/B 校准是否已在首个非零 tick 完成（只做一次）。 */
    private static boolean tickCalibrated = false;
    private static long commandsSubmitted = 0L;
    private static int  expectedTicks = DEFAULT_TICKS;
    private static boolean summaryPrinted = false;

    // ---- P4b：事件消费累计（每次 onTick 消费本 tick 的 EV_TICK/EV_BLOCK）----
    /** 已消费的 EV_TICK 条数。 */
    private static long eventTicks = 0L;
    /** 已消费的 EV_BLOCK 条数。 */
    private static long eventBlocks = 0L;
    /** 已取消（cancelled=true）的 EV_BLOCK 条数（events-v2）。 */
    private static long eventCancelled = 0L;
    /** events 汇总行是否已打印（保证只打一次）。 */
    private static boolean eventsPrinted = false;

    // ---- P8b-3：EV_BLOCK2（真实坐标）消费累计（契约 event-dual-decode-v1 §2/§3）----
    /** 已消费的 EV_BLOCK2 条数。 */
    private static long eventBlocks2 = 0L;
    /** sample 行最多记录的坐标个数（契约：最多 3 个）。 */
    private static final int BL2_SAMPLE_MAX = 3;
    /** 前 {@value #BL2_SAMPLE_MAX} 条 EV_BLOCK2 的解码坐标（x,y,z 三元组平铺）。 */
    private static final int[] BL2_SAMPLE = new int[BL2_SAMPLE_MAX * 3];
    /** events2 汇总行是否已打印（保证只打一次）。 */
    private static boolean events2Printed = false;
    /** P0：PlayerInteractEvent 取消 → 后续破块/放块被阻止的次数（证据计数）。 */
    private static long interactCancelledBreaks = 0L;
    private static long interactCancelledPlaces = 0L;
    /** P0：交互取消日志限流计数（前 8 条 + 每 100 条）。 */
    private static long interactCancelLogs = 0L;

    // ---- 事件生产者修复（2026-12-11）：EV_ENTITY_DAMAGE → 真实 EntityDamageEvent ----
    /** 已派发的真实 {@code EntityDamageEvent} 条数（= 真实客户端攻击实体次数）。 */
    private static long entityDamageDispatched = 0L;
    /** 被插件取消并已 JNI 回滚 C++ 结算的次数。 */
    private static long entityDamageCancelled = 0L;
    /** 死亡且未被取消 → 已派发 {@code EntityDeathEvent} 的次数。 */
    private static long entityDeathDispatched = 0L;
    /** 受害者已离线/未知 entity id 而跳过的次数（不伪造事件对象）。 */
    private static long entityDamageOrphan = 0L;
    /** 逐条 `[damage]` 日志限流计数（前 8 条 + 每 100 条；默认无网络时零输出）。 */
    private static long entityDamageLogs = 0L;
    /** 事件消费复用缓冲：每条 4 个 long（type/a/b/reserved），一次最多取 256 条。 */
    private static final int EVENT_BATCH = 256;
    private static final long[] EVENT_BUF = new long[EVENT_BATCH * 4];

    // ---- P1-14：网络放块（EV_BLOCK_PLACE）→ 真实 BlockPlaceEvent ----
    /** 已消费的 EV_BLOCK_PLACE 条数（= 已派发 BlockPlaceEvent 数）。 */
    private static long eventPlaces = 0L;
    /** 网络放块事件被插件取消（并已 A-7 回滚）的次数。 */
    private static long placeCancelled = 0L;
    /**
     * `[place]` 事件构造+派发耗时（ns）。前 {@value #PLACE_COLD_SAMPLES} 个事件包含
     * 类加载/JIT 冷启动（毫秒级），单列 cold_avg_ns；avg/max_dispatch_ns 只统计热路径
     * 样本，性能数字不会被冷启动污染（也更接近稳态）。
     */
    private static final int PLACE_COLD_SAMPLES = 10;
    private static long placeDispatchSamples = 0L;
    private static long placeColdNs = 0L;
    private static long placeColdCount = 0L;
    private static long placeWarmNs = 0L;
    private static long placeWarmCount = 0L;
    private static long placeDispatchMaxNs = 0L;
    /** `[place]` 取消回滚（A-7 storeApplySilent）耗时：首个含 JIT 冷启动，单列。 */
    private static long placeRollbackSamples = 0L;
    private static long placeRollbackFirstNs = -1L;
    private static long placeRollbackNs = 0L;
    private static long placeRollbackCount = 0L;
    private static long placeRollbackMaxNs = 0L;
    /** `[place]` 汇总行是否已打印（保证只打一次）。 */
    private static boolean placesPrinted = false;
    /** 已打印的逐事件 `[place]` 明细条数（前 8 条 + 每 100 条一条；避免真实放块刷爆日志）。 */
    private static long placeEventLogs = 0L;
    /** 逐事件明细的"前 N 条"上限（与 acceptor 的 net 日志限流风格一致）。 */
    private static final long PLACE_EVENT_LOG_FIRST = 8L;
    /** 逐事件明细的"每 N 条"步长（0 表示只打前 N 条）。 */
    private static final long PLACE_EVENT_LOG_STRIDE = 100L;
    /** P1-14：opt-in 微基准模式（true 时 dispatchBukkitPlace 只构造+派发，不打印/不累计）。 */
    private static volatile boolean placeBenchActive = false;
    /** P1-14：微基准开关（迭代数；未设置 = 不运行、不打印）。 */
    private static final String PLACE_BENCH_ENV = "MCCHAJIAN_BENCH_PLACE_EVENT";

    // ---- P5a：事件总线（同步单线程；插件构造时注册监听器）----
    /** 本进程事件总线；每次 {@link #start(long)} 重建，插件在构造器里注册监听器。 */
    private static EventBus eventBus = new EventBus();

    // ---- 能力注册表（兼容层懒加载；默认零激活、零日志）----
    /**
     * 本进程能力注册表：Bukkit 插件 / Fabric-Forge 模组 / 影子层 / Astrium 原生。
     *
     * <p>每次 {@link #start(long)} 重建；只有被环境变量/系统属性请求的能力才会激活。
     * 默认运行（无 {@code --plugins}/{@code --mods}/{@code --astrium-plugins}）时所有能力
     * 都不激活：{@code com.mcchajian.rt.mod.ModLoader}/{@code com.mcchajian.rt.plugin.PluginLoader}
     * 等加载器类不会被类加载，也不产生任何
     * {@code [cap]}/{@code [mod]}/{@code [plugin]} 行。</p>
     */
    private static CapabilityRegistry capabilityRegistry;

    // ---- P5b：Bukkit 事件桥（EV_BLOCK -> BlockBreakEvent -> 取消回写）----
    /** 真实的最小 Bukkit 插件管理器（派发原生 Bukkit 事件）。 */
    private static McPluginManager bukkitPluginManager;
    /** Server 动态代理（getPluginManager 返回上面的实例）。 */
    private static Server bukkitServer;
    /** 代表当前插件的 Plugin 代理（供 registerEvents 使用）。 */
    private static Plugin bukkitPlugin;
    /** P6a：代表本机玩家的 Player 代理（合成 PlayerJoinEvent 用）。 */
    private static Player bukkitPlayer;
    /** P6d：本进程唯一的 {@link McWorld} 单例（玩家与实体的 getWorld/getLocation 共用）。 */
    private static McWorld bukkitWorld;
    /** P6a：PlayerJoinEvent 是否已在本进程合成分发（tick 0 只发一次）。 */
    private static boolean joinDispatched = false;
    /** P6c：实体 + 打击流程是否已跑（tick 7 只跑一次）。 */
    private static boolean entityProbed = false;
    /** 已构造并分发的 Bukkit 事件数（累计）。 */
    private static long bukkitDispatched = 0L;
    /** 分发结束时处于取消状态的 Bukkit 事件数（累计）。 */
    private static long bukkitCancelled = 0L;
    /** {@code [bukkit]} 汇总行是否已打印（保证只打一次）。 */
    private static boolean bukkitPrinted = false;

    /**
     * 保存桥基址、校验 ABI、加载并实例化插件，打印启动横幅。
     *
     * @param baseAddress 宿主映射的桥内存基址（由 {@code mc_bridge_base()} 提供）
     */
    public static synchronized void start(long baseAddress) {
        if (baseAddress == 0L) {
            throw new IllegalStateException("Bootstrap.start 收到非法基址 base=0");
        }
        base = baseAddress;

        // round 145：从 level.dat 的 game_rules 恢复 Java 侧运行期规则（keepInventory /
        // doImmediateRespawn）；纯 JVM/无存档时保持默认 false。native 侧由宿主启动时加载。
        com.mcchajian.rt.bukkit.McWorld.initRuntimeGamerulesFromLevelDat();

        // 额外性能诊断（--probe 才输出 [perf] 行；不改变任何既有输出/行为）
        final long perfT0 = probeExtraEnabled() ? System.nanoTime() : 0L;
        final long[] perf = (perfT0 != 0L) ? new long[12] : null;
        if (perf != null) {
            perf[0] = perfT0;
        }

        // ---- 启动优化：Material 巨型枚举 <clinit> 与启动期其余 Java 工作并行 ----
        // Material（2,121 个枚举常量 / <clinit> 远超 HotSpot HugeMethodLimit 8000）
        // 纯解释执行，单项 ≈200 ms，是本进程 Java 启动的最大单项。它与"事件环/桥/
        // 插件类加载"等后续初始化**无数据依赖**，故在启动最初起一条**瞬时预热线程**
        // 让 JVM 并行完成该类的静态初始化；主线程继续做桥与插件准备，真正首次用到
        // Material 时由 JVM 的类初始化同步机制自然汇合。
        // 不改变任何可观察行为：线程不输出、不碰桥内存；类初始化完成后立即结束
        // （非常驻线程，空闲线程数不变）。预热失败不致命（首次使用会再次如实报错）。
        Thread materialWarmup = null;
        try {
            materialWarmup = new Thread(new Runnable() {
                @Override
                public void run() {
                    try {
                        Class.forName("org.bukkit.Material", true,
                                Bootstrap.class.getClassLoader());
                        // Both generated item tables depend only on the initialized
                        // enum. Decode them here, before the first block loot tick.
                        com.mcchajian.rt.inventory.ItemComponentDefaults.indexOf(Material.AIR);
                        com.mcchajian.rt.inventory.ItemRegistryIds.idOf(Material.AIR);
                    } catch (Throwable ignored) {
                        // 预热失败不致命：真正首次使用时 JVM 会再次初始化并如实报错
                    }
                }
            }, "mc-material-warmup");
            materialWarmup.setDaemon(true);
            materialWarmup.start();
        } catch (Throwable ignored) {
            materialWarmup = null;
        }

        // 事件环：绑定桥基址（与是否装载世界无关）
        EventRing.init(baseAddress);

        // 读桥头 abi_version 校验（证明内存布局可用）
        final int abi = (int) UnsafeAccess.getLong(base + BridgeLayout.ABI_VERSION);
        if (abi != BridgeLayout.ABI_EXPECTED) {
            throw new IllegalStateException(
                    "ABI 不一致：header.abi_version=" + abi + "，期望 " + BridgeLayout.ABI_EXPECTED);
        }

        // 复位状态（支持同一进程重复 start）
        tickCount = 0L;
        lastNativeTicks = -1L;
        lastUnsafeTicks = -1L;
        tickNativeDelta = 0L;
        tickCalibrated = false;
        commandsSubmitted = 0L;
        summaryPrinted = false;
        eventTicks = 0L;
        eventBlocks = 0L;
        eventCancelled = 0L;
        eventsPrinted = false;
        // P8b-3：EV_BLOCK2 计数/样例复位（同一进程重复 start 时不残留）
        eventBlocks2 = 0L;
        events2Printed = false;
        java.util.Arrays.fill(BL2_SAMPLE, 0);
        // 事件生产者修复：伤害事件计数复位（同一进程重复 start 时不残留）
        entityDamageDispatched = 0L;
        entityDamageCancelled = 0L;
        entityDeathDispatched = 0L;
        entityDamageOrphan = 0L;
        entityDamageLogs = 0L;
        // 新建事件总线：插件在构造器里注册监听器（须在实例化插件之前就绪）
        eventBus = new EventBus();
        // Bukkit 调度器：每轮 start 重建（优雅关闭上一轮线程池 + 取消残留任务）。
        // 默认运行（无插件、无异步任务）时零线程、零输出 —— 43 行默认输出不变。
        com.mcchajian.rt.bukkit.ChunkRequests.reset();
        com.mcchajian.rt.bukkit.PlayerTeleports.reset();
        com.mcchajian.rt.bukkit.Fishing.reset();
        com.mcchajian.rt.bukkit.RocketBoost.reset();
        com.mcchajian.rt.bukkit.FireballEvents.reset();
        com.mcchajian.rt.bukkit.PotionImpacts.reset();
        com.mcchajian.rt.scheduler.McScheduler.reset();
        // P5b：复位 Bukkit 桥状态，创建 SimplePluginManager 与 Server 代理（先于插件实例化）
        bukkitDispatched = 0L;
        bukkitCancelled = 0L;
        bukkitPrinted = false;
        // 兼容层懒加载：同一进程重复 start 时，先逆序卸载上一次已激活的能力
        // （插件/模组/影子层）。首个 start 时 capabilityRegistry==null → 零动作、零输出；
        // 默认运行（无任何请求）从不加载 PluginLoader/ModLoader，故这里不再直接调用
        // PluginLoader.disableAll()（那会让插件加载器类在默认运行里被类加载）。
        if (capabilityRegistry != null) {
            capabilityRegistry.deactivateAll();
        }
        bukkitPluginManager = new McPluginManager();
        // 事件系统（handlerlist 任务）：PlayerMoveEvent 在连接线程同步派发（取消必须在
        // 同一移动包内生效），因此任何真实连接进 PLAY 之前必须已绑定插件管理器。
        com.mcchajian.rt.event.PlayerEventDispatcher.bind(bukkitPluginManager);
        bukkitServer = BukkitBridge.createServer(bukkitPluginManager, "mcchajian");
        bukkitPlugin = null;
        // P6d：先创建唯一 McWorld 单例，再据此创建真实类 McPlayer（getWorld/getLocation 非 null）。
        bukkitWorld = new McWorld();
        bukkitPlayer = BukkitBridge.createPlayer(bukkitWorld);
        // P6b：把插件管理器与 Player 句柄注入 BukkitBridge，供 McBlock.setType 合成
        // BlockPlaceEvent 时同步派发使用（必须在任何 tick/插件写入之前就绪）。
        BukkitBridge.installRuntime(bukkitPluginManager, bukkitPlayer);
        // L-P2-04：合成玩家是"无真实连接"的回退句柄；登记给 PlayerRegistry 后 drain
        // 启动竞态窗口里已经进 PLAY 的真实连接（每条连接各自一个 McPlayer）。
        com.mcchajian.rt.player.PlayerRegistry.setFallback(
                (com.mcchajian.rt.bukkit.McPlayer) bukkitPlayer);
        com.mcchajian.rt.player.PlayerRegistry.onServerReady();
        // 查找性能探针（仅 MCCHAJIAN_PLAYER_BENCH=1 时运行并打印一行；默认零输出）。
        com.mcchajian.rt.player.PlayerRegistry.runLookupBenchIfRequested();
        joinDispatched = false;
        entityProbed = false;
        benchSteadyDone = false;
        expectedTicks = readIntProperty("mcchajian.ticks", DEFAULT_TICKS);
        if (perf != null) {
            perf[1] = System.nanoTime();
        }

        // 读系统属性加载插件
        if (perf != null) {
            perf[2] = System.nanoTime();
        }
        String cls = System.getProperty("mcchajian.plugin.class");
        if (cls == null || cls.trim().isEmpty()) {
            cls = DEFAULT_PLUGIN;
        }
        cls = cls.trim();
        final boolean perfOn = perf != null;
        final long perfPl0 = perfOn ? System.nanoTime() : 0L;
        long perfPl1 = 0L;
        long perfPl2 = 0L;
        try {
            Class<?> c = Class.forName(cls);
            perfPl1 = perfOn ? System.nanoTime() : 0L;
            Object o = c.getDeclaredConstructor().newInstance();
            perfPl2 = perfOn ? System.nanoTime() : 0L;
            if (!(o instanceof McPlugin)) {
                throw new IllegalStateException("插件类未实现 McPlugin: " + cls);
            }
            plugin = (McPlugin) o;
            pluginName = plugin.name();
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("无法实例化插件 " + cls + ": " + e, e);
        }
        if (perfOn) {
            final long perfPl3 = System.nanoTime();
            System.out.printf(java.util.Locale.ROOT,
                    "[perf] java.plugin_parts classload=%.2f new=%.2f name=%.2f%n",
                    (perfPl1 - perfPl0) / 1e6, (perfPl2 - perfPl1) / 1e6,
                    (perfPl3 - perfPl2) / 1e6);
        }
        if (perf != null) {
            perf[3] = System.nanoTime();
        }

        // P5b：插件若同时是 Bukkit Listener，则用 SimplePluginManager 注册其 @EventHandler 方法
        if (plugin instanceof Listener && bukkitPluginManager != null) {
            bukkitPlugin = BukkitBridge.createPlugin(pluginName, bukkitServer);
            bukkitPluginManager.registerEvents((Listener) plugin, bukkitPlugin);
        }
        if (perf != null) {
            perf[4] = System.nanoTime();
        }

        started = true;
        System.out.printf("[java] abi=%d base=0x%x%n", abi, base);
        System.out.println("[java] plugin=" + pluginName);
        if (perf != null) {
            perf[5] = System.nanoTime();
        }

        // P1（A-5）：default state 诊断行（新增）——必须用**非 DIRT** 材料才验得到 A-5：
        // DIRT 的 minState==defaultState==10，故既有门禁（只测 DIRT）看不见“default 退化为 min”。
        // grass_block 在 blocks.json 中 min=8、default=9：若 defaultState 退化为 minState，
        // 本行会打出 8 而不是 9。挂载/非挂载两套运行都在此打印（start() 的公共早期路径）；
        // 表缺失时打印 unavailable，绝不猜值。
        // 第 7 轮 P1：本行不再经名字表（已删），直接 Material.GRASS_BLOCK →
        // BlockRegistry.stateOfMaterial（ordinal 数组 + default 表直读），仍是 9 而非 8。
        // （--probe 时用 perf[] 分段计数量注册表/Material 首次初始化成本）
        try {
            System.out.println("[reg] default grass_block="
                    + BlockRegistry.stateOfMaterial(Material.GRASS_BLOCK));
        } catch (IllegalStateException e) {
            System.out.println("[reg] default grass_block=unavailable");
        }
        if (perf != null) {
            perf[6] = System.nanoTime();
        }

        // 世界块（P2）：定位 + 校验。失败只打印并跳过探针，绝不打断 G1 主流程。
        boolean worldReady = false;
        try {
            WorldView.init(base);
            worldReady = true;
        } catch (Throwable t) {
            System.out.println("[java] world init failed: " + describe(t));
        }

        // P7c：Store 视图（真实存档镜像）。未挂载时仅打印 attached=0，既有行为不变。
        // 交叉校验必须在 runProbeIfEnabled() 之前执行——WorldProbe 末尾 probeResetInitial()
        // 会把 64³ world 块重置为算术模式，之后与 fixture 比对必然失败。
        boolean storeAttached = false;
        try {
            storeAttached = StoreView.init();
        } catch (Throwable t) {
            System.out.println("[java] store view init failed: " + describe(t));
        }
        if (storeAttached) {
            System.out.printf("[storeview] attached=1 chunks=%d bytes=%d abi=%d%n",
                    StoreView.chunks(), StoreView.bytes(), StoreView.abi());
            // P8b-5：attach 模式失真检测——校验读源已切到 store（64³ 已退役）。
            System.out.println("[world] attach-state=store");
            runStoreSample();
            // 诊断探针：默认执行；生产裁剪（--no-probe / MCCHAJIAN_NO_PROBE=1）时跳过。
            if (worldReady && !diagnosticsDisabled()) {
                runStoreCrosscheck();
            }
            // The P8a probe changes a real block. Require explicit diagnostic opt-in.
            if (probeExtraEnabled()) {
                runStoreWrite();
            }
            if (!diagnosticsDisabled()) {
                runStoreGetTypeBenchmark();
            }
            // P15：写路径基准（仅当宿主环境变量 MCCHAJIAN_BENCH_WRITE=<ops> 时启用，
            // 默认不打印任何新行 → 既有门禁输出逐字不变）。
            runStoreWriteBenchmarkIfRequested();
        } else {
            System.out.println("[storeview] attached=0");
        }

        // P8b-5：挂载真实存档时，64³ 的一切启动期合法用途（交叉校验）已在上面完成；
        // 此处正式退役 64³ 职责——此后任何残留 WorldView.rawState/WorldView.setState 调用
        // 一律短路（读 0 / 写 false、不触碰内存）。非挂载模式不退役，行为逐字不变。
        if (StoreView.isAttached()) {
            WorldView.retire();
        }
        if (perf != null) {
            perf[7] = System.nanoTime();
        }

        // Enable add-ons only after both world views have been initialized.
        Bukkit.setServer(bukkitServer);
        Bukkit.setPluginManager(bukkitPluginManager);
        capabilityRegistry = new CapabilityRegistry();
        capabilityRegistry.register(new ShadowLayerCapability());
        capabilityRegistry.register(new BukkitPluginsCapability(bukkitPluginManager, bukkitServer));
        capabilityRegistry.register(new FabricModsCapability(), ShadowLayerCapability.ID);
        capabilityRegistry.register(new AstriumNativeCapability());
        capabilityRegistry.activateRequested();
        if (capabilityRegistry.anyRequested() || CapabilityRegistry.reportWanted()) {
            System.out.println(capabilityRegistry.report());
        }
        // Forge：RegisterCommandsEvent（mod 订阅者已登记、命令表就绪后派发一次）。
        // 只在游戏总线有订阅者时才触碰命令表 —— 默认运行不创建/不遍历命令表，零开销。
        if (com.mcchajian.rt.mod.forge.ForgeGameEvents.hasGameSubscribers()) {
            final org.bukkit.command.SimpleCommandMap forgeCommandMap =
                    com.mcchajian.rt.command.CommandRegistry.commandMap();
            com.mcchajian.rt.mod.forge.ForgeGameEvents.postRegisterCommands(
                    forgeCommandMap,
                    com.mcchajian.rt.mod.forge.ForgeGameEvents.COMMAND_SELECTION_DEDICATED,
                    forgeCommandMap.getCommands().size());
        }
        // 事件系统：真实 WorldLoadEvent（世界数据就绪后一次；只在有监听器时派发）。
        dispatchWorldLoad();
        if (perf != null) {
            perf[8] = System.nanoTime();
        }

        // 探针：默认执行，-Dmcchajian.probe=0 关闭；世界块未就绪则跳过。
        // 注意（性能审计轮）：这些行是**门禁断言**的一部分（g3a/p7c/p8a），默认必须
        // 逐字打印；生产裁剪用反向开关 --no-probe / MCCHAJIAN_NO_PROBE=1。
        if (worldReady) {
            if (StoreView.isAttached()) {
                // 挂载真实存档时，64³ 世界的算术探针不再适用（world 块已被装载为 fixture）
                if (!diagnosticsDisabled()) {
                    System.out.println("[world] scan skipped (store attached)");
                }
            } else {
                runProbeIfEnabled();
            }
        }

        // P6a：真实句柄基准（1,000,000 次 McBlock.getType()）——门禁断言行
        // （[hold] getType 被 p6a/p6b/p6c/p6d 断言），默认执行；--no-probe 时跳过。
        if (perf != null) {
            perf[9] = System.nanoTime();
        }
        if (!diagnosticsDisabled()) {
            runHoldBenchmark();
        }
        // P1-14：网络放块 BlockPlaceEvent 派发 / 取消回滚（A-7）微基准。
        // 仅当环境变量 MCCHAJIAN_BENCH_PLACE_EVENT=<ops> 时运行并打印；默认完全静默，
        // 默认 43 行输出逐字不变（与既有 [hold] settype 基准同一模式）。
        runPlaceEventBenchmarkIfRequested();
        if (perf != null) {
            perf[10] = System.nanoTime();
        }

        // P6d：Bootstrap.start 末尾打印世界句柄行（句柄统一，只新增不改既有）。
        System.out.printf("[world] handle=%s name=%s min=%d max=%d%n",
                bukkitWorld.getClass().getSimpleName(), bukkitWorld.getName(),
                bukkitWorld.getMinHeight(), bukkitWorld.getMaxHeight());

        // Material 预热线程在插件类加载阶段已自然汇合（Material 首次使用处），此处只做
        // 兜底 join（正常为 0 等待）——保证 start() 返回前预热线程一定结束。
        if (materialWarmup != null) {
            try {
                materialWarmup.join(5000L);
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
            }
        }

        // 额外性能诊断（--probe）：分段耗时（只新增行；默认输出不变）。
        if (perf != null) {
            perf[11] = System.nanoTime();
            System.out.printf(java.util.Locale.ROOT,
                    "[perf] java.segments eventring_bridge=%.2f plugin_load=%.2f"
                    + " plugin_class=%.2f register=%.2f header=%.2f registry=%.2f"
                    + " views=%.2f capabilities=%.2f probe=%.2f hold=%.2f tail=%.2f"
                    + " total=%.2f%n",
                    (perf[1] - perf[0]) / 1e6, (perf[2] - perf[1]) / 1e6,
                    (perf[3] - perf[2]) / 1e6, (perf[4] - perf[3]) / 1e6,
                    (perf[5] - perf[4]) / 1e6, (perf[6] - perf[5]) / 1e6,
                    (perf[7] - perf[6]) / 1e6, (perf[8] - perf[7]) / 1e6,
                    (perf[9] - perf[8]) / 1e6, (perf[10] - perf[9]) / 1e6,
                    (perf[11] - perf[10]) / 1e6, (perf[11] - perf[0]) / 1e6);
        }

        // P15/P16：readTicks A/B 校准不在启动期做（tick 0 之前 native/unsafe 恒为 0，
        // 断言名存实亡）——改到【首个 tick>0】的 onTick 里做一次，见 initTickCalibration()。

        // 事件系统：真实 ServerLoadEvent(STARTUP)（插件/模组已激活、世界已就绪后一次；
        // 只在有监听器时派发 → 默认运行零输出、计数不变）。
        dispatchServerLoad();
    }

    // ==================================================================
    //  fix-command-visual：Java → native 的状态回同步（native 连接线程 upcall 拉取）
    //
    //  方向说明（为什么不是 NativeBridge native 方法）：JNI native 方法 = Java → C++；
    //  这里需要的是 **C++ 主动读取 Java 侧权威状态**（与 PlayerRegistry.onJoin/onMove
    //  同一类 upcall），只需要 native 侧 FindClass + GetStaticMethodID，不需要
    //  RegisterNatives（加 native 方法反而会让既有绑定计数漂移）。
    //
    //  Native reads explicit game mode revisions before creative interactions.
    //  A modern host owns the whole teleport transaction. Only the legacy
    //  host fallback and standalone JVM tests use PENDING_TELEPORT.
    // ==================================================================

    /** 每个真实连接玩家的「游戏模式显式设置」状态：{@code [version, gamemodeOrdinal]}。 */
    private static final java.util.concurrent.ConcurrentHashMap<Integer, long[]> GAME_MODE_SYNC =
            new java.util.concurrent.ConcurrentHashMap<>();
    /** Java 侧 /tp 待 native 采纳的服务端权威位置：{@code [x,y,z,yaw,pitch,nanos]}。 */
    private static final java.util.concurrent.ConcurrentHashMap<Integer, double[]> PENDING_TELEPORT =
            new java.util.concurrent.ConcurrentHashMap<>();
    /**
     * 待采纳位置的有效期：native 只在下一次移动包里采纳，客户端 20 Hz ⇒ 正常 &lt;50 ms。
     * 给足两分钟的原因：协议探针/人工慢客户端可能隔几秒才发下一包（网络抖动/断点），
     * 采纳迟到的正确位置永远比"服务端停在旧位置"好；超时只是防止玩家早已断线时留下
     * 一条永不消费的陈旧位置（entity_id 每连接递增，正常不会命中别人的旧值）。
     */
    private static final long PENDING_TELEPORT_TTL_NS = 120_000_000_000L;

    /**
     * 网络层拉取「该玩家游戏模式同步状态」：返回 {@code (version &lt;&lt; 8) | gamemode}。
     *
     * <p>{@code version = 0} ⇒ 本进程内该玩家从未被 {@code setGameMode} 改过——
     * native 应继续用 Join Game 的会话模式（不覆盖）。{@code -1} = 非法 id / 无该玩家。
     *
     * <p>由 native 连接线程在 0x37 闸门判定前调用（每个 0x37 一次；0x37 是玩家手动点击
     * 创造物品栏，不在 20 Hz 热路径上）。
     */
    public static long pullGameModeSync(final int entityId) {
        if (entityId <= 0) {
            return -1L;
        }
        final long[] entry = GAME_MODE_SYNC.get(Integer.valueOf(entityId));
        if (entry == null || entry.length < 2) {
            return 0L;  // version=0：从未显式改过 → native 保持会话模式
        }
        return (entry[0] << 8) | (entry[1] & 0xFFL);
    }

    /**
     * {@code McPlayer.setGameMode()} 成功改到新模式后登记（version 递增）。
     *
     * <p>只登记真实连接玩家（{@code entityId > 0}）；合成回退玩家无网络身份，不登记。
     */
    public static void noteGameModeChanged(final int entityId, final int gamemodeOrdinal) {
        if (entityId <= 0) {
            return;
        }
        GAME_MODE_SYNC.compute(Integer.valueOf(entityId), (key, previous) -> {
            final long version = (previous == null) ? 1L : previous[0] + 1L;
            return new long[] {version, (long) (gamemodeOrdinal & 0x03)};
        });
    }

    /**
     * Current PlayerRegistry initializes the mode before PlayerJoinEvent. A late
     * native login confirmation must not override a decision made by a listener.
     */
    public static int applyGameModeFromServer(int entityId, int mode) {
        if (entityId <= 0 || mode < 0 || mode > 3) return -1;
        final var player = com.mcchajian.rt.player.PlayerRegistry.get(entityId);
        return player == null ? 0 : 1;
    }

    public static void forgetPlayerSync(int entityId) {
        GAME_MODE_SYNC.remove(entityId);
        PENDING_TELEPORT.remove(entityId);
    }

    /**
     * {@code McPlayer.teleport()} 把服务端权威位置登记为「待 native 采纳」。
     *
     * <p>native 在下一次移动包里一次性取走（{@link #takeServerTeleport}），随后按既有
     * 增量逻辑发区块/广播包。同一玩家连续两次 /tp 时后者覆盖前者（以最后一次为准）。
     */
    public static void noteServerTeleport(final int entityId, final double x, final double y,
                                          final double z, final float yaw, final float pitch) {
        if (entityId <= 0) {
            return;
        }
        if (!Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(z)
                || !Float.isFinite(yaw) || !Float.isFinite(pitch)) {
            return;  // 非法坐标绝不登记（不把 NaN 传给 native）
        }
        PENDING_TELEPORT.put(Integer.valueOf(entityId),
                new double[] {x, y, z, (double) yaw, (double) pitch,
                        (double) System.nanoTime()});
        // round 143：主动推送到 native 待采纳队列（tick_world 开头采纳进
        // PlaySlot::position，修复静态客户端 /tp 被 itemdrop 池同步回滚）。
        // 纯 JVM 自检无 native 库时忽略：PENDING_TELEPORT 仍供移动包兜底路径。
        try {
            com.mcchajian.rt.NativeBridge.serverTeleport(entityId, x, y, z,
                    (double) yaw, (double) pitch);
        } catch (final RuntimeException | LinkageError unavailable) {
            // 原生未接线（纯 JVM/测试桩）：静默回退到移动包采纳路径。
        }
    }

    /**
     * 网络层一次性取走并清除「Java 侧 /tp 待采纳位置」。
     *
     * @param out 长度 &ge; 5 的接收数组：{@code [x,y,z,yaw,pitch]}
     * @return {@code true} = 已填好并清除；{@code false} = 没有待采纳位置（或已超时）
     */
    public static boolean takeServerTeleport(final int entityId, final double[] out) {
        if (entityId <= 0 || out == null || out.length < 5) {
            return false;
        }
        final double[] pending =
                PENDING_TELEPORT.remove(Integer.valueOf(entityId));
        if (pending == null || pending.length < 6) {
            return false;
        }
        if (System.nanoTime() - (long) pending[5] > PENDING_TELEPORT_TTL_NS) {
            return false;  // 陈旧（玩家早已断线/未发移动包）→ 丢弃，不采纳旧位置
        }
        out[0] = pending[0];
        out[1] = pending[1];
        out[2] = pending[2];
        out[3] = pending[3];
        out[4] = pending[4];
        return true;
    }

    /**
     * P16：A/B 校准——{@code NativeBridge.readTicks()}（JNI）
     * vs {@code NativeBridge.unsafeTicks()}（Unsafe 直读），在<b>首个 tick&gt;0</b> 时执行一次。
     *
     * <p>启动期（tick 0 之前）两者恒为 0，"0==0"使校验形同虚设；首个非零 tick 上，宿主已
     * 推进 {@code header.tick_index}，两边都应等于该 tick，此时比较才有意义。差值
     * {@link #tickNativeDelta} 供汇总行推导 {@code nativeReadTicks}。不一致时打印
     * {@code [java] tick-mismatch ...}（与旧周期校验同一格式），并保持既有运行行为（不打断）。
     */
    private static void initTickCalibration() {
        final long nativeTicks = NativeBridge.readTicks();
        final long unsafeTicks = NativeBridge.unsafeTicks();
        tickNativeDelta = nativeTicks - unsafeTicks;
        if (nativeTicks != unsafeTicks) {
            System.out.printf("[java] tick-mismatch native=%d unsafe=%d%n",
                    nativeTicks, unsafeTicks);
        }
    }

    /**
     * 诊断探针是否被**生产裁剪**（默认不裁剪；{@code --no-probe} / {@code MCCHAJIAN_NO_PROBE=1}）。
     *
     * <p>默认（不裁剪）时全部诊断行照常执行/打印，**与改造前逐字一致**（这些行是
     * g3a/p6a/p6b/p6c/p6d/p7c/p8a 等门禁的断言对象）。裁剪只用于生产部署降开销。
     */
    public static boolean diagnosticsDisabled() {
        return "1".equals(System.getenv(NO_PROBE_ENV));
    }

    /**
     * 额外性能诊断（{@code [perf]} 相位计时）是否启用。<b>只新增额外行，不门控任何既有输出</b>。
     *
     * <p>启用条件（任一）：宿主 {@code --probe}（main.cpp 在 JVM 创建前导出
     * {@code MCCHAJIAN_PROBE=1}）、外部显式 {@code MCCHAJIAN_PROBE=1}、
     * {@code -Dmcchajian.probe=1}；{@code -Dmcchajian.probe=0} 或 {@code --no-probe}
     * 优先关闭。默认（无参数）不打印任何 {@code [perf]} 行 → 默认输出逐字不变。
     */
    private static boolean probeExtraEnabled() {
        if (diagnosticsDisabled()) {
            return false;
        }
        final String prop = System.getProperty(PROBE_PROP);
        if ("0".equals(prop)) {
            return false;
        }
        if ("1".equals(prop)) {
            return true;
        }
        return "1".equals(System.getenv(PROBE_ENV));
    }

    /**
     * 是否执行世界探针（缺省执行；{@code -Dmcchajian.probe=0} 或生产裁剪时跳过）。
     *
     * <p>探针类位于 demo 包，rt 不依赖 demo，故用反射解耦；类不存在（例如仅部署 rt）时静默跳过。
     * 探针本身抛异常也不影响启动流程。
     */
    private static void runProbeIfEnabled() {
        if (diagnosticsDisabled() || "0".equals(System.getProperty(PROBE_PROP))) {
            return;
        }
        try {
            final Class<?> probe = Class.forName("com.mcchajian.demo.WorldProbe");
            probe.getMethod("runOnce").invoke(null);
        } catch (ClassNotFoundException e) {
            // 探针类未部署（仅 rt）：跳过
        } catch (Throwable t) {
            System.out.println("[java] world probe failed: " + describe(t));
        }
    }

    /**
     * P6a：真实句柄基准 —— 1,000,000 次 {@code McBlock.getType()}，打印 ns/op。
     *
     * <p>用 {@code BukkitBridge.createBlock}（现为真实类 McBlock）构造句柄；先做 200k
     * 预热再计时，避免 JIT 冷启动噪声。契约 v2 判据：ns_per_op ≤ 50。
     */
    private static void runHoldBenchmark() {
        final Block block = BukkitBridge.createBlock(5, 5, 5);
        final int ops = 1_000_000;
        final int warmup = 200_000;
        Material sink = Material.AIR;
        for (int i = 0; i < warmup; i++) {
            sink = block.getType();
        }
        final long t0 = System.nanoTime();
        for (int i = 0; i < ops; i++) {
            sink = block.getType();
        }
        final long dt = System.nanoTime() - t0;
        final double nsPerOp = dt / (double) ops;
        // 防止 JIT 把循环消除：把最后一次结果用一下（无害）
        if (sink == null) {
            System.out.println("[hold] unexpected null Material");
        }
        System.out.printf(java.util.Locale.ROOT,
                "[hold] getType ns_per_op=%.2f ops=%d%n", nsPerOp, ops);
    }


    /** P7c：StoreView 采样三点，映射为 Material 名（fixture 为超平坦：BEDROCK/DIRT/AIR）。 */
    private static void runStoreSample() {
        final Material atNeg64 = BukkitBridge.materialOfState(StoreView.getState(0, -64, 0));
        final Material atNeg63 = BukkitBridge.materialOfState(StoreView.getState(5, -63, 0));
        final Material atPlus63 = BukkitBridge.materialOfState(StoreView.getState(0, 63, 0));
        System.out.printf("[storeview] sample (0,-64,0)=%s (5,-63,0)=%s (0,63,0)=%s%n",
                atNeg64.name(), atNeg63.name(), atPlus63.name());
    }

    /**
     * P7c：交叉校验——把新视图（StoreView，世界坐标 y∈[-64,-1]）与已验证的旧视图
     * （WorldView，局部 y=y+64）逐块比对，共 64×64×64=262,144 格。差异打印前 5 个坐标。
     *
     * <p>此方法必须在 {@code runProbeIfEnabled()} 之前调用：WorldProbe 结束时
     * {@code probeResetInitial()} 会把 world 块复位为算术模式，届时旧视图已非 fixture。
     */
    private static void runStoreCrosscheck() {
        final int dim = WorldView.dim(); // 64
        long diffs = 0L;
        int printed = 0;
        for (int wy = -64; wy <= -1; wy++) {
            final int ly = wy + 64;
            for (int z = 0; z < dim; z++) {
                for (int x = 0; x < dim; x++) {
                    final int got = StoreView.getState(x, wy, z);
                    final int exp = WorldView.rawState(x, ly, z);
                    if (got != exp) {
                        diffs++;
                        if (printed < 5) {
                            printed++;
                            System.out.printf(
                                    "[storeview] crosscheck diff (%d,%d,%d) store=%d world=%d%n",
                                    x, wy, z, got, exp);
                        }
                    }
                }
            }
        }
        System.out.println("[storeview] crosscheck diffs=" + diffs);
    }

    /** P8a：写入坐标（契约 store-write-v1 §3 写死；属 superflat 已装载区块内的 y=-63 层）。 */
    private static final int WRITE_X = 5;
    // 取地表之上的空气格（超平坦：y=-60 为草方块，-59 起为 air），
    // 保证"写入前值 != 写入值"，否则 state==readback 是空心断言
    private static final int WRITE_Y = -59;
    private static final int WRITE_Z = 5;

    /**
     * P8a：镜像侧写入 + <b>读己之写</b>（契约 {@code docs/contracts/store-write-v1.md} §3）。
     *
     * <p>顺序固定：{@code (5,-63,5)=DIRT} → 经 {@code McBlock.setType}（先派发
     * {@code BlockPlaceEvent}，P6b 语义不变）→ 立刻用 {@code McBlock.getType()} 读回。
     * 挂载镜像时 {@code setType} 写 {@link StoreView#setState}（0 JNI），所以同一 tick 内
     * 就能读到新值。
     *
     * <p>判据行（契约冻结格式）：
     * <pre>
     *   [storeview] write coord=(5,-63,5) state=&lt;新state&gt; ok=&lt;0|1&gt; readback=&lt;读回state&gt;
     * </pre>
     * 其中 {@code state} = {@code Material.DIRT} 的 defaultState（经 {@code BlockRegistry}，
     * 不硬编码该数字），{@code ok=1} 表示 {@code getType()} 立即返回 {@code DIRT}，
     * {@code readback} 为直接读镜像 {@code StoreView.getState} 的值（应与 {@code state} 相同）。
     *
     * <p>只在挂载模式下调用；未挂载运行不会出现本行（既有输出逐字不变）。
     */
    private static void runStoreWrite() {
        final Block block = BukkitBridge.createBlock(WRITE_X, WRITE_Y, WRITE_Z);
        final int prev = StoreView.getState(WRITE_X, WRITE_Y, WRITE_Z);
        final int state = BukkitBridge.stateOfMaterial(Material.DIRT);
        block.setType(Material.DIRT);
        final int readback = StoreView.getState(WRITE_X, WRITE_Y, WRITE_Z);
        // ok 要求：读回等于写入值 且 写入值确实不同于前值（排除"本来就是这个值"的空心通过）
        final int ok = ((block.getType() == Material.DIRT) && readback == state && prev != state) ? 1 : 0;
        System.out.printf("[storeview] write coord=(%d,%d,%d) prev=%d state=%d ok=%d readback=%d%n",
                WRITE_X, WRITE_Y, WRITE_Z, prev, state, ok, readback);
    }

    /**
     * P7c：真实存档读基准——1,000,000 次 {@code McBlock.getType()}（挂载时走 StoreView：
     * getState + Material 映射，全程 0 JNI）；先做 200k 预热避免 JIT 冷噪声。判据 ≤ 50 ns/op。
     */
    private static void runStoreGetTypeBenchmark() {
        final Block block = BukkitBridge.createBlock(5, -63, 0); // fixture 中该点为 DIRT
        final int ops = 1_000_000;
        final int warmup = 200_000;
        Material sink = Material.AIR;
        for (int i = 0; i < warmup; i++) {
            sink = block.getType();
        }
        final long t0 = System.nanoTime();
        for (int i = 0; i < ops; i++) {
            sink = block.getType();
        }
        final long dt = System.nanoTime() - t0;
        final double nsPerOp = dt / (double) ops;
        if (sink == null) {
            System.out.println("[hold] unexpected null Material");
        }
        System.out.printf(java.util.Locale.ROOT,
                "[hold] store-gettype ns_per_op=%.2f ops=%d%n", nsPerOp, ops);
    }

    /** P15：写路径基准的环境变量名（宿主环境透传；不设置 = 不跑、不打印任何新行）。 */
    private static final String BENCH_WRITE_ENV = "MCCHAJIAN_BENCH_WRITE";

    /** P15：tick 内"环必为空"的稳态 1000 次写基准是否已跑（bench 模式下只跑一次）。 */
    private static boolean benchSteadyDone = false;

    /**
     * P15：稳态 1000 次写基准（在 tick 内执行；宿主已在 {@code begin_tick} 前 drain 通知环，
     * 因此本 tick 开始时环为空、1000 次写不会触发回退）。
     *
     * <p>判据 2 的直接证据：{@code ring=1000 fallback=0} 表示 1000 次写全部走 0-JNI 快路径，
     * 期间 {@code storeSet} 调用 0 次；tick 循环里也不再调用 {@code readTicks}（0 次）。
     * 仅在 {@value #BENCH_WRITE_ENV} 设置时运行/打印（默认完全静默）。
     */
    private static void runSteadyWriteBenchIfRequested() {
        if (benchSteadyDone || !StoreView.isAttached()) {
            return;
        }
        // 与该基准的启用条件一致：只有显式要求才跑（且不在门禁运行里产生新行）。
        final String v = System.getenv(BENCH_WRITE_ENV);
        if (v == null || v.trim().isEmpty()) {
            return;
        }
        benchSteadyDone = true;
        final int ops = 1000;
        final int x = 5;
        final int y = -63;
        final int z = 5;
        final int state = BukkitBridge.stateOfMaterial(Material.DIRT);
        final long f0 = NativeBridge.cmdRingFallbacks();
        final long r0 = NativeBridge.cmdRingWrites();
        final long t0 = System.nanoTime();
        for (int i = 0; i < ops; i++) {
            StoreView.setState(x, y, z, state);
        }
        final long dt = System.nanoTime() - t0;
        final double nsPerOp = dt / (double) ops;
        System.out.printf(java.util.Locale.ROOT,
                "[hold] settype-steady ns_per_op=%.2f ops=%d ring=%d fallback=%d dropped=%d%n",
                nsPerOp, ops, NativeBridge.cmdRingWrites() - r0,
                NativeBridge.cmdRingFallbacks() - f0, NativeBridge.cmdRingDropped());
    }

    /**
     * P15：写路径基准——{@code ops} 次 {@link StoreView#setState}（挂载 v2 段指针表时即
     * "直写段内存 + 通知环追加"的 0-JNI 快路径）。
     *
     * <p>只在环境变量 {@value #BENCH_WRITE_ENV} 给出正整数时运行（默认完全静默，既有门禁输出
     * 逐字不变）。写进 superflat 已分配段（y=-63 与 y=-64 同 section 0），稳态命中快路径；
     * 输出行含 {@code ring}=本次快路径发布条数、{@code fallback}=回退 JNI {@code storeSet} 次数
     * （段未分配/环满才会 &gt;0），用于证明热路径 JNI ≈ 0。
     */
    private static void runStoreWriteBenchmarkIfRequested() {
        final String v = System.getenv(BENCH_WRITE_ENV);
        if (v == null || v.trim().isEmpty()) {
            return;
        }
        final int ops;
        try {
            ops = Integer.parseInt(v.trim());
        } catch (NumberFormatException e) {
            System.out.println("[hold] settype skipped (bad " + BENCH_WRITE_ENV + "=" + v + ")");
            return;
        }
        if (ops <= 0) {
            return;
        }
        final int x = 5;
        final int y = -63; // section 0 已分配（与 y=-64 同段），保证稳态命中直写快路径
        final int z = 5;
        final int state = BukkitBridge.stateOfMaterial(Material.DIRT);
        final int warmup = Math.min(ops / 5, 200_000);
        for (int i = 0; i < warmup; i++) {
            StoreView.setState(x, y, z, state);
        }
        final long f0 = NativeBridge.cmdRingFallbacks();
        final long r0 = NativeBridge.cmdRingWrites();
        long accepted = 0L;
        final long t0 = System.nanoTime();
        for (int i = 0; i < ops; i++) {
            accepted += StoreView.setState(x, y, z, state);
        }
        final long dt = System.nanoTime() - t0;
        final double nsPerOp = dt / (double) ops;
        System.out.printf(java.util.Locale.ROOT,
                "[hold] settype ns_per_op=%.2f ops=%d ring=%d fallback=%d dropped=%d accepted=%d%n",
                nsPerOp, ops, NativeBridge.cmdRingWrites() - r0,
                NativeBridge.cmdRingFallbacks() - f0, NativeBridge.cmdRingDropped(), accepted);
    }

    /**
     * P1-14：网络放块 {@code BlockPlaceEvent} 派发 / 取消回滚（A-7）微基准。
     *
     * <p>仅在环境变量 {@value #PLACE_BENCH_ENV} 给出正整数时运行并打印，默认完全静默
     * （默认 43 行输出逐字不变）。口径：
     * <ul>
     *   <li>{@code dispatch} = {@link #dispatchBukkitPlace} 内部真实路径：
     *       事件对象构造（McBlock×2 / ItemStack / BlockState×2）+ {@code pm.call}；
     *       不含插件监听器（基准应在 <b>无插件</b> 宿主上跑；有监听器时数字含监听器成本）；</li>
     *   <li>{@code rollback} = 取消后 A-7 {@link NativeBridge#storeApplySilent} 的 1 次 JNI 写；
     *       交替写 0/1 保证每次都是真实写入（不是 no-op 捷径）。</li>
     * </ul>
     * 打印 {@code [place] dispatch-bench ...} / {@code [place] rollback-bench ...} 两行。
     */
    private static void runPlaceEventBenchmarkIfRequested() {
        final String v = System.getenv(PLACE_BENCH_ENV);
        if (v == null || v.trim().isEmpty()) {
            return;
        }
        final int ops;
        try {
            ops = Integer.parseInt(v.trim());
        } catch (NumberFormatException e) {
            System.out.println("[place] dispatch-bench skipped (bad " + PLACE_BENCH_ENV
                    + "=" + v + ")");
            return;
        }
        if (ops <= 0) {
            return;
        }
        final SimplePluginManager pm = bukkitPluginManager;
        if (pm == null) {
            return;
        }
        // 固定坐标 (0,0,0)：只做事件构造（读一次 store/world 状态）+ 派发，不写世界。
        final int warmup = Math.min(ops / 2, 50_000);
        final long[] samples = new long[ops];
        placeBenchActive = true;
        try {
            for (int i = 0; i < warmup; i++) {
                dispatchBukkitPlace(bukkitWorld, 0, 0, 0, 1, 0, 1, 1, 1, 0, null);
            }
            long t0 = System.nanoTime();
            for (int i = 0; i < ops; i++) {
                final long s0 = System.nanoTime();
                dispatchBukkitPlace(bukkitWorld, 0, 0, 0, 1, 0, 1, 1, 1, 0, null);
                samples[i] = System.nanoTime() - s0;
            }
            final long dispatchTotal = System.nanoTime() - t0;
            java.util.Arrays.sort(samples);
            System.out.printf(java.util.Locale.ROOT,
                    "[place] dispatch-bench ns_per_op=%.2f ops=%d warmup=%d listeners=%d "
                            + "p50_ns=%d p99_ns=%d max_ns=%d%n",
                    dispatchTotal / (double) ops, ops, warmup, pm.listeners(),
                    samples[ops / 2], samples[(int) Math.min(ops - 1L, (long) (ops * 0.99))],
                    samples[ops - 1]);
        } finally {
            placeBenchActive = false;
        }
        // 事件构造 + **空** PluginManager 派发：与任何监听器实现无关的运行时下限口径
        // （= 1 次事件对象构造 + 1 次 0 监听器 pm.call；用于对照"理论下限"而非插件成本）。
        {
            final SimplePluginManager emptyPm = new SimplePluginManager();
            for (int i = 0; i < warmup; i++) {
                emptyPm.call(buildBlockPlaceEvent(0, 0, 0, 1, 0, 1, 1, 1, 0));
            }
            final long[] ctor = new long[ops];
            final long t0 = System.nanoTime();
            for (int i = 0; i < ops; i++) {
                final long s0 = System.nanoTime();
                emptyPm.call(buildBlockPlaceEvent(0, 0, 0, 1, 0, 1, 1, 1, 0));
                ctor[i] = System.nanoTime() - s0;
            }
            final long total = System.nanoTime() - t0;
            java.util.Arrays.sort(ctor);
            System.out.printf(java.util.Locale.ROOT,
                    "[place] construct-bench ns_per_op=%.2f ops=%d warmup=%d "
                            + "p50_ns=%d p99_ns=%d max_ns=%d (构造+0监听器派发)%n",
                    total / (double) ops, ops, warmup, ctor[ops / 2],
                    ctor[(int) Math.min(ops - 1L, (long) (ops * 0.99))], ctor[ops - 1]);
        }
        // 取消回滚基准：A-7 静默写（1 次 JNI）。交替 0/1 → 每次都真实写段 + 刷槽。
        if (StoreView.isAttached() && ops >= 1000) {
            final int warmupRb = Math.min(ops / 10, 20_000);
            final long[] rb = new long[ops];
            for (int i = 0; i < warmupRb; i++) {
                NativeBridge.storeApplySilent(1, -60, 1, (i & 1) == 0 ? 0 : 1);
            }
            final long t0 = System.nanoTime();
            for (int i = 0; i < ops; i++) {
                final long s0 = System.nanoTime();
                NativeBridge.storeApplySilent(1, -60, 1, (i & 1) == 0 ? 0 : 1);
                rb[i] = System.nanoTime() - s0;
            }
            final long total = System.nanoTime() - t0;
            java.util.Arrays.sort(rb);
            System.out.printf(java.util.Locale.ROOT,
                    "[place] rollback-bench ns_per_op=%.2f ops=%d p50_ns=%d p99_ns=%d "
                            + "max_ns=%d%n",
                    total / (double) ops, ops, rb[ops / 2],
                    rb[(int) Math.min(ops - 1L, (long) (ops * 0.99))], rb[ops - 1]);
        }
    }

    /** 取异常链最内层消息，避免 null。 */
    private static String describe(Throwable t) {
        Throwable cur = t;
        while (cur.getCause() != null && cur.getCause() != cur) {
            cur = cur.getCause();
        }
        final String msg = cur.getMessage();
        return (msg != null && !msg.isEmpty()) ? msg : cur.getClass().getName();
    }

    /**
     * 每个 tick 上调用（upcall）。转交插件；每 10 tick 比对 JNI 与 Unsafe 读数；
     * 每 20 tick 提交一条 {@code CMD_LOG}；收到 tick 数达到 {@code mcchajian.ticks}
     * （缺省 40）时打印汇总。
     */
    public static synchronized void onTick(long tick) {
        if (!started) {
            throw new IllegalStateException("Bootstrap.start 尚未调用");
        }
        // 真实墙钟 tick 间隔采样（/timings、/perf 数据源；零分配、只写环形缓冲）。
        com.mcchajian.rt.command.TickTimings.onTick(tick);
        // /debug start|stop：激活期间逐 tick 采样墙钟间隔（真实 tick 分析器）。
        com.mcchajian.rt.command.DebugProfiler.onTick(tick);
        tickCount++;
        for (int n = 0; n < 256; n++) {
            final var task = PLAYER_ACTIONS.poll();
            if (task == null) break;
            com.mcchajian.rt.event.PlayerEventDispatcher.beforeNetworkAction();
            task.run();
        }

        // P16/R29：readTicks A/B 校准改在【首个 tick>0】做一次（tick 0 之前 native/unsafe
        // 恒为 0，"0==0" 使校验名存实亡）。1 次 JNI / 运行。
        if (!tickCalibrated && tick > 0L) {
            tickCalibrated = true;
            initTickCalibration();
        }

        // Bukkit 调度器：先跑本 tick 到期的同步任务，再转交插件 onTick。
        // 顺序很关键 —— 插件在 onTick/监听器里 runTask() 时 currentTick 已是本 tick，
        // 调度阶段已过，因此任务落在【下一个】 tick（与真实服务端 heartbeat 早于 tick
        // 逻辑一致）；插件 onEnable 期调度的任务 currentTick=-1，落在 tick 0。
        //
        // Fabric：ServerTickEvents.START_SERVER_TICK —— 与 Bukkit 复用同一个真实 tick 源
        // （本方法就是宿主 tick 的唯一入口）。无 Fabric 模组时 sets 为空数组：1 次 volatile
        // 读 + 循环 0 次，零反射、零事件对象构造（满足"不要每 tick 全量遍历"）。
        com.mcchajian.rt.mod.FabricEventHooks.onTickStart(tick);
        com.mcchajian.rt.bukkit.ChunkRequests.tick();
        com.mcchajian.rt.bukkit.PlayerTeleports.tick();
        com.mcchajian.rt.bukkit.Fishing.tick();
        com.mcchajian.rt.bukkit.RocketBoost.tick();
        com.mcchajian.rt.bukkit.TrialEffects.tick(tickCount);
        com.mcchajian.rt.inventory.VillagerTrades.tick(tickCount);
        com.mcchajian.rt.bukkit.FireballEvents.reset();
        com.mcchajian.rt.scheduler.McScheduler.instance().tick(tick);
        // 数据包函数：/schedule 到期执行 + #minecraft:load（首个 tick 一次）/ #minecraft:tick。
        com.mcchajian.rt.command.CommandFunctions.onTick(tick);

        // Forge：ServerTickEvent.START（每 tick 一次；无 TickEvent 订阅者时门面内部
        // 类型级检查直接返回，零事件对象构造 —— 满足"不要每 tick 无条件 post"）。
        com.mcchajian.rt.mod.forge.ForgeGameEvents.postServerTick(true, tick);

        plugin.onTick(tick);

        // 聊天事件派发（native 接线后启用）：C++ 连接线程经
        // com.mcchajian.rt.chat.ChatBridge.handleChat/handleCommandPreprocess 提交请求并
        // 阻塞等待；本行在 tick 线程消费队列并派发 AsyncPlayerChatEvent /
        // AsyncChatEvent / PlayerCommandPreprocessEvent，再把结果回填给连接线程。
        // 选择 tick 线程而不是连接线程：本运行时 Java→C++ 直写通知环是单生产者
        // （tick 线程）契约，插件在聊天监听器里写世界必须仍在 tick 线程。
        // native 尚未接线时队列恒空 = 0 输出、0 分配，默认输出逐字不变。
        com.mcchajian.rt.chat.ChatBridge.processPending();

        // P0 网络命令执行（native 接线后启用）：C++ 连接线程经
        // com.mcchajian.rt.command.CommandBridge.executeFromNetwork 提交命令并阻塞等待；
        // 本行在 tick 线程派发真实命令（SimpleCommandMap：内置执行器 + 插件命令 +
        // 权限检查），命令输出被捕获后回填给连接线程，由 C++ 用 System Chat(0x77)
        // 只发给执行者。为什么必须在 tick 线程：命令体会写世界/实体池，本运行时
        // Java→C++ 直写通知环是单生产者（tick 线程）契约。
        // 无网络命令时队列恒空 = 0 输出、0 分配，默认输出逐字不变。
        com.mcchajian.rt.command.CommandBridge.processPending(tick);
        com.mcchajian.rt.player.PlayerRegistry.tickProgression();

        // 事件系统（handlerlist 任务）：真实玩家生命周期事件 —— C++ 连接线程
        // (PlayerRegistry.onJoin/onLeave) 只做无锁入队；本行在 tick 线程派发
        // PlayerJoinEvent / PlayerQuitEvent（真实进服/退服触发）。PlayerMoveEvent 例外：
        // 它在连接线程的移动包处理路径上同步派发（取消必须在同一包内回滚，见
        // PlayerEventDispatcher.dispatchMove）。
        // 放在 tick0 合成 Join 之前：真实进服先于"无连接基线合成"，两者计数独立。
        // 无网络连接时队列恒空：1 次 volatile 读 + isEmpty，默认输出/计数逐字不变。
        com.mcchajian.rt.event.PlayerEventDispatcher.pump(bukkitPluginManager);
        // 第 102 轮：JOIN 事件可能早于 native 为本连接建立 PlaySlot；槽就绪后重发
        // Fabric custom_payload（真实出站载荷）。
        com.mcchajian.rt.mixin.RealShadowRuntime.flushPendingFabricPackets();

        // P6a：tick 0 合成一次 PlayerJoinEvent —— **仅作为"完全无真实连接"的门禁基线**。
        // 诚实边界（审计报告 B-1 附带项）：C++ 无玩家源时该 join 是<b>合成事件</b>，
        // 不是真实进服；真实 PlayerJoinEvent 只由 PlayerEventDispatcher.pump 派发。
        // 因此一旦出现过真实连接（含尚在队列中的 join/quit），本路径绝不伪造 join；
        // 需要彻底关闭时用 -Dmcchajian.synthetic-join=0。
        if (tick == 0L && !joinDispatched
                && !com.mcchajian.rt.event.PlayerEventDispatcher.hasRealConnections()
                && syntheticJoinBaselineEnabled()) {
            dispatchSyntheticBaselineJoin();
        }

        // P1-14 世界边界：真实连接进 PLAY 后的首个 tick 广播一次 InitializeBorder(0x2A)。
        // 无连接时 sendPlayPacket 写出 0 连接（零网络字节）；成功一次后本行只剩 1 次
        // volatile 读。边界变更由 McWorldBorder 各 setter 广播，此路径不重复发包。
        com.mcchajian.rt.bukkit.McWorldBorder.joinSyncTick();

        // P15：稳态写基准。P16 起移到 flush 之前——它的 1000 次 StoreView.setState 也是
        // "本 tick 直写"，必须与插件写在同一批里 drain + 派发，否则末 tick 的基准写仍会
        // 静默丢失（R27-a）。宿主在 tick 顶部已 drain 过上一 tick，此处环仍为空。
        if (tick == 1L) {
            runSteadyWriteBenchIfRequested();
        }

        // P16（R27 修复）：把本 tick 的 Java 直写变成事件（1 次 JNI / tick），位置固定在
        // plugin.onTick 之后、drainEvents 之前 ——
        //   1) 同 tick 派发：tick N 的写事件出现在 tick N 的 drainEvents（旧实现要等 N+1）；
        //   2) 末 tick 不丢：最后一个 tick 的直写也会被排空（旧实现静默丢失）。
        // 数据路径仍是 0 JNI，只有这条控制流每 tick 过桥一次；宿主 tick 顶部的 drain 保留作兜底。
        NativeBridge.drainWrites();

        // P4b：在 plugin.onTick 之后消费本 tick 的桥事件（EV_TICK / EV_BLOCK）
        drainEvents();

        // P6c：tick 7 合成实体并跑一遍打击流程（契约 entity-damage-v1 §2）。
        // 放在 drain 之后：本 tick 的桥事件已全部派发完，实体流程不与之交错。
        // Production servers must not dispatch synthetic damage or death to live plugins.
        if (tick == 7L && !entityProbed && !diagnosticsDisabled()) {
            entityProbed = true;
            EntityProbe.run(bukkitPluginManager, bukkitWorld);
        }

        // P15：tick 循环内不再做周期性 JNI 校验（原每 10 tick 一次 readTicks）。
        // 只读 unsafeTicks（0 JNI），nativeReadTicks 用首个 tick>0 的 A/B 校准差值推导，
        // 汇总行数值/格式与旧实现逐字一致（nativeReadTicks=unsafeTicks，差值为 0）。
        if (tickCount % 10L == 0L) {
            final long unsafeTicks = NativeBridge.unsafeTicks();
            lastUnsafeTicks = unsafeTicks;
            lastNativeTicks = unsafeTicks + tickNativeDelta;
        }

        // 每 20 tick 提交一条 CMD_LOG（op=1, a=tick, b=0）
        if (tickCount % 20L == 0L) {
            final long seq = NativeBridge.submitUnsafe(BridgeLayout.CMD_LOG, tick, 0L);
            if (seq >= 0L) {
                commandsSubmitted++;
            } else {
                System.out.printf("[java] submit-full seq=%d%n", seq);
            }
        }

        // Forge：ServerTickEvent.END（本 tick 逻辑全部完成后；无订阅者零构造）。
        com.mcchajian.rt.mod.forge.ForgeGameEvents.postServerTick(false, tick);

        // Fabric：ServerTickEvents.END_SERVER_TICK —— 同样复用本方法的 tick 源，在 tick 逻辑
        // 之后派发（与 Forge END 同一时机）。无模组时零开销。
        com.mcchajian.rt.mod.FabricEventHooks.onTickEnd(tick);
        com.mcchajian.rt.inventory.ContainerState.flushInventoryEdits();

        // 最后一 tick：打印汇总
        if (tickCount == expectedTicks) {
            if (lastNativeTicks < 0L) {
                // ticks < 10 时从未采过样，这里补一次 Unsafe 直读（0 JNI；native 值由
                // 首个 tick>0 的 A/B 校准差值推导，不再补一次 JNI readTicks）。
                lastUnsafeTicks = NativeBridge.unsafeTicks();
                lastNativeTicks = lastUnsafeTicks + tickNativeDelta;
            }
            printSummary();
            printEvents();
            printEvents2();
            printBukkit();
            printPlaces();
        }
    }

    /** Resolve first-use network dispatch classes without emitting events or running commands. */
    public static void prepareNetworkDispatch() {
        com.mcchajian.rt.chat.ChatPlayer.prepareNetworkDispatch();
        com.mcchajian.rt.command.CapturingCommandSender.prepareNetworkDispatch();
        org.bukkit.event.player.AsyncPlayerChatEvent.getHandlerList();
        org.bukkit.event.player.PlayerCommandPreprocessEvent.getHandlerList();
    }

    /** 收尾：幂等，只打印一次汇总（若 onTick 已打印则不再打）。 */
    public static synchronized void shutdown() {
        com.mcchajian.rt.player.PlayerRegistry.shutdownProgression();
        // 事件系统：真实世界保存/卸载事件（进程收尾、世界仍可用时；只在有监听器时派发）。
        // 顺序同真实服务端：先 save 再 unload，均在插件仍启用时派发。
        dispatchWorldSave();
        dispatchWorldUnload();
        // 兼容层逆序卸载：fabric-mods（模组逆序关闭）→ bukkit-plugins（插件逆序 onDisable）
        // → 影子层（无副作用）。未激活的能力不会被调用，故默认运行零输出、行为不变。
        if (capabilityRegistry != null) {
            capabilityRegistry.deactivateAll();
        }
        final McWorld world = BukkitBridge.world();
        if (world != null) {
            try {
                world.saveWorldBorder();
            } catch (IllegalStateException ex) {
                System.err.println("[worldsave] World border write failed: " + ex.getMessage());
            }
        }
        // Bukkit 调度器收尾：取消全部残留任务 + 优雅停止异步线程池（shutdown → 等待上限
        // 5s → 超时才 shutdownNow）。默认运行（从未用过调度器）时只清空空队列、不建线程。
        // 关闭路径：回收仍在运行的 JFR 录制（未落盘的录制丢弃；已落盘文件保留）。
        com.mcchajian.rt.command.JfrRecordings.stopAll();
        com.mcchajian.rt.command.DebugProfiler.shutdown();
        com.mcchajian.rt.command.CommandFunctions.shutdown();
        com.mcchajian.rt.bukkit.ChunkRequests.shutdown();
        com.mcchajian.rt.scheduler.McScheduler.instance().shutdown();
        if (!summaryPrinted) {
            printSummary();
        }
        // P8b-3：短运行（挂载 + --store-emit 只跑 5 tick，达不到 mcchajian.ticks=40 的
        // 收尾条件）也必须在收尾把事件/Bukkit 汇总冲出来，否则 [events2] 与 [bukkit.json]
        // 在挂载运行里不可观测。三个打印器各自带 printed 开关，40 tick 的非挂载运行
        // 早已在 onTick 里打过，这里全为 no-op，既有行逐字不变。
        printEvents();
        printEvents2();
        printBukkit();
        printPlaces();
        started = false;
    }

    // ------------------------------------------------------------------

    /**
     * 消费本 tick 已推入的桥事件（{@code events-v2}）：type=1 → {@link TickEvent}，
     * type=2 → {@link BlockEvent}（含 {@code prevState=reserved}），逐个同步派发到事件总线，
     * 并累计 block/cancelled。
     *
     * <p>容忍生产者尚未就绪：{@code events_pushed} 为 0 时 drain 直接返回 0。
     */
    private static void drainEvents() {
        int n;
        while ((n = EventRing.drainRecords(EVENT_BUF, EVENT_BATCH)) > 0) {
            // drainRecords is single-consumer. Capture the batch watermark before
            // callbacks run. Event bytes and the frozen 32-byte ABI stay unchanged.
            final long firstSequence = EventRing.consumed() - n + 1;
            for (int i = 0; i < n; i++) {
                final int o = i * 4;
                final long type = EVENT_BUF[o];
                final long a = EVENT_BUF[o + 1];
                final long b = EVENT_BUF[o + 2];
                final long reserved = EVENT_BUF[o + 3];
                if (type == EventRing.EV_TICK) {
                    eventTicks++;
                    final TickEvent te = new TickEvent();
                    te.tick = a;
                    eventBus.call(te);
                } else if (type == EventRing.EV_BLOCK) {
                    eventBlocks++;
                    final BlockEvent be = new BlockEvent();
                    be.index = (int) a;
                    be.x = be.index & 63;
                    be.z = (be.index >>> 6) & 63;
                    be.y = (be.index >>> 12) & 63;
                    be.state = (int) b;
                    be.prevState = (int) reserved;
                    eventBus.call(be);
                    if (be.cancelled) {
                        eventCancelled++;
                    }
                    // P5b：把同一条 EV_BLOCK 映射为原生 Bukkit BlockBreakEvent 并分发
                    dispatchBukkit(be);
                } else if (type == EventRing.EV_BLOCK2 || type == EventRing.EV_BLOCK2_WIDE) {
                    // P8b-3 / P0：EV_BLOCK2（type 3 legacy，6 位坐标）与 EV_BLOCK2_WIDE
                    // （type 5，26/26/9 位真实坐标）→ 真实世界坐标。
                    //   type 3 : x=a&63、z=(a>>6)&63、y=((a>>12)&511)-64（legacy，不截断新路径）
                    //   type 5 : x/z/y = EventRing.decodeX/Y/Z(a)（与 abi.h 单点定义一致）
                    final boolean wide = (type == EventRing.EV_BLOCK2_WIDE);
                    eventBlocks2++;
                    final int x;
                    final int z;
                    final int y;
                    if (wide) {
                        x = EventRing.decodeX(a);
                        z = EventRing.decodeZ(a);
                        y = EventRing.decodeY(a);
                    } else {
                        x = (int) (a & 63L);
                        z = (int) ((a >>> 6) & 63L);
                        y = (int) (((a >>> 12) & 511L) - 64L);
                    }
                    if (eventBlocks2 <= (long) BL2_SAMPLE_MAX) {
                        final int so = (int) (eventBlocks2 - 1L) * 3;
                        BL2_SAMPLE[so] = x;
                        BL2_SAMPLE[so + 1] = y;
                        BL2_SAMPLE[so + 2] = z;
                    }
                    // 事件系统：真实破块输入先派生 PlayerInteractEvent(LEFT_CLICK_BLOCK)，
                    // 再派发 BlockBreakEvent（真实 Bukkit 顺序：交互 → 破坏）。
                    // P0：**交互被取消 → 不进入破块路径**（Paper handleBlockBreakAction：
                    // isCancelled() → return：不破坏、不派发 BlockBreakEvent、不掉落）。
                    // 网络层已先写 air，回滚后按本条事件的序号禁止掉落。
                    // 事件生产者修复（append-only）：reserved 高 16..47 = 此次破块的玩家
                    // 网络实体 id（0 = 未知：legacy store 写入/覆盖层 commit 无连接上下文）。
                    final int actorEntityId = EventRing.blockBreakActorEntityId(reserved);
                    // P0：PlayerInteractEvent 只属于**真实玩家动作**（网络破块，a[61]=1）。
                    // store 写入 / 覆盖层 commit 的事件没有玩家交互语义（Paper 也不会给
                    // 它们派发 interact），否则插件会看到大量伪造交互并被取消回滚。
                    final boolean networkOrigin = wide && EventRing.isNetworkOrigin(a);
                    final McWorld world = networkOrigin
                            ? BukkitBridge.world(EventRing.blockDimension(reserved)) : bukkitWorld;
                    if (wide && !networkOrigin && (reserved & Long.MIN_VALUE) != 0L) continue;
                    final long sequence = firstSequence + i;
                    final boolean tracked = networkOrigin && actorEntityId > 0;
                    int decision = BLOCK_CONFLICT;
                    try {
                        if (world == null) continue;
                        final int writtenState = (int) (b & 0xFFFFL);
                        final int previous = (int) (reserved & 0xFFFFL);
                        final MiningBreak mining = networkOrigin ? MiningBreak.claim(actorEntityId,
                                world.dimensionId(), x, y, z, previous, false) : null;
                        if (networkOrigin && dispatchInteractBreak(world, x, y, z, actorEntityId, previous)) {
                            interactCancelledBreaks++;
                            decision = rollbackBlockState(world, x, y, z, writtenState, previous);
                            logInteractCancelled("break", x, y, z, previous);
                            continue;
                        }
                        decision = dispatchBukkit2(world, x, y, z, writtenState, previous,
                                networkOrigin, actorEntityId, mining);
                    } finally {
                        if (tracked) NativeBridge.blockEventReceipt(sequence, decision);
                    }
                } else if (type == EventRing.EV_BLOCK_PLACE
                        || type == EventRing.EV_BLOCK_PLACE_WIDE) {
                    // P1-14 / P0：网络放块 → 真实 BlockPlaceEvent（b/reserved 字段布局不变）。
                    final boolean wide = (type == EventRing.EV_BLOCK_PLACE_WIDE);
                    eventPlaces++;
                    final int x;
                    final int z;
                    final int y;
                    if (wide) {
                        x = EventRing.decodeX(a);
                        z = EventRing.decodeZ(a);
                        y = EventRing.decodeY(a);
                    } else {
                        x = (int) (a & 63L);
                        z = (int) ((a >>> 6) & 63L);
                        y = (int) (((a >>> 12) & 511L) - 64L);
                    }
                    final int newState = (int) (b & 0xFFFFL);
                    final int itemId = (int) ((b >>> 16) & 0xFFFFL);
                    final int face = (int) ((b >>> 32) & 0x7L);
                    final int remaining = (int) ((b >>> 35) & 0xFFFL);
                    final int oldState = (int) (reserved & 0xFFFFL);
                    final int entityId = (int) ((reserved >>> 16) & 0xFFFFFFFFL);
                    // 事件系统：真实放块输入先派生 PlayerInteractEvent(RIGHT_CLICK_BLOCK)，
                    // 再派发 BlockPlaceEvent（真实 Bukkit 顺序：交互 → 放置）。
                    // P0：交互被取消 → 不进入放块路径（Paper useItemOn：取消 → 不放置、
                    // 不扣物品）。C++ 已先写 store + 扣 1；这里 A-7 回滚，
                    // 原生线程只根据该事件对应的成功回滚回执退还物品。
                    // P0：同上 —— interact 只对真实网络放块派发（a[61]=1）。
                    final boolean networkOrigin = wide && EventRing.isNetworkOrigin(a);
                    final McWorld world = networkOrigin
                            ? BukkitBridge.world(EventRing.blockDimension(reserved)) : bukkitWorld;
                    final long sequence = firstSequence + i;
                    final boolean tracked = networkOrigin && entityId > 0;
                    int decision = BLOCK_CONFLICT;
                    try {
                        if (world == null) continue;
                        final long handle = tracked ? NativeBridge.blockEventReceipt(sequence, 0) : 0;
                        final int item = itemId == 0xFFFF ? -1 : itemId;
                        final ItemStack original = placementStack(handle, entityId, item, newState, remaining);
                        if (networkOrigin && dispatchInteractPlace(world, entityId, x, y, z, item, face, original)) {
                            interactCancelledPlaces++;
                            decision = rollbackBlockState(world, x, y, z, newState, oldState);
                            logInteractCancelled("place", x, y, z, oldState);
                            continue;
                        }
                        decision = dispatchBukkitPlace(world, x, y, z, newState, oldState, entityId,
                                item, face, remaining, original);
                    } finally {
                        if (tracked) NativeBridge.blockEventReceipt(sequence, decision);
                    }
                } else if (type == EventRing.EV_ENTITY_DAMAGE) {
                    // 事件生产者修复：真实客户端攻击实体（Use Entity 0x19 mouse=attack）。
                    // C++ 已在 tick 线程用 mc_combat_attack 结算（扣血/无敌帧/死亡/击退）；
                    // 这里派发真实 Bukkit EntityDamageEvent（受害者 = 真实 McPlayer）。
                    // 取消 → JNI 回滚 C++ 结算；致死事件统一由网络 tick 在回滚之后派发。
                    final int victimId = EventRing.damageVictimEntityId(a);
                    final int attackerId = EventRing.damageAttackerEntityId(a);
                    final double damage = EventRing.damageAmount(b);
                    final double healthBefore = EventRing.damageHealthBefore(reserved);
                    final boolean killed = EventRing.damageWasKilled(b);
                    dispatchEntityDamage(victimId, attackerId, damage, healthBefore, killed);
                }
            }
        }
    }

    /** 打印事件消费汇总行（格式冻结，见 events-v2.md §5）。 */
    private static void printEvents() {
        if (eventsPrinted) {
            return;
        }
        eventsPrinted = true;
        final long consumed = eventTicks + eventBlocks;
        System.out.printf(
                "[events] tick=%d block=%d consumed=%d dropped=%d cancelled=%d%n",
                eventTicks, eventBlocks, consumed, EventRing.dropped(), eventCancelled);
    }

    /**
     * P8b-3：打印 EV_BLOCK2（真实坐标）汇总行（格式冻结，见
     * {@code docs/contracts/event-dual-decode-v1.md} §3）：
     * <pre>
     *   [events2] bl2=&lt;n&gt; consumed=&lt;c&gt; sample=&lt;x,y,z&gt;[;&lt;x,y,z&gt;...]
     * </pre>
     * {@code consumed} = 消费总条数（EV_TICK + EV_BLOCK + EV_BLOCK2），与 {@code [events]}
     * 行同口径再叠加 type=3；{@code sample} 最多 3 个<b>解码后</b>的真实坐标，用 {@code ;} 分隔；
     * 未消费到任何 EV_BLOCK2（不挂载运行）时为 {@code bl2=0} 且 {@code sample=} 为空。
     */
    private static void printEvents2() {
        if (events2Printed) {
            return;
        }
        events2Printed = true;
        final long consumed = eventTicks + eventBlocks + eventBlocks2 + eventPlaces;
        final StringBuilder sb = new StringBuilder();
        final int samples = (int) Math.min(eventBlocks2, (long) BL2_SAMPLE_MAX);
        for (int k = 0; k < samples; k++) {
            if (k > 0) {
                sb.append(';');
            }
            final int so = k * 3;
            sb.append('(').append(BL2_SAMPLE[so]).append(',')
                    .append(BL2_SAMPLE[so + 1]).append(',')
                    .append(BL2_SAMPLE[so + 2]).append(')');
        }
        System.out.printf("[events2] bl2=%d consumed=%d sample=%s%n",
                eventBlocks2, consumed, sb.toString());
    }

    /**
     * P1-14：打印网络放块（{@code EV_BLOCK_PLACE}）事件派发汇总行。
     *
     * <pre>
     *   [place] events=&lt;n&gt; dispatched=&lt;d&gt; cancelled=&lt;c&gt; avg_dispatch_ns=&lt;x&gt;
     *           max_dispatch_ns=&lt;m&gt; warm_n=&lt;w&gt; cold_avg_ns=&lt;k&gt;
     *           rollback_first_ns=&lt;r0&gt; avg_rollback_ns=&lt;r&gt; max_rollback_ns=&lt;rm&gt;
     * </pre>
     *
     * <p>只在真的消费到 {@code EV_BLOCK_PLACE}（即确有网络放块）时打印：默认 40 tick
     * 无网运行 / 门禁运行都 <b>0 行输出</b>，既有 43 行逐字不变。
     * {@code dispatched} = 构造并 {@code pm.call} 的真实 {@code BlockPlaceEvent} 数；
     * {@code cancelled} = 插件取消（并已 A-7 回滚）数；耗时口径：
     * dispatch = 事件构造 + Bukkit 派发（Java tick 线程；前 10 个样本含类加载/JIT
     * 冷启动，单列 cold_avg_ns；avg/max 只取热路径样本），rollback = 取消后
     * {@code NativeBridge.storeApplySilent} 的 A-7 回滚写（首个含 JIT 冷启动，单列）。
     */
    private static void printPlaces() {
        if (placesPrinted) {
            return;
        }
        if (eventPlaces <= 0L) {
            // 不latch：tick 40 的例行汇总可能早于 hold/常驻窗口里的第一次网络放块，
            // 只有真的有过事件才标记已打印，保证 shutdown 仍能汇总（默认运行零输出）。
            return;
        }
        placesPrinted = true;
        final double warm = (double) placeWarmCount;
        final double avgDispatch = (placeWarmCount > 0L) ? (double) placeWarmNs / warm : 0.0d;
        final double coldAvg = (placeColdCount > 0L)
                ? (double) placeColdNs / (double) placeColdCount
                : 0.0d;
        final double avgRollback = (placeRollbackCount > 0L)
                ? (double) placeRollbackNs / (double) placeRollbackCount
                : 0.0d;
        System.out.printf("[place] events=%d dispatched=%d cancelled=%d "
                + "avg_dispatch_ns=%.1f max_dispatch_ns=%d warm_n=%d cold_avg_ns=%.1f "
                + "rollback_first_ns=%d avg_rollback_ns=%.1f max_rollback_ns=%d%n",
                eventPlaces, eventPlaces, placeCancelled, avgDispatch,
                placeDispatchMaxNs, placeWarmCount, coldAvg, placeRollbackFirstNs,
                avgRollback, placeRollbackMaxNs);
    }

    /**
     * P6a：合成一次 {@link PlayerJoinEvent} 并派发。
     *
     * <p><b>诚实边界（审计报告 B-1 附带项）</b>：这是<b>无真实连接时的门禁基线合成事件</b>
     * （{@code -Dmcchajian.synthetic-join=0} 可关闭），不是真实进服。真实 join 只由
     * {@code PlayerEventDispatcher.pump} 从 C++ 连接线程的 upcall 派发；
     * 存在真实连接时本方法不会被调用。合成事件<b>不</b>post 到 Forge 游戏总线
     * （Forge mod 不应看到伪造的 {@code PlayerLoggedInEvent}）。</p>
     *
     * <p>构造 {@code new PlayerJoinEvent(bukkitPlayer)}（Player 为代理）→
     * {@code pm.call(event)}，并把 {@code bukkitDispatched} 累计 +1。PlayerJoinEvent 不可取消，
     * 因此不影响 {@code bukkitCancelled}。</p>
     */
    private static void dispatchSyntheticBaselineJoin() {
        final SimplePluginManager pm = bukkitPluginManager;
        if (pm == null) {
            return;
        }
        joinDispatched = true;
        // P6d：合成 PlayerJoinEvent 之前打印真实玩家句柄行（world 取自 Location.getWorld()，
        // 因此该行的 world=（非 null）即为 Location.getWorld()!=null 的直接证据）。
        final org.bukkit.Location loc = bukkitPlayer.getLocation();
        final org.bukkit.World locWorld = (loc != null) ? loc.getWorld() : null;
        System.out.printf("[player] handle=%s name=%s world=%s loc=(%.1f,%.1f,%.1f)%n",
                bukkitPlayer.getClass().getSimpleName(), bukkitPlayer.getName(),
                (locWorld != null) ? locWorld.getName() : "null",
                (loc != null) ? loc.getX() : 0.0d,
                (loc != null) ? loc.getY() : 0.0d,
                (loc != null) ? loc.getZ() : 0.0d);
        final PlayerJoinEvent event = new PlayerJoinEvent(bukkitPlayer);
        bukkitDispatched++;
        pm.call(event);
    }

    // ==================================================================
    // 事件系统（HandlerList 真实现任务）：真实事件源接线
    //
    // 下列派发都只在"有真实事件源"时发生；默认无网络运行时零输出、零计数变化
    // （既有 43 行默认输出与门禁基线逐字不变）。
    // ==================================================================

    /**
     * 真实世界装载事件（{@code WorldLoadEvent}）：世界数据（64³ world 块或真实 store
     * 镜像）真正就绪后派发一次。
     *
     * <p>只在<b>存在监听器</b>时派发：无监听器时事件不可观测，跳过可保证默认运行的
     * {@code [bukkit]} 计数不变（真实 Bukkit 的"无监听器也派发"对本运行时不可观测）。
     */
    private static void dispatchWorldLoad() {
        if (bukkitWorld == null) {
            return;
        }
        // 一处派发 → 两个订阅者：世界数据真正就绪时同时 post Forge LevelEvent.Load。
        // Forge 侧是否派发由 ForgeGameEvents 自己判断（零订阅者时 1 次 volatile 读），
        // 不复用 Bukkit 的"有无监听器"门控 —— 否则 Forge 订阅者会被 Bukkit 侧状态误伤。
        for (var world : BukkitBridge.worlds()) {
            com.mcchajian.rt.mod.forge.ForgeGameEvents.postLevelLoad((McWorld) world, world.getName());
        }
        final McPluginManager pm = bukkitPluginManager;
        if (pm == null || pm.listenersFor(WorldLoadEvent.class) <= 0) {
            return;
        }
        for (var world : BukkitBridge.worlds()) pm.call(new WorldLoadEvent(world));
    }

    /**
     * 真实服务端装载完成事件（{@code ServerLoadEvent.STARTUP}）：{@code Bootstrap.start}
     * 末尾（插件/模组能力已激活、世界已就绪）派发一次；只在有监听器时派发。
     */
    private static void dispatchServerLoad() {
        final McPluginManager pm = bukkitPluginManager;
        if (pm == null || pm.listenersFor(ServerLoadEvent.class) <= 0) {
            return;
        }
        pm.call(new ServerLoadEvent(ServerLoadEvent.LoadType.STARTUP));
    }

    /**
     * 真实世界保存事件（{@code WorldSaveEvent}）：进程收尾（宿主要写回/销毁世界之前）
     * 派发一次；只在有监听器时派发。
     */
    private static void dispatchWorldSave() {
        final McPluginManager pm = bukkitPluginManager;
        if (pm == null || bukkitWorld == null || pm.listenersFor(WorldSaveEvent.class) <= 0) {
            return;
        }
        for (var world : BukkitBridge.worlds()) pm.call(new WorldSaveEvent(world));
    }

    /**
     * 真实世界卸载事件（{@code WorldUnloadEvent}）：进程收尾、世界仍可用时派发一次；
     * 只在有监听器时派发（取消语义暴露给插件，v1 不改变进程退出）。
     */
    private static void dispatchWorldUnload() {
        final McPluginManager pm = bukkitPluginManager;
        if (pm == null || bukkitWorld == null || pm.listenersFor(WorldUnloadEvent.class) <= 0) {
            return;
        }
        for (var world : BukkitBridge.worlds()) pm.call(new WorldUnloadEvent(world));
    }

    /**
     * 真实破块输入（{@code EV_BLOCK2 / EV_BLOCK2_WIDE}，来自 serverbound Player Action
     * STOP_DESTROY）→ 先派发 {@code PlayerInteractEvent(LEFT_CLICK_BLOCK)}，再派发
     * BlockBreakEvent。
     *
     * <p><b>玩家身份（事件生产者修复）</b>：carrier 记录现在在 {@code reserved} 高 16..47
     * 位携带<b>真实玩家网络实体 id</b>（append-only；低 16 位仍是应用前旧 state）。因此
     * 优先用 {@link com.mcchajian.rt.player.PlayerRegistry#get(int)} 解析出该连接自己的
     * {@link com.mcchajian.rt.bukkit.McPlayer}；{@code 0}=未知（legacy store 写入/覆盖层
     * commit 没有连接上下文）时才回退到旧"恰好 1 名真实在线玩家"启发式；携带了 entity id
     * 但该玩家已离线 → 不派发（绝不把事件归属到另一个玩家）。
     */
    private static boolean dispatchInteractBreak(final McWorld world, final int x, final int y, final int z,
                                                 final int actorEntityId, final int prior) {
        final McPluginManager pm = bukkitPluginManager;
        if (pm == null) {
            return false;
        }
        final Player player = breakEventPlayer(actorEntityId);
        if (player == null) {
            return false;
        }
        // Direct writes may already have installed air on the network thread.
        final BlockPreview block = new BlockPreview(world, x, y, z, prior);
        final ItemStack item = player.getInventory().getItemInMainHand();
        final org.bukkit.event.player.PlayerInteractEvent event =
                new org.bukkit.event.player.PlayerInteractEvent(player,
                        org.bukkit.event.block.Action.LEFT_CLICK_BLOCK,
                        item, block, org.bukkit.block.BlockFace.SELF);
        try {
            pm.call(event);
        } finally {
            block.active = false;
        }
        // P0：返回值 = 插件是否取消。调用方据此**不进入**破块路径（Paper 语义）。
        return event.isCancelled();
    }

    /**
     * 破块事件的玩家归属：{@code entityId > 0} 时只认该玩家（离线 → null，不伪造）；
     * {@code 0}=未知时回退旧启发式（恰好 1 名真实在线玩家，否则 null）。
     */
    private static Player breakEventPlayer(final int actorEntityId) {
        if (actorEntityId > 0) {
            return com.mcchajian.rt.player.PlayerRegistry.get(actorEntityId);
        }
        return soleOnlinePlayer();
    }

    /**
     * 真实放块输入（{@code EV_BLOCK_PLACE}，serverbound Use Item On）→ 先派发
     * {@code PlayerInteractEvent(RIGHT_CLICK_BLOCK)}，再派发 BlockPlaceEvent。
     *
     * <p>身份/物品/面全部来自真实事件记录：{@code entityId} 解析到该连接自己的
     * {@link com.mcchajian.rt.bukkit.McPlayer}；{@code itemId} 经注册表映射为
     * {@link Material}；点击方块 = 放置位置 - 面法向（与 BlockPlaceEvent 的 against 同式）。
     * 未知 entity id（已断线/-1）→ 不派发（不伪造玩家）。
     */
    // Managed placements encode whether the clicked cell itself is being replaced (8)
    // and which hand supplied the item (16). Negative values are legacy unknown faces.
    private static int placementFace(int face) { return face < 0 ? face : face & ~16; }
    private static org.bukkit.inventory.EquipmentSlot placementHand(int face) {
        return face >= 0 && (face & 16) != 0 ? org.bukkit.inventory.EquipmentSlot.OFF_HAND
                                            : org.bukkit.inventory.EquipmentSlot.HAND;
    }

    private static ItemStack placementStack(long handle, int entityId, int itemId, int state, int remaining) {
        if (handle > 0) {
            final var original = com.mcchajian.rt.inventory.InventoryBridge.placementSource(entityId, handle);
            if (original != null) {
                original.setAmount(remaining + 1);
                return original;
            }
        }
        final var held = com.mcchajian.rt.inventory.InventoryBridge.placementMaterial(itemId);
        final var material = held != null ? held : BukkitBridge.materialOfState(state);
        if (material == null || material == Material.AIR) return null;
        // The producer knows whether it actually charged the slot. An older
        // source can only report the game mode at dispatch.
        final var player = handle == -1 ? com.mcchajian.rt.player.PlayerRegistry.get(entityId) : null;
        final boolean creative = handle == -2 || player != null && player.getGameMode() == org.bukkit.GameMode.CREATIVE;
        return new ItemStack(material, Math.max(1, remaining + (creative ? 0 : 1)));
    }

    private static boolean dispatchInteractPlace(final McWorld world, final int entityId, final int x, final int y,
                                                 final int z, final int itemId, final int face,
                                                 final ItemStack original) {
        final McPluginManager pm = bukkitPluginManager;
        if (pm == null) {
            return false;
        }
        final com.mcchajian.rt.bukkit.McPlayer eventPlayer =
                com.mcchajian.rt.player.PlayerRegistry.get(entityId);
        if (eventPlayer == null) {
            return false;
        }
        int againstX = x;
        int againstY = y;
        int againstZ = z;
        switch (placementFace(face)) {
            case 0: againstY = y + 1; break;
            case 1: againstY = y - 1; break;
            case 2: againstZ = z + 1; break;
            case 3: againstZ = z - 1; break;
            case 4: againstX = x + 1; break;
            case 5: againstX = x - 1; break;
            default: break;
        }
        // Bit 3 marks a merge into the block that was clicked. Retain the physical face for Bukkit.
        final org.bukkit.block.BlockFace clickedFace = blockFaceOf(face >= 8 ? face & 7 : face);
        final org.bukkit.block.Block clicked =
                world.getBlockAt(againstX, againstY, againstZ);
        final Material material = com.mcchajian.rt.inventory.InventoryBridge.placementMaterial(itemId);
        final ItemStack item = original != null ? original.clone()
                : material != null ? new ItemStack(material, 1) : null;
        final org.bukkit.event.player.PlayerInteractEvent event =
                new org.bukkit.event.player.PlayerInteractEvent(eventPlayer,
                        org.bukkit.event.block.Action.RIGHT_CLICK_BLOCK, item, clicked,
                        clickedFace, placementHand(face));
        pm.call(event);
        // P0：返回值 = 插件是否取消；调用方据此**不进入**放块路径（Paper useItemOn 语义）。
        return event.isCancelled() || event.useItemInHand() == org.bukkit.event.Event.Result.DENY;
    }

    // These results are per action. A later /setblock, explosion, fluid
    // update or second interaction is never evidence of cancellation.
    private static final int BLOCK_ACCEPTED = 1, BLOCK_NO_DROPS = 2,
            BLOCK_RESTORED = 3, BLOCK_CONFLICT = 4;

    private static int rollbackBlockState(final McWorld world, final int x, final int y, final int z,
                                          final int expected, final int prior) {
        final boolean restored;
        if (world.dimensionId() != 0) {
            restored = NativeBridge.worldRollbackInDimension(world.dimensionId(), x, y, z, expected, prior) != 0;
        } else if (StoreView.isAttached()) {
            restored = NativeBridge.storeRollback(x, y, z, expected, prior) != 0;
        } else {
            restored = WorldView.getState(x, y, z) == expected && WorldView.setState(x, y, z, prior);
        }
        return restored ? BLOCK_RESTORED : BLOCK_CONFLICT;
    }

    /**
     * P0：PlayerInteractEvent 取消 → 后续破块/放块被阻止的证据日志
     * （限流：前 {@value #PLACE_EVENT_LOG_FIRST} 条 + 每 {@value #PLACE_EVENT_LOG_STRIDE} 条；
     * 默认无网络运行零输出，既有 43 行不变）。
     */
    private static void logInteractCancelled(final String kind, final int x, final int y,
                                             final int z, final int state) {
        interactCancelLogs++;
        if (interactCancelLogs <= PLACE_EVENT_LOG_FIRST
                || (PLACE_EVENT_LOG_STRIDE > 0L
                    && interactCancelLogs % PLACE_EVENT_LOG_STRIDE == 0L)) {
            System.out.printf("[interact] PlayerInteractEvent CANCELLED -> %s aborted "
                    + "(no Bukkit %sEvent): pos=(%d,%d,%d) rolledBackState=%d "
                    + "(host will reconcile the event)%n",
                    kind, "break".equals(kind) ? "BlockBreak" : "BlockPlace",
                    x, y, z, state);
        }
    }

    /** C++ Direction 序（0=DOWN..5=EAST）→ 真实 {@link org.bukkit.block.BlockFace}。 */
    private static org.bukkit.block.BlockFace blockFaceOf(final int face) {
        switch (face) {
            case 0: return org.bukkit.block.BlockFace.DOWN;
            case 1: return org.bukkit.block.BlockFace.UP;
            case 2: return org.bukkit.block.BlockFace.NORTH;
            case 3: return org.bukkit.block.BlockFace.SOUTH;
            case 4: return org.bukkit.block.BlockFace.WEST;
            case 5: return org.bukkit.block.BlockFace.EAST;
            default: return org.bukkit.block.BlockFace.SELF;
        }
    }

    /** 恰好 1 名真实在线玩家时返回该玩家；0 名/多人返回 null（不猜测身份）。 */
    private static Player soleOnlinePlayer() {
        if (!com.mcchajian.rt.player.PlayerRegistry.hasRealPlayers()) {
            return null;
        }
        final java.util.List<com.mcchajian.rt.bukkit.McPlayer> online =
                com.mcchajian.rt.player.PlayerRegistry.online();
        return (online.size() == 1) ? online.get(0) : null;
    }

    /**
     * P5b：把一条 {@code EV_BLOCK} 映射为原生 Bukkit {@link BlockBreakEvent} 并同步分发。
     *
     * <p>语义（契约 §3）：坐标由 index 解出，方块状态由 {@code WorldView.rawState} 反映；
     * 事件构造为 {@code BlockBreakEvent(block, null)}（无玩家上下文）。
     * 分发后若事件被取消，则用事件携带的 {@code prevState} 调 {@link WorldView#setState} 回写。
     *
     * <p><b>去重</b>：本进程同时保留 P5a 自定义事件路径；若同一条记录已被自定义总线
     * 取消并回写过（{@code be.cancelled=true}），此处不再重复写，避免把冻结基线
     * {@code [events] block=4} 变成 5（两条路径"各自计数"，但世界回写只做一次）。
     */
    private static void dispatchBukkit(final BlockEvent be) {
        final SimplePluginManager pm = bukkitPluginManager;
        if (pm == null) {
            return;
        }
        final Block block = BukkitBridge.createBlock(be.x, be.y, be.z);
        final BlockBreakEvent event = new BlockBreakEvent(block, null);
        // 一处派发 → 两个订阅者：同一条真实破块先 post 到 Forge 游戏总线
        // （无 Forge 订阅者时内部 1 次 volatile 读直接返回，零事件对象构造）。
        final boolean forgeCancelled = com.mcchajian.rt.mod.forge.ForgeGameEvents.postBlockBreak(
                bukkitWorld, be.x, be.y, be.z, be.prevState, null, null);
        // Fabric：PlayerBlockBreakEvents.BEFORE（真实可取消语义；无模组时返回 true）。
        final boolean fabricCancelled = !com.mcchajian.rt.mod.FabricEventHooks.allowBlockBreak(
                com.mcchajian.rt.mixin.RealShadowRuntime.eventWorldLevel(bukkitWorld), null,
                com.mcchajian.rt.mixin.RealShadowRuntime.eventBlockPos(be.x, be.y, be.z),
                com.mcchajian.rt.mixin.RealShadowRuntime.eventBlockState(be.prevState), null);
        bukkitDispatched++;
        pm.call(event);
        if (event.isCancelled() || forgeCancelled || fabricCancelled) {
            if (event.isCancelled()) {
                bukkitCancelled++;
            }
            if (!be.cancelled) {
                WorldView.setState(be.x, be.y, be.z, be.prevState);
            }
        } else {
            // Fabric：PlayerBlockBreakEvents.AFTER（只观察）—— 破坏真的发生后才派发。
            com.mcchajian.rt.mod.FabricEventHooks.fireBlockBreakAfter(
                    com.mcchajian.rt.mixin.RealShadowRuntime.eventWorldLevel(bukkitWorld), null,
                    com.mcchajian.rt.mixin.RealShadowRuntime.eventBlockPos(be.x, be.y, be.z),
                    com.mcchajian.rt.mixin.RealShadowRuntime.eventBlockState(be.prevState), null);
        }
    }

    /**
     * P8b-3：把一条 {@code EV_BLOCK2} 映射为原生 Bukkit {@link BlockBreakEvent} 并同步分发。
     *
     * <p>与 {@link #dispatchBukkit(BlockEvent)} 的差别只有坐标来源：这里是<b>真实世界坐标</b>
     * （{@code y ∈ [-64,320)}，由 {@code a} 的 9 位 y64 段解出），因此 {@code McBlock.getType()}
     * 在挂载镜像时读 store、未挂载时按 64³ 视图（越界返回 0 = AIR）。
     *
     * <p>取消语义与 type=2 完全一致（契约 §2）：{@code isCancelled()} → 用事件携带的
     * {@code prevState}（= 记录 {@code reserved}）回写。回写目标按 P8a 的既有分流规则：
     * 挂载镜像时写 {@link StoreView#setState}（真实世界坐标，0 JNI、不产生伪 EV_BLOCK），
     * 否则退回 {@link WorldView#setState}。真实坐标对 64³ 视图必然是越界写（{@code setState}
     * 返回 {@code false}、世界不变），故未挂载路径不会因本分支多出任何覆盖层写入。
     *
     * <p>计数：{@code dispatched} 会照常 +1（契约 §2「不发新的计数」指不新增计数行，
     * 但每次派发仍计入既有 {@code [bukkit.json] dispatched}），取消则同时计 {@code cancelled}。
     */
    private static int dispatchBukkit2(final McWorld world, final int x, final int y, final int z,
                                        final int writtenState, final int prevState, final boolean networkOrigin,
                                        final int actorEntityId, final MiningBreak mining) {
        final SimplePluginManager pm = bukkitPluginManager;
        if (pm == null) {
            if (mining != null) mining.commit(mining.experience());
            return BLOCK_ACCEPTED;
        }
        final BlockPreview preview = networkOrigin ? new BlockPreview(world, x, y, z, prevState) : null;
        final Block block = preview != null ? preview : world.getBlockAt(x, y, z);
        // 事件生产者修复：携带真实玩家网络实体 id 时把真实 McPlayer 贴到事件上
        // （{@code getPlayer()} 不再是 null）；0=未知 → 旧行为（null，回退启发式）。
        final Player eventPlayer = breakEventPlayer(actorEntityId);
        final BlockBreakEvent event = new BlockBreakEvent(block, eventPlayer);
        if (mining != null) event.setExpToDrop(mining.experience());
        // 一处派发 → 两个订阅者：同一次真实破块先 post 到 Forge 游戏总线
        // （Forge 侧取消与 Bukkit 取消合并到同一个 A-7 回滚路径）。
        final boolean forgeCancelled = com.mcchajian.rt.mod.forge.ForgeGameEvents.postBlockBreak(
                world, x, y, z, prevState, eventPlayer,
                (eventPlayer != null) ? eventPlayer.getName() : null);
        // Fabric：PlayerBlockBreakEvents.BEFORE（同一个真实破块派发点；无模组时返回 true）。
        final boolean fabricCancelled = !com.mcchajian.rt.mod.FabricEventHooks.allowBlockBreak(
                com.mcchajian.rt.mixin.RealShadowRuntime.eventWorldLevel(world),
                com.mcchajian.rt.mixin.RealShadowRuntime.eventPlayer(eventPlayer),
                com.mcchajian.rt.mixin.RealShadowRuntime.eventBlockPos(x, y, z),
                com.mcchajian.rt.mixin.RealShadowRuntime.eventBlockState(prevState), null);
        bukkitDispatched++;
        try {
            pm.call(event);
        } finally {
            if (preview != null) preview.active = false;
        }
        if (event.isCancelled() || forgeCancelled || fabricCancelled) {
            if (event.isCancelled()) {
                bukkitCancelled++;
            }
            // A-7：回滚必须经 C++（写段 + 刷槽、不发事件），不得 Java 直写权威段
            return rollbackBlockState(world, x, y, z, writtenState, prevState);
        }
        if (mining != null) mining.commit(event.getExpToDrop());
        // Fabric：PlayerBlockBreakEvents.AFTER（破坏真的发生后才派发）。
        com.mcchajian.rt.mod.FabricEventHooks.fireBlockBreakAfter(
                com.mcchajian.rt.mixin.RealShadowRuntime.eventWorldLevel(world),
                com.mcchajian.rt.mixin.RealShadowRuntime.eventPlayer(eventPlayer),
                com.mcchajian.rt.mixin.RealShadowRuntime.eventBlockPos(x, y, z),
                com.mcchajian.rt.mixin.RealShadowRuntime.eventBlockState(prevState), null);
        if (networkOrigin && !event.isDropItems()) {
            if (actorEntityId <= 0) NativeBridge.cmdRingPublishDropGuard(world.dimensionId(), x, y, z);
            return BLOCK_NO_DROPS;
        }
        return BLOCK_ACCEPTED;
    }

    /**
     * 事件生产者修复（2026-12-11）：把一条 {@code EV_ENTITY_DAMAGE} 映射为真实 Bukkit
     * {@link EntityDamageEvent} 并同步分发（受害者 = 真实
     * {@link com.mcchajian.rt.bukkit.McPlayer}，不是探针构造的假实体）。
     *
     * <p><b>真实生产者链路</b>：真实客户端发 serverbound {@code Use Entity 0x19}
     * （mouse=attack）→ C++ 连接线程入队 → 宿主 tick 线程调 {@code mc_combat_attack}
     * 结算（扣血/无敌帧/击退/死亡记账）→ 推本事件 → 本方法派发 Bukkit 事件。
     *
     * <p><b>取消语义</b>：插件 {@code setCancelled(true)} → 调
     * {@link NativeBridge#combatRestoreHealth} 把 C++ 结算回滚到事件前血量
     * （{@code healthBefore}），清死亡位（致死时）与无敌帧；击退速度明确不回滚
     * （见 {@code combat.h} 的简化说明）。
     *
     * <p><b>诚实边界</b>：受害者 entity id 已离线/未知 → 不派发（计
     * {@code entityDamageOrphan}），绝不把伤害事件伪造到别的玩家身上。死亡且未取消时由宿主在回滚后调用
     * {@link #networkPlayerDeath}，所有致死来源共用一处派发。
     */
    private static void dispatchEntityDamage(final int victimEntityId,
                                             final int attackerEntityId,
                                             final double damage,
                                             final double healthBefore,
                                             final boolean killed) {
        final McPluginManager pm = bukkitPluginManager;
        if (pm == null) {
            return;
        }
        final com.mcchajian.rt.bukkit.McPlayer victim =
                com.mcchajian.rt.player.PlayerRegistry.get(victimEntityId);
        if (victim == null) {
            // 受害者已离线（C++ 的网络槽已回收）：不构造假实体、不派发。
            entityDamageOrphan++;
            return;
        }
        final com.mcchajian.rt.bukkit.McPlayer attacker =
                com.mcchajian.rt.player.PlayerRegistry.get(attackerEntityId);
        final String attackerName = (attacker != null) ? attacker.getName() : "unknown";
        // 一处派发 → 两个订阅者：同一次真实伤害也 post 到 Forge 游戏总线
        // （LivingDamageEvent 不可取消/只观察；C++ 已完成结算，Forge 侧改值不回滚扣血，
        //  诚实边界写在 ForgeGameEvents.postLivingDamage 的注释里）。
        com.mcchajian.rt.mod.forge.ForgeGameEvents.postLivingDamage(
                victim, victim.getName(), (float) damage, attacker, attackerName);
        // Fabric：ServerLivingEntityEvents.ALLOW_DAMAGE（真实可取消语义 —— 任一监听器返回
        // false 即拒绝结算，走与 Bukkit 取消相同的 C++ 回滚路径）。无 Fabric 模组时
        // FabricEventHooks 返回 true，零输出、零行为变化。
        final boolean fabricDenied = !com.mcchajian.rt.mod.FabricEventHooks.allowDamage();
        final EntityDamageEvent event = new EntityDamageEvent(victim,
                EntityDamageEvent.DamageCause.ENTITY_ATTACK, damage, attacker);
        if (fabricDenied && !event.isCancelled()) {
            event.setCancelled(true);
        }
        entityDamageDispatched++;
        pm.call(event);
        final boolean cancelled = event.isCancelled();
        boolean rollbackOk = false;
        if (cancelled) {
            entityDamageCancelled++;
            try {
                NativeBridge.combatRestoreHealth(victimEntityId, healthBefore, killed);
                rollbackOk = true;
            } catch (Throwable failure) {
                System.out.printf("[damage] ROLLBACK FAILED victim=%d health_before=%.3f: %s%n",
                        victimEntityId, healthBefore, failure);
            }
        }
        double healthNow = healthBefore;
        try {
            healthNow = victim.getHealth();
        } catch (Throwable ignored) {
            // 池不可用（纯 JVM 自检场景）：日志用事件前血量，不伪造读数
        }
        logDamage(EntityDamageEvent.DamageCause.ENTITY_ATTACK, victimEntityId, victim.getName(), attackerEntityId, attackerName,
                damage, healthBefore, healthNow, cancelled, killed, rollbackOk);
        if (!cancelled) {
            // Fabric：ServerLivingEntityEvents.AFTER_DAMAGE（只观察，不可取消）——
            // 真实扣血已结算后才派发。
            com.mcchajian.rt.mod.FabricEventHooks.fireAfterDamage();
            victim.setLastDamageCause(event);
            victim.exhaust(0.1f, org.bukkit.event.entity.EntityExhaustionEvent.ExhaustionReason.DAMAGED);
            if (attacker != null) {
                attacker.exhaust(0.1f, org.bukkit.event.entity.EntityExhaustionEvent.ExhaustionReason.ATTACK);
            }
        }
    }

    private static boolean meleeTargetable(com.mcchajian.rt.bukkit.McPlayer player) {
        return player.getGameMode() != org.bukkit.GameMode.CREATIVE &&
                player.getGameMode() != org.bukkit.GameMode.SPECTATOR && !player.isInvulnerable();
    }

    /** Prepare a PvP hit on the host tick. Null vetoes all damage and physical feedback. */
    public static EntityDamageByEntityEvent networkPlayerAttack(int victimId, int attackerId,
                                                                 double damage) {
        final var victim = com.mcchajian.rt.player.PlayerRegistry.get(victimId);
        final var attacker = com.mcchajian.rt.player.PlayerRegistry.get(attackerId);
        if (victim == null || attacker == null || victim == attacker || !meleeTargetable(victim)
                || attacker.getGameMode() == org.bukkit.GameMode.SPECTATOR
                || !com.mcchajian.rt.bukkit.PlayerMelee.permitsFriendlyFire(attacker, victim)) return null;
        final var source = org.bukkit.damage.DamageSource.builder(org.bukkit.damage.DamageType.PLAYER_ATTACK)
                .withCausingEntity(attacker).withDirectEntity(attacker).build();
        final var event = new EntityDamageByEntityEvent(attacker, victim,
                EntityDamageEvent.DamageCause.ENTITY_ATTACK, source, damage);
        return dispatchPlayerAttack(event, null) ? event : null;
    }

    /** Check before picking the nearest player, so an ally cannot shield a target behind them. */
    public static boolean networkArrowTarget(int shooterId, int targetId) {
        final var shooter = com.mcchajian.rt.player.PlayerRegistry.get(shooterId);
        final var target = com.mcchajian.rt.player.PlayerRegistry.get(targetId);
        return shooter != null && target != null && shooter != target
                && com.mcchajian.rt.bukkit.PlayerMelee.permitsFriendlyFire(target, shooter);
    }

    public static byte[] networkEggHatch(int id) {
        return com.mcchajian.rt.bukkit.PlayerArrows.hatch(id);
    }

    public static boolean networkHatchSpawn(int dimension, int wire) {
        return com.mcchajian.rt.entity.MobViews.approveSpawn(dimension,wire,3);
    }

    public static boolean networkCreatureSpawn(int dimension, int wire, int origin) {
        return com.mcchajian.rt.entity.MobViews.approveSpawn(dimension,wire,origin);
    }

    public static void networkBeaconTick(int dimension, int x, int y, int z, int before, int levels,
                                         long instance, boolean pulse) {
        com.mcchajian.rt.inventory.BeaconState.tick(dimension, x, y, z, before, levels, instance, pulse);
    }

    public static boolean networkSpawnerSpawn(int dimension, int wire, int x, int y, int z) {
        return com.mcchajian.rt.entity.MobViews.approveSpawnerSpawn(dimension, wire, x, y, z);
    }

    /** Called on the server thread when the End has players or its last dragon just left. */
    public static void networkDragonTick() {
        com.mcchajian.rt.bukkit.McDragonBattle.tick();
    }

    public static int[] networkShulkerTeleport(int dimension, int wire, int x, int y, int z) {
        return com.mcchajian.rt.bukkit.ShulkerFlight.teleport(dimension, wire, x, y, z);
    }

    public static void networkShulkerEffect(int dimension, int wire, int target) {
        com.mcchajian.rt.bukkit.FireballEvents.levitate(dimension, wire, target);
    }

    public static long networkRosePlayerSize(int player) {
        return com.mcchajian.rt.bukkit.WitherRoses.playerSize(player);
    }

    public static void networkWitherRose(int dimension, int wire, int x, int y, int z) {
        com.mcchajian.rt.bukkit.WitherRoses.contact(dimension, wire, x, y, z);
    }

    public static void networkWitherEffect(int dimension, int wire, int target, int ticks) {
        com.mcchajian.rt.bukkit.FireballEvents.witherEffect(dimension, wire, target, ticks);
    }

    public static int networkWitherTarget(int dimension, int wire, int target, boolean retaliation) {
        return com.mcchajian.rt.entity.WitherActions.target(dimension, wire, target, retaliation);
    }

    public static boolean networkWitherBreak(int dimension, int wire, int x, int y, int z) {
        return com.mcchajian.rt.entity.WitherActions.block(dimension, wire, x, y, z);
    }

    public static void networkWitherBars(int[] rows) {
        com.mcchajian.rt.entity.WitherActions.bars(rows);
    }

    public static long networkWitherPrime(int dimension, int wire) {
        return com.mcchajian.rt.entity.WitherActions.prime(dimension, wire);
    }

    public static double networkWitherHeal(int dimension, int wire, int reason, double amount) {
        return com.mcchajian.rt.entity.WitherActions.regain(dimension, wire, reason, amount);
    }

    public static int networkVillagerCareer(int dimension, int wire, int job) {
        return com.mcchajian.rt.entity.VillagerActions.career(dimension,wire,job);
    }

    public static void networkVillagerWork(int dimension, int wire, boolean restock) {
        com.mcchajian.rt.entity.VillagerActions.work(dimension,wire,restock);
    }

    public static int networkEndermanStare(int dimension, int wire, int player) {
        return com.mcchajian.rt.bukkit.EndermanActions.stare(dimension, wire, player);
    }

    public static double[] networkEndermanTeleport(int dimension, int wire, int reason, double x, double y, double z) {
        return com.mcchajian.rt.bukkit.EndermanActions.teleport(dimension, wire, reason, x, y, z);
    }

    public static int networkVillagerUse(int dimension, int wire, int actor, int hand) {
        return com.mcchajian.rt.inventory.VillagerTrades.interact(dimension, wire, actor, hand);
    }

    public static int networkCreeperUse(int dimension, int wire, int actor, int hand) {
        return com.mcchajian.rt.bukkit.CreeperActions.use(dimension, wire, actor, hand);
    }

    public static long networkCreeperPrime(int dimension, int wire, float radius) {
        return com.mcchajian.rt.bukkit.CreeperActions.prime(dimension, wire, radius);
    }

    public static boolean networkFireballLaunch(int dimension, int wire) {
        return com.mcchajian.rt.bukkit.FireballEvents.launch(dimension, wire);
    }

    public static boolean networkFireballHit(int dimension, int wire, int target, int x, int y, int z, int face) {
        return com.mcchajian.rt.bukkit.FireballEvents.hit(dimension, wire, target, x, y, z,
                face < 0 || face > 5 ? null : blockFaceOf(face));
    }

    public static long networkFireballPrime(int dimension, int wire) {
        return com.mcchajian.rt.bukkit.FireballEvents.prime(dimension, wire);
    }

    public static boolean networkFireballDeflect(int dimension, int wire, int player) {
        return com.mcchajian.rt.bukkit.FireballEvents.deflect(dimension, wire, player);
    }

    public static double networkFireballDamage(int dimension, int wire, int mob, int type, double damage) {
        return com.mcchajian.rt.bukkit.FireballEvents.damage(dimension, wire, mob, type, damage);
    }

    public static byte[] networkFireballDeath(int dimension, int wire, int mob, int type, int lootContext,
                                               boolean loot, boolean hostile, boolean xpCapacity, int[] fallback) {
        return com.mcchajian.rt.bukkit.FireballEvents.death(dimension, wire, mob, type, lootContext,
                loot, hostile, xpCapacity, fallback);
    }

    public static void networkFireballDeathApplied(int dimension, int wire, int mob, boolean committed) {
        if (com.mcchajian.rt.bukkit.FireballEvents.applied(dimension, wire, mob, committed)) entityDeathDispatched++;
    }

    public static int networkMobSunlight(int dimension, int wire, int wear) {
        return com.mcchajian.rt.bukkit.MobSunlight.apply(dimension, wire, wear);
    }

    public static int networkFireballCombust(int dimension, int wire, int target, int ticks) {
        return com.mcchajian.rt.bukkit.FireballEvents.combust(dimension, wire, target, ticks);
    }

    public static boolean networkBlastIgnite(int dimension, int wire, int kind, int x, int y, int z) {
        return com.mcchajian.rt.bukkit.FireballEvents.ignite(dimension, wire, kind, x, y, z);
    }

    public static int[] networkBlockExplosion(int dimension, int wire, int kind, double x, double y, double z,
                                              float yield, int[] positions) {
        return com.mcchajian.rt.bukkit.FireballEvents.blocks(dimension, wire, kind, x, y, z, yield, positions);
    }

    public static boolean networkShipFrame(int wire, int player, int projectile, int action, int hand) {
        return com.mcchajian.rt.bukkit.ShipFrameView.act(wire, player, projectile, action, hand);
    }

    public static long networkCrystalHit(int dimension, int wire, int attacker, int projectile, double amount) {
        return com.mcchajian.rt.bukkit.DragonEvents.crystalHit(dimension, wire, attacker, projectile, amount);
    }

    public static double networkDragonHeal(int wire, int crystal, double amount) {
        return com.mcchajian.rt.bukkit.DragonEvents.heal(wire, crystal, amount);
    }

    public static int networkDragonPhase(int wire, int from, int to) {
        return com.mcchajian.rt.bukkit.DragonEvents.phase(wire, from, to);
    }

    public static double networkDragonCrystalDamage(int wire, int crystal, int player, double amount) {
        return com.mcchajian.rt.bukkit.DragonEvents.crystalDamage(wire, crystal, player, amount);
    }

    public static double[] networkEndPortal(int actor, int from, boolean available, double x, double y, double z) {
        return com.mcchajian.rt.bukkit.PlayerEndPortals.travel(actor, from, available, x, y, z);
    }

    public static double[] networkPlayerPortal(int actor, int from, int to, double x, double y, double z) {
        return com.mcchajian.rt.bukkit.PlayerNetherPortals.search(actor, from, to, x, y, z);
    }

    public static boolean networkPortalCreate(int actor, int from, int to, int[] rows) {
        return com.mcchajian.rt.bukkit.PlayerNetherPortals.create(actor, from, to, rows);
    }

    public static double[] networkPortalExit(int actor, int from, int to, double x, double y, double z,
                                            float yaw, float pitch) {
        return com.mcchajian.rt.bukkit.PlayerNetherPortals.exit(actor, from, to, x, y, z, yaw, pitch);
    }

    /** Shared preflight for player and ender pearl contacts. Host owns cooldown and movement. */
    public static double[] networkEndGateway(int actor, int dimension, int x, int y, int z,
                                             double toX, double toY, double toZ) {
        return com.mcchajian.rt.bukkit.PlayerTeleports.gateway(actor, dimension, x, y, z, toX, toY, toZ);
    }

    public static boolean networkDragonEgg(int actor, int dimension, int x, int y, int z,
                                           int toX, int toY, int toZ, int hand, int face, boolean attack) {
        if (hand < 0 || hand > 1 || face < 0 || face > 5) return false;
        return com.mcchajian.rt.bukkit.DragonEvents.egg(actor, dimension, x, y, z, toX, toY, toZ,
                hand == 0 ? org.bukkit.inventory.EquipmentSlot.HAND : org.bukkit.inventory.EquipmentSlot.OFF_HAND,
                blockFaceOf(face), attack);
    }

    public static int networkAnimalLove(int dimension, int wire, int feeder, int ticks) {
        return com.mcchajian.rt.entity.MobViews.approveLove(dimension, wire, feeder, ticks);
    }

    public static int networkAnimalBreed(int dimension, int father, int mother, int child,
                                         long breederMost, long breederLeast, int item, int experience) {
        return com.mcchajian.rt.entity.MobViews.approveBreed(dimension, father, mother, child,
                breederMost, breederLeast, item, experience);
    }

    public static int networkSkeletonShoot(int dimension, int shooter, double x, double y, double z,
                                           double vx, double vy, double vz, double damage) {
        return com.mcchajian.rt.bukkit.SkeletonArrows.shoot(dimension, shooter, x, y, z, vx, vy, vz, damage);
    }

    public static int networkSkeletonEffect(int arrow, int target) {
        return com.mcchajian.rt.bukkit.SkeletonArrows.apply(arrow, target);
    }

    public static boolean networkArrowContact(int arrow, int entity, int x, int y, int z, int face) {
        return com.mcchajian.rt.bukkit.PlayerArrows.contact(arrow, entity, x, y, z, face);
    }

    public static long networkBottleImpact(int bottle, int entity, int x, int y, int z, int face) {
        return com.mcchajian.rt.bukkit.PlayerArrows.bottleImpact(bottle, entity, x, y, z, face);
    }

    public static int networkPotionImpact(int wire, int target, int x, int y, int z, int face) {
        return com.mcchajian.rt.bukkit.PotionImpacts.contact(wire, target, x, y, z, face);
    }

    public static double networkPotionRegain(int dimension, int target) {
        return com.mcchajian.rt.bukkit.PotionImpacts.regeneration(dimension, target);
    }

    public static double networkMobPotionTick(int dimension, int wire, long state) {
        return com.mcchajian.rt.entity.MobPotionEffects.tick(dimension, wire, state);
    }

    public static void networkMobPotionExpired(int dimension, int wire, long state) {
        com.mcchajian.rt.entity.MobPotionEffects.expired(dimension, wire, state);
    }

    public static void networkPotionCloud(int wire) {
        com.mcchajian.rt.bukkit.PotionImpacts.cloud(wire);
    }

    public static boolean networkArrowPickup(int arrow, int picker) {
        return com.mcchajian.rt.bukkit.PlayerArrows.pickup(arrow, picker);
    }

    public static com.mcchajian.rt.bukkit.PlayerMelee networkArrowDamage(
            int arrow, int attacker, int victim, int resistance) {
        return networkArrowDamagePart(arrow, attacker, victim, resistance, 0);
    }

    public static com.mcchajian.rt.bukkit.PlayerMelee networkArrowDamagePart(
            int arrow, int attacker, int victim, int resistance, int part) {
        var hit = com.mcchajian.rt.bukkit.PlayerArrows.damage(arrow, attacker, victim, resistance, part);
        return hit != null && dispatchPlayerAttack(hit.event(), hit) ? hit : null;
    }

    public static com.mcchajian.rt.bukkit.PlayerMelee networkPlayerMelee(
            int victimId, int attackerId, int flags, int attackBonus, int resistance) {
        final var victim = com.mcchajian.rt.player.PlayerRegistry.get(victimId);
        final var attacker = com.mcchajian.rt.player.PlayerRegistry.get(attackerId);
        if (victim == null || attacker == null || victim == attacker || !meleeTargetable(victim)
                || attacker.getGameMode() == org.bukkit.GameMode.SPECTATOR
                || !com.mcchajian.rt.bukkit.PlayerMelee.permitsFriendlyFire(attacker, victim)) return null;
        var hit = new com.mcchajian.rt.bukkit.PlayerMelee(victim, attacker, flags, attackBonus, resistance);
        return dispatchPlayerAttack(hit.event(), hit) ? hit : null;
    }

    public static com.mcchajian.rt.bukkit.PlayerMelee networkPlayerMeleeMob(
            int attackerId, int flags, int attackBonus, int mobId, int mobSlot, String name, double maxHealth) {
        return networkPlayerMeleeMobPart(attackerId, flags, attackBonus, mobId, mobSlot, name, maxHealth, 0);
    }

    public static com.mcchajian.rt.bukkit.PlayerMelee networkPlayerMeleeMobPart(
            int attackerId, int flags, int attackBonus, int mobId, int mobSlot, String name, double maxHealth,
            int part) {
        final var attacker = com.mcchajian.rt.player.PlayerRegistry.get(attackerId);
        if (attacker == null || attacker.getGameMode() == org.bukkit.GameMode.SPECTATOR) return null;
        final var victim = com.mcchajian.rt.entity.CombatMob.view(
                attacker.getWorld(), mobId, mobSlot, name, maxHealth);
        if (victim == null || part < 0 || part > 8 ||
                (part > 0 && !(victim instanceof org.bukkit.entity.EnderDragon))) return null;
        var hit = new com.mcchajian.rt.bukkit.PlayerMelee(victim, attacker, flags, attackBonus, 0, part);
        return dispatchPlayerAttack(hit.event(), hit) ? hit : null;
    }

    public static byte[] networkMobDeath(com.mcchajian.rt.bukkit.PlayerMelee hit, int dimension,
                                         int lootContext, boolean loot, boolean hostile,
                                         boolean xpCapacity, int[] fallback) {
        return hit.mobDeath(dimension, lootContext, loot, hostile, xpCapacity, fallback);
    }

    public static long networkPlayerMeleeResolution(com.mcchajian.rt.bukkit.PlayerMelee hit) {
        return hit.resolution();
    }

    public static int networkPlayerMeleeApplied(com.mcchajian.rt.bukkit.PlayerMelee hit,
                                                 double healthBefore, double healthAfter) {
        if (healthAfter <= 0 && hit.publishMobDeath()) entityDeathDispatched++;
        int result = hit.applied();
        networkPlayerAttackApplied(hit.event(), healthBefore, healthAfter);
        return result;
    }

    private static boolean dispatchPlayerAttack(EntityDamageByEntityEvent event,
                                                com.mcchajian.rt.bukkit.PlayerMelee hit) {
        final var victim = (org.bukkit.entity.LivingEntity) event.getEntity();
        final var attacker = (com.mcchajian.rt.bukkit.McPlayer) event.getDamageSource().getCausingEntity();
        final boolean allowed = com.mcchajian.rt.mod.FabricEventHooks.allowDamage();
        if (!allowed) event.setCancelled(true);
        entityDamageDispatched++;
        final var manager = bukkitPluginManager;
        if (manager != null) manager.call(event);
        final double adjusted = event.getFinalDamage();
        if (!allowed || event.isCancelled() || (hit != null ? !hit.accept()
                : !(adjusted > 0) || !Float.isFinite((float) adjusted))) {
            entityDamageCancelled++;
            final double health = victim.getHealth();
            logDamage(event.getCause(), victim.getEntityId(), victim.getName(), attacker.getEntityId(), attacker.getName(),
                    event.getOriginalDamage(EntityDamageEvent.DamageModifier.BASE),
                    health, health, true, false, true);
            return false;
        }
        // A listener can change modes while resolving this very hit.
        return attacker.getGameMode() != org.bukkit.GameMode.SPECTATOR &&
                (victim instanceof com.mcchajian.rt.bukkit.McPlayer player
                    ? meleeTargetable(player) : victim.isValid());
    }

    /** Only called after native combat accepted the exact event returned by networkPlayerAttack. */
    public static void networkPlayerAttackApplied(EntityDamageByEntityEvent event, double healthBefore,
                                                   double healthAfter) {
        final var victim = (org.bukkit.entity.LivingEntity) event.getEntity();
        final var attacker = (com.mcchajian.rt.bukkit.McPlayer) event.getDamageSource().getCausingEntity();
        if (victim instanceof com.mcchajian.rt.bukkit.McPlayer player) player.setLastDamageCause(event);
        final double damage = event.getFinalDamage();
        logDamage(event.getCause(), victim.getEntityId(), victim.getName(), attacker.getEntityId(), attacker.getName(),
                damage, healthBefore, healthAfter, false, healthAfter <= 0, false);
        com.mcchajian.rt.mod.forge.ForgeGameEvents.postLivingDamage(
                victim, victim.getName(), (float) damage, attacker, attacker.getName());
        com.mcchajian.rt.mod.FabricEventHooks.fireAfterDamage();
        if (healthAfter < healthBefore && victim instanceof com.mcchajian.rt.bukkit.McPlayer player) {
            player.exhaust(0.1f, org.bukkit.event.entity.EntityExhaustionEvent.ExhaustionReason.DAMAGED);
        }
        if (event.getCause() != EntityDamageEvent.DamageCause.PROJECTILE) {
            attacker.exhaust(0.1f, org.bukkit.event.entity.EntityExhaustionEvent.ExhaustionReason.ATTACK);
        }
    }

    /** Called once per lethal transition on the host tick, after damage rollback. */
    public static byte[] networkPlayerDeath(final int entityId, final int attackerId,
                                             final int damageType, final double damage,
                                             final String defaultMessage, final boolean xpCapacity) {
        return playerDeath(entityId, attackerId, damageType, damage, defaultMessage, xpCapacity, false, null);
    }

    /** A newer host can pass the responsible player's UUID through to XP orb callbacks. */
    public static byte[] networkPlayerDeathWithTrigger(int entityId, int attackerId, int damageType,
                                                       double damage, String message, boolean xpCapacity) {
        return playerDeath(entityId, attackerId, damageType, damage, message, xpCapacity, true, null);
    }

    /** Native-owned, unpaid menu inputs and carrying stack, encoded from the authoritative snapshot. */
    public static byte[] networkPlayerDeathWithMenu(int entityId, int attackerId, int damageType,
                                                    double damage, String message, boolean xpCapacity,
                                                    byte[] temporaryItems) {
        return playerDeath(entityId, attackerId, damageType, damage, message, xpCapacity, true, temporaryItems);
    }

    private static byte[] playerDeath(int entityId, int attackerId, int damageType, double damage,
                                      String defaultMessage, boolean xpCapacity, boolean includeTrigger,
                                      byte[] temporaryItems) {
        final var player = com.mcchajian.rt.player.PlayerRegistry.get(entityId);
        if (player == null || player.getHealth() > 0) return null;
        final var killer = damageType == 34
                ? com.mcchajian.rt.player.PlayerRegistry.get(attackerId) : null;
        final byte[] result = com.mcchajian.rt.player.PlayerDeathHandler.handleDeath(
                player, killer, damageType, damage, defaultMessage, tickCount, bukkitPluginManager,
                xpCapacity, includeTrigger, temporaryItems);
        entityDeathDispatched++;
        return result;
    }

    /** Host-tick food accounting and the authoritative game mode in one JNI call. */
    public static int networkPlayerSurvivalTick(int entityId, int difficulty, int hunger, int flags,
                                                float distance, double health) {
        final var player = com.mcchajian.rt.player.PlayerRegistry.get(entityId);
        return player == null ? -1 : player.tickFood(difficulty, hunger, flags, distance, health);
    }

    /** Invoked only in nonempty columns or when air or a swimming pose still needs an update. */
    public static long networkPlayerWaterTick(int entityId, int dimension, int feet, int head, int flags,
                                              double eyeY) {
        final var player = com.mcchajian.rt.player.PlayerRegistry.get(entityId);
        return player == null ? 0L : player.tickWater(dimension, feet, head, flags, eyeY);
    }

    /** Read live attributes only on landing, before the normal damage event. */
    public static com.mcchajian.rt.bukkit.PlayerProtection networkIncomingLanding(
            int victimId, double distance, int resistance, int jumpBonus, double blockMultiplier) {
        final var victim = com.mcchajian.rt.player.PlayerRegistry.get(victimId);
        if (victim == null || !Double.isFinite(distance) || !(distance > 0.0)) return null;
        final var safe = victim.getAttribute(org.bukkit.attribute.Attribute.SAFE_FALL_DISTANCE);
        final var scale = victim.getAttribute(org.bukkit.attribute.Attribute.FALL_DAMAGE_MULTIPLIER);
        double height = distance + 1.0e-6 - ((safe == null ? 3.0 : safe.getValue()) + jumpBonus);
        double damage = Math.floor(height * blockMultiplier * (scale == null ? 1.0 : scale.getValue()));
        if (!(damage > 0) || !Double.isFinite(damage)) return null;
        return networkIncomingDamage(victimId, 10, Math.min(Integer.MAX_VALUE, damage),
                resistance, 0, -1, null, 0);
    }

    /** Shared pre-commit hook for environmental hazards and AI attacks. */
    public static com.mcchajian.rt.bukkit.PlayerProtection networkIncomingDamage(
            int victimId, int type, double amount, int resistance,
            int actorId, int actorSlot, String mobName, double maxHealth) {
        final var victim = com.mcchajian.rt.player.PlayerRegistry.get(victimId);
        if (victim == null || victim.getGameMode() == org.bukkit.GameMode.CREATIVE
                || victim.getGameMode() == org.bukkit.GameMode.SPECTATOR || victim.isInvulnerable()) return null;
        final boolean byMob = actorId > 0;
        final org.bukkit.entity.Entity attacker;
        if (byMob && actorSlot == -3) {
            if (type != 0) return null;
            attacker = com.mcchajian.rt.bukkit.SkeletonArrows.source(victim.getWorld(), actorId);
        } else if (byMob && actorSlot == -2) {
            attacker = com.mcchajian.rt.bukkit.FireballEvents.projectile(victim.getWorld(), actorId);
        } else if (byMob && actorSlot == -1 && (type == 9 || type == 35)) {
            attacker = com.mcchajian.rt.bukkit.DragonEvents.crystal(victim.getWorld(), actorId);
        } else {
            attacker = byMob ? com.mcchajian.rt.entity.CombatMob.view(
                    victim.getWorld(), actorId, actorSlot, mobName, maxHealth) : null;
        }
        if (byMob && attacker == null) return null;
        final var hit = com.mcchajian.rt.player.PlayerDamage.fromHost(victim, type, amount, resistance, attacker);
        if (hit == null) return null;
        var event = hit.event();
        final boolean allowed = !byMob || com.mcchajian.rt.mod.FabricEventHooks.allowDamage();
        if (!allowed) event.setCancelled(true);
        entityDamageDispatched++;
        final var manager = bukkitPluginManager;
        if (manager != null) manager.call(event);
        if (!allowed || !hit.accept()) {
            entityDamageCancelled++;
            return null;
        }
        if (victim.isInvulnerable() || victim.getGameMode() == org.bukkit.GameMode.CREATIVE
                || victim.getGameMode() == org.bukkit.GameMode.SPECTATOR) return null;
        return hit;
    }

    /** Null preserves the host impulse. An empty array cancels velocity only. */
    public static double[] networkCombatKnockback(Object strike, boolean shield, double strength,
                                                 double vx, double vy, double vz,
                                                 double x, double y, double z) {
        return com.mcchajian.rt.bukkit.CombatKnockback.dispatch(strike, shield, strength, vx, vy, vz, x, y, z);
    }

    public static long networkIncomingResolution(com.mcchajian.rt.bukkit.PlayerProtection hit) {
        return hit.resolution();
    }

    public static int networkIncomingApplied(com.mcchajian.rt.bukkit.PlayerProtection hit,
                                              double healthBefore, double healthAfter) {
        boolean syncInventory = hit.applied();
        if (hit.event() instanceof EntityDamageByEntityEvent event) {
            final var victim = (com.mcchajian.rt.bukkit.McPlayer) event.getEntity();
            final var attacker = event.getDamager();
            logDamage(event.getCause(), victim.getEntityId(), victim.getName(), attacker.getEntityId(), attacker.getName(),
                    event.getFinalDamage(), healthBefore, healthAfter, false, healthAfter <= 0, false);
            com.mcchajian.rt.mod.forge.ForgeGameEvents.postLivingDamage(victim, victim.getName(),
                    (float) event.getFinalDamage(), attacker, attacker.getName());
            com.mcchajian.rt.mod.FabricEventHooks.fireAfterDamage();
            if (healthAfter < healthBefore) {
                victim.exhaust(0.1f, org.bukkit.event.entity.EntityExhaustionEvent.ExhaustionReason.DAMAGED);
            }
        }
        return hit.shieldFeedback() | (syncInventory ? 1 : 0);
    }

    public static double networkPlayerEnvironmentalDamage(int entityId, int type, double amount) {
        final var player = com.mcchajian.rt.player.PlayerRegistry.get(entityId);
        return player == null ? 0.0 :
                com.mcchajian.rt.player.PlayerDamage.environment(player, type, amount);
    }

    public static long networkPlayerPickupExperience(int entityId, int orbId, int amount, int count,
                                                      double x, double y, double z, long most, long least) {
        return networkPlayerPickupExperience(entityId, orbId, amount, count, x, y, z, most, least, 0, 0);
    }

    public static long networkPlayerPickupExperience(int entityId, int orbId, int amount, int count,
                                                      double x, double y, double z, long most, long least,
                                                      long triggerMost, long triggerLeast) {
        return networkPlayerPickupExperience(entityId, orbId, amount, count, x, y, z,
                most, least, triggerMost, triggerLeast, 0);
    }

    public static long networkPlayerPickupExperience(int entityId, int orbId, int amount, int count,
                                                      double x, double y, double z, long most, long least,
                                                      long triggerMost, long triggerLeast, int source) {
        return com.mcchajian.rt.player.PlayerExperience.collect(
                com.mcchajian.rt.player.PlayerRegistry.get(entityId), orbId, amount, count,
                x, y, z, most, least, triggerMost, triggerLeast, source);
    }

    /**
     * 逐条 `[damage]` 明细日志（前 {@value #PLACE_EVENT_LOG_FIRST} 条 + 每
     * {@value #PLACE_EVENT_LOG_STRIDE} 条；默认无网络运行零输出 → 43 行基线不变）。
     */
    private static void logDamage(final EntityDamageEvent.DamageCause cause,
                                  final int victimEntityId, final String victimName,
                                  final int attackerEntityId, final String attackerName,
                                  final double damage, final double healthBefore,
                                  final double healthNow, final boolean cancelled,
                                  final boolean killed, final boolean rollbackOk) {
        entityDamageLogs++;
        if (entityDamageLogs > PLACE_EVENT_LOG_FIRST
                && !(PLACE_EVENT_LOG_STRIDE > 0L
                    && entityDamageLogs % PLACE_EVENT_LOG_STRIDE == 0L)) {
            return;
        }
        System.out.printf("[damage] event=EntityDamageEvent victim=%s(entity=%d) "
                        + "attacker=%s(entity=%d) cause=%s amount=%.3f "
                        + "result=%s cancelled=%d health %.3f->%.3f rollback=%s%n",
                victimName, victimEntityId, attackerName, attackerEntityId, cause, damage,
                killed ? "KILL" : "HIT", cancelled ? 1 : 0, healthBefore, healthNow,
                cancelled ? (rollbackOk ? "ok" : "FAILED") : "n/a");
    }

    /**
     * P1-14：把一条 {@code EV_BLOCK_PLACE} 映射为<b>真实</b> Bukkit
     * {@link org.bukkit.event.block.BlockPlaceEvent}（{@link McBlockPlaceEvent}）并同步分发。
     *
     * <p><b>与破块路径（{@link #dispatchBukkit2}）的关键差异</b>：网络放块的事件字段
     * 不能从"当前 store"反推 —— 连接线程早已写入并广播了新 state，Java 侧必须使用事件
     * 记录里携带的<b>真实前值</b>与身份字段：
     * <ul>
     *   <li>{@code replacedState} = 记录 {@code reserved} 低 16 位（放置前 state 快照）；</li>
     *   <li>{@code entityId} = {@code reserved} 位 16..47（放块的玩家网络实体 id）；</li>
     *   <li>{@code itemId} = {@code b} 位 16..31（主手物品网络 registry id）；</li>
     *   <li>{@code face} = {@code b} 位 32..34（放置面），用于反推 {@code getBlockAgainst()}
     *       命中的方块（placed - 面法向）；</li>
     *   <li>{@code itemInHand} 数量为位 35..46 的剩余量加上实际消耗，创造模式不额外加一。</li>
     * </ul>
     *
     * <p>插件禁止放置时按状态做条件回滚。宿主按同一事件的环序号结算物品，
     * 只有成功回滚才能退款。插件主动移除已允许的方块属于另一笔操作。
     *
     * <p>诚实边界：{@code entityId}/{@code itemId} 为 -1（未知）时不伪造 —— Player 取运行时
     * 玩家句柄（v1 单玩家模型），ItemStack 仅在注册表能解析出 Material 时构造，否则为 null。
     */
    /**
     * P1-14：构造一条真实 {@link McBlockPlaceEvent}（网络放块的完整事件字段映射）。
     *
     * <p>独立方法便于微基准单独测"事件构造"成本（{@code [place] construct-bench}）。
     * 字段来源与诚实边界见 {@link #dispatchBukkitPlace} 的 Javadoc：
     * placed/against 由世界坐标与放置面推出；replacedState 用 C++ 记录的真实前值；
     * itemInHand 用"扣 1 后剩余 + 1"还原放置前数量；未知字段传 -1 / null 不伪造。
     */
    private static McBlockPlaceEvent buildBlockPlaceEvent(final int x, final int y,
                                                          final int z, final int newState,
                                                          final int oldState,
                                                          final int entityId, final int itemId,
                                                          final int face, final int remaining) {
        return buildBlockPlaceEvent(x, y, z, newState, oldState, entityId, itemId, face,
                remaining, null, bukkitWorld, false);
    }

    /** Paper's UseOn path exposes the proposed state during the listener, before the final CAS. */
    public static boolean allowItemBlockChange(McWorld world, Block block, int previous, int proposed,
                                                Block clicked, ItemStack item, Player player,
                                                org.bukkit.inventory.EquipmentSlot hand) {
        final var pm = bukkitPluginManager;
        if (pm == null) return true;
        final var preview = new BlockPreview(world, block.getX(), block.getY(), block.getZ(), proposed);
        final var old = new McBlockState(world, block.getX(), block.getY(), block.getZ(), previous);
        final var event = new org.bukkit.event.block.BlockPlaceEvent(preview, old, clicked, item, player, true, hand);
        try {
            pm.call(event);
            return !event.isCancelled() && event.canBuild();
        } finally {
            preview.active = false;
        }
    }

    private static final class BlockPreview extends com.mcchajian.rt.bukkit.McBlock {
        private final int proposedState;
        private boolean active = true;

        BlockPreview(final McWorld world, final int x, final int y, final int z,
                         final int proposedState) {
            super(world, x, y, z);
            this.proposedState = proposedState;
        }

        @Override
        protected int stateId() {
            return active ? proposedState : super.stateId();
        }
    }

    private static McBlockPlaceEvent buildBlockPlaceEvent(final int x, final int y,
            final int z, final int newState, final int oldState, final int entityId,
            final int itemId, final int face, final int remaining, final ItemStack original, final McWorld world, final boolean preview) {
        // 命中方块 = 放置位置 - 面法向（C++ 放块恒为 hit + normal，见 acceptor 说明）。
        int againstX = x;
        int againstY = y;
        int againstZ = z;
        switch (placementFace(face)) {
            case 0:  // DOWN  normal (0,-1,0)
                againstY = y + 1;
                break;
            case 1:  // UP    normal (0,1,0)
                againstY = y - 1;
                break;
            case 2:  // NORTH normal (0,0,-1)
                againstZ = z + 1;
                break;
            case 3:  // SOUTH normal (0,0,1)
                againstZ = z - 1;
                break;
            case 4:  // WEST  normal (-1,0,0)
                againstX = x + 1;
                break;
            case 5:  // EAST  normal (1,0,0)
                againstX = x - 1;
                break;
            default:
                // 未知面：不伪造方向，against 退回 placed 自身（日志字段 face=-1 可辨）。
                break;
        }
        final Block placed = preview
                ? new BlockPreview(world, x, y, z, newState)
                : world.getBlockAt(x, y, z);
        final Block against = world.getBlockAt(againstX, againstY, againstZ);
        // L-P2-04：事件身份按记录里的真实 entity_id 解析到该玩家自己的 McPlayer；
        // 未知 entityId（-1 / 该玩家已断线）才回退到合成句柄（诚实回退，不伪造身份）。
        final com.mcchajian.rt.bukkit.McPlayer eventPlayer =
                com.mcchajian.rt.player.PlayerRegistry.get(entityId);
        final Player player = (eventPlayer != null) ? eventPlayer : BukkitBridge.player();
        final ItemStack itemInHand;
        if (original != null) {
            itemInHand = original.clone();
        } else {
            final Material held = com.mcchajian.rt.inventory.InventoryBridge.placementMaterial(itemId);
            final Material material = held != null ? held : BukkitBridge.materialOfState(newState);
            boolean consumed = eventPlayer == null || eventPlayer.getGameMode() != org.bukkit.GameMode.CREATIVE;
            final int amount = Math.max(1, Math.min(64, remaining + (consumed ? 1 : 0)));
            itemInHand = material == null || material == Material.AIR ? null : new ItemStack(material, amount);
        }
        final BlockState replacedSnapshot;
        if (world != null && oldState >= 0) {
            replacedSnapshot = new McBlockState(world, x, y, z, oldState);
        } else {
            replacedSnapshot = null;  // 无世界句柄/前值：不伪造快照
        }
        return new McBlockPlaceEvent(placed, against, player, itemInHand, replacedSnapshot,
                entityId, itemId, face >= 8 ? face & 7 : face, newState, oldState, placementHand(face));
    }

    private static int dispatchBukkitPlace(final McWorld world, final int x, final int y, final int z,
                                            final int newState, final int oldState,
                                            final int entityId, final int itemId,
                                            final int face, final int remaining, final ItemStack original) {
        final SimplePluginManager pm = bukkitPluginManager;
        if (pm == null) {
            return BLOCK_ACCEPTED;
        }
        final long t0 = System.nanoTime();
        final McBlockPlaceEvent event = buildBlockPlaceEvent(x, y, z, newState, oldState,
                entityId, itemId, face, remaining, original, world, false);
        // 一处派发 → 两个订阅者：同一次真实放置先 post 到 Forge 游戏总线
        // （BlockEvent.EntityPlaceEvent 可取消；无订阅者时零事件对象构造）。
        final Player forgePlacePlayer = event.getPlayer();
        final boolean forgeCancelled = com.mcchajian.rt.mod.forge.ForgeGameEvents.postBlockPlace(
                world, x, y, z, newState, oldState, forgePlacePlayer,
                (forgePlacePlayer != null) ? forgePlacePlayer.getName() : null);
        bukkitDispatched++;
        pm.call(event);
        final long dispatchNs = System.nanoTime() - t0;
        if (placeBenchActive) {
            return BLOCK_ACCEPTED;  // 微基准：只测"事件构造 + pm.call"，不做日志/计数/取消回滚
        }
        placeDispatchSamples++;
        if (placeDispatchSamples <= PLACE_COLD_SAMPLES) {
            placeColdNs += dispatchNs;  // 前 N 个：含类加载/JIT 冷启动
            placeColdCount++;
        } else {
            placeWarmNs += dispatchNs;
            placeWarmCount++;
            if (dispatchNs > placeDispatchMaxNs) {
                placeDispatchMaxNs = dispatchNs;
            }
        }
        final Player eventPlayer = event.getPlayer();
        final String who = (eventPlayer == null) ? "null" : eventPlayer.getName();
        final Block eventAgainst = event.getBlockAgainst();
        final ItemStack eventItem = event.getItemInHand();
        placeEventLogs++;
        // 限流：前 8 条 + 每 100 条一条（真实服务器大量放块时不能让逐事件 printf 成为热路径）。
        if (placeEventLogs <= PLACE_EVENT_LOG_FIRST
                || (PLACE_EVENT_LOG_STRIDE > 0L && placeEventLogs % PLACE_EVENT_LOG_STRIDE == 0L)) {
            System.out.printf("[place] event=BlockPlaceEvent pos=(%d,%d,%d) "
                    + "placedState=%d replacedState=%d entityId=%d itemId=%d face=%d "
                    + "blockAgainst=(%d,%d,%d) itemInHand=%s player=%s cancelled=%d ns=%d%n",
                    x, y, z, newState, oldState, entityId, itemId, face,
                    (eventAgainst == null) ? 0 : eventAgainst.getX(),
                    (eventAgainst == null) ? 0 : eventAgainst.getY(),
                    (eventAgainst == null) ? 0 : eventAgainst.getZ(),
                    (eventItem == null) ? "null" : eventItem.getType() + "x"
                            + eventItem.getAmount(),
                    who, event.isCancelled() ? 1 : 0, dispatchNs);
        }
        if (event.isCancelled() || !event.canBuild() || forgeCancelled) {
            placeCancelled++;
            if (event.isCancelled()) {
                bukkitCancelled++;
            }
            final long r0 = System.nanoTime();
            final int result = rollbackBlockState(world, x, y, z, newState, oldState);
            final long rollbackNs = System.nanoTime() - r0;
            placeRollbackSamples++;
            if (placeRollbackFirstNs < 0L) {
                placeRollbackFirstNs = rollbackNs;  // 首次含 JIT 冷启动
            } else {
                placeRollbackNs += rollbackNs;
                placeRollbackCount++;
                if (rollbackNs > placeRollbackMaxNs) {
                    placeRollbackMaxNs = rollbackNs;
                }
            }
            // P-perf4-H7：取消分支与上面的逐事件明细用同一套限流（前 8 + 每 100），
            // 否则区域保护类插件批量取消时每事件一次 printf（stdout 锁+格式化 ≈1-3 µs），
            // 比整个 C++ store 段（≈4 µs）同量级。
            if (placeEventLogs <= PLACE_EVENT_LOG_FIRST
                    || (PLACE_EVENT_LOG_STRIDE > 0L
                        && placeEventLogs % PLACE_EVENT_LOG_STRIDE == 0L)) {
                System.out.printf("[place] BlockPlaceEvent CANCELLED by plugin pos=(%d,%d,%d) "
                        + "-> A-7 rollback to replacedState=%d ns=%d "
                        + "(host will settle this receipt)%n",
                        x, y, z, oldState, rollbackNs);
            }
            return result;
        }
        return BLOCK_ACCEPTED;
    }

    // 0 denies, 1 removes with Bukkit drop suppression, 2 removes and drops contents.
    private static int decideManagedBreak(final int x, final int y, final int z,
                                          final int oldState, final int entityId,
                                          final boolean creative) {
        pendingMiningBreak = null;
        final Player player = breakEventPlayer(entityId);
        final org.bukkit.GameMode expected = creative ? org.bukkit.GameMode.CREATIVE
                                                       : org.bukkit.GameMode.SURVIVAL;
        if (player == null || player.getGameMode() != expected) return 0;
        if (!(player.getWorld() instanceof McWorld world)) return 0;
        final MiningBreak mining = creative ? null : MiningBreak.claim(entityId,
                world.dimensionId(), x, y, z, oldState, true);
        if (dispatchInteractBreak(world, x, y, z, entityId, oldState)) {
            interactCancelledBreaks++;
            return 0;
        }
        final boolean forgeCancelled = com.mcchajian.rt.mod.forge.ForgeGameEvents.postBlockBreak(
                world, x, y, z, oldState, player, player.getName());
        final boolean fabricAllowed = com.mcchajian.rt.mod.FabricEventHooks.allowBlockBreak(
                com.mcchajian.rt.mixin.RealShadowRuntime.eventWorldLevel(world),
                com.mcchajian.rt.mixin.RealShadowRuntime.eventPlayer(player),
                com.mcchajian.rt.mixin.RealShadowRuntime.eventBlockPos(x, y, z),
                com.mcchajian.rt.mixin.RealShadowRuntime.eventBlockState(oldState), null);
        final SimplePluginManager pm = bukkitPluginManager;
        final BlockBreakEvent event = new BlockBreakEvent(world.getBlockAt(x, y, z), player);
        if (mining != null) event.setExpToDrop(mining.experience());
        if (pm != null) {
            bukkitDispatched++;
            pm.call(event);
        }
        if (event.isCancelled()) bukkitCancelled++;
        if (event.isCancelled() || forgeCancelled || !fabricAllowed || player.getGameMode() != expected) {
            return 0;
        }
        pendingMiningBreak = mining;
        pendingBreakExperience = event.getExpToDrop();
        if (!event.isDropItems()) return 1;
        final Material previous = BlockRegistry.materialOfState(oldState);
        final ItemStack held = mining != null ? mining.original() : player.getInventory().getItemInMainHand();
        if (previous == Material.TALL_GRASS || previous == Material.LARGE_FERN) {
            if (creative) return 1;
            // Both loot tables require an intact matching partner. Native checks it
            // while reserving the drop, then commits both halves under one lock.
            boolean shears = held != null && held.getType() == Material.SHEARS;
            if (!shears && java.util.concurrent.ThreadLocalRandom.current().nextInt(8) != 0) return 1;
            var drop = !shears ? Material.WHEAT_SEEDS :
                    previous == Material.TALL_GRASS ? Material.SHORT_GRASS : Material.FERN;
            int id = com.mcchajian.rt.inventory.ItemRegistryIds.idOf(drop);
            return id > 0 && id < (1 << 23) ? (id << 8) | (shears ? 2 : 1) : 0;
        }
        if (previous.name().endsWith("_DOOR") && !com.mcchajian.rt.inventory.BlockHarvest.isCorrectTool(
                previous, com.mcchajian.rt.inventory.BlockHarvest.heldOf(held))) {
            return 1;
        }
        return 2;
    }

    // The host serializes managed decisions and notifies only a successful commit.
    // A rejected native compare-and-set never charges the hand and the next
    // decision discards its pending snapshot.
    private static MiningBreak pendingMiningBreak;
    private static int pendingBreakExperience;

    private static void afterManagedBreak() {
        MiningBreak mining = pendingMiningBreak;
        pendingMiningBreak = null;
        if (mining != null) mining.commit(pendingBreakExperience);
        com.mcchajian.rt.mod.FabricEventHooks.fireBlockBreakAfter(null, null, null, null, null);
    }

    // 第 147 轮（round 109）：managed placement 就绪判定——玩家已注册且背包桥已为该实体
    // 建立（InventoryBridge.inventoryOf != null）。native tick 排到托管放置时若尚未就绪
    // 会延迟重试（不派发事件、不静默回滚），避免进服边界/重负载下的竞态丢失。
    private static boolean managedPlacementReady(final int entityId) {
        return com.mcchajian.rt.player.PlayerRegistry.get(entityId) != null
                && com.mcchajian.rt.inventory.InventoryBridge.inventoryOf(entityId) != null;
    }

    // Called on the host tick thread while the proposed block is still uncommitted.
    // Paired block actions place the clicked position first in the snapshot list. Take
    // both values before any listener can mutate a neighbor, in the actor's dimension.
    private static BlockState pairedSnapshot(final McWorld world, final int x, final int y,
                                             final int z, final int newState) {
        final Material material = BlockRegistry.materialOfState(newState);
        if (material.name().endsWith("_BED")) {
            var proposed = new McBlockState(world, x, y, z, newState).getBlockData();
            if (proposed instanceof org.bukkit.block.data.Directional direction) {
                return world.getBlockAt(x, y, z).getRelative(direction.getFacing()).getState();
            }
        }
        if (material.name().endsWith("_DOOR") || switch (material) {
            case PITCHER_PLANT, SUNFLOWER, LILAC, ROSE_BUSH, PEONY, TALL_GRASS, LARGE_FERN -> true;
            default -> false;
        }) return world.getBlockAt(x, y + 1, z).getState();
        return null;
    }

    private static boolean allowManagedPlacement(final int x, final int y, final int z,
            final int oldState, final int newState, final int entityId,
            final int itemId, final int face, final int amount) {
        final Player player = com.mcchajian.rt.player.PlayerRegistry.get(entityId);
        if (player == null || player.getGameMode() == org.bukkit.GameMode.SPECTATOR) {
            System.out.printf("[managed] allow rejected: player=%s mode=%s entity=%d%n",
                    player == null ? "null" : "present",
                    player == null ? "-" : String.valueOf(player.getGameMode()), entityId);
            return false;
        }
        if (!(player.getWorld() instanceof McWorld world)) return false;
        final var inventory = com.mcchajian.rt.inventory.InventoryBridge.inventoryOf(entityId);
        final var hand = inventory == null ? null : inventory.handSlot(placementHand(face));
        if (hand == null || hand.before() == null || hand.before().getAmount() != amount
                || com.mcchajian.rt.inventory.ItemRegistryIds.idOf(hand.before().getType()) != itemId) {
            return false;
        }
        final BlockState other = pairedSnapshot(world, x, y, z, newState);
        if (dispatchInteractPlace(world, entityId, x, y, z, itemId, face, hand.before())) {
            interactCancelledPlaces++;
            System.out.printf("[managed] allow rejected: interact-event-cancelled entity=%d "
                    + "pos=(%d,%d,%d) newState=%d item=%d%n", entityId, x, y, z, newState, itemId);
            return false;
        }
        if (!inventory.currentHandSlot(hand)
                || !com.mcchajian.rt.bukkit.BlockPlacementSupport.mayPlace(newState, world, x, y, z)) return false;
        final SimplePluginManager pm = bukkitPluginManager;
        if (pm == null) return true;
        final McBlockPlaceEvent single = buildBlockPlaceEvent(x, y, z, newState, oldState,
                entityId, itemId, face, amount - 1, hand.before(), world, true);
        final BlockPreview preview = (BlockPreview) single.getBlockPlaced();
        final org.bukkit.event.block.BlockPlaceEvent event = other == null ? single
                : new org.bukkit.event.block.BlockMultiPlaceEvent(preview,
                    java.util.List.of(single.getBlockReplacedState(), other), single.getBlockAgainst(),
                    single.getItemInHand(), player, true, single.getHand());
        try {
            final boolean forgeCancelled = com.mcchajian.rt.mod.forge.ForgeGameEvents.postBlockPlace(
                    world, x, y, z, newState, oldState, player, player.getName());
            eventPlaces++;
            bukkitDispatched++;
            pm.call(event);
            if (event.isCancelled() || !event.canBuild() || forgeCancelled) {
                placeCancelled++;
                if (event.isCancelled()) bukkitCancelled++;
                System.out.printf("[managed] allow rejected: bukkit/forge cancelled "
                        + "(cancelled=%s canBuild=%s forge=%s) entity=%d pos=(%d,%d,%d)%n",
                        event.isCancelled(), event.canBuild(), forgeCancelled, entityId, x, y, z);
                return false;
            }
            return inventory.currentHandSlot(hand);
        } finally {
            preview.active = false;
        }
    }

    /** 打印 Bukkit 桥汇总行（格式冻结，见 bukkit-event-subset-v1 §4）。 */
    private static void printBukkit() {
        if (bukkitPrinted) {
            return;
        }
        bukkitPrinted = true;
        final SimplePluginManager pm = bukkitPluginManager;
        final int listeners = (pm != null) ? pm.listeners() : 0;
        // P6b：派发/取消/异常统一取插件管理器计数（含 join + 4×break + place）。
        final int dispatched = (pm != null) ? pm.dispatched() : 0;
        final int cancelled = (pm != null) ? pm.cancelled() : 0;
        final int exceptions = (pm != null) ? pm.exceptions() : 0;
        System.out.printf(
                "[bukkit] listeners=%d dispatched=%d cancelled=%d exceptions=%d%n",
                listeners, dispatched, cancelled, exceptions);
        // P7b：追加结构化计数行（旧 [bukkit] 行保持逐字不变，供未升级门禁兼容）。
        // 手写拼串、不引依赖，字段顺序固定：listeners, dispatched, cancelled, exceptions。
        // 新门禁解析本行四字段，期望值由实际出现的事件行推导，不再硬编码基线。
        System.out.printf(
                "[bukkit.json] {\"listeners\":%d,\"dispatched\":%d,\"cancelled\":%d,\"exceptions\":%d}%n",
                listeners, dispatched, cancelled, exceptions);
    }

    private static void printSummary() {
        if (summaryPrinted) {
            return;
        }
        summaryPrinted = true;
        final long n = tickCount;
        final long nativeTicks = (lastNativeTicks >= 0L) ? lastNativeTicks : Math.max(0L, n - 1L);
        final long unsafeTicks = (lastUnsafeTicks >= 0L) ? lastUnsafeTicks : Math.max(0L, n - 1L);
        System.out.printf(
                "[java] pluginTicks=%d nativeReadTicks=%d unsafeTicks=%d commands=%d%n",
                n, nativeTicks, unsafeTicks, commandsSubmitted);
    }

    private static int readIntProperty(String key, int defaultValue) {
        final String v = System.getProperty(key);
        if (v == null || v.trim().isEmpty()) {
            return defaultValue;
        }
        try {
            return Integer.parseInt(v.trim());
        } catch (NumberFormatException e) {
            return defaultValue;
        }
    }

    /**
     * tick0 合成 join 基线是否启用（{@code -Dmcchajian.synthetic-join=0} 关闭）。
     *
     * <p>默认启用是为了保持既有 43 行门禁基线逐字不变；它<b>只</b>在完全无真实连接时
     * 生效（见 {@code onTick} 的调用条件），因此不会与真实进服事件混淆。</p>
     */
    private static boolean syntheticJoinBaselineEnabled() {
        return !diagnosticsDisabled() && !"0".equals(System.getProperty("mcchajian.synthetic-join"));
    }

    /** 包内可见：供 {@link NativeBridge} 的 Unsafe 快路径取桥基址。 */
    static long baseAddress() {
        return base;
    }

    /**
     * 本进程事件总线（P5a）。插件可在构造器里注册监听器；宿主每个 tick 在
     * {@link #onTick(long)} 内同步派发 {@link TickEvent}/{@link BlockEvent}。
     *
     * <p>返回当前实例（{@link #start(long)} 会重建）；未启动时返回占位实例，永不为 {@code null}。
     */
    public static EventBus eventBus() {
        return eventBus;
    }

    // ==================================================================
    //  客户端状态包数据源（P0：PLAY 首屏 set_health / set_experience）
    //
    //  native 连接线程在 PLAY 首屏按 entityId 调本方法取**真实玩家状态**，
    //  由 native 编码 0x66 set_health / 0x65 set_experience（Java 只提供语义值，
    //  帧格式仍是 native 的单一真源）。数据源 = PlayerRegistry 里该连接的
    //  真实 McPlayer（与 Bukkit API getHealth()/getFoodLevel()/getSaturation()/
    //  getExp()/getLevel()/getTotalExperience() 同一份字段，不是编造）。
    // ==================================================================

    /** 网络状态串的字段分隔符（native 按 '|' 切 6 段）。 */
    public static final char NETWORK_PLAYER_STATS_SEPARATOR = '|';

    /**
     * JNI 入口：一个在线玩家的初始客户端状态。
     *
     * @param entityId 连接对应的玩家实体 id（C++ PLAY 会话的 entity_id）
     * @return {@code "health|food|saturation|expProgress|level|totalExperience"}
     *         （health/saturation 是十进制浮点，food/level/total 是整数）；
     *         该 id 尚未注册（JVM/PlayerRegistry 未就绪）或状态非有限值 → {@code null}
     *         （native 侧不伪造血量/经验，明确记日志并在后续 tick 重试一次）
     */
    public static String networkPlayerStats(final int entityId) {
        return networkPlayerStats(entityId, false);
    }

    public static String networkPlayerSaveStats(final int entityId) {
        return networkPlayerStats(entityId, true);
    }

    private static String networkPlayerStats(final int entityId, final boolean saving) {
        try {
            final com.mcchajian.rt.bukkit.McPlayer player =
                    com.mcchajian.rt.player.PlayerRegistry.get(entityId);
            if (player == null) {
                return null;
            }
            final double health = player.getHealth();
            final int food = player.getFoodLevel();
            final float saturation = player.getSaturation();
            final float progress = player.getExp();
            final int level = player.getLevel();
            final int total = player.getTotalExperience();
            if (!Double.isFinite(health) || !Float.isFinite(saturation)
                    || !Float.isFinite(progress)) {
                return null;
            }
            final StringBuilder out = new StringBuilder(48);
            out.append(health).append(NETWORK_PLAYER_STATS_SEPARATOR)
                    .append(food).append(NETWORK_PLAYER_STATS_SEPARATOR)
                    .append(saturation).append(NETWORK_PLAYER_STATS_SEPARATOR)
                    .append(progress).append(NETWORK_PLAYER_STATS_SEPARATOR)
                    .append(level).append(NETWORK_PLAYER_STATS_SEPARATOR)
                    .append(total);
            if (saving) {
                out.append(NETWORK_PLAYER_STATS_SEPARATOR).append(player.getExhaustion())
                        .append(NETWORK_PLAYER_STATS_SEPARATOR).append(player.foodTickTimer());
            }
            return out.toString();
        } catch (final Throwable failure) {
            // 进服路径不能因 Java 异常中断；返回 null 让 native 明确记录"未取到"。
            System.err.println("[play] networkPlayerStats(" + entityId + ") failed: " + failure);
            return null;
        }
    }

    // ------------------------------------------------------------------
    //  fix-ignored-recv：serverbound client_command(0x0B) / use_item(0x40)
    //  的 Java 侧真实状态变更入口（native 通过 JNI 调用，返回结构化字符串）。
    // ------------------------------------------------------------------

    /** {@link #networkPlayerRespawn} 的返回前缀：重置成功，后接 networkPlayerStats 串。 */
    private static final String NETWORK_RESPAWN_OK = "RESPAWN_OK:";

    private static final java.util.concurrent.ConcurrentLinkedQueue<java.util.concurrent.FutureTask<String>>
            PLAYER_ACTIONS = new java.util.concurrent.ConcurrentLinkedQueue<>();

    public static int networkPlayerUseCauldron(int entityId, int dimension, int x, int y, int z,
                                               int hand, int state, int face, float cx, float cy, float cz) {
        return networkPlayerUseBlockItem(entityId, dimension, x, y, z, hand, state, face, cx, cy, cz);
    }

    /** Return 0 for an unrelated hand item, 1 for a veto and 2 after a completed transaction. */
    public static int networkPlayerUseBlockItem(int entityId, int dimension, int x, int y, int z,
                                               int hand, int state, int face, float cx, float cy, float cz) {
        var player = com.mcchajian.rt.player.PlayerRegistry.get(entityId);
        if (player == null || hand < 0 || hand > 1 || face < 0 || face > 5) return 1;
        var task = new java.util.concurrent.FutureTask<>(() -> {
            if (com.mcchajian.rt.player.PlayerRegistry.get(entityId) != player) return "1";
            return Integer.toString(com.mcchajian.rt.bukkit.PlayerBlockItems.use(
                    player, dimension, x, y, z, hand, state, blockFaceOf(face), cx, cy, cz));
        });
        String result = runPlayerAction(task, entityId, "BLOCK_ITEM");
        return "2".equals(result) ? 2 : "0".equals(result) ? 0 : 1;
    }

    public static int networkPlayerUseRespawnBlock(int entityId, int dimension, int x, int y, int z,
                                                   int hand, int expectedState, boolean sneaking) {
        final var player = com.mcchajian.rt.player.PlayerRegistry.get(entityId);
        if (player == null) return 1;
        final var task = new java.util.concurrent.FutureTask<>(() -> {
            if (com.mcchajian.rt.player.PlayerRegistry.get(entityId) != player) return "1";
            return Integer.toString(com.mcchajian.rt.bukkit.PlayerRespawnPoints.use(
                    player, dimension, x, y, z, hand, expectedState, sneaking));
        });
        final String result = runPlayerAction(task, entityId, "RESPAWN_BLOCK");
        return "2".equals(result) ? 2 : "0".equals(result) ? 0 : 1;
    }

    /** The socket reader waits without holding a player lock. Plugins run on the host tick. */
    public static String networkPlayerRespawn(final int entityId, final double x,
            final double y, final double z, final float yaw, final float pitch) {
        final var player = com.mcchajian.rt.player.PlayerRegistry.get(entityId);
        if (player == null) return null;
        final var task = new java.util.concurrent.FutureTask<>(() -> {
            if (com.mcchajian.rt.player.PlayerRegistry.get(entityId) != player) return null;
            final var worldSpawn = new org.bukkit.Location(bukkitWorld, x, y, z, yaw, pitch);
            final var selected = com.mcchajian.rt.bukkit.PlayerRespawnPoints.select(player, worldSpawn);
            final boolean valid = validRespawn(selected.location());
            final var initial = valid ? selected.location() : worldSpawn;
            final var event = new org.bukkit.event.player.PlayerRespawnEvent(
                    player, initial.clone(), valid && selected.bed(), valid && selected.anchor() != null,
                    !valid || selected.missing(),
                    org.bukkit.event.player.PlayerRespawnEvent.RespawnReason.DEATH);
            if (bukkitPluginManager != null) {
                bukkitDispatched++;
                bukkitPluginManager.call(event);
            }
            com.mcchajian.rt.mod.forge.ForgeGameEvents.postPlayerRespawn(player, player.getName(), false);
            final var candidate = event.getRespawnLocation();
            final var proposed = validRespawn(candidate) ? candidate : initial;
            if (proposed != candidate) {
                System.err.printf("[respawn] invalid plugin location for %s, using original target%n",
                        player.getName());
            }
            // A listener or another user may have removed the last charge.
            // Never publish an anchor destination if the strict CAS failed.
            final boolean committed = !valid || selected.commit(proposed);
            final var target = committed ? proposed : worldSpawn;
            final int dimension = target.getWorld() instanceof com.mcchajian.rt.bukkit.McWorld world
                    ? world.dimensionId() : 0;
            player.clearActiveItem();
            player.clearActivePotionEffects();
            player.setAbsorptionAmount(0);
            player.setHealth(player.getMaxHealth());
            player.resetFood();
            player.applyNetworkPosition(target.getX(), target.getY(), target.getZ(),
                    target.getYaw(), target.getPitch());
            player.setKiller(null);
            player.setLastDamageCause(null);
            final String stats = networkPlayerStats(entityId);
            return stats == null ? null : NETWORK_RESPAWN_OK + stats + ";" +
                    target.getX() + "|" + target.getY() + "|" + target.getZ() + "|" +
                    target.getYaw() + "|" + target.getPitch() + (dimension == 0 ? "" : "|" + dimension);
        });
        return runPlayerAction(task, entityId, "RESPAWN");
    }

    /** Enqueue only a callback, never a borrowed connection-thread transaction. */
    public static String runMenuAction(int entityId, java.util.concurrent.Callable<String> callback) {
        return runPlayerAction(new java.util.concurrent.FutureTask<>(callback), entityId, "MENU");
    }

    private static String runPlayerAction(java.util.concurrent.FutureTask<String> task,
                                          int entityId, String action) {
        if (bukkitServer == null || bukkitServer.isPrimaryThread()) task.run();
        else PLAYER_ACTIONS.add(task);
        try {
            return task.get(5, java.util.concurrent.TimeUnit.SECONDS);
        } catch (java.util.concurrent.TimeoutException timedOut) {
            if (PLAYER_ACTIONS.remove(task)) return action + "_RETRY";
            // Once a listener has started, never execute the same transaction twice.
            try {
                return task.get(5, java.util.concurrent.TimeUnit.SECONDS);
            } catch (Exception failure) {
                System.err.println("[" + action + "] listener did not finish: " + failure);
                return action + "_ABORT";
            }
        } catch (InterruptedException interrupted) {
            PLAYER_ACTIONS.remove(task);
            Thread.currentThread().interrupt();
            return action + "_ABORT";
        } catch (java.util.concurrent.ExecutionException failure) {
            System.err.println("[" + action + "] callback failed for " + entityId + ": " + failure.getCause());
            return null;
        }
    }

    private static boolean validRespawn(org.bukkit.Location location) {
        return location != null && location.getWorld() instanceof com.mcchajian.rt.bukkit.McWorld world
                && world == com.mcchajian.rt.bukkit.BukkitBridge.world(world.dimensionId())
                && Math.abs(location.getX()) <= 30000000 && Math.abs(location.getZ()) <= 30000000
                && location.getY() >= -100 && location.getY() <= 400
                && Float.isFinite(location.getYaw()) && Float.isFinite(location.getPitch());
    }

    /**
     * -1 reads the immutable snapshot for a respawn or world switch. 0/1 are
     * flight requests, 2..5 the four modes of the permission-gated switcher.
     * Return a mode byte followed by the 9-byte player abilities payload.
     */
    public static byte[] networkPlayerAbilities(int entityId, int action) {
        if (action < -1 || action > 5) return null;
        final var player = com.mcchajian.rt.player.PlayerRegistry.get(entityId);
        if (player == null) return null;
        if (action >= 0) {
            final long expires = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(5);
            runPlayerAction(new java.util.concurrent.FutureTask<>(() -> {
                player.requestAbilities(action, expires);
                return "ABILITIES";
            }), entityId, "ABILITIES");
            if (com.mcchajian.rt.player.PlayerRegistry.get(entityId) != player) return null;
        }
        return player.abilitySnapshot();
    }

    /** 0..127 carry the input bitset, 128/129 stop/start sprinting, 130 glide, 131 wake up. */
    public static void networkPlayerInput(int entityId, int action) {
        if (action < 0 || action > 131) return;
        final var player = com.mcchajian.rt.player.PlayerRegistry.get(entityId);
        if (player == null) return;
        if (!player.needsInputEvent(action)) {
            player.applyInput(action, false, 0);
            return;
        }
        final long expires = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(5);
        runPlayerAction(new java.util.concurrent.FutureTask<>(() -> {
            player.applyInput(action, true, expires);
            return "INPUT";
        }), entityId, "INPUT");
    }

    /** 0..8 select hotbar, 9 swap, 10/11 drop, 12/13 main/offhand swing. */
    public static String networkPlayerHandAction(int entityId, int action) {
        if (action < 0 || action > 13) return "INVALID";
        var player = com.mcchajian.rt.player.PlayerRegistry.get(entityId);
        if (player == null) return "NO_PLAYER";
        long expires = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(5);
        if (action >= 12) {
            // An ordinary swing does not need to wait for the next server tick
            // when neither Bukkit nor Paper registered an animation listener.
            if (org.bukkit.event.player.PlayerAnimationEvent.getHandlerList()
                    .getRegisteredListeners().length == 0) return "SWING";
            return runPlayerAction(new java.util.concurrent.FutureTask<>(() -> {
                if (com.mcchajian.rt.player.PlayerRegistry.get(entityId) != player ||
                        System.nanoTime() - expires >= 0) return "SWING_ABORT";
                final var manager = com.mcchajian.rt.bukkit.BukkitBridge.pluginManager();
                if (manager == null) return "SWING";
                final var world = player.getWorld();
                final var hand = action == 12 ? org.bukkit.inventory.EquipmentSlot.HAND
                        : org.bukkit.inventory.EquipmentSlot.OFF_HAND;
                final var event = new io.papermc.paper.event.player.PlayerArmSwingEvent(player, hand);
                manager.call(event);
                if (event.isCancelled()) return "CANCELLED";
                return System.nanoTime() - expires < 0 && player.getWorld() == world &&
                        com.mcchajian.rt.player.PlayerRegistry.get(entityId) == player ? "SWING" : "SWING_ABORT";
            }), entityId, "SWING");
        }
        return runPlayerAction(new java.util.concurrent.FutureTask<>(() ->
                player.applyHandAction(action, expires)), entityId, "HAND_ACTION");
    }

    /** Return the committed local slot, or -1 when the sender needs an authoritative correction. */
    public static int networkEditBook(int entityId, byte[] payload) {
        return com.mcchajian.rt.bukkit.McPlayer.networkEditBook(entityId, payload);
    }

    /** Begin use on the primary thread. Timed items finish in networkPlayerSurvivalTick. */
    public static String networkPlayerUseItem(final int entityId) {
        return networkPlayerUseItem(entityId, 0);
    }

    /** 0 = main hand, 1 = offhand, -1 = release the active item. */
    public static String networkPlayerUseItem(final int entityId, final int hand) {
        return networkPlayerUseItem(entityId, hand, Float.NaN, Float.NaN);
    }

    /** 0x40 carries its own aim, which can precede the next rotation update. */
    public static String networkPlayerUseItem(int entityId, int hand, float yaw, float pitch) {
        if (hand < -1 || hand > 1) return "INVALID_HAND";
        final var player = com.mcchajian.rt.player.PlayerRegistry.get(entityId);
        if (player == null) return "NO_PLAYER";
        return runPlayerAction(new java.util.concurrent.FutureTask<>(() ->
                useItemOnTick(entityId, player, hand, yaw, pitch)), entityId, "USE_ITEM");
    }

    private static String useItemOnTick(int entityId, com.mcchajian.rt.bukkit.McPlayer player,
                                        int hand, float yaw, float pitch) {
        try {
            if (com.mcchajian.rt.player.PlayerRegistry.get(entityId) != player) return "NO_PLAYER";
            if (hand == -1) {
                player.releaseUsingItem();
                return "RELEASED";
            }
            return player.beginUsingHand(hand == 1, yaw, pitch);
        } catch (final Throwable failure) {
            System.err.println("[play] networkPlayerUseItem(" + entityId + ") failed: "
                    + failure);
            return null;
        }
    }

}
