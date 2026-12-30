package org.astrium.probe;

import org.bukkit.World;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.weather.ThunderChangeEvent;
import org.bukkit.event.weather.WeatherChangeEvent;
import org.bukkit.plugin.java.JavaPlugin;

/** Only installed in weather_command_probe.py's private world. */
public final class WeatherStateProbe extends JavaPlugin implements Listener {
    private final StringBuilder events = new StringBuilder();
    private String policy = "accept";

    @Override public void onEnable() {
        getServer().getPluginManager().registerEvents(this, this);
    }

    private void append(String kind, Object cause, boolean target, World world) {
        if (events.length() < 1024) events.append(kind).append('/').append(cause).append('/').append(target)
                .append('/').append(world.hasStorm()).append('/').append(world.isThundering()).append(';');
    }

    @EventHandler public void rain(WeatherChangeEvent event) {
        append("rain", event.getCause(), event.toWeatherState(), event.getWorld());
        switch (policy) {
            case "rain" -> event.setCancelled(true);
            case "nested" -> event.getWorld().setStorm(event.toWeatherState());
            case "retime" -> event.getWorld().setWeatherDuration(129);
        }
    }

    @EventHandler public void thunder(ThunderChangeEvent event) {
        append("thunder", event.getCause(), event.toThunderState(), event.getWorld());
        if (policy.equals("thunder")) event.setCancelled(true);
    }

    @Override public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof Player player) || !player.isOp()) return false;
        World world = player.getWorld();
        try {
            if (args.length == 2) {
                switch (args[0]) {
                    case "policy" -> {
                        events.setLength(0);
                        policy = args[1];
                        sender.sendMessage("WEATHER policy=" + policy);
                        return true;
                    }
                    case "rain" -> world.setStorm(Boolean.parseBoolean(args[1]));
                    case "thunder" -> world.setThundering(Boolean.parseBoolean(args[1]));
                    case "rain_ticks" -> world.setWeatherDuration(Integer.parseInt(args[1]));
                    case "thunder_ticks" -> world.setThunderDuration(Integer.parseInt(args[1]));
                    case "clear_ticks" -> world.setClearWeatherDuration(Integer.parseInt(args[1]));
                    default -> { return false; }
                }
            }
            sender.sendMessage("WEATHER rain=" + world.hasStorm() + " thunder=" + world.isThundering()
                    + " clear=" + world.isClearWeather() + " ticks=" + world.getClearWeatherDuration()
                    + "/" + world.getWeatherDuration() + "/" + world.getThunderDuration() + " events=" + events);
        } catch (IllegalArgumentException invalid) {
            sender.sendMessage("WEATHER rejected " + invalid.getMessage());
        }
        return true;
    }
}
