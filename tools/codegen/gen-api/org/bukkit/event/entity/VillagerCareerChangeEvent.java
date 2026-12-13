package org.bukkit.event.entity;

public class VillagerCareerChangeEvent extends org.bukkit.event.entity.EntityEvent implements org.bukkit.event.Cancellable {
    private static final org.bukkit.event.HandlerList HANDLER_LIST = null;
    private org.bukkit.entity.Villager.Profession profession = null;
    private final org.bukkit.event.entity.VillagerCareerChangeEvent.ChangeReason reason = null;
    private boolean cancelled = false;
    public VillagerCareerChangeEvent() throws java.lang.Throwable { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.entity.Villager getEntity() { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.entity.Villager.Profession getProfession() { throw new UnsupportedOperationException("stub"); }
    public void setProfession(org.bukkit.entity.Villager.Profession p0) { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.event.entity.VillagerCareerChangeEvent.ChangeReason getReason() { throw new UnsupportedOperationException("stub"); }
    public boolean isCancelled() { throw new UnsupportedOperationException("stub"); }
    public void setCancelled(boolean p0) { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.event.HandlerList getHandlers() { throw new UnsupportedOperationException("stub"); }
    public static org.bukkit.event.HandlerList getHandlerList() { throw new UnsupportedOperationException("stub"); }
    public static enum ChangeReason {
        LOSING_JOB, EMPLOYED;
    }
}
