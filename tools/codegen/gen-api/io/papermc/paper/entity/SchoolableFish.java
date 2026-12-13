package io.papermc.paper.entity;

public interface SchoolableFish extends org.bukkit.entity.Fish {
    void startFollowing(io.papermc.paper.entity.SchoolableFish p0);
    void stopFollowing();
    int getSchoolSize();
    int getMaxSchoolSize();
    io.papermc.paper.entity.SchoolableFish getSchoolLeader();
}
