package org.bukkit.profile;

public interface PlayerProfile extends java.lang.Cloneable, org.bukkit.configuration.serialization.ConfigurationSerializable {
    java.util.UUID getUniqueId();
    java.lang.String getName();
    org.bukkit.profile.PlayerTextures getTextures();
    void setTextures(org.bukkit.profile.PlayerTextures p0);
    boolean isComplete();
    java.util.concurrent.CompletableFuture<? extends org.bukkit.profile.PlayerProfile> update();
    org.bukkit.profile.PlayerProfile clone();
}
