package org.bukkit.entity;

public interface Pig extends org.bukkit.entity.Steerable, org.bukkit.entity.Vehicle {
    org.bukkit.entity.Pig.Variant getVariant();
    void setVariant(org.bukkit.entity.Pig.Variant p0);
    public interface Variant extends org.bukkit.Keyed {
        org.bukkit.entity.Pig.Variant COLD = null;
        org.bukkit.entity.Pig.Variant TEMPERATE = null;
        org.bukkit.entity.Pig.Variant WARM = null;
        static org.bukkit.entity.Pig.Variant getVariant(java.lang.String p0) { throw new UnsupportedOperationException("stub"); }
    }
}
