package io.papermc.paper.event.entity;

public class EntityEquipmentChangedEvent extends org.bukkit.event.entity.EntityEvent {
    private static final org.bukkit.event.HandlerList HANDLER_LIST = null;
    private final java.util.Map<org.bukkit.inventory.EquipmentSlot, io.papermc.paper.event.entity.EntityEquipmentChangedEvent.EquipmentChange> equipmentChanges = null;
    public EntityEquipmentChangedEvent() throws java.lang.Throwable { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.entity.LivingEntity getEntity() { throw new UnsupportedOperationException("stub"); }
    public java.util.Map<org.bukkit.inventory.EquipmentSlot, io.papermc.paper.event.entity.EntityEquipmentChangedEvent.EquipmentChange> getEquipmentChanges() { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.event.HandlerList getHandlers() { throw new UnsupportedOperationException("stub"); }
    public static org.bukkit.event.HandlerList getHandlerList() { throw new UnsupportedOperationException("stub"); }
    public interface EquipmentChange {
        org.bukkit.inventory.ItemStack oldItem();
        org.bukkit.inventory.ItemStack newItem();
    }
}
