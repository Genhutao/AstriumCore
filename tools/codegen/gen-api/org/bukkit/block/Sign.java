package org.bukkit.block;

public interface Sign extends org.bukkit.block.TileState, org.bukkit.material.Colorable {
    java.util.List<net.kyori.adventure.text.Component> lines();
    net.kyori.adventure.text.Component line(int p0) throws java.lang.IndexOutOfBoundsException;
    void line(int p0, net.kyori.adventure.text.Component p1) throws java.lang.IndexOutOfBoundsException;
    java.lang.String[] getLines();
    java.lang.String getLine(int p0) throws java.lang.IndexOutOfBoundsException;
    void setLine(int p0, java.lang.String p1) throws java.lang.IndexOutOfBoundsException;
    boolean isEditable();
    void setEditable(boolean p0);
    boolean isWaxed();
    void setWaxed(boolean p0);
    boolean isGlowingText();
    void setGlowingText(boolean p0);
    org.bukkit.DyeColor getColor();
    void setColor(org.bukkit.DyeColor p0);
    org.bukkit.block.sign.SignSide getSide(org.bukkit.block.sign.Side p0);
    org.bukkit.block.sign.SignSide getTargetSide(org.bukkit.entity.Player p0);
    org.bukkit.entity.Player getAllowedEditor();
    java.util.UUID getAllowedEditorUniqueId();
    void setAllowedEditorUniqueId(java.util.UUID p0);
    default org.bukkit.block.sign.Side getInteractableSideFor(org.bukkit.entity.Entity p0) { throw new UnsupportedOperationException("stub"); }
    default org.bukkit.block.sign.Side getInteractableSideFor(io.papermc.paper.math.Position p0) { throw new UnsupportedOperationException("stub"); }
    org.bukkit.block.sign.Side getInteractableSideFor(double p0, double p1);
}
