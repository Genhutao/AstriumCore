package com.destroystokyo.paper.entity.villager;

import java.util.EnumMap;
import java.util.Map;
import java.util.Objects;

/** Unset categories are distinct from a plugin explicitly setting zero. */
public final class Reputation {
    private final EnumMap<ReputationType, Integer> values = new EnumMap<>(ReputationType.class);

    public Reputation() {}
    public Reputation(Map<ReputationType, Integer> reputation) {
        reputation.forEach(this::setReputation);
    }
    public int getReputation(ReputationType key) { return values.getOrDefault(Objects.requireNonNull(key), 0); }
    public void setReputation(ReputationType key, int value) { values.put(Objects.requireNonNull(key), value); }
    public boolean hasReputationSet(ReputationType key) { return values.containsKey(Objects.requireNonNull(key)); }
}
