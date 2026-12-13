package org.bukkit.advancement;

public interface Advancement extends org.bukkit.Keyed {
    java.util.Collection<java.lang.String> getCriteria();
    org.bukkit.advancement.AdvancementRequirements getRequirements();
    io.papermc.paper.advancement.AdvancementDisplay getDisplay();
    net.kyori.adventure.text.Component displayName();
    org.bukkit.advancement.Advancement getParent();
    java.util.Collection<org.bukkit.advancement.Advancement> getChildren();
    org.bukkit.advancement.Advancement getRoot();
}
