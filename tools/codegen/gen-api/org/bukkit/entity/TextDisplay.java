package org.bukkit.entity;

public interface TextDisplay extends org.bukkit.entity.Display {
    java.lang.String getText();
    void setText(java.lang.String p0);
    net.kyori.adventure.text.Component text();
    void text(net.kyori.adventure.text.Component p0);
    int getLineWidth();
    void setLineWidth(int p0);
    org.bukkit.Color getBackgroundColor();
    void setBackgroundColor(org.bukkit.Color p0);
    byte getTextOpacity();
    void setTextOpacity(byte p0);
    boolean isShadowed();
    void setShadowed(boolean p0);
    boolean isSeeThrough();
    void setSeeThrough(boolean p0);
    boolean isDefaultBackground();
    void setDefaultBackground(boolean p0);
    org.bukkit.entity.TextDisplay.TextAlignment getAlignment();
    void setAlignment(org.bukkit.entity.TextDisplay.TextAlignment p0);
    enum TextAlignment {
        CENTER, LEFT, RIGHT;
    }
}
