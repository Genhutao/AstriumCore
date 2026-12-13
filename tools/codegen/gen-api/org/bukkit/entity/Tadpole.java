package org.bukkit.entity;

public interface Tadpole extends org.bukkit.entity.Fish {
    int getAge();
    void setAge(int p0);
    void setAgeLock(boolean p0);
    boolean getAgeLock();
}
