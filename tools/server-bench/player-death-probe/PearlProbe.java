package probe;

import com.destroystokyo.paper.event.player.PlayerLaunchProjectileEvent;
import java.util.Locale;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.EnderPearl;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.entity.ThrowableProjectile;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.ProjectileHitEvent;
import org.bukkit.event.entity.ProjectileLaunchEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.util.Vector;

/** Public Paper API contracts for held throws and plugin-created pearls. */
@SuppressWarnings({"deprecation","removal"})
public final class PearlProbe extends JavaPlugin implements Listener {
    private String mode = "-", error = "-", location = "-", chain = "-";
    private EnderPearl retained;
    private String nextPosition = "-";
    private int thrown, launched, hits, teleports, damage;

    @Override public void onEnable() { getServer().getPluginManager().registerEvents(this,this); }

    private void check(boolean ok,String reason) {
        if (!ok && error.equals("-")) error = reason;
        if (!Bukkit.isPrimaryThread()) error = "thread";
    }

    @EventHandler public void thrown(PlayerLaunchProjectileEvent event) {
        if (!(event.getProjectile() instanceof EnderPearl pearl)) return;
        ++thrown;
        check(event.getItemStack().getType() == Material.ENDER_PEARL && pearl.getShooter() == event.getPlayer() &&
                pearl.getItem().getType() == Material.ENDER_PEARL, "hand");
        retained = pearl;
        if (mode.equals("veto-throw")) event.setCancelled(true);
        if (mode.equals("free")) event.setShouldConsume(false);
        if (mode.equals("replace")) event.getPlayer().getInventory().setItemInMainHand(new ItemStack(Material.APPLE,2));
    }

    @EventHandler public void launch(ProjectileLaunchEvent event) {
        if (!(event.getEntity() instanceof EnderPearl pearl)) return;
        ++launched;
        check(!pearl.isValid() && (retained == null || pearl == retained), "launch");
        retained = pearl;
        if (mode.equals("veto-launch")) event.setCancelled(true);
        if (mode.equals("hold")) {
            pearl.setVelocity(new Vector());
            pearl.setGravity(false);
        }
    }

    @EventHandler public void hit(ProjectileHitEvent event) {
        if (!(event.getEntity() instanceof EnderPearl pearl)) return;
        ++hits;
        check(pearl.isValid() && pearl.getWorld().getEntity(pearl.getUniqueId()) == pearl &&
                pearl.getShooter() instanceof Player owner && owner.getEnderPearls().contains(pearl),"hit");
        var b = event.getHitBlock();
        location = b == null ? "victim/" + event.getHitEntity().getEntityId() :
                b.getX() + "/" + b.getY() + "/" + b.getZ() + "/" + event.getHitBlockFace();
        if (mode.equals("veto-contact")) event.setCancelled(true);
    }

    @EventHandler public void teleport(PlayerTeleportEvent event) {
        if (event.getCause() != PlayerTeleportEvent.TeleportCause.ENDER_PEARL) return;
        ++teleports;
        check(hits == 1 && damage == 0 && event.getFrom().getWorld() == event.getTo().getWorld(), "teleport");
        if (mode.equals("veto-move")) event.setCancelled(true);
        if (mode.equals("redirect")) event.setTo(new Location(event.getFrom().getWorld(),4.5,-59,4.5,73,14));
        if (mode.equals("nether")) {
            var nether = Bukkit.getWorlds().stream().filter(w -> w.getEnvironment() == World.Environment.NETHER)
                    .findFirst().orElseThrow();
            event.setTo(new Location(nether,.5,130,.5,110,-18));
        }
    }

    @EventHandler public void damage(EntityDamageEvent event) {
        if (!event.getDamageSource().getDamageType().getKey().getKey().equals("ender_pearl")) return;
        ++damage;
        check(teleports == 1 && event.getCause() == EntityDamageEvent.DamageCause.FALL &&
                event.getDamage() == 5, "damage");
        chain = event.getCause() + "/" + event.getEntity().getWorld().getEnvironment();
        if (mode.equals("plain")) {
            var player = (Player) event.getEntity();
            var arrival = player.getLocation().clone();
            getServer().getScheduler().runTask(this, () -> {
                var point = player.getLocation();
                check(4.9 < arrival.getZ() && arrival.getZ() < 5.1 && point.getWorld() == arrival.getWorld()
                        && point.distanceSquared(arrival) < 1e-9, "rewound-teleport");
                nextPosition = "ok";
            });
        }
        if (mode.equals("veto-cost")) event.setCancelled(true);
        if (mode.equals("edit-cost") || mode.equals("nether")) event.setDamage(2);
    }

    @Override public boolean onCommand(CommandSender sender, Command command,String label,String[] args) {
        if (!(sender instanceof Player player) || !player.isOp()) return false;
        try {
            var inv = player.getInventory();
            switch (args[0]) {
                case "prepare" -> {
                    for (var p : player.getEnderPearls()) p.remove();
                    inv.clear();
                    inv.setHeldItemSlot(0);
                    mode = args[1];
                    var stack = new ItemStack(Material.ENDER_PEARL,3);
                    if (mode.equals("off")) inv.setItemInOffHand(stack);
                    else inv.setItemInMainHand(stack);
                    player.setHealth(20);
                    player.setNoDamageTicks(0);
                    player.setCooldown(Material.ENDER_PEARL,0);
                    player.updateInventory();
                    retained = null;
                    thrown = launched = hits = teleports = damage = 0;
                    location = chain = nextPosition = "-";
                }
                case "api" -> {
                    var pearl = player.launchProjectile(EnderPearl.class,new Vector(0,0,1.5),p -> p.setGravity(false));
                    check(pearl != null && !pearl.hasGravity() && pearl == retained && pearl.isValid(), "api");
                }
                case "release" -> {
                    var current = player.getEnderPearls().iterator().next();
                    current.setVelocity(new Vector(0,0,1.5));
                    current.setGravity(true);
                }
                case "clear" -> {
                    for (var p : player.getEnderPearls()) p.remove();
                }
                case "state" -> {}
                default -> throw new IllegalArgumentException("unknown operation");
            }
            var pearls = player.getEnderPearls();
            String key = "-";
            if (!pearls.isEmpty()) {
                var p = pearls.iterator().next();
                var world = p.getWorld();
                check(p.getOwnerUniqueId().equals(player.getUniqueId()) &&
                        world.getEntitiesByClass(EnderPearl.class).contains(p) &&
                        world.getEntitiesByClass(ThrowableProjectile.class).contains(p) &&
                        world.getEntitiesByClass(Projectile.class).contains(p) && world.getEntity(p.getUniqueId()) == p &&
                        java.util.Arrays.asList(p.getChunk().getEntities()).contains(p) &&
                        p.getWidth() == .25 && p.getHeight() == .25, "query");
                key = p.getUniqueId().toString();
            }
            var stack = mode.equals("off") ? inv.getItemInOffHand() : inv.getItemInMainHand();
            Location at = player.getLocation();
            sender.sendMessage("PP mode=" + mode + " hand=" +
                    (stack == null ? "-" : stack.getType() + "/" + stack.getAmount()) + " owned=" + pearls.size() +
                    " id=" + key + " active=" + player.isHandRaised() + " cooldown=" + player.getCooldown(Material.ENDER_PEARL) +
                    " live=" + (retained != null && retained.isValid()) + " hp=" + player.getHealth() +
                    " calls=" + thrown + "/" + launched + "/" + hits + "/" + teleports + "/" + damage +
                    " next=" + nextPosition + " hit=" + location + " cause=" + chain + " world=" + at.getWorld().getEnvironment() +
                    " at=" + String.format(Locale.ROOT,"%.3f/%.3f/%.3f/%.1f/%.1f",at.getX(),at.getY(),at.getZ(),
                    at.getYaw(),at.getPitch()) + " fault=" + error + " end");
        } catch (Throwable failure) {
            failure.printStackTrace();
            sender.sendMessage("PP failure=" + failure.getClass().getName() + " end");
        }
        return true;
    }
}
