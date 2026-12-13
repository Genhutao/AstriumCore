package org.bukkit.event.weather;

public class WeatherChangeEvent extends org.bukkit.event.weather.WeatherEvent implements org.bukkit.event.Cancellable {
    private static final org.bukkit.event.HandlerList HANDLER_LIST = null;
    private final boolean newWeatherState = false;
    private final org.bukkit.event.weather.WeatherChangeEvent.Cause cause = null;
    private boolean cancelled = false;
    public WeatherChangeEvent() throws java.lang.Throwable { throw new UnsupportedOperationException("stub"); }
    public boolean toWeatherState() { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.event.weather.WeatherChangeEvent.Cause getCause() { throw new UnsupportedOperationException("stub"); }
    public boolean isCancelled() { throw new UnsupportedOperationException("stub"); }
    public void setCancelled(boolean p0) { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.event.HandlerList getHandlers() { throw new UnsupportedOperationException("stub"); }
    public static org.bukkit.event.HandlerList getHandlerList() { throw new UnsupportedOperationException("stub"); }
    public static enum Cause {
        COMMAND, NATURAL, SLEEP, PLUGIN, UNKNOWN;
    }
}
