package probe;

import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;

/** Paper-only event assertions. All throws are initiated by the protocol client. */
@SuppressWarnings({"deprecation", "removal"})
public final class EyeProbe extends JavaPlugin implements Listener {
    private static final String PLAYER = "EyeRunner";
    private int clicks, cancelled;
    private String mode = "allow", hand = "-", action = "-", item = "-", errors = "-";

    @Override public void onEnable() {
        getServer().getPluginManager().registerEvents(this, this);
    }

    private void check(boolean value, String label) {
        if (!value && errors.equals("-")) errors = label;
    }

    @EventHandler public void interact(PlayerInteractEvent event) {
        var player = event.getPlayer();
        if (!player.getName().equals(PLAYER) || event.getMaterial() != Material.ENDER_EYE) return;
        if (event.getAction() != Action.RIGHT_CLICK_AIR && event.getAction() != Action.RIGHT_CLICK_BLOCK) return;
        ++clicks;
        var inv = player.getInventory();
        hand = String.valueOf(event.getHand());
        action = event.getAction().name();
        item = event.getMaterial().name();
        check(Bukkit.isPrimaryThread() && player == Bukkit.getPlayerExact(PLAYER), "actor");
        check(event.getHand() == EquipmentSlot.HAND || event.getHand() == EquipmentSlot.OFF_HAND, "hand");
        boolean off = event.getHand() == EquipmentSlot.OFF_HAND;
        check(event.getItem() != null && event.getItem().equals(off ? inv.getItemInOffHand() : inv.getItemInMainHand()), "stack");
        check((event.getClickedBlock() != null) == (event.getAction() == Action.RIGHT_CLICK_BLOCK), "block");
        switch (mode) {
            case "cancel" -> {
                event.setCancelled(true);
                if (event.isCancelled()) ++cancelled;
                else check(false, "cancel");
            }
            case "swap" -> {
                var carrots = new ItemStack(Material.CARROT, 7);
                if (off) inv.setItemInOffHand(carrots);
                else inv.setItemInMainHand(carrots);
                player.updateInventory();
            }
            case "move" -> check(player.teleport(player.getLocation().add(.75, 0, 0)), "move");
        }
    }

    private void setup(Player player, String which) {
        clicks = cancelled = 0;
        hand = action = item = errors = "-";
        mode = "allow";
        boolean off = which.equals("offhand");
        var eyes = new ItemStack(Material.ENDER_EYE, off ? 6 : 8);
        if (which.equals("custom")) {
            var meta = eyes.getItemMeta();
            meta.setDisplayName("Do not consume");
            check(eyes.setItemMeta(meta), "custom");
        }
        var inv = player.getInventory();
        inv.setItemInMainHand(off ? new ItemStack(Material.CARROT, 7) : eyes);
        inv.setItemInOffHand(off ? eyes : null);
        player.updateInventory();
    }

    private static int count(ItemStack stack) {
        return stack == null || stack.getType() == Material.AIR ? 0 : stack.getAmount();
    }

    private static Material type(ItemStack stack) {
        return count(stack) == 0 ? Material.AIR : stack.getType();
    }

    @Override public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (args.length == 3 && args[0].equals("loaded") && sender instanceof Player observer) {
            int x = Integer.parseInt(args[1]), z = Integer.parseInt(args[2]);
            boolean loaded = observer.getWorld().isChunkLoaded(x >> 4, z >> 4);
            sender.sendMessage("EYE loaded=" + loaded + " x=" + x + " z=" + z + " end");
            return true;
        }
        var player = Bukkit.getPlayerExact(PLAYER);
        if (player == null || args.length != 1) return false;
        switch (args[0]) {
            case "setup", "custom", "offhand" -> setup(player, args[0]);
            case "allow", "cancel", "move", "swap" -> mode = args[0];
            case "read" -> { }
            default -> { return false; }
        }
        var main = player.getInventory().getItemInMainHand();
        var off = player.getInventory().getItemInOffHand();
        var at = player.getLocation();
        sender.sendMessage("EYE mode=" + mode + " clicks=" + clicks + " hand=" + hand +
                " action=" + action + " item=" + item + " held=" + count(main) + " off=" + count(off) +
                " helditem=" + type(main) + " offitem=" + type(off) +
                " named=" + (main != null && main.hasItemMeta() && main.getItemMeta().hasDisplayName()) +
                " x=" + at.getX() + " y=" + at.getY() + " z=" + at.getZ() +
                " cancelled=" + cancelled + " errors=" + errors + " end");
        return true;
    }
}
