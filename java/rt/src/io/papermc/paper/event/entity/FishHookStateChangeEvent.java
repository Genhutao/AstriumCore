package io.papermc.paper.event.entity;

import org.bukkit.entity.FishHook;
import org.bukkit.event.HandlerList;
import org.bukkit.event.entity.EntityEvent;

/** The old state is still readable from the entity during dispatch. */
public final class FishHookStateChangeEvent extends EntityEvent {
    private static final HandlerList HANDLERS = new HandlerList();
    private final FishHook.HookState next;
    public FishHookStateChangeEvent(FishHook hook, FishHook.HookState newState) {
        super(hook);
        this.next = newState;
    }
    public FishHook.HookState getNewHookState() { return next; }
    @Override public FishHook getEntity() { return (FishHook) super.getEntity(); }
    @Override public HandlerList getHandlers() { return HANDLERS; }
    public static HandlerList getHandlerList() { return HANDLERS; }
}
