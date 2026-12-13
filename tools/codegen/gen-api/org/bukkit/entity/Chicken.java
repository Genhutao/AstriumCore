package org.bukkit.entity;

public interface Chicken extends org.bukkit.entity.Animals {
    org.bukkit.entity.Chicken.Variant getVariant();
    void setVariant(org.bukkit.entity.Chicken.Variant p0);
    boolean isChickenJockey();
    void setIsChickenJockey(boolean p0);
    int getEggLayTime();
    void setEggLayTime(int p0);
    public interface Variant extends org.bukkit.Keyed {
        org.bukkit.entity.Chicken.Variant COLD = null;
        org.bukkit.entity.Chicken.Variant TEMPERATE = null;
        org.bukkit.entity.Chicken.Variant WARM = null;
        static org.bukkit.entity.Chicken.Variant getVariant(java.lang.String p0) { throw new UnsupportedOperationException("stub"); }
    }
}
