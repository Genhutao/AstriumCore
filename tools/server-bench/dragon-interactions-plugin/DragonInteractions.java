package probe;

import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.EnderDragon;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockFromToEvent;
import org.bukkit.event.entity.EnderDragonChangePhaseEvent;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;

/** Commands only arm the Paper listeners. Every item use and egg attack comes from a client packet. */
@SuppressWarnings({"deprecation", "removal"})
public final class DragonInteractions extends JavaPlugin implements Listener {
    private static final String NAME = "DragonNorth";
    private int clicks, moves, vetoes, breaths;
    private String mode = "idle", action = "-", hand = "-", to = "-", errors = "-";
    private boolean egg;
    private boolean launched;

    // The bottle sequence exhausts one real cloud. A manual phase request
    // shortly before the natural attack must not supply a second cloud.
    @EventHandler public void phase(EnderDragonChangePhaseEvent event) {
        if (event.getNewPhase() == EnderDragon.Phase.BREATH_ATTACK) {
            if (launched) event.setCancelled(true);
            else launched = true;
        } else if (launched && event.getNewPhase() == EnderDragon.Phase.STRAFING) {
            event.setCancelled(true);
        }
    }
    private Block from;

    @Override public void onEnable() {
        getServer().getPluginManager().registerEvents(this, this);
    }

    private void check(boolean value, String error) {
        if (!value && errors.equals("-")) errors = error;
    }

    private static String xyz(Block block) {
        return block.getX() + "," + block.getY() + "," + block.getZ();
    }

    private void shrink() {
        var border = from.getWorld().getWorldBorder();
        border.setCenter(100, 100);
        border.setSize(40);
    }

    @EventHandler public void interact(PlayerInteractEvent event) {
        var actor = event.getPlayer();
        if (!actor.getName().equals(NAME) || mode.equals("idle")) return;
        var block = event.getClickedBlock();
        if (egg ? block == null || block.getType() != Material.DRAGON_EGG
                : event.getMaterial() != Material.GLASS_BOTTLE
                || event.getAction() != Action.RIGHT_CLICK_AIR && event.getAction() != Action.RIGHT_CLICK_BLOCK) return;
        ++clicks;
        from = block;
        action = event.getAction().name();
        hand = String.valueOf(event.getHand());
        check(Bukkit.isPrimaryThread() && actor == Bukkit.getPlayerExact(NAME), "actor");
        check(event.getHand() == EquipmentSlot.HAND || event.getHand() == EquipmentSlot.OFF_HAND, "hand");
        if (block != null) check(block.getWorld() == actor.getWorld(), "world");
        if (mode.equals("borderBefore")) shrink();
        if (mode.equals("cancel")) {
            event.setCancelled(true);
            ++vetoes;
        } else if (mode.equals("swap")) {
            var next = new ItemStack(Material.CARROT, 3);
            if (event.getHand() == EquipmentSlot.OFF_HAND) actor.getInventory().setItemInOffHand(next);
            else actor.getInventory().setItemInMainHand(next);
            actor.updateInventory();
        }
    }

    @EventHandler public void movement(BlockFromToEvent event) {
        if (event.getBlock().getType() != Material.DRAGON_EGG) return;
        ++moves;
        var source = event.getBlock();
        var target = event.getToBlock();
        check(Bukkit.isPrimaryThread() && from != null && from.getLocation().equals(source.getLocation()), "source");
        check(source.getWorld() == target.getWorld() && event.getFace() == BlockFace.SELF
                && target.getType().isAir() && event.getToBlock() == target, "destination");
        check(Math.abs(source.getX() - target.getX()) <= 15 && Math.abs(source.getZ() - target.getZ()) <= 15
                && Math.abs(source.getY() - target.getY()) <= 7, "range");
        to = xyz(target);
        if (mode.equals("borderAfter")) shrink();
        if (mode.equals("deny")) {
            event.setCancelled(true);
            ++vetoes;
        } else if (mode.equals("stale")) target.setType(Material.GOLD_BLOCK, false);
    }

    @EventHandler public void damage(EntityDamageByEntityEvent event) {
        if (!(event.getEntity() instanceof Player actor) || !actor.getName().equals(NAME)
                || event.getCause() != EntityDamageEvent.DamageCause.DRAGON_BREATH) return;
        ++breaths;
        check(event.getDamager() instanceof EnderDragon && event.getDamageSource().getDamageType()
                == org.bukkit.damage.DamageType.DRAGON_BREATH && event.getDamage() > 0, "breath_cause");
        event.setCancelled(true);
    }

    private static String stack(ItemStack stack) {
        return stack == null || stack.getType().isAir() ? "AIR:0" : stack.getType().name() + ":" + stack.getAmount();
    }

    private void arm(Player player, String[] args) {
        egg = args[1].equals("egg");
        mode = args[4];
        clicks = moves = vetoes = 0;
        from = null;
        action = hand = to = "-";
        var inv = player.getInventory();
        inv.clear();
        inv.setHeldItemSlot(0);
        var input = new ItemStack(egg ? Material.STICK : Material.GLASS_BOTTLE, Integer.parseInt(args[3]));
        if (mode.equals("custom")) {
            var meta = input.getItemMeta();
            meta.setDisplayName("Keep bottle");
            check(input.setItemMeta(meta), "name");
        }
        boolean off = args[2].equals("off");
        var spare = new ItemStack(Material.APPLE, 7);
        inv.setItemInMainHand(off ? spare : input);
        inv.setItemInOffHand(off ? input : spare);
        player.updateInventory();
    }

    private void water(Player player) {
        Block target = player.getLocation().getBlock().getRelative(BlockFace.DOWN);
        for (BlockFace side : new BlockFace[]{BlockFace.NORTH, BlockFace.EAST, BlockFace.SOUTH,
                BlockFace.WEST, BlockFace.DOWN}) target.getRelative(side).setType(Material.STONE, false);
        target.getRelative(BlockFace.UP).setType(Material.AIR, false);
        target.setType(Material.WATER, false);
    }

    @Override public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        Player player = Bukkit.getPlayerExact(NAME);
        if (player == null || args.length == 0) return false;
        switch (args[0]) {
            case "arm" -> arm(player, args);
            case "read" -> { }
            case "restore" -> player.getWorld().getWorldBorder().reset();
            case "cloud" -> {
                var dragon = player.getWorld().getEnderDragonBattle().getEnderDragon();
                if (launched) break; // the first cloud may still be crossing the network
                if (dragon.getPhase() == EnderDragon.Phase.BREATH_ATTACK) dragon.setPhase(EnderDragon.Phase.HOVER);
                dragon.setPhase(EnderDragon.Phase.BREATH_ATTACK);
                check(dragon.getPhase() == EnderDragon.Phase.BREATH_ATTACK, "dragon_phase");
            }
            case "water" -> water(player);
            default -> { return false; }
        }
        var inv = player.getInventory();
        int bottles = 0, water = 0, breath = 0;
        boolean named = false;
        for (ItemStack slot : inv.getContents()) {
            if (slot == null) continue;
            switch (slot.getType()) {
                case GLASS_BOTTLE -> {
                    bottles += slot.getAmount();
                    named |= slot.hasItemMeta() && slot.getItemMeta().hasDisplayName();
                }
                case POTION -> water += slot.getAmount();
                case DRAGON_BREATH -> breath += slot.getAmount();
                default -> { }
            }
        }
        sender.sendMessage("DI mode=" + mode + " clicks=" + clicks + " moves=" + moves + " vetoes=" + vetoes
                + " action=" + action + " hand=" + hand + " from=" + (from == null ? "-" : xyz(from))
                + " to=" + to + " main=" + stack(inv.getItemInMainHand()) + " off=" + stack(inv.getItemInOffHand())
                + " bottles=" + bottles + " water=" + water + " breath=" + breath + " named=" + named
                + " below=" + player.getLocation().getBlock().getRelative(BlockFace.DOWN).getType()
                + " hits=" + breaths + " errors=" + errors + " end");
        return true;
    }
}
