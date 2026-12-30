package org.bukkit.event.weather;

import java.util.Objects;
import org.bukkit.World;
import org.bukkit.event.Event;

/** Base class for synchronous weather proposals on an attached world. */
public abstract class WeatherEvent extends Event {
    protected World world;

    public WeatherEvent(World world) {
        this.world = Objects.requireNonNull(world, "world");
    }

    public final World getWorld() { return world; }
}
