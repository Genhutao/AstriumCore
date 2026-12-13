package io.papermc.paper.world.flag;

public interface FeatureFlagSetHolder {
    default boolean isEnabled(io.papermc.paper.world.flag.FeatureDependant p0) { throw new UnsupportedOperationException("stub"); }
    java.util.Set<org.bukkit.FeatureFlag> getFeatureFlags();
}
