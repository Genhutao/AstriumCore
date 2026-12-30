package org.bukkit.event.player;

import org.bukkit.Location;
import org.bukkit.entity.Player;
import org.bukkit.event.Cancellable;
import org.bukkit.event.HandlerList;

/**
 * 玩家移动事件（真实 Paper API {@code PlayerMoveEvent}，签名逐字来自 {@code javap}）。
 *
 * <p>事件源：C++ 连接线程接受一个 serverbound Move Player 包后调用
 * {@code com.mcchajian.rt.player.PlayerRegistry.onMove}（JNI upcall）；本运行时在
 * <b>该移动包的处理路径上同步派发</b>（{@code PlayerEventDispatcher.dispatchMove}），
 * 与 CraftBukkit {@code ServerGamePacketListenerImpl#handleMovePlayer} 一致 ——
 * 正常路径每移动包一次移动事件。
 *
 * <p>语义（对齐 CraftBukkit）：{@code from}/{@code to} 为不可为 null 的
 * {@link Location}（同一世界）；{@code setTo}/{@code setFrom} 传 null 抛
 * {@link IllegalArgumentException}；{@code setCancelled(true)} → 服务端不采纳"新位置"：
 * 实体池坐标回滚到 {@code from}，C++ 侧回退服务端位置并向客户端下发
 * {@code Teleport Entity(0x7B)} 回拉（客户端不再漂移）。
 */
public class PlayerMoveEvent extends PlayerEvent implements Cancellable {

    private static final HandlerList HANDLERS = new HandlerList();

    private Location from;
    private Location to;
    private boolean cancelled;

    public PlayerMoveEvent(final Player player, final Location from, final Location to) {
        super(player);
        this.from = from;
        this.to = to;
    }

    /** 移动前位置。 */
    public Location getFrom() {
        return from;
    }

    /**
     * 设置移动前位置。
     *
     * @throws IllegalArgumentException location 为 null（真实 Bukkit 行为）
     */
    public void setFrom(final Location from) {
        validateLocation(from);
        this.from = from;
    }

    /** 移动后位置。 */
    public Location getTo() {
        return to;
    }

    /**
     * 设置移动后位置。
     *
     * @throws IllegalArgumentException location 为 null（真实 Bukkit 行为）
     */
    public void setTo(final Location to) {
        validateLocation(to);
        this.to = to;
    }

    /** Bukkit includes a world change even at identical coordinates. */
    public boolean hasChangedPosition() {
        return hasExplicitlyChangedPosition() || changedWorld();
    }

    private boolean changedWorld() {
        return from != null && to != null && !java.util.Objects.equals(from.getWorld(), to.getWorld());
    }

    /** 是否显式改变位置（真实 Bukkit：非零位移）。 */
    public boolean hasExplicitlyChangedPosition() {
        return from != null && to != null
                && (from.getX() != to.getX() || from.getY() != to.getY()
                    || from.getZ() != to.getZ());
    }

    public boolean hasChangedBlock() {
        return hasExplicitlyChangedBlock() || changedWorld();
    }

    public boolean hasExplicitlyChangedBlock() {
        return from != null && to != null
                && (from.getBlockX() != to.getBlockX()
                    || from.getBlockY() != to.getBlockY()
                    || from.getBlockZ() != to.getBlockZ());
    }

    /** 朝向（yaw/pitch）是否改变。 */
    public boolean hasChangedOrientation() {
        return from != null && to != null
                && (from.getYaw() != to.getYaw() || from.getPitch() != to.getPitch());
    }

    @Override
    public boolean isCancelled() {
        return cancelled;
    }

    @Override
    public void setCancelled(final boolean cancel) {
        this.cancelled = cancel;
    }

    private static void validateLocation(final Location location) {
        if (location == null || location.getWorld() == null) {
            throw new IllegalArgumentException("Location and world cannot be null");
        }
    }

    /** 本事件的真实 HandlerList。 */
    public HandlerList getHandlers() {
        return HANDLERS;
    }

    /** 静态入口。 */
    public static HandlerList getHandlerList() {
        return HANDLERS;
    }
}
