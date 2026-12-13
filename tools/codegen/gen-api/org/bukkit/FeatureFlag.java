package org.bukkit;

public interface FeatureFlag extends org.bukkit.Keyed {
    org.bukkit.FeatureFlag MINECART_IMPROVEMENTS = null;
    org.bukkit.FeatureFlag REDSTONE_EXPERIMENTS = null;
    org.bukkit.FeatureFlag TRADE_REBALANCE = null;
    org.bukkit.FeatureFlag VANILLA = null;
    org.bukkit.FeatureFlag UPDATE_1_20 = null;
    org.bukkit.FeatureFlag UPDATE_121 = null;
    org.bukkit.FeatureFlag BUNDLE = null;
    org.bukkit.FeatureFlag WINTER_DROP = null;
    net.kyori.adventure.util.Index<net.kyori.adventure.key.Key, org.bukkit.FeatureFlag> ALL_FLAGS = null;
    static org.bukkit.FeatureFlag create(java.lang.String p0) { throw new UnsupportedOperationException("stub"); }
    static org.bukkit.FeatureFlag deprecated(java.lang.String p0) { throw new UnsupportedOperationException("stub"); }
}
