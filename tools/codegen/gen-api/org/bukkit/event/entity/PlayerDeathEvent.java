package org.bukkit.event.entity;

public class PlayerDeathEvent extends org.bukkit.event.entity.EntityDeathEvent {
    private int newExp = 0;
    private int newLevel = 0;
    private int newTotalExp = 0;
    private boolean showDeathMessages = false;
    private net.kyori.adventure.text.Component deathMessage = null;
    private net.kyori.adventure.text.Component deathScreenMessageOverride = null;
    private boolean doExpDrop = false;
    private boolean keepLevel = false;
    private boolean keepInventory = false;
    private final java.util.List<org.bukkit.inventory.ItemStack> itemsToKeep = null;
    public PlayerDeathEvent() throws java.lang.Throwable { super((org.bukkit.entity.LivingEntity) null, (org.bukkit.damage.DamageSource) null, (java.util.List) null); throw new UnsupportedOperationException("stub"); }
    public org.bukkit.entity.Player getEntity() { throw new UnsupportedOperationException("stub"); }
    public boolean getShowDeathMessages() { throw new UnsupportedOperationException("stub"); }
    public void setShowDeathMessages(boolean p0) { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.entity.Player getPlayer() { throw new UnsupportedOperationException("stub"); }
    public int getNewExp() { throw new UnsupportedOperationException("stub"); }
    public void setNewExp(int p0) { throw new UnsupportedOperationException("stub"); }
    public int getNewLevel() { throw new UnsupportedOperationException("stub"); }
    public void setNewLevel(int p0) { throw new UnsupportedOperationException("stub"); }
    public int getNewTotalExp() { throw new UnsupportedOperationException("stub"); }
    public void setNewTotalExp(int p0) { throw new UnsupportedOperationException("stub"); }
    public void deathMessage(net.kyori.adventure.text.Component p0) { throw new UnsupportedOperationException("stub"); }
    public net.kyori.adventure.text.Component deathMessage() { throw new UnsupportedOperationException("stub"); }
    public void setDeathMessage(java.lang.String p0) { throw new UnsupportedOperationException("stub"); }
    public java.lang.String getDeathMessage() { throw new UnsupportedOperationException("stub"); }
    public void deathScreenMessageOverride(net.kyori.adventure.text.Component p0) { throw new UnsupportedOperationException("stub"); }
    public net.kyori.adventure.text.Component deathScreenMessageOverride() { throw new UnsupportedOperationException("stub"); }
    public boolean shouldDropExperience() { throw new UnsupportedOperationException("stub"); }
    public void setShouldDropExperience(boolean p0) { throw new UnsupportedOperationException("stub"); }
    public boolean getKeepLevel() { throw new UnsupportedOperationException("stub"); }
    public void setKeepLevel(boolean p0) { throw new UnsupportedOperationException("stub"); }
    public void setKeepInventory(boolean p0) { throw new UnsupportedOperationException("stub"); }
    public boolean getKeepInventory() { throw new UnsupportedOperationException("stub"); }
    public java.util.List<org.bukkit.inventory.ItemStack> getItemsToKeep() { throw new UnsupportedOperationException("stub"); }
}
