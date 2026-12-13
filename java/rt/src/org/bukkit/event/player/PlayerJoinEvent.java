package org.bukkit.event.player;

public class PlayerJoinEvent extends org.bukkit.event.Event {
    /** 入服消息（String 形式；未设置时为 null）。 */
    private String joinMessage;
    /** 入服消息（Adventure Component 形式；未设置时为 null）。 */
    private net.kyori.adventure.text.Component joinMessageComponent;

    private final org.bukkit.entity.Player player;
    public PlayerJoinEvent(org.bukkit.entity.Player player) { super(); this.player = player; }
    /**
     * 真实 Paper 构造器 {@code (Player, Component)}（javap 实测）。
     *
     * <p>生成壳没有它，插件按真实 Paper API 编译后构造 JoinEvent 会
     * {@code NoSuchMethodError}；此处补齐，joinMessage() 返回构造时消息。
     */
    public PlayerJoinEvent(org.bukkit.entity.Player player,
                           net.kyori.adventure.text.Component joinMessage) {
        super();
        this.player = player;
        this.joinMessageComponent = joinMessage;
    }
    /** 真实 Paper 构造器 {@code (Player, String)}（legacy 重载，javap 实测）。 */
    public PlayerJoinEvent(org.bukkit.entity.Player player, java.lang.String joinMessage) {
        super();
        this.player = player;
        this.joinMessage = joinMessage;
    }
    public org.bukkit.entity.Player getPlayer() { return player; }







    // ==== 以下为 B1（task-114）补齐的 API 面：由 paper-api javap 对比生成，只增不改 ====
    public  net.kyori.adventure.text.Component joinMessage() {
        if (joinMessageComponent != null) {
            return joinMessageComponent;
        }
        if (joinMessage != null) {
            return net.kyori.adventure.text.Component.text(joinMessage);
        }
        throw new UnsupportedOperationException(
                "not implemented: PlayerJoinEvent.joinMessage"
                        + "（缺入服消息：宿主以简化构造器合成事件，未携带消息）");
    }
    public  void joinMessage(net.kyori.adventure.text.Component p0) {
        this.joinMessageComponent = p0;
    }
    public  java.lang.String getJoinMessage() {
        if (joinMessage != null) {
            return joinMessage;
        }
        if (joinMessageComponent != null) {
            return net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer
                    .legacySection().serialize(joinMessageComponent);
        }
        throw new UnsupportedOperationException(
                "not implemented: PlayerJoinEvent.getJoinMessage"
                        + "（缺入服消息：宿主以简化构造器合成事件，未携带消息）");
    }
    public  void setJoinMessage(java.lang.String p0) {
        this.joinMessage = p0;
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
