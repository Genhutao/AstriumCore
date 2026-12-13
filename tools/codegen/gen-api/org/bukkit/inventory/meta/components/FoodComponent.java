package org.bukkit.inventory.meta.components;

public interface FoodComponent extends org.bukkit.configuration.serialization.ConfigurationSerializable {
    int getNutrition();
    void setNutrition(int p0);
    float getSaturation();
    void setSaturation(float p0);
    boolean canAlwaysEat();
    void setCanAlwaysEat(boolean p0);
}
