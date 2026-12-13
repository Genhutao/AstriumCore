package org.bukkit.entity;

public interface Rabbit extends org.bukkit.entity.Animals {
    org.bukkit.entity.Rabbit.Type getRabbitType();
    void setRabbitType(org.bukkit.entity.Rabbit.Type p0);
    void setMoreCarrotTicks(int p0);
    int getMoreCarrotTicks();
    enum Type {
        BROWN, WHITE, BLACK, BLACK_AND_WHITE, GOLD, SALT_AND_PEPPER, THE_KILLER_BUNNY;
    }
}
