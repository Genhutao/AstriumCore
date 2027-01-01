package probe;

import io.papermc.paper.datacomponent.DataComponentTypes;
import io.papermc.paper.datacomponent.item.SuspiciousStewEffects;
import io.papermc.paper.potion.SuspiciousEffectEntry;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.inventory.meta.SuspiciousStewMeta;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.Damageable;
import org.bukkit.inventory.meta.Repairable;
import org.bukkit.plugin.java.JavaPlugin;

/** Seed real player stacks through Paper. Clicks and results are driven only by PLAY. */
public final class CraftProbe extends JavaPlugin implements Listener {
    private String mode = "normal", seen = "-";

    private String measuring = "", ruling = "";
    private int ticks, foods, amp, remaining;
    private boolean primary;

    @EventHandler public void onEffect(io.papermc.paper.event.entity.EntityEffectTickEvent event) {
        if (!event.getEntity().getName().equals("GridOwner")
            || !event.getType().getKey().getKey().equals(measuring)) return;
        primary &= Bukkit.isPrimaryThread();
        amp = event.getAmplifier();
        if (++ticks == 1) remaining = event.getEntity().getPotionEffect(event.getType()).getDuration();
        if ("veto".equals(ruling) || ("once".equals(ruling) && ticks == 1)) event.setCancelled(true);
    }

    @EventHandler public void onFood(org.bukkit.event.entity.FoodLevelChangeEvent event) {
        if (event.getItem() != null || !measuring.equals("saturation")
            || !event.getEntity().getName().equals("GridOwner")) return;
        primary &= Bukkit.isPrimaryThread();
        ++foods;
        if ("food-veto".equals(ruling)) event.setCancelled(true);
        if ("food-edit".equals(ruling)) event.setFoodLevel(event.getEntity().getFoodLevel() + 2);
    }

    @Override public void onEnable() {
        getServer().getPluginManager().registerEvents(this, this);
    }

    @EventHandler public void onDeath(PlayerDeathEvent event) {
        if (!event.getPlayer().getName().equals("GridOwner")) return;
        int logs = 0, apples = 0, damage = 0, unexpected = 0;
        for (ItemStack stack : event.getDrops()) {
            switch (stack.getType()) {
                case OAK_LOG -> logs += stack.getAmount();
                case APPLE -> apples += stack.getAmount();
                case DIAMOND_SWORD -> damage += ((Damageable) stack.getItemMeta()).getDamage();
                default -> unexpected++;
            }
        }
        seen = mode + "/" + logs + "/" + apples + "/" + damage + "/" + unexpected;
        switch (mode) {
            case "cancel" -> {
                event.setReviveHealth(13);
                event.setCancelled(true);
            }
            case "keep" -> {
                event.setKeepInventory(true);
                event.getDrops().clear();
            }
            case "select" -> {
                event.getDrops().removeIf(stack -> {
                    if (stack.getType() != Material.DIAMOND_SWORD) return false;
                    event.getItemsToKeep().add(stack);
                    return true;
                });
            }
            case "fail" -> {
                event.getDrops().clear();
                for (int i = 0; i < 4097; ++i) event.getDrops().add(new ItemStack(Material.STONE));
            }
            default -> { }
        }
    }

    private static ItemStack stack(String spec) {
        String[] parts = spec.split(":");
        ItemStack item = new ItemStack(Material.valueOf(parts[0]), Integer.parseInt(parts[1]));
        if (parts.length > 2 && parts[2].startsWith("r")) {
            Repairable repairable = (Repairable) item.getItemMeta();
            repairable.setRepairCost(Integer.parseInt(parts[2].substring(1)));
            if (!item.setItemMeta(repairable)) throw new AssertionError("repair cost");
        } else if (parts.length > 2) {
            Damageable damageable = (Damageable) item.getItemMeta();
            damageable.setDamage(Integer.parseInt(parts[2]));
            if (!item.setItemMeta(damageable)) throw new AssertionError("damage");
        }
        return item;
    }

    private static void check(boolean ok, String what) {
        if (!ok) throw new AssertionError(what);
    }

    private static void checkStew(ItemStack item, String key, int duration) {
        var type = PotionEffectType.getByKey(org.bukkit.NamespacedKey.minecraft(key));
        var meta = (SuspiciousStewMeta) item.getItemMeta();
        check(meta.hasCustomEffects() && meta.hasCustomEffect(type), "missing effect");
        var effects = meta.getCustomEffects();
        var first = effects.get(0);
        check(effects.size() == 1 && first.getType() == type && first.getDuration() == duration
            && first.getAmplifier() == 0, "bad effect " + effects);
        var component = DataComponentTypes.SUSPICIOUS_STEW_EFFECTS;
        var expected = SuspiciousEffectEntry.create(type, duration);
        check(item.hasData(component) && item.isDataOverridden(component)
            && item.getDataTypes().contains(component)
            && item.getData(component).effects().equals(java.util.List.of(expected)), "component");
        check(item.equals(ItemStack.deserializeBytes(item.serializeAsBytes())), "byte round trip");
        check(!meta.addCustomEffect(expected, true), "same effect");
        var other = new org.bukkit.potion.PotionEffect(type, 160, 2);
        check(!meta.addCustomEffect(other, false) && meta.addCustomEffect(other, true), "overwrite");
        check(meta.getCustomEffects().size() == 1 && meta.getCustomEffects().get(0).getAmplifier() == 0,
              "stew amplifier");
        var clone = meta.clone();
        check(clone.removeCustomEffect(type) && !clone.hasCustomEffects()
            && !clone.clearCustomEffects() && meta.hasCustomEffects(), "clone");
        var copy = item.clone();
        check(copy.setItemMeta(meta) && !copy.equals(item)
            && copy.getData(component).effects().get(0).duration() == 160, "meta snapshot");
        check(copy.equals(ItemStack.deserializeBytes(copy.serializeAsBytes())), "default duration");
        var builder = SuspiciousStewEffects.suspiciousStewEffects().add(expected);
        copy.setData(component, builder);
        builder.addAll(java.util.List.of(SuspiciousEffectEntry.create(type, 160)));
        check(copy.equals(item) && builder.build().effects().size() == 2, "builder snapshot");
        copy.setData(component, builder);
        check(!copy.equals(item) && copy.equals(ItemStack.deserializeBytes(copy.serializeAsBytes())),
              "ordered duplicate");
        copy.resetData(component);
        check(!copy.isDataOverridden(component), "reset");
        copy.copyDataFrom(item, component::equals);
        check(copy.equals(item), "filtered copy");
        check(meta.clearCustomEffects() && !meta.hasCustomEffects(), "clear");
    }

    @Override public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        try {
            var player = Bukkit.getPlayerExact("GridOwner");
            var inventory = player.getInventory();
            if ("death".equals(args[0])) {
                mode = args[1];
                seen = "-";
                sender.sendMessage("CRAFT death " + mode);
                return true;
            }
            if ("seen".equals(args[0])) {
                sender.sendMessage("CRAFT seen " + seen);
                return true;
            }
            switch (args[0]) {
                case "measure" -> {
                    player.clearActivePotionEffects();
                    player.setFoodLevel(3);
                    player.setSaturation(0);
                    player.setExhaustion(0);
                    player.setHealth(10);
                    primary = true;
                    ticks = foods = amp = remaining = 0;
                    measuring = args[1];
                    ruling = args[2];
                    if (args.length > 3) {
                        var type = PotionEffectType.getByKey(org.bukkit.NamespacedKey.minecraft(measuring));
                        check(player.addPotionEffect(new org.bukkit.potion.PotionEffect(type,
                            Integer.parseInt(args[3]), Integer.parseInt(args[4]))), "effect refused");
                    }
                    sender.sendMessage("CRAFT measure ok");
                    return true;
                }
                case "read" -> {
                    sender.sendMessage("CRAFT read " + measuring + " " + ticks + "/" + foods + "/" + amp
                        + "/" + remaining + "/" + primary + "/" + player.getHealth() + "/"
                        + player.getFoodLevel() + "/" + Math.round(player.getSaturation() * 10));
                    return true;
                }
                case "retag" -> {
                    var stack = inventory.getItem(0);
                    var meta = (Damageable) stack.getItemMeta();
                    meta.setDamage(Integer.parseInt(args[1]));
                    check(stack.setItemMeta(meta), "alias patch change");
                    sender.sendMessage("CRAFT retag ok");
                    return true;
                }
                case "stew" -> {
                    checkStew(inventory.getItem(0), args[1], Integer.parseInt(args[2]));
                    inventory.setHeldItemSlot(0);
                    player.setFoodLevel(3);
                    player.setSaturation(0);
                    player.setExhaustion(0);
                    sender.sendMessage("CRAFT stew ok");
                    return true;
                }
                case "reset" -> inventory.clear();
                case "pack" -> {
                    for (int i = 0; i < 36; ++i) inventory.setItem(i, new ItemStack(Material.STONE, 64));
                }
                case "sync" -> player.updateInventory();
                case "save" -> player.saveData();
                case "blocked" -> {
                    try {
                        player.saveData();
                        throw new AssertionError("Impossible snapshot accepted");
                    } catch (IllegalStateException expected) {
                        if (!inventory.contains(Material.STONE)) throw expected;
                    }
                }
                case "edit" -> { }
                default -> throw new AssertionError(args[0]);
            }
            for (int i = 1; i < args.length; ++i) {
                String[] pair = args[i].split("=");
                inventory.setItem(Integer.parseInt(pair[0]), stack(pair[1]));
            }
            sender.sendMessage("CRAFT " + args[0] + " ok");
        } catch (Throwable t) {
            t.printStackTrace();
            sender.sendMessage("PROBE ERROR " + t);
        }
        return true;
    }
}
