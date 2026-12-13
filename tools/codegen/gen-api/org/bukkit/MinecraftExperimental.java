package org.bukkit;

public @interface MinecraftExperimental {
    org.bukkit.MinecraftExperimental.Requires value();
    public static enum Requires {
        TRADE_REBALANCE, REDSTONE_EXPERIMENTS, MINECART_IMPROVEMENTS;
    }
}
