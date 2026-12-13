package org.bukkit.event.entity;

public class CreatureSpawnEvent extends org.bukkit.event.entity.EntitySpawnEvent {
    private final org.bukkit.event.entity.CreatureSpawnEvent.SpawnReason spawnReason = null;
    public CreatureSpawnEvent() throws java.lang.Throwable { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.entity.LivingEntity getEntity() { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.event.entity.CreatureSpawnEvent.SpawnReason getSpawnReason() { throw new UnsupportedOperationException("stub"); }
    public static enum SpawnReason {
        NATURAL, JOCKEY, CHUNK_GEN, SPAWNER, TRIAL_SPAWNER, EGG, SPAWNER_EGG, LIGHTNING, BUILD_SNOWMAN, BUILD_IRONGOLEM, BUILD_COPPERGOLEM, BUILD_WITHER, VILLAGE_DEFENSE, VILLAGE_INVASION, BREEDING, SLIME_SPLIT, REINFORCEMENTS, NETHER_PORTAL, DISPENSE_EGG, INFECTION, CURED, OCELOT_BABY, SILVERFISH_BLOCK, MOUNT, TRAP, ENDER_PEARL, SHOULDER_ENTITY, DROWNED, SHEARED, EXPLOSION, RAID, PATROL, BEEHIVE, PIGLIN_ZOMBIFIED, SPELL, FROZEN, METAMORPHOSIS, DUPLICATION, COMMAND, ENCHANTMENT, OMINOUS_ITEM_SPAWNER, BUCKET, POTION_EFFECT, REANIMATE, REHYDRATION, CUSTOM, DEFAULT;
    }
}
