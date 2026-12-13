package org.bukkit.entity;

public interface Cat extends org.bukkit.entity.Tameable, org.bukkit.entity.Sittable, io.papermc.paper.entity.CollarColorable {
    org.bukkit.entity.Cat.Type getCatType();
    void setCatType(org.bukkit.entity.Cat.Type p0);
    org.bukkit.DyeColor getCollarColor();
    void setCollarColor(org.bukkit.DyeColor p0);
    void setLyingDown(boolean p0);
    boolean isLyingDown();
    void setHeadUp(boolean p0);
    boolean isHeadUp();
    public interface Type extends org.bukkit.util.OldEnum<org.bukkit.entity.Cat.Type>, org.bukkit.Keyed {
        org.bukkit.entity.Cat.Type ALL_BLACK = null;
        org.bukkit.entity.Cat.Type BLACK = null;
        org.bukkit.entity.Cat.Type BRITISH_SHORTHAIR = null;
        org.bukkit.entity.Cat.Type CALICO = null;
        org.bukkit.entity.Cat.Type JELLIE = null;
        org.bukkit.entity.Cat.Type PERSIAN = null;
        org.bukkit.entity.Cat.Type RAGDOLL = null;
        org.bukkit.entity.Cat.Type RED = null;
        org.bukkit.entity.Cat.Type SIAMESE = null;
        org.bukkit.entity.Cat.Type TABBY = null;
        org.bukkit.entity.Cat.Type WHITE = null;
        static org.bukkit.entity.Cat.Type getType(java.lang.String p0) { throw new UnsupportedOperationException("stub"); }
        static org.bukkit.entity.Cat.Type valueOf(java.lang.String p0) { throw new UnsupportedOperationException("stub"); }
        static org.bukkit.entity.Cat.Type[] values() { throw new UnsupportedOperationException("stub"); }
    }
}
