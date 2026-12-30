package org.bukkit;

import java.util.Objects;
import org.bukkit.block.Block;
import org.bukkit.entity.Entity;

/** A particle's origin comes from its spawn call. Older plugins may supply it here as well. */
public class Vibration {
    private final Location origin;
    private final Destination destination;
    private final int arrivalTime;

    public Vibration(Destination destination, int arrivalTime) {
        this(null, destination, arrivalTime);
    }

    public Vibration(Location origin, Destination destination, int arrivalTime) {
        if (arrivalTime < 0) throw new IllegalArgumentException("Negative vibration arrival time");
        this.origin = origin == null ? null : origin.clone();
        this.destination = Objects.requireNonNull(destination, "destination");
        this.arrivalTime = arrivalTime;
    }

    public Location getOrigin() { return origin == null ? null : origin.clone(); }
    public Destination getDestination() { return destination; }
    public int getArrivalTime() { return arrivalTime; }

    public interface Destination {
        class BlockDestination implements Destination {
            private final Location location;

            public BlockDestination(Location location) {
                this.location = Objects.requireNonNull(location, "location").clone();
            }

            public BlockDestination(Block block) { this(block.getLocation()); }

            public Location getLocation() { return location.clone(); }
            public Block getBlock() { return location.getBlock(); }
        }

        class EntityDestination implements Destination {
            private final Entity entity;

            public EntityDestination(Entity entity) { this.entity = Objects.requireNonNull(entity, "entity"); }

            public Entity getEntity() { return entity; }
        }
    }
}
