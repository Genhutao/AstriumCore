package probe;

import com.destroystokyo.paper.event.player.PlayerReadyArrowEvent;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.AbstractArrow;
import org.bukkit.entity.Arrow;
import org.bukkit.entity.Cow;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.entity.SpectralArrow;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityPotionEffectEvent;
import org.bukkit.event.entity.EntityShootBowEvent;
import org.bukkit.event.entity.ProjectileHitEvent;
import org.bukkit.event.entity.ProjectileLaunchEvent;
import org.bukkit.event.player.PlayerPickupArrowEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.util.Vector;

/** Compiled against the real Paper API by player_death_probe. */
public final class SpectralProbe extends JavaPlugin implements Listener {
    private String mode = "plain", failure = "-", changed = "-", last = "-";
    private int ready, shot, launch, hit, damage, effect, pickup;
    private SpectralArrow retained;
    private LivingEntity subject;

    @Override public void onEnable() { getServer().getPluginManager().registerEvents(this,this); }

    private void verify(boolean condition, String reason) {
        if (!Bukkit.isPrimaryThread()) failure = "wrong-thread";
        if (!condition && failure.equals("-")) failure = reason;
    }

    @EventHandler public void ready(PlayerReadyArrowEvent event) {
        ++ready;
        verify(event.getArrow().getType() == Material.SPECTRAL_ARROW, "priority");
    }

    @EventHandler public void shoot(EntityShootBowEvent event) {
        ++shot;
        verify(event.getConsumable().getType() == Material.SPECTRAL_ARROW &&
                event.shouldConsumeItem() && event.getProjectile() instanceof SpectralArrow, "ammo");
        retained = (SpectralArrow)event.getProjectile();
        verify(retained.getShooter() == event.getEntity() && retained.getGlowingTicks() == 200 &&
                !retained.isValid(), "proposal");
        if (mode.equals("cancel-shot")) event.setCancelled(true);
        if (mode.equals("swap")) ((Player)event.getEntity()).getInventory()
                .setItemInOffHand(new ItemStack(Material.APPLE,3));
        if (mode.equals("free")) event.setConsumeItem(false);
        retained.setGlowingTicks(switch (mode) {
            case "short" -> 34;
            case "zero" -> 0;
            case "preserve", "override" -> 120;
            case "saved" -> 1007;
            case "mob" -> 1200;
            default -> 200;
        });
    }

    @EventHandler public void launch(ProjectileLaunchEvent event) {
        if (!(event.getEntity() instanceof SpectralArrow arrow)) return;
        ++launch;
        verify(arrow.getType() == EntityType.SPECTRAL_ARROW && !(arrow instanceof Arrow) &&
                arrow.getItemStack().getType() == Material.SPECTRAL_ARROW && !arrow.isValid(), "class");
        if (retained != null) verify(arrow == retained, "identity");
        retained = arrow;
        if (mode.equals("cancel-launch")) event.setCancelled(true);
    }

    @EventHandler public void hit(ProjectileHitEvent event) {
        if (!(event.getEntity() instanceof SpectralArrow arrow)) return;
        ++hit;
        verify(arrow.isValid() && arrow == retained && arrow.getWorld().getEntity(arrow.getUniqueId()) == arrow,
                "hit");
        last = event.getHitEntity() == null ? "block" : event.getHitEntity().getType().name();
        if (mode.equals("cancel-hit")) event.setCancelled(true);
    }

    @EventHandler public void hurt(EntityDamageByEntityEvent event) {
        if (!(event.getDamager() instanceof SpectralArrow arrow)) return;
        ++damage;
        subject = (LivingEntity)event.getEntity();
        verify(event.getDamageSource().getDirectEntity() == arrow &&
                event.getDamageSource().getCausingEntity() == arrow.getShooter(), "source");
        if (mode.equals("cancel-damage")) event.setCancelled(true);
        event.setDamage(2);
    }

    @EventHandler public void effect(EntityPotionEffectEvent event) {
        if (event.getCause() != EntityPotionEffectEvent.Cause.ARROW) return;
        ++effect;
        verify(subject == event.getEntity() && event.getModifiedType() == PotionEffectType.GLOWING &&
                event.getNewEffect().getDuration() == retained.getGlowingTicks(), "effect");
        changed = event.getAction() + "/" + event.isOverride() + "/" + (event.getOldEffect() == null ?
                "-" : event.getOldEffect().getAmplifier()) + "/" + event.getNewEffect().getDuration();
        if (mode.equals("cancel-effect")) event.setCancelled(true);
        if (mode.equals("override")) event.setOverride(true);
    }

    @EventHandler public void pickup(PlayerPickupArrowEvent event) {
        if (!(event.getArrow() instanceof SpectralArrow)) return;
        ++pickup;
        verify(event.getItem().getItemStack().getType() == Material.SPECTRAL_ARROW &&
                event.getItem().getItemStack().getAmount() == 1, "pickup");
        if (mode.equals("cancel-pickup")) event.setCancelled(true);
    }

    private static String effectOf(LivingEntity entity) {
        if (entity == null || !entity.isValid()) return "-";
        var glow = entity.getPotionEffect(PotionEffectType.GLOWING);
        return entity.getHealth() + "/" + entity.isGlowing() + "/" + (glow == null ? "-" :
                glow.getDuration() + "/" + glow.getAmplifier());
    }

    @Override public boolean onCommand(CommandSender sender,Command command,String label,String[] args) {
        if (!(sender instanceof Player player) || !player.isOp()) return false;
        try {
            var victim = getServer().getPlayerExact("DeathVictim");
            var inv = player.getInventory();
            var world = player.getWorld();
            switch (args[0]) {
                case "prepare" -> {
                    for (var arrow : world.getEntitiesByClass(AbstractArrow.class)) arrow.remove();
                    retained = null;
                    subject = null;
                    ready = shot = launch = hit = damage = effect = pickup = 0;
                    last = changed = "-";
                    mode = args[1];
                    inv.clear();
                    inv.setHeldItemSlot(0);
                    var bow = new ItemStack(Material.BOW);
                    if (mode.equals("infinity")) bow.addUnsafeEnchantment(Enchantment.INFINITY,1);
                    inv.setItemInMainHand(bow);
                    inv.setItemInOffHand(new ItemStack(Material.SPECTRAL_ARROW,2));
                    inv.setItem(8,new ItemStack(Material.ARROW,4));
                    player.updateInventory();
                    if (victim != null) {
                        victim.setHealth(20);
                        victim.setGlowing(false);
                        victim.setSneaking(false);
                        victim.removePotionEffect(PotionEffectType.GLOWING);
                        if (mode.equals("preserve") || mode.equals("override"))
                            victim.addPotionEffect(new PotionEffect(PotionEffectType.GLOWING,-1,1));
                    }
                }
                case "hold" -> player.setActiveItemRemainingTime(71976);
                case "mode" -> mode = args[1];
                case "glow" -> victim.setGlowing(Boolean.parseBoolean(args[1]));
                case "sneak" -> victim.setSneaking(Boolean.parseBoolean(args[1]));
                case "api" -> {
                    var arrow = player.launchProjectile(SpectralArrow.class,new Vector(0,0,3),a -> {
                        verify(a.getGlowingTicks() == 200, "api-default");
                        a.setGlowingTicks(61);
                    });
                    verify(arrow != null && arrow == retained && arrow.getGlowingTicks() == 61, "api");
                }
                case "state" -> {}
                default -> throw new IllegalArgumentException("unknown operation");
            }
            var projectiles = world.getEntitiesByClass(SpectralArrow.class);
            verify(projectiles.size() == world.getEntitiesByClass(AbstractArrow.class).size() &&
                    world.getEntitiesByClass(Arrow.class).isEmpty(), "query-type");
            String detail = "-";
            if (!projectiles.isEmpty()) {
                var a = projectiles.iterator().next();
                if (retained == null) retained = a;
                verify(world.getEntity(a.getUniqueId()) == a && a.getShooter() == player &&
                        java.util.Arrays.asList(a.getChunk().getEntities()).contains(a) &&
                        world.getNearbyEntities(a.getLocation(),.2,.2,.2).contains(a), "query");
                if (a.isInBlock()) verify(a.getAttachedBlocks().size() == 1, "attached");
                detail = a.getEntityId() + "/" + a.getUniqueId() + "/" + a.getGlowingTicks() + "/" +
                        a.isInBlock() + "/" + a.getPickupStatus();
            }
            int normal = 0, spectral = 0;
            for (var stack : inv.getContents()) {
                if (stack == null) continue;
                if (stack.getType() == Material.ARROW) normal += stack.getAmount();
                if (stack.getType() == Material.SPECTRAL_ARROW) spectral += stack.getAmount();
            }
            String mob = "-";
            for (var cow : world.getEntitiesByClass(Cow.class)) {
                mob = cow.getEntityId() + "/" + effectOf(cow);
                if (cow.hasPotionEffect(PotionEffectType.GLOWING))
                    verify(cow.getActivePotionEffects().size() == 1, "mob-effect");
            }
            var off = inv.getItemInOffHand();
            var bow = inv.getItemInMainHand();
            player.sendMessage("SP mode=" + mode + " calls=" + ready + "/" + shot + "/" + launch + "/" + hit +
                    "/" + damage + "/" + effect + "/" + pickup + " ammo=" + normal + "/" + spectral +
                    " held=" + (off == null ? "-" : off.getType() + "/" + off.getAmount()) +
                    " wear=" + (bow == null ? 0 : bow.getDurability()) +
                    " active=" + player.isHandRaised() + " last=" + last + " action=" + changed +
                    " arrow=" + detail + " target=" + effectOf(victim) + " cow=" + mob + " fault=" + failure + " end");
        } catch (Throwable error) {
            error.printStackTrace();
            player.sendMessage("SP exception=" + error.getClass().getSimpleName() + " end");
        }
        return true;
    }
}
