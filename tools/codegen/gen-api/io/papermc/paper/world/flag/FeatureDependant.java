package io.papermc.paper.world.flag;

public interface FeatureDependant {
    default java.util.Set<org.bukkit.FeatureFlag> requiredFeatures() { throw new UnsupportedOperationException("stub"); }
}
