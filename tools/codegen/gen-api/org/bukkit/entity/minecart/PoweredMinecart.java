package org.bukkit.entity.minecart;

public interface PoweredMinecart extends org.bukkit.entity.Minecart {
    int getFuel();
    void setFuel(int p0);
    double getPushX();
    double getPushZ();
    void setPushX(double p0);
    void setPushZ(double p0);
}
