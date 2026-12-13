package org.bukkit.entity;

public interface ZombieNautilus extends org.bukkit.entity.AbstractNautilus {
    org.bukkit.entity.ZombieNautilus.Variant getVariant();
    void setVariant(org.bukkit.entity.ZombieNautilus.Variant p0);
    public interface Variant extends org.bukkit.Keyed {
        org.bukkit.entity.ZombieNautilus.Variant TEMPERATE = null;
        org.bukkit.entity.ZombieNautilus.Variant WARM = null;
        static org.bukkit.entity.ZombieNautilus.Variant getVariant(java.lang.String p0) { throw new UnsupportedOperationException("stub"); }
    }
}
