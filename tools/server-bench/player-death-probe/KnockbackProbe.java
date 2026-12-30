package probe;

import java.util.Locale;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityKnockbackByEntityEvent;
import org.bukkit.event.entity.EntityKnockbackEvent;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.util.Vector;

/** Compiled against the public API. Check the two callbacks on the actual host thread. */
@SuppressWarnings({"deprecation", "removal"})
public final class KnockbackProbe extends JavaPlugin implements Listener {
    private Thread host;
    private boolean valid = true;
    private String mode = "default";
    private int bukkitCount, paperCount, target, source;
    private String cause = "-", force = "-", raw = "-", initial = "-", paper = "-", veto = "-";
    private LivingEntity recipient;

    @Override public void onEnable() {
        host = Thread.currentThread();
        getServer().getPluginManager().registerEvents(this, this);
    }

    private static String vector(Vector value) {
        return String.format(Locale.ROOT, "%.5f/%.5f/%.5f", value.getX(), value.getY(), value.getZ());
    }

    @EventHandler public void bukkit(EntityKnockbackEvent event) {
        valid &= getServer().isPrimaryThread() && !event.isAsynchronous() && Thread.currentThread() == host;
        if (!(event instanceof EntityKnockbackByEntityEvent pushed)) {
            valid = false;
            return;
        }
        valid &= bukkitCount == paperCount;
        ++bukkitCount;
        recipient = event.getEntity();
        target = recipient.getEntityId();
        source = pushed.getSourceEntity().getEntityId();
        cause = event.getCause().name();
        force = Double.toString(event.getForce());
        raw = vector(event.getKnockback());
        initial = vector(event.getFinalKnockback());
        if (!(recipient instanceof Player)) {
            var previous = recipient.getVelocity();
            valid &= recipient.getWorld().getEntity(recipient.getUniqueId()) == recipient
                    && previous.add(event.getKnockback()).distanceSquared(event.getFinalKnockback()) < 1E-12;
            previous.setX(999);
            valid &= recipient.getVelocity().getX() != 999;
        }
        event.getKnockback().setX(77);
        event.getFinalKnockback().setX(88);
        valid &= raw.equals(vector(event.getKnockback())) && initial.equals(vector(event.getFinalKnockback()));
        if (mode.equals("deny-bukkit") || mode.equals("resume")) event.setCancelled(true);
        if (mode.equals("bukkit") || mode.equals("paper")) {
            var requested = new Vector(.125, .25, -.375);
            event.setFinalKnockback(requested);
            requested.zero();
            valid &= event.getFinalKnockback().getX() == .125;
        }
    }

    @EventHandler public void paper(io.papermc.paper.event.entity.EntityKnockbackEvent event) {
        valid &= getServer().isPrimaryThread() && !event.isAsynchronous() && Thread.currentThread() == host;
        if (!(event instanceof com.destroystokyo.paper.event.entity.EntityKnockbackByEntityEvent pushed)) {
            valid = false;
            return;
        }
        ++paperCount;
        valid &= bukkitCount == paperCount && pushed.getHitBy() == pushed.getPushedBy() &&
                pushed.getEntity() == recipient && pushed.getHitBy().getEntityId() == source &&
                pushed.getCause().name().equals(cause) &&
                Math.abs(pushed.getKnockbackStrength() - Double.parseDouble(force)) < 1E-5;
        paper = vector(event.getKnockback());
        event.getKnockback().setX(99);
        valid &= vector(event.getKnockback()).equals(paper);
        boolean inherited = event.isCancelled();
        switch (mode) {
            case "deny-paper" -> event.setCancelled(true);
            case "resume" -> {
                event.setCancelled(false);
                pushed.setAcceleration(new Vector(.375, .125, -.25));
            }
            case "paper" -> event.setKnockback(new Vector(-.375, .125, .25));
            case "mob" -> event.setKnockback(new Vector(.875, 0, 0));
            case "invalid" -> pushed.getAcceleration().setZ(Double.NaN);
        }
        veto = inherited + "/" + event.isCancelled();
    }

    @Override public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (args.length > 0) {
            mode = args[0];
            bukkitCount = paperCount = source = target = 0;
            cause = force = raw = initial = paper = veto = "-";
            recipient = null;
            for (var online : getServer().getOnlinePlayers()) online.setVelocity(new Vector());
            if (mode.equals("offset")) getServer().getPlayer("DeathVictim").setVelocity(new Vector(.1, 0, .1));
        }
        String velocity = recipient instanceof Player player ? vector(player.getVelocity()) : "-";
        sender.sendMessage("DP-PUSH mode=" + mode + " count=" + bukkitCount + "/" + paperCount +
                " receiver=" + target + " from=" + source + " cause=" + cause + " force=" + force +
                " raw=" + raw + " initial=" + initial + " paper=" + paper + " veto=" + veto +
                " current=" + velocity + " clock=" + getServer().getCurrentTick() + " valid=" + valid);
        return true;
    }
}
