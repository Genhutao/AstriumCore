package probe;

import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.plugin.java.JavaPlugin;

/** Public API only. Use an isolated world and keep time frozen during a sweep. */
public final class DaylightProbe extends JavaPlugin {
    private static final int X = 5, Y = 232, Z = 6;

    private static World world(String name) {
        World world = Bukkit.getWorld(name);
        if (world == null || (!world.isChunkLoaded(0, 0) && !world.loadChunk(0, 0, true))) {
            throw new IllegalStateException("missing-" + name);
        }
        return world;
    }

    private static String sample(World world) {
        Block sky = world.getBlockAt(X, Y, Z);
        return sky.getLightFromSky() + "/" + sky.getLightFromBlocks() + "/" +
                sky.getLightLevel() + "/" + world.isDayTime();
    }

    private static void dimensions() {
        for (String name : new String[]{"world", "world_nether", "world_the_end"}) {
            World world = world(name);
            boolean fixed = world.getEnvironment() != World.Environment.NORMAL;
            boolean sky = world.getEnvironment() != World.Environment.NETHER;
            int raw = sky ? 15 : 0;
            Block air = world.getBlockAt(X, Y, Z);
            Block roof = world.getBlockAt(X + 3, Y, Z);
            var snapshot = air.getChunk().getChunkSnapshot(false, false, false, true);
            var empty = world.getEmptyChunkSnapshot(0, 0, false, false);
            if (world.isFixedTime() != fixed || world.hasSkyLight() != sky ||
                    air.getLightFromSky() != raw || air.getLightFromBlocks() != 0 ||
                    snapshot.getBlockSkyLight(X, Y, Z) != raw || empty.getBlockSkyLight(X, Y, Z) != raw ||
                    roof.getLightFromSky() != 0 || snapshot.getBlockSkyLight(X + 3, Y, Z) != 0 ||
                    fixed && (world.isDayTime() || air.getLightLevel() != raw)) {
                throw new AssertionError("world=" + name + " air=" + sample(world) +
                        " sky=" + world.hasSkyLight() + " fixed=" + world.isFixedTime() +
                        " snapshot=" + snapshot.getBlockSkyLight(X, Y, Z) +
                        " empty=" + empty.getBlockSkyLight(X, Y, Z) +
                        " roof=" + roof.getLightFromSky() + "/" + snapshot.getBlockSkyLight(X + 3, Y, Z));
            }
        }
    }

    private static String scan(World world, int start, int end) {
        if (start < 0 || end <= start || end > 24000) throw new IllegalArgumentException("range");
        int scale = world.hasStorm() ? (world.isThundering() ? 121 : 176) : 256;
        Block air = world.getBlockAt(X, Y, Z);
        long saved = world.getFullTime();
        int daytime = 0;
        try {
            for (int tick = start; tick < end; ++tick) {
                world.setFullTime(tick);
                int distance = Math.abs(tick - 6000);
                int daylight = Math.clamp(7670 - Math.min(distance, 24000 - distance), 0, 1803);
                int denominator = 1803 * 256;
                int darken = 11 * (denominator - daylight * scale) / denominator;
                boolean day = world.isDayTime();
                int effective = air.getLightLevel();
                if (world.getTime() != tick || day != (darken < 4) || effective != 15 - darken ||
                        air.getLightFromSky() != 15) {
                    throw new AssertionError("tick=" + tick + " day=" + day + " light=" + effective +
                            " expected=" + (15 - darken) + " scale=" + scale);
                }
                if (day) ++daytime;
            }
        } finally {
            world.setFullTime(saved);
        }
        return "ticks=" + (end - start) + " day=" + daytime + " scale=" + scale;
    }

    @Override public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        try {
            World world = world("world");
            if (args.length == 2) {
                String result = scan(world, Integer.parseInt(args[0]), Integer.parseInt(args[1]));
                sender.sendMessage("DL " + result + " end");
            } else {
                if (args.length == 1 && "dimensions".equals(args[0])) dimensions();
                sender.sendMessage("DL at=" + world.getTime() + " over=" + sample(world) +
                        " nether=" + sample(world("world_nether")) + " ender=" + sample(world("world_the_end")) +
                        " rain=" + world.hasStorm() + " thunder=" + world.isThundering() + " end");
            }
        } catch (RuntimeException | AssertionError | LinkageError failure) {
            failure.printStackTrace();
            sender.sendMessage("PROBE ERROR " + failure);
        }
        return true;
    }
}
