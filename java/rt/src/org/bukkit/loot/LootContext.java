package org.bukkit.loot;

import org.bukkit.Location;
import org.bukkit.entity.Entity;
import org.bukkit.entity.HumanEntity;

/** Snapshot of the origin with optional live entity references for a single generation. */
public final class LootContext {
    public static final int DEFAULT_LOOT_MODIFIER = -1;
    private final Location location;
    private final float luck;
    private final int looting;
    private final Entity entity;
    private final HumanEntity killer;

    private LootContext(Builder source) {
        if (source.location.getWorld() == null) throw new IllegalArgumentException("LootContext World cannot be null");
        location = source.location.clone();
        luck = source.luck;
        looting = source.looting;
        entity = source.entity;
        killer = source.killer;
    }

    public Location getLocation() { return location.clone(); }
    public float getLuck() { return luck; }
    @Deprecated public int getLootingModifier() { return looting; }
    public Entity getLootedEntity() { return entity; }
    public HumanEntity getKiller() { return killer; }

    public static class Builder {
        private final Location location;
        private float luck;
        private int looting = DEFAULT_LOOT_MODIFIER;
        private Entity entity;
        private HumanEntity killer;

        public Builder(Location location) {
            this.location = location.clone();
        }

        public Builder luck(float value) { luck = value; return this; }
        @Deprecated public Builder lootingModifier(int value) { looting = value; return this; }
        public Builder lootedEntity(Entity value) { entity = value; return this; }
        public Builder killer(HumanEntity value) { killer = value; return this; }
        public LootContext build() { return new LootContext(this); }
    }
}
