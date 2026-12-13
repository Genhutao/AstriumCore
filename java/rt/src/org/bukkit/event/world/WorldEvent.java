package org.bukkit.event.world;

import org.bukkit.World;
import org.bukkit.event.Event;

/**
 * 世界相关事件基类（真实 Paper API {@code WorldEvent}，签名逐字来自 {@code javap}）。
 *
 * <p>真实 Paper 的字段是 {@code protected final World world}，构造器
 * {@code protected WorldEvent(World)} / {@code protected WorldEvent(World, boolean async)}；
 * 本手写类忠实复刻。生成壳的 {@code WorldEvent()} 无参构造器（隐式调用已 throw 的
 * super）不再存在——所有具体世界事件都必须经本类构造（这是真实 Bukkit 的继承约束）。
 */
public abstract class WorldEvent extends Event {

    /** 事件涉及的世界（真实 Bukkit：final）。 */
    protected final World world;

    protected WorldEvent(final World world) {
        this(world, false);
    }

    protected WorldEvent(final World world, final boolean async) {
        super(async);
        this.world = world;
    }

    /** 事件涉及的世界。 */
    public World getWorld() {
        return world;
    }
}
