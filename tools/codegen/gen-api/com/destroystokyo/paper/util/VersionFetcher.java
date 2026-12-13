package com.destroystokyo.paper.util;

public interface VersionFetcher {
    long getCacheTime();
    net.kyori.adventure.text.Component getVersionMessage();
    default net.kyori.adventure.text.Component getVersionMessage(java.lang.String p0) { throw new UnsupportedOperationException("stub"); }
    public class DummyVersionFetcher { }
}
