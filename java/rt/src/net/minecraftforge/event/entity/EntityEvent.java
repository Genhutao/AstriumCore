package net.minecraftforge.event.entity;

import net.minecraftforge.eventbus.api.Event;

/**
 * 实体事件基类（真实 Forge 类名 {@code net.minecraftforge.event.entity.EntityEvent}）。
 *
 * <p><b>诚实边界</b>：真实 Forge 的 {@code getEntity()} 返回
 * {@code net.minecraft.world.entity.Entity}；本实现只覆盖 Forge/NeoForge API 层，
 * <b>没有</b>生成 NMS 影子类，因此这里以 {@code Object} 承载宿主句柄
 * （{@code com.mcchajian.rt.bukkit.McPlayer} / {@code McEntity}）。不伪造类型身份，
 * 也不静默返回 null。</p>
 */
public class EntityEvent extends Event {

    private final Object entity;
    private final String entityName;

    public EntityEvent(final Object entity) {
        this(entity, nameOf(entity));
    }

    public EntityEvent(final Object entity, final String entityName) {
        this.entity = entity;
        this.entityName = (entityName != null) ? entityName : nameOf(entity);
    }

    /** 事件涉及的实体（见类注释的诚实边界）。 */
    public Object getEntity() {
        return entity;
    }

    /** 实体名（本实现扩展：便于无 NMS 影子时的诊断/日志）。 */
    public String getEntityName() {
        return entityName;
    }

    @Override
    public String toString() {
        return getClass().getSimpleName() + "{entity=" + entityName + "}";
    }

    private static String nameOf(final Object entity) {
        if (entity == null) {
            return "null";
        }
        if (entity instanceof org.bukkit.entity.Entity) {
            final String name = ((org.bukkit.entity.Entity) entity).getName();
            return (name != null) ? name : String.valueOf(entity);
        }
        return String.valueOf(entity);
    }
}
