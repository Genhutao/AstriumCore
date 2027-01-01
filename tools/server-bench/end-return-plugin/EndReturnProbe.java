package probe;

import io.papermc.paper.event.player.AbstractRespawnEvent;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.event.player.PlayerPortalEvent;
import org.bukkit.event.player.PlayerRespawnEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;

public final class EndReturnProbe extends JavaPlugin implements Listener {
    private String mode = "-", order = "", failures = "-", target = "-", flags = "-";
    private boolean armed;
    private static final String NAME = "EndTraveler";
    private static final int X = 160, Y = 300, Z = 136;

    @Override public void onEnable() {
        Bukkit.getPluginManager().registerEvents(this, this);
    }

    private void check(boolean ok, String key) {
        if (!ok) failures = failures.equals("-") ? key : failures + "/" + key;
    }

    private static World world(World.Environment type) {
        return Bukkit.getWorlds().stream().filter(w -> w.getEnvironment() == type).findFirst().orElseThrow();
    }

    private static String position(Location at) {
        return at == null ? "-" : at.getWorld().getEnvironment() + "," + at.getX() + "," + at.getY() + "," + at.getZ();
    }

    private boolean watch(Player p) {
        return armed && p.getName().equals(NAME);
    }

    @EventHandler public void portal(PlayerPortalEvent e) {
        if (!watch(e.getPlayer())) return;
        check(Bukkit.isPrimaryThread() && order.isEmpty(), "portal");
        check(e.getCause() == PlayerTeleportEvent.TeleportCause.END_PORTAL &&
                e.getFrom().getWorld() == e.getPlayer().getWorld() && e.getSearchRadius() == 0, "cause");
        order += "P";
        target = position(e.getTo());
        switch (mode) {
            case "cancel", "exitcancel" -> e.setCancelled(true);
            case "wrong" -> e.setTo(e.getFrom());
            case "replace" -> e.getFrom().getBlock().setType(Material.AIR, false);
            case "angle" -> e.setTo(new Location(e.getTo().getWorld(), 101.5, 50, 1.5, 26.5f, 13.25f));
        }
    }

    @EventHandler public void teleport(PlayerTeleportEvent e) {
        if (!watch(e.getPlayer()) || e instanceof PlayerPortalEvent ||
                e.getCause() != PlayerTeleportEvent.TeleportCause.END_PORTAL) return;
        check(Bukkit.isPrimaryThread() && order.equals("P"), "teleport");
        order += "T";
        if (mode.equals("veto")) e.setCancelled(true);
        if (mode.equals("unsafe")) e.setTo(new Location(world(World.Environment.NORMAL), 2.5, -60, 2.5));
    }

    @EventHandler public void respawn(PlayerRespawnEvent e) {
        if (!watch(e.getPlayer())) return;
        AbstractRespawnEvent info = e;
        check(Bukkit.isPrimaryThread() && order.equals("PT") &&
                info.getRespawnReason() == PlayerRespawnEvent.RespawnReason.END_PORTAL &&
                info.getRespawnFlags().contains(PlayerRespawnEvent.RespawnFlag.END_PORTAL), "reason");
        order += "R";
        flags = info.isBedSpawn() ? "bed" : info.isAnchorSpawn() ? "anchor" :
                info.isMissingRespawnBlock() ? "missing" : "plain";
        if (mode.equals("redirect")) e.setRespawnLocation(
                new Location(world(World.Environment.NORMAL), 12.5, -59, 9.5, -50, 14));
        if (mode.equals("breakbed")) world(World.Environment.NORMAL).getBlockAt(X - 1,Y,Z).setType(Material.AIR, false);
        if (mode.equals("emptyanchor")) world(World.Environment.NETHER).getBlockAt(8,213,8)
                .setType(Material.RESPAWN_ANCHOR, false);
    }

    @EventHandler public void arrive(PlayerChangedWorldEvent e) {
        if (!watch(e.getPlayer())) return;
        check(order.equals(e.getFrom().getEnvironment() == World.Environment.THE_END ? "PTR" : "PT"), "arrival");
        order += "A";
        armed = false;
    }

    private static void bed(Player p) {
        World w = world(World.Environment.NORMAL);
        // Two chunks well outside the resident starter area. A restart also
        // tests the unloaded half of a bed across the chunk boundary.
        for (int cx : new int[]{(X-1)>>4, X>>4}) w.loadChunk(cx, Z>>4);
        for (int x=X-2; x<=X+1; ++x) for (int z=Z-1; z<=Z+1; ++z) {
            w.getBlockAt(x,Y-1,z).setType(Material.STONE, false);
            for (int y=Y; y<=Y+2; ++y) w.getBlockAt(x,y,z).setType(Material.AIR, false);
        }
        w.getBlockAt(X-1,Y,Z).setBlockData(Bukkit.createBlockData("minecraft:red_bed[part=foot,facing=east]"), false);
        w.getBlockAt(X,Y,Z).setBlockData(Bukkit.createBlockData("minecraft:red_bed[part=head,facing=east]"), false);
        p.setRespawnLocation(new Location(w,X,Y,Z),false);
    }

    private static void anchor(Player p) {
        World n = world(World.Environment.NETHER);
        n.loadChunk(0,0);
        for (int x=7; x<=9; ++x) for (int z=7; z<=9; ++z) {
            n.getBlockAt(x,212,z).setType(Material.NETHERRACK, false);
            for (int y=213; y<=215; ++y) n.getBlockAt(x,y,z).setType(Material.AIR, false);
        }
        n.getBlockAt(8,213,8).setBlockData(Bukkit.createBlockData("minecraft:respawn_anchor[charges=1]"), false);
        p.setRespawnLocation(new Location(n,8,213,8),false);
    }

    @Override public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        try {
            var p = Bukkit.getPlayerExact(NAME);
            if (p == null) throw new IllegalStateException("offline");
            if (args.length == 1) {
                armed = false;
                mode = args[0];
                failures = flags = target = "-";
                order = "";
                switch (mode) {
                    case "off" -> { }
                    case "equip" -> {
                        p.getInventory().setItem(5,new ItemStack(Material.EMERALD, 17));
                        p.setHealth(13);
                        p.setFoodLevel(14);
                        p.setTotalExperience(333);
                    }
                    case "setbed" -> bed(p);
                    case "setanchor" -> anchor(p);
                    case "forced" -> p.setRespawnLocation(new Location(world(World.Environment.NORMAL),
                            10.5,-59,11.5,31,-9),true);
                    case "blocked" -> p.setRespawnLocation(new Location(world(World.Environment.NORMAL),
                            11.5,-60,11.5),true);
                    case "reset" -> p.setRespawnLocation(null,false);
                }
                p.setPortalCooldown(0);
                armed = !mode.equals("off");
            }
            var item = p.getInventory().getItem(5);
            var overworld = world(World.Environment.NORMAL);
            sender.sendMessage("EP order=" + (order.isEmpty() ? "-" : order) + " errors=" + failures +
                    " flags=" + flags + " target=" + target + " pos=" + position(p.getLocation()) +
                    " point=" + position(p.getRespawnLocation()) + " hp=" + p.getHealth() + " food=" + p.getFoodLevel() +
                    " emeralds=" + (item != null && item.getType() == Material.EMERALD ? item.getAmount() : 0) +
                    " xp=" + p.getTotalExperience() + " hot=" + overworld.isChunkLoaded(X>>4,Z>>4) +
                    "/" + overworld.isChunkLoaded((X-1)>>4,Z>>4) + " end");
        } catch (RuntimeException | LinkageError ex) {
            ex.printStackTrace();
            sender.sendMessage("PROBE ERROR " + ex);
        }
        return true;
    }
}
