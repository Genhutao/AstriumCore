package org.bukkit.event.player;

import org.bukkit.entity.Entity;
import org.bukkit.entity.FishHook;
import org.bukkit.entity.Player;
import org.bukkit.event.Cancellable;
import org.bukkit.event.HandlerList;
import org.bukkit.inventory.EquipmentSlot;

/** The caught item is mutable and private until all listeners have accepted the catch. */
public class PlayerFishEvent extends PlayerEvent implements Cancellable {
    public enum State { FISHING, CAUGHT_FISH, CAUGHT_ENTITY, IN_GROUND, FAILED_ATTEMPT, REEL_IN, BITE, LURED }

    private static final HandlerList HANDLERS = new HandlerList();
    private final Entity caught;
    private final FishHook hook;
    private final EquipmentSlot hand;
    private final State state;
    private int experience;
    private boolean cancelled;

    public PlayerFishEvent(Player player, Entity caught, FishHook hook, EquipmentSlot hand, State state) {
        super(player);
        this.caught = caught;
        this.hook = hook;
        this.hand = hand;
        this.state = state;
    }

    public PlayerFishEvent(Player player, Entity caught, FishHook hook, State state) {
        this(player, caught, hook, null, state);
    }

    public Entity getCaught() { return caught; }
    public FishHook getHook() { return hook; }
    public EquipmentSlot getHand() { return hand; }
    public State getState() { return state; }
    public int getExpToDrop() { return experience; }
    public void setExpToDrop(int value) { experience = value; }
    @Override public boolean isCancelled() { return cancelled; }
    @Override public void setCancelled(boolean value) { cancelled = value; }
    @Override public HandlerList getHandlers() { return HANDLERS; }
    public static HandlerList getHandlerList() { return HANDLERS; }
}
