package net.minecraftforge.event.entity.living;

import net.minecraftforge.event.entity.EntityEvent;

/**
 * 生物事件基类（真实 Forge 类名 {@code net.minecraftforge.event.entity.living.LivingEvent}）。
 *
 * <p>真实继承链：{@code LivingEvent extends EntityEvent}；{@code getEntity()} 返回
 * {@code LivingEntity}。本实现无 NMS 影子类，{@code getEntity()} 以 {@code Object}
 * 承载真实宿主句柄，不伪造类型身份。</p>
 */
public class LivingEvent extends EntityEvent {

    private final Object living;
    private final String entityName;

    public LivingEvent(final Object living) {
        this(living, null);
    }

    public LivingEvent(final Object living, final String entityName) {
        super(living, entityName);
        this.living = living;
        this.entityName = getEntityName();
    }

    @Override
    public Object getEntity() {
        return living;
    }

    /** 生物名（本实现扩展；真实数据来自宿主句柄）。 */
    public String getEntityName() {
        return entityName;
    }
}
