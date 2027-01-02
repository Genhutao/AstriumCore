package probe;

import com.destroystokyo.paper.event.player.PlayerElytraBoostEvent;
import io.papermc.paper.datacomponent.DataComponentTypes;
import io.papermc.paper.datacomponent.item.Fireworks;
import java.util.List;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.Firework;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.FireworkExplodeEvent;
import org.bukkit.event.entity.ProjectileLaunchEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.FireworkMeta;
import org.bukkit.plugin.java.JavaPlugin;

/** Compiled with paper-api only. Never instantiates a runtime implementation class. */
@SuppressWarnings({"removal","deprecation"})
public final class RocketFlightProbe extends JavaPlugin implements Listener {
    private String mode = "ok", error = "-", hand = "-";
    private int attempts, launches, bursts;
    private Firework last;

    @Override public void onEnable() {
        Bukkit.getPluginManager().registerEvents(this,this);
    }

    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    private static void components() {
        ItemStack stack = new ItemStack(Material.FIREWORK_ROCKET);
        check(stack.getData(DataComponentTypes.FIREWORKS).flightDuration() == 1, "prototype");
        for (int power : new int[]{0,1,2,3,127,128,255}) {
            FireworkMeta meta = (FireworkMeta)stack.getItemMeta();
            meta.setPower(power);
            check(meta.hasPower() && !meta.hasEffects(), "meta");
            check(stack.setItemMeta(meta), "apply");
            var copy = stack.clone();
            check(((FireworkMeta)copy.getItemMeta()).getPower() == power, "cloned");
            check(copy.getData(DataComponentTypes.FIREWORKS).flightDuration() == power, "flight");
            copy.setData(DataComponentTypes.FIREWORKS, Fireworks.fireworks(List.of(), 3));
            check(((FireworkMeta)copy.getItemMeta()).getPower() == 3 &&
                    ((FireworkMeta)stack.getItemMeta()).getPower() == power, "ownership");
        }
        for (int value : new int[]{-1,256}) {
            try {
                ((FireworkMeta)stack.getItemMeta()).setPower(value);
                throw new AssertionError("accepted invalid power");
            } catch (IllegalArgumentException good) { }
        }
    }

    @EventHandler public void boost(PlayerElytraBoostEvent event) {
        ++attempts;
        try {
            var p = event.getPlayer();
            var rocket = last = event.getFirework();
            check(Bukkit.isPrimaryThread() && p.isGliding() && event.shouldConsume(), "thread or mode");
            check(event.getItemStack().getType() == Material.FIREWORK_ROCKET && rocket.getAttachedTo() == p &&
                    rocket.getItem().getAmount() == 1 && rocket.getShooter() == p &&
                    rocket.getType() == EntityType.FIREWORK_ROCKET && !rocket.isDead(), "attachment");
            check(rocket.getLife() == 0 && !rocket.isDetonated() && !rocket.isShotAtAngle(), "initial state");
            var stack = rocket.getItem();
            int power = stack.getData(DataComponentTypes.FIREWORKS).flightDuration();
            int base = (power + 1) * 10;
            check(rocket.getMaxLife() >= base && rocket.getMaxLife() <= base + 11, "life");
            check(rocket.getMaxLife() == rocket.getTicksToDetonate(), "ticks");
            hand = event.getHand().name();
            switch (mode) {
                case "deny" -> event.setCancelled(true);
                case "gratis" -> event.setShouldConsume(false);
                case "replace" -> p.getInventory().setItem(event.getHand(), new ItemStack(Material.APPLE));
                case "reenter" -> check(p.fireworkBoost(stack) == null, "nested launch");
                case "long" -> check(rocket.setMaxLife(600), "lifetime");
            }
        } catch (Throwable failure) {
            error = failure.toString();
            event.setCancelled(true);
        }
    }

    @EventHandler public void launch(ProjectileLaunchEvent event) {
        if (!(event.getEntity() instanceof Firework rocket)) return;
        ++launches;
        if (mode.equals("launch-deny")) event.setCancelled(true);
        if (mode.equals("discard")) rocket.remove();
        if (mode.equals("unwear")) ((Player)rocket.getShooter()).getInventory().setChestplate(null);
        if (mode.equals("edit")) {
            var meta = rocket.getFireworkMeta();
            meta.setPower(2);
            rocket.setFireworkMeta(meta);
            rocket.setShotAtAngle(true);
        }
    }

    @EventHandler public void burst(FireworkExplodeEvent event) {
        ++bursts;
        try {
            check(Bukkit.isPrimaryThread() && event.getEntity().isDetonated(), "burst");
            if ("silent".equals(mode)) event.setCancelled(true);
        } catch (Throwable failure) {
            error = failure.toString();
        }
    }

    @Override public boolean onCommand(CommandSender sender, Command command, String alias, String[] args) {
        try {
            Player p = (Player)sender;
            if (!error.equals("-")) throw new AssertionError(error);
            var inv = p.getInventory();
            switch (args[0]) {
                case "components" -> components();
                case "start" -> {
                    int slot = inv.first(Material.FIREWORK_ROCKET);
                    check(slot >= 0 && inv.getItem(slot).getAmount() == 6, "expected six real rockets");
                    var result = inv.getItem(slot).clone();
                    inv.setItem(slot,null);
                    inv.setHeldItemSlot(0);
                    inv.setItemInMainHand(result);
                    inv.setItem(1,new ItemStack(Material.ELYTRA));
                    p.updateInventory();
                }
                case "swap" -> {
                    var main = inv.getItemInMainHand();
                    var off = inv.getItemInOffHand();
                    inv.setItemInMainHand(off);
                    inv.setItemInOffHand(main);
                    p.updateInventory();
                }
                case "mode" -> {
                    mode = args[1];
                    attempts = launches = bursts = 0;
                    hand = "-";
                }
                case "api", "alias" -> {
                    ItemStack rocket = new ItemStack(Material.FIREWORK_ROCKET);
                    last = args[0].equals("api") ? p.fireworkBoost(rocket) : p.boostElytra(rocket);
                    check(last != null && last.setMaxLife(500), "api launch");
                }
                case "hide", "show" -> {
                    Player viewer = Bukkit.getPlayerExact("WingWatch");
                    if (args[0].equals("hide")) viewer.hidePlayer(this,p);
                    else viewer.showPlayer(this,p);
                }
                case "roster" -> {
                    var viewer = Bukkit.getPlayerExact(args[1]);
                    check(last.isTrackedBy(viewer) == Boolean.parseBoolean(args[2]), "viewer state");
                }
                case "views" -> {
                    var world = p.getWorld();
                    check(last.isValid() && !last.isDead() && !last.isDetonated() &&
                            last.getAttachedTo() == p && last.getOwnerUniqueId().equals(p.getUniqueId()) &&
                            world.getEntity(last.getUniqueId()) == last &&
                            world.getEntitiesByClass(Firework.class).contains(last) &&
                            world.getNearbyEntities(p.getLocation(),4,4,4).contains(last), "view");
                }
                case "expire" -> last.detonate();
                case "removed" -> check(last.isDead() && !last.isValid() &&
                        last.getWorld().getEntity(last.getUniqueId()) == null, "still live");
                case "state" -> { }
                default -> throw new AssertionError("action");
            }
            var chest = inv.getChestplate();
            sender.sendMessage("WING " + args[0] + " " + mode + " " + attempts + "/" + launches + "/" + bursts
                    + " " + hand + " glide=" + p.isGliding() + " wear=" + (chest == null ? -1 : chest.getDurability())
                    + " id=" + (last == null ? 0 : last.getEntityId()) + " thread=" + Bukkit.isPrimaryThread());
        } catch (Throwable failure) {
            sender.sendMessage("PROBE ERROR " + failure);
            failure.printStackTrace();
        }
        return true;
    }
}
