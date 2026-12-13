package org.bukkit;

public interface Art extends org.bukkit.util.OldEnum<org.bukkit.Art>, org.bukkit.Keyed {
    org.bukkit.Art ALBAN = null;
    org.bukkit.Art AZTEC = null;
    org.bukkit.Art AZTEC2 = null;
    org.bukkit.Art BACKYARD = null;
    org.bukkit.Art BAROQUE = null;
    org.bukkit.Art BOMB = null;
    org.bukkit.Art BOUQUET = null;
    org.bukkit.Art BURNING_SKULL = null;
    org.bukkit.Art BUST = null;
    org.bukkit.Art CAVEBIRD = null;
    org.bukkit.Art CHANGING = null;
    org.bukkit.Art COTAN = null;
    org.bukkit.Art COURBET = null;
    org.bukkit.Art CREEBET = null;
    org.bukkit.Art DENNIS = null;
    org.bukkit.Art DONKEY_KONG = null;
    org.bukkit.Art EARTH = null;
    org.bukkit.Art ENDBOSS = null;
    org.bukkit.Art FERN = null;
    org.bukkit.Art FIGHTERS = null;
    org.bukkit.Art FINDING = null;
    org.bukkit.Art FIRE = null;
    org.bukkit.Art GRAHAM = null;
    org.bukkit.Art HUMBLE = null;
    org.bukkit.Art KEBAB = null;
    org.bukkit.Art LOWMIST = null;
    org.bukkit.Art MATCH = null;
    org.bukkit.Art MEDITATIVE = null;
    org.bukkit.Art ORB = null;
    org.bukkit.Art OWLEMONS = null;
    org.bukkit.Art PASSAGE = null;
    org.bukkit.Art PIGSCENE = null;
    org.bukkit.Art PLANT = null;
    org.bukkit.Art POINTER = null;
    org.bukkit.Art POND = null;
    org.bukkit.Art POOL = null;
    org.bukkit.Art PRAIRIE_RIDE = null;
    org.bukkit.Art SEA = null;
    org.bukkit.Art SKELETON = null;
    org.bukkit.Art SKULL_AND_ROSES = null;
    org.bukkit.Art STAGE = null;
    org.bukkit.Art SUNFLOWERS = null;
    org.bukkit.Art SUNSET = null;
    org.bukkit.Art TIDES = null;
    org.bukkit.Art UNPACKED = null;
    org.bukkit.Art VOID = null;
    org.bukkit.Art WANDERER = null;
    org.bukkit.Art WASTELAND = null;
    org.bukkit.Art WATER = null;
    org.bukkit.Art WIND = null;
    org.bukkit.Art WITHER = null;
    static org.bukkit.Art getArt(java.lang.String p0) { throw new UnsupportedOperationException("stub"); }
    int getBlockWidth();
    int getBlockHeight();
    int getId();
    org.bukkit.NamespacedKey getKey();
    default net.kyori.adventure.key.Key key() { throw new UnsupportedOperationException("stub"); }
    net.kyori.adventure.text.Component title();
    net.kyori.adventure.text.Component author();
    net.kyori.adventure.key.Key assetId();
    static org.bukkit.Art getById(int p0) { throw new UnsupportedOperationException("stub"); }
    static org.bukkit.Art getByName(java.lang.String p0) { throw new UnsupportedOperationException("stub"); }
    static org.bukkit.Art valueOf(java.lang.String p0) { throw new UnsupportedOperationException("stub"); }
    static org.bukkit.Art[] values() { throw new UnsupportedOperationException("stub"); }
}
