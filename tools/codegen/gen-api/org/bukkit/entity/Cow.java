package org.bukkit.entity;

public interface Cow extends org.bukkit.entity.AbstractCow {
    org.bukkit.entity.Cow.Variant getVariant();
    void setVariant(org.bukkit.entity.Cow.Variant p0);
    public interface Variant extends org.bukkit.Keyed {
        org.bukkit.entity.Cow.Variant COLD = null;
        org.bukkit.entity.Cow.Variant TEMPERATE = null;
        org.bukkit.entity.Cow.Variant WARM = null;
        static org.bukkit.entity.Cow.Variant getVariant(java.lang.String p0) { throw new UnsupportedOperationException("stub"); }
    }
}
