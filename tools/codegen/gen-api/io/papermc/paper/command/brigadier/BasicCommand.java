package io.papermc.paper.command.brigadier;

public interface BasicCommand {
    void execute(io.papermc.paper.command.brigadier.CommandSourceStack p0, java.lang.String[] p1);
    default java.util.Collection<java.lang.String> suggest(io.papermc.paper.command.brigadier.CommandSourceStack p0, java.lang.String[] p1) { throw new UnsupportedOperationException("stub"); }
    default boolean canUse(org.bukkit.command.CommandSender p0) { throw new UnsupportedOperationException("stub"); }
    default java.lang.String permission() { throw new UnsupportedOperationException("stub"); }
}
