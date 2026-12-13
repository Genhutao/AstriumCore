package org.bukkit.inventory.meta.components;

public interface UseCooldownComponent extends org.bukkit.configuration.serialization.ConfigurationSerializable {
    float getCooldownSeconds();
    void setCooldownSeconds(float p0);
    org.bukkit.NamespacedKey getCooldownGroup();
    void setCooldownGroup(org.bukkit.NamespacedKey p0);
}
