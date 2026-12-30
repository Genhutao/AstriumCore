package org.bukkit.event.weather;

import java.util.Objects;
import org.bukkit.World;
import org.bukkit.event.Cancellable;
import org.bukkit.event.HandlerList;

/** Cancellation prevents the proposed change before any weather timers are updated. */
public class WeatherChangeEvent extends WeatherEvent implements Cancellable {
    public enum Cause { COMMAND, NATURAL, SLEEP, PLUGIN, UNKNOWN }

    private static final HandlerList HANDLERS = new HandlerList();
    private final boolean state;
    private final Cause cause;
    private boolean cancelled;

    public WeatherChangeEvent(World world, boolean state) {
        this(world, state, Cause.UNKNOWN);
    }

    public WeatherChangeEvent(World world, boolean state, Cause cause) {
        super(world);
        this.state = state;
        this.cause = Objects.requireNonNull(cause, "cause");
    }

    public boolean toWeatherState() { return state; }
    public Cause getCause() { return cause; }
    @Override public boolean isCancelled() { return cancelled; }
    @Override public void setCancelled(boolean cancelled) { this.cancelled = cancelled; }
    @Override public HandlerList getHandlers() { return HANDLERS; }
    public static HandlerList getHandlerList() { return HANDLERS; }
}
