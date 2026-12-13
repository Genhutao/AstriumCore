package io.papermc.paper.world.damagesource;

public interface CombatTracker {
    org.bukkit.entity.LivingEntity getEntity();
    java.util.List<io.papermc.paper.world.damagesource.CombatEntry> getCombatEntries();
    void setCombatEntries(java.util.List<io.papermc.paper.world.damagesource.CombatEntry> p0);
    io.papermc.paper.world.damagesource.CombatEntry computeMostSignificantFall();
    boolean isInCombat();
    boolean isTakingDamage();
    int getCombatDuration();
    void addCombatEntry(io.papermc.paper.world.damagesource.CombatEntry p0);
    net.kyori.adventure.text.Component getDeathMessage();
    void resetCombatState();
    io.papermc.paper.world.damagesource.FallLocationType calculateFallLocationType();
}
