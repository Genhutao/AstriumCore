package com.destroystokyo.paper;

public final class ClientOption<T extends java.lang.Object> {
    public static final com.destroystokyo.paper.ClientOption<com.destroystokyo.paper.SkinParts> SKIN_PARTS = null;
    public static final com.destroystokyo.paper.ClientOption<java.lang.Boolean> CHAT_COLORS_ENABLED = null;
    public static final com.destroystokyo.paper.ClientOption<com.destroystokyo.paper.ClientOption.ChatVisibility> CHAT_VISIBILITY = null;
    public static final com.destroystokyo.paper.ClientOption<java.lang.String> LOCALE = null;
    public static final com.destroystokyo.paper.ClientOption<org.bukkit.inventory.MainHand> MAIN_HAND = null;
    public static final com.destroystokyo.paper.ClientOption<java.lang.Integer> VIEW_DISTANCE = null;
    public static final com.destroystokyo.paper.ClientOption<java.lang.Boolean> TEXT_FILTERING_ENABLED = null;
    public static final com.destroystokyo.paper.ClientOption<java.lang.Boolean> ALLOW_SERVER_LISTINGS = null;
    public static final com.destroystokyo.paper.ClientOption<com.destroystokyo.paper.ClientOption.ParticleVisibility> PARTICLE_VISIBILITY = null;
    private final java.lang.Class<T> type = null;
    public ClientOption() throws java.lang.Throwable { throw new UnsupportedOperationException("stub"); }
    public java.lang.Class<T> getType() { throw new UnsupportedOperationException("stub"); }
    public static enum ChatVisibility implements net.kyori.adventure.translation.Translatable {
        FULL, SYSTEM, HIDDEN, UNKNOWN;
        public static final net.kyori.adventure.util.Index<java.lang.String, com.destroystokyo.paper.ClientOption.ChatVisibility> NAMES = null;
        private final java.lang.String translationKey = null;
        public java.lang.String translationKey() { throw new UnsupportedOperationException("stub"); }
    }
    public static enum ParticleVisibility implements net.kyori.adventure.translation.Translatable {
        ALL, DECREASED, MINIMAL;
        public static final net.kyori.adventure.util.Index<java.lang.String, com.destroystokyo.paper.ClientOption.ParticleVisibility> NAMES = null;
        private final java.lang.String translationKey = null;
        public java.lang.String translationKey() { throw new UnsupportedOperationException("stub"); }
    }
}
