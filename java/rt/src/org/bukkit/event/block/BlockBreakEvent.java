package org.bukkit.event.block;

import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.bukkit.event.Cancellable;

/**
 * 方块被破坏事件。v1 允许 {@link #getPlayer()} 返回 {@code null}
 * （C++ {@code EV_BLOCK} 没有玩家上下文）。
 */
public class BlockBreakEvent extends BlockEvent implements Cancellable {
    /** 是否掉落物品（真实 Bukkit 默认 true）。 */
    private boolean dropItems = true;
    /** 破坏方块掉落的经验（真实 Bukkit 默认 0）。 */
    private int expToDrop = 0;


    private final Player player;

    public BlockBreakEvent(Block block, Player player) {
        super(block);
        this.player = player;
    }

    /** 触发破坏的玩家；v1 可能为 {@code null}。 */
    public Player getPlayer() {
        return player;
    }







    // ==== 以下为 B1（task-114）补齐的 API 面：由 paper-api javap 对比生成，只增不改 ====
    public  void setDropItems(boolean p0) {
        this.dropItems = p0;
    }
    public  boolean isDropItems() {
        return dropItems;
    }
    public  int getExpToDrop() {
        return expToDrop;
    }
    public  void setExpToDrop(int p0) {
        this.expToDrop = p0;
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
