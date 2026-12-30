package org.bukkit.event.entity;

import java.util.ArrayList;
import java.util.List;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import org.bukkit.damage.DamageSource;
import org.bukkit.entity.Player;
import org.bukkit.event.HandlerList;
import org.bukkit.inventory.ItemStack;

/**
 * Mutable Paper player-death event. Keep flags affect the inventory and experience
 * restored to the player, independently of the drops chosen by the listener.
 */
public class PlayerDeathEvent extends EntityDeathEvent {
    private int newExp, newTotalExp, newLevel;
    private boolean showDeathMessages, dropExperience, keepLevel, keepInventory;
    private Component message, screen;
    private final List<ItemStack> itemsToKeep = new ArrayList<>();

    public PlayerDeathEvent(Player player, DamageSource source, List<ItemStack> drops,
                            int droppedExp, Component message, boolean show) {
        this(player, source, drops, droppedExp, 0, message, show);
    }

    public PlayerDeathEvent(Player player, DamageSource source, List<ItemStack> drops,
                            int droppedExp, int newExp, Component message, boolean show) {
        this(player, source, drops, droppedExp, newExp, 0, 0, message, show);
    }

    public PlayerDeathEvent(Player player, DamageSource source, List<ItemStack> drops,
                            int droppedExp, int newExp, int total, int level,
                            Component message, boolean show) {
        this(player, source, drops, droppedExp, newExp, total, level, message, show, true);
    }

    public PlayerDeathEvent(Player player, DamageSource source, List<ItemStack> drops,
                            int droppedExp, int newExp, int total, int level,
                            Component message, boolean show, boolean dropExperience) {
        super(player, source, drops, droppedExp);
        this.newExp = newExp;
        this.newTotalExp = total;
        this.newLevel = level;
        this.message = message;
        this.showDeathMessages = show;
        this.dropExperience = dropExperience;
    }

    public PlayerDeathEvent(Player player, DamageSource source, List<ItemStack> drops,
                            int droppedExp, String message) {
        this(player, source, drops, droppedExp, 0, message);
    }

    public PlayerDeathEvent(Player player, DamageSource source, List<ItemStack> drops,
                            int droppedExp, int newExp, String message) {
        this(player, source, drops, droppedExp, newExp, 0, 0, message);
    }

    public PlayerDeathEvent(Player player, DamageSource source, List<ItemStack> drops,
                            int droppedExp, int newExp, int total, int level, String message) {
        this(player, source, drops, droppedExp, newExp, total, level, message, true);
    }

    public PlayerDeathEvent(Player player, DamageSource source, List<ItemStack> drops,
                            int droppedExp, int newExp, int total, int level,
                            String message, boolean dropExperience) {
        this(player, source, drops, droppedExp, newExp, total, level,
                LegacyComponentSerializer.legacySection().deserializeOrNull(message),
                true, dropExperience);
    }

    @Override public Player getEntity() { return (Player) entity; }
    public Player getPlayer() { return getEntity(); }
    public boolean getShowDeathMessages() { return showDeathMessages; }
    public void setShowDeathMessages(boolean show) { this.showDeathMessages = show; }
    public int getNewExp() { return newExp; }
    public void setNewExp(int points) { this.newExp = points; }
    public int getNewLevel() { return newLevel; }
    public void setNewLevel(int level) { this.newLevel = level; }
    public int getNewTotalExp() { return newTotalExp; }
    public void setNewTotalExp(int total) { this.newTotalExp = total; }
    public void deathMessage(Component message) { this.message = message; }
    public Component deathMessage() { return message; }
    public void setDeathMessage(String text) {
        this.message = LegacyComponentSerializer.legacySection().deserializeOrNull(text);
    }
    public String getDeathMessage() {
        return LegacyComponentSerializer.legacySection().serializeOrNull(message);
    }
    public void deathScreenMessageOverride(Component message) { this.screen = message; }
    public Component deathScreenMessageOverride() { return screen; }
    public boolean shouldDropExperience() { return dropExperience; }
    public void setShouldDropExperience(boolean enabled) { this.dropExperience = enabled; }
    public boolean getKeepLevel() { return keepLevel; }
    public void setKeepLevel(boolean keep) { this.keepLevel = keep; }
    public boolean getKeepInventory() { return keepInventory; }
    public void setKeepInventory(boolean keep) { this.keepInventory = keep; }
    public List<ItemStack> getItemsToKeep() { return itemsToKeep; }

    // Declared explicitly so the plugin manager can distinguish a live child event
    // from a generated stub. Parent and child listeners share one priority order.
    public static HandlerList getHandlerList() { return EntityDeathEvent.getHandlerList(); }
}
