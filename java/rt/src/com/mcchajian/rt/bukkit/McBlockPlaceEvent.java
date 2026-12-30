package com.mcchajian.rt.bukkit;

import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.BlockState;
import org.bukkit.entity.Player;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.inventory.ItemStack;

/**
 * P1-14：网络放块（serverbound {@code use_item_on 0x3F}）派发的<b>真实</b>
 * {@link BlockPlaceEvent} 子类。
 *
 * <p><b>为什么需要子类</b>：网络放块的时序与 {@code Block.setType} 不同 ——
 * 连接线程先写 store（C++ 权威段）并广播 Block Update，Java tick 线程随后从事件环
 * 消费 {@code EV_BLOCK_PLACE(type=4)} 才派发事件。因此构造事件时
 * {@code placedBlock.getState()} 读到的已经是"放置后"的 state，而真实 Bukkit 的
 * {@link BlockPlaceEvent#getBlockReplacedState()} 语义是"<b>放置前</b>的快照"。
 * 本类在构造器里接收 C++ 事件记录携带的真实前值（{@code reserved} 低 16 位）并
 * 覆盖 {@link #getBlockReplacedState()}，因此插件读到的 replacedState 是<b>真实前值</b>，
 * 与取消后世界保持的状态逐值一致（不是事后补读）。
 *
 * <p><b>追加字段</b>（C++ {@code EV_BLOCK_PLACE} 记录里携带，append-only）：
 * <ul>
 *   <li>{@link #getEntityId()} —— 放块的玩家网络实体 id（i32；-1 = 未知，不伪造）；</li>
 *   <li>{@link #getItemRegistryId()} —— 触发放置的主手物品网络 registry id（-1 = 未知）；</li>
 *   <li>{@link #getPlacedFace()} —— 放置面 {@link BlockFace}（C++ 侧 Direction 0..5）；</li>
 *   <li>{@link #getPlacedStateId()} / {@link #getReplacedStateId()} —— 放置后/放置前 state。</li>
 * </ul>
 *
 * <p>基类字段（{@link #getBlockPlaced()}、{@link #getBlockAgainst()}、
 * {@link #getPlayer()}、{@link #getItemInHand()}）全部是真实值：against 由放置面反推
 * 命中方块，itemInHand 由"扣 1 后剩余数量 + 1"还原为放置前的真实数量。
 *
 * <p>取消语义：插件 {@code setCancelled(true)} 后由 {@code Bootstrap} 走 A-7
 * {@code NativeBridge.storeApplySilent} 把权威 store 回滚成 replacedState；连接线程的
 * 观察记录随后向所有在线玩家补发 Block Update(replacedState) 并把已扣的 1 个物品退还。
 */
public final class McBlockPlaceEvent extends BlockPlaceEvent {

    /** 放置前状态快照（真实值，来自 C++ 事件记录的 reserved 字段）。 */
    private final BlockState replacedSnapshot;
    private final int entityId;
    private final int itemRegistryId;
    private final int placedFaceOrdinal;
    private final int placedStateId;
    private final int replacedStateId;

    /**
     * @param placedBlock       被放置的方块（世界坐标，读 store 即放置后 state）
     * @param against           放置所依附的方块（由放置面反推的命中方块）
     * @param player            触发放置的玩家句柄（可 {@code null}）
     * @param itemInHand        被放置的物品堆（放置前数量；{@code null} = 无物品上下文）
     * @param replacedSnapshot  放置前状态快照（真实前值；{@code null} = 无上下文）
     * @param entityId          玩家网络实体 id（-1 = 未知）
     * @param itemRegistryId    主手物品网络 registry id（-1 = 未知）
     * @param placedFaceOrdinal C++ 侧 Direction 序（0=DOWN 1=UP 2=NORTH 3=SOUTH 4=WEST 5=EAST）
     * @param placedStateId     放置后注册表 state
     * @param replacedStateId   放置前注册表 state
     */
    public McBlockPlaceEvent(final Block placedBlock, final Block against,
                             final Player player, final ItemStack itemInHand,
                             final BlockState replacedSnapshot, final int entityId,
                             final int itemRegistryId, final int placedFaceOrdinal,
                             final int placedStateId, final int replacedStateId) {
        this(placedBlock, against, player, itemInHand, replacedSnapshot, entityId, itemRegistryId,
                placedFaceOrdinal, placedStateId, replacedStateId, org.bukkit.inventory.EquipmentSlot.HAND);
    }

    public McBlockPlaceEvent(final Block placedBlock, final Block against,
                             final Player player, final ItemStack itemInHand,
                             final BlockState replacedSnapshot, final int entityId,
                             final int itemRegistryId, final int placedFaceOrdinal,
                             final int placedStateId, final int replacedStateId,
                             final org.bukkit.inventory.EquipmentSlot hand) {
        super(placedBlock, replacedSnapshot == null && placedBlock != null ? placedBlock.getState() : replacedSnapshot,
                against, itemInHand, player, true, hand);
        this.replacedSnapshot = replacedSnapshot;
        this.entityId = entityId;
        this.itemRegistryId = itemRegistryId;
        this.placedFaceOrdinal = placedFaceOrdinal;
        this.placedStateId = placedStateId;
        this.replacedStateId = replacedStateId;
    }

    /**
     * 放置前的方块状态（真实快照）。
     *
     * <p>覆盖基类实现：基类构造器在"store 已写入新 state"之后才执行，它抓到的
     * {@code placedBlock.getState()} 是放置后状态；网络放块的真实前值只能来自 C++ 事件
     * 记录。{@code replacedSnapshot == null}（无上下文）时退回基类值（不伪造）。
     */
    @Override
    public BlockState getBlockReplacedState() {
        return (replacedSnapshot != null) ? replacedSnapshot
                : super.getBlockReplacedState();
    }

    /** 放块的玩家网络实体 id（i32；-1 = 未知）。 */
    public int getEntityId() {
        return entityId;
    }

    /** 触发放置的主手物品网络 registry id（-1 = 该 Material 无 item 形态/未知）。 */
    public int getItemRegistryId() {
        return itemRegistryId;
    }

    /** 放置面（{@code null} = C++ 侧 face 无效/未知，不伪造方向）。 */
    public BlockFace getPlacedFace() {
        switch (placedFaceOrdinal) {
            case 0:
                return BlockFace.DOWN;
            case 1:
                return BlockFace.UP;
            case 2:
                return BlockFace.NORTH;
            case 3:
                return BlockFace.SOUTH;
            case 4:
                return BlockFace.WEST;
            case 5:
                return BlockFace.EAST;
            default:
                return null;
        }
    }

    /** C++ 侧 Direction.get3DDataValue() 原值（0..5；-1 = 未知）。 */
    public int getPlacedFaceOrdinal() {
        return placedFaceOrdinal;
    }

    /** 放置后的注册表 state（= 本次写入的 state）。 */
    public int getPlacedStateId() {
        return placedStateId;
    }

    /** 放置前的注册表 state（= 取消回滚会恢复到的 state）。 */
    public int getReplacedStateId() {
        return replacedStateId;
    }
}
