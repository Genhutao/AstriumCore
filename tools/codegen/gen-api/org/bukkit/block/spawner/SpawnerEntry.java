package org.bukkit.block.spawner;

public class SpawnerEntry {
    private org.bukkit.entity.EntitySnapshot snapshot = null;
    private int spawnWeight = 0;
    private org.bukkit.block.spawner.SpawnRule spawnRule = null;
    private org.bukkit.block.spawner.SpawnerEntry.Equipment equipment = null;
    public SpawnerEntry() throws java.lang.Throwable { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.entity.EntitySnapshot getSnapshot() { throw new UnsupportedOperationException("stub"); }
    public void setSnapshot(org.bukkit.entity.EntitySnapshot p0) { throw new UnsupportedOperationException("stub"); }
    public int getSpawnWeight() { throw new UnsupportedOperationException("stub"); }
    public void setSpawnWeight(int p0) { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.block.spawner.SpawnRule getSpawnRule() { throw new UnsupportedOperationException("stub"); }
    public void setSpawnRule(org.bukkit.block.spawner.SpawnRule p0) { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.block.spawner.SpawnerEntry.Equipment getEquipment() { throw new UnsupportedOperationException("stub"); }
    public void setEquipment(org.bukkit.block.spawner.SpawnerEntry.Equipment p0) { throw new UnsupportedOperationException("stub"); }
    public static class Equipment {
        private org.bukkit.loot.LootTable equipmentLootTable = null;
        private final java.util.Map<org.bukkit.inventory.EquipmentSlot, java.lang.Float> dropChances = null;
        public Equipment() throws java.lang.Throwable { throw new UnsupportedOperationException("stub"); }
        public void setEquipmentLootTable(org.bukkit.loot.LootTable p0) { throw new UnsupportedOperationException("stub"); }
        public org.bukkit.loot.LootTable getEquipmentLootTable() { throw new UnsupportedOperationException("stub"); }
        public java.util.Map<org.bukkit.inventory.EquipmentSlot, java.lang.Float> getDropChances() { throw new UnsupportedOperationException("stub"); }
    }
}
