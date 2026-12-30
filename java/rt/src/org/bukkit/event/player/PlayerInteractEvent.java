package org.bukkit.event.player;

import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.entity.Player;
import org.bukkit.event.Cancellable;
import org.bukkit.event.Event;
import org.bukkit.event.HandlerList;
import org.bukkit.event.block.Action;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.util.Vector;

/**
 * 玩家与方块交互事件（真实 Paper API {@code PlayerInteractEvent}，签名逐字来自
 * {@code javap}）。
 *
 * <p>事件源（真实网络输入）：C++ 把 serverbound 的 {@code Use Item On(0x3F)} /
 * {@code Player Action STOP_DESTROY_BLOCK} 映射成桥事件（{@code EV_BLOCK_PLACE} /
 * {@code EV_BLOCK2}）；Java tick 线程在派发 {@code BlockPlaceEvent}/{@code BlockBreakEvent}
 * <b>之前</b>先派发本事件（右键方块 → {@code RIGHT_CLICK_BLOCK}，破坏方块 →
 * {@code LEFT_CLICK_BLOCK}），坐标/方块/玩家身份全部来自真实事件记录。
 *
 * <p>取消语义（真实 Bukkit）：{@link #setCancelled(boolean)} 等价于
 * {@link #setUseInteractedBlock(Result)} + {@link #setUseItemInHand(Result)} 都设成
 * {@code DENY}；宿主据此跳过后续 BlockPlace/BlockBreak 的副作用（由调用方检查）。
 */
public class PlayerInteractEvent extends PlayerEvent implements Cancellable {

    private static final HandlerList HANDLERS = new HandlerList();

    private final Action action;
    private final ItemStack item;
    private final Block blockClicked;
    private final BlockFace blockFace;
    private final EquipmentSlot hand;
    private final Vector clickedPosition;
    private Event.Result useItemInHand = Event.Result.DEFAULT;
    private Event.Result useClickedBlock = Event.Result.DEFAULT;

    public PlayerInteractEvent(final Player player, final Action action, final ItemStack item,
                               final Block clickedBlock, final BlockFace clickedFace) {
        this(player, action, item, clickedBlock, clickedFace, EquipmentSlot.HAND, null);
    }

    public PlayerInteractEvent(final Player player, final Action action, final ItemStack item,
                               final Block clickedBlock, final BlockFace clickedFace,
                               final EquipmentSlot hand) {
        this(player, action, item, clickedBlock, clickedFace, hand, null);
    }

    public PlayerInteractEvent(final Player player, final Action action, final ItemStack item,
                               final Block clickedBlock, final BlockFace clickedFace,
                               final EquipmentSlot hand, final Vector clickedPosition) {
        super(player);
        this.action = action;
        this.item = item;
        this.blockClicked = clickedBlock;
        this.blockFace = clickedFace;
        this.hand = hand;
        this.useClickedBlock = clickedBlock == null ? Result.DENY : Result.ALLOW;
        this.clickedPosition = clickedPosition;
    }

    /** 交互动作。 */
    public Action getAction() {
        return action;
    }

    @Override
    public boolean isCancelled() {
        // Bukkit's deprecated cancel flag tracks block use alone. Air clicks start
        // denied for blocks while the item remains independently usable.
        return useInteractedBlock() == Result.DENY;
    }

    /**
     * 取消本交互（真实 Bukkit：同时 DENY 物品与被点击方块）。
     */
    @Override
    public void setCancelled(final boolean cancel) {
        if (cancel) {
            setUseItemInHand(Event.Result.DENY);
            setUseInteractedBlock(Event.Result.DENY);
        } else {
            if (useItemInHand() == Result.DENY) setUseItemInHand(Result.DEFAULT);
            if (useInteractedBlock() == Result.DENY) setUseInteractedBlock(Result.DEFAULT);
        }
    }

    /** 交互用的物品（主手；无物品 = null）。 */
    public ItemStack getItem() {
        return item;
    }

    /** 交互物品的 Material（无物品 = AIR，真实 Bukkit 语义）。 */
    public Material getMaterial() {
        return (item != null) ? item.getType() : Material.AIR;
    }

    /** 是否有被点击方块（右键 air = false）。 */
    public boolean hasBlock() {
        return blockClicked != null;
    }

    /** 是否手持物品。 */
    public boolean hasItem() {
        return item != null && item.getType() != Material.AIR;
    }

    /** 手持物品是否是可放置方块（真实 Bukkit：{@code item.getType().isBlock()}）。 */
    public boolean isBlockInHand() {
        return hasItem() && item.getType().isBlock();
    }

    /** 被点击方块（右键 air = null）。 */
    public Block getClickedBlock() {
        return blockClicked;
    }

    /** 被点击的面。 */
    public BlockFace getBlockFace() {
        return blockFace;
    }

    /** 交互手（真实 Paper 1.20.6+）。 */
    public EquipmentSlot getHand() {
        return hand;
    }

    /** 精确点击位置（方块局部坐标 0..1）；未知 = null。 */
    public Vector getClickedPosition() {
        return clickedPosition;
    }

    /** 交互点世界坐标（被点击方块 + clickedPosition）；无方块 = null。 */
    public Location getInteractionPoint() {
        if (blockClicked == null) {
            return null;
        }
        final double dx = (clickedPosition != null) ? clickedPosition.getX() : 0.0d;
        final double dy = (clickedPosition != null) ? clickedPosition.getY() : 0.0d;
        final double dz = (clickedPosition != null) ? clickedPosition.getZ() : 0.0d;
        return new Location(blockClicked.getWorld(),
                blockClicked.getX() + dx, blockClicked.getY() + dy,
                blockClicked.getZ() + dz);
    }

    /** 被点击方块的使用结果（DEFAULT/ALLOW/DENY）。 */
    public Event.Result useInteractedBlock() {
        return useClickedBlock;
    }

    /** 设置被点击方块的使用结果。 */
    public void setUseInteractedBlock(final Event.Result result) {
        if (result == null) {
            throw new IllegalArgumentException("result cannot be null");
        }
        this.useClickedBlock = result;
    }

    /** 物品的使用结果（DEFAULT/ALLOW/DENY）。 */
    public Event.Result useItemInHand() {
        return useItemInHand;
    }

    /** 设置物品的使用结果。 */
    public void setUseItemInHand(final Event.Result result) {
        if (result == null) {
            throw new IllegalArgumentException("result cannot be null");
        }
        this.useItemInHand = result;
    }

    /** 本事件的真实 HandlerList。 */
    public HandlerList getHandlers() {
        return HANDLERS;
    }

    /** 静态入口。 */
    public static HandlerList getHandlerList() {
        return HANDLERS;
    }
}
