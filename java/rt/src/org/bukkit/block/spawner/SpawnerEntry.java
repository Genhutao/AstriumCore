package org.bukkit.block.spawner;

import java.util.EnumMap;
import java.util.Map;
import java.util.Objects;
import org.bukkit.entity.EntitySnapshot;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.loot.LootTable;

/** A mutable spawn proposal. Applying one still requires a supported spawner and template. */
public class SpawnerEntry {
    private EntitySnapshot snapshot;
    private int weight;
    private SpawnRule rule;
    private Equipment equipment;

    public SpawnerEntry(EntitySnapshot snapshot, int weight, SpawnRule rule) {
        this(snapshot, weight, rule, null);
    }

    public SpawnerEntry(EntitySnapshot snapshot, int weight, SpawnRule rule, Equipment equipment) {
        setSnapshot(snapshot);
        setSpawnWeight(weight);
        this.rule = rule;
        this.equipment = equipment;
    }

    public EntitySnapshot getSnapshot() { return snapshot; }
    public void setSnapshot(EntitySnapshot snapshot) { this.snapshot = Objects.requireNonNull(snapshot); }
    public int getSpawnWeight() { return weight; }
    public void setSpawnWeight(int weight) {
        if (weight <= 0) throw new IllegalArgumentException("Spawn weight must be positive");
        this.weight = weight;
    }
    public SpawnRule getSpawnRule() { return rule; }
    public void setSpawnRule(SpawnRule rule) { this.rule = rule; }
    public Equipment getEquipment() { return equipment; }
    public void setEquipment(Equipment equipment) { this.equipment = equipment; }

    public static class Equipment {
        private LootTable table;
        private final Map<EquipmentSlot, Float> chances = new EnumMap<>(EquipmentSlot.class);

        public Equipment(LootTable table, Map<EquipmentSlot, Float> chances) {
            this.table = Objects.requireNonNull(table);
            this.chances.putAll(chances);
        }

        public void setEquipmentLootTable(LootTable table) { this.table = Objects.requireNonNull(table); }
        public LootTable getEquipmentLootTable() { return table; }
        public Map<EquipmentSlot, Float> getDropChances() { return chances; }
    }
}
