package probe;

import org.bukkit.Location;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityAirChangeEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityToggleSwimEvent;
import org.bukkit.plugin.java.JavaPlugin;

/** Compiled against the public Paper API. Only installed in the aquatic scenario. */
public final class SwimProbe extends JavaPlugin implements Listener {
    private Thread host;
    private boolean thread = true;
    private String mode = "allow";
    private int entries, exits, entered, left, air, drowning, negative;
    private String proposal = "-", oxygen = "-";

    @Override public void onEnable() {
        host = Thread.currentThread();
        getServer().getPluginManager().registerEvents(this, this);
    }

    private boolean target(org.bukkit.entity.Entity entity) {
        return entity instanceof Player player && player.getName().equals("DeathVictim");
    }

    @EventHandler public void toggle(EntityToggleSwimEvent event) {
        if (!target(event.getEntity())) return;
        Player player = (Player) event.getEntity();
        thread &= host == Thread.currentThread() && getServer().isPrimaryThread() && !event.isAsynchronous();
        proposal = player.isSwimming() + "/" + event.isSwimming();
        if (event.isSwimming()) entries++; else exits++;
        if (mode.equals(event.isSwimming() ? "hold-enter" : "hold-exit")) event.setCancelled(true);
        if (mode.equals("redirect") && event.isSwimming()) {
            player.teleport(new Location(player.getWorld(), 5.5, -59, .5));
        }
        if (mode.equals("nested")) player.setSwimming(event.isSwimming());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void allowed(EntityToggleSwimEvent event) {
        if (!target(event.getEntity())) return;
        if (event.isSwimming()) entered++; else left++;
    }

    @EventHandler public void breathe(EntityAirChangeEvent event) {
        if (!target(event.getEntity())) return;
        Player player = (Player) event.getEntity();
        thread &= host == Thread.currentThread() && getServer().isPrimaryThread() && !event.isAsynchronous();
        air++;
        int next = event.getAmount();
        if (next <= -20) negative++;
        if (mode.equals("hold-air")) event.setCancelled(true);
        if (mode.equals("edit-air")) event.setAmount(19);
        if (mode.equals("nested")) player.setRemainingAir(99);
        oxygen = player.getRemainingAir() + "/" + next + "/" + event.getAmount() + "/" + event.isCancelled();
    }

    @EventHandler public void damage(EntityDamageEvent event) {
        if (!target(event.getEntity()) || event.getCause() != EntityDamageEvent.DamageCause.DROWNING) return;
        thread &= host == Thread.currentThread() && getServer().isPrimaryThread() && !event.isAsynchronous();
        drowning++;
        if (mode.equals("hold-damage")) event.setCancelled(true);
    }

    @Override public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        Player player = getServer().getPlayer("DeathVictim");
        if (player == null || args.length != 1) return false;
        String action = args[0];
        if (action.startsWith("mode=")) mode = action.substring(5);
        else if (action.startsWith("air=")) player.setRemainingAir(Integer.parseInt(action.substring(4)));
        else if (action.startsWith("max=")) player.setMaximumAir(Integer.parseInt(action.substring(4)));
        else switch (action) {
            case "reset" -> {
                entries = exits = entered = left = air = drowning = negative = 0;
                proposal = oxygen = "-";
                thread = true;
            }
            case "start" -> player.setSwimming(true);
            case "stop" -> player.setSwimming(false);
            case "sprint" -> player.setSprinting(true);
            case "walk" -> player.setSprinting(false);
            case "state" -> {}
            default -> throw new IllegalArgumentException(action);
        }
        sender.sendMessage("SWIM mode=" + mode + " active=" + player.isSwimming() + " sprint=" +
                player.isSprinting() + " pose=" + player.getPose() + " eye=" + player.getEyeHeight() +
                " height=" + player.getHeight() + " water=" + player.isInWater() + "/" + player.isUnderWater() +
                "/" + player.isInBubbleColumn() + " lava=" + player.isInLava() +
                " events=" + entries + "/" + exits + " allowed=" + entered + "/" + left +
                " air=" + player.getRemainingAir() + " max=" + player.getMaximumAir() +
                " changes=" + air + " last=" + oxygen + " transition=" + proposal +
                " exhausted=" + negative + " drowned=" + drowning + " hp=" + player.getHealth() +
                " world=" + player.getWorld().getEnvironment() + " x=" + player.getX() +
                " y=" + player.getY() + " z=" + player.getZ() + " width=" + player.getWidth() +
                " cell=" + player.getLocation().getBlock().getBlockData().getAsString() +
                " upper=" + player.getLocation().getBlock().getRelative(0, 1, 0).getBlockData().getAsString() +
                " tick=" + player.getWorld().getGameTime() + " thread=" + thread + " .");
        return true;
    }
}
