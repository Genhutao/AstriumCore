package org.bukkit.entity;

import org.bukkit.Keyed;
import org.bukkit.NamespacedKey;

public interface Chicken extends Animals {
    interface Variant extends Keyed {
        Variant COLD = new ChickenVariant(NamespacedKey.minecraft("cold"));
        Variant TEMPERATE = new ChickenVariant(NamespacedKey.minecraft("temperate"));
        Variant WARM = new ChickenVariant(NamespacedKey.minecraft("warm"));
    }

    Variant getVariant();
    void setVariant(Variant variant);
    boolean isChickenJockey();
    void setIsChickenJockey(boolean jockey);
    int getEggLayTime();
    void setEggLayTime(int ticks);
}

record ChickenVariant(NamespacedKey getKey) implements Chicken.Variant {}
