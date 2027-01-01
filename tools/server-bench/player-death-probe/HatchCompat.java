package probe;

import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerEggThrowEvent;
import org.bukkit.plugin.java.JavaPlugin;

/** Keep cross-protocol recordings reproducible without replacing the egg or the newborn. */
public final class HatchCompat extends JavaPlugin implements Listener {
    @Override public void onEnable() { getServer().getPluginManager().registerEvents(this, this); }

    @EventHandler public void hatch(PlayerEggThrowEvent event) {
        event.setHatching(true);
        event.setNumHatches((byte)1);
    }
}
