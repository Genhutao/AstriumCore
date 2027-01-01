package org.bukkit.event.entity;

import java.util.List;
import java.util.Objects;
import org.bukkit.entity.AreaEffectCloud;
import org.bukkit.entity.LivingEntity;
import org.bukkit.event.Cancellable;
import org.bukkit.event.HandlerList;

public class AreaEffectCloudApplyEvent extends EntityEvent implements Cancellable {
    private static final HandlerList HANDLERS = new HandlerList();
    private final List<LivingEntity> targets;
    private boolean cancelled;

    public AreaEffectCloudApplyEvent(AreaEffectCloud cloud, List<LivingEntity> targets) {
        super(cloud);
        this.targets = Objects.requireNonNull(targets);
    }
    @Override public AreaEffectCloud getEntity() { return (AreaEffectCloud) entity; }
    public List<LivingEntity> getAffectedEntities() { return targets; }
    @Override public boolean isCancelled() { return cancelled; }
    @Override public void setCancelled(boolean value) { cancelled = value; }
    @Override public HandlerList getHandlers() { return HANDLERS; }
    public static HandlerList getHandlerList() { return HANDLERS; }
}
