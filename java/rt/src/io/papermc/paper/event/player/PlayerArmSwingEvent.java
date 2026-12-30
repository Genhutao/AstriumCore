package io.papermc.paper.event.player;

import org.bukkit.entity.Player;
import org.bukkit.event.HandlerList;
import org.bukkit.event.player.PlayerAnimationEvent;
import org.bukkit.event.player.PlayerAnimationType;
import org.bukkit.inventory.EquipmentSlot;

/** Both listener types share PlayerAnimationEvent's registration list. */
public class PlayerArmSwingEvent extends PlayerAnimationEvent {
    private final EquipmentSlot hand;

    public PlayerArmSwingEvent(Player player, EquipmentSlot hand) {
        super(player, hand == EquipmentSlot.HAND ? PlayerAnimationType.ARM_SWING : PlayerAnimationType.OFF_ARM_SWING);
        this.hand = hand;
    }

    public EquipmentSlot getHand() { return hand; }
    public static HandlerList getHandlerList() { return PlayerAnimationEvent.getHandlerList(); }
}
