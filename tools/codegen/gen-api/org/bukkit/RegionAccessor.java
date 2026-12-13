package org.bukkit;

public interface RegionAccessor extends org.bukkit.Keyed, io.papermc.paper.world.flag.FeatureFlagSetHolder {
    default org.bukkit.block.Biome getBiome(org.bukkit.Location p0) { throw new UnsupportedOperationException("stub"); }
    org.bukkit.block.Biome getBiome(int p0, int p1, int p2);
    org.bukkit.block.Biome getComputedBiome(int p0, int p1, int p2);
    default void setBiome(org.bukkit.Location p0, org.bukkit.block.Biome p1) { throw new UnsupportedOperationException("stub"); }
    void setBiome(int p0, int p1, int p2, org.bukkit.block.Biome p3);
    default org.bukkit.block.BlockState getBlockState(org.bukkit.Location p0) { throw new UnsupportedOperationException("stub"); }
    org.bukkit.block.BlockState getBlockState(int p0, int p1, int p2);
    io.papermc.paper.block.fluid.FluidData getFluidData(int p0, int p1, int p2);
    default io.papermc.paper.block.fluid.FluidData getFluidData(io.papermc.paper.math.Position p0) { throw new UnsupportedOperationException("stub"); }
    default io.papermc.paper.block.fluid.FluidData getFluidData(org.bukkit.Location p0) { throw new UnsupportedOperationException("stub"); }
    default org.bukkit.block.data.BlockData getBlockData(org.bukkit.Location p0) { throw new UnsupportedOperationException("stub"); }
    org.bukkit.block.data.BlockData getBlockData(int p0, int p1, int p2);
    default org.bukkit.Material getType(org.bukkit.Location p0) { throw new UnsupportedOperationException("stub"); }
    org.bukkit.Material getType(int p0, int p1, int p2);
    default void setBlockData(org.bukkit.Location p0, org.bukkit.block.data.BlockData p1) { throw new UnsupportedOperationException("stub"); }
    void setBlockData(int p0, int p1, int p2, org.bukkit.block.data.BlockData p3);
    default void setType(org.bukkit.Location p0, org.bukkit.Material p1) { throw new UnsupportedOperationException("stub"); }
    default void setType(int p0, int p1, int p2, org.bukkit.Material p3) { throw new UnsupportedOperationException("stub"); }
    boolean generateTree(org.bukkit.Location p0, java.util.Random p1, org.bukkit.TreeType p2);
    boolean generateTree(org.bukkit.Location p0, java.util.Random p1, org.bukkit.TreeType p2, java.util.function.Consumer<? super org.bukkit.block.BlockState> p3);
    boolean generateTree(org.bukkit.Location p0, java.util.Random p1, org.bukkit.TreeType p2, java.util.function.Predicate<? super org.bukkit.block.BlockState> p3);
    default org.bukkit.entity.Entity spawnEntity(org.bukkit.Location p0, org.bukkit.entity.EntityType p1) { throw new UnsupportedOperationException("stub"); }
    org.bukkit.entity.Entity spawnEntity(org.bukkit.Location p0, org.bukkit.entity.EntityType p1, boolean p2);
    java.util.List<org.bukkit.entity.Entity> getEntities();
    java.util.List<org.bukkit.entity.LivingEntity> getLivingEntities();
    <T extends org.bukkit.entity.Entity> java.util.Collection<T> getEntitiesByClass(java.lang.Class<T> p0);
    java.util.Collection<org.bukkit.entity.Entity> getEntitiesByClasses(java.lang.Class<?>[] p0);
    <T extends org.bukkit.entity.Entity> T createEntity(org.bukkit.Location p0, java.lang.Class<T> p1);
    default <T extends org.bukkit.entity.Entity> T spawn(org.bukkit.Location p0, java.lang.Class<T> p1) throws java.lang.IllegalArgumentException { throw new UnsupportedOperationException("stub"); }
    default <T extends org.bukkit.entity.Entity> T spawn(org.bukkit.Location p0, java.lang.Class<T> p1, java.util.function.Consumer<? super T> p2) throws java.lang.IllegalArgumentException { throw new UnsupportedOperationException("stub"); }
    default <T extends org.bukkit.entity.Entity> T spawn(org.bukkit.Location p0, java.lang.Class<T> p1, org.bukkit.event.entity.CreatureSpawnEvent.SpawnReason p2) throws java.lang.IllegalArgumentException { throw new UnsupportedOperationException("stub"); }
    default <T extends org.bukkit.entity.Entity> T spawn(org.bukkit.Location p0, java.lang.Class<T> p1, org.bukkit.event.entity.CreatureSpawnEvent.SpawnReason p2, java.util.function.Consumer<? super T> p3) throws java.lang.IllegalArgumentException { throw new UnsupportedOperationException("stub"); }
    default org.bukkit.entity.Entity spawnEntity(org.bukkit.Location p0, org.bukkit.entity.EntityType p1, org.bukkit.event.entity.CreatureSpawnEvent.SpawnReason p2) { throw new UnsupportedOperationException("stub"); }
    default org.bukkit.entity.Entity spawnEntity(org.bukkit.Location p0, org.bukkit.entity.EntityType p1, org.bukkit.event.entity.CreatureSpawnEvent.SpawnReason p2, java.util.function.Consumer<? super org.bukkit.entity.Entity> p3) { throw new UnsupportedOperationException("stub"); }
    <T extends org.bukkit.entity.Entity> T spawn(org.bukkit.Location p0, java.lang.Class<T> p1, java.util.function.Consumer<? super T> p2, org.bukkit.event.entity.CreatureSpawnEvent.SpawnReason p3) throws java.lang.IllegalArgumentException;
    <T extends org.bukkit.entity.Entity> T spawn(org.bukkit.Location p0, java.lang.Class<T> p1, boolean p2, java.util.function.Consumer<? super T> p3) throws java.lang.IllegalArgumentException;
    int getHighestBlockYAt(int p0, int p1);
    int getHighestBlockYAt(org.bukkit.Location p0);
    int getHighestBlockYAt(int p0, int p1, org.bukkit.HeightMap p2);
    int getHighestBlockYAt(org.bukkit.Location p0, org.bukkit.HeightMap p1);
    <T extends org.bukkit.entity.Entity> T addEntity(T p0);
    io.papermc.paper.world.MoonPhase getMoonPhase();
    org.bukkit.NamespacedKey getKey();
    boolean lineOfSightExists(org.bukkit.Location p0, org.bukkit.Location p1);
    boolean hasCollisionsIn(org.bukkit.util.BoundingBox p0);
}
