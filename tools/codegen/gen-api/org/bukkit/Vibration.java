package org.bukkit;

public class Vibration {
    private final org.bukkit.Location origin = null;
    private final org.bukkit.Vibration.Destination destination = null;
    private final int arrivalTime = 0;
    public Vibration() throws java.lang.Throwable { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.Location getOrigin() { throw new UnsupportedOperationException("stub"); }
    public org.bukkit.Vibration.Destination getDestination() { throw new UnsupportedOperationException("stub"); }
    public int getArrivalTime() { throw new UnsupportedOperationException("stub"); }
    public interface Destination {
        public class BlockDestination { }
        public class EntityDestination { }
    }
}
