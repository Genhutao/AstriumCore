package com.mcchajian.rt.inventory;

import com.mcchajian.rt.NativeBridge;
import java.util.Collection;
import java.util.List;
import java.util.concurrent.ThreadLocalRandom;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.block.CreatureSpawner;
import org.bukkit.block.spawner.SpawnRule;
import org.bukkit.block.spawner.SpawnerEntry;
import org.bukkit.entity.Entity;
import org.bukkit.entity.EntitySnapshot;
import org.bukkit.entity.EntityType;
import org.bukkit.inventory.ItemStack;
import static com.mcchajian.rt.inventory.Nbt.*;

/** An empty cage has no candidate. Never reinterpret or erase unsupported spawn data. */
@SuppressWarnings("deprecation")
final class CreatureSpawnerState extends NbtTileState implements CreatureSpawner {
    static final Codec CODEC = new Codec("mob_spawner", NativeBridge::worldSpawner,
            NativeBridge::worldWriteSpawner, CreatureSpawnerState::valid, CreatureSpawnerState::new);

    private enum NumberField {
        DELAY("Delay", 20, -1, 32767),
        MINIMUM("MinSpawnDelay", 200, 1, 32767),
        MAXIMUM("MaxSpawnDelay", 800, 1, 32767),
        COUNT("SpawnCount", 4, 1, 16),
        NEARBY("MaxNearbyEntities", 6, 1, 32),
        ACTIVATION("RequiredPlayerRange", 16, 1, 16),
        RANGE("SpawnRange", 4, 1, 8);

        final String key;
        final int fallback, min, max;

        NumberField(String key, int fallback, int min, int max) {
            this.key = key;
            this.fallback = fallback;
            this.min = min;
            this.max = max;
        }

        int get(CompoundTag root) {
            var value = root.get(key);
            if (value == null) return fallback;
            if (value instanceof ShortTag small) return small.value();
            if (value instanceof IntTag large) return large.value();
            throw new IllegalArgumentException("Invalid spawner number " + key);
        }

        void check(int value) {
            if (value < min || value > max)
                throw new IllegalArgumentException(key + " must be between " + min + " and " + max);
        }
    }

    private static boolean supported(EntityType type) {
        return switch (type) {
            case BLAZE, SILVERFISH, ZOMBIFIED_PIGLIN, BOGGED, CAVE_SPIDER, CREEPER,
                    ENDERMAN, HUSK, PARCHED, SKELETON, SPIDER, STRAY, WITCH,
                    WITHER_SKELETON, ZOMBIE, ZOMBIE_VILLAGER, CHICKEN, COW, PIG, SHEEP -> true;
            default -> false;
        };
    }

    // Nonstandard tags must never be silently dropped or interpreted as
    // a plain entity. Null is an explicit empty template, UNKNOWN is invalid.
    private static EntityType type(Tag data) {
        if (empty(data)) return null;
        if (!(data instanceof CompoundTag template) || template.entries().size() != 1 ||
                !(template.get("entity") instanceof CompoundTag entity) || entity.entries().size() != 1 ||
                !(entity.get("id") instanceof StringTag id)) return EntityType.UNKNOWN;
        String name = id.value();
        if (name.startsWith("minecraft:")) name = name.substring(10);
        var type = EntityType.fromName(name);
        return type != null && supported(type) && name.equals(type.getName()) ? type : EntityType.UNKNOWN;
    }

    private static boolean empty(Tag data) {
        return data == null || data instanceof CompoundTag template &&
                (template.isEmpty() || template.entries().size() == 1 &&
                        template.get("entity") instanceof CompoundTag entity && entity.isEmpty());
    }

    private static boolean valid(CompoundTag root) {
        var kind = type(root.get("SpawnData"));
        if (kind == EntityType.UNKNOWN) return false;
        if (root.get("SpawnPotentials") != null) {
            if (!(root.get("SpawnPotentials") instanceof ListTag list) || list.values().size() > 1) return false;
            if (!list.values().isEmpty() && (kind == null || !(list.values().getFirst() instanceof CompoundTag entry) ||
                    entry.entries().size() != 2 || type(entry.get("data")) != kind ||
                    !(entry.get("weight") instanceof IntTag weight) ||
                    weight.value() <= 0)) return false;
        }
        for (var field : NumberField.values()) field.check(field.get(root));
        return NumberField.MINIMUM.get(root) <= NumberField.MAXIMUM.get(root);
    }

    CreatureSpawnerState(World world, int x, int y, int z, int state, boolean snapshot, byte[] raw, CompoundTag doc) {
        super(CODEC, world, x, y, z, state, snapshot, raw, doc);
    }

    private void set(NumberField field, int value) {
        field.check(value);
        var root = current();
        if ((field == NumberField.MINIMUM && value > NumberField.MAXIMUM.get(root)) ||
                (field == NumberField.MAXIMUM && value < NumberField.MINIMUM.get(root)))
            throw new IllegalArgumentException("MinSpawnDelay must not exceed MaxSpawnDelay");
        change(field.key, root.get(field.key) instanceof IntTag ? new IntTag(value) : new ShortTag((short) value));
    }

    @Override public int getDelay() { return NumberField.DELAY.get(current()); }
    @Override public void setDelay(int ticks) { set(NumberField.DELAY, ticks); }
    @Override public int getMinSpawnDelay() { return NumberField.MINIMUM.get(current()); }
    @Override public void setMinSpawnDelay(int ticks) { set(NumberField.MINIMUM, ticks); }
    @Override public int getMaxSpawnDelay() { return NumberField.MAXIMUM.get(current()); }
    @Override public void setMaxSpawnDelay(int ticks) { set(NumberField.MAXIMUM, ticks); }
    @Override public int getSpawnCount() { return NumberField.COUNT.get(current()); }
    @Override public void setSpawnCount(int count) { set(NumberField.COUNT, count); }
    @Override public int getMaxNearbyEntities() { return NumberField.NEARBY.get(current()); }
    @Override public void setMaxNearbyEntities(int count) { set(NumberField.NEARBY, count); }
    @Override public int getRequiredPlayerRange() { return NumberField.ACTIVATION.get(current()); }
    @Override public void setRequiredPlayerRange(int range) { set(NumberField.ACTIVATION, range); }
    @Override public int getSpawnRange() { return NumberField.RANGE.get(current()); }
    @Override public void setSpawnRange(int range) { set(NumberField.RANGE, range); }

    @Override public boolean isActivated() {
        if (!isPlaced()) throw new IllegalStateException("Unplaced spawner");
        int range = getRequiredPlayerRange();
        var center = new Location(getWorld(), getX() + .5, getY() + .5, getZ() + .5);
        for (var player : getWorld().getPlayers()) {
            if (player.isOnline() && !player.isDead() && player.getGameMode() != GameMode.SPECTATOR &&
                    player.getLocation().distanceSquared(center) < range * range) return true;
        }
        return false;
    }

    @Override public void resetTimer() {
        if (!isPlaced()) throw new IllegalStateException("Unplaced spawner");
        int min = getMinSpawnDelay(), max = getMaxSpawnDelay();
        setDelay(min == max ? min : ThreadLocalRandom.current().nextInt(min, max));
    }

    private record Plain(EntityType type, String snbt) implements EntitySnapshot {
        @Override public EntityType getEntityType() { return type; }
        @Override public String getAsString() { return snbt; }
        @Override public Entity createEntity(World world) { throw new UnsupportedOperationException("Detached entity"); }
        @Override public Entity createEntity(Location location) { throw new UnsupportedOperationException("Detached entity"); }
    }

    @Override public EntityType getSpawnedType() {
        return type(current().get("SpawnData"));
    }

    @Override public String getCreatureTypeName() {
        var type = getSpawnedType();
        return type == null ? null : type.getName();
    }

    @Override public EntitySnapshot getSpawnedEntity() {
        var data = current().get("SpawnData");
        return empty(data) ? null : new Plain(type(data), ItemComponentCodec.toSnbt(((CompoundTag) data).get("entity")));
    }

    private static void template(boolean supported) {
        if (!supported) throw new UnsupportedOperationException("Unsupported spawner type or custom template");
    }

    private static CompoundTag spawnData(EntityType type) {
        if (type == EntityType.UNKNOWN) throw new IllegalArgumentException("Unknown spawner entity");
        template(type == null || supported(type));
        var entity = new CompoundTag();
        if (type != null) entity.putString("id", type.getKey().toString());
        return new CompoundTag().put("entity", entity);
    }

    @Override public void setSpawnedType(EntityType type) {
        var data = spawnData(type);
        current();
        change("SpawnData", data, "SpawnPotentials");
    }

    @Override public void setCreatureTypeByName(String name) {
        setSpawnedType(EntityType.fromName(name != null && name.startsWith("minecraft:") ? name.substring(10) : name));
    }

    @Override public void setSpawnedEntity(EntitySnapshot snapshot) {
        template(snapshot instanceof Plain);
        setSpawnedType(snapshot.getEntityType());
    }

    private static void validateEntry(SpawnerEntry entry) {
        template(entry != null && entry.getEquipment() == null && entry.getSpawnRule() == null &&
                entry.getSnapshot() instanceof Plain);
    }

    @Override public void setSpawnedEntity(SpawnerEntry entry) {
        validateEntry(entry);
        setSpawnedEntity(entry.getSnapshot());
    }
    @Override public void setSpawnedItem(ItemStack item) {
        throw new UnsupportedOperationException("This spawner cannot generate items");
    }

    @Override public List<SpawnerEntry> getPotentialSpawns() {
        if (!(current().get("SpawnPotentials") instanceof ListTag list) || list.values().isEmpty()) return List.of();
        var entry = (CompoundTag) list.values().getFirst();
        int weight = ((IntTag) entry.get("weight")).value();
        return List.of(new SpawnerEntry(getSpawnedEntity(), weight, null));
    }

    @Override public void addPotentialSpawn(EntitySnapshot snapshot, int weight, SpawnRule rule) {
        addPotentialSpawn(new SpawnerEntry(snapshot, weight, rule));
    }

    @Override public void addPotentialSpawn(SpawnerEntry entry) {
        template(getPotentialSpawns().isEmpty());
        setPotentialSpawns(List.of(entry));
    }

    @Override public void setPotentialSpawns(Collection<SpawnerEntry> entries) {
        template(entries.size() <= 1);
        current();
        if (entries.isEmpty()) {
            change("SpawnPotentials", null);
            return;
        }
        var entry = entries.iterator().next();
        validateEntry(entry);
        var spawn = spawnData(entry.getSnapshot().getEntityType());
        var data = new CompoundTag().putInt("weight", entry.getSpawnWeight()).put("data", spawn);
        changePair("SpawnData", spawn, "SpawnPotentials", new ListTag(TAG_COMPOUND, List.of(data)));
    }
}
