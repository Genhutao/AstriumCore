package com.mcchajian.demo;

import com.mcchajian.rt.BlockRegistry;
import com.mcchajian.rt.Bootstrap;
import com.mcchajian.rt.McPlugin;
import com.mcchajian.rt.WorldView;
import com.mcchajian.rt.bukkit.BukkitBridge;
import com.mcchajian.rt.bukkit.McPlayer;
import com.mcchajian.rt.entity.EntityProbe;
import com.mcchajian.rt.entity.McEntity;
import com.mcchajian.rt.event.BlockEvent;
import com.mcchajian.rt.event.EventBus;
import com.mcchajian.rt.store.StoreView;

import java.util.Locale;

import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityDeathEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.plugin.SimplePluginManager;

/**
 * P5a 演示插件：事件双向闭环（契约 {@code docs/contracts/events-v2.md} §4）。
 *
 * <p><b>总覆盖层写入固定为 4 次</b>，使宿主提交时恰好推 4 条 {@code EV_BLOCK}
 * （{@code [events] block=4 consumed=44}）。这 4 次由「3 次普通写 + 1 次取消回写」构成：
 * <ul>
 *   <li>tick 0：{@code (5,5,5)=12345}（保留 G3a 的 tickcommit 语义）。</li>
 *   <li>tick 0：{@code (2,5,5)=101}（A，可取消写；放在 tick0 以便宿主在 tick1 提交、
 *       监听器在 tick1 取消并在 tick2 提交回写，于是 tick3 可用 rawState 验证闭环）。</li>
 *   <li>tick 20：{@code (7,5,5)=23456}（第三次普通写；原 34567 越界，见下）。</li>
 *   <li>取消回写：tick 1 drain 到 {@code EV_BLOCK(A,101,prev=20802)} 时，监听器置
 *       {@code cancelled=true} 并 {@link WorldView#setState} 回写 {@code prev}，
 *       宿主在 tick2 提交——这就是第 4 次写。</li>
 * </ul>
 *
 * <p>注意：取消回写本身也产生一条 {@code EV_BLOCK}（{@code b=prev}、{@code reserved=101}）。
 * 若再保留 P4b 的全部 4 次普通写，block 会变成 5；为守住冻结基线
 * {@code [events] tick=40 block=4 consumed=44}，保持「总写入 = 4」（3 普通 + 1 回写）。
 * 监听器只在 {@code state==101} 时取消，因此回写提交后的第二条事件不会再次取消
 * （否则会来回震荡）。
 *
 * <p>前值不是常量：64³ 测试世界初始 blocks 由 {@code state=(x+z*64+y*4096)&0x3FFFF}
 * 填充，(2,5,5) 的写前旧值是 20802。故一律使用事件携带的 {@code prevState}。
 */
public final class DemoPlugin implements McPlugin, Listener {

    /** 可取消写的坐标与值：A = (2,5,5)，写入值 101 触发监听器取消。 */
    private static final int A_X = 2;
    private static final int A_Y = 5;
    private static final int A_Z = 5;
    private static final int A_STATE = 101;

    /** 状态 101 对应的 Material（由 BlockRegistry 动态映射，不硬编码方块名）。 */
    private static final Material A_MATERIAL = materialForState(A_STATE);

    // ---- P6b：BlockPlaceEvent 闭环（B = (3,5,5)，Player 位置 (3.5,5,5.5)）----
    /** 放置事件目标坐标：与世界坐标 (3,5,5) 对应。 */
    private static final int PLACE_X = 3;
    private static final int PLACE_Y = 5;
    private static final int PLACE_Z = 5;
    /** tick5 是否已尝试放置（触发一次会被取消的 BlockPlaceEvent）。 */
    private boolean placeTried = false;
    /** 写前值（在 tick5 调用 setType 之前用 rawState 记录）。 */
    private int placePrev = 0;
    /** place-revert 行是否已打印（只打一次）。 */
    private boolean placeRevertPrinted = false;

    // ---- P0-03：BlockState 承载自检是否已执行（开关见 P0bSelfTest；默认不执行）----
    private boolean p0bSelfTestDone = false;

    // ---- 取消回写闭环状态 ----
    private boolean revertQueued = false;
    private boolean revertPrinted = false;
    private int revertIndex = -1;
    private int revertX = -1;
    private int revertY = -1;
    private int revertZ = -1;
    private int revertPrev = 0;

    public DemoPlugin() {
        // 在插件构造期（Bootstrap.start 内、首个 tick 之前）注册监听器，确保不漏事件。
        final EventBus bus = Bootstrap.eventBus();
        if (bus != null) {
            bus.register(BlockEvent.class, this::onBlock);
        }
    }

    /**
     * {@code EV_BLOCK} 监听器：见 {@code state==101} 即取消本次写，并回写事件携带的前值。
     * 回写走 {@link WorldView#setState}（普通 B 类原语，0 JNI），由宿主下一 tick 提交。
     */
    private void onBlock(BlockEvent event) {
        if (event.state != A_STATE) {
            return; // 只对 A 的 101 写入做取消；回写产生的 prev 事件不再命中
        }
        event.cancelled = true;
        writeBlock(event.x, event.y, event.z, event.prevState);
        revertQueued = true;
        revertIndex = event.index;
        revertX = event.x;
        revertY = event.y;
        revertZ = event.z;
        revertPrev = event.prevState;
    }

    /**
     * P5b：原生 Bukkit 监听器（{@code @EventHandler(priority=HIGH)}）。
     *
     * <p>当 {@code EV_BLOCK} 映射出的 {@link BlockBreakEvent} 命中 A=(2,5,5) 且
     * {@code getType()} 对应状态 101（即 101 那次写）时取消之；取消后由
     * {@code Bootstrap} 用事件前值回写世界（契约 §3）。
     */
    @EventHandler(priority = EventPriority.HIGH)
    public void onBreak(BlockBreakEvent event) {
        final Block block = event.getBlock();
        if (block == null) {
            return;
        }
        if (block.getX() == A_X && block.getY() == A_Y && block.getZ() == A_Z
                && block.getType() == A_MATERIAL) {
            event.setCancelled(true);
            System.out.println("[demo] bukkit event=BlockBreakEvent priority=HIGH cancelled=1");
        }
    }

    /**
     * P6a：PlayerJoinEvent 监听器（{@code @EventHandler(priority=MONITOR)}）。
     *
     * <p>由 {@code Bootstrap} 在 tick 0 合成一次 {@code PlayerJoinEvent(player)} 触发；
     * MONITOR 优先级最后执行，打印玩家名与事件名。
     */
    @EventHandler(priority = EventPriority.MONITOR)
    public void onJoin(PlayerJoinEvent event) {
        final String name = (event.getPlayer() != null) ? event.getPlayer().getName() : "null";
        System.out.println("[demo] join player=" + name + " event=PlayerJoinEvent");
    }

    /**
     * P6b：{@link BlockPlaceEvent} 监听器（{@code @EventHandler(priority=HIGH)}）。
     *
     * <p>由 {@link McBlock#setType} 合成后同步派发。当被放置方块位于 (3,5,5)
     * （世界坐标）时取消，从而阻止 {@code setType} 写入覆盖层；同时读取
     * {@code event.getPlayer().getLocation()}（真实 {@link Location}）以确保该路径被实际执行。
     * 打印冻结行 {@code [demo] place event=BlockPlaceEvent cancelled=1}。
     *
     * <p><b>P8a 收窄</b>：命中判定改为<b>以被放置方块自身坐标为准</b>，玩家所在格只在事件未
     * 携带方块时作后备。P6b 时代"任何一次 {@code setType} 都发生在 (3,5,5)"的隐含前提在 P8a
     * 失效：{@code Bootstrap} 会在 (5,-63,5) 触发一次镜像写入，而玩家固定站在 (3.5,5,5.5)，
     * 旧的 OR 分支会把这次放置也判成目标并取消，使 P8a 的"读己之写"永远走不到。
     * (3,5,5) 的取消语义与冻结行完全不变（tick5 的放置方块坐标即 (3,5,5)）。
     */
    @EventHandler(priority = EventPriority.HIGH)
    public void onPlace(BlockPlaceEvent event) {
        final Block placed = event.getBlockPlaced();
        boolean atTarget = placed != null
                && placed.getX() == PLACE_X && placed.getY() == PLACE_Y && placed.getZ() == PLACE_Z;
        final Player player = event.getPlayer();
        if (player != null) {
            // 走一遍真实 Location（世界为 null）：若 Location 仍是抛异常的生成壳，这里会
            // 被插件管理器计为 listener 异常，从而在 [bukkit] 行中暴露。
            final Location loc = player.getLocation();
            if (loc != null && placed == null) {
                // P8a：玩家所在格只作为"事件未携带被放置方块"时的后备判定。事件自带方块坐标时
                // 以它为准——否则玩家站在 (3,5,5) 会让**任何**坐标的放置事件都被误判成目标而取消
                // （P8a 的镜像写入 (5,-63,5) 正是被这条 OR 分支挡掉的）。
                atTarget = loc.getBlockX() == PLACE_X
                        && loc.getBlockY() == PLACE_Y
                        && loc.getBlockZ() == PLACE_Z;
            }
        }
        if (atTarget) {
            event.setCancelled(true);
            System.out.println("[demo] place event=BlockPlaceEvent cancelled=1");
        }
    }

    // ---- P6c：EntityDamageEvent / EntityDeathEvent 监听器（契约 entity-damage-v1 §2/§3）----
    /** E1 实体的名字：命中即取消（契约 §2「E1: fire → Demo 取消 → 不扣血」）。 */
    private static final String ENTITY_E1 = EntityProbe.E1_NAME;

    /**
     * P6c：{@link EntityDamageEvent} 监听器（{@code @EventHandler(priority=HIGH)}）。
     *
     * <p>由 {@link EntityProbe} 在 tick 7 合成并同步派发。语义（契约 §2/§3）：
     * <ul>
     *   <li>实体名为 {@code E1} → {@link EntityDamageEvent#setCancelled(boolean) 取消}，
     *       <b>不扣血</b>，打印 {@code [demo] damage ... cancelled=1 health=20}；</li>
     *   <li>其余（{@code E2}）→ 不取消，扣掉 {@code getFinalDamage()}，打印
     *       {@code [demo] damage ... cancelled=0 health=<扣血后>}。</li>
     * </ul>
     *
     * <p><b>为何扣血在监听器里</b>：契约 §3 冻结的行要在同一行里报告<b>扣血后</b>的血量，
     * 而监听器在 {@code pm.call(event)} 返回之前执行——把「事件后应用」放在这里，
     * 才能让 {@code health=10}/{@code health=0} 是真实读数而非预测值。
     * {@link McEntity#damage(double)} 自身不派发事件，所以这里不会递归。
     */
    @EventHandler(priority = EventPriority.HIGH)
    public void onDamage(EntityDamageEvent event) {
        final Entity entity = event.getEntity();
        final String name = (entity != null) ? entity.getName() : "null";
        if (ENTITY_E1.equals(name)) {
            event.setCancelled(true);
            System.out.println("[demo] damage entity=" + name
                    + " amount=" + event.getAmount() + " cancelled=1"
                    + " health=" + healthText(entity));
            return;
        }
        // 真实网络受害者（{@link McPlayer}）：血量已经由 C++ 战斗侧车（{@code mc_combat_attack}）
        // 在 tick 线程结算一次。这里若再调 {@link McEntity#damage(double)} 就是**二次扣血**：
        // 实测每击 −2，20 血 10 击即死，C++ 侧最后一击永远只看到 "target already dead"，
        // {@code MC_COMBAT_KILL} 永不返回，所有伤害类测试全部失真。
        // 因此监听器扣血只保留给**探针实体**（{@link EntityProbe} 合成的 {@link McEntity}，
        // 不是真实玩家），P6c 的 E1/E2 伤害/死亡契约测试照旧工作。
        if (entity instanceof McEntity && !(entity instanceof McPlayer)) {
            final McEntity mc = (McEntity) entity;
            mc.damage(event.getFinalDamage());
            if (mc.isDead()) {
                // 致死的一击不再单独打 damage 行：契约 §3 由 [demo] death 行报告 health=0。
                return;
            }
        }
        System.out.println("[demo] damage entity=" + name
                + " amount=" + event.getAmount()
                + " cancelled=" + (event.isCancelled() ? 1 : 0)
                + " health=" + healthText(entity));
    }

    /**
     * P6c：{@link EntityDeathEvent} 监听器（{@code @EventHandler(priority=MONITOR)}）。
     *
     * <p>由 {@link EntityProbe} 在 E2 血量归零后合成并派发；MONITOR 最后执行，
     * 打印冻结行 {@code [demo] death entity=E2 health=0}。
     */
    @EventHandler(priority = EventPriority.MONITOR)
    public void onDeath(EntityDeathEvent event) {
        final Entity entity = event.getEntity();
        final String name = (entity != null) ? entity.getName() : "null";
        System.out.println("[demo] death entity=" + name + " health=" + healthText(entity));
    }

    /** 实体血量文本（合成实体为 {@link McEntity}；非合成实体回 {@code 0}）。 */
    private static String healthText(Entity entity) {
        if (entity instanceof McEntity) {
            return EntityProbe.num(((McEntity) entity).getHealth());
        }
        return "0";
    }

    /** state -> Material（名字转大写枚举名；查不到回 AIR）。 */
    private static Material materialForState(int state) {
        final int blockIndex = BlockRegistry.blockOfState(state);
        final String name = BlockRegistry.blockName(blockIndex);
        if (name == null || name.isEmpty()) {
            return Material.AIR;
        }
        try {
            return Material.valueOf(name.toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            return Material.AIR;
        }
    }

    /**
     * P8b-4a/P8b-5/P16：demo 的统一写入原语（写点坐标/次数与 P5a 完全一致，只改底层路径）。
     *
     * <p>挂载真实存档镜像时写 store：先派发 {@code BlockPlaceEvent}（P6b 语义不变），未取消则经
     * {@link StoreView#setState} 写 C++ store（P16 起认证的 <b>0-JNI 直写快路径</b>：命中已分配段
     * 时直接写段内存并追加通知环，由 {@code Bootstrap.onTick} 在 drainEvents 前统一 drain 产生
     * {@code EV_BLOCK2}；段未分配/环满时 StoreView 内部回退 {@code NativeBridge.storeSet}，事件不丢）
     * 并同步写镜像（读己之写由直写同一段内存保证）。写入的是<b>精确 raw state</b>，不经
     * Material→defaultState 往返（见方法内注释）。未挂载时<b>逐字</b>退回既有的
     * {@link WorldView#setState}（0 JNI 覆盖层写，行为/输出不变）。
     */
    private void writeBlock(int x, int y, int z, int state) {
        if (StoreView.isAttached()) {
            // P8b-5：挂载真实存档时写 store。为保持 P8b-4a 语义（P6b 的 BlockPlaceEvent 以及
            // 由之产生的 [bukkit.json] dispatched 计数），先按 McBlock.setType 的规则派发一次
            // BlockPlaceEvent；被取消则不写。随后把**精确 raw state** 写进 store 快路径
            // （P16：StoreView.setState，0 JNI 直写段内存 + 通知环；由 Bootstrap 每 tick drain
            // 一次产生 EV_BLOCK2，本 tick 内即可被消费）。不再经 Material→defaultState 的往返——
            // 那会把语义 state（如 12345）丢成该方块默认 state（LIGHT=12364），使"校验读走 store"
            // 读不到插件真正写入的值。
            final SimplePluginManager pm = BukkitBridge.pluginManager();
            if (pm != null) {
                final Block self = BukkitBridge.createBlock(x, y, z);
                final BlockPlaceEvent event = new BlockPlaceEvent(self, self, BukkitBridge.player());
                pm.call(event);
                if (event.isCancelled()) {
                    return;
                }
            }
            // 同步可读己之写（直写同一块段内存）。StoreView 内部：命中已分配段走 0-JNI 快路径；
            // 段未分配（ptr=0）/通知环未挂载/环满时回退 1 次 JNI storeSet（C++ 分配段 + 提交，
            // 事件不丢）。绝不在 Java 侧直写权威段绕过 C++（那会绕过标脏/事件，审计 opt-7/R9）。
            StoreView.setState(x, y, z, state);
        } else {
            WorldView.setState(x, y, z, state);
        }
    }

    @Override
    public void onTick(long tick) {
        // P0-03：Bukkit BlockState 承载自检（仅 MCCHAJIAN_P0B_SELFTEST=1 时执行/打印；
        // 默认零输出、零写世界 → 既有门禁的默认 43 行输出逐字不变）。见 P0bSelfTest。
        if (tick == 0L && !p0bSelfTestDone) {
            p0bSelfTestDone = true;
            P0bSelfTest.runIfRequested();
        }
        if (Bootstrap.diagnosticsDisabled()) {
            return;
        }
        // tick 边界提交验证：tick0 写入 → 宿主在 tick1 开始提交 → tick2 直读 blocks
        if (tick == 0L && WorldView.isReady()) {
            // P8b-5：挂载时 A=(2,5,5)=101 的写经 storeSet 产生 EV_BLOCK2，onBreak 取消后由
            // Bootstrap 用 store 前值回写；此处写前记录 store 旧值，并排入 tick3 的校验读（走 store）。
            // 非挂载保持原路径（回写闭环由 onBlock 在 EV_BLOCK 上排入）。attachRevertPrev 仅挂载用。
            final int attachRevertPrev = StoreView.isAttached()
                    ? StoreView.getState(A_X, A_Y, A_Z)
                    : 0;
            writeBlock(5, 5, 5, 12345);
            // A=(2,5,5)=101：可取消写（第 2 次写），宿主 tick1 提交 -> tick1 取消 -> tick2 回写提交
            writeBlock(A_X, A_Y, A_Z, A_STATE);
            if (StoreView.isAttached()) {
                revertQueued = true;
                // index 用真实坐标按事件打包公式复算（A=(2,5,5) -> 20802），仅作行内标识。
                revertIndex = A_X | (A_Z << 6) | (A_Y << 12);
                revertX = A_X;
                revertY = A_Y;
                revertZ = A_Z;
                revertPrev = attachRevertPrev;
            }
        }
        // 第 3 次普通写
        if (tick == 20L && WorldView.isReady()) {
            writeBlock(7, 5, 5, 23456); // 原为 34567，超出注册表 max=29670 且 >15-bit 线缆上限，
            // 会让 Chunk Data 编码器如实拒绝（rc=-4）导致网络断连；改用合法语义状态 23456
            // （minecraft:tuff_wall[...]，同样非默认 state，保留"语义 state 往返"的测试意图）。
        }
        // P6b：tick5 触发一次放置。BlockPlaceEvent 被 onPlace 取消 → setType 不写入。
        if (tick == 5L && WorldView.isReady() && !placeTried) {
            placeTried = true;
            // 写前值：挂载时读真实存档，否则读 64³ 自检世界（避免退役后恒 0 的平凡成立）
            placePrev = StoreView.isAttached()
                    ? StoreView.getState(PLACE_X, PLACE_Y, PLACE_Z)
                    : WorldView.rawState(PLACE_X, PLACE_Y, PLACE_Z);
            final Block placeBlock = BukkitBridge.createBlock(PLACE_X, PLACE_Y, PLACE_Z);
            placeBlock.setType(Material.DIRT); // -> BlockPlaceEvent(cancelled) -> 世界不变
        }
        // tick6：对比写前值，ok=1 表示取消生效（世界值未被改变）。
        if (tick == 6L && WorldView.isReady() && placeTried && !placeRevertPrinted) {
            final int raw = StoreView.isAttached()
                    ? StoreView.getState(PLACE_X, PLACE_Y, PLACE_Z)
                    : WorldView.rawState(PLACE_X, PLACE_Y, PLACE_Z);
            final int ok = (raw == placePrev) ? 1 : 0;
            System.out.println("[demo] place-revert coord=" + PLACE_X + "," + PLACE_Y + ","
                    + PLACE_Z + " ok=" + ok);
            placeRevertPrinted = true;
        }
        if (tick == 2L && WorldView.isReady()) {
            // P8b-5：校验读按是否挂载分流——挂载读 store（真实存档），否则读 64³ WorldView。
            final int raw = StoreView.isAttached()
                    ? StoreView.getState(5, 5, 5)
                    : WorldView.rawState(5, 5, 5);
            System.out.println("[world] tickcommit x=5 y=5 z=5 raw=" + raw + " expect=12345 ok=" + (raw == 12345 ? 1 : 0));
        }
        // 回写验证：宿主已在 tick2 提交回写后，tick3 起 rawState 应等于事件前值。
        printRevertIfApplied(tick);
        if (tick % 10L == 0L) {
            System.out.println("[java] demo tick=" + tick);
        }
    }

    /**
     * 若已排入一次取消回写，则在其被提交后（{@code tick >= 3}）用 {@code rawState}
     * 校验是否回到事件前值；一旦读到 {@code rawState == prevState} 即打印并锁定（只打一次）。
     * 与事件携带的 {@code prevState} 比对，不硬编码常量。
     */
    private void printRevertIfApplied(long tick) {
        if (!revertQueued || revertPrinted || !WorldView.isReady() || tick < 3L) {
            return;
        }
        final int raw = StoreView.isAttached()
                ? StoreView.getState(revertX, revertY, revertZ)
                : WorldView.rawState(revertX, revertY, revertZ);
        if (raw == revertPrev) {
            System.out.println("[demo] revert index=" + revertIndex
                    + " state=" + raw + " prev=" + revertPrev
                    + " ok=" + ((raw == revertPrev) ? 1 : 0));
            revertPrinted = true;
        }
    }

    @Override
    public String name() {
        return "DemoPlugin";
    }
}
