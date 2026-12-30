package org.bukkit.event.player;

import org.bukkit.entity.Player;
import org.bukkit.event.HandlerList;
import org.bukkit.entity.ExperienceOrb;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.event.Cancellable;

public class PlayerItemMendEvent extends PlayerEvent implements Cancellable {
    private static final HandlerList HANDLERS = new HandlerList();
    private final ItemStack item;
    private final EquipmentSlot slot;
    private final ExperienceOrb orb;
    private final int consumed;
    private int repair;

    public PlayerItemMendEvent(Player player, ItemStack item, ExperienceOrb orb, int repair) {
        this(player, item, null, orb, repair);
    }

    public PlayerItemMendEvent(Player player, ItemStack item, EquipmentSlot slot,
                               ExperienceOrb orb, int repair) {
        this(player, item, slot, orb, repair, repair / 2);
    }

    public PlayerItemMendEvent(Player player, ItemStack item, EquipmentSlot slot,
                               ExperienceOrb orb, int repair, int consumed) {
        super(player);
        this.item = item;
        this.slot = slot;
        this.orb = orb;
        this.repair = repair;
        this.consumed = consumed;
    }

    public ItemStack getItem() { return item; }
    public EquipmentSlot getSlot() { return slot; }
    public ExperienceOrb getExperienceOrb() { return orb; }
    public int getRepairAmount() { return repair; }
    public void setRepairAmount(int repair) { this.repair = repair; }
    public int getConsumedExperience() { return consumed; }
    /** Paper 1.21.11 no longer accepts an XP conversion function on the event. */
    @Deprecated(forRemoval = true)
    public java.util.function.IntUnaryOperator getDurabilityToXpOperation() {
        throw new UnsupportedOperationException("Use getConsumedExperience() to read the actual XP cost");
    }

    @Deprecated(forRemoval = true)
    public void setDurabilityToXpOperation(java.util.function.IntUnaryOperator op) {
        throw new UnsupportedOperationException("The enchantment determines the XP cost");
    }

    @Override public HandlerList getHandlers() { return HANDLERS; }
    public static HandlerList getHandlerList() { return HANDLERS; }
}
