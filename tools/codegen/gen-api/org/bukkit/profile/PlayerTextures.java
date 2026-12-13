package org.bukkit.profile;

public interface PlayerTextures {
    boolean isEmpty();
    void clear();
    java.net.URL getSkin();
    void setSkin(java.net.URL p0);
    void setSkin(java.net.URL p0, org.bukkit.profile.PlayerTextures.SkinModel p1);
    org.bukkit.profile.PlayerTextures.SkinModel getSkinModel();
    java.net.URL getCape();
    void setCape(java.net.URL p0);
    long getTimestamp();
    boolean isSigned();
    enum SkinModel {
        CLASSIC, SLIM;
    }
}
