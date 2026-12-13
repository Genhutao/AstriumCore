package net.minecraftforge.event.entity.player;

import net.minecraftforge.event.entity.EntityEvent;

/**
 * 玩家事件基类（真实 Forge 类名 {@code net.minecraftforge.event.entity.player.PlayerEvent}）。
 *
 * <p>真实 Forge 的 {@code getEntity()} 返回 {@code Player}、{@code getUsername()} 返回
 * GameProfile 名。本实现无 NMS 影子类，{@code getEntity()} 以 {@code Object} 承载真实
 * {@code McPlayer}；{@code getUsername()} 是真实数据（连接真实玩家名）。</p>
 */
public class PlayerEvent extends EntityEvent {

    private final Object player;
    private final String username;

    public PlayerEvent(final Object player) {
        this(player, nameOf(player));
    }

    public PlayerEvent(final Object player, final String username) {
        super(player, username);
        this.player = player;
        this.username = (username != null) ? username : nameOf(player);
    }

    @Override
    public Object getEntity() {
        return player;
    }

    /** 真实 Forge 同签名：事件玩家的用户名（连接的真实玩家名）。 */
    public String getUsername() {
        return username;
    }

    @Override
    public String toString() {
        return getClass().getSimpleName() + "{player=" + username + "}";
    }

    /** 玩家进入 PLAY（真实 Forge：{@code PlayerLoggedInEvent}）。 */
    public static class PlayerLoggedInEvent extends PlayerEvent {

        public PlayerLoggedInEvent(final Object player) {
            super(player);
        }

        public PlayerLoggedInEvent(final Object player, final String username) {
            super(player, username);
        }
    }

    /** 玩家断线（真实 Forge：{@code PlayerLoggedOutEvent}）。 */
    public static class PlayerLoggedOutEvent extends PlayerEvent {

        public PlayerLoggedOutEvent(final Object player) {
            super(player);
        }

        public PlayerLoggedOutEvent(final Object player, final String username) {
            super(player, username);
        }
    }

    /** 玩家重生（真实 Forge：{@code PlayerRespawnEvent}；构造器携带"是否末影珍珠重生"）。 */
    public static class PlayerRespawnEvent extends PlayerEvent {

        private final boolean enderPearl;

        public PlayerRespawnEvent(final Object player) {
            this(player, nameOf(player), false);
        }

        public PlayerRespawnEvent(final Object player, final String username, final boolean enderPearl) {
            super(player, username);
            this.enderPearl = enderPearl;
        }

        /** 真实 Forge 同语义：本次重生是否由末影珍珠触发。 */
        public boolean isEnderPearlSpawn() {
            return enderPearl;
        }

        @Override
        public String toString() {
            return super.toString() + "{enderPearl=" + enderPearl + "}";
        }
    }

    private static String nameOf(final Object player) {
        if (player instanceof org.bukkit.entity.Player) {
            final String name = ((org.bukkit.entity.Player) player).getName();
            return (name != null) ? name : "unknown";
        }
        return (player != null) ? String.valueOf(player) : "unknown";
    }
}
