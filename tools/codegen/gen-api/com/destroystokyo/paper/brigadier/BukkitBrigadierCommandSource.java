package com.destroystokyo.paper.brigadier;

public interface BukkitBrigadierCommandSource {
    org.bukkit.entity.Entity getBukkitEntity();
    org.bukkit.World getBukkitWorld();
    org.bukkit.Location getBukkitLocation();
    org.bukkit.command.CommandSender getBukkitSender();
}
