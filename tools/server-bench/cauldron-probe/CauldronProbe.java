package org.astrium.probe;

import com.mcchajian.rt.bukkit.McBlockState;
import com.mcchajian.rt.inventory.WaterBottles;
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
import org.bukkit.event.block.CauldronLevelChangeEvent;
import org.bukkit.event.player.PlayerBucketEvent;
import org.bukkit.event.player.PlayerBucketEmptyEvent;
import org.bukkit.event.player.PlayerBucketFillEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;

/** Local integration probe. The test worlds and inventories are disposable. */
public final class CauldronProbe extends JavaPlugin implements Listener {
    private Player actor;
    private Block target;
    private EquipmentSlot hand;
    private ItemStack start;
    private String mode;
    private String reason;
    private Material result;
    private int before, after;
    private String order;
    private int errors;

    @Override public void onEnable() {
        getServer().getPluginManager().registerEvents(this, this);
    }

    private void setup(Player player, String[] args) {
        actor = player;
        var inventory = player.getInventory();
        inventory.clear();
        inventory.setHeldItemSlot(0);
        hand = "off".equals(args[1]) ? EquipmentSlot.OFF_HAND : EquipmentSlot.HAND;
        start = "WATER".equals(args[2]) ? WaterBottles.filled() :
                new ItemStack(Material.valueOf(args[2]), Integer.parseInt(args[3]));
        inventory.setItemInMainHand(hand == EquipmentSlot.HAND ? start.clone() : new ItemStack(Material.APPLE, 7));
        inventory.setItemInOffHand(hand == EquipmentSlot.OFF_HAND ? start.clone() : new ItemStack(Material.APPLE, 7));
        target = actor.getWorld().getBlockAt(19, 222, 20);
        mode = args[5];
        target.getRelative(BlockFace.UP).setType(mode.equals("submerged") ? Material.WATER : Material.AIR, false);
        target.getRelative(BlockFace.DOWN).setType(Material.STONE, false);
        for (var side : new BlockFace[]{BlockFace.NORTH, BlockFace.EAST, BlockFace.SOUTH, BlockFace.WEST}) {
            target.getRelative(side).getRelative(BlockFace.UP).setType(Material.STONE, false);
        }
        target.setBlockData(Bukkit.createBlockData("minecraft:" + args[4]), false);
        result = Material.valueOf(args[6]);
        reason = args[7];
        before = Integer.parseInt(args[8]);
        after = Integer.parseInt(args[9]);
        order = "-";
        errors = 0;
    }

    @EventHandler public void interact(PlayerInteractEvent event) {
        if (actor != event.getPlayer()) return;
        order += "I";
        if (!event.getItem().equals(start) || event.getHand() != hand || event.getBlockFace() != BlockFace.UP
                || event.getAction() != Action.RIGHT_CLICK_BLOCK || !target.equals(event.getClickedBlock())
                || event.getClickedPosition() == null) errors++;
        if (event.getClickedPosition() != null && (reason.equals("AMBIENT")
                ? event.getClickedPosition().getY() < 0.5 : event.getClickedPosition().getY() != 0.25)) errors++;
        if (mode.equals("interact")) event.setCancelled(true);
        if (mode.equals("swap_early")) actor.getInventory().setItem(hand, new ItemStack(Material.BREAD, 3));
        if (mode.equals("change_early")) target.setType(Material.GOLD_BLOCK, false);
        event.getItem().setAmount(4);
    }

    @EventHandler public void empty(PlayerBucketEmptyEvent event) { bucket(event, false); }
    @EventHandler public void fill(PlayerBucketFillEvent event) { bucket(event, true); }

    private void bucket(PlayerBucketEvent event, boolean fill) {
        if (actor != event.getPlayer()) return;
        order += "B";
        if (event.getHand() != hand || event.getBucket() != start.getType() || event.getItemStack() == null
                || event.getItemStack().getType() != result || event.getItemStack().getAmount() != 1
                || event.getBlockFace() != BlockFace.UP || !target.equals(event.getBlock())
                || !target.equals(event.getBlockClicked()) || !reason.equals(fill ? "BUCKET_FILL" : "BUCKET_EMPTY")) errors++;
        if (mode.equals("bucket")) event.setCancelled(true);
        if (mode.equals("gift")) event.setItemStack(new ItemStack(Material.DIAMOND, 2));
    }

    @SuppressWarnings("deprecation")
    @EventHandler public void level(CauldronLevelChangeEvent event) {
        if (actor != event.getEntity()) return;
        order += "L";
        if (!target.equals(event.getBlock()) || !reason.equals(event.getReason().name())
                || event.getOldLevel() != before || event.getNewLevel() != after
                || event.getNewState().getWorld() != target.getWorld()
                || !event.getNewState().getBlock().equals(target)) errors++;
        switch (mode) {
            case "cancel" -> event.setCancelled(true);
            case "swap" -> actor.getInventory().setItem(hand, new ItemStack(Material.BREAD, 3));
            case "stale" -> target.setType(Material.GOLD_BLOCK, false);
            case "invalid" -> event.getNewState().setType(Material.DIAMOND_BLOCK);
            case "half" -> {
                try { event.setNewLevel(4); errors++; } catch (IllegalArgumentException good) {}
                event.setNewLevel(2);
                if (event.getNewLevel() != 2) errors++;
            }
            case "zero" -> event.setNewLevel(0);
        }
    }

    private static String item(ItemStack stack) {
        if (stack == null || stack.isEmpty()) return "AIRx0";
        return (WaterBottles.isWater(stack) ? "WATER" : stack.getType()) + "x" + stack.getAmount();
    }

    @Override public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof Player player) || !player.isOp()) return false;
        try {
            if (args[0].equals("arm")) {
                setup(player, args);
                sender.sendMessage("CP arm " + actor.getWorld().getName() + " " + item(start) + " " + mode);
            } else if (args[0].equals("status")) {
                var inv = actor.getInventory();
                int stored = 0;
                for (int i = 1; i < 36; i++) {
                    var stack = inv.getItem(i);
                    if (stack != null && stack.getType() == result &&
                            (result != Material.POTION || WaterBottles.isWater(stack))) stored += stack.getAmount();
                }
                sender.sendMessage("CP status " + actor.getWorld().getName() + " " + order + "/" + errors + " "
                        + item(inv.getItemInMainHand()) + " " + item(inv.getItemInOffHand()) + " stored=" + stored
                        + " state=" + ((McBlockState) target.getState()).getStateId()
                        + " " + target.getBlockData().getAsString());
            } else return false;
        } catch (RuntimeException | LinkageError failure) {
            failure.printStackTrace();
            sender.sendMessage("CP error " + failure);
        }
        return true;
    }
}
