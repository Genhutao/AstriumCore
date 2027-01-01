package probe;

import java.util.TreeSet;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.CreatureSpawnEvent;
import org.bukkit.plugin.java.JavaPlugin;

/** Observe ordinary spawning. No summoning, position edits or accelerated spawn mode. */
@SuppressWarnings({"removal","deprecation"})
public final class NaturalLightProbe extends JavaPlugin implements Listener {
    private final TreeSet<String> types = new TreeSet<>();
    private int count, accepted, rejected, first, minLight, maxLight, minSky, maxSky;
    private double closest;
    private int animal, hostile;
    private String mode = "idle", error = "-";

    @Override public void onEnable() {
        Bukkit.getPluginManager().registerEvents(this, this);
    }

    private void check(boolean ok, String detail) {
        if (!ok && error.equals("-")) error = detail;
    }

    @EventHandler public void spawn(CreatureSpawnEvent event) {
        if (event.getSpawnReason() != CreatureSpawnEvent.SpawnReason.NATURAL || mode.equals("idle")) return;
        var mob = event.getEntity();
        var at = mob.getLocation();
        var block = at.getBlock();
        check(Bukkit.isPrimaryThread() && !mob.isValid() && !mob.isInWorld(), "publication");
        check(at.getY() == 225., "height-" + at.getY());
        int light = block.getLightFromBlocks(), sky = block.getLightFromSky();
        minLight = Math.min(minLight, light);
        maxLight = Math.max(maxLight, light);
        minSky = Math.min(minSky, sky);
        maxSky = Math.max(maxSky, sky);
        var home = mob.getWorld().getSpawnLocation();
        double dx = at.getX() - home.getBlockX() - .5;
        double dy = at.getY() - home.getBlockY() - .5;
        double dz = at.getZ() - home.getBlockZ() - .5;
        check(dx*dx + dy*dy + dz*dz >= 24 * 24, "spawn-distance");
        for (var viewer : mob.getWorld().getPlayers()) {
            if (viewer.getGameMode() == GameMode.SPECTATOR) continue;
            double d = at.distanceSquared(viewer.getLocation());
            closest = Math.min(closest, d);
            check(d > 24 * 24, "player-distance-" + d);
        }
        types.add(mob.getType().name());
        if (first == 0) first = mob.getEntityId();
        ++count;
        if (mode.startsWith("admit_") && accepted == 0) {
            accepted = mob.getEntityId();
            if (mode.equals("admit_pasture")) animal = accepted;
            else hostile = accepted;
        } else {
            ++rejected;
            event.setCancelled(true);
        }
    }

    @Override public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        try {
            if (args.length == 1) {
                mode = args[0];
                count = accepted = rejected = first = maxLight = maxSky = 0;
                minLight = minSky = 16;
                closest = 1e9;
                types.clear();
                error = "-";
            }
            var w = Bukkit.getWorld("world");
            var b = w.getBlockAt(16,225,16);
            boolean farm = false, monster = false;
            if (animal > 0 || hostile > 0) {
                for (var entity : w.getEntities()) {
                    if (entity.getEntityId() == animal) farm = true;
                    if (entity.getEntityId() == hostile) monster = true;
                }
            }
            sender.sendMessage("NL error=" + error + " mode=" + mode + " tick=" + Bukkit.getCurrentTick() +
                    " count=" + count + " accepted=" + accepted + " rejected=" + rejected + " first=" + first +
                    " farm=" + farm + " monster=" + monster +
                    " closest=" + closest + " light=" + minLight + "/" + maxLight + " sky=" + minSky + "/" + maxSky +
                    " types=" + (types.isEmpty() ? "-" : String.join(",",types)) +
                    " sample=" + b.getLightFromSky() + "/" + b.getLightFromBlocks() +
                    " level=" + b.getLightLevel() + " floor=" + w.getBlockAt(16,224,16).getType() + " end");
        } catch (RuntimeException | LinkageError ex) {
            ex.printStackTrace();
            sender.sendMessage("PROBE ERROR " + ex);
        }
        return true;
    }
}
