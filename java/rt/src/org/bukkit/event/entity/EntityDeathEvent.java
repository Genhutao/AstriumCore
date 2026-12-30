package org.bukkit.event.entity;

import java.util.ArrayList;
import java.util.List;

import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.event.Event;
import org.bukkit.inventory.ItemStack;

/**
 * 实体死亡事件（契约：{@code docs/contracts/entity-damage-v1.md}）。
 *
 * <p>实体血量归零后由宿主合成并派发，携带掉落物列表与掉落经验。
 */
public class EntityDeathEvent extends EntityEvent implements org.bukkit.event.Cancellable {
    /** 复活生命值（真实 Bukkit 默认 0 = 不复活）。 */
    private double reviveHealth = 0.0d;
    /** 是否播放死亡音效（真实 Bukkit 默认 true）。 */
    private boolean playDeathSound = true;
    /** 死亡音效音量（真实 Bukkit 默认 1.0）。 */
    private float deathSoundVolume = 1.0f;
    /** 死亡音效音调（真实 Bukkit 默认 1.0）。 */
    private float deathSoundPitch = 1.0f;
    /** 死亡音效（未携带时为 null）。 */
    private org.bukkit.Sound deathSound;
    /** 死亡音效类别（未携带时为 null）。 */
    private org.bukkit.SoundCategory deathSoundCategory;
    /** 伤害来源（简化构造器未携带时为 null）。 */
    private org.bukkit.damage.DamageSource damageSource;


    private final List<ItemStack> drops;
    private int droppedExp;

    public EntityDeathEvent(Entity entity) {
        this(entity, new ArrayList<ItemStack>());
    }

    public EntityDeathEvent(Entity entity, List<ItemStack> drops) {
        super(entity);
        this.drops = (drops != null) ? drops : new ArrayList<ItemStack>();
    }

    /** 真实 Paper 构造器 {@code (LivingEntity)}（插件按 Paper 编译时的链接面）。 */
    public EntityDeathEvent(LivingEntity entity) {
        this((Entity) entity, new ArrayList<ItemStack>());
    }

    /** 真实 Paper 构造器 {@code (LivingEntity, List<ItemStack>)}。 */
    public EntityDeathEvent(LivingEntity entity, List<ItemStack> drops) {
        this((Entity) entity, drops);
    }

    public EntityDeathEvent(LivingEntity entity, org.bukkit.damage.DamageSource source,
                            List<ItemStack> drops) {
        this(entity, source, drops, 0);
    }

    public EntityDeathEvent(LivingEntity entity, org.bukkit.damage.DamageSource source,
                            List<ItemStack> drops, int droppedExp) {
        this(entity, drops);
        this.damageSource = source;
        this.droppedExp = droppedExp;
    }

    /**
     * 死亡的实体（真实 Paper 的协变返回类型是 {@link LivingEntity}）。
     *
     * <p>本运行时实体层 {@code McEntity} 只实现 {@link Entity}（LivingEntity 完整实现属
     * 实体子系统后续工作），故这里对非 LivingEntity 句柄返回一个
     * <b>委托代理适配器</b>（实现 LivingEntity 接口、按方法名/参数委托到原实体；
     * 原实体没有的方法抛 {@link UnsupportedOperationException}，不伪造返回值）。
     * javac 会为协变覆盖自动生成 {@code Entity getEntity()} bridge，因此两种调用描述符
     * 都能真实链接。
     */
    @Override
    public LivingEntity getEntity() {
        return adaptToLiving(super.entity);
    }

    /** 掉落物列表（可变，监听器可增删）。 */
    public List<ItemStack> getDrops() {
        return drops;
    }

    /** 掉落经验值。 */
    public int getDroppedExp() {
        return droppedExp;
    }

    /** 设置掉落经验值。 */
    public void setDroppedExp(int droppedExp) {
        this.droppedExp = droppedExp;
    }









    // ==== 以下为 B1（task-114）补齐的 API 面：由 paper-api javap 对比生成，只增不改 ====
    public  org.bukkit.damage.DamageSource getDamageSource() {
        if (damageSource == null) {
            throw new UnsupportedOperationException(
                    "not implemented: EntityDeathEvent.getDamageSource"
                            + "（缺 DamageSource：事件由宿主以简化构造器合成，未携带伤害来源）");
        }
        return damageSource;
    }
    public  double getReviveHealth() {
        return reviveHealth;
    }
    public  void setReviveHealth(double p0) throws java.lang.IllegalArgumentException {
        if (!Double.isFinite(p0) || p0 < 0.0d
                || (entity instanceof LivingEntity living
                    && (p0 == 0.0d || p0 > living.getMaxHealth()))) {
            throw new IllegalArgumentException("reviveHealth must be finite and within max health");
        }
        this.reviveHealth = p0;
    }
    public  boolean shouldPlayDeathSound() {
        return playDeathSound;
    }
    public  void setShouldPlayDeathSound(boolean p0) {
        this.playDeathSound = p0;
    }
    public  org.bukkit.Sound getDeathSound() {
        return deathSound;
    }
    public  void setDeathSound(org.bukkit.Sound p0) {
        this.deathSound = p0;
    }
    public  org.bukkit.SoundCategory getDeathSoundCategory() {
        return deathSoundCategory;
    }
    public  void setDeathSoundCategory(org.bukkit.SoundCategory p0) {
        this.deathSoundCategory = p0;
    }
    public  float getDeathSoundVolume() {
        return deathSoundVolume;
    }
    public  void setDeathSoundVolume(float p0) {
        this.deathSoundVolume = p0;
    }
    public  float getDeathSoundPitch() {
        return deathSoundPitch;
    }
    public  void setDeathSoundPitch(float p0) {
        this.deathSoundPitch = p0;
    }
    private static final org.bukkit.event.HandlerList HANDLERS =
            new org.bukkit.event.HandlerList();

    /** 本事件的真实 HandlerList（真实 Bukkit：每个事件类一个静态单例）。 */
    public org.bukkit.event.HandlerList getHandlers() {
        return HANDLERS;
    }

    /** 静态入口（插件管理器按"注册类"取列表；真实 Bukkit 同签名同语义）。 */
    public static org.bukkit.event.HandlerList getHandlerList() {
        return HANDLERS;
    }
    /** Entity → LivingEntity 委托代理（原实体已是 LivingEntity 时直接返回）。 */
    private static LivingEntity adaptToLiving(final Entity raw) {
        if (raw == null || raw instanceof LivingEntity) {
            return (LivingEntity) raw;
        }
        final java.lang.reflect.InvocationHandler handler =
                new java.lang.reflect.InvocationHandler() {
                    @Override
                    public Object invoke(final Object proxy, final java.lang.reflect.Method method,
                                         final Object[] args) throws Throwable {
                        switch (method.getName()) {
                            case "equals":
                                return Boolean.valueOf(proxy == args[0]);
                            case "hashCode":
                                return Integer.valueOf(System.identityHashCode(proxy));
                            case "toString":
                                return raw.toString() + " (LivingEntity adapter)";
                            default:
                                break;
                        }
                        try {
                            final java.lang.reflect.Method target = raw.getClass()
                                    .getMethod(method.getName(), method.getParameterTypes());
                            return target.invoke(raw, args);
                        } catch (NoSuchMethodException missing) {
                            throw new UnsupportedOperationException(
                                    "LivingEntity adapter: " + raw.getClass().getSimpleName()
                                            + " 未实现 " + method.getName()
                                            + "（McEntity 只实现 Entity；完整 LivingEntity 实现"
                                            + "属实体子系统后续工作）", missing);
                        } catch (java.lang.reflect.InvocationTargetException ite) {
                            throw (ite.getCause() != null) ? ite.getCause() : ite;
                        }
                    }
                };
        return (LivingEntity) java.lang.reflect.Proxy.newProxyInstance(
                EntityDeathEvent.class.getClassLoader(),
                new Class<?>[] {LivingEntity.class}, handler);
    }

    public  org.bukkit.entity.EntityType getEntityType() {
        // 真实数据源：事件携带的实体自身的 getType()（null 实体 = 无类型，返回 null，不伪造）。
        return (entity != null) ? entity.getType() : null;
    }

}
