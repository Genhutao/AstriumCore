package net.minecraftforge.event.level;

import net.minecraftforge.eventbus.api.Event;

/**
 * 方块事件基类（真实 Forge 类名 {@code net.minecraftforge.event.level.BlockEvent}）。
 *
 * <p>真实字段是 {@code LevelAccessor level} + {@code BlockPos pos} + {@code BlockState state}。
 * 本实现无 NMS 影子类，{@code getLevel()} 以 {@code Object} 承载宿主世界句柄，
 * {@code getPos()} 返回等价的 {@link Pos}（不伪造 {@code net.minecraft.core.BlockPos} 类型），
 * 方块状态沿用本运行时 0..N 的 state id。</p>
 */
public class BlockEvent extends Event {

    /** 方块坐标（真实 {@code net.minecraft.core.BlockPos} 的等价只读表示）。 */
    public static final class Pos {

        public final int x;
        public final int y;
        public final int z;

        public Pos(final int x, final int y, final int z) {
            this.x = x;
            this.y = y;
            this.z = z;
        }

        @Override
        public String toString() {
            return "(" + x + "," + y + "," + z + ")";
        }
    }

    private final Object level;
    private final String levelName;
    private final Pos pos;
    private final int state;

    public BlockEvent(final Object level, final int x, final int y, final int z, final int state) {
        this(level, null, x, y, z, state);
    }

    public BlockEvent(final Object level, final String levelName,
                      final int x, final int y, final int z, final int state) {
        this.level = level;
        this.levelName = (levelName != null) ? levelName : nameOf(level);
        this.pos = new Pos(x, y, z);
        this.state = state;
    }

    /** 方块所在世界（见类注释的诚实边界）。 */
    public Object getLevel() {
        return level;
    }

    /** 世界名（本实现扩展；真实数据来自宿主世界句柄）。 */
    public String getLevelName() {
        return levelName;
    }

    /** 方块坐标（真实 Forge 返回 BlockPos；这里是等价 {@link Pos}）。 */
    public Pos getPos() {
        return pos;
    }

    /** 方块状态 id（本运行的 0..N state 编码）。 */
    public int getState() {
        return state;
    }

    @Override
    public String toString() {
        return getClass().getSimpleName() + "{level=" + levelName + ", pos=" + pos
                + ", state=" + state + "}";
    }

    private static String nameOf(final Object level) {
        if (level instanceof org.bukkit.World) {
            final String name = ((org.bukkit.World) level).getName();
            return (name != null) ? name : "unknown";
        }
        return (level != null) ? String.valueOf(level) : "null";
    }

    /**
     * 方块破坏事件（真实 Forge：{@code BlockEvent.BreakEvent}，<b>可取消</b>）。
     *
     * <p>取消语义与 Bukkit 的 {@code BlockBreakEvent} 一致：宿主收到 {@code isCanceled()}
     * 即回滚本次破坏（A-7 走 C++ 静默写，不直写权威段）。</p>
     */
    public static class BreakEvent extends BlockEvent {

        private final Object player;
        private final String username;
        private int expToDrop;

        public BreakEvent(final Object level, final int x, final int y, final int z,
                          final int state, final Object player, final String username) {
            super(level, x, y, z, state);
            this.player = player;
            this.username = (username != null) ? username : "unknown";
        }

        /** 破坏方（网络破块 = 真实 McPlayer；store 写入 = null，不伪造身份）。 */
        public Object getPlayer() {
            return player;
        }

        /** 破坏方用户名（本实现扩展）。 */
        public String getUsername() {
            return username;
        }

        /** 真实 Forge 同签名：破坏掉落的经验值（v1 保留字段，不改经验模型）。 */
        public int getExpToDrop() {
            return expToDrop;
        }

        public void setExpToDrop(final int expToDrop) {
            this.expToDrop = expToDrop;
        }

        @Override
        public boolean isCancelable() {
            return true;
        }

        @Override
        public String toString() {
            return super.toString() + "{player=" + username + ", expired=" + expToDrop + "}";
        }
    }

    /**
     * 实体放置方块事件（真实 Forge：{@code BlockEvent.EntityPlaceEvent}，<b>可取消</b>）。
     */
    public static class EntityPlaceEvent extends BlockEvent {

        private final Object entity;
        private final String username;
        private final int replacedState;

        public EntityPlaceEvent(final Object level, final int x, final int y, final int z,
                                final int placedState, final int replacedState,
                                final Object entity, final String username) {
            super(level, x, y, z, placedState);
            this.entity = entity;
            this.username = (username != null) ? username : "unknown";
            this.replacedState = replacedState;
        }

        /** 放置方实体（真实 McPlayer；未知则 null，不伪造）。 */
        public Object getEntity() {
            return entity;
        }

        /** 放置方用户名（本实现扩展）。 */
        public String getUsername() {
            return username;
        }

        /** 放置前的方块状态快照（真实 Forge 用 BlockSnapshot；这里用 state id）。 */
        public int getReplacedState() {
            return replacedState;
        }

        @Override
        public boolean isCancelable() {
            return true;
        }

        @Override
        public String toString() {
            return super.toString() + "{entity=" + username
                    + ", replaced=" + replacedState + "}";
        }
    }
}
