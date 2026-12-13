package net.minecraftforge.event.entity.living;

/**
 * 生物受到伤害事件（真实 Forge 类名
 * {@code net.minecraftforge.event.entity.living.LivingDamageEvent}）。
 *
 * <p>真实语义：{@code LivingDamageEvent} <b>不可取消</b>（可取消的是
 * {@code LivingHurtEvent}，不在本实现面内）；{@code getAmount()} / {@code setAmount(float)}
 * 允许监听器在伤害结算前读取/观察数值。本实现如实对齐这两点。</p>
 *
 * <p><b>诚实边界</b>：真实 {@code getSource()} 返回
 * {@code net.minecraft.world.damagesource.DamageSource}；本实现无 NMS 影子类，
 * 以 {@code Object} 承载宿主来源句柄 + {@code getSourceName()} 提供真实可读名。</p>
 */
public class LivingDamageEvent extends LivingEvent {

    private final Object source;
    private final String sourceName;
    private float amount;

    public LivingDamageEvent(final Object entity, final String entityName, final float amount) {
        this(entity, entityName, amount, null, null);
    }

    public LivingDamageEvent(final Object entity, final String entityName, final float amount,
                             final Object source, final String sourceName) {
        super(entity, entityName);
        this.amount = amount;
        this.source = source;
        this.sourceName = (sourceName != null) ? sourceName : "unknown";
    }

    /** 伤害来源（见类注释的诚实边界）。 */
    public Object getSource() {
        return source;
    }

    /** 伤害来源可读名（本实现扩展；真实数据来自宿主攻击者句柄）。 */
    public String getSourceName() {
        return sourceName;
    }

    /** 伤害数值（真实 Forge 同签名）。 */
    public float getAmount() {
        return amount;
    }

    /** 修改伤害数值（真实 Forge 同签名）。 */
    public void setAmount(final float amount) {
        this.amount = amount;
    }

    @Override
    public String toString() {
        return getClass().getSimpleName() + "{entity=" + getEntityName()
                + ", source=" + sourceName + ", amount=" + amount + "}";
    }
}
