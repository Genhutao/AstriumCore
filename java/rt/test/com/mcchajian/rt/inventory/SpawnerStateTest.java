package com.mcchajian.rt.inventory;

import java.util.Arrays;
import org.bukkit.NamespacedKey;
import org.bukkit.block.CreatureSpawner;
import org.bukkit.entity.EntityType;
import org.bukkit.event.entity.EntitySpawnEvent;
import org.bukkit.event.entity.SpawnerSpawnEvent;
import org.bukkit.persistence.PersistentDataType;
import static com.mcchajian.rt.inventory.Nbt.*;

public final class SpawnerStateTest {
    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    private static CompoundTag sample() {
        return new CompoundTag().putString("id", "minecraft:mob_spawner").putInt("x", -48)
                .putInt("y", 67).putInt("z", -13).put("Delay", new ShortTag((short) 20))
                .put("SpawnData", new CompoundTag().put("entity",
                        new CompoundTag().putString("id", "minecraft:blaze")))
                .put("extra", new LongTag(1234567890123L));
    }

    private static CompoundTag decode(CompoundTag doc) {
        return CreatureSpawnerState.CODEC.document(toNamedBytes(doc, ""), -48, 67, -13);
    }

    private static void invalid(Runnable code) {
        try {
            code.run();
            throw new AssertionError("Invalid update was accepted");
        } catch (IllegalArgumentException | UnsupportedOperationException expected) { }
    }

    public static void main(String[] args) {
        var raw = toNamedBytes(sample(), "");
        var root = decode(sample());
        check(root != null && Arrays.equals(raw, toNamedBytes(root, "")), "unknown tag");
        check(decode(sample().putInt("x", 48)) == null && decode(sample().putInt("Delay", -2)) == null &&
                decode(sample().putInt("SpawnRange", 9)) == null && decode(sample().putInt("SpawnCount", 17)) == null &&
                decode(sample().putInt("MinSpawnDelay", 801)) == null &&
                decode(sample().putString("Delay", "20")) == null &&
                decode(sample().put("SpawnData", new CompoundTag().put("entity",
                        new CompoundTag().putString("id", "minecraft:blaze").putInt("x", 3)))) == null, "bad inputs");
        var state = new CreatureSpawnerState(null, -48, 67, -13, 0, true, null, root);
        check(state.getDelay() == 20 && state.getMaxSpawnDelay() == 800 && state.getMinSpawnDelay() == 200 &&
                state.getSpawnedType() == EntityType.BLAZE && state.getSpawnedEntity().getEntityType() == EntityType.BLAZE &&
                state.getSpawnedEntity().getAsString().contains("minecraft:blaze"), "spawn defaults");
        state.setDelay(-1);
        state.setMinSpawnDelay(7);
        state.setMaxSpawnDelay(8);
        state.addPotentialSpawn(state.getSpawnedEntity(), 3, null);
        invalid(() -> state.addPotentialSpawn(state.getSpawnedEntity(), 3, null));
        invalid(() -> state.setSpawnedType(EntityType.PIG));
        invalid(() -> state.setMinSpawnDelay(9));
        invalid(() -> state.setSpawnCount(0));
        check(decode(state.current()) != null && state.current().get("extra") instanceof LongTag kept &&
                kept.value() == 1234567890123L && state.getPotentialSpawns().getFirst().getSpawnWeight() == 3,
                "opaque data and potential");
        var key = new NamespacedKey("spawner", "test");
        state.getPersistentDataContainer().set(key, PersistentDataType.INTEGER, 55);
        var copied = (CreatureSpawner) state.copy();
        copied.setDelay(32);
        copied.getPersistentDataContainer().remove(key);
        check(!copied.isPlaced() && copied.getDelay() == 32 && state.getDelay() == -1 &&
                state.getPersistentDataContainer().get(key, PersistentDataType.INTEGER) == 55, "isolated copy");
        var event = new SpawnerSpawnEvent(null, state);
        event.setCancelled(true);
        check(event.getSpawner() == state && event.isCancelled() &&
                SpawnerSpawnEvent.getHandlerList() == EntitySpawnEvent.getHandlerList(), "event routing");
        System.out.println("PASS bounded spawner NBT, real numbers, template guards, copies and spawn event");
    }
}
