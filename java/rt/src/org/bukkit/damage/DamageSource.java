package org.bukkit.damage;

import java.util.Objects;
import org.bukkit.Location;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;

/** Immutable damage context shared by damage listeners and the resulting death. */
public interface DamageSource {
    DamageType getDamageType();
    Entity getCausingEntity();
    Entity getDirectEntity();
    Location getDamageLocation();
    Location getSourceLocation();
    boolean isIndirect();
    float getFoodExhaustion();
    boolean scalesWithDifficulty();

    static Builder builder(DamageType type) {
        Objects.requireNonNull(type, "type");
        return new Builder() {
            private Entity cause;
            private Entity direct;
            private Location position;
            @Override public Builder withCausingEntity(Entity entity) {
                cause = Objects.requireNonNull(entity);
                return this;
            }
            @Override public Builder withDirectEntity(Entity entity) {
                direct = Objects.requireNonNull(entity);
                return this;
            }
            @Override public Builder withDamageLocation(Location location) {
                position = Objects.requireNonNull(location).clone();
                return this;
            }
            @Override public DamageSource build() {
                return new Source(type, cause, direct, position);
            }
        };
    }

    interface Builder {
        Builder withCausingEntity(Entity entity);
        Builder withDirectEntity(Entity entity);
        Builder withDamageLocation(Location location);
        DamageSource build();
    }
}

record Source(DamageType type, Entity cause, Entity direct, Location position)
        implements DamageSource {
    @Override public DamageType getDamageType() { return type; }
    @Override public Entity getCausingEntity() { return cause; }
    @Override public Entity getDirectEntity() { return direct; }
    @Override public Location getDamageLocation() {
        return position == null ? null : position.clone();
    }
    @Override public Location getSourceLocation() {
        return position != null ? position.clone() : cause == null ? null : cause.getLocation();
    }
    @Override public boolean isIndirect() { return direct != cause; }
    @Override public float getFoodExhaustion() { return type.getExhaustion(); }
    @Override public boolean scalesWithDifficulty() {
        return type.getDamageScaling() == DamageScaling.ALWAYS
                || (type.getDamageScaling() == DamageScaling.WHEN_CAUSED_BY_LIVING_NON_PLAYER
                    && cause instanceof LivingEntity && !(cause instanceof Player));
    }
}
