package org.bukkit.block.banner;

public interface PatternType extends org.bukkit.util.OldEnum<org.bukkit.block.banner.PatternType>, org.bukkit.Keyed {
    org.bukkit.block.banner.PatternType BASE = null;
    org.bukkit.block.banner.PatternType BORDER = null;
    org.bukkit.block.banner.PatternType BRICKS = null;
    org.bukkit.block.banner.PatternType CIRCLE = null;
    org.bukkit.block.banner.PatternType CREEPER = null;
    org.bukkit.block.banner.PatternType CROSS = null;
    org.bukkit.block.banner.PatternType CURLY_BORDER = null;
    org.bukkit.block.banner.PatternType DIAGONAL_LEFT = null;
    org.bukkit.block.banner.PatternType DIAGONAL_RIGHT = null;
    org.bukkit.block.banner.PatternType DIAGONAL_UP_LEFT = null;
    org.bukkit.block.banner.PatternType DIAGONAL_UP_RIGHT = null;
    org.bukkit.block.banner.PatternType FLOW = null;
    org.bukkit.block.banner.PatternType FLOWER = null;
    org.bukkit.block.banner.PatternType GLOBE = null;
    org.bukkit.block.banner.PatternType GRADIENT = null;
    org.bukkit.block.banner.PatternType GRADIENT_UP = null;
    org.bukkit.block.banner.PatternType GUSTER = null;
    org.bukkit.block.banner.PatternType HALF_HORIZONTAL = null;
    org.bukkit.block.banner.PatternType HALF_HORIZONTAL_BOTTOM = null;
    org.bukkit.block.banner.PatternType HALF_VERTICAL = null;
    org.bukkit.block.banner.PatternType HALF_VERTICAL_RIGHT = null;
    org.bukkit.block.banner.PatternType MOJANG = null;
    org.bukkit.block.banner.PatternType PIGLIN = null;
    org.bukkit.block.banner.PatternType RHOMBUS = null;
    org.bukkit.block.banner.PatternType SKULL = null;
    org.bukkit.block.banner.PatternType SMALL_STRIPES = null;
    org.bukkit.block.banner.PatternType SQUARE_BOTTOM_LEFT = null;
    org.bukkit.block.banner.PatternType SQUARE_BOTTOM_RIGHT = null;
    org.bukkit.block.banner.PatternType SQUARE_TOP_LEFT = null;
    org.bukkit.block.banner.PatternType SQUARE_TOP_RIGHT = null;
    org.bukkit.block.banner.PatternType STRAIGHT_CROSS = null;
    org.bukkit.block.banner.PatternType STRIPE_BOTTOM = null;
    org.bukkit.block.banner.PatternType STRIPE_CENTER = null;
    org.bukkit.block.banner.PatternType STRIPE_DOWNLEFT = null;
    org.bukkit.block.banner.PatternType STRIPE_DOWNRIGHT = null;
    org.bukkit.block.banner.PatternType STRIPE_LEFT = null;
    org.bukkit.block.banner.PatternType STRIPE_MIDDLE = null;
    org.bukkit.block.banner.PatternType STRIPE_RIGHT = null;
    org.bukkit.block.banner.PatternType STRIPE_TOP = null;
    org.bukkit.block.banner.PatternType TRIANGLE_BOTTOM = null;
    org.bukkit.block.banner.PatternType TRIANGLE_TOP = null;
    org.bukkit.block.banner.PatternType TRIANGLES_BOTTOM = null;
    org.bukkit.block.banner.PatternType TRIANGLES_TOP = null;
    default net.kyori.adventure.key.Key key() { throw new UnsupportedOperationException("stub"); }
    org.bukkit.NamespacedKey getKey();
    java.lang.String getIdentifier();
    static org.bukkit.block.banner.PatternType getByIdentifier(java.lang.String p0) { throw new UnsupportedOperationException("stub"); }
    static org.bukkit.block.banner.PatternType getType(java.lang.String p0) { throw new UnsupportedOperationException("stub"); }
    static org.bukkit.block.banner.PatternType valueOf(java.lang.String p0) { throw new UnsupportedOperationException("stub"); }
    static org.bukkit.block.banner.PatternType[] values() { throw new UnsupportedOperationException("stub"); }
}
