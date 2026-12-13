package io.papermc.paper.datacomponent.item;

public interface Equippable extends io.papermc.paper.datacomponent.BuildableDataComponent<io.papermc.paper.datacomponent.item.Equippable, io.papermc.paper.datacomponent.item.Equippable.Builder> {
    static io.papermc.paper.datacomponent.item.Equippable.Builder equippable(org.bukkit.inventory.EquipmentSlot p0) { throw new UnsupportedOperationException("stub"); }
    org.bukkit.inventory.EquipmentSlot slot();
    net.kyori.adventure.key.Key equipSound();
    net.kyori.adventure.key.Key assetId();
    net.kyori.adventure.key.Key cameraOverlay();
    io.papermc.paper.registry.set.RegistryKeySet<org.bukkit.entity.EntityType> allowedEntities();
    boolean dispensable();
    boolean swappable();
    boolean damageOnHurt();
    boolean equipOnInteract();
    boolean canBeSheared();
    net.kyori.adventure.key.Key shearSound();
    public interface Builder extends io.papermc.paper.datacomponent.DataComponentBuilder<io.papermc.paper.datacomponent.item.Equippable> {
        io.papermc.paper.datacomponent.item.Equippable.Builder equipSound(net.kyori.adventure.key.Key p0);
        io.papermc.paper.datacomponent.item.Equippable.Builder assetId(net.kyori.adventure.key.Key p0);
        io.papermc.paper.datacomponent.item.Equippable.Builder cameraOverlay(net.kyori.adventure.key.Key p0);
        io.papermc.paper.datacomponent.item.Equippable.Builder allowedEntities(io.papermc.paper.registry.set.RegistryKeySet<org.bukkit.entity.EntityType> p0);
        io.papermc.paper.datacomponent.item.Equippable.Builder dispensable(boolean p0);
        io.papermc.paper.datacomponent.item.Equippable.Builder swappable(boolean p0);
        io.papermc.paper.datacomponent.item.Equippable.Builder damageOnHurt(boolean p0);
        io.papermc.paper.datacomponent.item.Equippable.Builder equipOnInteract(boolean p0);
        io.papermc.paper.datacomponent.item.Equippable.Builder canBeSheared(boolean p0);
        io.papermc.paper.datacomponent.item.Equippable.Builder shearSound(net.kyori.adventure.key.Key p0);
    }
}
