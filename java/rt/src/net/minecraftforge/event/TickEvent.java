package net.minecraftforge.event;

import net.minecraftforge.eventbus.api.Event;

/**
 * Tick 事件基类（真实 Forge 类名 {@code net.minecraftforge.event.TickEvent}）。
 *
 * <p>真实语义：{@code public final Phase phase}（{@code START}/{@code END}），
 * 不可取消、无 result；子类 {@code ServerTickEvent} 每个服务端 tick 各派发一次。
 * 本实现的派发点与宿主 tick 同一处（{@code Bootstrap.onTick}），并且
 * <b>只在游戏总线存在该类型订阅者时才构造/派发</b>，绝无"每 tick 无条件 post"。</p>
 */
public abstract class TickEvent extends Event {

    /** Tick 阶段（真实 Forge 同 enum）。 */
    public enum Phase {
        START,
        END
    }

    /** 当前阶段（真实 Forge 为 public final）。 */
    public final Phase phase;

    private final long tick;

    protected TickEvent(final Phase phase, final long tick) {
        this.phase = phase;
        this.tick = tick;
    }

    /** 宿主 tick 序号（本实现扩展：便于监听器记录时间轴）。 */
    public long getTick() {
        return tick;
    }

    @Override
    public String toString() {
        return getClass().getSimpleName() + "{phase=" + phase + ", tick=" + tick + "}";
    }

    /** 服务端 tick 事件（真实 Forge：{@code TickEvent.ServerTickEvent}）。 */
    public static class ServerTickEvent extends TickEvent {

        private final Object server;
        private final String serverName;

        public ServerTickEvent(final Phase phase, final long tick) {
            this(phase, tick, null, null);
        }

        public ServerTickEvent(final Phase phase, final long tick,
                               final Object server, final String serverName) {
            super(phase, tick);
            this.server = server;
            this.serverName = (serverName != null) ? serverName : "mcchajian";
        }

        /** 服务端句柄（见真实边界：无 NMS 影子，Object 承载）。 */
        public Object getServer() {
            return server;
        }

        /** 服务端名（本实现扩展）。 */
        public String getServerName() {
            return serverName;
        }

        @Override
        public String toString() {
            return super.toString() + "{server=" + serverName + "}";
        }
    }
}
