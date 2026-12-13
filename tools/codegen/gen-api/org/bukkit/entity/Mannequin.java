package org.bukkit.entity;

public interface Mannequin extends org.bukkit.entity.LivingEntity {
    static java.util.Set<org.bukkit.entity.Pose> validPoses() { throw new UnsupportedOperationException("stub"); }
    static io.papermc.paper.datacomponent.item.ResolvableProfile defaultProfile() { throw new UnsupportedOperationException("stub"); }
    static net.kyori.adventure.text.Component defaultDescription() { throw new UnsupportedOperationException("stub"); }
    io.papermc.paper.datacomponent.item.ResolvableProfile getProfile();
    void setProfile(io.papermc.paper.datacomponent.item.ResolvableProfile p0);
    com.destroystokyo.paper.SkinParts.Mutable getSkinParts();
    void setSkinParts(com.destroystokyo.paper.SkinParts p0);
    boolean isImmovable();
    void setImmovable(boolean p0);
    net.kyori.adventure.text.Component getDescription();
    void setDescription(net.kyori.adventure.text.Component p0);
    org.bukkit.inventory.MainHand getMainHand();
    void setMainHand(org.bukkit.inventory.MainHand p0);
    org.bukkit.inventory.EntityEquipment getEquipment();
}
