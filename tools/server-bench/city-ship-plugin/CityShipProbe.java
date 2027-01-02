package probe;

import io.papermc.paper.event.player.PlayerItemFrameChangeEvent;
import java.util.Arrays;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.BlockFace;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.Item;
import org.bukkit.entity.ItemFrame;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.hanging.HangingBreakByEntityEvent;
import org.bukkit.event.hanging.HangingBreakEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;

/** Real Paper linkage. Never spawns entities, changes inventory or grants equipment. */
@SuppressWarnings({"deprecation", "removal"})
public final class CityShipProbe extends JavaPlugin implements Listener {
    private ItemFrame previous;
    private String mode = "normal", error = "-";
    private int clicks, offhand, rotations, removals, hits, breaks, physics, arrows;

    @Override public void onEnable() {
        Bukkit.getPluginManager().registerEvents(this, this);
    }

    private void check(boolean ok, String detail) {
        if (!ok && error.equals("-")) error = detail;
    }

    private void touch(ItemFrame frame) {
        check(Bukkit.isPrimaryThread() && frame.isValid() && !frame.isDead(), "live");
        check(frame.getWorld().getEnvironment() == World.Environment.THE_END, "dimension");
        check(frame.getType() == EntityType.ITEM_FRAME && !frame.isFixed() && frame.isVisible(), "type");
        check(frame.getWorld().getEntity(frame.getUniqueId()) == frame, "uuid");
        check(frame.getX() == 120.5 && frame.getY() == 66.5 && frame.getZ() == 109.96875, "location");
        check(frame.getAttachedFace() == BlockFace.SOUTH && frame.getFacing() == BlockFace.NORTH, "wall");
        var box = frame.getBoundingBox();
        check(box.getWidthX() == .75 && box.getHeight() == .75 && box.getWidthZ() == .0625, "bounds");
        if (previous != null && previous != frame) check(!previous.isValid(), "stale");
        previous = frame;
    }

    @EventHandler public void interact(PlayerInteractEntityEvent event) {
        if (!(event.getRightClicked() instanceof ItemFrame frame)) return;
        touch(frame);
        ++clicks;
        if (event.getHand() == EquipmentSlot.OFF_HAND) ++offhand;
        if ("cancelInteract".equals(mode)) event.setCancelled(true);
    }

    @EventHandler public void change(PlayerItemFrameChangeEvent event) {
        touch(event.getItemFrame());
        check(event.getItemStack().getType() == Material.ELYTRA, "changeStack");
        switch (event.getAction()) {
            case ROTATE -> ++rotations;
            case REMOVE -> ++removals;
            default -> check(false, "unexpectedPlacement");
        }
        if ("cancelChange".equals(mode)) event.setCancelled(true);
        if ("replace".equals(mode)) event.setItemStack(new ItemStack(Material.DIAMOND));
    }

    @EventHandler public void attack(EntityDamageByEntityEvent event) {
        if (!(event.getEntity() instanceof ItemFrame frame)) return;
        touch(frame);
        ++hits;
        if (event.getCause() == EntityDamageEvent.DamageCause.PROJECTILE) ++arrows;
        check(event.getDamageSource().getDirectEntity() == event.getDamager()
                && event.getDamageSource().getCausingEntity() instanceof Player, "attacker");
        if ("cancelHit".equals(mode)) event.setCancelled(true);
        if ("zero".equals(mode)) event.setDamage(0);
    }

    @EventHandler public void detach(HangingBreakEvent event) {
        if (!(event.getEntity() instanceof ItemFrame frame)) return;
        touch(frame);
        if (event instanceof HangingBreakByEntityEvent by) {
            check(event.getCause() == HangingBreakEvent.RemoveCause.ENTITY && by.getRemover() instanceof Player, "remover");
            ++breaks;
        } else {
            check(event.getCause() == HangingBreakEvent.RemoveCause.PHYSICS, "physics");
            ++physics;
            if ("repair".equals(mode)) frame.getWorld().getBlockAt(120, 66, 110).setType(Material.PURPUR_BLOCK);
        }
        if ("cancelBreak".equals(mode)) event.setCancelled(true);
    }

    @Override public boolean onCommand(CommandSender sender, Command command, String alias, String[] args) {
        if (args.length > 0) mode = args[0];
        var world = ((Player)sender).getWorld();
        int seen = 0, wire = 0, rot = -1, equipped = 0, viewers = 0;
        int wings = 0, frames = 0, droppedWings = 0, droppedFrames = 0;
        String id = "-";
        try {
            for (ItemFrame frame : world.getEntitiesByClass(ItemFrame.class)) {
                touch(frame);
                ++seen;
                wire = frame.getEntityId();
                id = frame.getUniqueId().toString();
                rot = frame.getRotation().ordinal();
                viewers = frame.getTrackedBy().size();
                check(Arrays.asList(frame.getChunk().getEntities()).contains(frame), "chunk");
                check(world.getNearbyEntities(frame.getLocation(), .1, .1, .1).contains(frame), "nearby");
                check(!world.getNearbyEntities(frame.getLocation().add(0,0,-.1), .02, .02, .02).contains(frame), "depth");
                var stack = frame.getItem();
                if (stack.getType() == Material.ELYTRA) {
                    equipped = 1;
                    stack.setAmount(17);
                    check(frame.getItem().getAmount() == 1, "mutable");
                } else check(stack.getType().isAir(), "stack");
            }
            if (seen == 0 && previous != null && previous.getWorld() == world)
                check(!previous.isValid() && previous.isDead() && world.getEntity(previous.getUniqueId()) == null, "gone");
            if (previous != null && previous.getWorld() != world)
                check(world.getEntity(previous.getUniqueId()) == null, "foreign");
            for (Item drop : world.getEntitiesByClass(Item.class)) {
                var stack = drop.getItemStack();
                if (stack.getType() == Material.ELYTRA) droppedWings += stack.getAmount();
                if (stack.getType() == Material.ITEM_FRAME) droppedFrames += stack.getAmount();
            }
            var hunter = Bukkit.getPlayerExact("WingHunter");
            if (hunter != null) for (var item : hunter.getInventory().getContents()) {
                if (item == null) continue;
                if (item.getType() == Material.ELYTRA) wings += item.getAmount();
                if (item.getType() == Material.ITEM_FRAME) frames += item.getAmount();
                check(item.getType() != Material.DIAMOND, "injected");
            }
        } catch (Throwable failure) {
            failure.printStackTrace();
            check(false, failure.getClass().getSimpleName());
        }
        sender.sendMessage("SF errors=" + error + " seen=" + seen + " wire=" + wire + " uuid=" + id
                + " rot=" + rot + " equipped=" + equipped + " viewers=" + viewers
                + " wings=" + wings + " frames=" + frames + " droppedWings=" + droppedWings
                + " droppedFrames=" + droppedFrames + " clicks=" + clicks + " offhand=" + offhand
                + " rotations=" + rotations + " removals=" + removals + " hits=" + hits
                + " breaks=" + breaks + " physics=" + physics + " arrows=" + arrows + " end");
        return true;
    }
}
