package io.papermc.paper.registry.data;

public interface DamageTypeRegistryEntry {
    java.lang.String messageId();
    org.bukkit.damage.DamageScaling damageScaling();
    float exhaustion();
    org.bukkit.damage.DamageEffect damageEffect();
    org.bukkit.damage.DeathMessageType deathMessageType();
    public interface Builder extends io.papermc.paper.registry.data.DamageTypeRegistryEntry, io.papermc.paper.registry.RegistryBuilder<org.bukkit.damage.DamageType> {
        io.papermc.paper.registry.data.DamageTypeRegistryEntry.Builder messageId(java.lang.String p0);
        io.papermc.paper.registry.data.DamageTypeRegistryEntry.Builder exhaustion(float p0);
        io.papermc.paper.registry.data.DamageTypeRegistryEntry.Builder damageScaling(org.bukkit.damage.DamageScaling p0);
        io.papermc.paper.registry.data.DamageTypeRegistryEntry.Builder damageEffect(org.bukkit.damage.DamageEffect p0);
        io.papermc.paper.registry.data.DamageTypeRegistryEntry.Builder deathMessageType(org.bukkit.damage.DeathMessageType p0);
    }
}
