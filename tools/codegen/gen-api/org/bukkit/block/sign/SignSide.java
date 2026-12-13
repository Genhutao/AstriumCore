package org.bukkit.block.sign;

public interface SignSide extends org.bukkit.material.Colorable {
    java.util.List<net.kyori.adventure.text.Component> lines();
    net.kyori.adventure.text.Component line(int p0) throws java.lang.IndexOutOfBoundsException;
    void line(int p0, net.kyori.adventure.text.Component p1) throws java.lang.IndexOutOfBoundsException;
    java.lang.String[] getLines();
    java.lang.String getLine(int p0) throws java.lang.IndexOutOfBoundsException;
    void setLine(int p0, java.lang.String p1) throws java.lang.IndexOutOfBoundsException;
    boolean isGlowingText();
    void setGlowingText(boolean p0);
}
