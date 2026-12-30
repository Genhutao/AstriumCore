package org.bukkit.event.entity;

import java.util.EnumMap;
import java.util.Map;
import java.util.function.Function;
import org.bukkit.damage.DamageSource;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.event.Cancellable;

/** Damage and its source. Simple events keep the base amount without allocating maps. */
public class EntityDamageEvent extends EntityEvent implements Cancellable {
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

    /** Modifier order also defines the order in which damage functions are evaluated. */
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

    private final Entity causingEntity;
    private final DamageCause cause;
    private final double originalAmount;
    private double amount;
    private Map<DamageModifier, Double> values;
    private Map<DamageModifier, Double> original;
    private Map<DamageModifier, Function<? super Double, Double>> functions;
    private static final DamageModifier[] ORDER = DamageModifier.values();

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
        super(entity);
        this.originalAmount = amount;
        this.cause = cause;
        this.amount = amount;
        this.causingEntity = causingEntity;
    }

    public EntityDamageEvent(Entity entity, DamageCause cause,
                             org.bukkit.damage.DamageSource source, double amount) {
        this(entity, cause, amount, source.getCausingEntity());
        this.damageSource = source;
    }

    public EntityDamageEvent(Entity entity, DamageCause cause, Map<DamageModifier, Double> values,
                             Map<DamageModifier, ? extends Function<? super Double, Double>> functions) {
        this(entity, cause, null, values, functions);
    }

    public EntityDamageEvent(Entity entity, DamageCause cause, DamageSource source,
                             Map<DamageModifier, Double> values,
                             Map<DamageModifier, ? extends Function<? super Double, Double>> functions) {
        this(entity, cause, base(values), source == null ? null : source.getCausingEntity());
        if (functions == null || !values.keySet().equals(functions.keySet())) {
            throw new IllegalArgumentException("Modifier values and functions must have identical keys");
        }
        this.damageSource = source;
        this.values = new EnumMap<>(DamageModifier.class);
        this.functions = new EnumMap<>(DamageModifier.class);
        for (DamageModifier modifier : values.keySet()) {
            if (modifier == null || values.get(modifier) == null || functions.get(modifier) == null) {
                throw new IllegalArgumentException("Null damage modifier, value or function");
            }
            this.values.put(modifier, values.get(modifier));
            this.functions.put(modifier, functions.get(modifier));
        }
        this.original = new EnumMap<>(this.values);
    }

    private static double base(Map<DamageModifier, Double> values) {
        if (values == null || values.get(DamageModifier.BASE) == null) {
            throw new IllegalArgumentException("Missing BASE modifier");
        }
        return values.get(DamageModifier.BASE);
    }

    private static void requireModifier(DamageModifier modifier) {
        if (modifier == null) throw new IllegalArgumentException("modifier == null");
    }

    @Override public Entity getEntity() { return entity; }
    public DamageCause getCause() { return cause; }
    public double getAmount() { return amount; }
    public double getDamage() { return amount; }

    public double getOriginalDamage(DamageModifier modifier) {
        requireModifier(modifier);
        if (modifier == DamageModifier.BASE) return originalAmount;
        return original == null ? 0 : original.getOrDefault(modifier, 0.0);
    }

    public double getDamage(DamageModifier modifier) {
        requireModifier(modifier);
        if (modifier == DamageModifier.BASE) return amount;
        return values == null ? 0 : values.getOrDefault(modifier, 0.0);
    }

    public boolean isApplicable(DamageModifier modifier) {
        requireModifier(modifier);
        return modifier == DamageModifier.BASE || (values != null && values.containsKey(modifier));
    }

    public void setDamage(DamageModifier modifier, double value) {
        if (!isApplicable(modifier)) {
            throw new UnsupportedOperationException("Modifier not applicable: " + modifier);
        }
        if (modifier == DamageModifier.BASE) amount = value;
        if (values != null) values.put(modifier, value);
    }

    public final double getFinalDamage() {
        if (values == null) return amount;
        double total = 0;
        for (DamageModifier modifier : ORDER) total += getDamage(modifier);
        return total;
    }

    public void setDamage(double damage) {
        if (functions != null) {
            // Re-evaluate each successive modifier against old and new accumulated
            // damage. Retain any explicit plugin adjustments without changing sign.
            double before = amount;
            double after = damage;
            for (DamageModifier modifier : ORDER) {
                final var function = functions.get(modifier);
                if (function == null) continue;
                final double oldValue = function.apply(before);
                final double newValue = function.apply(after);
                double current = getDamage(modifier);
                double adjusted = current + (newValue - oldValue);
                setDamage(modifier, current > 0 ? Math.max(0, adjusted) : Math.min(0, adjusted));
                before += oldValue;
                after += newValue;
            }
        }
        setDamage(DamageModifier.BASE, damage);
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
