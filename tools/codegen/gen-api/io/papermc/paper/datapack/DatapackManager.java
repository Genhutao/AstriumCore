package io.papermc.paper.datapack;

public interface DatapackManager {
    void refreshPacks();
    io.papermc.paper.datapack.Datapack getPack(java.lang.String p0);
    java.util.Collection<io.papermc.paper.datapack.Datapack> getPacks();
    java.util.Collection<io.papermc.paper.datapack.Datapack> getEnabledPacks();
}
