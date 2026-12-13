package org.bukkit.generator;

public interface WorldInfo extends io.papermc.paper.world.flag.FeatureFlagSetHolder {
    java.lang.String getName();
    java.util.UUID getUID();
    org.bukkit.World.Environment getEnvironment();
    long getSeed();
    int getMinHeight();
    int getMaxHeight();
    org.bukkit.generator.BiomeProvider vanillaBiomeProvider();
}
