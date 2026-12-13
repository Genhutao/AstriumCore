package io.papermc.paper.command.brigadier;

public interface CommandSourceStack {
    org.bukkit.Location getLocation();
    org.bukkit.command.CommandSender getSender();
    org.bukkit.entity.Entity getExecutor();
    io.papermc.paper.command.brigadier.CommandSourceStack withLocation(org.bukkit.Location p0);
    io.papermc.paper.command.brigadier.CommandSourceStack withExecutor(org.bukkit.entity.Entity p0);
}
