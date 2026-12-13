package org.bukkit.inventory.meta.trim;

public interface TrimPattern extends org.bukkit.Keyed, org.bukkit.Translatable {
    org.bukkit.inventory.meta.trim.TrimPattern BOLT = null;
    org.bukkit.inventory.meta.trim.TrimPattern COAST = null;
    org.bukkit.inventory.meta.trim.TrimPattern DUNE = null;
    org.bukkit.inventory.meta.trim.TrimPattern EYE = null;
    org.bukkit.inventory.meta.trim.TrimPattern FLOW = null;
    org.bukkit.inventory.meta.trim.TrimPattern HOST = null;
    org.bukkit.inventory.meta.trim.TrimPattern RAISER = null;
    org.bukkit.inventory.meta.trim.TrimPattern RIB = null;
    org.bukkit.inventory.meta.trim.TrimPattern SENTRY = null;
    org.bukkit.inventory.meta.trim.TrimPattern SHAPER = null;
    org.bukkit.inventory.meta.trim.TrimPattern SILENCE = null;
    org.bukkit.inventory.meta.trim.TrimPattern SNOUT = null;
    org.bukkit.inventory.meta.trim.TrimPattern SPIRE = null;
    org.bukkit.inventory.meta.trim.TrimPattern TIDE = null;
    org.bukkit.inventory.meta.trim.TrimPattern VEX = null;
    org.bukkit.inventory.meta.trim.TrimPattern WARD = null;
    org.bukkit.inventory.meta.trim.TrimPattern WAYFINDER = null;
    org.bukkit.inventory.meta.trim.TrimPattern WILD = null;
    static org.bukkit.inventory.meta.trim.TrimPattern getTrimPattern(java.lang.String p0) { throw new UnsupportedOperationException("stub"); }
    net.kyori.adventure.text.Component description();
    java.lang.String getTranslationKey();
    org.bukkit.NamespacedKey getKey();
    default net.kyori.adventure.key.Key key() { throw new UnsupportedOperationException("stub"); }
}
