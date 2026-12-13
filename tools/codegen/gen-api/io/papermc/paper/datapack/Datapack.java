package io.papermc.paper.datapack;

public interface Datapack extends io.papermc.paper.datapack.DiscoveredDatapack {
    boolean isEnabled();
    void setEnabled(boolean p0);
    net.kyori.adventure.text.Component computeDisplayName();
    enum Position {
        TOP, BOTTOM;
    }
    enum Compatibility {
        TOO_OLD, TOO_NEW, COMPATIBLE;
    }
}
