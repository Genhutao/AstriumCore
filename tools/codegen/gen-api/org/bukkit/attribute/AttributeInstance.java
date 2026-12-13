package org.bukkit.attribute;

public interface AttributeInstance {
    org.bukkit.attribute.Attribute getAttribute();
    double getBaseValue();
    void setBaseValue(double p0);
    java.util.Collection<org.bukkit.attribute.AttributeModifier> getModifiers();
    org.bukkit.attribute.AttributeModifier getModifier(net.kyori.adventure.key.Key p0);
    void removeModifier(net.kyori.adventure.key.Key p0);
    org.bukkit.attribute.AttributeModifier getModifier(java.util.UUID p0);
    void removeModifier(java.util.UUID p0);
    void addModifier(org.bukkit.attribute.AttributeModifier p0);
    void addTransientModifier(org.bukkit.attribute.AttributeModifier p0);
    void removeModifier(org.bukkit.attribute.AttributeModifier p0);
    double getValue();
    double getDefaultValue();
}
