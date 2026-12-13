package org.bukkit.event.player;

import java.util.Collections;
import java.util.EnumSet;
import java.util.Set;

import org.bukkit.Location;
import org.bukkit.entity.Player;
import org.bukkit.event.HandlerList;

/**
 * 玩家重生事件（<b>手写真实实现</b>，替代 gen-api 的 {@code throw "stub"} 生成壳）。
 *
 * <p>签名来源：{@code javap -cp reference/api/paper-api-1.21.11-*.jar
 * org.bukkit.event.player.PlayerRespawnEvent}（3 个公开构造器 +
 * {@code setRespawnLocation} + {@code getHandlers/getHandlerList}），
 * 以及父类 {@code AbstractRespawnEvent} 的只读访问器。真实 Paper 的父类是
 * {@code io.papermc.paper.event.player.AbstractRespawnEvent}；本实现直接继承手写的
 * {@link PlayerEvent}（避免依赖生成壳里会抛 {@code UnsupportedOperationException} 的
 * 抽象父类），并把父类声明的方法全部在本类实现，插件按
 * {@code PlayerRespawnEvent} 静态类型调用这些方法都能解析。</p>
 *
 * <h2>派发点（真实事件源）</h2>
 * <p>{@code Bootstrap.networkPlayerRespawn}（native {@code perform_respawn(0x0B)}
 * → JNI 入口 → Java 侧真实重置）在重置玩家状态<b>之前</b>派发本事件，
 * 同一派发点同时 post Forge {@code PlayerEvent.PlayerRespawnEvent}
 * （一处派发 → 两个订阅者）。</p>
 *
 * <p><b>诚实边界（v1）</b>：native 在调用 JNI 前已确定 {@code Respawn(0x50)} /
 * {@code Sync Position(0x46)} 的目标坐标，JNI 返回串只带 stats，无法回传改写后的落点；
 * 因此 {@link #setRespawnLocation(Location)} 的改写在 v1 <b>不会生效</b>
 * （需要 native 发包点配合，native 不在该任务写域），宿主会打印
 * {@code [respawn] ... rewrite NOT applied} 日志而不是静默忽略。观察/读取语义完整可用。</p>
 */
public class PlayerRespawnEvent extends PlayerEvent {

    /** 重生原因（真实 Paper 同枚举）。 */
    public enum RespawnReason {
        DEATH,
        END_PORTAL,
        PLUGIN;
    }

    /** 重生标记（真实 Paper 同枚举）。 */
    public enum RespawnFlag {
        BED_SPAWN,
        ANCHOR_SPAWN,
        END_PORTAL;
    }

    private static final HandlerList HANDLERS = new HandlerList();

    private Location respawnLocation;
    private final boolean bedSpawn;
    private final boolean anchorSpawn;
    private final boolean missingRespawnBlock;
    private final RespawnReason respawnReason;
    private final Set<RespawnFlag> respawnFlags;

    /** 真实 Paper 构造器 1/3：{@code (player, location, isBedSpawn)}。 */
    public PlayerRespawnEvent(final Player respawnPlayer, final Location respawnLocation,
                              final boolean isBedSpawn) {
        this(respawnPlayer, respawnLocation, isBedSpawn, false, false, RespawnReason.DEATH);
    }

    /** 真实 Paper 构造器 2/3：{@code (player, location, isBedSpawn, isAnchorSpawn)}。 */
    public PlayerRespawnEvent(final Player respawnPlayer, final Location respawnLocation,
                              final boolean isBedSpawn, final boolean isAnchorSpawn) {
        this(respawnPlayer, respawnLocation, isBedSpawn, isAnchorSpawn, false,
                RespawnReason.DEATH);
    }

    /** 真实 Paper 构造器 3/3：{@code (player, location, isBedSpawn, isAnchorSpawn,
     *  isMissingRespawnBlock, respawnReason)}。 */
    public PlayerRespawnEvent(final Player respawnPlayer, final Location respawnLocation,
                              final boolean isBedSpawn, final boolean isAnchorSpawn,
                              final boolean isMissingRespawnBlock,
                              final RespawnReason respawnReason) {
        this(respawnPlayer, respawnLocation, isBedSpawn, isAnchorSpawn, isMissingRespawnBlock,
                respawnReason, Collections.<RespawnFlag>emptySet(), false);
    }

    /**
     * 本实现完整构造器（真实 Paper 由 {@code PlayerList.respawn} 走
     * {@code AbstractRespawnEvent} 的等价参数组装）：额外携带重生标记集合与异步位。
     *
     * @param respawnPlayer     重生玩家
     * @param respawnLocation   初始重生落点
     * @param isBedSpawn        是否床重生
     * @param isAnchorSpawn     是否重生锚重生
     * @param missingRespawnBlock 重生方块是否缺失
     * @param respawnReason     重生原因
     * @param respawnFlags      重生标记集合（null = 空集）
     * @param async             是否异步
     */
    public PlayerRespawnEvent(final Player respawnPlayer, final Location respawnLocation,
                              final boolean isBedSpawn, final boolean isAnchorSpawn,
                              final boolean isMissingRespawnBlock,
                              final RespawnReason respawnReason,
                              final Set<RespawnFlag> respawnFlags, final boolean async) {
        super(respawnPlayer, async);
        this.respawnLocation = respawnLocation;
        this.bedSpawn = isBedSpawn;
        this.anchorSpawn = isAnchorSpawn;
        this.missingRespawnBlock = isMissingRespawnBlock;
        this.respawnReason = (respawnReason != null) ? respawnReason : RespawnReason.DEATH;
        this.respawnFlags = (respawnFlags != null && !respawnFlags.isEmpty())
                ? Collections.<RespawnFlag>unmodifiableSet(EnumSet.copyOf(respawnFlags))
                : Collections.<RespawnFlag>emptySet();
    }

    /** 重生落点（可被插件改写）。 */
    public Location getRespawnLocation() {
        return respawnLocation;
    }

    /** 改写重生落点（真实 Paper 同签名；宿主采用最后一次写回值）。 */
    public void setRespawnLocation(final Location respawnLocation) {
        this.respawnLocation = respawnLocation;
    }

    /** 是否床重生（真实 Paper 同签名）。 */
    public boolean isBedSpawn() {
        return bedSpawn;
    }

    /** 是否重生锚重生（真实 Paper 同签名）。 */
    public boolean isAnchorSpawn() {
        return anchorSpawn;
    }

    /** 重生方块是否缺失（真实 Paper 同签名）。 */
    public boolean isMissingRespawnBlock() {
        return missingRespawnBlock;
    }

    /** 重生原因（真实 Paper 同签名）。 */
    public RespawnReason getRespawnReason() {
        return respawnReason;
    }

    /** 重生标记集合（真实 Paper 同签名；不可变）。 */
    public Set<RespawnFlag> getRespawnFlags() {
        return respawnFlags;
    }

    @Override
    public HandlerList getHandlers() {
        return HANDLERS;
    }

    /** 静态入口（插件管理器按"注册类"取列表；真实 Bukkit 同签名同语义）。 */
    public static HandlerList getHandlerList() {
        return HANDLERS;
    }
}
