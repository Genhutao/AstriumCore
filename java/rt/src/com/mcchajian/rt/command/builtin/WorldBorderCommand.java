package com.mcchajian.rt.command.builtin;

import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.WorldBorder;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

import com.mcchajian.rt.bukkit.McWorldBorder;

/** Executes /worldborder against the world's shared, network-synchronized border. */
public final class WorldBorderCommand implements BuiltinCommand {

    private static final List<String> ACTIONS = List.of("add", "center", "damage", "get", "set", "warning");
    private static final List<String> DAMAGE_ACTIONS = List.of("amount", "buffer");
    private static final List<String> WARNING_ACTIONS = List.of("distance", "time");
    private static final String NUMBER = "-?(?:[0-9]+(?:\\.[0-9]*)?|\\.[0-9]+)";
    private static final Pattern DECIMAL = Pattern.compile(NUMBER);
    private static final Pattern DURATION = Pattern.compile("(" + NUMBER + ")([dst]?)");
    private static final int TICKS_PER_SECOND = 20;
    private static final int TICKS_PER_DAY = 24000;

    @Override
    public String name() {
        return "worldborder";
    }

    @Override
    public String permission() {
        return "minecraft.command.worldborder";
    }

    @Override
    public List<String> aliases() {
        return List.of();
    }

    @Override
    public String usage() {
        return "/worldborder get | set <distance> [time] | add <distance> [time] | center <x> <z>"
                + " | damage <amount|buffer> <value> | warning <distance|time> <value>";
    }

    @Override
    public String description() {
        return "读取或修改世界边界";
    }

    @Override
    public boolean execute(final CommandSender sender, final String label, final String[] args) {
        if (args.length == 0) {
            return CommandSupport.usage(sender, this);
        }
        final String action = CommandSupport.lower(args[0]);
        final boolean valid = switch (action) {
            case "get" -> args.length == 1;
            case "add", "set" -> args.length == 2 || args.length == 3;
            case "center", "damage", "warning" -> args.length == 3;
            default -> false;
        };
        if (!valid) {
            return CommandSupport.usage(sender, this);
        }
        final World world = CommandSupport.world(sender);
        if (world == null) {
            return CommandSupport.error(sender, "No world is available.");
        }
        try {
            final WorldBorder border = world.getWorldBorder();
            if (border == null) {
                return CommandSupport.error(sender, "World border is unavailable.");
            }
            return switch (action) {
                case "get" -> success(sender, "The world border is currently %.0f block(s) wide", border.getSize());
                case "add", "set" -> resize(sender, border, args, action.equals("add"));
                case "center" -> center(sender, world, border, args[1], args[2]);
                case "damage" -> damage(sender, border, CommandSupport.lower(args[1]), args[2]);
                case "warning" -> warning(sender, border, CommandSupport.lower(args[1]), args[2]);
                default -> CommandSupport.usage(sender, this);
            };
        } catch (UnsupportedOperationException ex) {
            return CommandSupport.error(sender, "World border is unavailable: " + ex.getMessage());
        }
    }

    private static boolean resize(final CommandSender sender, final WorldBorder border,
                                  final String[] args, final boolean add) {
        final Double distance = parseDecimal(args[1]);
        final double maxSize = border.getMaxSize();
        if (distance == null || Math.abs(distance) > maxSize) {
            return CommandSupport.error(sender, "Invalid world border distance: " + args[1]);
        }
        final Integer requestedTicks = args.length == 3 ? parseDuration(args[2]) : Integer.valueOf(0);
        if (requestedTicks == null) {
            return CommandSupport.error(sender, "Invalid world border duration: " + args[2]);
        }
        final double current = border.getSize();
        final double target = add ? current + distance : distance;
        if (target == current) {
            return CommandSupport.error(sender, "Nothing changed. The world border is already that size");
        }
        if (target < 1.0) {
            return CommandSupport.error(sender, "World border cannot be smaller than 1 block wide");
        }
        if (target > maxSize) {
            return CommandSupport.error(sender, String.format(Locale.ROOT,
                    "World border cannot be bigger than %.0f blocks wide", maxSize));
        }

        long ticks = requestedTicks;
        // A timed add extends the remaining transition. An add without a time is immediate.
        if (add && args.length == 3 && border instanceof McWorldBorder runtimeBorder) {
            final long remaining = runtimeBorder.getLerpTime();
            if (remaining > Integer.MAX_VALUE - ticks) {
                return CommandSupport.error(sender, "World border transition cannot exceed "
                        + Integer.MAX_VALUE + " ticks");
            }
            ticks += remaining;
        }
        if (ticks == 0) {
            border.setSize(target);
            return success(sender, "Set the world border to %.1f block(s) wide", target);
        }
        border.changeSize(target, ticks);
        if (target > current) {
            return success(sender, "Growing the world border to %.1f blocks wide over %.2f seconds",
                    target, seconds(ticks));
        }
        return success(sender, "Shrinking the world border to %.1f block(s) wide over %.2f second(s)",
                target, seconds(ticks));
    }

    private static boolean center(final CommandSender sender, final World world, final WorldBorder border,
                                  final String xToken, final String zToken) {
        double originX = 0.0;
        double originZ = 0.0;
        if (xToken.startsWith("~") || zToken.startsWith("~")) {
            final Player player = CommandSupport.senderPlayer(sender);
            final Location origin = player == null ? world.getSpawnLocation() : player.getLocation();
            if (origin == null) {
                return CommandSupport.error(sender, "No position is available for relative coordinates.");
            }
            originX = player == null ? origin.getBlockX() : origin.getX();
            originZ = player == null ? origin.getBlockZ() : origin.getZ();
        }
        final Float x = centerCoordinate(xToken, originX);
        final Float z = centerCoordinate(zToken, originZ);
        if (x == null || z == null) {
            return CommandSupport.error(sender, "Invalid world border coordinate: " + (x == null ? xToken : zToken));
        }
        final double limit = border.getMaxCenterCoordinate();
        if (Math.abs(x) > limit || Math.abs(z) > limit) {
            return CommandSupport.error(sender, String.format(Locale.ROOT,
                    "World border cannot be further out than %.0f blocks", limit));
        }
        final Location current = border.getCenter();
        if (x == current.getX() && z == current.getZ()) {
            return CommandSupport.error(sender, "Nothing changed. The world border is already centered there");
        }
        border.setCenter(x, z);
        return success(sender, "Set the center of the world border to %.2f, %.2f", x, z);
    }

    private static Float centerCoordinate(final String token, final double origin) {
        final boolean relative = token.startsWith("~");
        final String number = relative ? token.substring(1) : token;
        final Double offset = relative && number.isEmpty() ? Double.valueOf(0.0) : parseDecimal(number);
        if (offset == null) {
            return null;
        }
        // Vec2Argument offsets absolute integers to block centers and then narrows x/z to floats.
        final double base = relative ? origin : (number.indexOf('.') < 0 ? 0.5 : 0.0);
        final float coordinate = (float) (offset + base);
        return Float.isFinite(coordinate) ? Float.valueOf(coordinate) : null;
    }

    private boolean damage(final CommandSender sender, final WorldBorder border,
                           final String action, final String value) {
        if (!DAMAGE_ACTIONS.contains(action)) {
            return CommandSupport.usage(sender, this);
        }
        final Float amount = parseFloat(value);
        if (amount == null || amount < 0.0f) {
            return CommandSupport.error(sender, "Invalid world border damage value: " + value);
        }
        if (action.equals("amount")) {
            if (amount == border.getDamageAmount()) {
                return CommandSupport.error(sender, "Nothing changed. The world border damage is already that amount");
            }
            border.setDamageAmount(amount);
            return success(sender, "Set the world border damage to %.2f per block each second", amount);
        }
        if (amount == border.getDamageBuffer()) {
            return CommandSupport.error(sender, "Nothing changed. The world border damage buffer is already that distance");
        }
        border.setDamageBuffer(amount);
        return success(sender, "Set the world border damage buffer to %.2f block(s)", amount);
    }

    private boolean warning(final CommandSender sender, final WorldBorder border,
                            final String action, final String value) {
        switch (action) {
            case "distance": {
                final Integer blocks = CommandSupport.parseInt(value);
                if (blocks == null || blocks < 0) {
                    return CommandSupport.error(sender, "Invalid world border warning distance: " + value);
                }
                if (blocks == border.getWarningDistance()) {
                    return CommandSupport.error(sender, "Nothing changed. The world border warning is already that distance");
                }
                border.setWarningDistance(blocks);
                return success(sender, "Set the world border warning distance to %d block(s)", blocks);
            }
            case "time": {
                final Integer ticks = parseDuration(value);
                if (ticks == null) {
                    return CommandSupport.error(sender, "Invalid world border warning time: " + value);
                }
                if (ticks == border.getWarningTimeTicks()) {
                    return CommandSupport.error(sender,
                            "Nothing changed. The world border warning is already that amount of time");
                }
                border.setWarningTimeTicks(ticks);
                return success(sender, "Set the world border warning time to %.2f second(s)", seconds(ticks));
            }
            default:
                return CommandSupport.usage(sender, this);
        }
    }

    private static Double parseDecimal(final String value) {
        return DECIMAL.matcher(value).matches() ? CommandSupport.parseDouble(value) : null;
    }

    private static Float parseFloat(final String value) {
        if (!DECIMAL.matcher(value).matches()) {
            return null;
        }
        final float number = Float.parseFloat(value);
        return Float.isFinite(number) ? Float.valueOf(number) : null;
    }

    /** 1.21.11 TimeArgument accepts bare ticks or t/s/d and rounds to whole ticks. */
    private static Integer parseDuration(final String token) {
        final Matcher matcher = DURATION.matcher(token);
        if (!matcher.matches()) {
            return null;
        }
        final float value = Float.parseFloat(matcher.group(1));
        if (!Float.isFinite(value)) {
            return null;
        }
        final int scale = switch (matcher.group(2)) {
            case "s" -> TICKS_PER_SECOND;
            case "d" -> TICKS_PER_DAY;
            default -> 1;
        };
        final int ticks = Math.round(value * scale);
        return ticks >= 0 ? Integer.valueOf(ticks) : null;
    }

    private static double seconds(final long ticks) {
        return (double) ticks / TICKS_PER_SECOND;
    }

    private static boolean success(final CommandSender sender, final String format, final Object... args) {
        CommandSupport.send(sender, String.format(Locale.ROOT, format, args));
        return true;
    }

    @Override
    public List<String> tabComplete(final CommandSender sender, final String[] args) {
        if (args.length == 1) {
            return ACTIONS;
        }
        final String action = args.length == 0 ? "" : CommandSupport.lower(args[0]);
        if (args.length == 2) {
            return switch (action) {
                case "damage" -> DAMAGE_ACTIONS;
                case "warning" -> WARNING_ACTIONS;
                case "center" -> List.of("~");
                default -> List.of();
            };
        }
        if (args.length == 3 && action.equals("center")) {
            return List.of("~");
        }
        if (args.length == 3 && (action.equals("add") || action.equals("set")
                || (action.equals("warning") && CommandSupport.lower(args[1]).equals("time")))) {
            final Matcher matcher = DURATION.matcher(args[2]);
            if (matcher.matches()) {
                final String number = matcher.group(1);
                return List.of(number + "d", number + "s", number + "t");
            }
        }
        return List.of();
    }
}
