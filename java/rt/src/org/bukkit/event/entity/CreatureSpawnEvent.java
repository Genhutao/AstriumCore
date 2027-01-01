package org.bukkit.event.entity;

import org.bukkit.entity.LivingEntity;

/** Shares the EntitySpawnEvent handler list, as does ProjectileLaunchEvent. */
public class CreatureSpawnEvent extends EntitySpawnEvent {
    private final SpawnReason spawnReason;

    public CreatureSpawnEvent(LivingEntity entity, SpawnReason reason) {
        super(entity);
        spawnReason = reason;
    }

    @Override public LivingEntity getEntity() { return (LivingEntity) super.getEntity(); }
    public SpawnReason getSpawnReason() { return spawnReason; }
    // Declare the concrete source for registration without allocating a second list.
    public static org.bukkit.event.HandlerList getHandlerList() { return EntitySpawnEvent.getHandlerList(); }

    public enum SpawnReason {
        NATURAL, JOCKEY, CHUNK_GEN, SPAWNER, TRIAL_SPAWNER, EGG, SPAWNER_EGG, LIGHTNING,
        BUILD_SNOWMAN, BUILD_IRONGOLEM, BUILD_COPPERGOLEM, BUILD_WITHER, VILLAGE_DEFENSE,
        VILLAGE_INVASION, BREEDING, SLIME_SPLIT, REINFORCEMENTS, NETHER_PORTAL, DISPENSE_EGG,
        INFECTION, CURED, OCELOT_BABY, SILVERFISH_BLOCK, MOUNT, TRAP, ENDER_PEARL, SHOULDER_ENTITY,
        DROWNED, SHEARED, EXPLOSION, RAID, PATROL, BEEHIVE, PIGLIN_ZOMBIFIED, SPELL, FROZEN,
        METAMORPHOSIS, DUPLICATION, COMMAND, ENCHANTMENT, OMINOUS_ITEM_SPAWNER, BUCKET,
        POTION_EFFECT, REANIMATE, REHYDRATION, CUSTOM, DEFAULT
    }
}
