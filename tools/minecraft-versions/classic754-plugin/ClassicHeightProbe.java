package probe;

import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Biome;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.plugin.java.JavaPlugin;

/** Public Paper APIs only. Run against the disposable dedicated test world. */
public final class ClassicHeightProbe extends JavaPlugin implements Listener {
    private int invalidEvents;

    @Override public void onEnable() {
        getServer().getPluginManager().registerEvents(this, this);
    }

    @EventHandler public void onPlace(BlockPlaceEvent event) {
        int y = event.getBlockPlaced().getY();
        if (y < 0 || y >= 256) invalidEvents++;
    }

    private static void check(boolean ok, String test) {
        if (!ok) throw new IllegalStateException(test);
    }

    @Override public boolean onCommand(CommandSender sender, Command cmd, String name, String[] args) {
        if (!(sender instanceof Player player) || !player.isOp() || args.length != 1) return false;
        boolean create = args[0].equals("write");
        if (!create && !args[0].equals("read")) return false;
        World world = player.getWorld();
        check(world.getMinHeight() == 0 && world.getMaxHeight() == 256, "build height");
        for (int y : new int[]{-1, 256}) {
            check(!world.setSpawnLocation(11, y, 8), "invalid spawn accepted");
            try {
                world.setBiome(12, y, 12, Biome.DESERT);
                throw new IllegalStateException("invalid biome accepted");
            } catch (IllegalArgumentException expected) { }
            try {
                world.getBlockAt(11, y, 8).setType(Material.GOLD_BLOCK, false);
                check(world.getBlockAt(11, y, 8).getType().isAir(), "invalid block accepted");
            } catch (IllegalArgumentException expected) { }
        }
        check(invalidEvents == 0 && world.getSpawnLocation().getBlockY() == 4, "invalid mutation");
        for (int y : new int[]{0, 255}) {
            final Biome biome = y == 0 ? Biome.DESERT : Biome.FOREST;
            if (create) {
                world.getBlockAt(11, y, 8).setType(Material.GOLD_BLOCK, false);
                world.setBiome(12, y, 12, biome);
            }
            check(world.getBlockAt(11, y, 8).getType() == Material.GOLD_BLOCK, "boundary block " + y);
            check(world.getBiome(12, y, 12).getKey().equals(biome.getKey()), "boundary biome " + y);
        }
        sender.sendMessage("HEIGHT_OK " + args[0] + " y=0..255 block=gold biomes=desert,forest invalidEvents=0");
        return true;
    }
}
