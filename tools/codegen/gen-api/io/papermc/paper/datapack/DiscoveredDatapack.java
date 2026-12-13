package io.papermc.paper.datapack;

public interface DiscoveredDatapack {
    java.lang.String getName();
    net.kyori.adventure.text.Component getTitle();
    net.kyori.adventure.text.Component getDescription();
    boolean isRequired();
    io.papermc.paper.datapack.Datapack.Compatibility getCompatibility();
    java.util.Set<org.bukkit.FeatureFlag> getRequiredFeatures();
    io.papermc.paper.datapack.DatapackSource getSource();
}
