package com.destroystokyo.paper.event.player;

public class PlayerAdvancementCriterionGrantEvent extends org.bukkit.event.player.PlayerEvent implements org.bukkit.event.Cancellable {
    private static final org.bukkit.event.HandlerList HANDLER_LIST = null;
    private final org.bukkit.advancement.Advancement advancement = null;
    private final java.lang.String criterion = null;
    private final org.bukkit.advancement.AdvancementProgress advancementProgress = null;
    private boolean cancelled = false;
    public PlayerAdvancementCriterionGrantEvent() throws java.lang.Throwable { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.advancement.Advancement getAdvancement() { throw new UnsupportedOperationException("stub"); }
    public java.lang.String getCriterion() { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.advancement.AdvancementProgress getAdvancementProgress() { throw new UnsupportedOperationException("stub"); }
    public boolean isCancelled() { throw new UnsupportedOperationException("stub"); }
    public void setCancelled(boolean p0) { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.event.HandlerList getHandlers() { throw new UnsupportedOperationException("stub"); }
    public static org.bukkit.event.HandlerList getHandlerList() { throw new UnsupportedOperationException("stub"); }
}
