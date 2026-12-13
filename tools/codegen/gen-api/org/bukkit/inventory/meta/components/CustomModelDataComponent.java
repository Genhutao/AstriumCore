package org.bukkit.inventory.meta.components;

public interface CustomModelDataComponent extends org.bukkit.configuration.serialization.ConfigurationSerializable {
    java.util.List<java.lang.Float> getFloats();
    void setFloats(java.util.List<java.lang.Float> p0);
    java.util.List<java.lang.Boolean> getFlags();
    void setFlags(java.util.List<java.lang.Boolean> p0);
    java.util.List<java.lang.String> getStrings();
    void setStrings(java.util.List<java.lang.String> p0);
    java.util.List<org.bukkit.Color> getColors();
    void setColors(java.util.List<org.bukkit.Color> p0);
}
