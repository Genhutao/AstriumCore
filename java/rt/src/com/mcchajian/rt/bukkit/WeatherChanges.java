package com.mcchajian.rt.bukkit;

import com.mcchajian.rt.NativeBridge;
import org.bukkit.Bukkit;
import org.bukkit.event.weather.ThunderChangeEvent;
import org.bukkit.event.weather.WeatherChangeEvent;

/** The live weather state is owned by the tick thread. Propose both transitions before publishing either. */
record WeatherChanges(int flags, long clear, long rain, long thunder) {
    private static final int RAIN = 1;
    private static final int THUNDER = 2;
    // World time is shared by all loaded dimensions and native access enforces the tick thread.
    private static boolean notifying;

    static WeatherChanges current() {
        return new WeatherChanges(NativeBridge.worldtimeWeatherFlags(),
                NativeBridge.worldtimeWeatherDuration(0), NativeBridge.worldtimeWeatherDuration(1),
                NativeBridge.worldtimeWeatherDuration(2));
    }

    /** Called by the native clock on the primary thread, only for a proposed flag change. */
    static boolean natural(int next) {
        if (BukkitBridge.pluginManager() == null) return true;
        McWorld world = BukkitBridge.world(0);
        return world == null || current().allowed(world, next, WeatherChangeEvent.Cause.NATURAL);
    }

    static boolean command(McWorld world, int mode, int duration) {
        if (duration <= 0 || mode < 0 || mode > 2) throw new IllegalArgumentException("Invalid weather command");
        final int flags = mode == 0 ? 0 : mode == 1 ? RAIN : RAIN | THUNDER;
        final WeatherChanges old = current();
        if (!old.allowed(world, flags, WeatherChangeEvent.Cause.COMMAND)) return false;
        NativeBridge.worldtimeCommandWeather(mode, duration);
        return true;
    }

    void storm(McWorld world, boolean raining) {
        final int next = raining ? flags | RAIN : 0;
        if (allowed(world, next, WeatherChangeEvent.Cause.PLUGIN)) publish(next, 0, 0, raining ? thunder : 0);
    }

    void thunder(McWorld world, boolean thundering) {
        final int next = thundering ? RAIN | THUNDER : flags & ~THUNDER;
        if (allowed(world, next, WeatherChangeEvent.Cause.PLUGIN)) publish(next, 0, rain, 0);
    }

    void duration(McWorld world, int mode, int ticks) {
        if (ticks < 0) throw new IllegalArgumentException("Weather duration must not be negative");
        switch (mode) {
            case 0 -> {
                if (ticks == 0) publish(flags, 0, rain, thunder);
                else if (allowed(world, 0, WeatherChangeEvent.Cause.PLUGIN)) publish(0, ticks, 0, 0);
            }
            case 1 -> publish(flags, clear, ticks, thunder);
            case 2 -> publish(flags, clear, rain, ticks);
            default -> throw new IllegalArgumentException("Invalid weather timer");
        }
    }

    private static void publish(int flags, long clear, long rain, long thunder) {
        if (!NativeBridge.worldtimeApplyWeather(flags, clear, rain, thunder)) {
            throw new IllegalStateException("Weather state rejected by the world clock");
        }
    }

    private boolean allowed(McWorld world, int next, WeatherChangeEvent.Cause cause) {
        if (flags == next) return true;
        final var plugins = BukkitBridge.pluginManager();
        if (plugins == null) return true;
        if (!Bukkit.isPrimaryThread()) throw new IllegalStateException("Weather changes must run on the primary thread");
        if (notifying) return false; // A listener cannot recursively publish the pending transition.
        notifying = true;
        try {
            return notifyChanges(world, next, cause, plugins);
        } finally {
            notifying = false;
        }
    }

    private boolean notifyChanges(McWorld world, int next, WeatherChangeEvent.Cause cause,
                                  org.bukkit.plugin.SimplePluginManager plugins) {
        if (((flags ^ next) & RAIN) != 0) {
            final var event = new WeatherChangeEvent(world, (next & RAIN) != 0, cause);
            plugins.call(event);
            if (event.isCancelled() || !equals(current())) return false;
        }
        if (((flags ^ next) & THUNDER) != 0) {
            final var event = new ThunderChangeEvent(world, (next & THUNDER) != 0,
                    ThunderChangeEvent.Cause.valueOf(cause.name()));
            plugins.call(event);
            if (event.isCancelled() || !equals(current())) return false;
        }
        return true;
    }
}
