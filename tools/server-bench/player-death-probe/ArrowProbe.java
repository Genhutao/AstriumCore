package probe;

import com.destroystokyo.paper.event.player.PlayerReadyArrowEvent;
import java.util.UUID;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.AbstractArrow;
import org.bukkit.entity.Arrow;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDeathEvent;
import org.bukkit.event.entity.EntityShootBowEvent;
import org.bukkit.event.entity.ProjectileHitEvent;
import org.bukkit.event.entity.ProjectileLaunchEvent;
import org.bukkit.event.player.PlayerItemDamageEvent;
import org.bukkit.event.player.PlayerPickupArrowEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.util.Vector;

/** Compiled against Paper only. No runtime imports or native bridge access. */
@SuppressWarnings({"deprecation","removal"})
public final class ArrowProbe extends JavaPlugin implements Listener {
    private String mode = "plain", last = "-", chain = "-", hand = "-", fault = "-";
    private int ready, shoots, launched, hits, damages, wears, pickup, deaths, combust, fireHits;
    private double damage;
    private float force;
    private int elapsed;
    @EventHandler public void stop(io.papermc.paper.event.player.PlayerStopUsingItemEvent e) {
        if (e.getItem().getType() == Material.BOW) elapsed = e.getTicksHeldFor();
    }
    private Arrow retained;

    @Override public void onEnable() { getServer().getPluginManager().registerEvents(this,this); }

    private void verify(boolean condition, String reason) {
        if (!condition && fault.equals("-")) fault = reason;
        if (!Bukkit.isPrimaryThread()) fault = "thread";
    }

    @EventHandler public void ready(PlayerReadyArrowEvent e) {
        ++ready;
        verify(e.getArrow().getType() == Material.ARROW && e.getBow().getType() == Material.BOW,"ready");
        if (mode.equals("cancel-ready")) e.setCancelled(true);
    }

    @EventHandler public void shoot(EntityShootBowEvent e) {
        ++shoots;
        force = e.getForce();
        hand = e.getHand().name();
        verify(e.getBow().getType() == Material.BOW && e.getConsumable().getType() == Material.ARROW,"shoot");
        retained = (Arrow)e.getProjectile();
        verify(retained.getShooter() == e.getEntity() && retained.getEntityId() > 0 &&
                retained.getOwnerUniqueId().equals(e.getEntity().getUniqueId()),"owner");
        verify(!retained.isValid() && retained.getWorld().getEntity(retained.getUniqueId()) == null,"premature");
        if (mode.equals("cancel-shoot")) e.setCancelled(true);
        if (mode.equals("free")) e.setConsumeItem(false);
        if (mode.equals("swap")) ((Player)e.getEntity()).getInventory().setItem(8,new ItemStack(Material.APPLE,2));
        if (mode.equals("edit")) {
            retained.setVelocity(new Vector(0,0,2.75));
            retained.setDamage(3.5);
            retained.setCritical(false);
        }
    }

    @EventHandler public void launch(ProjectileLaunchEvent e) {
        if (!(e.getEntity() instanceof Arrow arrow)) return;
        ++launched;
        verify(arrow.getShooter() instanceof Player && !arrow.isValid(),"launch");
        if (retained != null) verify(arrow == retained,"launch-identity");
        retained = arrow;
        if (mode.equals("cancel-launch")) e.setCancelled(true);
        if (mode.equals("remove")) arrow.remove();
        if (mode.equals("swap-launch")) ((Player)arrow.getShooter()).getInventory().setItemInMainHand(
                new ItemStack(Material.APPLE,3));
        if (mode.equals("edit")) verify(!arrow.isCritical() && arrow.getDamage() == 3.5 &&
                arrow.getVelocity().getZ() == 2.75,"edits");
    }

    @EventHandler public void wear(PlayerItemDamageEvent e) {
        if (e.getItem().getType() != Material.BOW) return;
        ++wears;
        verify(e.getDamage() == 1,"wear");
        if (mode.equals("no-wear")) e.setCancelled(true);
        if (mode.equals("swap-wear")) e.getPlayer().getInventory().setItem(8,new ItemStack(Material.APPLE,4));
    }

    @EventHandler public void contact(ProjectileHitEvent e) {
        if (!(e.getEntity() instanceof Arrow arrow)) return;
        ++hits;
        verify(arrow.isValid() && arrow.getWorld().getEntity(arrow.getUniqueId()) == arrow,"contact");
        if (e.getHitEntity() == null) {
            var pos = e.getHitBlock();
            last = "block/" + pos.getX() + "/" + pos.getY() + "/" + pos.getZ() + "/" + e.getHitBlockFace();
        } else {
            last = "entity/" + e.getHitEntity().getEntityId() + "/" + e.getHitEntity().getType();
            if (mode.equals("cancel-hit")) e.setCancelled(true);
        }
    }

    @EventHandler public void ignition(org.bukkit.event.entity.EntityCombustByEntityEvent e) {
        if (!(e.getCombuster() instanceof Arrow arrow)) return;
        ++combust;
        verify(arrow.getShooter() instanceof Player && e.getEntity() instanceof Player &&
                e.getDuration() == 5f, "combustion");
        if (mode.equals("flame-cancel")) e.setCancelled(true);
        e.setDuration(2.5f);
    }
    @EventHandler public void burn(org.bukkit.event.entity.EntityDamageEvent e) {
        if (e.getCause() == org.bukkit.event.entity.EntityDamageEvent.DamageCause.FIRE_TICK) ++fireHits;
    }

    @EventHandler public void damage(EntityDamageByEntityEvent e) {
        if (!(e.getDamager() instanceof Arrow arrow)) return;
        ++damages;
        var source = e.getDamageSource();
        verify(source.getDirectEntity() == arrow && source.getCausingEntity() == arrow.getShooter() &&
                source.getDamageType().getKey().getKey().equals("arrow"),"damage-source");
        damage = e.getDamage();
        chain = e.getCause() + "/" + e.isCritical() + "/" + arrow.getDamage();
        if (mode.equals("cancel-damage")) e.setCancelled(true);
        if (mode.equals("edit")) e.setDamage(4);
        if (mode.equals("lethal")) e.setDamage(100);
        if (mode.equals("wall")) e.getEntity().getWorld().getBlockAt(0,-58,9).setType(Material.STONE);
    }

    @EventHandler public void pickup(PlayerPickupArrowEvent e) {
        ++pickup;
        verify(e.getArrow().isInBlock() && e.getItem().getItemStack().getType() == Material.ARROW &&
                e.getRemaining() == 0,"pickup");
        if (mode.equals("cancel-pickup") ||
                (mode.equals("cancel-shooter") && e.getPlayer() == e.getArrow().getShooter()))
            e.setCancelled(true);
    }

    @EventHandler public void death(EntityDeathEvent e) {
        if (e.getDamageSource().getDirectEntity() instanceof Arrow a) {
            ++deaths;
            verify(e.getDamageSource().getCausingEntity() == a.getShooter(),"death-source");
            e.setDroppedExp(3);
        }
    }

    private String view(Player player) {
        var world = player.getWorld();
        var arrows = world.getEntitiesByClass(Arrow.class);
        verify(arrows.size() == world.getEntitiesByClass(Projectile.class).size() &&
                arrows.size() == world.getEntitiesByClass(AbstractArrow.class).size(),"classes");
        if (arrows.isEmpty()) return "-";
        var a = arrows.iterator().next();
        if (retained == null) retained = a;
        var pos = a.getLocation();
        verify(a.getWorld() == world,"query-world");
        verify(world.getEntity(a.getUniqueId()) == a,"query-uuid");
        verify(java.util.Arrays.asList(pos.getChunk().getEntities()).contains(a),"query-chunk");
        if (pos.getZ() < 0 && a.getBoundingBox().getMaxZ() > 0) {
            var adjacent = world.getChunkAt(pos.getBlockX() >> 4, 0);
            verify(!java.util.Arrays.asList(adjacent.getEntities()).contains(a),"query-neighbour");
            var edge = pos.clone();
            edge.setZ(.05);
            verify(world.getNearbyEntities(edge,.2,.2,.02).contains(a),"query-overlap");
        }
        verify(a.getBoundingBox().contains(pos.toVector()),"query-box");
        verify(world.getNearbyEntities(pos,.5,.5,.5).contains(a),"query-near");
        if (a.isInBlock()) verify(a.getAttachedBlock() != null && a.getAttachedBlocks().size() == 1,"block");
        return arrows.size() + "/" + a.getEntityId() + "/" + a.getUniqueId() + "/" + a.isInBlock() + "/" +
                a.getPickupStatus() + "/" + a.getTrackedBy().size() + "/" + a.getOwnerUniqueId() + "/" +
                a.getLifetimeTicks() + "/" + a.getTicksLived();
    }

    @Override public boolean onCommand(CommandSender sender,Command command,String label,String[] args) {
        if (!(sender instanceof Player player) || !player.isOp()) return false;
        try {
            var inv = player.getInventory();
            switch (args[0]) {
                case "prepare" -> {
                    for (var a : player.getWorld().getEntitiesByClass(Arrow.class)) a.remove();
                    mode = args[1];
                    inv.clear();
                    inv.setHeldItemSlot(0);
                    var bow = new ItemStack(Material.BOW);
                    if (mode.equals("infinity")) bow.addUnsafeEnchantment(Enchantment.INFINITY,1);
                    if (mode.equals("power")) bow.addUnsafeEnchantment(Enchantment.POWER,3);
                    if (mode.startsWith("flame")) bow.addUnsafeEnchantment(Enchantment.FLAME,1);
                    if (mode.equals("offhand")) inv.setItemInOffHand(bow);
                    else inv.setItemInMainHand(bow);
                    if (!mode.equals("empty")) inv.setItem(8,new ItemStack(Material.ARROW,3));
                    player.updateInventory();
                    ready = shoots = launched = hits = damages = wears = pickup = deaths = 0;
                    combust = fireHits = 0;
                    retained = null;
                    elapsed = -1;
                    force = 0;
                    damage = 0;
                    last = chain = hand = "-";
                }
                case "mode" -> mode = args[1];
                case "target" -> getServer().getPlayerExact("DeathVictim").setHealth(20);
                case "quench" -> getServer().getPlayerExact("DeathVictim").setFireTicks(0);
                case "hold" -> player.setActiveItemRemainingTime(72000 - Integer.parseInt(args[1]));
                case "clear" -> {
                    for (var a : player.getWorld().getEntitiesByClass(Arrow.class)) a.remove();
                }
                case "volley" -> {
                    for (int i = 0; i < 64; ++i) {
                        retained = null;
                        var shot = player.launchProjectile(Arrow.class,new Vector(0,0,3),a ->
                                a.setPickupStatus(AbstractArrow.PickupStatus.ALLOWED));
                        verify(shot != null && shot.isValid() && shot == retained,"volley-launch");
                    }
                }
                case "launch" -> {
                    retained = null;
                    var shot = player.launchProjectile(Arrow.class,new Vector(0,0,2.5),a -> a.setDamage(4));
                    verify(shot != null && shot.isValid() && shot.getDamage() == 4 && shot == retained,"api-launch");
                }
                case "state" -> {}
                default -> throw new IllegalArgumentException("unknown action");
            }
            String view = view(player);
            var ammo = inv.getItem(8);
            var main = inv.getItemInMainHand();
            var off = inv.getItemInOffHand();
            if (main == null) main = new ItemStack(Material.AIR);
            if (off == null) off = new ItemStack(Material.AIR);
            int total = 0;
            for (var item : inv.getStorageContents()) {
                if (item != null && item.getType() == Material.ARROW) total += item.getAmount();
            }
            String active = player.isHandRaised() ? "yes" : "no";
            var victim = getServer().getPlayerExact("DeathVictim");
            String target = "-";
            int received = 0;
            if (victim != null) {
                for (var item : victim.getInventory().getStorageContents()) {
                    if (item != null && item.getType() == Material.ARROW) received += item.getAmount();
                }
                var shield = victim.getInventory().getItemInOffHand();
                target = victim.getHealth() + "/" + (shield == null ? "AIR/0" :
                        shield.getType() + "/" + shield.getDurability()) + "/" + victim.isBlocking();
            }
            sender.sendMessage("AP mode=" + mode + " active=" + active + " count=" + total +
                    " received=" + received + " ammo=" + (ammo == null ? "-" : ammo.getType() + "/" + ammo.getAmount()) +
                    " main=" + main.getType() + "/" + main.getDurability() + " off=" +
                    off.getType() + "/" + off.getDurability() + " calls=" + ready + "/" + shoots +
                    "/" + launched + "/" + wears + "/" + hits + "/" + damages + "/" + pickup + "/" + deaths +
                    " last=" + last + " damage=" + damage + " chain=" + chain + " hand=" + hand + " force=" + force +
                    " elapsed=" + elapsed + " ticks=" + player.getHandRaisedTime() + " burn=" + (victim == null ? -1 : victim.getFireTicks()) +
                    " combust=" + combust + " fireHits=" + fireHits +
                    " live=" + (retained != null && retained.isValid()) + " arrow=" + view + " victim=" + target + " fault=" + fault + " end");
        } catch (Throwable failure) {
            failure.printStackTrace();
            sender.sendMessage("AP failure=" + failure.getClass().getName() + " end");
        }
        return true;
    }
}
