package org.bukkit.event.block;

import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.bukkit.event.Cancellable;

/**
 * 方块被放置事件（契约：{@code docs/contracts/bukkit-event-subset-v3.md}）。
 *
 * <p>手写真实类：{@code extends BlockEvent implements Cancellable}。构造器与
 * getter 对齐真实 Bukkit 子集；取消标志由 {@link org.bukkit.event.Event} 基类实现。
 *
 * <p>{@link #getItemInHand()} 自「玩家背包/物品系统」起是真实实现：事件携带真实
 * {@link org.bukkit.inventory.ItemStack}（显式构造参数或玩家主手实时读取）。
 */
public class BlockPlaceEvent extends BlockEvent implements Cancellable {
    /** 是否允许建造（真实 Bukkit：能放置即 true）。 */
    protected boolean canBuild;
    protected volatile boolean cancelled;
    protected org.bukkit.inventory.EquipmentSlot hand;


    private final Block placedBlock;
    protected Block placedAgainst;
    protected Player player;
    /**
     * 被替换前的方块状态快照（P0-03：真实实现）。
     *
     * <p>语义来源：CraftBukkit 的 {@code BlockPlaceEvent} 在<b>构造事件时</b>就抓取
     * "被替换方块"的状态快照（放置写世界之前），{@link #getBlockReplacedState()} 返回它。
     * 本类同一时序：构造器里 {@code placedBlock.getState()} 读到的仍是放置前的世界 state
     * （{@code McBlock.setType} 先派发事件、后写世界），所以这是<b>真实前值</b>，不是事后补读。
     *
     * <p>成本：每次合成事件 1 次 store 读（≈10 ns）+ 1 个小对象分配。这与 CraftBukkit
     * 的行为一致（它也 eager 建 {@code replacedBlockState}），且相对事件派发本身可忽略。
     */
    protected org.bukkit.block.BlockState replacedBlockState;
    /**
     * 被放置的物品（真实 ItemStack；{@code null} = 事件构造时未提供，此时
     * {@link #getItemInHand()} 从玩家主手实时读取）。
     */
    protected org.bukkit.inventory.ItemStack itemInHand;

    /**
     * @param placedBlock  被放置的方块
     * @param against      放置所依附的方块
     * @param player       触发放置的玩家（可能为 {@code null}）
     */
    public BlockPlaceEvent(Block placedBlock, Block against, Player player) {
        this(placedBlock, against, player, null);
    }

    /**
     * 带"被放置物品"的构造器（真实 Bukkit 语义：事件携带触发放置的物品堆）。
     *
     * @param placedBlock 被放置的方块
     * @param against     放置所依附的方块
     * @param player      触发放置的玩家（可能为 {@code null}）
     * @param itemInHand  被放置的物品（{@code null} = 由 {@link #getItemInHand()} 从玩家主手读取）
     */
    public BlockPlaceEvent(Block placedBlock, Block against, Player player,
                           org.bukkit.inventory.ItemStack itemInHand) {
        this(placedBlock, placedBlock == null ? null : placedBlock.getState(), against,
                itemInHand, player, true, org.bukkit.inventory.EquipmentSlot.HAND);
    }

    public BlockPlaceEvent(Block placedBlock, org.bukkit.block.BlockState previous, Block against,
                           org.bukkit.inventory.ItemStack item, Player player, boolean canBuild) {
        this(placedBlock, previous, against, item, player, canBuild, org.bukkit.inventory.EquipmentSlot.HAND);
    }

    public BlockPlaceEvent(Block placedBlock, org.bukkit.block.BlockState previous, Block against,
                           org.bukkit.inventory.ItemStack item, Player player, boolean canBuild,
                           org.bukkit.inventory.EquipmentSlot hand) {
        super(placedBlock);
        this.placedBlock = placedBlock;
        this.placedAgainst = against;
        this.player = player;
        this.itemInHand = item;
        this.replacedBlockState = previous;
        this.canBuild = canBuild;
        this.hand = hand;
    }

    @Override public boolean isCancelled() { return cancelled; }
    @Override public void setCancelled(boolean value) { cancelled = value; }

    /** 被放置的方块。 */
    public Block getBlockPlaced() {
        return placedBlock;
    }

    /** 放置所依附的方块。 */
    public Block getBlockAgainst() {
        return placedAgainst;
    }

    /** 触发放置的玩家；运行时可能为 {@code null}。 */
    public Player getPlayer() {
        return player;
    }







    // ==== 以下为 B1（task-114）补齐的 API 面：由 paper-api javap 对比生成，只增不改 ====
    /**
     * 被放置的物品堆（真实 {@link org.bukkit.inventory.ItemStack}）。
     *
     * <p>语义：构造时显式提供了物品 → 返回该堆；否则（Java 侧 {@code Block.setType}
     * 合成的事件）从玩家主手实时读取 {@code player.getInventory().getItemInMainHand()}。
     * 两者皆无（玩家为 null）→ {@code null}（真实无物品上下文，不编造）。
     */
    public  org.bukkit.inventory.ItemStack getItemInHand() {
        if (this.itemInHand != null) {
            return this.itemInHand;
        }
        return (this.player == null)
                ? null
                : this.player.getInventory().getItemInMainHand();
    }
    /**
     * P0-03：被<b>替换前</b>的方块状态快照（真实值）。
     *
     * <p>语义：CraftBukkit 在构造事件时抓取放置前状态，本类在同一时序抓取
     * （{@link #BlockPlaceEvent(Block, Block, Player, org.bukkit.inventory.ItemStack)} 构造器里
     * {@code placedBlock.getState()}），因此返回的是<b>写世界之前的真实 state</b>。
     * 事件被取消（{@code isCancelled()}）时世界保持该状态不变，两者可直接对照。
     *
     * <p>真实实现类：{@code com.mcchajian.rt.bukkit.McBlockState}（持 stateId +
     * world/xyz；{@code getType()} 由此反查注册表）。
     *
     * @return 放置前状态快照；{@code placedBlock == null} 时为 {@code null}（真实无上下文）
     */
    public  org.bukkit.block.BlockState getBlockReplacedState() {
        return this.replacedBlockState;
    }
    public  boolean canBuild() {
        return canBuild;
    }
    public  void setBuild(boolean p0) {
        this.canBuild = p0;
    }
    public  org.bukkit.inventory.EquipmentSlot getHand() {
        return hand;
    }
    private static final org.bukkit.event.HandlerList HANDLERS =
            new org.bukkit.event.HandlerList();

    /** 本事件的真实 HandlerList（真实 Bukkit：每个事件类一个静态单例）。 */
    public org.bukkit.event.HandlerList getHandlers() {
        return HANDLERS;
    }

    /** 静态入口（插件管理器按"注册类"取列表；真实 Bukkit 同签名同语义）。 */
    public static org.bukkit.event.HandlerList getHandlerList() {
        return HANDLERS;
    }
}
