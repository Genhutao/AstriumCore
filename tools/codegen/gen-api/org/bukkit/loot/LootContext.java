package org.bukkit.loot;

public final class LootContext {
    public static final int DEFAULT_LOOT_MODIFIER = -1;
    private final org.bukkit.Location location = null;
    private final float luck = 0f;
    private final int lootingModifier = 0;
    private final org.bukkit.entity.Entity lootedEntity = null;
    private final org.bukkit.entity.HumanEntity killer = null;
    public LootContext() throws java.lang.Throwable { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.Location getLocation() { throw new UnsupportedOperationException("stub"); }
    public float getLuck() { throw new UnsupportedOperationException("stub"); }
    public int getLootingModifier() { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.entity.Entity getLootedEntity() { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.entity.HumanEntity getKiller() { throw new UnsupportedOperationException("stub"); }
    public static class Builder {
        private final org.bukkit.Location location = null;
        private float luck = 0f;
        private int lootingModifier = 0;
        private org.bukkit.entity.Entity lootedEntity = null;
        private org.bukkit.entity.HumanEntity killer = null;
        public Builder() throws java.lang.Throwable { throw new UnsupportedOperationException("stub"); }
        public org.bukkit.loot.LootContext.Builder luck(float p0) { throw new UnsupportedOperationException("stub"); }
        public org.bukkit.loot.LootContext.Builder lootingModifier(int p0) { throw new UnsupportedOperationException("stub"); }
        public org.bukkit.loot.LootContext.Builder lootedEntity(org.bukkit.entity.Entity p0) { throw new UnsupportedOperationException("stub"); }
        public org.bukkit.loot.LootContext.Builder killer(org.bukkit.entity.HumanEntity p0) { throw new UnsupportedOperationException("stub"); }
        public org.bukkit.loot.LootContext build() { throw new UnsupportedOperationException("stub"); }
    }
}
