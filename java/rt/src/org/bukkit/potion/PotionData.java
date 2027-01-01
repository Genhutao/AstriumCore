package org.bukkit.potion;

import java.util.Objects;

/** Legacy base + modifier view of the modern potion registry. */
@Deprecated
public final class PotionData {
    private final PotionType type;
    private final boolean extended;
    private final boolean upgraded;

    public PotionData(PotionType type) { this(type, false, false); }
    public PotionData(PotionType type, boolean extended, boolean upgraded) {
        if (type == null || type.name().startsWith("LONG_") || type.name().startsWith("STRONG_")
                || (extended && upgraded) || (extended && !type.isExtendable()) || (upgraded && !type.isUpgradeable()))
            throw new IllegalArgumentException("Invalid base potion or modifiers");
        this.type = type;
        this.extended = extended;
        this.upgraded = upgraded;
    }
    public PotionType getType() { return type; }
    public boolean isUpgraded() { return upgraded; }
    public boolean isExtended() { return extended; }
    @Override public boolean equals(Object obj) {
        return obj instanceof PotionData other && type == other.type && extended == other.extended && upgraded == other.upgraded;
    }
    @Override public int hashCode() { return Objects.hash(type, extended, upgraded); }
}
