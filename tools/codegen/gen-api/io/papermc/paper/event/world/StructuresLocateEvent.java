package io.papermc.paper.event.world;

public class StructuresLocateEvent extends org.bukkit.event.world.WorldEvent implements org.bukkit.event.Cancellable {
    private static final org.bukkit.event.HandlerList HANDLER_LIST = null;
    private final org.bukkit.Location origin = null;
    private io.papermc.paper.event.world.StructuresLocateEvent.Result result = null;
    private java.util.List<org.bukkit.generator.structure.Structure> structures = null;
    private int radius = 0;
    private boolean findUnexplored = false;
    private boolean cancelled = false;
    public StructuresLocateEvent() throws java.lang.Throwable { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.Location getOrigin() { throw new UnsupportedOperationException("stub"); }
    public io.papermc.paper.event.world.StructuresLocateEvent.Result getResult() { throw new UnsupportedOperationException("stub"); }
    public void setResult(io.papermc.paper.event.world.StructuresLocateEvent.Result p0) { throw new UnsupportedOperationException("stub"); }
    public java.util.List<org.bukkit.generator.structure.Structure> getStructures() { throw new UnsupportedOperationException("stub"); }
    public void setStructures(java.util.List<org.bukkit.generator.structure.Structure> p0) { throw new UnsupportedOperationException("stub"); }
    public int getRadius() { throw new UnsupportedOperationException("stub"); }
    public void setRadius(int p0) { throw new UnsupportedOperationException("stub"); }
    public boolean shouldFindUnexplored() { throw new UnsupportedOperationException("stub"); }
    public void setFindUnexplored(boolean p0) { throw new UnsupportedOperationException("stub"); }
    public boolean isCancelled() { throw new UnsupportedOperationException("stub"); }
    public void setCancelled(boolean p0) { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.event.HandlerList getHandlers() { throw new UnsupportedOperationException("stub"); }
    public static org.bukkit.event.HandlerList getHandlerList() { throw new UnsupportedOperationException("stub"); }
    public static record Result(io.papermc.paper.math.Position pos, org.bukkit.generator.structure.Structure structure) {
        public org.bukkit.Location position() { throw new UnsupportedOperationException("stub"); }
        public final java.lang.String toString() { throw new UnsupportedOperationException("stub"); }
        public final int hashCode() { throw new UnsupportedOperationException("stub"); }
        public final boolean equals(java.lang.Object p0) { throw new UnsupportedOperationException("stub"); }
    }
}
