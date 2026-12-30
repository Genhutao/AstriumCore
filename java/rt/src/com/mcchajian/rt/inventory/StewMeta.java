package com.mcchajian.rt.inventory;

import io.papermc.paper.potion.SuspiciousEffectEntry;
import java.util.ArrayList;
import java.util.List;
import org.bukkit.inventory.meta.SuspiciousStewMeta;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;

/** Bukkit's stew view and Paper's effects component share one immutable value. */
final class StewMeta extends ItemMetaImpl implements SuspiciousStewMeta {
    private List<SuspiciousEffectEntry> entries() {
        return stewEffects == null ? List.of() : stewEffects.effects();
    }

    @Override public boolean hasCustomEffects() {
        return !entries().isEmpty();
    }

    @Override public List<PotionEffect> getCustomEffects() {
        return entries().stream().map(e -> new PotionEffect(e.effect(), e.duration(), 0)).toList();
    }

    @Override public boolean hasCustomEffect(PotionEffectType type) {
        if (type == null) throw new IllegalArgumentException("Potion effect type cannot be null");
        return entries().stream().anyMatch(e -> e.effect().equals(type));
    }

    @Override public boolean addCustomEffect(PotionEffect effect, boolean overwrite) {
        if (effect == null) throw new IllegalArgumentException("Potion effect cannot be null");
        return addCustomEffect(SuspiciousEffectEntry.create(effect.getType(), effect.getDuration()), overwrite);
    }

    @Override public boolean addCustomEffect(SuspiciousEffectEntry entry, boolean overwrite) {
        if (entry == null) throw new IllegalArgumentException("Suspicious effect entry cannot be null");
        var value = SuspiciousEffectEntry.create(entry.effect(), entry.duration());
        var next = new ArrayList<>(entries());
        if (hasCustomEffect(value.effect())) {
            if (!overwrite) return false;
            boolean same = next.contains(value);
            boolean changed = next.removeIf(e -> e.effect().equals(value.effect()) && e.duration() != value.duration());
            if (!changed) return false;
            if (!same) next.add(value);
        } else {
            next.add(value);
        }
        stewEffects = new StewEffects(next);
        return true;
    }

    @Override public boolean removeCustomEffect(PotionEffectType type) {
        if (type == null) throw new IllegalArgumentException("Potion effect type cannot be null");
        var remaining = new ArrayList<>(entries());
        if (!remaining.removeIf(e -> e.effect().equals(type))) return false;
        stewEffects = remaining.isEmpty() ? null : new StewEffects(remaining);
        return true;
    }

    @Override public boolean clearCustomEffects() {
        if (!hasCustomEffects()) return false;
        stewEffects = null;
        return true;
    }

    @Override public StewMeta clone() {
        return (StewMeta) copy();
    }
}
