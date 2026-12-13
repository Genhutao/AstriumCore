package org.bukkit.entity;

public interface Llama extends org.bukkit.entity.ChestedHorse, com.destroystokyo.paper.entity.RangedEntity {
    org.bukkit.entity.Llama.Color getColor();
    void setColor(org.bukkit.entity.Llama.Color p0);
    int getStrength();
    void setStrength(int p0);
    org.bukkit.inventory.LlamaInventory getInventory();
    boolean inCaravan();
    void joinCaravan(org.bukkit.entity.Llama p0);
    void leaveCaravan();
    org.bukkit.entity.Llama getCaravanHead();
    boolean hasCaravanTail();
    org.bukkit.entity.Llama getCaravanTail();
    enum Color {
        CREAMY, WHITE, BROWN, GRAY;
    }
}
