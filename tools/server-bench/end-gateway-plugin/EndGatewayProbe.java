package probe;

import com.destroystokyo.paper.event.player.PlayerTeleportEndGatewayEvent;
import java.util.Arrays;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.EndGateway;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;

/** Compiled against Paper only. Never moves a player or simulates contact from a command. */
@SuppressWarnings({"deprecation", "removal"})
public final class EndGatewayProbe extends JavaPlugin implements Listener {
    private NamespacedKey key;
    private String mode = "allow", errors = "-", player = "-", from = "-", gateway = "-", to = "-", result = "-";
    private Location redirect;
    private int calls, dedicated, cancelled, pearls;

    @Override public void onEnable() {
        key = new NamespacedKey("gatewayprobe", "marker");
        getServer().getPluginManager().registerEvents(this, this);
    }

    private static World end() {
        return Bukkit.getWorlds().stream().filter(w -> w.getEnvironment() == World.Environment.THE_END)
                .findFirst().orElseThrow();
    }

    private static String pos(Location p) {
        return p == null ? "-" : p.getBlockX() + "," + p.getBlockY() + "," + p.getBlockZ();
    }

    private static String xyz(Location p) {
        return p == null ? "-" : p.getX() + "," + p.getY() + "," + p.getZ();
    }

    private void check(boolean ok, String error) {
        if (!ok && errors.equals("-")) errors = error;
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void ordinary(PlayerTeleportEvent event) {
        if (event.getCause() == PlayerTeleportEvent.TeleportCause.ENDER_PEARL) ++pearls;
        if (event.getCause() != PlayerTeleportEvent.TeleportCause.END_GATEWAY) return;
        ++calls;
        player = event.getPlayer().getName();
        from = xyz(event.getFrom());
        to = xyz(event.getTo());
        check(Bukkit.isPrimaryThread() && event instanceof PlayerTeleportEndGatewayEvent, "base");
        check(event.getFrom().getWorld() == end() && xyz(event.getPlayer().getLocation()).equals(from), "feet");
        check(event.getTo() != null && event.getTo().getWorld() == end() && !event.isCancelled(), "to");
        if (mode.equals("cancel")) {
            event.setCancelled(true);
            ++cancelled;
        } else if (redirect != null) {
            event.setTo(redirect.clone());
        }
        result = xyz(event.getTo());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void specialized(PlayerTeleportEndGatewayEvent event) {
        ++dedicated;
        EndGateway tile = event.getGateway();
        gateway = pos(tile.getLocation());
        check(tile.isPlaced() && tile.getWorld() == end() && tile.getType() == Material.END_GATEWAY, "source");
        check(event.getCause() == PlayerTeleportEvent.TeleportCause.END_GATEWAY && calls == dedicated &&
                event.isCancelled() == mode.equals("cancel") && xyz(event.getTo()).equals(result), "shared");
    }

    private String marker(EndGateway tile) {
        return tile.getPersistentDataContainer().getOrDefault(key, PersistentDataType.STRING, "-");
    }

    private void mark(EndGateway tile, String value) {
        if (value.equals("-")) tile.getPersistentDataContainer().remove(key);
        else tile.getPersistentDataContainer().set(key, PersistentDataType.STRING, value);
    }

    private static Location point(String[] a, int i) {
        return new Location(end(), Double.parseDouble(a[i]), Double.parseDouble(a[i+1]), Double.parseDouble(a[i+2]));
    }

    private void snapshot(EndGateway tile) {
        String before = pos(tile.getExitLocation());
        check(tile.isSnapshot() && tile.isPlaced() && tile.getWorld() == end(), "snapshot");
        if (tile.getExitLocation() != null) {
            Location exit = tile.getExitLocation();
            check(exit.getWorld() == end(), "exit");
            exit.setX(exit.getX() + 99);
            check(before.equals(pos(tile.getExitLocation())), "alias");
        }
        var copy = (EndGateway) tile.copy();
        check(!copy.isPlaced() && copy.isSnapshot() && copy.getAge() == tile.getAge() &&
                copy.isExactTeleport() == tile.isExactTeleport() && marker(tile).equals(marker(copy)) &&
                before.equals(pos(copy.getExitLocation())) &&
                (copy.getExitLocation() == null || copy.getExitLocation().getWorld() == null), "copy");
        String old = marker(tile);
        mark(copy, "detached");
        copy.setExitLocation(null);
        check(copy.update() && copy.getExitLocation() == null && old.equals(marker(tile)) &&
                before.equals(pos(tile.getExitLocation())), "alias-copy");
        try {
            tile.setExitLocation(new Location(null, 0, 0, 0));
            check(false, "foreign-world");
        } catch (IllegalArgumentException expected) { }
        for (boolean snap : new boolean[]{true, false}) {
            var matches = tile.getChunk().getTileEntities(b -> pos(b.getLocation()).equals(pos(tile.getLocation())), snap);
            check(matches.size() == 1 && matches.iterator().next() instanceof EndGateway entry &&
                    entry.isSnapshot() == snap && before.equals(pos(entry.getExitLocation())), "chunk");
        }
    }

    private EndGateway tile(String[] a) {
        Location at = point(a, 1);
        if (!at.isChunkLoaded()) throw new IllegalStateException("not-loaded");
        Block block = at.getBlock();
        var first = (EndGateway) block.getState();
        switch (a[0]) {
            case "read" -> snapshot(first);
            case "write" -> {
                String original = pos(first.getExitLocation());
                long previous = first.getAge();
                Location dest = point(a, 4);
                first.setExitLocation(dest);
                dest.setX(dest.getX() + 1);
                first.setExactTeleport(Boolean.parseBoolean(a[7]));
                first.setAge(Long.parseLong(a[8]));
                mark(first, a[9]);
                var before = (EndGateway) block.getState();
                check(original.equals(pos(before.getExitLocation())) && before.getAge() == previous, "early");
                check(first.update(false, false), "write");
            }
            case "clear" -> {
                first.setExitLocation(null);
                first.setExactTeleport(false);
                mark(first, "-");
                check(first.update(), "clear");
            }
            case "live" -> {
                var live = (EndGateway) block.getState(false);
                check(!live.isSnapshot(), "not-live");
                live.setAge(4294967301L);
                live.setExactTeleport(true);
                mark(live, "live");
                check(first.getAge() != live.getAge() && marker(live).equals("live"), "live");
            }
            case "stale" -> {
                var stale = (EndGateway) block.getState();
                var alias = (EndGateway) block.getState(false);
                first.setAge(734);
                mark(first, "winner");
                check(first.update(), "winner");
                stale.setAge(1);
                mark(stale, "lost");
                check(!stale.update() && !stale.update(true, false), "stale");
                try {
                    alias.setAge(1);
                    check(false, "stale-live");
                } catch (IllegalStateException expected) { }
                check(alias.getAge() == 734 && marker(alias).equals("winner"), "refresh");
            }
            default -> throw new IllegalArgumentException("unknown-operation");
        }
        return (EndGateway) block.getState();
    }

    @Override public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        try {
            String op = args.length == 0 ? "stats" : args[0];
            EndGateway tile = null;
            switch (op) {
                case "stats" -> { }
                case "cancel", "allow", "redirect" -> {
                    mode = op;
                    player = from = to = gateway = result = "-";
                    calls = dedicated = cancelled = pearls = 0;
                    redirect = op.equals("redirect") ? point(args, 1) : null;
                    if (redirect != null && args.length == 6) {
                        redirect.setYaw(Float.parseFloat(args[4]));
                        redirect.setPitch(Float.parseFloat(args[5]));
                    }
                }
                default -> tile = tile(args);
            }
            sender.sendMessage("GW mode=" + mode + " calls=" + calls + " dedicated=" + dedicated +
                    " cancelled=" + cancelled + " pearls=" + pearls + " player=" + player + " from=" + from +
                    " gateway=" + gateway + " to=" + to + " result=" + result +
                    (tile == null ? "" : " exit=" + pos(tile.getExitLocation()) + " exact=" + tile.isExactTeleport() +
                            " age=" + tile.getAge() + " marker=" + marker(tile)) + " errors=" + errors + " end");
        } catch (RuntimeException | LinkageError failure) {
            getLogger().severe(Arrays.toString(args) + ": " + failure);
            failure.printStackTrace();
            sender.sendMessage("PROBE ERROR " + failure);
        }
        return true;
    }
}
