package org.bukkit.entity;

public interface Sniffer extends org.bukkit.entity.Animals {
    java.util.Collection<org.bukkit.Location> getExploredLocations();
    void removeExploredLocation(org.bukkit.Location p0);
    void addExploredLocation(org.bukkit.Location p0);
    org.bukkit.entity.Sniffer.State getState();
    void setState(org.bukkit.entity.Sniffer.State p0);
    org.bukkit.Location findPossibleDigLocation();
    boolean canDig();
    enum State {
        IDLING, FEELING_HAPPY, SCENTING, SNIFFING, SEARCHING, DIGGING, RISING;
    }
}
