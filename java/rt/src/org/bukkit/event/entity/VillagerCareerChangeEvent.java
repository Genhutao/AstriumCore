package org.bukkit.event.entity;

import java.util.Objects;
import org.bukkit.entity.Villager;
import org.bukkit.event.Cancellable;
import org.bukkit.event.HandlerList;

/** Fired before a villager adopts or leaves a workstation. */
public class VillagerCareerChangeEvent extends EntityEvent implements Cancellable {
    public enum ChangeReason { LOSING_JOB, EMPLOYED }
    private static final HandlerList HANDLERS = new HandlerList();
    private final ChangeReason reason;
    private Villager.Profession profession;

    public VillagerCareerChangeEvent(Villager villager, Villager.Profession profession, ChangeReason reason) {
        super(villager);
        this.reason = Objects.requireNonNull(reason,"reason");
        setProfession(profession);
    }
    @Override public Villager getEntity() { return (Villager) super.getEntity(); }
    public ChangeReason getReason() { return reason; }
    public Villager.Profession getProfession() { return profession; }
    public void setProfession(Villager.Profession profession) {
        if (profession == null) throw new IllegalArgumentException("Profession cannot be null");
        this.profession = profession;
    }
    @Override public HandlerList getHandlers() { return HANDLERS; }
    public static HandlerList getHandlerList() { return HANDLERS; }
}
