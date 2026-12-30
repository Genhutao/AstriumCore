package org.bukkit;

import java.util.List;
import net.kyori.adventure.key.Key;
import net.kyori.adventure.util.Index;

/** Stable flag identities exposed by the 1.21.11 API. */
public interface FeatureFlag extends Keyed {
    FeatureFlag MINECART_IMPROVEMENTS = create("minecart_improvements");
    FeatureFlag REDSTONE_EXPERIMENTS = create("redstone_experiments");
    FeatureFlag TRADE_REBALANCE = create("trade_rebalance");
    FeatureFlag VANILLA = create("vanilla");
    @Deprecated FeatureFlag UPDATE_1_20 = create("update_1_20");
    @Deprecated FeatureFlag UPDATE_121 = create("update_1_21");
    @Deprecated FeatureFlag BUNDLE = create("bundle");
    @Deprecated FeatureFlag WINTER_DROP = create("winter_drop");

    Index<Key, FeatureFlag> ALL_FLAGS = Index.create(FeatureFlag::key,
            List.of(VANILLA, MINECART_IMPROVEMENTS, REDSTONE_EXPERIMENTS, TRADE_REBALANCE));

    @Override default Key key() { return getKey(); }

    private static FeatureFlag create(String path) {
        NamespacedKey key = NamespacedKey.minecraft(path);
        return () -> key;
    }
}
