package net.minecraftforge.event.level;

import net.minecraftforge.eventbus.api.Event;

/**
 * 世界事件基类（真实 Forge 类名 {@code net.minecraftforge.event.level.LevelEvent}）。
 *
 * <p>真实字段是 {@code LevelAccessor level}；本实现无 NMS 影子类，
 * {@code getLevel()} 以 {@code Object} 承载宿主世界句柄（{@code McWorld}），
 * {@code getLevelName()} 提供真实世界名。</p>
 */
public class LevelEvent extends Event {

    private final Object level;
    private final String levelName;

    public LevelEvent(final Object level) {
        this(level, null);
    }

    public LevelEvent(final Object level, final String levelName) {
        this.level = level;
        this.levelName = (levelName != null) ? levelName : nameOf(level);
    }

    /** 世界（见类注释的诚实边界）。 */
    public Object getLevel() {
        return level;
    }

    /** 世界名（本实现扩展；真实数据来自宿主世界句柄）。 */
    public String getLevelName() {
        return levelName;
    }

    @Override
    public String toString() {
        return getClass().getSimpleName() + "{level=" + levelName + "}";
    }

    private static String nameOf(final Object level) {
        if (level instanceof org.bukkit.World) {
            final String name = ((org.bukkit.World) level).getName();
            return (name != null) ? name : "unknown";
        }
        return (level != null) ? String.valueOf(level) : "null";
    }

    /**
     * 世界加载完成（真实 Forge：{@code LevelEvent.Load}）。
     *
     * <p>宿主在世界数据真正就绪后派发一次（与 Bukkit {@code WorldLoadEvent} 同一事件源；
     * 无 Forge 订阅者时零成本跳过）。</p>
     */
    public static class Load extends LevelEvent {

        public Load(final Object level) {
            super(level);
        }

        public Load(final Object level, final String levelName) {
            super(level, levelName);
        }
    }
}
