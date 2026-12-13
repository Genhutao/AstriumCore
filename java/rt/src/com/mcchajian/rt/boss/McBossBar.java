package com.mcchajian.rt.boss;

import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import net.kyori.adventure.text.Component;

import org.bukkit.entity.Player;
import org.bukkit.boss.BarColor;
import org.bukkit.boss.BarFlag;
import org.bukkit.boss.BarStyle;
import org.bukkit.boss.BossBar;

import com.mcchajian.rt.chat.MessageBridge;

/**
 * {@link BossBar} 的<b>真实实现</b>（Java 侧状态 + 774 {@code boss_event} 真实下发）。
 *
 * <h2>语义对齐（逐条对照 CraftBossBar，不自己发明）</h2>
 * 对照对象 = {@code paper-1.21.11.jar} 的 {@code org.bukkit.craftbukkit.boss.CraftBossBar}
 * 与 {@code net.minecraft.server.level.ServerBossEvent}（{@code javap -c} 反汇编）：
 * <ul>
 *   <li>构造：progress = 1.0（BossEvent 构造器 {@code fconst_1}）；color/style 取参数；
 *       flags 逐个 addFlag；此时 <b>不发包</b>（无可见玩家）。</li>
 *   <li>{@code addPlayer}：{@code player == null} → {@link IllegalArgumentException}
 *       （"player == null"）；加入集合后<b>仅当 visible</b> 才发 ADD
 *       （ServerBossEvent.addPlayer 的 {@code if (visible)}）。</li>
 *   <li>{@code removePlayer}：从集合移除，仅当 visible 才发 REMOVE。</li>
 *   <li>{@code setVisible(true)}：把集合内玩家全部"重新公告"（逐个 ADD）；
 *       {@code setVisible(false)}：逐个 REMOVE。{@code show/hide} 是它的别名。</li>
 *   <li>{@code setTitle/setColor/setStyle/addFlag/removeFlag/setProgress}：
 *       只在 visible 且集合非空时下发对应 op（与 {@code ServerBossEvent.broadcast} 一致）。</li>
 *   <li>{@code setProgress} 越界 → {@link IllegalArgumentException}
 *       （"Progress must be between 0.0 and 1.0 (%s)"，字符串与 CraftBossBar 一致）。</li>
 *   <li>{@code getPlayers()} 返回快照（调用方遍历时并发 addPlayer 不会 CME）。</li>
 * </ul>
 *
 * <h2>target 语义（v1 限制，不假装 per-player）</h2>
 * 本运行时 Java 侧只有 1 个合成 {@link Player} 句柄，没有 per-connection 身份
 * （L-P2-04）。因此「发给某玩家」= 所有 PLAY 连接（{@link BossBridge} 的 target=0）。
 * 这不会伪造状态：{@link #getPlayers()} 是真实的 Java 侧集合；只是<b>线路投递</b>
 * 粒度是广播。等 L-P2-04 池化后只需替换 {@link BossBridge} 的 target。
 *
 * <p><b>线程</b>：状态字段非 volatile（Bukkit BossBar 契约不保证跨线程可见性；
 * 与 CraftBossBar 一致由插件在 tick 线程操作）。发包本身可跨线程。
 */
public class McBossBar implements BossBar {

    /** 真实 UUID（0x09 的 id 字段；每个 bar 唯一，remove/update 靠它定位）。 */
    private final UUID id = UUID.randomUUID();
    private final Set<BarFlag> flags = EnumSet.noneOf(BarFlag.class);
    private final Set<Player> players = new LinkedHashSet<>();
    /** 最近一次写入的 flags 位（避免每次重算）。 */
    private int flagsBits;
    private Component titleComponent;
    private String title;
    private BarColor color;
    private BarStyle style;
    private float progress = 1.0f;
    private boolean visible;
    /** 是否已被 removeAll 之外的生命周期结束（诊断用；不参与 Bukkit 契约）。 */
    private boolean released;

    /** 由 {@link BossRegistry} 创建的。 */
    McBossBar(final String title, final BarColor color, final BarStyle style,
              final BarFlag... flags) {
        this.title = (title != null) ? title : "";
        this.titleComponent = MessageBridge.legacyComponent(this.title);
        if (color == null) {
            throw new IllegalArgumentException("color is null");
        }
        if (style == null) {
            throw new IllegalArgumentException("style is null");
        }
        this.color = color;
        this.style = style;
        // fix-ui-packets：Bukkit/vanilla 语义 —— 新建 BossBar 默认**可见**
        // （ServerBossEvent.visible = true，见
        // build/tmp/decompiled/net/minecraft/server/level/ServerBossEvent.java:18）。
        // 旧实现漏了这行 → visible 恒 false：createBossBar(...).addPlayer(p) 既不发
        // ADD（addPlayer 里 `if (visible)` 守卫），setTitle/setProgress 也被
        // canBroadcast() 拦住 —— 真实客户端永远看不到，直到插件显式 show()。
        // P1-08 探针先 addPlayer 再 show()，把该 bug 掩盖了。
        this.visible = true;
        if (flags != null) {
            for (final BarFlag flag : flags) {
                if (flag != null) {
                    addFlag(flag);
                }
            }
        }
    }

    /** 真实 id（非 Bukkit API；证据/自测用）。 */
    public UUID id() {
        return id;
    }

    // ==================================================================
    // 标题 / 颜色 / 样式
    // ==================================================================

    @Override
    public String getTitle() {
        return title;
    }

    @Override
    public void setTitle(final String title) {
        setTitleComponent(MessageBridge.legacyComponent(title));
        this.title = (title != null) ? title : "";
    }

    /** Adventure 视图（Paper 的 {@code BossBar#title()}）。 */
    public Component title() {
        return titleComponent;
    }

    /** Adventure 写入（Paper 的 {@code BossBar#title(Component)}）。 */
    public void title(final Component component) {
        setTitleComponent((component != null) ? component : Component.empty());
    }

    private void setTitleComponent(final Component component) {
        this.titleComponent = component;
        if (canBroadcast()) {
            sendToPlayers(BossWire.OP_UPDATE_NAME, BossWire.updateName(id, component));
        }
    }

    @Override
    public BarColor getColor() {
        return color;
    }

    @Override
    public void setColor(final BarColor color) {
        if (color == null) {
            throw new IllegalArgumentException("color is null");
        }
        this.color = color;
        if (canBroadcast()) {
            sendToPlayers(BossWire.OP_UPDATE_STYLE, BossWire.updateStyle(id, color, style));
        }
    }

    @Override
    public BarStyle getStyle() {
        return style;
    }

    @Override
    public void setStyle(final BarStyle style) {
        if (style == null) {
            throw new IllegalArgumentException("style is null");
        }
        this.style = style;
        if (canBroadcast()) {
            sendToPlayers(BossWire.OP_UPDATE_STYLE, BossWire.updateStyle(id, color, style));
        }
    }

    // ==================================================================
    // flags
    // ==================================================================

    @Override
    public void addFlag(final BarFlag flag) {
        if (flag == null) {
            throw new IllegalArgumentException("flag is null");
        }
        if (!flags.add(flag)) {
            return;
        }
        flagsBits = BossWire.flagsOf(flags.toArray(new BarFlag[0]));
        if (canBroadcast()) {
            sendToPlayers(BossWire.OP_UPDATE_PROPERTIES,
                    BossWire.updateProperties(id, flagsBits));
        }
    }

    @Override
    public void removeFlag(final BarFlag flag) {
        if (flag == null) {
            throw new IllegalArgumentException("flag is null");
        }
        if (!flags.remove(flag)) {
            return;
        }
        flagsBits = BossWire.flagsOf(flags.toArray(new BarFlag[0]));
        if (canBroadcast()) {
            sendToPlayers(BossWire.OP_UPDATE_PROPERTIES,
                    BossWire.updateProperties(id, flagsBits));
        }
    }

    @Override
    public boolean hasFlag(final BarFlag flag) {
        return flag != null && flags.contains(flag);
    }

    /** 当前 flags 位（诊断/自测用）。 */
    public int flagsBits() {
        return flagsBits;
    }

    // ==================================================================
    // 进度
    // ==================================================================

    @Override
    public void setProgress(final double progress) {
        if (!(progress >= 0.0d && progress <= 1.0d)) {
            throw new IllegalArgumentException(
                    "Progress must be between 0.0 and 1.0 (" + progress + ")");
        }
        this.progress = (float) progress;
        if (canBroadcast()) {
            sendToPlayers(BossWire.OP_UPDATE_PROGRESS,
                    BossWire.updateProgress(id, this.progress));
        }
    }

    @Override
    public double getProgress() {
        return (double) progress;
    }

    // ==================================================================
    // 玩家 / 可见性
    // ==================================================================

    @Override
    public void addPlayer(final Player player) {
        if (player == null) {
            throw new IllegalArgumentException("player == null");
        }
        if (!players.add(player)) {
            return;
        }
        if (visible) {
            sendToPlayer(player, BossWire.OP_ADD, addPayload());
        }
    }

    @Override
    public void removePlayer(final Player player) {
        if (player == null) {
            return; // Bukkit/Craft：null 静默忽略
        }
        if (!players.remove(player)) {
            return;
        }
        if (visible) {
            sendToPlayer(player, BossWire.OP_REMOVE, BossWire.remove(id));
        }
    }

    /**
     * 真实玩家断线清理（{@code BossRegistry.onPlayerLeave} → 本方法）。
     *
     * <p>按网络 entity_id 从玩家集合移除该连接的 {@code McPlayer}。**不发 REMOVE 包**：
     * 连接已断开，native 对失效 entity_id 写出 0 连接；这里只保证 Java 侧集合不残留
     * 离线句柄（否则之后每次 update 都对失效连接发空包 = 小泄漏 + 语义错误）。
     *
     * @param entityId 网络实体 id（{@code PlaySlot::entity_id}）
     * @return 实际移除的玩家数（0/1）
     */
    int onPlayerLeave(final int entityId) {
        if (entityId <= 0 || players.isEmpty()) {
            return 0;
        }
        int removed = 0;
        final java.util.Iterator<Player> it = players.iterator();
        while (it.hasNext()) {
            final Player player = it.next();
            if (player instanceof com.mcchajian.rt.bukkit.McPlayer mcPlayer
                    && mcPlayer.getNetworkEntityId() == entityId) {
                it.remove();
                ++removed;
            }
        }
        return removed;
    }

    @Override
    public void removeAll() {
        if (players.isEmpty()) {
            return;
        }
        final java.util.List<Player> removed = new java.util.ArrayList<>(players);
        players.clear();
        if (visible) {
            final byte[] payload = BossWire.remove(id);
            for (final Player player : removed) {
                sendToPlayer(player, BossWire.OP_REMOVE, payload);
            }
        }
    }

    @Override
    public List<Player> getPlayers() {
        return Collections.unmodifiableList(new ArrayList<>(players));
    }

    @Override
    public void setVisible(final boolean visible) {
        if (this.visible == visible) {
            return;
        }
        this.visible = visible;
        if (players.isEmpty()) {
            return;
        }
        if (visible) {
            final byte[] payload = addPayload();
            for (final Player player : players) {
                sendToPlayer(player, BossWire.OP_ADD, payload);
            }
        } else {
            final byte[] payload = BossWire.remove(id);
            for (final Player player : players) {
                sendToPlayer(player, BossWire.OP_REMOVE, payload);
            }
        }
    }

    @Override
    public boolean isVisible() {
        return visible;
    }

    @Override
    public void show() {
        setVisible(true);
    }

    @Override
    public void hide() {
        setVisible(false);
    }

    // ==================================================================
    // 内部
    // ==================================================================

    // ==================================================================
    //  L-P2-04：定向投递（每玩家各自的网络连接）
    //
    //  Bukkit BossBar 的玩家集合 = "谁能看到这个 bar"：ADD/REMOVE/进度/名字/颜色/
    //  flags 都只能发给集合内的玩家自己的连接。旧实现 target=0 广播，会让 Bob 的
    //  客户端也出现 Alice 的 BossBar（多连接串扰）。
    //  合成回退玩家（无连接、networkEntityId=0）仍走广播 —— 默认运行行为逐字不变。
    // ==================================================================

    /** 发给本 bar 玩家集合里的每个玩家（空集合 = 没人看到，不发）。 */
    private void sendToPlayers(final int operation, final byte[] payload) {
        final java.util.List<Player> targets = new java.util.ArrayList<>(players);
        for (final Player player : targets) {
            sendToPlayer(player, operation, payload);
        }
    }

    /**
     * 单个玩家：真实连接按 {@code entityId} 定向；合成/非 McPlayer 句柄 → 广播（旧语义）。
     */
    private static void sendToPlayer(final Player player, final int operation,
                                     final byte[] payload) {
        if (player instanceof com.mcchajian.rt.bukkit.McPlayer) {
            final int target = ((com.mcchajian.rt.bukkit.McPlayer) player)
                    .getNetworkEntityId();
            if (target > 0) {
                BossBridge.send(target, operation, payload);
                return;
            }
        }
        BossBridge.send(operation, payload);
    }

    /** visible 且至少 1 个玩家才下发（= ServerBossEvent.broadcast 的玩家集合语义）。 */
    private boolean canBroadcast() {
        return visible && !players.isEmpty();
    }

    /** 当前完整状态的 ADD payload（供 addPlayer / setVisible(true) 复用）。 */
    byte[] addPayload() {
        return BossWire.add(id, titleComponent, progress, color, style, flagsBits);
    }

    /**
     * fix-ui-packets：把当前完整状态的 ADD <b>定向重放</b>给一个刚进服的真实连接。
     *
     * <p>用于「合成回退句柄阶段创建的 bar」：ADD 在第一帧就发给了 0 个连接，真实客户端
     * 后进服时需要补一条 ADD（否则永远不显示）。<b>不修改 {@code players} 集合</b>——
     * 后续 setTitle/setProgress 仍走既有投递语义，正常路径零变化。
     *
     * <p>只由 {@link BossRegistry#onPlayerJoin} 在连接进服时调用（低频，非热路径）。
     *
     * @return 是否重放（不可见 / 无玩家集合 → false，不伪造包）
     */
    boolean replayAddTo(final Player player) {
        if (!visible || players.isEmpty() || player == null) {
            return false;
        }
        sendToPlayer(player, BossWire.OP_ADD, addPayload());
        return true;
    }

    /** 玩家是否在本 bar 的玩家集合里（{@code McPlayer.activeBossBars()} 用）。 */
    boolean contains(final Player player) {
        return players.contains(player);
    }

    /** 生命周期结束（{@link BossRegistry#removeBossBar}）：向玩家发 REMOVE 并清空状态。 */
    void release() {
        if (released) {
            return;
        }
        released = true;
        // P-perf4-H5：生命周期结束立刻从注册表弱引用表移除（不再等 activeBossBars 清理，
        // 否则每次 create/remove 都会留下一个 ~40B 的 WeakReference，无界累积）。
        BossRegistry.instance().untrack(this);
        if (visible && !players.isEmpty()) {
            final byte[] payload = BossWire.remove(id);
            for (final Player player : players) {
                sendToPlayer(player, BossWire.OP_REMOVE, payload);
            }
        }
        players.clear();
    }

    @Override
    public String toString() {
        return "McBossBar{id=" + id + ", title=" + title + ", color=" + color
                + ", style=" + style + ", progress=" + progress + ", visible=" + visible
                + ", players=" + players.size() + "}";
    }
}
