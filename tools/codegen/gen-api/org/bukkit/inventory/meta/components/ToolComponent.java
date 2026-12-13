package org.bukkit.inventory.meta.components;

public interface ToolComponent extends org.bukkit.configuration.serialization.ConfigurationSerializable {
    float getDefaultMiningSpeed();
    void setDefaultMiningSpeed(float p0);
    int getDamagePerBlock();
    void setDamagePerBlock(int p0);
    java.util.List<org.bukkit.inventory.meta.components.ToolComponent.ToolRule> getRules();
    void setRules(java.util.List<org.bukkit.inventory.meta.components.ToolComponent.ToolRule> p0);
    org.bukkit.inventory.meta.components.ToolComponent.ToolRule addRule(org.bukkit.Material p0, java.lang.Float p1, java.lang.Boolean p2);
    org.bukkit.inventory.meta.components.ToolComponent.ToolRule addRule(java.util.Collection<org.bukkit.Material> p0, java.lang.Float p1, java.lang.Boolean p2);
    org.bukkit.inventory.meta.components.ToolComponent.ToolRule addRule(org.bukkit.Tag<org.bukkit.Material> p0, java.lang.Float p1, java.lang.Boolean p2);
    boolean removeRule(org.bukkit.inventory.meta.components.ToolComponent.ToolRule p0);
    public interface ToolRule extends org.bukkit.configuration.serialization.ConfigurationSerializable {
        java.util.Collection<org.bukkit.Material> getBlocks();
        void setBlocks(org.bukkit.Material p0);
        void setBlocks(java.util.Collection<org.bukkit.Material> p0);
        void setBlocks(org.bukkit.Tag<org.bukkit.Material> p0);
        java.lang.Float getSpeed();
        void setSpeed(java.lang.Float p0);
        java.lang.Boolean isCorrectForDrops();
        void setCorrectForDrops(java.lang.Boolean p0);
    }
}
