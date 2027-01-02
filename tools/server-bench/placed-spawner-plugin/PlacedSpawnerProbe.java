package probe;

import java.util.List;
import org.bukkit.*;
import org.bukkit.block.*;
import org.bukkit.block.spawner.SpawnerEntry;
import org.bukkit.command.*;
import org.bukkit.entity.*;
import org.bukkit.event.*;
import org.bukkit.event.entity.*;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;

/** Uses only Paper API. No summon, internal server access or direct NBT editing. */
public final class PlacedSpawnerProbe extends JavaPlugin implements Listener {
    private static final NamespacedKey NOTE = new NamespacedKey("cageprobe", "note");
    private String mode = "none", order = "-", errors = "-";
    private Block cage;
    private Entity candidate;
    private EntityType expected=EntityType.BLAZE;

    @Override public void onEnable() {
        getServer().getPluginManager().registerEvents(this,this);
    }

    private static void check(boolean value, String label) {
        if (!value) throw new AssertionError(label);
    }

    private static CreatureSpawner view(Block block, boolean snapshot) {
        var value = (CreatureSpawner)block.getState(snapshot);
        check(value.isPlaced() && value.isSnapshot() == snapshot, "snapshot");
        return value;
    }

    private static void blank(CreatureSpawner value, String label) {
        check(value.getSpawnedType() == null && value.getSpawnedEntity() == null &&
              value.getPotentialSpawns().isEmpty(), label);
    }

    private void setup(Block block) {
        block.setType(Material.AIR,false);
        block.setType(Material.SPAWNER,false);
        var stale = view(block,true);
        var orphan = view(block,false);
        blank(stale,"placed");
        check(stale.getDelay() == 20 && stale.getSpawnCount() == 4 && stale.isActivated(),"defaults");
        block.setType(Material.AIR,false);
        block.setType(Material.SPAWNER,false);
        stale.setSpawnedType(EntityType.BLAZE);
        check(!stale.update(true,false),"replacement");
        try {
            orphan.setSpawnedType(EntityType.BLAZE);
            throw new AssertionError("stale live");
        } catch (IllegalStateException expected) { }

        var live = view(block,false);
        blank(live,"replaced");
        var copy = (CreatureSpawner)live.copy();
        copy.setSpawnedType(EntityType.BLAZE);
        check(!copy.isPlaced() && copy.getSpawnedType()==EntityType.BLAZE,"detached");
        blank(live,"copy leaked");
        var source = copy.getSpawnedEntity();
        var selected = new SpawnerEntry(source,7,null);
        live.setPotentialSpawns(List.of(selected));
        var snapshot = view(block,true);
        check(snapshot.getSpawnedType()==EntityType.BLAZE &&
              snapshot.getPotentialSpawns().getFirst().getSpawnWeight()==7,"pool");
        live.setSpawnedType(null);
        blank(view(block,true),"clear");
        check(!snapshot.update(),"old pool write");
        live.setSpawnedEntity(source);
        check(view(block,true).getSpawnedType()==EntityType.BLAZE,"setSpawnedEntity");
        live.setSpawnedType(null);
        try {
            live.setSpawnedType(EntityType.UNKNOWN);
            throw new AssertionError("unknown");
        } catch (IllegalArgumentException expected) { }
        blank(view(block,true),"invalid changed");
        var write = view(block,true);
        write.getPersistentDataContainer().set(NOTE,PersistentDataType.STRING,block.getWorld().getName());
        write.setDelay(7);
        write.setMinSpawnDelay(400);
        write.setMaxSpawnDelay(500);
        write.setSpawnCount(1);
        write.setMaxNearbyEntities(2);
        write.setSpawnRange(3);
        check(write.update(),"save blank");
    }

    private void select(Block block, String operation) {
        String[] values=operation.split(":",2);
        mode=values[0];
        expected=EntityType.valueOf(values[1]);
        if (block.getType()!=Material.SPAWNER) block.setType(Material.SPAWNER,false);
        cage=block;
        order="-";
        candidate=null;
        var state=view(block,true);
        state.setSpawnedType(expected);
        var selected=state.getSpawnedEntity();
        check(selected.getEntityType()==expected && selected.getAsString().contains(expected.getKey().toString()),
              "template");
        state.setPotentialSpawns(List.of(new SpawnerEntry(selected,5,null)));
        state.setDelay(mode.equals("type") ? 10000 : 1);
        state.setMaxSpawnDelay(800);
        state.setMinSpawnDelay(600);
        state.setSpawnRange(3);
        state.setSpawnCount(mode.equals("sample") ? 8 : 1);
        check(state.update(),"select");
        var saved=view(block,true);
        var pool=saved.getPotentialSpawns();
        check(saved.getSpawnedType()==expected && pool.size()==1 && pool.getFirst().getSpawnWeight()==5 &&
              pool.getFirst().getSnapshot().getEntityType()==expected,"pool read");
    }

    private void arm(Block block,String operation) {
        expected=EntityType.BLAZE;
        mode=operation;
        cage=block;
        candidate=null;
        order="-";
        var state=view(block,true);
        state.setSpawnedType(EntityType.BLAZE);
        state.setDelay(operation.equals("hold") ? 10000 : 1);
        check(state.update(),"arm");
    }

    @EventHandler public void before(SpawnerSpawnEvent event) {
        var source=event.getSpawner();
        if (source==null || cage==null || !source.getLocation().equals(cage.getLocation())) return;
        candidate=event.getEntity();
        if (!order.equals("-") || candidate.isValid() || candidate.getType()!=expected ||
                source.getSpawnedType()!=expected || source.getSpawnCount()!=(mode.equals("sample") ? 8 : 1)) errors="candidate";
        order="S";
        if (mode.equals("cancel")) event.setCancelled(true);
        if (mode.equals("clear")) view(cage,false).setSpawnedType(null);
        if (mode.equals("replace")) {
            cage.setType(Material.AIR,false);
            cage.setType(Material.SPAWNER,false);
        }
    }

    @EventHandler public void spawn(CreatureSpawnEvent event) {
        if (candidate!=event.getEntity()) return;
        if (event.getSpawnReason()!=CreatureSpawnEvent.SpawnReason.SPAWNER || !order.equals("S")) errors="spawn";
        order+="C";
        if (mode.equals("deny") || mode.equals("sample")) event.setCancelled(true);
    }

    @Override public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        try {
            var world=((Player)sender).getWorld();
            var block=world.getBlockAt(Integer.parseInt(args[1]),Integer.parseInt(args[2]),Integer.parseInt(args[3]));
            String op=args[0];
            if (op.startsWith("type:") || op.startsWith("sample:") || op.startsWith("spawn:")) select(block,op);
            else switch (op) {
                case "setup" -> setup(block);
                case "hold","cancel","clear","replace","deny","allow" -> arm(block,op);
                case "empty" -> {
                    var value=view(block,false);
                    value.setSpawnedType(null);
                    value.setDelay(7);
                    blank(value,"reset");
                }
                case "blockonly" -> {
                    blank(view(block,true),"old block-only world");
                    view(block,false).setDelay(87);
                }
                case "protected" -> {
                    check(block.getType()==Material.SPAWNER && !(block.getState() instanceof CreatureSpawner),
                          "unsafe template exposed");
                    sender.sendMessage("CG protected=true errors="+errors+" end");
                    return true;
                }
                case "read" -> { }
                default -> throw new IllegalArgumentException(op);
            }
            var value=view(block,true);
            if (candidate!=null && candidate.isValid())
                check(candidate.getType()==expected && candidate.getWorld()==world &&
                      candidate.getEntitySpawnReason()==CreatureSpawnEvent.SpawnReason.SPAWNER,"spawned");
            int spawned=0;
            for (var mob : world.getEntitiesByClass(Blaze.class))
                if (mob.isValid() && mob.getEntitySpawnReason()==CreatureSpawnEvent.SpawnReason.SPAWNER) spawned++;
            sender.sendMessage("CG type="+value.getSpawnedType()+" order="+order+" delay="+value.getDelay()+
                    " marker="+value.getPersistentDataContainer().getOrDefault(NOTE,PersistentDataType.STRING,"-")+
                    " active="+value.isActivated()+" valid="+(candidate!=null && candidate.isValid())+
                    " alive="+spawned+" errors="+errors+" end");
        } catch (Throwable failure) {
            failure.printStackTrace();
            sender.sendMessage("CG errors="+failure.getClass().getSimpleName()+" end");
        }
        return true;
    }
}
