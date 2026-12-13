package io.papermc.paper.datacomponent.item;

public interface LodestoneTracker {
    static io.papermc.paper.datacomponent.item.LodestoneTracker lodestoneTracker(org.bukkit.Location p0, boolean p1) { throw new UnsupportedOperationException("stub"); }
    static io.papermc.paper.datacomponent.item.LodestoneTracker.Builder lodestoneTracker() { throw new UnsupportedOperationException("stub"); }
    org.bukkit.Location location();
    boolean tracked();
    public interface Builder extends io.papermc.paper.datacomponent.DataComponentBuilder<io.papermc.paper.datacomponent.item.LodestoneTracker> {
        io.papermc.paper.datacomponent.item.LodestoneTracker.Builder location(org.bukkit.Location p0);
        io.papermc.paper.datacomponent.item.LodestoneTracker.Builder tracked(boolean p0);
    }
}
