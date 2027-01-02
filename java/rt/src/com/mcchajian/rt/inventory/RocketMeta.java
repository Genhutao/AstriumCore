package com.mcchajian.rt.inventory;

import java.util.List;
import org.bukkit.FireworkEffect;
import org.bukkit.inventory.meta.FireworkMeta;

final class RocketMeta extends ItemMetaImpl implements FireworkMeta {
    @Override public boolean hasPower() { return rocket != null; }
    @Override public int getPower() { return rocket == null ? 0 : rocket.flightDuration(); }
    @Override public void setPower(int power) { rocket = new RocketFlight(power); }

    @Override public boolean hasEffects() { return false; }
    @Override public int getEffectsSize() { return 0; }
    @Override public List<FireworkEffect> getEffects() { return List.of(); }
    @Override public void addEffect(FireworkEffect effect) { RocketFlight.of(List.of(effect), getPower()); }
    @Override public void addEffects(FireworkEffect... effects) { RocketFlight.of(List.of(effects), getPower()); }
    @Override public void addEffects(Iterable<FireworkEffect> effects) {
        for (var effect : effects) addEffect(effect);
    }
    @Override public void removeEffect(int index) { throw new IndexOutOfBoundsException(index); }
    @Override public void clearEffects() {}
    @Override public RocketMeta clone() { return (RocketMeta)copy(); }
}
