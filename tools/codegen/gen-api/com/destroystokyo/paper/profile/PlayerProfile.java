package com.destroystokyo.paper.profile;

public interface PlayerProfile extends org.bukkit.profile.PlayerProfile, net.kyori.adventure.text.object.PlayerHeadObjectContents.SkinSource {
    java.lang.String getName();
    java.lang.String setName(java.lang.String p0);
    java.util.UUID getId();
    java.util.UUID setId(java.util.UUID p0);
    org.bukkit.profile.PlayerTextures getTextures();
    void setTextures(org.bukkit.profile.PlayerTextures p0);
    java.util.Set<com.destroystokyo.paper.profile.ProfileProperty> getProperties();
    boolean hasProperty(java.lang.String p0);
    void setProperty(com.destroystokyo.paper.profile.ProfileProperty p0);
    void setProperties(java.util.Collection<com.destroystokyo.paper.profile.ProfileProperty> p0);
    boolean removeProperty(java.lang.String p0);
    default boolean removeProperty(com.destroystokyo.paper.profile.ProfileProperty p0) { throw new UnsupportedOperationException("stub"); }
    default boolean removeProperties(java.util.Collection<com.destroystokyo.paper.profile.ProfileProperty> p0) { throw new UnsupportedOperationException("stub"); }
    void clearProperties();
    boolean isComplete();
    boolean completeFromCache();
    boolean completeFromCache(boolean p0);
    boolean completeFromCache(boolean p0, boolean p1);
    default boolean complete() { throw new UnsupportedOperationException("stub"); }
    boolean complete(boolean p0);
    boolean complete(boolean p0, boolean p1);
    java.util.concurrent.CompletableFuture<com.destroystokyo.paper.profile.PlayerProfile> update();
    default boolean hasTextures() { throw new UnsupportedOperationException("stub"); }
    com.destroystokyo.paper.profile.PlayerProfile clone();
    default void applySkinToPlayerHeadContents(net.kyori.adventure.text.object.PlayerHeadObjectContents.Builder p0) { throw new UnsupportedOperationException("stub"); }
}
