package org.bukkit.entity;

public interface Salmon extends io.papermc.paper.entity.SchoolableFish {
    org.bukkit.entity.Salmon.Variant getVariant();
    void setVariant(org.bukkit.entity.Salmon.Variant p0);
    enum Variant {
        SMALL, MEDIUM, LARGE;
    }
}
