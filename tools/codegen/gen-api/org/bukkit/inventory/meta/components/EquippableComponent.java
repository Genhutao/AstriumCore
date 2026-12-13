package org.bukkit.inventory.meta.components;

public interface EquippableComponent extends org.bukkit.configuration.serialization.ConfigurationSerializable {
    org.bukkit.inventory.EquipmentSlot getSlot();
    void setSlot(org.bukkit.inventory.EquipmentSlot p0);
    org.bukkit.Sound getEquipSound();
    void setEquipSound(org.bukkit.Sound p0);
    org.bukkit.NamespacedKey getModel();
    void setModel(org.bukkit.NamespacedKey p0);
    org.bukkit.NamespacedKey getCameraOverlay();
    void setCameraOverlay(org.bukkit.NamespacedKey p0);
    java.util.Collection<org.bukkit.entity.EntityType> getAllowedEntities();
    void setAllowedEntities(org.bukkit.entity.EntityType p0);
    void setAllowedEntities(java.util.Collection<org.bukkit.entity.EntityType> p0);
    void setAllowedEntities(org.bukkit.Tag<org.bukkit.entity.EntityType> p0);
    boolean isDispensable();
    void setDispensable(boolean p0);
    boolean isSwappable();
    void setSwappable(boolean p0);
    boolean isDamageOnHurt();
    void setDamageOnHurt(boolean p0);
    boolean isEquipOnInteract();
    void setEquipOnInteract(boolean p0);
}
