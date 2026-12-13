package org.bukkit.entity;

public interface Player extends org.bukkit.entity.HumanEntity, org.bukkit.conversations.Conversable, org.bukkit.OfflinePlayer, org.bukkit.plugin.messaging.PluginMessageRecipient, net.kyori.adventure.identity.Identified, net.kyori.adventure.bossbar.BossBarViewer, com.destroystokyo.paper.network.NetworkClient {
    default net.kyori.adventure.identity.Identity identity() { throw new UnsupportedOperationException("stub"); }
    java.lang.Iterable<? extends net.kyori.adventure.bossbar.BossBar> activeBossBars();
    net.kyori.adventure.text.Component displayName();
    void displayName(net.kyori.adventure.text.Component p0);
    java.lang.String getName();
    java.lang.String getDisplayName();
    void setDisplayName(java.lang.String p0);
    void playerListName(net.kyori.adventure.text.Component p0);
    net.kyori.adventure.text.Component playerListName();
    net.kyori.adventure.text.Component playerListHeader();
    net.kyori.adventure.text.Component playerListFooter();
    java.lang.String getPlayerListName();
    void setPlayerListName(java.lang.String p0);
    int getPlayerListOrder();
    void setPlayerListOrder(int p0);
    java.lang.String getPlayerListHeader();
    java.lang.String getPlayerListFooter();
    void setPlayerListHeader(java.lang.String p0);
    void setPlayerListFooter(java.lang.String p0);
    void setPlayerListHeaderFooter(java.lang.String p0, java.lang.String p1);
    void setCompassTarget(org.bukkit.Location p0);
    org.bukkit.Location getCompassTarget();
    java.net.InetSocketAddress getAddress();
    java.net.InetSocketAddress getHAProxyAddress();
    boolean isTransferred();
    java.util.concurrent.CompletableFuture<byte[]> retrieveCookie(org.bukkit.NamespacedKey p0);
    void storeCookie(org.bukkit.NamespacedKey p0, byte[] p1);
    void transfer(java.lang.String p0, int p1);
    void sendRawMessage(java.lang.String p0);
    void kickPlayer(java.lang.String p0);
    default void kick() { throw new UnsupportedOperationException("stub"); }
    default void kick(net.kyori.adventure.text.Component p0) { throw new UnsupportedOperationException("stub"); }
    void kick(net.kyori.adventure.text.Component p0, org.bukkit.event.player.PlayerKickEvent.Cause p1);
    <E extends org.bukkit.BanEntry<? super com.destroystokyo.paper.profile.PlayerProfile>> E ban(java.lang.String p0, java.util.Date p1, java.lang.String p2, boolean p3);
    <E extends org.bukkit.BanEntry<? super com.destroystokyo.paper.profile.PlayerProfile>> E ban(java.lang.String p0, java.time.Instant p1, java.lang.String p2, boolean p3);
    <E extends org.bukkit.BanEntry<? super com.destroystokyo.paper.profile.PlayerProfile>> E ban(java.lang.String p0, java.time.Duration p1, java.lang.String p2, boolean p3);
    org.bukkit.BanEntry<java.net.InetAddress> banIp(java.lang.String p0, java.util.Date p1, java.lang.String p2, boolean p3);
    org.bukkit.BanEntry<java.net.InetAddress> banIp(java.lang.String p0, java.time.Instant p1, java.lang.String p2, boolean p3);
    org.bukkit.BanEntry<java.net.InetAddress> banIp(java.lang.String p0, java.time.Duration p1, java.lang.String p2, boolean p3);
    void chat(java.lang.String p0);
    boolean performCommand(java.lang.String p0);
    boolean isOnGround();
    boolean isSneaking();
    void setSneaking(boolean p0);
    boolean isSprinting();
    void setSprinting(boolean p0);
    void saveData();
    void loadData();
    void setSleepingIgnored(boolean p0);
    boolean isSleepingIgnored();
    default org.bukkit.Location getRespawnLocation() { throw new UnsupportedOperationException("stub"); }
    default void setBedSpawnLocation(org.bukkit.Location p0) { throw new UnsupportedOperationException("stub"); }
    default void setRespawnLocation(org.bukkit.Location p0) { throw new UnsupportedOperationException("stub"); }
    default void setBedSpawnLocation(org.bukkit.Location p0, boolean p1) { throw new UnsupportedOperationException("stub"); }
    void setRespawnLocation(org.bukkit.Location p0, boolean p1);
    java.util.Collection<org.bukkit.entity.EnderPearl> getEnderPearls();
    org.bukkit.Input getCurrentInput();
    default void playNote(org.bukkit.Location p0, byte p1, byte p2) { throw new UnsupportedOperationException("stub"); }
    void playNote(org.bukkit.Location p0, org.bukkit.Instrument p1, org.bukkit.Note p2);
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
    default void stopSound(org.bukkit.Sound p0) { throw new UnsupportedOperationException("stub"); }
    default void stopSound(java.lang.String p0) { throw new UnsupportedOperationException("stub"); }
    default void stopSound(org.bukkit.Sound p0, org.bukkit.SoundCategory p1) { throw new UnsupportedOperationException("stub"); }
    void stopSound(java.lang.String p0, org.bukkit.SoundCategory p1);
    void stopSound(org.bukkit.SoundCategory p0);
    void stopAllSounds();
    void playEffect(org.bukkit.Location p0, org.bukkit.Effect p1, int p2);
    <T extends java.lang.Object> void playEffect(org.bukkit.Location p0, org.bukkit.Effect p1, T p2);
    boolean breakBlock(org.bukkit.block.Block p0);
    void sendBlockChange(org.bukkit.Location p0, org.bukkit.Material p1, byte p2);
    void sendBlockChange(org.bukkit.Location p0, org.bukkit.block.data.BlockData p1);
    void sendBlockChanges(java.util.Collection<org.bukkit.block.BlockState> p0);
    default void sendBlockChanges(java.util.Collection<org.bukkit.block.BlockState> p0, boolean p1) { throw new UnsupportedOperationException("stub"); }
    default void sendBlockDamage(org.bukkit.Location p0, float p1) { throw new UnsupportedOperationException("stub"); }
    void sendMultiBlockChange(java.util.Map<? extends io.papermc.paper.math.Position, org.bukkit.block.data.BlockData> p0);
    default void sendMultiBlockChange(java.util.Map<? extends io.papermc.paper.math.Position, org.bukkit.block.data.BlockData> p0, boolean p1) { throw new UnsupportedOperationException("stub"); }
    void sendBlockDamage(org.bukkit.Location p0, float p1, org.bukkit.entity.Entity p2);
    void sendBlockDamage(org.bukkit.Location p0, float p1, int p2);
    void sendEquipmentChange(org.bukkit.entity.LivingEntity p0, org.bukkit.inventory.EquipmentSlot p1, org.bukkit.inventory.ItemStack p2);
    void sendEquipmentChange(org.bukkit.entity.LivingEntity p0, java.util.Map<org.bukkit.inventory.EquipmentSlot, org.bukkit.inventory.ItemStack> p1);
    default void sendSignChange(org.bukkit.Location p0, java.util.List<? extends net.kyori.adventure.text.Component> p1) throws java.lang.IllegalArgumentException { throw new UnsupportedOperationException("stub"); }
    default void sendSignChange(org.bukkit.Location p0, java.util.List<? extends net.kyori.adventure.text.Component> p1, org.bukkit.DyeColor p2) throws java.lang.IllegalArgumentException { throw new UnsupportedOperationException("stub"); }
    default void sendSignChange(org.bukkit.Location p0, java.util.List<? extends net.kyori.adventure.text.Component> p1, boolean p2) throws java.lang.IllegalArgumentException { throw new UnsupportedOperationException("stub"); }
    void sendSignChange(org.bukkit.Location p0, java.util.List<? extends net.kyori.adventure.text.Component> p1, org.bukkit.DyeColor p2, boolean p3) throws java.lang.IllegalArgumentException;
    void sendSignChange(org.bukkit.Location p0, java.lang.String[] p1) throws java.lang.IllegalArgumentException;
    void sendSignChange(org.bukkit.Location p0, java.lang.String[] p1, org.bukkit.DyeColor p2) throws java.lang.IllegalArgumentException;
    void sendSignChange(org.bukkit.Location p0, java.lang.String[] p1, org.bukkit.DyeColor p2, boolean p3) throws java.lang.IllegalArgumentException;
    void sendBlockUpdate(org.bukkit.Location p0, org.bukkit.block.TileState p1) throws java.lang.IllegalArgumentException;
    void sendPotionEffectChange(org.bukkit.entity.LivingEntity p0, org.bukkit.potion.PotionEffect p1);
    void sendPotionEffectChangeRemove(org.bukkit.entity.LivingEntity p0, org.bukkit.potion.PotionEffectType p1);
    void sendMap(org.bukkit.map.MapView p0);
    void showWinScreen();
    boolean hasSeenWinScreen();
    void setHasSeenWinScreen(boolean p0);
    default org.bukkit.BanEntry banPlayerFull(java.lang.String p0) { throw new UnsupportedOperationException("stub"); }
    default org.bukkit.BanEntry banPlayerFull(java.lang.String p0, java.lang.String p1) { throw new UnsupportedOperationException("stub"); }
    default org.bukkit.BanEntry banPlayerFull(java.lang.String p0, java.util.Date p1) { throw new UnsupportedOperationException("stub"); }
    default org.bukkit.BanEntry banPlayerFull(java.lang.String p0, java.util.Date p1, java.lang.String p2) { throw new UnsupportedOperationException("stub"); }
    default org.bukkit.BanEntry banPlayerIP(java.lang.String p0, boolean p1) { throw new UnsupportedOperationException("stub"); }
    default org.bukkit.BanEntry banPlayerIP(java.lang.String p0, java.lang.String p1, boolean p2) { throw new UnsupportedOperationException("stub"); }
    default org.bukkit.BanEntry banPlayerIP(java.lang.String p0, java.util.Date p1, boolean p2) { throw new UnsupportedOperationException("stub"); }
    default org.bukkit.BanEntry banPlayerIP(java.lang.String p0) { throw new UnsupportedOperationException("stub"); }
    default org.bukkit.BanEntry banPlayerIP(java.lang.String p0, java.lang.String p1) { throw new UnsupportedOperationException("stub"); }
    default org.bukkit.BanEntry banPlayerIP(java.lang.String p0, java.util.Date p1) { throw new UnsupportedOperationException("stub"); }
    default org.bukkit.BanEntry banPlayerIP(java.lang.String p0, java.util.Date p1, java.lang.String p2) { throw new UnsupportedOperationException("stub"); }
    default org.bukkit.BanEntry banPlayerIP(java.lang.String p0, java.util.Date p1, java.lang.String p2, boolean p3) { throw new UnsupportedOperationException("stub"); }
    void sendActionBar(java.lang.String p0);
    void sendActionBar(char p0, java.lang.String p1);
    void sendActionBar(net.md_5.bungee.api.chat.BaseComponent[] p0);
    default void sendMessage(net.md_5.bungee.api.chat.BaseComponent p0) { throw new UnsupportedOperationException("stub"); }
    default void sendMessage(net.md_5.bungee.api.chat.BaseComponent[] p0) { throw new UnsupportedOperationException("stub"); }
    default void sendMessage(net.md_5.bungee.api.ChatMessageType p0, net.md_5.bungee.api.chat.BaseComponent[] p1) { throw new UnsupportedOperationException("stub"); }
    void setPlayerListHeaderFooter(net.md_5.bungee.api.chat.BaseComponent[] p0, net.md_5.bungee.api.chat.BaseComponent[] p1);
    void setPlayerListHeaderFooter(net.md_5.bungee.api.chat.BaseComponent p0, net.md_5.bungee.api.chat.BaseComponent p1);
    void setTitleTimes(int p0, int p1, int p2);
    void setSubtitle(net.md_5.bungee.api.chat.BaseComponent[] p0);
    void setSubtitle(net.md_5.bungee.api.chat.BaseComponent p0);
    void showTitle(net.md_5.bungee.api.chat.BaseComponent[] p0);
    void showTitle(net.md_5.bungee.api.chat.BaseComponent p0);
    void showTitle(net.md_5.bungee.api.chat.BaseComponent[] p0, net.md_5.bungee.api.chat.BaseComponent[] p1, int p2, int p3, int p4);
    void showTitle(net.md_5.bungee.api.chat.BaseComponent p0, net.md_5.bungee.api.chat.BaseComponent p1, int p2, int p3, int p4);
    void sendTitle(com.destroystokyo.paper.Title p0);
    void updateTitle(com.destroystokyo.paper.Title p0);
    void hideTitle();
    void sendHurtAnimation(float p0);
    void sendLinks(org.bukkit.ServerLinks p0);
    void addCustomChatCompletions(java.util.Collection<java.lang.String> p0);
    void removeCustomChatCompletions(java.util.Collection<java.lang.String> p0);
    void setCustomChatCompletions(java.util.Collection<java.lang.String> p0);
    void updateInventory();
    org.bukkit.GameMode getPreviousGameMode();
    void setPlayerTime(long p0, boolean p1);
    long getPlayerTime();
    long getPlayerTimeOffset();
    boolean isPlayerTimeRelative();
    void resetPlayerTime();
    void setPlayerWeather(org.bukkit.WeatherType p0);
    org.bukkit.WeatherType getPlayerWeather();
    void resetPlayerWeather();
    default void giveExp(int p0) { throw new UnsupportedOperationException("stub"); }
    int getExpCooldown();
    void setExpCooldown(int p0);
    void giveExp(int p0, boolean p1);
    int applyMending(int p0);
    void giveExpLevels(int p0);
    float getExp();
    void setExp(float p0);
    int getLevel();
    void setLevel(int p0);
    int getTotalExperience();
    void setTotalExperience(int p0);
    int calculateTotalExperiencePoints();
    void setExperienceLevelAndProgress(int p0);
    int getExperiencePointsNeededForNextLevel();
    void sendExperienceChange(float p0);
    void sendExperienceChange(float p0, int p1);
    boolean getAllowFlight();
    void setAllowFlight(boolean p0);
    void setFlyingFallDamage(net.kyori.adventure.util.TriState p0);
    net.kyori.adventure.util.TriState hasFlyingFallDamage();
    void hidePlayer(org.bukkit.entity.Player p0);
    default void hidePlayer(org.bukkit.plugin.Plugin p0, org.bukkit.entity.Player p1) { throw new UnsupportedOperationException("stub"); }
    void showPlayer(org.bukkit.entity.Player p0);
    default void showPlayer(org.bukkit.plugin.Plugin p0, org.bukkit.entity.Player p1) { throw new UnsupportedOperationException("stub"); }
    boolean canSee(org.bukkit.entity.Player p0);
    void hideEntity(org.bukkit.plugin.Plugin p0, org.bukkit.entity.Entity p1);
    void showEntity(org.bukkit.plugin.Plugin p0, org.bukkit.entity.Entity p1);
    boolean canSee(org.bukkit.entity.Entity p0);
    boolean isListed(org.bukkit.entity.Player p0);
    boolean unlistPlayer(org.bukkit.entity.Player p0);
    boolean listPlayer(org.bukkit.entity.Player p0);
    boolean isFlying();
    void setFlying(boolean p0);
    void setFlySpeed(float p0) throws java.lang.IllegalArgumentException;
    void setWalkSpeed(float p0) throws java.lang.IllegalArgumentException;
    float getFlySpeed();
    float getWalkSpeed();
    default void setTexturePack(java.lang.String p0) { throw new UnsupportedOperationException("stub"); }
    default void setResourcePack(java.lang.String p0) { throw new UnsupportedOperationException("stub"); }
    default void setResourcePack(java.lang.String p0, byte[] p1) { throw new UnsupportedOperationException("stub"); }
    default void setResourcePack(java.lang.String p0, byte[] p1, java.lang.String p2) { throw new UnsupportedOperationException("stub"); }
    default void setResourcePack(java.lang.String p0, byte[] p1, net.kyori.adventure.text.Component p2) { throw new UnsupportedOperationException("stub"); }
    default void setResourcePack(java.lang.String p0, byte[] p1, boolean p2) { throw new UnsupportedOperationException("stub"); }
    void setResourcePack(java.lang.String p0, byte[] p1, java.lang.String p2, boolean p3);
    default void setResourcePack(java.lang.String p0, byte[] p1, net.kyori.adventure.text.Component p2, boolean p3) { throw new UnsupportedOperationException("stub"); }
    void setResourcePack(java.util.UUID p0, java.lang.String p1, byte[] p2, java.lang.String p3, boolean p4);
    void setResourcePack(java.util.UUID p0, java.lang.String p1, byte[] p2, net.kyori.adventure.text.Component p3, boolean p4);
    default void setResourcePack(java.lang.String p0, java.lang.String p1) { throw new UnsupportedOperationException("stub"); }
    default void setResourcePack(java.lang.String p0, java.lang.String p1, boolean p2) { throw new UnsupportedOperationException("stub"); }
    default void setResourcePack(java.lang.String p0, java.lang.String p1, boolean p2, net.kyori.adventure.text.Component p3) { throw new UnsupportedOperationException("stub"); }
    default void setResourcePack(java.util.UUID p0, java.lang.String p1, java.lang.String p2, net.kyori.adventure.text.Component p3, boolean p4) { throw new UnsupportedOperationException("stub"); }
    org.bukkit.event.player.PlayerResourcePackStatusEvent.Status getResourcePackStatus();
    default java.lang.String getResourcePackHash() { throw new UnsupportedOperationException("stub"); }
    default boolean hasResourcePack() { throw new UnsupportedOperationException("stub"); }
    void addResourcePack(java.util.UUID p0, java.lang.String p1, byte[] p2, java.lang.String p3, boolean p4);
    void removeResourcePack(java.util.UUID p0);
    void removeResourcePacks();
    org.bukkit.scoreboard.Scoreboard getScoreboard();
    void setScoreboard(org.bukkit.scoreboard.Scoreboard p0) throws java.lang.IllegalArgumentException, java.lang.IllegalStateException;
    org.bukkit.WorldBorder getWorldBorder();
    void setWorldBorder(org.bukkit.WorldBorder p0);
    void sendHealthUpdate(double p0, int p1, float p2);
    void sendHealthUpdate();
    boolean isHealthScaled();
    void setHealthScaled(boolean p0);
    void setHealthScale(double p0) throws java.lang.IllegalArgumentException;
    double getHealthScale();
    org.bukkit.entity.Entity getSpectatorTarget();
    void setSpectatorTarget(org.bukkit.entity.Entity p0);
    void sendTitle(java.lang.String p0, java.lang.String p1);
    void sendTitle(java.lang.String p0, java.lang.String p1, int p2, int p3, int p4);
    void resetTitle();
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
    default <T extends java.lang.Object> void spawnParticle(org.bukkit.Particle p0, org.bukkit.Location p1, int p2, double p3, double p4, double p5, double p6, T p7, boolean p8) { throw new UnsupportedOperationException("stub"); }
    <T extends java.lang.Object> void spawnParticle(org.bukkit.Particle p0, double p1, double p2, double p3, int p4, double p5, double p6, double p7, double p8, T p9, boolean p10);
    org.bukkit.advancement.AdvancementProgress getAdvancementProgress(org.bukkit.advancement.Advancement p0);
    int getClientViewDistance();
    java.util.Locale locale();
    int getPing();
    java.lang.String getLocale();
    boolean getAffectsSpawning();
    void setAffectsSpawning(boolean p0);
    int getViewDistance();
    void setViewDistance(int p0);
    int getSimulationDistance();
    void setSimulationDistance(int p0);
    default int getNoTickViewDistance() { throw new UnsupportedOperationException("stub"); }
    default void setNoTickViewDistance(int p0) { throw new UnsupportedOperationException("stub"); }
    int getSendViewDistance();
    void setSendViewDistance(int p0);
    void updateCommands();
    void openBook(org.bukkit.inventory.ItemStack p0);
    default void openSign(org.bukkit.block.Sign p0) { throw new UnsupportedOperationException("stub"); }
    void openSign(org.bukkit.block.Sign p0, org.bukkit.block.sign.Side p1);
    void openVirtualSign(io.papermc.paper.math.Position p0, org.bukkit.block.sign.Side p1);
    void showDemoScreen();
    boolean isAllowingServerListings();
    default net.kyori.adventure.text.event.HoverEvent<net.kyori.adventure.text.event.HoverEvent.ShowEntity> asHoverEvent(java.util.function.UnaryOperator<net.kyori.adventure.text.event.HoverEvent.ShowEntity> p0) { throw new UnsupportedOperationException("stub"); }
    default void applySkinToPlayerHeadContents(net.kyori.adventure.text.object.PlayerHeadObjectContents.Builder p0) { throw new UnsupportedOperationException("stub"); }
    com.destroystokyo.paper.profile.PlayerProfile getPlayerProfile();
    void setPlayerProfile(com.destroystokyo.paper.profile.PlayerProfile p0);
    float getCooldownPeriod();
    float getCooledAttackStrength(float p0);
    void resetCooldown();
    <T extends java.lang.Object> T getClientOption(com.destroystokyo.paper.ClientOption<T> p0);
    default org.bukkit.entity.Firework boostElytra(org.bukkit.inventory.ItemStack p0) { throw new UnsupportedOperationException("stub"); }
    void sendOpLevel(byte p0);
    void addAdditionalChatCompletions(java.util.Collection<java.lang.String> p0);
    void removeAdditionalChatCompletions(java.util.Collection<java.lang.String> p0);
    java.lang.String getClientBrandName();
    void setRotation(float p0, float p1);
    void lookAt(org.bukkit.entity.Entity p0, io.papermc.paper.entity.LookAnchor p1, io.papermc.paper.entity.LookAnchor p2);
    default void showElderGuardian() { throw new UnsupportedOperationException("stub"); }
    void showElderGuardian(boolean p0);
    int getWardenWarningCooldown();
    void setWardenWarningCooldown(int p0);
    int getWardenTimeSinceLastWarning();
    void setWardenTimeSinceLastWarning(int p0);
    int getWardenWarningLevel();
    void setWardenWarningLevel(int p0);
    void increaseWardenWarningLevel();
    java.time.Duration getIdleDuration();
    void resetIdleDuration();
    java.util.Set<java.lang.Long> getSentChunkKeys();
    java.util.Set<org.bukkit.Chunk> getSentChunks();
    default boolean isChunkSent(org.bukkit.Chunk p0) { throw new UnsupportedOperationException("stub"); }
    boolean isChunkSent(long p0);
    org.bukkit.entity.Player.Spigot spigot();
    void sendEntityEffect(org.bukkit.EntityEffect p0, org.bukkit.entity.Entity p1);
    default io.papermc.paper.entity.PlayerGiveResult give(org.bukkit.inventory.ItemStack[] p0) { throw new UnsupportedOperationException("stub"); }
    default io.papermc.paper.entity.PlayerGiveResult give(java.util.Collection<org.bukkit.inventory.ItemStack> p0) { throw new UnsupportedOperationException("stub"); }
    io.papermc.paper.entity.PlayerGiveResult give(java.util.Collection<org.bukkit.inventory.ItemStack> p0, boolean p1);
    int getDeathScreenScore();
    void setDeathScreenScore(int p0);
    io.papermc.paper.connection.PlayerGameConnection getConnection();
    public class Spigot extends org.bukkit.entity.Entity.Spigot { }
}
