package org.bukkit.entity;

public interface Panda extends org.bukkit.entity.Animals, org.bukkit.entity.Sittable {
    org.bukkit.entity.Panda.Gene getMainGene();
    void setMainGene(org.bukkit.entity.Panda.Gene p0);
    org.bukkit.entity.Panda.Gene getHiddenGene();
    void setHiddenGene(org.bukkit.entity.Panda.Gene p0);
    boolean isRolling();
    void setRolling(boolean p0);
    boolean isSneezing();
    void setSneezing(boolean p0);
    boolean isOnBack();
    void setOnBack(boolean p0);
    boolean isEating();
    void setEating(boolean p0);
    boolean isScared();
    int getUnhappyTicks();
    void setSneezeTicks(int p0);
    int getSneezeTicks();
    void setEatingTicks(int p0);
    int getEatingTicks();
    void setUnhappyTicks(int p0);
    default void setIsOnBack(boolean p0) { throw new UnsupportedOperationException("stub"); }
    default void setIsSitting(boolean p0) { throw new UnsupportedOperationException("stub"); }
    org.bukkit.entity.Panda.Gene getCombinedGene();
    enum Gene {
        NORMAL, LAZY, WORRIED, PLAYFUL, BROWN, WEAK, AGGRESSIVE;
    }
}
