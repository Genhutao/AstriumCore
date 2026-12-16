package com.mcchajian.rt.command.builtin;

import java.util.List;
import java.util.regex.Pattern;

import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

/** 1.21.11: setworldspawn [block_pos [rotation]]. Permission is checked by BuiltinCommandAdapter. */
public final class SetWorldSpawnCommand implements BuiltinCommand {
    // Brigadier readDouble accepts decimal notation, not Java suffixes, exponents or NaN.
    private static final Pattern DECIMAL = Pattern.compile("-?(?:[0-9]+(?:\\.[0-9]*)?|\\.[0-9]+)");

    @Override public String name() { return "setworldspawn"; }
    @Override public String permission() { return "minecraft.command.setworldspawn"; }
    /** The vanilla command tree exposes only /setworldspawn; /spawnpoint targets individual players. */
    @Override public List<String> aliases() { return List.of(); }
    @Override public String description() { return "设置世界出生点和朝向"; }
    @Override public String usage() { return "/setworldspawn [x y z [yaw pitch]]"; }

    @Override
    public boolean execute(final CommandSender sender, final String label, final String[] args) {
        if (args.length != 0 && args.length != 3 && args.length != 5) {
            return CommandSupport.usage(sender, this);
        }
        final World world = CommandSupport.world(sender);
        if (world == null) return CommandSupport.error(sender, "No world is available.");
        try {
            final Player player = CommandSupport.senderPlayer(sender);
            // McEntity.getLocation() supplies xyz only. Read the sender's actual rotation
            // (also honors execute rotated); console starts at the spawn block facing zero.
            final Location source = player == null ? world.getSpawnLocation() : player.getLocation();
            source.setYaw(player == null ? 0 : player.getYaw());
            source.setPitch(player == null ? 0 : player.getPitch());
            final Location pos = args.length == 0 ? source : position(source, args);
            final float yaw = args.length == 5 ? (float) coordinate(args[3], source.getYaw(), false) : 0;
            final float pitch = args.length == 5 ? (float) coordinate(args[4], source.getPitch(), false) : 0;
            if (!Float.isFinite(yaw) || !Float.isFinite(pitch)) throw new NumberFormatException();
            final int x = pos.getBlockX(), y = pos.getBlockY(), z = pos.getBlockZ();
            if (!world.setSpawnLocation(new Location(world, x, y, z, yaw, pitch))) {
                return CommandSupport.error(sender, "That position is outside the allowed boundaries.");
            }
            // Report the normalized angles of this command, not a subsequent writer's spawn.
            CommandSupport.send(sender, "Set the world spawn point to " + x + ", " + y + ", " + z
                    + " [" + Location.normalizeYaw(yaw) + ", " + Location.normalizePitch(pitch)
                    + "] in minecraft:overworld");
            return true;
        } catch (NumberFormatException invalid) {
            return CommandSupport.error(sender, "Invalid position or rotation for /setworldspawn");
        } catch (UnsupportedOperationException | IllegalStateException unavailable) {
            return CommandSupport.error(sender, "Cannot set world spawn: " + unavailable.getMessage());
        }
    }

    private static double decimal(final String text) {
        if (!DECIMAL.matcher(text).matches()) throw new NumberFormatException();
        final double value = Double.parseDouble(text);
        if (!Double.isFinite(value)) throw new NumberFormatException();
        return value;
    }

    private static double coordinate(final String token, final double base, final boolean block) {
        if (token.startsWith("~")) return token.length() == 1 ? base : base + decimal(token.substring(1));
        if (!block) return decimal(token);
        if (!token.matches("-?[0-9]+")) throw new NumberFormatException();
        return Integer.parseInt(token);
    }

    private static double local(final String token) {
        if (!token.startsWith("^")) throw new NumberFormatException();
        return token.length() == 1 ? 0 : decimal(token.substring(1));
    }

    // Sample Mth's 65536-step sine table without keeping a second copy. Precision
    // matters for floor() at block boundaries, especially at cardinal rotations.
    private static float trig(final float degrees, final boolean cosine) {
        final double scale = 10430.378350470453;
        final float rad = degrees * (float) (Math.PI / 180.0);
        final long index = (long) (rad * scale + (cosine ? 16384 : 0));
        return (float) Math.sin((index & 65535L) / scale);
    }

    private static Location position(final Location origin, final String[] args) {
        if (!args[0].startsWith("^")) {
            return new Location(origin.getWorld(), coordinate(args[0], origin.getX(), true),
                    coordinate(args[1], origin.getY(), true), coordinate(args[2], origin.getZ(), true));
        }
        // Vec3.applyLocalCoordinatesToRotation: forward, up, left = up cross forward.
        final double left = local(args[0]), up = local(args[1]), forward = local(args[2]);
        final float yaw = origin.getYaw() + 90, pitch = -origin.getPitch();
        final float cx = trig(yaw, true), sz = trig(yaw, false);
        final float f = trig(pitch, true), u = trig(pitch + 90, true);
        final double fx = cx * f, fy = trig(pitch, false), fz = sz * f;
        final double ux = cx * u, uy = trig(pitch + 90, false), uz = sz * u;
        return origin.clone().add(fx * forward + ux * up + (uy * fz - uz * fy) * left,
                fy * forward + uy * up + (uz * fx - ux * fz) * left,
                fz * forward + uz * up + (ux * fy - uy * fx) * left);
    }

    @Override
    public List<String> tabComplete(final CommandSender sender, final String[] args) {
        if (args.length <= 3) return List.of(args.length > 0 && args[0].startsWith("^") ? "^" : "~");
        return args.length <= 5 ? List.of("~", "0") : List.of();
    }
}
