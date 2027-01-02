package probe;

import io.papermc.paper.event.entity.EntityEffectTickEvent;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityDeathEvent;
import org.bukkit.event.entity.EntityPotionEffectEvent;
import org.bukkit.event.entity.EntityRegainHealthEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;

@SuppressWarnings({"deprecation", "removal"})
public final class MobEffectProbe extends JavaPlugin implements Listener {
    private final Set<String> errors = new LinkedHashSet<>();
    private LivingEntity target;
    private PotionEffectType key = PotionEffectType.SPEED;
    private String mode = "-", action = "-", cause = "-", damage = "-", result = "-";
    private int changes, expired, ticks, heals, hits, deaths, playerChanges;
    private boolean nested;

    @Override public void onEnable() { getServer().getPluginManager().registerEvents(this, this); }

    private void require(boolean value, String error) { if (!value) errors.add(error); }

    private void reset(String setting) {
        mode = setting;
        changes = expired = ticks = heals = hits = deaths = playerChanges = 0;
        action = cause = damage = result = "-";
    }

    @EventHandler public void effect(EntityPotionEffectEvent event) {
        if (event.getEntity() instanceof Player player && player.getName().equals("EffectRunner")) {
            if (event.getCause() == EntityPotionEffectEvent.Cause.COMMAND) {
                playerChanges++;
                if (mode.equals("playercancel")) event.setCancelled(true);
            }
            return;
        }
        if (target == null || !target.equals(event.getEntity())) return;
        changes++;
        cause = event.getCause().name();
        action = event.getAction().name();
        var old = event.getOldEffect();
        var next = event.getNewEffect();
        require((next == null ? old : next).getType() == event.getModifiedType(), "modified");
        if (event.getCause() == EntityPotionEffectEvent.Cause.EXPIRATION) {
            expired++;
            require(old != null && old.getDuration() == 0, "expiration-duration");
            if ((mode.equals("extend") || mode.equals("deferdamage")) && expired == 1) event.setCancelled(true);
            if (mode.equals("renew")) target.addPotionEffect(old.withDuration(400));
            return;
        }
        if (mode.equals("cancel") || mode.equals("keep") && event.getModifiedType() == PotionEffectType.LUCK)
            event.setCancelled(true);
        if (mode.equals("override")) event.setOverride(true);
        if (mode.equals("replace") && !nested) {
            nested = true;
            try {
                target.addPotionEffect(new PotionEffect(event.getModifiedType(), 2000, 5, true, false, true));
            } finally {
                nested = false;
            }
        }
    }

    @EventHandler public void tick(EntityEffectTickEvent event) {
        if (target == null || !target.equals(event.getEntity())) return;
        ++ticks;
        if (mode.equals("tickcancel")) event.setCancelled(true);
    }

    @EventHandler public void damage(EntityDamageEvent event) {
        if (target == null || !target.equals(event.getEntity())) return;
        ++hits;
        damage = event.getCause().name();
        require(event.getDamageSource().getDirectEntity() == null &&
                event.getDamageSource().getCausingEntity() == null, "attribution");
        if (mode.equals("damagecancel")) event.setCancelled(true);
        if (mode.equals("rewrite")) event.setDamage(2);
    }

    @EventHandler public void heal(EntityRegainHealthEvent event) {
        if (target == null || !target.equals(event.getEntity())) return;
        ++heals;
        if (mode.equals("healcancel")) event.setCancelled(true);
        if (mode.equals("rewrite")) event.setAmount(1);
    }

    @EventHandler public void death(EntityDeathEvent event) {
        if (target == null || !target.equals(event.getEntity())) return;
        deaths++;
        require(event.getDamageSource().getDirectEntity() == null && event.getDamageSource().getCausingEntity() == null
                && event.getEntity().getKiller() == null && event.getDroppedExp() == 0, "death-credit");
        event.getDrops().clear();
        event.getDrops().add(new ItemStack(Material.EMERALD, 2));
        if (mode.equals("revive")) {
            event.setCancelled(true);
            event.setReviveHealth(3.);
        }
    }

    private void select(String[] args) {
        World world = Bukkit.getWorlds().stream().filter(w -> w.getEnvironment().name().equals(args[1])).findFirst()
                .orElseThrow();
        int x = Integer.parseInt(args[2]);
        target = world.getLivingEntities().stream().filter(e -> !(e instanceof Player) && e.getY() >= 145 &&
                e.getX() >= x && e.getX() < x + 1 && Math.abs(e.getZ() - .5) < 1).findFirst().orElse(null);
        reset("-");
    }

    private String state() {
        boolean exists = target != null && target.isValid() && !target.isDead();
        var effect = !exists ? null : target.getPotionEffect(key);
        var all = !exists ? List.<PotionEffect>of() : target.getActivePotionEffects();
        if (exists) {
            require((effect != null) == target.hasPotionEffect(key), "presence");
            require(effect == null || all.contains(effect), "active");
            require(all.stream().map(PotionEffect::getType).distinct().count() == all.size(), "duplicates");
            require(target.isGlowing() == target.hasPotionEffect(PotionEffectType.GLOWING), "glow");
        }
        return "ME found=" + exists + " name=" + (target == null ? "-" : target.getType()) +
                " uid=" + (target == null ? "-" : target.getUniqueId()) +
                " wire=" + (target == null ? 0 : target.getEntityId()) + " key=" + key.getKey().getKey() +
                " hp=" + (exists ? target.getHealth() : -1.) + " y=" + (exists ? target.getY() : -1.) +
                " invisible=" + (exists && target.isInvisible()) + " glowing=" + (exists && target.isGlowing()) +
                " count=" + all.size() + " left=" + (effect == null ? 0 : effect.getDuration()) +
                " amp=" + (effect == null ? -1 : effect.getAmplifier()) +
                " flags=" + (effect == null ? "-" : (effect.isAmbient() ? "A" : "-") +
                (effect.hasParticles() ? "P" : "-") + (effect.hasIcon() ? "I" : "-")) +
                " cause=" + cause + " action=" + action + " changes=" + changes + " expired=" + expired +
                " ticks=" + ticks + " hits=" + hits + " dmg=" + damage + " heals=" + heals + " deaths=" + deaths +
                " players=" + playerChanges + " result=" + result + " errors=" +
                (errors.isEmpty() ? "-" : String.join(",", errors)) + " end";
    }

    @Override public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        try {
            switch (args[0]) {
                case "state" -> {}
                case "select" -> select(args);
                case "mode" -> reset(args[1]);
                case "key" -> key = java.util.Objects.requireNonNull(PotionEffectType.getByName(args[1]));
                case "add" -> result = "" + target.addPotionEffect(new PotionEffect(key, Integer.parseInt(args[1]),
                        Integer.parseInt(args[2]), args[3].contains("A"), args[3].contains("P"), args[3].contains("I")));
                case "many" -> result = "" + target.addPotionEffects(List.of(
                        new PotionEffect(PotionEffectType.SPEED, 900, 0, false, true, true),
                        new PotionEffect(PotionEffectType.LUCK, -1, 2, true, false, true)));
                case "clear" -> result = "" + target.clearActivePotionEffects();
                case "remove" -> target.removePotionEffect(key);
                default -> throw new IllegalArgumentException("unknown command");
            }
            sender.sendMessage(state());
        } catch (Throwable failure) {
            failure.printStackTrace();
            sender.sendMessage("PROBE ERROR " + failure);
        }
        return true;
    }
}
