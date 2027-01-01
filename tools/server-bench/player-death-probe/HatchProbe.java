package probe;

import com.destroystokyo.paper.event.entity.ThrownEggHatchEvent;
import com.destroystokyo.paper.event.player.PlayerLaunchProjectileEvent;
import io.papermc.paper.registry.RegistryAccess;
import io.papermc.paper.registry.RegistryKey;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.damage.DamageType;
import org.bukkit.entity.Ageable;
import org.bukkit.entity.Chicken;
import org.bukkit.entity.Cow;
import org.bukkit.entity.Egg;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.entity.Snowball;
import org.bukkit.entity.ThrowableProjectile;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.CreatureSpawnEvent;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent.DamageCause;
import org.bukkit.event.entity.EntityDeathEvent;
import org.bukkit.event.entity.ProjectileHitEvent;
import org.bukkit.event.entity.ProjectileLaunchEvent;
import org.bukkit.event.player.PlayerEggThrowEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.util.Vector;

@SuppressWarnings({"deprecation","removal"})
public final class HatchProbe extends JavaPlugin implements Listener {
    private String mode = "hold", fault = "-", hit = "-", damage = "-";
    private int throwsSeen, launches, collisions, eggs, hatches, attempts, vetoes, damages, deaths;
    private ThrowableProjectile pending;
    private LivingEntity rejected, first;

    @Override public void onEnable() { getServer().getPluginManager().registerEvents(this, this); }

    private void check(boolean ok, String what) {
        if (!ok && fault.equals("-")) fault = what;
        if (!Bukkit.isPrimaryThread()) fault = "thread";
    }

    @EventHandler public void hand(PlayerLaunchProjectileEvent event) {
        if (!(event.getProjectile() instanceof Egg || event.getProjectile() instanceof Snowball)) return;
        ++throwsSeen;
        pending = (ThrowableProjectile)event.getProjectile();
        check(pending.getShooter() == event.getPlayer() &&
                pending.getItem().getType() == event.getItemStack().getType() &&
                pending.getItem().getAmount() == 1, "hand");
        if (mode.equals("cancel-hand")) event.setCancelled(true);
        if (mode.equals("free")) event.setShouldConsume(false);
        if (mode.equals("swap")) event.getPlayer().getInventory().setItemInMainHand(new ItemStack(Material.APPLE,2));
    }

    @EventHandler public void launch(ProjectileLaunchEvent event) {
        if (!(event.getEntity() instanceof Egg || event.getEntity() instanceof Snowball)) return;
        ++launches;
        if (pending == null) pending = (ThrowableProjectile)event.getEntity();
        check(pending == event.getEntity() && !pending.isValid() && pending.getWidth() == .25 &&
                pending.getType() == (pending instanceof Egg ? EntityType.EGG : EntityType.SNOWBALL), "launch");
        if (mode.equals("cancel-launch")) event.setCancelled(true);
        if (mode.equals("hold")) {
            pending.setGravity(false);
            pending.setVelocity(new Vector());
        }
    }

    @EventHandler public void hit(ProjectileHitEvent event) {
        if (!(event.getEntity() instanceof Egg || event.getEntity() instanceof Snowball)) return;
        ++collisions;
        var item = event.getEntity();
        if (pending == null) pending = (ThrowableProjectile)item;
        check(pending == item && item.isValid() && item.getWorld().getEntity(item.getUniqueId()) == item, "hit");
        var block = event.getHitBlock();
        hit = block == null ? "entity/" + event.getHitEntity().getEntityId() :
                block.getX() + "/" + block.getY() + "/" + block.getZ() + "/" + event.getHitBlockFace();
        if (mode.equals("skip") && block == null) event.setCancelled(true);
        if (mode.equals("veto-block") && block != null) event.setCancelled(true);
        if (mode.equals("remove")) item.remove();
    }

    @EventHandler public void contactDamage(EntityDamageByEntityEvent event) {
        if (!(event.getDamager() instanceof Egg || event.getDamager() instanceof Snowball)) return;
        ++damages;
        var source = event.getDamageSource();
        check(event.getCause() == DamageCause.PROJECTILE && source.getDamageType() == DamageType.THROWN &&
                source.getDirectEntity() == pending && source.getCausingEntity() == pending.getShooter(), "damage");
        damage = event.getEntityType() + "/" + event.getDamage();
        if (mode.equals("edit") || mode.equals("cancel-hit")) event.setDamage(4);
        if (mode.equals("cancel-hit")) event.setCancelled(true);
    }

    @EventHandler public void proposal(PlayerEggThrowEvent event) {
        ++eggs;
        check(event.getEgg() == pending && event.getEgg().getShooter() == event.getPlayer() &&
                event.getHatchingType() == EntityType.CHICKEN &&
                (event.isHatching() ? event.getNumHatches() == 1 || event.getNumHatches() == 4 :
                        event.getNumHatches() == 0), "proposal");
        event.setHatching(!mode.equals("none"));
        event.setNumHatches((byte)2);
        if (mode.equals("cow")) event.setHatchingType(EntityType.COW);
        try {
            event.setHatchingType(EntityType.PLAYER);
            check(false, "invalid-type");
        } catch (IllegalArgumentException expected) { }
    }

    @EventHandler public void hatch(ThrownEggHatchEvent event) {
        ++hatches;
        check(event.getEgg() == pending && event.isHatching() != mode.equals("none") &&
                event.getNumHatches() == (mode.equals("none") ? 0 : 2) &&
                event.getHatchingType() == (mode.equals("cow") ? EntityType.COW : EntityType.CHICKEN), "hatch");
        if (mode.equals("paper-veto")) event.setHatching(false);
        if (mode.equals("paper-remove")) event.getEgg().remove();
        if (mode.equals("paper-type")) event.setHatchingType(EntityType.COW);
        event.setNumHatches((byte)(mode.equals("partial") ? 3 : mode.equals("negative") ? -1 :
                mode.equals("full") ? 127 : 1));
    }

    @EventHandler public void spawn(CreatureSpawnEvent event) {
        if (event.getSpawnReason() != CreatureSpawnEvent.SpawnReason.EGG) return;
        ++attempts;
        var entity = event.getEntity();
        check(entity instanceof Ageable child && !child.isAdult() && child.getAge() == -24000 &&
                entity.getEntitySpawnReason() == event.getSpawnReason() &&
                entity.getWorld() == pending.getWorld() && !entity.isValid() &&
                entity.getWorld().getEntity(entity.getUniqueId()) == null, "candidate");
        if (entity instanceof Chicken chicken) {
            var variant = chicken.getVariant();
            var registry = RegistryAccess.registryAccess().getRegistry(RegistryKey.CHICKEN_VARIANT);
            check(variant == registry.get(variant.getKey()) && variant == (pending.getItem().getType() == Material.BLUE_EGG
                    ? Chicken.Variant.COLD : pending.getItem().getType() == Material.BROWN_EGG ?
                    Chicken.Variant.WARM : Chicken.Variant.TEMPERATE), "variant");
            check(Math.abs(chicken.getWidth()-.2) < .001 && Math.abs(chicken.getHeight()-.35) < .001, "dimensions");
        } else check(entity instanceof Cow && (mode.equals("cow") || mode.equals("paper-type")), "species");
        if (mode.equals("deny") || mode.equals("partial") && attempts == 2) {
            rejected = entity;
            ++vetoes;
            event.setCancelled(true);
        } else {
            if (first == null) first = entity;
        }
    }

    @EventHandler public void death(EntityDeathEvent event) {
        if (!(event.getEntity() instanceof Ageable child) || child.isAdult()) return;
        ++deaths;
        check(event.getDroppedExp() == 0 && event.getDrops().isEmpty(), "baby-loot");
    }

    @Override public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof Player p) || !p.isOp()) return false;
        try {
            var inv = p.getInventory();
            var world = p.getWorld();
            switch (args[0]) {
                case "prepare" -> {
                    inv.clear();
                    inv.setHeldItemSlot(0);
                    mode = args[1];
                    var stack = new ItemStack(Material.valueOf(args[2]),3);
                    if (mode.equals("off")) inv.setItemInOffHand(stack);
                    else inv.setItemInMainHand(stack);
                    p.updateInventory();
                    hit = damage = "-";
                    throwsSeen = launches = collisions = eggs = hatches = attempts = vetoes = damages = deaths = 0;
                    pending = null;
                    rejected = first = null;
                }
                case "api" -> {
                    var vector = new Vector(0,0,1.25);
                    var projectile = inv.getItemInMainHand().getType() == Material.EGG ?
                            p.launchProjectile(Egg.class,vector,shot -> shot.setGravity(false)) :
                            p.launchProjectile(Snowball.class,vector,shot -> shot.setGravity(false));
                    check(projectile == pending && projectile.isValid(), "api");
                }
                case "hunt" -> {
                    check(first != null && first.isValid(), "hunt");
                    check(p.teleport(first.getLocation()), "approach");
                }
                case "remove" -> {
                    for (var shot : world.getEntitiesByClass(ThrowableProjectile.class)) shot.remove();
                }
                case "state" -> {}
                default -> throw new IllegalArgumentException("invalid command");
            }
            if (rejected != null) check(!rejected.isValid() && rejected.isDead(), "rollback");
            if (first != null && deaths == 0) check(first.isValid() && !first.isDead() &&
                    world.getEntity(first.getUniqueId()) == first, "committed");
            var shots = new java.util.TreeSet<String>();
            for (var shot : world.getEntitiesByClass(ThrowableProjectile.class)) {
                check(shot.getShooter() == p && world.getEntity(shot.getUniqueId()) == shot &&
                        world.getNearbyEntities(shot.getLocation(),.25,.25,.25).contains(shot) &&
                        java.util.Arrays.asList(shot.getChunk().getEntities()).contains(shot) &&
                        (shot instanceof Egg ? world.getEntitiesByClass(Egg.class) :
                                world.getEntitiesByClass(Snowball.class)).contains(shot), "query");
                shots.add(shot.getItem().getType() + "/" + shot.getUniqueId());
            }
            var chicks = new java.util.ArrayList<String>();
            for (var bird : world.getEntitiesByClass(Chicken.class)) {
                check(bird.isValid() && bird.getEntitySpawnReason() == CreatureSpawnEvent.SpawnReason.EGG &&
                        bird.isAdult() == (bird.getAge() == 0) &&
                        Math.abs(bird.getBoundingBox().getHeight() - (bird.isAdult() ? .7 : .35)) < .001 &&
                        Math.abs(bird.getWidth() - (bird.isAdult() ? .4 : .2)) < .001, "growth");
                chicks.add(bird.getEntityId() + "/" + bird.getVariant().getKey().getKey() + "/" + bird.getAge());
            }
            if (chicks.size() > 10) throw new IllegalStateException("unexpected loaded chicken count");
            var hand = mode.equals("off") ? inv.getItemInOffHand() : inv.getItemInMainHand();
            p.sendMessage("HT calls=" + throwsSeen + "/" + launches + "/" + collisions + "/" + eggs + "/" +
                    hatches + "/" + attempts + "/" + vetoes + " held=" + hand.getType() + "/" + hand.getAmount() +
                    " hit=" + hit + " damage=" + damage + " damages=" + damages + " died=" + deaths +
                    " target=" + (first == null ? -1 : first.getEntityId()) +
                    " shots=" + String.join(",",shots) + " chicken=" + String.join(",",chicks) +
                    " cows=" + world.getEntitiesByClass(Cow.class).size() + " fault=" + fault + " end");
        } catch (Throwable error) {
            error.printStackTrace();
            p.sendMessage("HT exception=" + error.getClass().getSimpleName() + " end");
        }
        return true;
    }
}
