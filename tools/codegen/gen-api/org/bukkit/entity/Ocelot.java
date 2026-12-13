package org.bukkit.entity;

public interface Ocelot extends org.bukkit.entity.Animals {
    boolean isTrusting();
    void setTrusting(boolean p0);
    org.bukkit.entity.Ocelot.Type getCatType();
    void setCatType(org.bukkit.entity.Ocelot.Type p0);
    enum Type {
        WILD_OCELOT, BLACK_CAT, RED_CAT, SIAMESE_CAT;
    }
}
