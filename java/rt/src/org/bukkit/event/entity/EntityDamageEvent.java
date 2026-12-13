package org.bukkit.event.entity;

import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.event.Cancellable;
import org.bukkit.event.Event;

/**
 * 实体受到伤害事件（契约：{@code docs/contracts/entity-damage-v1.md}）。
 *
 * <p>v1 只保留伤害来源、原始伤害与最终伤害；监听器可通过 {@link #setCancelled(boolean)}
 * 取消本次伤害，宿主据此决定是否扣血。本类为手写实现，{@code DamageCause} 生成壳中的
 * 内部枚举也随之被跳过，因此在这里内联一份同名同结构的枚举。
 */
public class EntityDamageEvent extends Event implements Cancellable {
    /** 伤害来源（简化构造器未携带时为 null）。 */
    private org.bukkit.damage.DamageSource damageSource;


    /** 伤害原因。取值与生成壳的内部枚举一致（v1 仅需最小子集）。 */
    public enum DamageCause {
        CUSTOM,
        ENTITY_ATTACK,
        VOID,
        SUICIDE,
        CONTACT,
        ENTITY_SWEEP_ATTACK,
        // ==== B1（task-114）补齐 paper-api 的全部枚举常量（只增不改，保持既有 ordinal 稳定）====
        KILL,
        WORLD_BORDER,
        PROJECTILE,
        SUFFOCATION,
        FALL,
        FIRE,
        FIRE_TICK,
        MELTING,
        LAVA,
        DROWNING,
        BLOCK_EXPLOSION,
        ENTITY_EXPLOSION,
        LIGHTNING,
        STARVATION,
        POISON,
        MAGIC,
        WITHER,
        FALLING_BLOCK,
        THORNS,
        DRAGON_BREATH,
        FLY_INTO_WALL,
        HOT_FLOOR,
        CAMPFIRE,
        CRAMMING,
        DRYOUT,
        FREEZE,
        SONIC_BOOM
    }

    /**
     * 伤害修正项（真实 Bukkit API 的 {@code EntityDamageEvent.DamageModifier}）。
     *
     * <p>B1（task-114）补齐：按 paper-api 的 {@code javap} 常量集合声明；v1 只保存
     * BASE 伤害，其余修正项的值恒为 0（真实类在简化构造器下也是这样初始化的）。
     */
    public enum DamageModifier {
        BASE,
        INVULNERABILITY_REDUCTION,
        FREEZING,
        HARD_HAT,
        BLOCKING,
        ARMOR,
        RESISTANCE,
        MAGIC,
        ABSORPTION
    }

    private final Entity entity;
    private final Entity causingEntity;
    private final DamageCause cause;
    private double amount;

    /** 简化构造器（无攻击者上下文；真实伤害来源按 cause 最小重建）。 */
    public EntityDamageEvent(Entity entity, DamageCause cause, double amount) {
        this(entity, cause, amount, null);
    }

    /**
     * 带攻击者上下文的真实构造器（宿主真实伤害路径使用）。
     *
     * @param entity        受害者（真实 McPlayer）
     * @param cause         伤害原因
     * @param amount        伤害值
     * @param causingEntity 攻击者（可为 null = 未知来源，不伪造）
     */
    public EntityDamageEvent(Entity entity, DamageCause cause, double amount,
                             Entity causingEntity) {
        this.entity = entity;
        this.cause = cause;
        this.amount = amount;
        this.causingEntity = causingEntity;
    }

    /** 受伤实体。 */
    public Entity getEntity() {
        return entity;
    }

    /** 原始伤害值。 */
    public double getAmount() {
        return amount;
    }

    /**
     * 最终伤害值。v1 没有实现伤害修正项，返回的即当前伤害值。
     */
    public double getFinalDamage() {
        return amount;
    }

    /** 修改本次伤害值。 */
    public void setDamage(double damage) {
        this.amount = damage;
    }

    /** 伤害原因。 */
    public DamageCause getCause() {
        return cause;
    }









    // ==== 以下为 B1（task-114）补齐的 API 面：由 paper-api javap 对比生成，只增不改 ====
    public  double getOriginalDamage(org.bukkit.event.entity.EntityDamageEvent.DamageModifier p0) throws java.lang.IllegalArgumentException {
        if (p0 == null) {
            throw new IllegalArgumentException("modifier == null");
        }
        if (p0 == DamageModifier.BASE) {
            return amount;
        }
        return 0.0d;
    }
    public  void setDamage(org.bukkit.event.entity.EntityDamageEvent.DamageModifier p0, double p1) throws java.lang.IllegalArgumentException, java.lang.UnsupportedOperationException {
        if (p0 == null) {
            throw new IllegalArgumentException("modifier == null");
        }
        if (p0 == DamageModifier.BASE) {
            setDamage(p1);
            return;
        }
        throw new UnsupportedOperationException(
                "not implemented: EntityDamageEvent.setDamage(DamageModifier,double)"
                        + "（缺伤害修正项：v1 只保存 BASE 伤害值）");
    }
    public  double getDamage(org.bukkit.event.entity.EntityDamageEvent.DamageModifier p0) throws java.lang.IllegalArgumentException {
        if (p0 == null) {
            throw new IllegalArgumentException("modifier == null");
        }
        if (p0 == DamageModifier.BASE) {
            return amount;
        }
        return 0.0d;
    }
    public  boolean isApplicable(org.bukkit.event.entity.EntityDamageEvent.DamageModifier p0) throws java.lang.IllegalArgumentException {
        return p0 != null;
    }
    /**
     * 本事件的伤害值（真实 Bukkit 同签名）。
     *
     * <p>审计 C-7 修复：事件本来就携带 {@code amount}（构造器入参，{@link #getFinalDamage()}
     * 也是同一份数据），因此直接返回它，不再抛
     * {@code UnsupportedOperationException}（旧实现会让真实伤害回调抛 EventException）。</p>
     */
    public double getDamage() {
        return amount;
    }

    /**
     * 本次伤害的来源（真实 Bukkit 同签名；<b>永不为 null、永不抛 UOE</b>）。
     *
     * <p>真实来源 = 宿主伤害路径携带的 {@code causingEntity}（攻击者 McPlayer）；
     * 简化构造器（攻击者未知）时按 {@link DamageCause} 映射到 vanilla
     * {@link org.bukkit.damage.DamageType} 重建一个最小
     * {@link org.bukkit.damage.DamageSource}（不含未观测的修正项，见引用实现
     * {@code SimpleDamageSource} 的诚实边界）。</p>
     */
    public org.bukkit.damage.DamageSource getDamageSource() {
        org.bukkit.damage.DamageSource source = damageSource;
        if (source == null) {
            source = buildDamageSource();
            damageSource = source;
        }
        return source;
    }

    private org.bukkit.damage.DamageSource buildDamageSource() {
        final org.bukkit.damage.DamageType type = damageTypeOf(cause, causingEntity);
        final org.bukkit.Location victimLocation;
        try {
            victimLocation = (entity != null) ? entity.getLocation() : null;
        } catch (Throwable unavailable) {
            // 纯 JVM 场景下实体可能没有真实位置源：不伪造坐标。
            return new SimpleDamageSource(type, causingEntity, causingEntity, null, null, false);
        }
        return new SimpleDamageSource(type, causingEntity, causingEntity, victimLocation,
                victimLocation, false);
    }

    /** {@link DamageCause} → vanilla {@link org.bukkit.damage.DamageType}（最小真实映射）。 */
    private static org.bukkit.damage.DamageType damageTypeOf(final DamageCause cause,
                                                             final Entity causingEntity) {
        if (cause == null) {
            return org.bukkit.damage.DamageType.GENERIC;
        }
        switch (cause) {
            case ENTITY_ATTACK:
                return (causingEntity instanceof Player)
                        ? org.bukkit.damage.DamageType.PLAYER_ATTACK
                        : org.bukkit.damage.DamageType.MOB_ATTACK;
            case ENTITY_SWEEP_ATTACK:
                return org.bukkit.damage.DamageType.PLAYER_ATTACK;
            case PROJECTILE:
                return org.bukkit.damage.DamageType.ARROW;
            case VOID:
                return org.bukkit.damage.DamageType.OUT_OF_WORLD;
            case FALL:
                return org.bukkit.damage.DamageType.FALL;
            case FIRE:
            case FIRE_TICK:
                return org.bukkit.damage.DamageType.IN_FIRE;
            case LAVA:
                return org.bukkit.damage.DamageType.LAVA;
            case DROWNING:
                return org.bukkit.damage.DamageType.DROWN;
            case BLOCK_EXPLOSION:
            case ENTITY_EXPLOSION:
                return org.bukkit.damage.DamageType.EXPLOSION;
            case LIGHTNING:
                return org.bukkit.damage.DamageType.LIGHTNING_BOLT;
            case STARVATION:
                return org.bukkit.damage.DamageType.STARVE;
            case POISON:
                return org.bukkit.damage.DamageType.MAGIC;
            case MAGIC:
                return org.bukkit.damage.DamageType.MAGIC;
            case WITHER:
                return org.bukkit.damage.DamageType.WITHER;
            case FALLING_BLOCK:
                return org.bukkit.damage.DamageType.FALLING_BLOCK;
            case THORNS:
                return org.bukkit.damage.DamageType.THORNS;
            case DRAGON_BREATH:
                return org.bukkit.damage.DamageType.DRAGON_BREATH;
            case FLY_INTO_WALL:
                return org.bukkit.damage.DamageType.FLY_INTO_WALL;
            case HOT_FLOOR:
                return org.bukkit.damage.DamageType.HOT_FLOOR;
            case CAMPFIRE:
                return org.bukkit.damage.DamageType.CAMPFIRE;
            case CRAMMING:
                return org.bukkit.damage.DamageType.CRAMMING;
            case DRYOUT:
                return org.bukkit.damage.DamageType.DRY_OUT;
            case FREEZE:
                return org.bukkit.damage.DamageType.FREEZE;
            case SONIC_BOOM:
                return org.bukkit.damage.DamageType.SONIC_BOOM;
            case WORLD_BORDER:
                return org.bukkit.damage.DamageType.OUTSIDE_BORDER;
            case SUICIDE:
                return org.bukkit.damage.DamageType.GENERIC_KILL;
            case KILL:
                return org.bukkit.damage.DamageType.GENERIC_KILL;
            case CONTACT:
                return org.bukkit.damage.DamageType.CACTUS;
            default:
                return org.bukkit.damage.DamageType.GENERIC;
        }
    }

    /**
     * 最小真实 {@link org.bukkit.damage.DamageSource}（本实现私有）。
     *
     * <p><b>诚实边界</b>：真实 CraftDamageSource 还携带来源位置/间接性等由 NMS 计算的信息；
     * 本运行时只有攻击者句柄与受害者位置，未观测的字段返回 null / 保守默认值，
     * 不伪造"间接伤害"或来源坐标。</p>
     */
    private static final class SimpleDamageSource implements org.bukkit.damage.DamageSource {

        private final org.bukkit.damage.DamageType damageType;
        private final Entity causingEntity;
        private final Entity directEntity;
        private final org.bukkit.Location damageLocation;
        private final org.bukkit.Location sourceLocation;
        private final boolean indirect;

        SimpleDamageSource(final org.bukkit.damage.DamageType damageType,
                           final Entity causingEntity, final Entity directEntity,
                           final org.bukkit.Location damageLocation,
                           final org.bukkit.Location sourceLocation, final boolean indirect) {
            this.damageType = damageType;
            this.causingEntity = causingEntity;
            this.directEntity = directEntity;
            this.damageLocation = damageLocation;
            this.sourceLocation = sourceLocation;
            this.indirect = indirect;
        }

        @Override
        public org.bukkit.damage.DamageType getDamageType() {
            return damageType;
        }

        @Override
        public Entity getCausingEntity() {
            return causingEntity;
        }

        @Override
        public Entity getDirectEntity() {
            return directEntity;
        }

        @Override
        public org.bukkit.Location getDamageLocation() {
            return (damageLocation != null) ? damageLocation.clone() : null;
        }

        @Override
        public org.bukkit.Location getSourceLocation() {
            return (sourceLocation != null) ? sourceLocation.clone() : null;
        }

        @Override
        public boolean isIndirect() {
            return indirect;
        }

        @Override
        public float getFoodExhaustion() {
            return (damageType != null) ? damageType.getExhaustion() : 0.0f;
        }

        @Override
        public boolean scalesWithDifficulty() {
            return damageType != null
                    && damageType.getDamageScaling() == org.bukkit.damage.DamageScaling.ALWAYS;
        }

        @Override
        public String toString() {
            return "DamageSource{" + ((damageType != null) ? damageType.getKey() : "null")
                    + ", causing=" + ((causingEntity != null) ? causingEntity.getName() : "null")
                    + "}";
        }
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
    public  org.bukkit.entity.EntityType getEntityType() {
        // 真实数据源：事件携带的实体自身的 getType()（null 实体 = 无类型，返回 null，不伪造）。
        return (entity != null) ? entity.getType() : null;
    }

}
