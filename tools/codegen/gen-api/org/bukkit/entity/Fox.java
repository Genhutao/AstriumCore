package org.bukkit.entity;

public interface Fox extends org.bukkit.entity.Animals, org.bukkit.entity.Sittable {
    org.bukkit.entity.Fox.Type getFoxType();
    void setFoxType(org.bukkit.entity.Fox.Type p0);
    boolean isCrouching();
    void setCrouching(boolean p0);
    void setSleeping(boolean p0);
    org.bukkit.entity.AnimalTamer getFirstTrustedPlayer();
    void setFirstTrustedPlayer(org.bukkit.entity.AnimalTamer p0);
    org.bukkit.entity.AnimalTamer getSecondTrustedPlayer();
    void setSecondTrustedPlayer(org.bukkit.entity.AnimalTamer p0);
    boolean isFaceplanted();
    void setInterested(boolean p0);
    boolean isInterested();
    void setLeaping(boolean p0);
    boolean isLeaping();
    void setDefending(boolean p0);
    boolean isDefending();
    void setFaceplanted(boolean p0);
    enum Type {
        RED, SNOW;
    }
}
