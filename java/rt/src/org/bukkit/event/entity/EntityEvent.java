package org.bukkit.event.entity;

import org.bukkit.entity.Entity;
import org.bukkit.event.Event;

/**
 * 实体相关事件基类（真实 Paper API {@code EntityEvent}，签名逐字来自 {@code javap}：
 * {@code protected EntityEvent(Entity)} + {@code public Entity getEntity()}）。
 *
 * <p>手写原因：{@link EntityDeathEvent} 在真实 Paper 里用 {@code @Override
 * public LivingEntity getEntity()} 协变覆盖本类的 {@code Entity getEntity()}；
 * 只有让 {@code EntityDeathEvent extends EntityEvent} 并由 javac 生成协变 bridge
 * 方法，插件按 Paper 编译的两种调用描述符（{@code ()LLivingEntity;} 与
 * {@code ()LEntity;}）才能同时链接成功。
 */
public abstract class EntityEvent extends Event {

    /** 事件涉及的实体（真实 Bukkit 字段）。 */
    protected Entity entity;

    protected EntityEvent(final Entity what) {
        this.entity = what;
    }

    public org.bukkit.entity.EntityType getEntityType() {
        return entity == null ? null : entity.getType();
    }

    /** 事件涉及的实体。 */
    public Entity getEntity() {
        return entity;
    }
}
