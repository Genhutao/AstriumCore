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

    @EventHandler public void damage(EntityDamageByEntityEvent event) {
        if (!(event.getEntity() instanceof EnderDragon)) return;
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

    private void state(CommandSender sender) {
        World end = null;
        for (World level : Bukkit.getWorlds()) {
            if (level.getEnvironment() == World.Environment.THE_END) end = level;
            else check(level.getEnderDragonBattle() == null, "dimension");
        }
        if (end == null || end.getEnderDragonBattle() == null) throw new IllegalStateException("no End fight");
        var current = end.getEnderDragonBattle();
        if (battle == null) battle = current;
        check(current == battle, "battle_identity");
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
                + " rewrites=" + rewrites + " rewrittenBase=" + rewrittenBase + " errors=" + errors + " end");
    }

    @Override public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (args.length != 1) return false;
        try {
            switch (args[0]) {
                case "state" -> {}
                case "allow", "veto", "xp", "rewrite" -> mode = args[0];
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
