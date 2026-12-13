package io.papermc.paper.entity;

public interface TeleportFlag {
    enum EntityState {
        RETAIN_PASSENGERS, RETAIN_VEHICLE, RETAIN_OPEN_INVENTORY;
    }
    enum Relative {
        VELOCITY_X, VELOCITY_Y, VELOCITY_Z, VELOCITY_ROTATION;
    }
}
