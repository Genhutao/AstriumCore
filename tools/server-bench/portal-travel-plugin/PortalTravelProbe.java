package probe;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.BlockState;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.event.player.PlayerPortalEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.event.world.PortalCreateEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;

/** Record the scaled destination, a proposed paired panel and the separate resolved teleport. */
public final class PortalTravelProbe extends JavaPlugin implements Listener {
    private String mode = "none", actor = "-", errors = "-", order = "", before = "-", scaled = "-", actual = "-";
    private String gate = "-", side = "-";
    private Location resolved;
    private int panels, frames, radius, creation, cancelled;
    private World source, destination;
    private Player retained;

    @Override public void onEnable() { getServer().getPluginManager().registerEvents(this, this); }

    private void check(boolean ok, String error) {
        if (!ok && errors.equals("-")) errors = error;
    }

    private static String at(Location l) {
        return l.getWorld().getName() + "," + l.getX() + "," + l.getY() + "," + l.getZ();
    }

    private static String block(BlockState state) {
        return state.getX() + "," + state.getY() + "," + state.getZ();
    }

    @EventHandler public void search(PlayerPortalEvent event) {
        var p = event.getPlayer();
        if (!p.getName().equals(actor)) return;
        check(order.isEmpty() && event.getCause() == PlayerTeleportEvent.TeleportCause.NETHER_PORTAL,
                "search-order");
        order += "S";
        var from = event.getFrom();
        var to = event.getTo();
        source = from.getWorld();
        destination = to.getWorld();
        boolean entering = source.getEnvironment() == World.Environment.NORMAL;
        check(source == p.getWorld() && source != destination &&
                destination.getEnvironment() == (entering ? World.Environment.NETHER : World.Environment.NORMAL),
                "worlds");
        double scale = entering ? .125 : 8.;
        check(to.getX() == from.getX() * scale && to.getY() == from.getY() &&
                to.getZ() == from.getZ() * scale && at(from).equals(at(p.getLocation())), "scale");
        before = at(from);
        scaled = at(to);
        radius = event.getSearchRadius();
        creation = event.getCreationRadius();
        check(radius == (entering ? 16 : 128) && creation == 16 && event.getCanCreatePortal(), "defaults");
        if (mode.equals("searchcancel")) {
            event.setCancelled(true);
            ++cancelled;
        }
        if (mode.equals("wrongworld")) event.setTo(from);
        if (mode.equals("originchange")) from.getBlock().setType(Material.STONE, false);
        if (mode.equals("nocreate") || mode.equals("restrict") || mode.equals("reuse") || mode.equals("return"))
            event.setCanCreatePortal(false);
        if (mode.equals("restrict") || mode.equals("reuse")) {
            // The previous bottom portal cell is deliberately several blocks away.
            check(resolved != null && resolved.getWorld() == destination, "missing-target");
            var shifted = resolved.clone().add(5, 0, 5);
            shifted.setYaw(45.5f);
            shifted.setPitch(16.25f);
            event.setTo(shifted);
            event.setSearchRadius(mode.equals("restrict") ? 0 : 16);
        }
        if (mode.equals("small")) {
            event.setCreationRadius(0);
            event.setSearchRadius(0);
            event.setTo(new Location(destination, 10.5, 92, 5.5));
        }
    }

    @EventHandler public void pair(PortalCreateEvent event) {
        if (event.getReason() != PortalCreateEvent.CreateReason.NETHER_PAIR ||
                !(event.getEntity() instanceof Player p) || !actor.equals(p.getName())) return;
        check(order.equals("S") && source == p.getWorld() && destination == event.getWorld(), "pair-order");
        order += "P";
        BlockState wall = null;
        for (var value : event.getBlocks()) {
            check(value.isPlaced() && value.getWorld() == destination, "pair-world");
            if (value.getType() == Material.NETHER_PORTAL) {
                ++panels;
                if (gate.equals("-")) gate = block(value);
            } else if (value.getType() == Material.OBSIDIAN) {
                ++frames;
                if (value.getBlock().isEmpty()) wall = value;
            } else check(false, "unexpected-edit");
        }
        check(panels == 6 && frames >= 10 && wall != null, "frame");
        if (mode.equals("paircancel") || mode.equals("small")) {
            event.setCancelled(true);
            ++cancelled;
        }
        if (mode.equals("truncate")) event.getBlocks().clear();
        if (mode.equals("edit") && wall != null) wall.setType(Material.DIRT);
        if (mode.equals("replace") && wall != null) {
            side = block(wall);
            wall.getBlock().setType(Material.STONE, false);
        }
    }

    @EventHandler public void exit(PlayerTeleportEvent event) {
        if (!actor.equals(event.getPlayer().getName()) ||
                event.getCause() != PlayerTeleportEvent.TeleportCause.NETHER_PORTAL) return;
        check(!(event instanceof PlayerPortalEvent) && (order.equals("S") || order.equals("SP")) &&
                before.equals(at(event.getFrom())) && event.getTo().getWorld() == destination, "exit-order");
        order += "T";
        var point = event.getTo();
        actual = at(point);
        check(point.getBlock().getType() == Material.NETHER_PORTAL, "missing-gate");
        if (mode.equals("exitcancel")) {
            resolved = point.clone();
            event.setCancelled(true);
            ++cancelled;
        }
        if (mode.equals("reuse")) {
            check(Math.abs(point.getYaw()-45.5f)<.01 && Math.abs(point.getPitch()-16.25f)<.01, "search-angle");
            var target = point.clone();
            target.setYaw(-102.25f);
            target.setPitch(33.5f);
            event.setTo(target);
        }
        if (mode.equals("stone") || mode.equals("fire") || mode.equals("lava")) {
            var unsafe = new Location(destination, 10.5, 92, 5.5);
            check(unsafe.getBlock().getType().name().equalsIgnoreCase(mode), "missing-hazard");
            event.setTo(unsafe);
        }
        if (mode.equals("exitchange")) point.getBlock().setType(Material.STONE, false);
        if (mode.equals("return")) event.setTo(new Location(destination, 20.5, -59., 9.5, 137.5f, -21.f));
    }

    @EventHandler public void arrived(PlayerChangedWorldEvent event) {
        if (!actor.equals(event.getPlayer().getName())) return;
        check(order.endsWith("T") && cancelled == 0 && source == event.getFrom() &&
                destination == event.getPlayer().getWorld(), "arrived");
        order += "A";
    }

    @Override public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        try {
            if (args.length == 1 && args[0].equals("equip")) {
                var p = (Player) sender;
                p.getInventory().setItemInMainHand(new ItemStack(Material.FLINT_AND_STEEL));
                p.updateInventory();
            }
            Player queried = null;
            if ((args.length == 2 || args.length == 3) &&
                    (args[0].equals("cooldown") || args[0].equals("retain") || args[0].equals("stale"))) {
                queried = Bukkit.getPlayerExact(args[1]);
                if (queried == null) throw new IllegalArgumentException("No online player");
                boolean stale = args[0].equals("stale");
                if (args[0].equals("retain")) retained = queried;
                if (stale) {
                    check(retained != null && retained != queried && !retained.isOnline() &&
                            retained.getUniqueId().equals(queried.getUniqueId()), "stale-identity");
                }
                if (args.length == 3) {
                    int old = queried.getPortalCooldown();
                    int value = Integer.parseInt(args[2]);
                    if (stale) {
                        retained.setPortalCooldown(value);
                        check(queried.getPortalCooldown() == old, "stale-write");
                    } else {
                        queried.setPortalCooldown(value);
                        check(queried.getPortalCooldown() == Math.max(0, value), "cooldown-write");
                    }
                }
            } else if (args.length == 2) {
                mode = args[0];
                actor = args[1];
                order = "";
                gate = side = before = scaled = actual = "-";
                panels = frames = radius = creation = cancelled = 0;
                source = destination = null;
            }
            var target = queried != null ? queried : Bukkit.getPlayerExact(actor);
            sender.sendMessage("PT mode=" + mode + " order=" + (order.isEmpty() ? "-" : order) +
                    " before=" + before + " scaled=" + scaled + " actual=" + actual +
                    " pos=" + (target == null ? "-" : at(target.getLocation())) +
                    " gate=" + gate + " side=" + side + " panels=" + panels + " frames=" + frames +
                    " radius=" + radius + " creation=" + creation + " cancelled=" + cancelled +
                    " cooldown=" + (target == null ? -1 : target.getPortalCooldown()) +
                    " now=" + Bukkit.getCurrentTick() + " online=" + (target != null && target.isOnline()) +
                    " retained=" + (retained != null && retained.isOnline()) +
                    " errors=" + errors + " end");
        } catch (RuntimeException | LinkageError failure) {
            failure.printStackTrace();
            sender.sendMessage("PROBE ERROR " + failure);
        }
        return true;
    }
}
