package org.bukkit.event.player;

import java.util.Set;
import org.bukkit.Location;
import org.bukkit.entity.Player;
import org.bukkit.event.HandlerList;
import io.papermc.paper.event.player.AbstractRespawnEvent;

/** Sent on the host tick before player state and the client position are reset. */
public class PlayerRespawnEvent extends AbstractRespawnEvent {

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

    /** 真实 Paper 构造器 1/3：{@code (player, location, isBedSpawn)}。 */
    public PlayerRespawnEvent(final Player respawnPlayer, final Location respawnLocation,
                              final boolean isBedSpawn) {
        this(respawnPlayer, respawnLocation, isBedSpawn, false, false, RespawnReason.PLUGIN);
    }

    /** 真实 Paper 构造器 2/3：{@code (player, location, isBedSpawn, isAnchorSpawn)}。 */
    public PlayerRespawnEvent(final Player respawnPlayer, final Location respawnLocation,
                              final boolean isBedSpawn, final boolean isAnchorSpawn) {
        this(respawnPlayer, respawnLocation, isBedSpawn, isAnchorSpawn, false,
                RespawnReason.PLUGIN);
    }

    /** 真实 Paper 构造器 3/3：{@code (player, location, isBedSpawn, isAnchorSpawn,
     *  isMissingRespawnBlock, respawnReason)}。 */
    public PlayerRespawnEvent(final Player respawnPlayer, final Location respawnLocation,
                              final boolean isBedSpawn, final boolean isAnchorSpawn,
                              final boolean isMissingRespawnBlock,
                              final RespawnReason respawnReason) {
        super(respawnPlayer, respawnLocation, isBedSpawn, isAnchorSpawn, isMissingRespawnBlock,
                respawnReason);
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
        super(respawnPlayer, respawnLocation, isBedSpawn, isAnchorSpawn, isMissingRespawnBlock,
                respawnReason, respawnFlags, async);
    }

    public void setRespawnLocation(final Location location) {
        if (location == null || location.getWorld() == null) {
            throw new IllegalArgumentException("Respawn location and world must be present");
        }
        this.respawnLocation = location.clone();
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
