package org.bukkit.metadata;

public interface MetadataValue {
    java.lang.Object value();
    int asInt();
    float asFloat();
    double asDouble();
    long asLong();
    short asShort();
    byte asByte();
    boolean asBoolean();
    java.lang.String asString();
    org.bukkit.plugin.Plugin getOwningPlugin();
    void invalidate();
}
