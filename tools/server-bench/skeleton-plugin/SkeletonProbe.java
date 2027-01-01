package probe;

import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.AbstractArrow;
import org.bukkit.entity.AbstractSkeleton;
import org.bukkit.entity.Arrow;
import org.bukkit.entity.Cow;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityCombustByEntityEvent;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityDeathEvent;
import org.bukkit.event.entity.EntityPotionEffectEvent;
import org.bukkit.event.entity.EntityShootBowEvent;
import org.bukkit.event.entity.ProjectileHitEvent;
import org.bukkit.event.entity.ProjectileLaunchEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.util.Vector;

/** Only native archer AI initiates shots. Event handlers inspect the reserved and published handles. */
@SuppressWarnings({"deprecation", "removal"})
public final class SkeletonProbe extends JavaPlugin implements Listener {
    private static final String RUNNER = "ArrowTarget";
    private String mode = "cancel", order = "", error = "-", target = "-";
    private AbstractSkeleton owner;
    private Arrow current;
    private Cow cow;
    private int first, gap, shots, launches, hits, damage, effects, combust, deaths, poisonTicks;
    private double raw, amount;
    private PotionEffect expected;

    @Override public void onEnable() { getServer().getPluginManager().registerEvents(this, this); }

    private void check(boolean ok, String stage) {
        if (!ok && error.equals("-")) error = stage;
    }

    private void validate(Arrow shot, boolean live) {
        check(Bukkit.isPrimaryThread() && shot.isValid() == live && !shot.isDead() &&
                shot.getType() == EntityType.ARROW && shot.getWorld() == owner.getWorld() &&
                shot.getShooter() == (owner.isValid() ? owner : null) && shot.getOwnerUniqueId().equals(owner.getUniqueId()), "identity");
        check((shot.getWorld().getEntity(shot.getUniqueId()) == shot) == live &&
                (Bukkit.getEntity(shot.getUniqueId()) == shot) == live, "publication");
        check(shot.getPickupStatus() == AbstractArrow.PickupStatus.DISALLOWED && !shot.isCritical() &&
                shot.getWeapon().getType() == Material.BOW && !shot.isShotFromCrossbow(), "equipment");
        check(shot.hasCustomEffects() == (expected != null) &&
                shot.getCustomEffects().size() == (expected == null ? 0 : 1), "custom-count");
        if (expected != null) {
            check(shot.hasCustomEffect(expected.getType()) && shot.getCustomEffects().getFirst().equals(expected) &&
                    shot.getColor().equals(expected.getType().getColor()), "custom-effect");
        } else check(shot.getColor() == null, "color");
    }

    @EventHandler public void shoot(EntityShootBowEvent event) {
        if (!(event.getEntity() instanceof AbstractSkeleton skeleton)) return;
        if (++shots > 1) {
            if (shots == 2) gap = Bukkit.getCurrentTick() - first;
            event.setCancelled(true);
            return;
        }
        first = Bukkit.getCurrentTick();
        order += "S";
        owner = skeleton;
        current = (Arrow) event.getProjectile();
        expected = switch (owner.getType()) {
            case STRAY -> new PotionEffect(PotionEffectType.SLOWNESS, 600, 0);
            case BOGGED -> new PotionEffect(PotionEffectType.POISON, 100, 0);
            case PARCHED -> new PotionEffect(PotionEffectType.WEAKNESS, 600, 0);
            default -> null;
        };
        check(event.getBow().getType() == Material.BOW && event.getHand() == EquipmentSlot.HAND &&
                event.getConsumable().getType() == Material.ARROW && event.getForce() == 1, "bow");
        validate(current, false);
        var equipment = owner.getEquipment();
        check(equipment.getHolder() == owner && equipment.getItemInMainHand().getType() == Material.BOW &&
                equipment.getItemInOffHand().getType().isAir() && !owner.isLeftHanded(), "bow-hand");
        equipment.getItemInMainHand().setAmount(0);
        check(equipment.getItem(EquipmentSlot.HAND).getAmount() == 1, "bow-copy");
        check(current.getVelocity().lengthSquared() > 1, "velocity");
        try {
            current.setShooter(Bukkit.getPlayerExact(RUNNER));
            check(false, "changed-owner");
        } catch (IllegalArgumentException expected) { }
        if (mode.equals("cancel")) event.setCancelled(true);
        if (mode.equals("remove")) current.remove();
    }

    @EventHandler public void launch(ProjectileLaunchEvent event) {
        if (!(event.getEntity() instanceof Arrow shot) || shot != current) return;
        ++launches;
        order += "L";
        validate(shot, false);
        if (mode.equals("launchcancel")) event.setCancelled(true);
        if (mode.equals("natural")) return;
        shot.setGravity(false);
        shot.setDamage(3);
        if (mode.equals("burn") || mode.equals("combustcancel")) shot.setFireTicks(100);
        if (mode.equals("freeze") || mode.equals("ownerleft") || mode.startsWith("cow")) shot.setVelocity(new Vector());
        else {
            var aim = Bukkit.getPlayerExact(RUNNER).getLocation().add(0, .9, 0).toVector();
            shot.setVelocity(aim.subtract(shot.getLocation().toVector()).normalize());
        }
    }

    @EventHandler public void hit(ProjectileHitEvent event) {
        if (event.getEntity() != current || event.getHitEntity() == null) return;
        ++hits;
        order += "H";
        target = event.getHitEntity().getType().name();
        validate(current, true);
        if (mode.equals("hitcancel") && hits == 1) event.setCancelled(true);
        if (mode.equals("hitremove")) current.remove();
    }

    @EventHandler public void hurt(EntityDamageByEntityEvent event) {
        if (event.getDamager() != current) return;
        ++damage;
        order += "D";
        var source = event.getDamageSource();
        check(event.getCause() == EntityDamageEvent.DamageCause.PROJECTILE &&
                source.getDamageType().getKey().getKey().equals("arrow") &&
                source.getDirectEntity() == current && source.getCausingEntity() == (owner.isValid() ? owner : null), "damage-source");
        raw = event.getDamage();
        if (mode.equals("damagecancel")) event.setCancelled(true);
        if (mode.equals("rewrite")) event.setDamage(2);
        if (mode.equals("cowkill")) event.setDamage(100);
        amount = event.getFinalDamage();
    }

    @EventHandler public void effect(EntityPotionEffectEvent event) {
        if (event.getCause() != EntityPotionEffectEvent.Cause.ARROW) return;
        ++effects;
        order += "P";
        check(expected != null && expected.equals(event.getNewEffect()) &&
                (event.getEntity() == cow || event.getEntity() == Bukkit.getPlayerExact(RUNNER)), "effect");
        if (mode.equals("strong")) check(!event.isOverride() && event.getOldEffect().getAmplifier() == 2, "strong");
        if (mode.equals("effectcancel")) event.setCancelled(true);
    }

    @EventHandler public void burn(EntityCombustByEntityEvent event) {
        if (event.getCombuster() != current) return;
        ++combust;
        order += "C";
        check(event.getDuration() == 5f && event.getEntity() == Bukkit.getPlayerExact(RUNNER), "burn");
        if (mode.equals("combustcancel")) event.setCancelled(true);
    }

    @EventHandler public void poison(EntityDamageEvent event) {
        if (cow == null || event.getEntity() != cow || event.getCause() != EntityDamageEvent.DamageCause.POISON) return;
        check(!(event instanceof EntityDamageByEntityEvent) && event.getDamageSource().getDirectEntity() == null &&
                event.getDamageSource().getCausingEntity() == null &&
                event.getDamageSource().getDamageType().getKey().getKey().equals("magic") &&
                event.getDamage() == 1, "poison-source");
        if (++poisonTicks == 1) event.setCancelled(true);
        if (poisonTicks == 2) event.setDamage(100);
    }

    @EventHandler public void death(EntityDeathEvent event) {
        if (event.getDamageSource().getDirectEntity() != current || current == null) return;
        ++deaths;
        order += "X";
        check(event.getEntity() == cow && event.getDamageSource().getCausingEntity() == owner &&
                cow.getKiller() == null && event.getDroppedExp() == 0, "death");
    }

    private void reset(String op) {
        if (current != null && current.isValid()) current.remove();
        shots = launches = hits = damage = effects = combust = deaths = first = gap = poisonTicks = 0;
        raw = amount = 0;
        current = null;
        owner = null;
        cow = null;
        expected = null;
        mode = op;
        order = "";
        error = target = "-";
    }

    @Override public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        try {
            String op = args.length == 0 ? "stats" : args[0];
            Player player = Bukkit.getPlayerExact(RUNNER);
            switch (op) {
                case "stats" -> { }
                case "draw" -> {
                    var archer = player.getWorld().getEntitiesByClass(AbstractSkeleton.class)
                            .stream().findFirst().orElseThrow();
                    int draw = archer.getActiveItemUsedTime();
                    if (draw != 0) {
                        check(draw <= 20 && archer.isAggressive() && archer.hasActiveItem() &&
                                archer.getActiveItemHand() == EquipmentSlot.HAND &&
                                archer.getActiveItem().getType() == Material.BOW &&
                                archer.getActiveItemRemainingTime() == 72000 - draw, "bow-draw");
                    }
                    sender.sendMessage("SA draw=" + draw + " errors=" + error + " end");
                    return true;
                }
                case "rest" -> {
                    reset("cancel");
                    player.setFireTicks(0);
                    player.setHealth(20);
                    for (var effect : player.getActivePotionEffects()) player.removePotionEffect(effect.getType());
                    for (var arrow : player.getWorld().getEntitiesByClass(Arrow.class)) arrow.remove();
                }
                case "aim" -> {
                    cow = player.getWorld().getEntitiesByClass(Cow.class).stream()
                            .filter(other -> other.getLocation().distanceSquared(current.getLocation()) < 15)
                            .findFirst().orElseThrow();
                    var aim = cow.getLocation().add(0, .8, 0).toVector();
                    current.setVelocity(aim.subtract(current.getLocation().toVector()).normalize());
                }
                case "release" -> {
                    check(!owner.isValid() && current.isValid() && current.getShooter() == null &&
                            current.getOwnerUniqueId().equals(owner.getUniqueId()), "owner-left");
                    var aim = player.getLocation().add(0, .9, 0).toVector();
                    current.setVelocity(aim.subtract(current.getLocation().toVector()).normalize());
                }
                case "discard" -> current.remove();
                default -> {
                    reset(op);
                    if (op.equals("strong")) player.addPotionEffect(new PotionEffect(PotionEffectType.SLOWNESS, 900, 2));
                }
            }
            boolean alive = current != null && current.isValid();
            if (alive) validate(current, true);
            var active = expected == null ? null : player.getPotionEffect(expected.getType());
            var mobEffect = expected == null || cow == null ? null : cow.getPotionEffect(expected.getType());
            if (cow != null && expected != null) {
                check((mobEffect != null) == cow.hasPotionEffect(expected.getType()) &&
                        (mobEffect == null || cow.getActivePotionEffects().contains(mobEffect)), "cow-effect");
            }
            var ammo = player.getInventory().getItem(8);
            check(ammo != null && ammo.getType() == Material.ARROW && ammo.getAmount() == 19, "ammo");
            sender.sendMessage("SA mode=" + mode + " order=" + (order.isEmpty() ? "-" : order) +
                    " now=" + Bukkit.getCurrentTick() + " first=" + first + " gap=" + gap +
                    " shots=" + shots + " launches=" + launches + " hits=" + hits + " damage=" + damage +
                    " effects=" + effects + " burns=" + combust + " deaths=" + deaths + " target=" + target +
                    " wire=" + (current == null ? -1 : current.getEntityId()) +
                    " uuid=" + (current == null ? "-" : current.getUniqueId()) +
                    " owner=" + (owner == null ? -1 : owner.getEntityId()) + " alive=" + alive +
                    " trackers=" + (alive ? current.getTrackedBy().size() : 0) + " blocking=" + player.isBlocking() +
                    " hp=" + player.getHealth() + " raw=" + raw + " amount=" + amount + " fire=" + player.getFireTicks() +
                    " ticks=" + (active == null ? 0 : active.getDuration()) +
                    " level=" + (active == null ? -1 : active.getAmplifier()) +
                    " cowticks=" + (mobEffect == null ? 0 : mobEffect.getDuration()) + " poison=" + poisonTicks +
                    " cowhp=" + (cow == null ? -1 : cow.getHealth()) + " errors=" + error + " end");
        } catch (RuntimeException | LinkageError failure) {
            failure.printStackTrace();
            sender.sendMessage("PROBE ERROR " + failure);
        }
        return true;
    }
}
