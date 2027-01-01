package probe;

import java.util.HashSet;
import java.util.TreeSet;
import java.util.UUID;
import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.boss.BarColor;
import org.bukkit.boss.BarFlag;
import org.bukkit.boss.BarStyle;
import org.bukkit.boss.DragonBattle;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.EnderDragon;
import org.bukkit.entity.EnderDragonPart;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.CreatureSpawnEvent;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDeathEvent;
import org.bukkit.plugin.java.JavaPlugin;

/** Compiled against the public Paper API. All game actions come from protocol clients. */
@SuppressWarnings({"deprecation", "removal"})
public final class DragonProbe extends JavaPlugin implements Listener {
    private String mode = "allow", killer = "-", errors = "-";
    private int attempts, vetoes, spawns, xp = -1, initialXp = -1;
    private int hits, rewrites;
    private double lastBase, lastFinal, rewrittenBase;
    private EnderDragon last;
    private DragonBattle battle;
    private int heals, healVetoes, phaseChanges, phaseVetoes, blasts, blastVetoes, breaths;
    private double healAmount;
    private String result = "-", fromPhase = "-", toPhase = "-";

    @Override public void onEnable() {
        getServer().getPluginManager().registerEvents(this, this);
    }

    private void check(boolean condition, String label) {
        if (!condition && errors.equals("-")) errors = label;
    }

    @EventHandler public void spawn(CreatureSpawnEvent event) {
        if (!(event.getEntity() instanceof EnderDragon dragon) ||
                dragon.getWorld().getEnvironment() != World.Environment.THE_END ||
                event.getSpawnReason() == CreatureSpawnEvent.SpawnReason.COMMAND) return;
        ++spawns;
        check(event.getSpawnReason() == CreatureSpawnEvent.SpawnReason.DEFAULT
                && event.getSpawnReason() == dragon.getEntitySpawnReason(), "initial_origin");
        check(!dragon.isValid() && !dragon.isDead()
                && dragon.getWorld().getEntity(dragon.getUniqueId()) == null, "pending");
        last = dragon;
    }

    @EventHandler public void heal(org.bukkit.event.entity.EntityRegainHealthEvent event) {
        if (!(event.getEntity() instanceof EnderDragon)) return;
        ++heals;
        check(Bukkit.isPrimaryThread() && event.getRegainReason()
                == org.bukkit.event.entity.EntityRegainHealthEvent.RegainReason.ENDER_CRYSTAL
                && event.getAmount() > 0, "heal");
        if (mode.equals("healdeny")) {
            ++healVetoes;
            event.setCancelled(true);
        } else if (mode.equals("healedit")) event.setAmount(3);
        healAmount = event.getAmount();
    }

    @EventHandler public void phase(org.bukkit.event.entity.EnderDragonChangePhaseEvent event) {
        ++phaseChanges;
        check(Bukkit.isPrimaryThread() && event.getNewPhase() != null, "phase_event");
        fromPhase = String.valueOf(event.getCurrentPhase());
        if (mode.equals("phasedeny")) {
            ++phaseVetoes;
            event.setCancelled(true);
        } else if (mode.equals("phaseedit")) event.setNewPhase(EnderDragon.Phase.HOVER);
        toPhase = event.getNewPhase().name();
    }

    @EventHandler public void damage(EntityDamageByEntityEvent event) {
        if (event.getDamager() instanceof EnderDragon && event.getEntity() instanceof org.bukkit.entity.Player
                && event.getCause() == org.bukkit.event.entity.EntityDamageEvent.DamageCause.DRAGON_BREATH) {
            ++breaths;
            check(event.getDamageSource().getDamageType() == org.bukkit.damage.DamageType.DRAGON_BREATH, "breath_type");
            if (mode.equals("breathdeny")) event.setCancelled(true);
        }
        if (!(event.getEntity() instanceof EnderDragon)) return;
        if (event.getDamager() instanceof org.bukkit.entity.EnderCrystal) {
            ++blasts;
            check(event.getCause() == org.bukkit.event.entity.EntityDamageEvent.DamageCause.ENTITY_EXPLOSION,
                    "crystal_cause");
            if (mode.equals("blastdeny")) {
                ++blastVetoes;
                event.setCancelled(true);
            }
            return;
        }
        ++hits;
        lastBase = event.getDamage();
        if (mode.equals("rewrite")) {
            ++rewrites;
            rewrittenBase = lastBase;
            event.setDamage(13);
            mode = "allow";
        }
        lastFinal = event.getFinalDamage();
    }

    @EventHandler public void death(EntityDeathEvent event) {
        if (!(event.getEntity() instanceof EnderDragon dragon)) return;
        ++attempts;
        var fight = dragon.getDragonBattle();
        check(Bukkit.isPrimaryThread() && dragon.isDead() && dragon.getHealth() == 0, "death_state");
        check(dragon.getKiller() == event.getDamageSource().getCausingEntity(), "damage_source");
        var player = dragon.getKiller();
        killer = player == null ? "-" : player.getName();
        if (fight != null) {
            check(fight == dragon.getWorld().getEnderDragonBattle() && fight.getEnderDragon() == dragon,
                    "death_binding");
        }
        initialXp = event.getDroppedExp();
        if (mode.equals("veto")) {
            event.setReviveHealth(40);
            event.setCancelled(true);
            ++vetoes;
        } else if (mode.equals("xp")) {
            event.setDroppedExp(37);
        }
        xp = event.getDroppedExp();
        last = dragon;
        mode = "allow";
    }

    private int parts(EnderDragon dragon) {
        var parts = dragon.getParts();
        var ids = new HashSet<UUID>();
        int flags = 0;
        for (var complex : parts) {
            var part = (EnderDragonPart)complex;
            int index = part.getEntityId() - dragon.getEntityId();
            check(index > 0 && index <= 8 && ids.add(part.getUniqueId()), "part_ids");
            flags |= 1 << index;
            check(part.getParent() == dragon && complex.getParent() == dragon && part.isValid()
                    && part.getWorld() == dragon.getWorld() && part.getType() == dragon.getType(), "part_parent");
            check(part.getHealth() == dragon.getHealth() && part.getMaxHealth() == 200, "part_health");
            double width = switch (index) { case 1 -> 1; case 2 -> 3; case 3 -> 5; case 4, 5, 6 -> 2; default -> 4; };
            double height = index == 1 ? 1 : index <= 3 ? 3 : 2;
            var box = part.getBoundingBox();
            var pos = part.getLocation();
            check(part.getWidth() == width && part.getHeight() == height &&
                    Math.abs(box.getWidthX() - width) < .001 && Math.abs(box.getHeight() - height) < .001
                    && Math.abs(pos.getX() - box.getCenterX()) < .001
                    && Math.abs(pos.getY() - box.getMinY()) < .001
                    && Math.abs(pos.getZ() - box.getCenterZ()) < .001, "part_box");
        }
        check(flags == 510 && parts.size() == 8 && dragon.getParts().equals(parts), "part_count");
        return parts.size();
    }

    private World resolve() {
        World end = null;
        for (World level : Bukkit.getWorlds()) {
            if (level.getEnvironment() == World.Environment.THE_END) end = level;
            else check(level.getEnderDragonBattle() == null, "dimension");
        }
        if (end == null || end.getEnderDragonBattle() == null) throw new IllegalStateException("no End fight");
        var current = end.getEnderDragonBattle();
        if (battle == null) battle = current;
        check(current == battle, "battle_identity");
        return end;
    }

    private void crystals(CommandSender sender) {
        World end = resolve();
        var rows = new java.util.TreeMap<Integer, String>();
        var healing = battle.getHealingCrystals();
        var crystals = battle.getRespawnCrystals();
        var all = new java.util.LinkedHashSet<>(healing);
        all.addAll(crystals);
        for (var crystal : all) {
            var loc = crystal.getLocation();
            var beam = crystal.getBeamTarget();
            int wire = crystal.getEntityId();
            check(crystal.isValid() && !crystal.isDead() && crystal.getWorld() == end
                    && end.getEntity(crystal.getUniqueId()) == crystal, "crystal_identity");
            rows.put(wire, wire + "," + loc.getBlockX() + "," + (loc.getBlockY() - 1) + "," + loc.getBlockZ()
                    + "," + (crystal.isShowingBottom() ? 1 : 0) + "," + (crystal.isInvulnerable() ? 1 : 0)
                    + "," + (beam == null ? "-,-,-" : beam.getBlockX() + "," + beam.getBlockY() + "," + beam.getBlockZ()));
        }
        var dragon = battle.getEnderDragon();
        sender.sendMessage("DRAGON healing=" + healing.size() + " crystals=" + crystals.size() +
                " rows=" + (rows.isEmpty() ? "-" : String.join("|", rows.values())) +
                " hp=" + (dragon == null ? "0" : dragon.getHealth()) + " errors=" + errors + " end");
    }

    private void state(CommandSender sender) {
        World end = resolve();
        var dragon = battle.getEnderDragon();
        var bar = battle.getBossBar();
        check(bar.getColor() == BarColor.PINK && bar.getStyle() == BarStyle.SOLID
                && bar.hasFlag(BarFlag.PLAY_BOSS_MUSIC) && bar.hasFlag(BarFlag.CREATE_FOG)
                && !bar.hasFlag(BarFlag.DARKEN_SKY), "bar_style");
        var viewers = new TreeSet<String>();
        for (var player : bar.getPlayers()) {
            check(player.isOnline() && player.getWorld() == end, "bar_world");
            viewers.add(player.getName());
        }
        int count = 0;
        if (dragon != null) {
            check(dragon.isValid() && dragon.getWorld() == end && end.getEntity(dragon.getUniqueId()) == dragon
                    && dragon.getDragonBattle() == battle && dragon.getBossBar() == bar, "bound");
            check(dragon.getMaxHealth() == 200 && dragon.getDeathAnimationTicks() == 0
                    && dragon.getPodium().getWorld() == end, "dragon_state");
            count = parts(dragon);
        }
        var portal = battle.getEndPortalLocation();
        if (portal != null) check(portal.getWorld() == end, "portal_world");
        sender.sendMessage("DB mode=" + mode + " wire=" + (dragon == null ? 0 : dragon.getEntityId())
                + " phase=" + (dragon == null ? "-" : dragon.getPhase())
                + " hp=" + (dragon == null ? "0" : dragon.getHealth())
                + " max=" + (dragon == null ? "0" : dragon.getMaxHealth())
                + " previous=" + battle.hasBeenPreviouslyKilled()
                + " portal=" + (portal == null ? "-" : portal.getBlockX() + "," + portal.getBlockY() + "," + portal.getBlockZ())
                + " bar=" + bar.isVisible() + " progress=" + bar.getProgress()
                + " viewers=" + (viewers.isEmpty() ? "-" : String.join(",", viewers))
                + " parts=" + count + " origin=" + (dragon == null ? "-" : dragon.getEntitySpawnReason())
                + " attempts=" + attempts + " vetoes=" + vetoes + " xp=" + xp + " killer=" + killer
                + " initial=" + initialXp + " spawns=" + spawns + " lastValid=" + (last != null && last.isValid())
                + " hits=" + hits + " lastBase=" + lastBase + " lastFinal=" + lastFinal
                + " rewrites=" + rewrites + " rewrittenBase=" + rewrittenBase
                + " respawn=" + battle.getRespawnPhase() + " gateways=" + battle.getGatewayCount()
                + " deathTicks=" + (last == null ? 0 : last.getDeathAnimationTicks())
                + " heals=" + heals + " healVetoes=" + healVetoes + " healAmount=" + healAmount
                + " changes=" + phaseChanges + " phaseVetoes=" + phaseVetoes + " from=" + fromPhase + " to=" + toPhase
                + " blasts=" + blasts + " blastVetoes=" + blastVetoes + " breaths=" + breaths + " result=" + result
                + " healing=" + battle.getHealingCrystals().size() + " crystals=" + battle.getRespawnCrystals().size()
                + " errors=" + errors + " end");
    }

    @Override public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (args.length == 0) return false;
        try {
            result = "-";
            World world = resolve();
            switch (args[0]) {
                case "state" -> {}
                case "crystals" -> { crystals(sender); return true; }
                case "allow", "veto", "xp", "rewrite", "healdeny", "healedit", "phasedeny",
                        "phaseedit", "blastdeny", "breathdeny" -> mode = args[0];
                case "phase" -> {
                    var dragon = battle.getEnderDragon();
                    var requested = EnderDragon.Phase.valueOf(args[1]);
                    if (dragon != null) dragon.setPhase(requested);
                    result = Boolean.toString(dragon != null && dragon.getPhase() == requested);
                }
                case "gateway" -> {
                    if (args.length == 1) result = Boolean.toString(battle.spawnNewGateway());
                    else {
                        battle.spawnNewGateway(new org.bukkit.Location(world, Integer.parseInt(args[1]),
                                Integer.parseInt(args[2]), Integer.parseInt(args[3])));
                        result = "true";
                    }
                }
                case "respawn" -> {
                    battle.initiateRespawn();
                    result = Boolean.toString(battle.getRespawnPhase() != DragonBattle.RespawnPhase.NONE);
                }
                case "explicit" -> {
                    var chosen = new java.util.ArrayList<org.bukkit.entity.EnderCrystal>();
                    var all = world.getEntitiesByClass(org.bukkit.entity.EnderCrystal.class);
                    for (int i = 1; i < args.length; ++i) {
                        int wire = Integer.parseInt(args[i]);
                        chosen.add(all.stream().filter(it -> it.getEntityId() == wire).findFirst().orElse(null));
                    }
                    result = Boolean.toString(battle.initiateRespawn(chosen));
                }
                case "step" -> result = Boolean.toString(battle.setRespawnPhase(DragonBattle.RespawnPhase.valueOf(args[1])));
                case "reset" -> { battle.resetCrystals(); result = "true"; }
                case "portal" -> result = Boolean.toString(battle.generateEndPortal(Boolean.parseBoolean(args[1])));
                case "previous" -> {
                    boolean value = Boolean.parseBoolean(args[1]);
                    battle.setPreviouslyKilled(value);
                    result = Boolean.toString(value == battle.hasBeenPreviouslyKilled());
                }
                default -> { return false; }
            }
            state(sender);
        } catch (Throwable error) {
            error.printStackTrace();
            sender.sendMessage("DB errors=" + error.getClass().getSimpleName() + " end");
        }
        return true;
    }
}
