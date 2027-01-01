package org.astrium.probe;

import com.mcchajian.rt.bukkit.McBlockState;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.player.PlayerBucketEvent;
import org.bukkit.event.player.PlayerBucketEmptyEvent;
import org.bukkit.event.player.PlayerBucketFillEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;

/** Only run in the disposable world created by bucket_probe.py. */
public final class BucketProbe extends JavaPlugin implements Listener {
    private Block target;
    private Block source;
    private String mode;
    private EquipmentSlot hand;
    private ItemStack start;
    private Material result;
    private int interactions, attempts, errors;

    @Override public void onEnable() {
        getServer().getPluginManager().registerEvents(this, this);
    }

    private void setup(Player actor, String[] args) {
        mode = args[5];
        var inv = actor.getInventory();
        inv.clear();
        inv.setHeldItemSlot(0);
        hand = args[1].equals("off") ? EquipmentSlot.OFF_HAND : EquipmentSlot.HAND;
        start = new ItemStack(Material.valueOf(args[2]), Integer.parseInt(args[3]));
        if (mode.equals("full")) for (int i = 0; i < 36; ++i) inv.setItem(i, new ItemStack(Material.STONE, 64));
        inv.setItemInMainHand(hand == EquipmentSlot.HAND ? start.clone() : new ItemStack(Material.APPLE, 7));
        inv.setItemInOffHand(hand == EquipmentSlot.OFF_HAND ? start.clone() : new ItemStack(Material.APPLE, 7));
        target = actor.getWorld().getBlockAt(19, 222, 20);
        Block floor = target.getRelative(BlockFace.DOWN);
        if (mode.equals("sneak")) floor.setBlockData(Bukkit.createBlockData("minecraft:stone_slab[type=bottom]"), false);
        else floor.setType(Material.STONE, false);
        target.getRelative(BlockFace.UP).setType(Material.AIR, false);
        for (BlockFace side : new BlockFace[]{BlockFace.WEST, BlockFace.NORTH, BlockFace.EAST, BlockFace.SOUTH}) {
            target.getRelative(side).setType(Material.STONE, false);
        }
        if (args[4].equals("water[level=1]")) target.getRelative(BlockFace.WEST).setType(Material.WATER, false);
        target.setBlockData(Bukkit.createBlockData("minecraft:" + args[4]), false);
        source = switch (args[6]) {
            case "floor" -> floor;
            case "miss" -> null;
            default -> target;
        };
        result = Material.valueOf(args[7]);
        interactions = attempts = errors = 0;
    }

    @EventHandler public void interact(PlayerInteractEvent event) {
        if (target == null || !event.getPlayer().getName().equals("ProbeA")) return;
        interactions++;
        if (event.getHand() != hand || !start.equals(event.getItem()) || event.getPlayer().getWorld() != target.getWorld()) errors++;
        if (source == null) {
            if (event.getAction() != Action.RIGHT_CLICK_AIR || event.getClickedBlock() != null) errors++;
        } else if (event.getAction() != Action.RIGHT_CLICK_BLOCK || !source.equals(event.getClickedBlock())
                || event.getBlockFace() != BlockFace.UP || event.getClickedPosition() == null
                || Math.abs(event.getClickedPosition().getX() - 0.5) > 0.0001) errors++;
        if (mode.equals("interact")) event.setCancelled(true);
        if (event.getItem() != null) event.getItem().setAmount(8);
    }

    @EventHandler public void fill(PlayerBucketFillEvent event) { bucket(event, true); }
    @EventHandler public void empty(PlayerBucketEmptyEvent event) { bucket(event, false); }

    private void bucket(PlayerBucketEvent event, boolean fill) {
        attempts++;
        if (interactions != 1 || fill != (start.getType() == Material.BUCKET) || event.getHand() != hand
                || !target.equals(event.getBlock()) || !source.equals(event.getBlockClicked())
                || event.getBlockFace() != BlockFace.UP || event.getBucket() != start.getType()
                || event.getItemStack() == null || event.getItemStack().getType() != result
                || event.getItemStack().getAmount() != 1 || event.getPlayer().getWorld() != target.getWorld()) errors++;
        switch (mode) {
            case "cancel" -> event.setCancelled(true);
            case "swap" -> event.getPlayer().getInventory().setItem(hand, new ItemStack(Material.BREAD, 3));
            case "replace" -> event.setItemStack(new ItemStack(Material.DIAMOND, 2));
            case "invalid" -> event.setItemStack(new ItemStack(Material.WATER_BUCKET, 2));
            case "stale" -> target.setType(Material.GOLD_BLOCK, false);
            case "support" -> source.setType(Material.IRON_BLOCK, false);
        }
    }

    private static String item(ItemStack stack) {
        return stack == null || stack.isEmpty() ? "AIRx0" : stack.getType() + "x" + stack.getAmount();
    }

    @Override public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof Player actor) || !actor.isOp()) return false;
        try {
            String world = actor.getWorld().getName();
            if (args[0].equals("arm")) {
                setup(actor, args);
                sender.sendMessage("BP arm " + world + " " + start.getType() + " " + mode);
            } else if (args[0].equals("overflow") && "full".equals(mode)) {
                // The next scenario clears the inventory. Remove only the
                // verified overflow item before that creates a pickup slot.
                var drops = actor.getWorld().getEntitiesByClass(org.bukkit.entity.Item.class).stream()
                        .filter(item -> item.getLocation().distanceSquared(actor.getLocation()) <= 25)
                        .filter(item -> item.getItemStack().getType() == result)
                        .toList();
                if (drops.size() != 1 || drops.getFirst().getItemStack().getAmount() != 1)
                    throw new IllegalStateException("expected one overflow " + result);
                var item = drops.getFirst();
                int id = item.getEntityId();
                item.remove();
                sender.sendMessage("BP overflow " + result + " id=" + id);
            } else if (args[0].equals("status")) {
                var inv = actor.getInventory();
                int stored = 0;
                for (int i = 1; i < 36; ++i) {
                    var stack = inv.getItem(i);
                    if (stack != null && stack.getType() == result) stored += stack.getAmount();
                }
                sender.sendMessage("BP status " + world + " " + interactions + "/" + attempts + "/" + errors
                        + " " + item(inv.getItemInMainHand()) + " " + item(inv.getItemInOffHand())
                        + " stored=" + stored + " floor=" + target.getRelative(BlockFace.DOWN).getType()
                        + " state=" + ((McBlockState) target.getState()).getStateId()
                        + " " + target.getBlockData().getAsString());
            } else return false;
        } catch (RuntimeException | LinkageError exception) {
            exception.printStackTrace();
            sender.sendMessage("BP error " + exception);
        }
        return true;
    }
}
