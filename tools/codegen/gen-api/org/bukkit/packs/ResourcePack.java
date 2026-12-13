package org.bukkit.packs;

public interface ResourcePack {
    java.util.UUID getId();
    java.lang.String getUrl();
    java.lang.String getHash();
    java.lang.String getPrompt();
    boolean isRequired();
}
