package org.bukkit.event.weather;

public class LightningStrikeEvent extends org.bukkit.event.weather.WeatherEvent implements org.bukkit.event.Cancellable {
    private static final org.bukkit.event.HandlerList HANDLER_LIST = null;
    private final org.bukkit.entity.LightningStrike bolt = null;
    private final org.bukkit.event.weather.LightningStrikeEvent.Cause cause = null;
    private boolean cancelled = false;
    public LightningStrikeEvent() throws java.lang.Throwable { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.entity.LightningStrike getLightning() { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.event.weather.LightningStrikeEvent.Cause getCause() { throw new UnsupportedOperationException("stub"); }
    public boolean isCancelled() { throw new UnsupportedOperationException("stub"); }
    public void setCancelled(boolean p0) { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.event.HandlerList getHandlers() { throw new UnsupportedOperationException("stub"); }
    public static org.bukkit.event.HandlerList getHandlerList() { throw new UnsupportedOperationException("stub"); }
    public static enum Cause {
        COMMAND, CUSTOM, SPAWNER, TRIDENT, TRAP, WEATHER, ENCHANTMENT, UNKNOWN;
    }
}
