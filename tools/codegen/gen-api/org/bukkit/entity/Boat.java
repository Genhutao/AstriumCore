package org.bukkit.entity;

public interface Boat extends org.bukkit.entity.Vehicle, io.papermc.paper.entity.Leashable {
    org.bukkit.TreeSpecies getWoodType();
    void setWoodType(org.bukkit.TreeSpecies p0);
    org.bukkit.entity.Boat.Type getBoatType();
    void setBoatType(org.bukkit.entity.Boat.Type p0);
    double getMaxSpeed();
    void setMaxSpeed(double p0);
    double getOccupiedDeceleration();
    void setOccupiedDeceleration(double p0);
    double getUnoccupiedDeceleration();
    void setUnoccupiedDeceleration(double p0);
    boolean getWorkOnLand();
    void setWorkOnLand(boolean p0);
    org.bukkit.entity.Boat.Status getStatus();
    org.bukkit.Material getBoatMaterial();
    enum Status {
        NOT_IN_WORLD, IN_WATER, UNDER_WATER, UNDER_FLOWING_WATER, ON_LAND, IN_AIR;
    }
    enum Type {
        OAK, SPRUCE, BIRCH, JUNGLE, ACACIA, CHERRY, DARK_OAK, MANGROVE, BAMBOO;
    }
}
