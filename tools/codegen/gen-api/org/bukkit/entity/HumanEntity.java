package org.bukkit.entity;

public interface HumanEntity extends org.bukkit.entity.LivingEntity, org.bukkit.entity.AnimalTamer, org.bukkit.inventory.InventoryHolder {
    org.bukkit.inventory.EntityEquipment getEquipment();
    java.lang.String getName();
    org.bukkit.inventory.PlayerInventory getInventory();
    org.bukkit.inventory.Inventory getEnderChest();
    org.bukkit.inventory.MainHand getMainHand();
    boolean setWindowProperty(org.bukkit.inventory.InventoryView.Property p0, int p1);
    int getEnchantmentSeed();
    void setEnchantmentSeed(int p0);
    org.bukkit.inventory.InventoryView getOpenInventory();
    org.bukkit.inventory.InventoryView openInventory(org.bukkit.inventory.Inventory p0);
    org.bukkit.inventory.InventoryView openWorkbench(org.bukkit.Location p0, boolean p1);
    org.bukkit.inventory.InventoryView openEnchanting(org.bukkit.Location p0, boolean p1);
    void openInventory(org.bukkit.inventory.InventoryView p0);
    default org.bukkit.inventory.InventoryView openMerchant(org.bukkit.entity.Villager p0, boolean p1) { throw new UnsupportedOperationException("stub"); }
    org.bukkit.inventory.InventoryView openMerchant(org.bukkit.inventory.Merchant p0, boolean p1);
    org.bukkit.inventory.InventoryView openAnvil(org.bukkit.Location p0, boolean p1);
    org.bukkit.inventory.InventoryView openCartographyTable(org.bukkit.Location p0, boolean p1);
    org.bukkit.inventory.InventoryView openGrindstone(org.bukkit.Location p0, boolean p1);
    org.bukkit.inventory.InventoryView openLoom(org.bukkit.Location p0, boolean p1);
    org.bukkit.inventory.InventoryView openSmithingTable(org.bukkit.Location p0, boolean p1);
    org.bukkit.inventory.InventoryView openStonecutter(org.bukkit.Location p0, boolean p1);
    default void closeInventory() { throw new UnsupportedOperationException("stub"); }
    void closeInventory(org.bukkit.event.inventory.InventoryCloseEvent.Reason p0);
    org.bukkit.inventory.ItemStack getItemInHand();
    void setItemInHand(org.bukkit.inventory.ItemStack p0);
    org.bukkit.inventory.ItemStack getItemOnCursor();
    void setItemOnCursor(org.bukkit.inventory.ItemStack p0);
    boolean hasCooldown(org.bukkit.Material p0);
    int getCooldown(org.bukkit.Material p0);
    default void setCooldown(org.bukkit.Material p0, int p1) { throw new UnsupportedOperationException("stub"); }
    void setHurtDirection(float p0);
    boolean isDeeplySleeping();
    boolean hasCooldown(org.bukkit.inventory.ItemStack p0);
    int getCooldown(org.bukkit.inventory.ItemStack p0);
    void setCooldown(org.bukkit.inventory.ItemStack p0, int p1);
    int getCooldown(net.kyori.adventure.key.Key p0);
    void setCooldown(net.kyori.adventure.key.Key p0, int p1);
    int getSleepTicks();
    default org.bukkit.Location getPotentialBedLocation() { throw new UnsupportedOperationException("stub"); }
    org.bukkit.Location getPotentialRespawnLocation();
    org.bukkit.entity.FishHook getFishHook();
    boolean sleep(org.bukkit.Location p0, boolean p1);
    void wakeup(boolean p0);
    void startRiptideAttack(int p0, float p1, org.bukkit.inventory.ItemStack p2);
    org.bukkit.Location getBedLocation();
    org.bukkit.GameMode getGameMode();
    void setGameMode(org.bukkit.GameMode p0);
    boolean isBlocking();
    boolean isHandRaised();
    int getExpToLevel();
    org.bukkit.entity.Entity releaseLeftShoulderEntity();
    org.bukkit.entity.Entity releaseRightShoulderEntity();
    float getAttackCooldown();
    default boolean discoverRecipe(org.bukkit.NamespacedKey p0) { throw new UnsupportedOperationException("stub"); }
    int discoverRecipes(java.util.Collection<org.bukkit.NamespacedKey> p0);
    default boolean undiscoverRecipe(org.bukkit.NamespacedKey p0) { throw new UnsupportedOperationException("stub"); }
    int undiscoverRecipes(java.util.Collection<org.bukkit.NamespacedKey> p0);
    boolean hasDiscoveredRecipe(org.bukkit.NamespacedKey p0);
    java.util.Set<org.bukkit.NamespacedKey> getDiscoveredRecipes();
    org.bukkit.entity.Entity getShoulderEntityLeft();
    void setShoulderEntityLeft(org.bukkit.entity.Entity p0);
    org.bukkit.entity.Entity getShoulderEntityRight();
    void setShoulderEntityRight(org.bukkit.entity.Entity p0);
    default void openSign(org.bukkit.block.Sign p0) { throw new UnsupportedOperationException("stub"); }
    void openSign(org.bukkit.block.Sign p0, org.bukkit.block.sign.Side p1);
    boolean dropItem(boolean p0);
    default org.bukkit.entity.Item dropItem(int p0) { throw new UnsupportedOperationException("stub"); }
    default org.bukkit.entity.Item dropItem(int p0, int p1) { throw new UnsupportedOperationException("stub"); }
    org.bukkit.entity.Item dropItem(int p0, int p1, boolean p2, java.util.function.Consumer<org.bukkit.entity.Item> p3);
    default org.bukkit.entity.Item dropItem(org.bukkit.inventory.EquipmentSlot p0) { throw new UnsupportedOperationException("stub"); }
    default org.bukkit.entity.Item dropItem(org.bukkit.inventory.EquipmentSlot p0, int p1) { throw new UnsupportedOperationException("stub"); }
    org.bukkit.entity.Item dropItem(org.bukkit.inventory.EquipmentSlot p0, int p1, boolean p2, java.util.function.Consumer<org.bukkit.entity.Item> p3);
    default org.bukkit.entity.Item dropItem(org.bukkit.inventory.ItemStack p0) { throw new UnsupportedOperationException("stub"); }
    org.bukkit.entity.Item dropItem(org.bukkit.inventory.ItemStack p0, boolean p1, java.util.function.Consumer<org.bukkit.entity.Item> p2);
    float getExhaustion();
    void setExhaustion(float p0);
    float getSaturation();
    void setSaturation(float p0);
    int getFoodLevel();
    void setFoodLevel(int p0);
    int getSaturatedRegenRate();
    void setSaturatedRegenRate(int p0);
    int getUnsaturatedRegenRate();
    void setUnsaturatedRegenRate(int p0);
    int getStarvationRate();
    void setStarvationRate(int p0);
    org.bukkit.Location getLastDeathLocation();
    void setLastDeathLocation(org.bukkit.Location p0);
    org.bukkit.entity.Firework fireworkBoost(org.bukkit.inventory.ItemStack p0);
}
