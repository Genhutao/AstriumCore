package io.papermc.paper.entity;

/** Paper 1.21.11 teleport options. Old axis names alias the velocity options. */
public interface TeleportFlag {
    enum EntityState implements TeleportFlag {
        RETAIN_PASSENGERS, RETAIN_VEHICLE, RETAIN_OPEN_INVENTORY
    }

    enum Relative implements TeleportFlag {
        VELOCITY_X, VELOCITY_Y, VELOCITY_Z, VELOCITY_ROTATION;

        @Deprecated public static final Relative X = VELOCITY_X;
        @Deprecated public static final Relative Y = VELOCITY_Y;
        @Deprecated public static final Relative Z = VELOCITY_Z;
        @Deprecated public static final Relative YAW = VELOCITY_ROTATION;
        @Deprecated public static final Relative PITCH = VELOCITY_ROTATION;
    }
}
