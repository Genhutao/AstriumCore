package com.mcchajian.rt.mod.forge;

/**
 * <b>Forge 游戏事件派发门面</b>：宿主真实事件源 → {@link ForgeGameBusDispatch}
 * → {@code MinecraftForge.EVENT_BUS}（一处派发 → Bukkit + Forge 两个订阅者）。
 *
 * <h2>为什么拆成两层（懒加载隔离）</h2>
 * <p>本类只引用 rt 类型（{@code Object}/{@code String}/primitive）与原子计数，
 * <b>没有任何 {@code net.minecraftforge.*} 的字段/方法签名/静态引用</b>。默认启动
 * （无 {@code --mods}）时宿主派发点会调用本类的零订阅者快路径，但不会因此触发
 * 任何 Forge 兼容类的类加载 —— 这一点是 gen-nms "默认启动 0 影子/兼容类加载"
 * 断言的硬要求（此前把派发实现放在同一个类里，导致默认启动 class+load 出现 17 个
 * {@code net.minecraftforge.*} 类，JVM 在链接期对方法体里的 Forge 类型做了校验/解析）。</p>
 *
 * <p>真正的派发实现 {@link ForgeGameBusDispatch} 只在 {@link #activate()}（
 * {@code ForgeRuntime.begin} 确实装载了 Forge/NeoForge 模组）之后、第一次调用域方法时
 * 才被类加载。默认路径下它的类加载次数为 0。</p>
 *
 * <h2>性能契约</h2>
 * <ul>
 *   <li>每个域入口先读 1 次 {@code volatile active}；未激活直接返回，零事件对象构造。</li>
 *   <li>已激活时再读 1 次"总线是否有该类型订阅者"；无订阅者同样不构造事件。</li>
 *   <li>每 tick 的 {@code ServerTickEvent} 走类型级检查（{@code hasListenersFor}），
 *       无 TickEvent 订阅者时每 tick 零分配 —— <b>没有无条件 post</b>。</li>
 * </ul>
 *
 * <p><b>线程</b>：与 Bukkit 派发点同一线程（tick 线程），单生产者写世界契约不变。</p>
 */
public final class ForgeGameEvents {

    private static volatile boolean active;

    /** 是否曾经激活过（用于 shutdown 后仍能打印真实派发计数，且不破坏默认启动的懒加载）。 */
    private static volatile boolean everActive;

    /**
     * 未激活时被派发点调用/跳过的次数（纯诊断计数；写者只有 tick/连接线程的事件点，
     * 读只在收尾 describe，非原子也不影响语义）。用于量化"没有无条件 post"。
     */
    private static long inactiveAttempts;

    /** 命令选择集名（宿主用来避免直接引用 {@code net.minecraftforge.event.RegisterCommandsEvent}）。 */
    public static final String COMMAND_SELECTION_DEDICATED = "DEDICATED";

    private ForgeGameEvents() {
    }

    /** Forge 运行时是否已激活（真有 Forge/NeoForge 模组上下文）；默认 false。 */
    public static boolean isActive() {
        return active;
    }

    /** 由 {@code ForgeRuntime.begin} 在装载第一个 Forge/NeoForge 模组时调用。 */
    public static void activate() {
        active = true;
        everActive = true;
    }

    /** 由 {@code ForgeRuntime.shutdown} 在全部模组上下文卸载后调用。 */
    public static void deactivate() {
        active = false;
    }

    /** 游戏总线是否有任何 Forge 订阅者（零订阅者快路径；未激活时 1 次 volatile 读）。 */
    public static boolean hasGameSubscribers() {
        return active && ForgeGameBusDispatch.hasGameSubscribers();
    }

    /** 域 1：玩家加入（真实 Forge {@code PlayerLoggedInEvent}）。 */
    public static void postPlayerLoggedIn(final Object player, final String username) {
        if (!active) {
            inactiveAttempts++;
            return;
        }
        ForgeGameBusDispatch.postPlayerLoggedIn(player, username);
    }

    /** 域 2：玩家离开（真实 Forge {@code PlayerLoggedOutEvent}）。 */
    public static void postPlayerLoggedOut(final Object player, final String username) {
        if (!active) {
            inactiveAttempts++;
            return;
        }
        ForgeGameBusDispatch.postPlayerLoggedOut(player, username);
    }

    /** 域 9：玩家重生（真实 Forge {@code PlayerRespawnEvent}）。 */
    public static void postPlayerRespawn(final Object player, final String username,
                                         final boolean enderPearl) {
        if (!active) {
            inactiveAttempts++;
            return;
        }
        ForgeGameBusDispatch.postPlayerRespawn(player, username, enderPearl);
    }

    /**
     * 域 3：方块破坏（可取消）。
     *
     * @return true = Forge 监听器取消了本次破坏（宿主与 Bukkit 取消合并处理）
     */
    public static boolean postBlockBreak(final Object level, final int x, final int y, final int z,
                                         final int state, final Object player, final String username) {
        if (!active) {
            inactiveAttempts++;
            return false;
        }
        return ForgeGameBusDispatch.postBlockBreak(level, x, y, z, state, player, username);
    }

    /**
     * 域 4：方块放置（可取消）。
     *
     * @return true = Forge 监听器取消了本次放置
     */
    public static boolean postBlockPlace(final Object level, final int x, final int y, final int z,
                                         final int placedState, final int replacedState,
                                         final Object entity, final String username) {
        if (!active) {
            inactiveAttempts++;
            return false;
        }
        return ForgeGameBusDispatch.postBlockPlace(level, x, y, z, placedState, replacedState,
                entity, username);
    }

    /**
     * 域 5：聊天（不可取消、可改写）。
     *
     * @return 监听器改写后的文本（无订阅者/未改写时原样返回；监听器置 null = 丢弃）
     */
    public static String postServerChat(final Object player, final String username,
                                        final String message) {
        if (!active) {
            inactiveAttempts++;
            return message;
        }
        return ForgeGameBusDispatch.postServerChat(player, username, message);
    }

    /** 域 6：命令注册（每次启动一次）。 */
    public static void postRegisterCommands(final Object dispatcher, final String selection,
                                            final int commandCount) {
        if (!active) {
            inactiveAttempts++;
            return;
        }
        ForgeGameBusDispatch.postRegisterCommands(dispatcher, selection, commandCount);
    }

    /**
     * 域 7：服务端 tick（START/END）。
     *
     * <p>形参用 {@code boolean} 而不是 {@code TickEvent.Phase}：宿主的调用描述符不能引用
     * {@code net.minecraftforge} 类型，否则默认启动会在类解析时把 TickEvent/Phase 一起加载。</p>
     */
    public static void postServerTick(final boolean start, final long tick) {
        if (!active) {
            inactiveAttempts++;
            return;
        }
        ForgeGameBusDispatch.postServerTick(start, tick);
    }

    /** 域 8：实体伤害（不可取消、可观察）。 */
    public static float postLivingDamage(final Object entity, final String entityName,
                                         final float amount, final Object source,
                                         final String sourceName) {
        if (!active) {
            inactiveAttempts++;
            return amount;
        }
        return ForgeGameBusDispatch.postLivingDamage(entity, entityName, amount, source, sourceName);
    }

    /** 域 10：世界加载（真实 Forge {@code LevelEvent.Load}）。 */
    public static void postLevelLoad(final Object level, final String levelName) {
        if (!active) {
            inactiveAttempts++;
            return;
        }
        ForgeGameBusDispatch.postLevelLoad(level, levelName);
    }

    /** 诊断串（探针/汇总用；默认运行不打印；未激活时不加载任何 Forge 类）。 */
    public static String describe() {
        if (!everActive) {
            return "game_events active=false attempts=" + inactiveAttempts
                    + " posted=0 errors=0 subscribers=false listeners=0";
        }
        return "game_events active=" + active + " " + ForgeGameBusDispatch.describe();
    }
}
