package probe;

import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;

/** A Paper-only witness. All edits in the fixture come from a network client. */
public final class ManagedDimensionProbe extends JavaPlugin implements Listener {
    private World world;
    private String actor, decision;
    private Material material;
    private int x, interacts, placements, breaks;
    private String failure;
    private Block retained;

    @Override public void onEnable() {
        Bukkit.getPluginManager().registerEvents(this, this);
    }

    private boolean watching(Player player) {
        return actor != null && player != null && actor.equals(player.getName());
    }

    private void verify(boolean ok, String reason) {
        if (!ok && failure == null) {
            failure = reason;
            System.out.println("[md] FAILED " + reason);
        }
    }

    private void position(Block block, int y, Material expected) {
        verify(block != null && block.getWorld() == world && block.getLocation().getWorld() == world,
                "incorrect block world");
        verify(block.getX() == x && block.getY() == y && block.getZ() == 2, "incorrect position");
        verify(block.getType() == expected && block.getState().getType() == expected
                && block.getBlockData().getMaterial() == expected,
                "event type at " + x + " expected " + expected + " got " + block.getType());
    }

    @EventHandler public void interact(PlayerInteractEvent event) {
        if (!watching(event.getPlayer())) return;
        ++interacts;
        boolean placing = event.getAction() == org.bukkit.event.block.Action.RIGHT_CLICK_BLOCK;
        position(event.getClickedBlock(), placing ? 220 : 221, placing ? Material.STONE : material);
        if (placing) verify(event.getItem() != null && event.getItem().getType() == material,
                "interact item");
        if (decision.equals("interact")) event.setCancelled(true);
    }

    @EventHandler public void place(BlockPlaceEvent event) {
        if (!watching(event.getPlayer())) return;
        ++placements;
        verify(interacts == 1, "place order");
        position(event.getBlockAgainst(), 220, Material.STONE);
        position(retained = event.getBlockPlaced(), 221, material);
        verify(event.getBlockReplacedState().getWorld() == world
                && event.getBlockReplacedState().getType().isAir(), "replacement snapshot");
        verify(event.getItemInHand().getType() == material, "place item");
        if (decision.equals("cancel")) event.setCancelled(true);
    }

    @EventHandler public void broken(BlockBreakEvent event) {
        if (!watching(event.getPlayer())) return;
        ++breaks;
        verify(interacts == 1, "break order");
        position(retained = event.getBlock(), 221, material);
        if (decision.equals("cancel")) event.setCancelled(true);
        if (decision.equals("suppress")) event.setDropItems(false);
    }

    @Override public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof Player player) || args.length == 0) return false;
        try {
            if (failure != null) throw new AssertionError(failure);
            if (args[0].equals("arm")) {
                actor = player.getName();
                world = player.getWorld();
                x = Integer.parseInt(args[1]);
                material = Material.valueOf(args[2]);
                decision = args[3];
                interacts = placements = breaks = 0;
                retained = null;
                sender.sendMessage("MD arm " + world.getName() + " " + decision);
            } else if (args[0].equals("hand")) {
                actor = null;
                player.getInventory().setItem(0, new ItemStack(Material.valueOf(args[1]), args.length > 2 ? Integer.parseInt(args[2]) : 8));
                player.updateInventory();
                sender.sendMessage("MD hand " + args[1]);
            } else if (args[0].equals("state")) {
                var w = Bukkit.getWorld(args[1]);
                sender.sendMessage("MD state " + w.getName() + " "
                        + w.getBlockAt(Integer.parseInt(args[2]), 221, 2).getType());
            } else if (args[0].equals("report")) {
                var hand = player.getInventory().getItem(0);
                var actual = world.getBlockAt(x, 221, 2);
                if (retained != null && retained.getType() != actual.getType()) {
                    throw new AssertionError("event block still shows preview");
                }
                sender.sendMessage("MD report " + world.getName() + " " + interacts + "/"
                        + placements + "/" + breaks + " " + actual.getType() + " "
                        + hand.getType() + "x" + hand.getAmount());
            } else if (args[0].equals("disarm")) {
                actor = null;
                sender.sendMessage("MD disarmed");
            } else return false;
        } catch (Throwable t) {
            t.printStackTrace();
            sender.sendMessage("PROBE ERROR " + t);
        }
        return true;
    }
}
