package org.bukkit.entity;

public interface Armadillo extends org.bukkit.entity.Animals {
    org.bukkit.entity.Armadillo.State getState();
    void rollUp();
    void rollOut();
    enum State {
        IDLE, ROLLING, SCARED, UNROLLING;
    }
}
