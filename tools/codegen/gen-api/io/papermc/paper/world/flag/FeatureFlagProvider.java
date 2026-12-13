package io.papermc.paper.world.flag;

public interface FeatureFlagProvider {
    java.util.Optional<io.papermc.paper.world.flag.FeatureFlagProvider> PROVIDER = null;
    static io.papermc.paper.world.flag.FeatureFlagProvider provider() { throw new UnsupportedOperationException("stub"); }
    java.util.Set<org.bukkit.FeatureFlag> requiredFeatures(io.papermc.paper.world.flag.FeatureDependant p0);
}
