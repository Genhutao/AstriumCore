package com.mcchajian.rt.command.builtin;

import java.util.List;
import java.util.concurrent.ThreadLocalRandom;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.bukkit.World;
import org.bukkit.command.CommandSender;

import com.mcchajian.rt.bukkit.McWorld;

/** Changes the live weather of the world hosted by the native runtime. */
public final class WeatherCommand implements BuiltinCommand {

    // The order matches mc_worldtime_weather_mode in worldtime.h.
    private static final List<String> MODES = List.of("clear", "rain", "thunder");
    private static final List<String> UNITS = List.of("d", "s", "t");
    // Brigadier's readFloat accepts digits, '-' and '.', followed by TimeArgument's unit.
    private static final Pattern DURATION = Pattern.compile("([0-9.\\-]+)([dst]?)");

    @Override
    public String name() {
        return "weather";
    }

    @Override
    public String permission() {
        return "minecraft.command.weather";
    }

    @Override
    public List<String> aliases() {
        return List.of();
    }

    @Override
    public String usage() {
        return "/weather <clear|rain|thunder> [duration]";
    }

    @Override
    public String description() {
        return "修改世界天气";
    }

    @Override
    public boolean execute(final CommandSender sender, final String label, final String[] args) {
        if (args.length < 1 || args.length > 2) {
            return CommandSupport.usage(sender, this);
        }
        final String mode = args[0];
        final int nativeMode = MODES.indexOf(mode);
        if (nativeMode < 0) {
            return CommandSupport.error(sender, "Unknown weather mode: " + mode
                    + " (expected clear|rain|thunder)");
        }
        final int duration;
        if (args.length == 2) {
            duration = durationTicks(args[1]);
            if (duration < 1) {
                return CommandSupport.error(sender, "Invalid weather duration: " + args[1]
                        + " (expected at least 1 tick, with optional t, s, or d suffix)");
            }
        } else {
            duration = defaultDuration(mode);
        }

        final World world = CommandSupport.world(sender);
        if (world == null) {
            return CommandSupport.error(sender, "No world is available.");
        }
        if (!(world instanceof McWorld live)) {
            return CommandSupport.error(sender, "World weather is unavailable for this world.");
        }
        try {
            if (!live.commandWeather(nativeMode, duration)) {
                return CommandSupport.error(sender, "Weather change cancelled.");
            }
        } catch (UnsatisfiedLinkError | IllegalStateException ex) {
            return CommandSupport.error(sender, "World weather is unavailable: " + ex.getMessage());
        }
        final String weather = "thunder".equals(mode) ? "rain & thunder" : mode;
        CommandSupport.send(sender, "Set the weather to " + weather);
        return true;
    }

    private static int durationTicks(final String token) {
        final Matcher match = DURATION.matcher(token);
        if (!match.matches()) {
            return 0;
        }
        final int ticksPerUnit = switch (match.group(2)) {
            case "d" -> 24000;
            case "s" -> 20;
            default -> 1;
        };
        try {
            return Math.round(Float.parseFloat(match.group(1)) * ticksPerUnit);
        } catch (NumberFormatException ex) {
            return 0;
        }
    }

    private static int defaultDuration(final String mode) {
        // Vanilla uses the world's RAIN_DELAY, RAIN_DURATION or THUNDER_DURATION respectively.
        final ThreadLocalRandom random = ThreadLocalRandom.current();
        return switch (mode) {
            case "clear" -> random.nextInt(12000, 180001);
            case "rain" -> random.nextInt(12000, 24001);
            case "thunder" -> random.nextInt(3600, 15601);
            default -> throw new IllegalArgumentException("Unknown weather mode: " + mode);
        };
    }

    @Override
    public List<String> tabComplete(final CommandSender sender, final String[] args) {
        if (args.length == 1) {
            return MODES;
        }
        if (args.length == 2 && MODES.contains(args[0])) {
            final Matcher match = DURATION.matcher(args[1]);
            if (match.matches()) {
                final String number = match.group(1);
                try {
                    Float.parseFloat(number);
                    return UNITS.stream().map(unit -> number + unit).toList();
                } catch (NumberFormatException ex) {
                    return List.of();
                }
            }
        }
        return List.of();
    }
}
