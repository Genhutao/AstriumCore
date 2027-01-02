package probe;

import java.util.Arrays;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.block.Block;
import org.bukkit.block.CreatureSpawner;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Entity;
import org.bukkit.entity.EntityType;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.CreatureSpawnEvent;
import org.bukkit.event.entity.SpawnerSpawnEvent;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;

/** Never creates a test mob. Both event paths must come from an active fortress spawner. */
public final class SpawnerProbe extends JavaPlugin implements Listener {
    private static final NamespacedKey MARK = new NamespacedKey("spawnerprobe", "resident");
    private String mode = "ignore", errors = "-", order = "";
    private Entity candidate;
    private int source, creature, accepted, denied;
    private Block block;

    @Override public void onEnable() { getServer().getPluginManager().registerEvents(this, this); }

    private void check(boolean ok, String error) {
        if (!ok && errors.equals("-")) errors = error;
    }

    private boolean wants(Entity entity) {
        return !mode.equals("ignore") && block != null && entity.getWorld() == block.getWorld() &&
                entity.getType() == EntityType.BLAZE && entity.getEntitySpawnReason() == CreatureSpawnEvent.SpawnReason.SPAWNER;
    }

    @EventHandler public void source(SpawnerSpawnEvent event) {
        if (!wants(event.getEntity())) return;
        candidate = event.getEntity();
        ++source;
        order += "S";
        var state = event.getSpawner();
        check(state != null && state.getWorld() == block.getWorld() && state.getLocation().equals(block.getLocation()) &&
                state.getSpawnedType() == EntityType.BLAZE && state.isSnapshot() && state.getSpawnCount() == 1 &&
                state.isActivated() && "fortress".equals(mark(state)), "source");
        check(!candidate.isValid() && candidate.getEntityId() > 0 && event.getLocation().getWorld() == block.getWorld(),
                "candidate");
        if (mode.equals("sourcecancel")) {
            event.setCancelled(true);
            ++denied;
        }
    }

    @EventHandler public void spawn(CreatureSpawnEvent event) {
        if (!wants(event.getEntity())) return;
        ++creature;
        order += "C";
        check(candidate == event.getEntity() && event.getSpawnReason() == CreatureSpawnEvent.SpawnReason.SPAWNER &&
                !candidate.isValid(), "creature");
        if (mode.equals("creaturecancel")) {
            event.setCancelled(true);
            ++denied;
        } else ++accepted;
    }

    private static String mark(CreatureSpawner spawner) {
        return spawner.getPersistentDataContainer().getOrDefault(MARK, PersistentDataType.STRING, "-");
    }

    private static CreatureSpawner state(Block target) {
        if (target.getType() != Material.SPAWNER || !(target.getState() instanceof CreatureSpawner value))
            throw new IllegalStateException("No spawner state at " + target.getLocation() + " type=" + target.getType());
        return value;
    }

    private void configure() {
        var first = state(block);
        var stale = state(block);
        check(first.isPlaced() && first.isSnapshot() && first.getSpawnedType() == EntityType.BLAZE &&
                first.getSpawnedEntity().getEntityType() == EntityType.BLAZE &&
                first.getSpawnedEntity().getAsString().contains("minecraft:blaze"), "snapshot");
        var copy = (CreatureSpawner) first.copy();
        copy.setSpawnCount(9);
        check(!copy.isPlaced() && first.getSpawnCount() == 4, "copy");
        first.setDelay(10000);
        first.setMinSpawnDelay(100);
        first.setMaxSpawnDelay(140);
        first.setSpawnCount(1);
        first.setMaxNearbyEntities(5);
        first.setRequiredPlayerRange(13);
        first.setSpawnRange(3);
        first.getPersistentDataContainer().set(MARK, PersistentDataType.STRING, "fortress");
        var originalLive = (CreatureSpawner) block.getState(false);
        check(first.update(false, false), "write");
        check(originalLive.getSpawnRange() == 3 && originalLive.getDelay() == 10000 &&
                "fortress".equals(mark(originalLive)), "live-after-edit");
        stale.setSpawnCount(8);
        check(!stale.update(true, false) && state(block).getSpawnCount() == 1, "stale");
        var live = (CreatureSpawner) block.getState(false);
        check(!live.isSnapshot() && live.getSpawnRange() == 3, "live");
        live.setSpawnRange(4);
        check(state(block).getSpawnRange() == 4 && first.getSpawnRange() == 3, "live-write");
        check(Arrays.stream(block.getChunk().getTileEntities()).anyMatch(t ->
                t instanceof CreatureSpawner c && c.getLocation().equals(block.getLocation()) &&
                c.getMinSpawnDelay() == 100 && mark(c).equals("fortress")), "chunk");
        live.resetTimer();
        check(state(block).getDelay() >= 100 && state(block).getDelay() < 140, "timer");
        live.setDelay(10000);
        try {
            live.setSpawnCount(17);
            check(false, "bounds");
        } catch (IllegalArgumentException expected) { }
        try {
            live.setSpawnedType(EntityType.ENDER_DRAGON);
            check(false, "unhandled-type");
        } catch (UnsupportedOperationException expected) { }
        check(state(block).getSpawnedType() == EntityType.BLAZE, "type-changed");
        check(originalLive.getDelay() == 10000 && originalLive.getSpawnRange() == 4, "live-after-timer");
    }

    private void arm(String op) {
        mode = op;
        source = creature = accepted = denied = 0;
        order = "";
        candidate = null;
        var current = state(block);
        current.setDelay(op.equals("ignore") ? 10000 : 3);
        check(current.update(), "arm");
    }

    @Override public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        try {
            if (args.length >= 4)
                block = Bukkit.getWorld("world_nether").getBlockAt(Integer.parseInt(args[1]),
                        Integer.parseInt(args[2]), Integer.parseInt(args[3]));
            if (args.length > 0) switch (args[0]) {
                case "setup" -> configure();
                case "sourcecancel", "creaturecancel", "allow", "ignore" -> arm(args[0]);
                case "read" -> { }
                default -> throw new IllegalArgumentException("unknown mode");
            }
            var value = state(block);
            int wire = candidate == null ? 0 : candidate.getEntityId();
            int alive = 0;
            for (var mob : block.getWorld().getEntitiesByClass(org.bukkit.entity.Blaze.class)) {
                if (mob.isValid() && mob.getEntitySpawnReason() == CreatureSpawnEvent.SpawnReason.SPAWNER) {
                    ++alive;
                    if (wire == mob.getEntityId()) check(candidate == mob, "identity");
                }
            }
            sender.sendMessage("SP mode=" + mode + " delay=" + value.getDelay() + " min=" + value.getMinSpawnDelay() +
                    " max=" + value.getMaxSpawnDelay() + " count=" + value.getSpawnCount() +
                    " limit=" + value.getMaxNearbyEntities() + " range=" + value.getSpawnRange() +
                    " required=" + value.getRequiredPlayerRange() + " marker=" + mark(value) +
                    " active=" + value.isActivated() + " source=" + source + " creature=" + creature +
                    " accepted=" + accepted + " denied=" + denied + " wire=" + wire +
                    " alive=" + alive + " valid=" + (candidate != null && candidate.isValid()) +
                    " order=" + (order.isEmpty() ? "-" : order) + " errors=" + errors + " end");
        } catch (RuntimeException | LinkageError failure) {
            failure.printStackTrace();
            sender.sendMessage("PROBE ERROR " + failure);
        }
        return true;
    }
}
