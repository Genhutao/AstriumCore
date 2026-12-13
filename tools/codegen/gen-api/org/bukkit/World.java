package org.bukkit;

public interface World extends org.bukkit.RegionAccessor, org.bukkit.generator.WorldInfo, org.bukkit.plugin.messaging.PluginMessageRecipient, org.bukkit.metadata.Metadatable, org.bukkit.persistence.PersistentDataHolder, org.bukkit.Keyed, net.kyori.adventure.audience.ForwardingAudience {
    boolean isVoidDamageEnabled();
    void setVoidDamageEnabled(boolean p0);
    float getVoidDamageAmount();
    void setVoidDamageAmount(float p0);
    double getVoidDamageMinBuildHeightOffset();
    void setVoidDamageMinBuildHeightOffset(double p0);
    int getEntityCount();
    int getTileEntityCount();
    int getTickableTileEntityCount();
    int getChunkCount();
    int getPlayerCount();
    boolean hasStructureAt(io.papermc.paper.math.Position p0, org.bukkit.generator.structure.Structure p1);
    default boolean isPositionLoaded(io.papermc.paper.math.Position p0) { throw new UnsupportedOperationException("stub"); }
    org.bukkit.block.Block getBlockAt(int p0, int p1, int p2);
    default org.bukkit.block.Block getBlockAt(org.bukkit.Location p0) { throw new UnsupportedOperationException("stub"); }
    default org.bukkit.block.Block getBlockAtKey(long p0) { throw new UnsupportedOperationException("stub"); }
    default org.bukkit.Location getLocationAtKey(long p0) { throw new UnsupportedOperationException("stub"); }
    default org.bukkit.block.Block getHighestBlockAt(int p0, int p1) { throw new UnsupportedOperationException("stub"); }
    default org.bukkit.block.Block getHighestBlockAt(org.bukkit.Location p0) { throw new UnsupportedOperationException("stub"); }
    default org.bukkit.block.Block getHighestBlockAt(int p0, int p1, org.bukkit.HeightMap p2) { throw new UnsupportedOperationException("stub"); }
    default org.bukkit.block.Block getHighestBlockAt(org.bukkit.Location p0, org.bukkit.HeightMap p1) { throw new UnsupportedOperationException("stub"); }
    org.bukkit.Chunk getChunkAt(int p0, int p1);
    org.bukkit.Chunk getChunkAt(int p0, int p1, boolean p2);
    default org.bukkit.Chunk getChunkAt(org.bukkit.Location p0) { throw new UnsupportedOperationException("stub"); }
    org.bukkit.Chunk getChunkAt(org.bukkit.block.Block p0);
    default org.bukkit.Chunk getChunkAt(long p0) { throw new UnsupportedOperationException("stub"); }
    default org.bukkit.Chunk getChunkAt(long p0, boolean p1) { throw new UnsupportedOperationException("stub"); }
    default boolean isChunkGenerated(long p0) { throw new UnsupportedOperationException("stub"); }
    boolean isChunkLoaded(org.bukkit.Chunk p0);
    org.bukkit.Chunk[] getLoadedChunks();
    void loadChunk(org.bukkit.Chunk p0);
    boolean isChunkLoaded(int p0, int p1);
    boolean isChunkGenerated(int p0, int p1);
    boolean isChunkInUse(int p0, int p1);
    default void loadChunk(int p0, int p1) { throw new UnsupportedOperationException("stub"); }
    boolean loadChunk(int p0, int p1, boolean p2);
    default boolean unloadChunk(org.bukkit.Chunk p0) { throw new UnsupportedOperationException("stub"); }
    default boolean unloadChunk(int p0, int p1) { throw new UnsupportedOperationException("stub"); }
    boolean unloadChunk(int p0, int p1, boolean p2);
    boolean unloadChunkRequest(int p0, int p1);
    default boolean regenerateChunk(int p0, int p1) { throw new UnsupportedOperationException("stub"); }
    boolean refreshChunk(int p0, int p1);
    java.util.Collection<org.bukkit.entity.Player> getPlayersSeeingChunk(org.bukkit.Chunk p0);
    java.util.Collection<org.bukkit.entity.Player> getPlayersSeeingChunk(int p0, int p1);
    boolean isChunkForceLoaded(int p0, int p1);
    void setChunkForceLoaded(int p0, int p1, boolean p2);
    java.util.Collection<org.bukkit.Chunk> getForceLoadedChunks();
    boolean addPluginChunkTicket(int p0, int p1, org.bukkit.plugin.Plugin p2);
    boolean removePluginChunkTicket(int p0, int p1, org.bukkit.plugin.Plugin p2);
    void removePluginChunkTickets(org.bukkit.plugin.Plugin p0);
    java.util.Collection<org.bukkit.plugin.Plugin> getPluginChunkTickets(int p0, int p1);
    java.util.Map<org.bukkit.plugin.Plugin, java.util.Collection<org.bukkit.Chunk>> getPluginChunkTickets();
    java.util.Collection<org.bukkit.Chunk> getIntersectingChunks(org.bukkit.util.BoundingBox p0);
    default org.bukkit.entity.Item dropItem(org.bukkit.Location p0, org.bukkit.inventory.ItemStack p1) { throw new UnsupportedOperationException("stub"); }
    org.bukkit.entity.Item dropItem(org.bukkit.Location p0, org.bukkit.inventory.ItemStack p1, java.util.function.Consumer<? super org.bukkit.entity.Item> p2);
    default org.bukkit.entity.Item dropItemNaturally(org.bukkit.Location p0, org.bukkit.inventory.ItemStack p1) { throw new UnsupportedOperationException("stub"); }
    org.bukkit.entity.Item dropItemNaturally(org.bukkit.Location p0, org.bukkit.inventory.ItemStack p1, java.util.function.Consumer<? super org.bukkit.entity.Item> p2);
    default org.bukkit.entity.Arrow spawnArrow(org.bukkit.Location p0, org.bukkit.util.Vector p1, float p2, float p3) { throw new UnsupportedOperationException("stub"); }
    <T extends org.bukkit.entity.AbstractArrow> T spawnArrow(org.bukkit.Location p0, org.bukkit.util.Vector p1, float p2, float p3, java.lang.Class<T> p4);
    boolean generateTree(org.bukkit.Location p0, org.bukkit.TreeType p1);
    boolean generateTree(org.bukkit.Location p0, org.bukkit.TreeType p1, org.bukkit.BlockChangeDelegate p2);
    org.bukkit.entity.LightningStrike strikeLightning(org.bukkit.Location p0);
    org.bukkit.entity.LightningStrike strikeLightningEffect(org.bukkit.Location p0);
    org.bukkit.Location findLightningRod(org.bukkit.Location p0);
    org.bukkit.Location findLightningTarget(org.bukkit.Location p0);
    java.util.List<org.bukkit.entity.Entity> getEntities();
    java.util.List<org.bukkit.entity.LivingEntity> getLivingEntities();
    <T extends org.bukkit.entity.Entity> java.util.Collection<T> getEntitiesByClass(java.lang.Class<T>[] p0);
    <T extends org.bukkit.entity.Entity> java.util.Collection<T> getEntitiesByClass(java.lang.Class<T> p0);
    java.util.Collection<org.bukkit.entity.Entity> getEntitiesByClasses(java.lang.Class<?>[] p0);
    default java.util.Collection<org.bukkit.entity.LivingEntity> getNearbyLivingEntities(org.bukkit.Location p0, double p1) { throw new UnsupportedOperationException("stub"); }
    default java.util.Collection<org.bukkit.entity.LivingEntity> getNearbyLivingEntities(org.bukkit.Location p0, double p1, double p2) { throw new UnsupportedOperationException("stub"); }
    default java.util.Collection<org.bukkit.entity.LivingEntity> getNearbyLivingEntities(org.bukkit.Location p0, double p1, double p2, double p3) { throw new UnsupportedOperationException("stub"); }
    default java.util.Collection<org.bukkit.entity.LivingEntity> getNearbyLivingEntities(org.bukkit.Location p0, double p1, java.util.function.Predicate<? super org.bukkit.entity.LivingEntity> p2) { throw new UnsupportedOperationException("stub"); }
    default java.util.Collection<org.bukkit.entity.LivingEntity> getNearbyLivingEntities(org.bukkit.Location p0, double p1, double p2, java.util.function.Predicate<? super org.bukkit.entity.LivingEntity> p3) { throw new UnsupportedOperationException("stub"); }
    default java.util.Collection<org.bukkit.entity.LivingEntity> getNearbyLivingEntities(org.bukkit.Location p0, double p1, double p2, double p3, java.util.function.Predicate<? super org.bukkit.entity.LivingEntity> p4) { throw new UnsupportedOperationException("stub"); }
    default java.util.Collection<org.bukkit.entity.Player> getNearbyPlayers(org.bukkit.Location p0, double p1) { throw new UnsupportedOperationException("stub"); }
    default java.util.Collection<org.bukkit.entity.Player> getNearbyPlayers(org.bukkit.Location p0, double p1, double p2) { throw new UnsupportedOperationException("stub"); }
    default java.util.Collection<org.bukkit.entity.Player> getNearbyPlayers(org.bukkit.Location p0, double p1, double p2, double p3) { throw new UnsupportedOperationException("stub"); }
    default java.util.Collection<org.bukkit.entity.Player> getNearbyPlayers(org.bukkit.Location p0, double p1, java.util.function.Predicate<? super org.bukkit.entity.Player> p2) { throw new UnsupportedOperationException("stub"); }
    default java.util.Collection<org.bukkit.entity.Player> getNearbyPlayers(org.bukkit.Location p0, double p1, double p2, java.util.function.Predicate<? super org.bukkit.entity.Player> p3) { throw new UnsupportedOperationException("stub"); }
    default java.util.Collection<org.bukkit.entity.Player> getNearbyPlayers(org.bukkit.Location p0, double p1, double p2, double p3, java.util.function.Predicate<? super org.bukkit.entity.Player> p4) { throw new UnsupportedOperationException("stub"); }
    default <T extends org.bukkit.entity.Entity> java.util.Collection<T> getNearbyEntitiesByType(java.lang.Class<? extends T> p0, org.bukkit.Location p1, double p2) { throw new UnsupportedOperationException("stub"); }
    default <T extends org.bukkit.entity.Entity> java.util.Collection<T> getNearbyEntitiesByType(java.lang.Class<? extends T> p0, org.bukkit.Location p1, double p2, double p3) { throw new UnsupportedOperationException("stub"); }
    default <T extends org.bukkit.entity.Entity> java.util.Collection<T> getNearbyEntitiesByType(java.lang.Class<? extends T> p0, org.bukkit.Location p1, double p2, double p3, double p4) { throw new UnsupportedOperationException("stub"); }
    default <T extends org.bukkit.entity.Entity> java.util.Collection<T> getNearbyEntitiesByType(java.lang.Class<? extends T> p0, org.bukkit.Location p1, double p2, java.util.function.Predicate<? super T> p3) { throw new UnsupportedOperationException("stub"); }
    default <T extends org.bukkit.entity.Entity> java.util.Collection<T> getNearbyEntitiesByType(java.lang.Class<? extends T> p0, org.bukkit.Location p1, double p2, double p3, java.util.function.Predicate<? super T> p4) { throw new UnsupportedOperationException("stub"); }
    default <T extends org.bukkit.entity.Entity> java.util.Collection<T> getNearbyEntitiesByType(java.lang.Class<? extends T> p0, org.bukkit.Location p1, double p2, double p3, double p4, java.util.function.Predicate<? super T> p5) { throw new UnsupportedOperationException("stub"); }
    default void getChunkAtAsync(int p0, int p1, org.bukkit.World.ChunkLoadCallback p2) { throw new UnsupportedOperationException("stub"); }
    default void getChunkAtAsync(org.bukkit.Location p0, org.bukkit.World.ChunkLoadCallback p1) { throw new UnsupportedOperationException("stub"); }
    default void getChunkAtAsync(org.bukkit.block.Block p0, org.bukkit.World.ChunkLoadCallback p1) { throw new UnsupportedOperationException("stub"); }
    default void getChunkAtAsync(int p0, int p1, java.util.function.Consumer<? super org.bukkit.Chunk> p2) { throw new UnsupportedOperationException("stub"); }
    default void getChunkAtAsync(int p0, int p1, boolean p2, java.util.function.Consumer<? super org.bukkit.Chunk> p3) { throw new UnsupportedOperationException("stub"); }
    void getChunkAtAsync(int p0, int p1, boolean p2, boolean p3, java.util.function.Consumer<? super org.bukkit.Chunk> p4);
    void getChunksAtAsync(int p0, int p1, int p2, int p3, boolean p4, java.lang.Runnable p5);
    default void getChunkAtAsync(org.bukkit.Location p0, java.util.function.Consumer<? super org.bukkit.Chunk> p1) { throw new UnsupportedOperationException("stub"); }
    default void getChunkAtAsync(org.bukkit.Location p0, boolean p1, java.util.function.Consumer<? super org.bukkit.Chunk> p2) { throw new UnsupportedOperationException("stub"); }
    default void getChunkAtAsync(org.bukkit.block.Block p0, java.util.function.Consumer<? super org.bukkit.Chunk> p1) { throw new UnsupportedOperationException("stub"); }
    default void getChunkAtAsync(org.bukkit.block.Block p0, boolean p1, java.util.function.Consumer<? super org.bukkit.Chunk> p2) { throw new UnsupportedOperationException("stub"); }
    default java.util.concurrent.CompletableFuture<org.bukkit.Chunk> getChunkAtAsync(org.bukkit.Location p0) { throw new UnsupportedOperationException("stub"); }
    default java.util.concurrent.CompletableFuture<org.bukkit.Chunk> getChunkAtAsync(org.bukkit.Location p0, boolean p1) { throw new UnsupportedOperationException("stub"); }
    default java.util.concurrent.CompletableFuture<org.bukkit.Chunk> getChunkAtAsync(org.bukkit.block.Block p0) { throw new UnsupportedOperationException("stub"); }
    default java.util.concurrent.CompletableFuture<org.bukkit.Chunk> getChunkAtAsync(org.bukkit.block.Block p0, boolean p1) { throw new UnsupportedOperationException("stub"); }
    default java.util.concurrent.CompletableFuture<org.bukkit.Chunk> getChunkAtAsync(int p0, int p1) { throw new UnsupportedOperationException("stub"); }
    default java.util.concurrent.CompletableFuture<org.bukkit.Chunk> getChunkAtAsync(int p0, int p1, boolean p2) { throw new UnsupportedOperationException("stub"); }
    default java.util.concurrent.CompletableFuture<org.bukkit.Chunk> getChunkAtAsyncUrgently(org.bukkit.Location p0) { throw new UnsupportedOperationException("stub"); }
    default java.util.concurrent.CompletableFuture<org.bukkit.Chunk> getChunkAtAsyncUrgently(org.bukkit.Location p0, boolean p1) { throw new UnsupportedOperationException("stub"); }
    default java.util.concurrent.CompletableFuture<org.bukkit.Chunk> getChunkAtAsyncUrgently(org.bukkit.block.Block p0) { throw new UnsupportedOperationException("stub"); }
    default java.util.concurrent.CompletableFuture<org.bukkit.Chunk> getChunkAtAsyncUrgently(org.bukkit.block.Block p0, boolean p1) { throw new UnsupportedOperationException("stub"); }
    default java.util.concurrent.CompletableFuture<org.bukkit.Chunk> getChunkAtAsyncUrgently(int p0, int p1) { throw new UnsupportedOperationException("stub"); }
    default java.util.concurrent.CompletableFuture<org.bukkit.Chunk> getChunkAtAsync(int p0, int p1, boolean p2, boolean p3) { throw new UnsupportedOperationException("stub"); }
    java.util.List<org.bukkit.entity.Player> getPlayers();
    default java.lang.Iterable<? extends net.kyori.adventure.audience.Audience> audiences() { throw new UnsupportedOperationException("stub"); }
    default java.util.Collection<org.bukkit.entity.Entity> getNearbyEntities(org.bukkit.Location p0, double p1, double p2, double p3) { throw new UnsupportedOperationException("stub"); }
    org.bukkit.entity.Entity getEntity(java.util.UUID p0);
    java.util.Collection<org.bukkit.entity.Entity> getNearbyEntities(org.bukkit.Location p0, double p1, double p2, double p3, java.util.function.Predicate<? super org.bukkit.entity.Entity> p4);
    default java.util.Collection<org.bukkit.entity.Entity> getNearbyEntities(org.bukkit.util.BoundingBox p0) { throw new UnsupportedOperationException("stub"); }
    java.util.Collection<org.bukkit.entity.Entity> getNearbyEntities(org.bukkit.util.BoundingBox p0, java.util.function.Predicate<? super org.bukkit.entity.Entity> p1);
    default org.bukkit.util.RayTraceResult rayTraceEntities(org.bukkit.Location p0, org.bukkit.util.Vector p1, double p2) { throw new UnsupportedOperationException("stub"); }
    default org.bukkit.util.RayTraceResult rayTraceEntities(org.bukkit.Location p0, org.bukkit.util.Vector p1, double p2, double p3) { throw new UnsupportedOperationException("stub"); }
    default org.bukkit.util.RayTraceResult rayTraceEntities(org.bukkit.Location p0, org.bukkit.util.Vector p1, double p2, java.util.function.Predicate<? super org.bukkit.entity.Entity> p3) { throw new UnsupportedOperationException("stub"); }
    default org.bukkit.util.RayTraceResult rayTraceEntities(org.bukkit.Location p0, org.bukkit.util.Vector p1, double p2, double p3, java.util.function.Predicate<? super org.bukkit.entity.Entity> p4) { throw new UnsupportedOperationException("stub"); }
    org.bukkit.util.RayTraceResult rayTraceEntities(io.papermc.paper.math.Position p0, org.bukkit.util.Vector p1, double p2, double p3, java.util.function.Predicate<? super org.bukkit.entity.Entity> p4);
    default org.bukkit.util.RayTraceResult rayTraceBlocks(org.bukkit.Location p0, org.bukkit.util.Vector p1, double p2) { throw new UnsupportedOperationException("stub"); }
    default org.bukkit.util.RayTraceResult rayTraceBlocks(org.bukkit.Location p0, org.bukkit.util.Vector p1, double p2, org.bukkit.FluidCollisionMode p3) { throw new UnsupportedOperationException("stub"); }
    default org.bukkit.util.RayTraceResult rayTraceBlocks(org.bukkit.Location p0, org.bukkit.util.Vector p1, double p2, org.bukkit.FluidCollisionMode p3, boolean p4) { throw new UnsupportedOperationException("stub"); }
    org.bukkit.util.RayTraceResult rayTraceBlocks(io.papermc.paper.math.Position p0, org.bukkit.util.Vector p1, double p2, org.bukkit.FluidCollisionMode p3, boolean p4, java.util.function.Predicate<? super org.bukkit.block.Block> p5);
    default org.bukkit.util.RayTraceResult rayTrace(org.bukkit.Location p0, org.bukkit.util.Vector p1, double p2, org.bukkit.FluidCollisionMode p3, boolean p4, double p5, java.util.function.Predicate<? super org.bukkit.entity.Entity> p6) { throw new UnsupportedOperationException("stub"); }
    org.bukkit.util.RayTraceResult rayTrace(io.papermc.paper.math.Position p0, org.bukkit.util.Vector p1, double p2, org.bukkit.FluidCollisionMode p3, boolean p4, double p5, java.util.function.Predicate<? super org.bukkit.entity.Entity> p6, java.util.function.Predicate<? super org.bukkit.block.Block> p7);
    org.bukkit.util.RayTraceResult rayTrace(java.util.function.Consumer<io.papermc.paper.raytracing.PositionedRayTraceConfigurationBuilder> p0);
    org.bukkit.Location getSpawnLocation();
    boolean setSpawnLocation(org.bukkit.Location p0);
    boolean setSpawnLocation(int p0, int p1, int p2, float p3);
    default boolean setSpawnLocation(int p0, int p1, int p2) { throw new UnsupportedOperationException("stub"); }
    long getTime();
    void setTime(long p0);
    long getFullTime();
    void setFullTime(long p0);
    boolean isDayTime();
    long getGameTime();
    boolean hasStorm();
    void setStorm(boolean p0);
    int getWeatherDuration();
    void setWeatherDuration(int p0);
    boolean isThundering();
    void setThundering(boolean p0);
    int getThunderDuration();
    void setThunderDuration(int p0);
    boolean isClearWeather();
    void setClearWeatherDuration(int p0);
    int getClearWeatherDuration();
    default boolean createExplosion(double p0, double p1, double p2, float p3) { throw new UnsupportedOperationException("stub"); }
    default boolean createExplosion(double p0, double p1, double p2, float p3, boolean p4) { throw new UnsupportedOperationException("stub"); }
    default boolean createExplosion(double p0, double p1, double p2, float p3, boolean p4, boolean p5) { throw new UnsupportedOperationException("stub"); }
    boolean createExplosion(double p0, double p1, double p2, float p3, boolean p4, boolean p5, org.bukkit.entity.Entity p6);
    default boolean createExplosion(org.bukkit.Location p0, float p1) { throw new UnsupportedOperationException("stub"); }
    default boolean createExplosion(org.bukkit.Location p0, float p1, boolean p2) { throw new UnsupportedOperationException("stub"); }
    boolean createExplosion(org.bukkit.entity.Entity p0, org.bukkit.Location p1, float p2, boolean p3, boolean p4, boolean p5);
    default boolean createExplosion(org.bukkit.entity.Entity p0, org.bukkit.Location p1, float p2, boolean p3, boolean p4) { throw new UnsupportedOperationException("stub"); }
    default boolean createExplosion(org.bukkit.entity.Entity p0, org.bukkit.Location p1, float p2, boolean p3) { throw new UnsupportedOperationException("stub"); }
    default boolean createExplosion(org.bukkit.entity.Entity p0, org.bukkit.Location p1, float p2) { throw new UnsupportedOperationException("stub"); }
    default boolean createExplosion(org.bukkit.entity.Entity p0, float p1, boolean p2, boolean p3) { throw new UnsupportedOperationException("stub"); }
    default boolean createExplosion(org.bukkit.entity.Entity p0, float p1, boolean p2) { throw new UnsupportedOperationException("stub"); }
    default boolean createExplosion(org.bukkit.entity.Entity p0, float p1) { throw new UnsupportedOperationException("stub"); }
    default boolean createExplosion(org.bukkit.Location p0, float p1, boolean p2, boolean p3) { throw new UnsupportedOperationException("stub"); }
    boolean createExplosion(org.bukkit.Location p0, float p1, boolean p2, boolean p3, org.bukkit.entity.Entity p4);
    boolean getPVP();
    void setPVP(boolean p0);
    org.bukkit.generator.ChunkGenerator getGenerator();
    org.bukkit.generator.BiomeProvider getBiomeProvider();
    default void save() { throw new UnsupportedOperationException("stub"); }
    void save(boolean p0);
    java.util.List<org.bukkit.generator.BlockPopulator> getPopulators();
    <T extends org.bukkit.entity.LivingEntity> T spawn(org.bukkit.Location p0, java.lang.Class<T> p1, org.bukkit.event.entity.CreatureSpawnEvent.SpawnReason p2, boolean p3, java.util.function.Consumer<? super T> p4) throws java.lang.IllegalArgumentException;
    org.bukkit.entity.FallingBlock spawnFallingBlock(org.bukkit.Location p0, org.bukkit.material.MaterialData p1) throws java.lang.IllegalArgumentException;
    org.bukkit.entity.FallingBlock spawnFallingBlock(org.bukkit.Location p0, org.bukkit.block.data.BlockData p1) throws java.lang.IllegalArgumentException;
    org.bukkit.entity.FallingBlock spawnFallingBlock(org.bukkit.Location p0, org.bukkit.Material p1, byte p2) throws java.lang.IllegalArgumentException;
    default void playEffect(org.bukkit.Location p0, org.bukkit.Effect p1, int p2) { throw new UnsupportedOperationException("stub"); }
    void playEffect(org.bukkit.Location p0, org.bukkit.Effect p1, int p2, int p3);
    default <T extends java.lang.Object> void playEffect(org.bukkit.Location p0, org.bukkit.Effect p1, T p2) { throw new UnsupportedOperationException("stub"); }
    <T extends java.lang.Object> void playEffect(org.bukkit.Location p0, org.bukkit.Effect p1, T p2, int p3);
    org.bukkit.ChunkSnapshot getEmptyChunkSnapshot(int p0, int p1, boolean p2, boolean p3);
    void setSpawnFlags(boolean p0, boolean p1);
    boolean getAllowAnimals();
    boolean getAllowMonsters();
    default org.bukkit.block.Biome getBiome(int p0, int p1) { throw new UnsupportedOperationException("stub"); }
    void setBiome(int p0, int p1, org.bukkit.block.Biome p2);
    default double getTemperature(int p0, int p1) { throw new UnsupportedOperationException("stub"); }
    double getTemperature(int p0, int p1, int p2);
    default double getHumidity(int p0, int p1) { throw new UnsupportedOperationException("stub"); }
    double getHumidity(int p0, int p1, int p2);
    int getLogicalHeight();
    boolean isNatural();
    boolean isBedWorks();
    boolean hasSkyLight();
    boolean hasCeiling();
    boolean isPiglinSafe();
    boolean isRespawnAnchorWorks();
    boolean hasRaids();
    boolean isUltraWarm();
    int getSeaLevel();
    default boolean getKeepSpawnInMemory() { throw new UnsupportedOperationException("stub"); }
    default void setKeepSpawnInMemory(boolean p0) { throw new UnsupportedOperationException("stub"); }
    boolean isAutoSave();
    void setAutoSave(boolean p0);
    void setDifficulty(org.bukkit.Difficulty p0);
    org.bukkit.Difficulty getDifficulty();
    int getViewDistance();
    int getSimulationDistance();
    default java.io.File getWorldFolder() { throw new UnsupportedOperationException("stub"); }
    java.nio.file.Path getWorldPath();
    org.bukkit.WorldType getWorldType();
    boolean canGenerateStructures();
    boolean hasBonusChest();
    boolean isHardcore();
    void setHardcore(boolean p0);
    default long getTicksPerAnimalSpawns() { throw new UnsupportedOperationException("stub"); }
    default void setTicksPerAnimalSpawns(int p0) { throw new UnsupportedOperationException("stub"); }
    default long getTicksPerMonsterSpawns() { throw new UnsupportedOperationException("stub"); }
    default void setTicksPerMonsterSpawns(int p0) { throw new UnsupportedOperationException("stub"); }
    default long getTicksPerWaterSpawns() { throw new UnsupportedOperationException("stub"); }
    default void setTicksPerWaterSpawns(int p0) { throw new UnsupportedOperationException("stub"); }
    default long getTicksPerWaterAmbientSpawns() { throw new UnsupportedOperationException("stub"); }
    default void setTicksPerWaterAmbientSpawns(int p0) { throw new UnsupportedOperationException("stub"); }
    default long getTicksPerWaterUndergroundCreatureSpawns() { throw new UnsupportedOperationException("stub"); }
    default void setTicksPerWaterUndergroundCreatureSpawns(int p0) { throw new UnsupportedOperationException("stub"); }
    default long getTicksPerAmbientSpawns() { throw new UnsupportedOperationException("stub"); }
    default void setTicksPerAmbientSpawns(int p0) { throw new UnsupportedOperationException("stub"); }
    long getTicksPerSpawns(org.bukkit.entity.SpawnCategory p0);
    void setTicksPerSpawns(org.bukkit.entity.SpawnCategory p0, int p1);
    default int getMonsterSpawnLimit() { throw new UnsupportedOperationException("stub"); }
    default void setMonsterSpawnLimit(int p0) { throw new UnsupportedOperationException("stub"); }
    default int getAnimalSpawnLimit() { throw new UnsupportedOperationException("stub"); }
    default void setAnimalSpawnLimit(int p0) { throw new UnsupportedOperationException("stub"); }
    default int getWaterAnimalSpawnLimit() { throw new UnsupportedOperationException("stub"); }
    default void setWaterAnimalSpawnLimit(int p0) { throw new UnsupportedOperationException("stub"); }
    default int getWaterUndergroundCreatureSpawnLimit() { throw new UnsupportedOperationException("stub"); }
    default void setWaterUndergroundCreatureSpawnLimit(int p0) { throw new UnsupportedOperationException("stub"); }
    default int getWaterAmbientSpawnLimit() { throw new UnsupportedOperationException("stub"); }
    default void setWaterAmbientSpawnLimit(int p0) { throw new UnsupportedOperationException("stub"); }
    default int getAmbientSpawnLimit() { throw new UnsupportedOperationException("stub"); }
    default void setAmbientSpawnLimit(int p0) { throw new UnsupportedOperationException("stub"); }
    int getSpawnLimit(org.bukkit.entity.SpawnCategory p0);
    void setSpawnLimit(org.bukkit.entity.SpawnCategory p0, int p1);
    default void playNote(org.bukkit.Location p0, org.bukkit.Instrument p1, org.bukkit.Note p2) { throw new UnsupportedOperationException("stub"); }
    default void playSound(org.bukkit.Location p0, org.bukkit.Sound p1, float p2, float p3) { throw new UnsupportedOperationException("stub"); }
    default void playSound(org.bukkit.Location p0, java.lang.String p1, float p2, float p3) { throw new UnsupportedOperationException("stub"); }
    void playSound(org.bukkit.Location p0, org.bukkit.Sound p1, org.bukkit.SoundCategory p2, float p3, float p4);
    void playSound(org.bukkit.Location p0, java.lang.String p1, org.bukkit.SoundCategory p2, float p3, float p4);
    void playSound(org.bukkit.Location p0, org.bukkit.Sound p1, org.bukkit.SoundCategory p2, float p3, float p4, long p5);
    void playSound(org.bukkit.Location p0, java.lang.String p1, org.bukkit.SoundCategory p2, float p3, float p4, long p5);
    default void playSound(org.bukkit.entity.Entity p0, org.bukkit.Sound p1, float p2, float p3) { throw new UnsupportedOperationException("stub"); }
    default void playSound(org.bukkit.entity.Entity p0, java.lang.String p1, float p2, float p3) { throw new UnsupportedOperationException("stub"); }
    void playSound(org.bukkit.entity.Entity p0, org.bukkit.Sound p1, org.bukkit.SoundCategory p2, float p3, float p4);
    void playSound(org.bukkit.entity.Entity p0, java.lang.String p1, org.bukkit.SoundCategory p2, float p3, float p4);
    void playSound(org.bukkit.entity.Entity p0, org.bukkit.Sound p1, org.bukkit.SoundCategory p2, float p3, float p4, long p5);
    void playSound(org.bukkit.entity.Entity p0, java.lang.String p1, org.bukkit.SoundCategory p2, float p3, float p4, long p5);
    java.lang.String[] getGameRules();
    java.lang.String getGameRuleValue(java.lang.String p0);
    boolean setGameRuleValue(java.lang.String p0, java.lang.String p1);
    boolean isGameRule(java.lang.String p0);
    <T extends java.lang.Object> T getGameRuleValue(org.bukkit.GameRule<T> p0);
    <T extends java.lang.Object> T getGameRuleDefault(org.bukkit.GameRule<T> p0);
    <T extends java.lang.Object> boolean setGameRule(org.bukkit.GameRule<T> p0, T p1);
    org.bukkit.WorldBorder getWorldBorder();
    default void spawnParticle(org.bukkit.Particle p0, org.bukkit.Location p1, int p2) { throw new UnsupportedOperationException("stub"); }
    default void spawnParticle(org.bukkit.Particle p0, double p1, double p2, double p3, int p4) { throw new UnsupportedOperationException("stub"); }
    default <T extends java.lang.Object> void spawnParticle(org.bukkit.Particle p0, org.bukkit.Location p1, int p2, T p3) { throw new UnsupportedOperationException("stub"); }
    default <T extends java.lang.Object> void spawnParticle(org.bukkit.Particle p0, double p1, double p2, double p3, int p4, T p5) { throw new UnsupportedOperationException("stub"); }
    default void spawnParticle(org.bukkit.Particle p0, org.bukkit.Location p1, int p2, double p3, double p4, double p5) { throw new UnsupportedOperationException("stub"); }
    default void spawnParticle(org.bukkit.Particle p0, double p1, double p2, double p3, int p4, double p5, double p6, double p7) { throw new UnsupportedOperationException("stub"); }
    default <T extends java.lang.Object> void spawnParticle(org.bukkit.Particle p0, org.bukkit.Location p1, int p2, double p3, double p4, double p5, T p6) { throw new UnsupportedOperationException("stub"); }
    default <T extends java.lang.Object> void spawnParticle(org.bukkit.Particle p0, double p1, double p2, double p3, int p4, double p5, double p6, double p7, T p8) { throw new UnsupportedOperationException("stub"); }
    default void spawnParticle(org.bukkit.Particle p0, org.bukkit.Location p1, int p2, double p3, double p4, double p5, double p6) { throw new UnsupportedOperationException("stub"); }
    default void spawnParticle(org.bukkit.Particle p0, double p1, double p2, double p3, int p4, double p5, double p6, double p7, double p8) { throw new UnsupportedOperationException("stub"); }
    default <T extends java.lang.Object> void spawnParticle(org.bukkit.Particle p0, org.bukkit.Location p1, int p2, double p3, double p4, double p5, double p6, T p7) { throw new UnsupportedOperationException("stub"); }
    default <T extends java.lang.Object> void spawnParticle(org.bukkit.Particle p0, double p1, double p2, double p3, int p4, double p5, double p6, double p7, double p8, T p9) { throw new UnsupportedOperationException("stub"); }
    default <T extends java.lang.Object> void spawnParticle(org.bukkit.Particle p0, java.util.List<org.bukkit.entity.Player> p1, org.bukkit.entity.Player p2, double p3, double p4, double p5, int p6, double p7, double p8, double p9, double p10, T p11) { throw new UnsupportedOperationException("stub"); }
    <T extends java.lang.Object> void spawnParticle(org.bukkit.Particle p0, java.util.List<org.bukkit.entity.Player> p1, org.bukkit.entity.Player p2, double p3, double p4, double p5, int p6, double p7, double p8, double p9, double p10, T p11, boolean p12);
    default <T extends java.lang.Object> void spawnParticle(org.bukkit.Particle p0, org.bukkit.Location p1, int p2, double p3, double p4, double p5, double p6, T p7, boolean p8) { throw new UnsupportedOperationException("stub"); }
    default <T extends java.lang.Object> void spawnParticle(org.bukkit.Particle p0, double p1, double p2, double p3, int p4, double p5, double p6, double p7, double p8, T p9, boolean p10) { throw new UnsupportedOperationException("stub"); }
    org.bukkit.Location locateNearestStructure(org.bukkit.Location p0, org.bukkit.StructureType p1, int p2, boolean p3);
    org.bukkit.util.StructureSearchResult locateNearestStructure(org.bukkit.Location p0, org.bukkit.generator.structure.StructureType p1, int p2, boolean p3);
    org.bukkit.util.StructureSearchResult locateNearestStructure(org.bukkit.Location p0, org.bukkit.generator.structure.Structure p1, int p2, boolean p3);
    default org.bukkit.Location locateNearestBiome(org.bukkit.Location p0, org.bukkit.block.Biome p1, int p2) { throw new UnsupportedOperationException("stub"); }
    default org.bukkit.Location locateNearestBiome(org.bukkit.Location p0, org.bukkit.block.Biome p1, int p2, int p3) { throw new UnsupportedOperationException("stub"); }
    double getCoordinateScale();
    boolean isFixedTime();
    java.util.Collection<org.bukkit.Material> getInfiniburn();
    void sendGameEvent(org.bukkit.entity.Entity p0, org.bukkit.GameEvent p1, org.bukkit.util.Vector p2);
    org.bukkit.World.Spigot spigot();
    default org.bukkit.util.BiomeSearchResult locateNearestBiome(org.bukkit.Location p0, int p1, org.bukkit.block.Biome[] p2) { throw new UnsupportedOperationException("stub"); }
    org.bukkit.util.BiomeSearchResult locateNearestBiome(org.bukkit.Location p0, int p1, int p2, int p3, org.bukkit.block.Biome[] p4);
    org.bukkit.Raid locateNearestRaid(org.bukkit.Location p0, int p1);
    org.bukkit.Raid getRaid(int p0);
    java.util.List<org.bukkit.Raid> getRaids();
    org.bukkit.boss.DragonBattle getEnderDragonBattle();
    java.util.Set<org.bukkit.FeatureFlag> getFeatureFlags();
    void setViewDistance(int p0);
    void setSimulationDistance(int p0);
    default int getNoTickViewDistance() { throw new UnsupportedOperationException("stub"); }
    default void setNoTickViewDistance(int p0) { throw new UnsupportedOperationException("stub"); }
    int getSendViewDistance();
    void setSendViewDistance(int p0);
    java.util.Collection<org.bukkit.generator.structure.GeneratedStructure> getStructures(int p0, int p1);
    java.util.Collection<org.bukkit.generator.structure.GeneratedStructure> getStructures(int p0, int p1, org.bukkit.generator.structure.Structure p2);
    public interface ChunkLoadCallback extends java.util.function.Consumer<org.bukkit.Chunk> {
        void onLoad(org.bukkit.Chunk p0);
        default void accept(org.bukkit.Chunk p0) { throw new UnsupportedOperationException("stub"); }
    }
    enum Environment {
        NORMAL, NETHER, THE_END, CUSTOM;
    }
    public class Spigot { }
}
