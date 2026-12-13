package org.bukkit.block.data.type;

public interface BigDripleaf extends org.bukkit.block.data.type.Dripleaf {
    org.bukkit.block.data.type.BigDripleaf.Tilt getTilt();
    void setTilt(org.bukkit.block.data.type.BigDripleaf.Tilt p0);
    enum Tilt {
        NONE, UNSTABLE, PARTIAL, FULL;
    }
}
