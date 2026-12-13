package org.bukkit.entity;

public interface Frog extends org.bukkit.entity.Animals {
    org.bukkit.entity.Entity getTongueTarget();
    void setTongueTarget(org.bukkit.entity.Entity p0);
    org.bukkit.entity.Frog.Variant getVariant();
    void setVariant(org.bukkit.entity.Frog.Variant p0);
    public interface Variant extends org.bukkit.util.OldEnum<org.bukkit.entity.Frog.Variant>, org.bukkit.Keyed {
        org.bukkit.entity.Frog.Variant COLD = null;
        org.bukkit.entity.Frog.Variant TEMPERATE = null;
        org.bukkit.entity.Frog.Variant WARM = null;
        static org.bukkit.entity.Frog.Variant getVariant(java.lang.String p0) { throw new UnsupportedOperationException("stub"); }
        static org.bukkit.entity.Frog.Variant valueOf(java.lang.String p0) { throw new UnsupportedOperationException("stub"); }
        static org.bukkit.entity.Frog.Variant[] values() { throw new UnsupportedOperationException("stub"); }
    }
}
