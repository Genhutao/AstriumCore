package org.bukkit.entity;

public interface Display extends org.bukkit.entity.Entity {
    org.bukkit.util.Transformation getTransformation();
    void setTransformation(org.bukkit.util.Transformation p0);
    void setTransformationMatrix(org.joml.Matrix4f p0);
    int getInterpolationDuration();
    void setInterpolationDuration(int p0);
    int getTeleportDuration();
    void setTeleportDuration(int p0);
    float getViewRange();
    void setViewRange(float p0);
    float getShadowRadius();
    void setShadowRadius(float p0);
    float getShadowStrength();
    void setShadowStrength(float p0);
    float getDisplayWidth();
    void setDisplayWidth(float p0);
    float getDisplayHeight();
    void setDisplayHeight(float p0);
    int getInterpolationDelay();
    void setInterpolationDelay(int p0);
    org.bukkit.entity.Display.Billboard getBillboard();
    void setBillboard(org.bukkit.entity.Display.Billboard p0);
    org.bukkit.Color getGlowColorOverride();
    void setGlowColorOverride(org.bukkit.Color p0);
    org.bukkit.entity.Display.Brightness getBrightness();
    void setBrightness(org.bukkit.entity.Display.Brightness p0);
    public class Brightness { }
    enum Billboard {
        FIXED, VERTICAL, HORIZONTAL, CENTER;
    }
}
