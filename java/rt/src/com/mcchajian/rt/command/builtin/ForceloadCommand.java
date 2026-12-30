package com.mcchajian.rt.command.builtin;

import java.util.ArrayList;
import java.util.List;
import org.bukkit.Chunk;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.command.CommandSender;

/**
 * Persistent forced chunks in the command's execution world. A pair of integers
 * retains AstriumCore's original chunk units. Ranges and relative positions use
 * block units. The existing x z y form also uses blocks.
 */
public final class ForceloadCommand implements BuiltinCommand {
    @Override public String name() { return "forceload"; }
    @Override public String permission() { return "minecraft.command.forceload"; }
    @Override public List<String> aliases() { return List.of(); }
    @Override public String description() { return "强制加载当前维度的区块，保存后重启恢复"; }
    @Override public String usage() {
        return "/forceload add|remove <cx> <cz> | add|remove <x1> <z1> <x2> <z2>"
                + " | remove all | query [<cx> <cz>]";
    }

    @Override
    public boolean execute(CommandSender sender, String label, String[] args) {
        if (args.length == 0) return CommandSupport.usage(sender, this);
        String action = CommandSupport.lower(args[0]);
        boolean add = "add".equals(action), query = "query".equals(action);
        if (!add && !query && !"remove".equals(action)) return CommandSupport.usage(sender, this);
        try {
            World world = CommandSupport.world(sender);
            if (world == null) return CommandSupport.error(sender, "No world is available.");
            if (query && args.length == 1) {
                var chunks = world.getForceLoadedChunks();
                if (chunks.isEmpty()) {
                    CommandSupport.send(sender, "No chunks are force-loaded in " + world.getName());
                } else {
                    CommandSupport.send(sender, chunks.size() + " chunk(s) force-loaded in " + world.getName());
                    for (Chunk c : chunks) CommandSupport.send(sender, "  " + pair(c.getX(), c.getZ()));
                }
                return true;
            }
            if ("remove".equals(action) && args.length == 2 && "all".equalsIgnoreCase(args[1])) {
                var chunks = world.getForceLoadedChunks();
                for (Chunk c : chunks) c.setForceLoaded(false);
                CommandSupport.send(sender, "Removed force-load for " + chunks.size() + " chunk(s) in " + world.getName());
                return true;
            }
            Location origin = ExecuteCommand.commandOrigin(sender);
            if (!query && args.length == 5) return range(sender, world, args, origin, add);
            int x, z;
            if (args.length == 1) {
                if (origin == null) return CommandSupport.error(sender, "Console must specify coordinates");
                x = origin.getBlockX() >> 4;
                z = origin.getBlockZ() >> 4;
            } else if (args.length == 3 && !args[1].startsWith("~") && !args[2].startsWith("~")) {
                x = Integer.parseInt(args[1]);
                z = Integer.parseInt(args[2]);
                if (x < -1875000 || x >= 1875000 || z < -1875000 || z >= 1875000) {
                    throw new NumberFormatException();
                }
            } else if (args.length == 3 || args.length == 4) {
                x = blockChunk(args[1], origin, true);
                z = blockChunk(args[2], origin, false);
                if (args.length == 4) {
                    Double y = CommandSupport.parseDouble(args[3]);
                    if (y == null || y < world.getMinHeight() || y >= world.getMaxHeight()) {
                        return CommandSupport.error(sender, "Y outside build height");
                    }
                }
            } else {
                return CommandSupport.usage(sender, this);
            }
            final String at = pair(x, z);
            if (query) {
                CommandSupport.send(sender, "Chunk " + at + " is " + (world.isChunkForceLoaded(x, z)
                        ? "" : "not ") + "force-loaded in " + world.getName());
            } else if (!add && !world.isChunkForceLoaded(x, z)) {
                CommandSupport.send(sender, "Chunk " + at + " was not force-loaded");
            } else {
                try {
                    world.setChunkForceLoaded(x, z, add);
                } catch (IllegalStateException error) {
                    return CommandSupport.error(sender, (add ? "Could not force-load chunk "
                            : "Could not remove force-load for chunk ") + at + " in " + world.getName());
                }
                CommandSupport.send(sender, (add ? "Force-loaded chunk " : "Removed force-load for chunk ") + at);
            }
            return true;
        } catch (NumberFormatException error) {
            return CommandSupport.error(sender, "Invalid chunk coordinates");
        } catch (LinkageError | RuntimeException error) {
            return CommandSupport.error(sender, "Cannot update forced chunks (" + error.getMessage() + ")");
        }
    }

    private static String pair(int x, int z) { return "(" + x + ", " + z + ")"; }

    private static int blockChunk(String token, Location origin, boolean x) {
        boolean relative = token.startsWith("~");
        if (relative && origin == null) throw new NumberFormatException();
        String offset = relative ? token.substring(1) : token;
        double value = relative && offset.isEmpty() ? 0 : Double.parseDouble(offset);
        if (relative) value += x ? origin.getX() : origin.getZ();
        if (!Double.isFinite(value) || value < -30000000 || value >= 30000000) throw new NumberFormatException();
        return ((int) Math.floor(value)) >> 4;
    }

    private static boolean range(CommandSender sender, World world, String[] args, Location origin, boolean add) {
        int ax = blockChunk(args[1], origin, true), az = blockChunk(args[2], origin, false);
        int bx = blockChunk(args[3], origin, true), bz = blockChunk(args[4], origin, false);
        long size = (Math.abs((long) ax - bx) + 1) * (Math.abs((long) az - bz) + 1);
        if (size > 256) return CommandSupport.error(sender, "Too many chunks (" + size + ", maximum is 256)");
        var changed = new ArrayList<Long>();
        try {
            for (int x = Math.min(ax, bx); x <= Math.max(ax, bx); ++x) {
                for (int z = Math.min(az, bz); z <= Math.max(az, bz); ++z) {
                    if (world.isChunkForceLoaded(x, z) == add) continue;
                    world.setChunkForceLoaded(x, z, add);
                    changed.add(Chunk.getChunkKey(x, z));
                }
            }
        } catch (RuntimeException failure) {
            // Do not undo tickets already present before this command.
            for (long key : changed) world.setChunkForceLoaded((int) key, (int) (key >>> 32), !add);
            throw failure;
        }
        CommandSupport.send(sender, (add ? "Force-loaded " : "Removed force-load for ")
                + changed.size() + " chunk(s) in " + world.getName());
        return true;
    }

    @Override public List<String> tabComplete(CommandSender sender, String[] args) {
        if (args.length == 1) {
            String prefix = CommandSupport.lower(args[0]);
            return List.of("add", "remove", "query").stream().filter(s -> s.startsWith(prefix)).toList();
        }
        if (args.length == 2 && "remove".equalsIgnoreCase(args[0])
                && "all".startsWith(CommandSupport.lower(args[1]))) return List.of("all");
        return List.of();
    }
}
