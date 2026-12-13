package org.bukkit.entity;

public interface Wolf extends org.bukkit.entity.Tameable, org.bukkit.entity.Sittable, io.papermc.paper.entity.CollarColorable {
    boolean isAngry();
    void setAngry(boolean p0);
    org.bukkit.DyeColor getCollarColor();
    void setCollarColor(org.bukkit.DyeColor p0);
    boolean isWet();
    float getTailAngle();
    boolean isInterested();
    void setInterested(boolean p0);
    org.bukkit.entity.Wolf.Variant getVariant();
    void setVariant(org.bukkit.entity.Wolf.Variant p0);
    org.bukkit.entity.Wolf.SoundVariant getSoundVariant();
    void setSoundVariant(org.bukkit.entity.Wolf.SoundVariant p0);
    public interface SoundVariant extends org.bukkit.Keyed {
        org.bukkit.entity.Wolf.SoundVariant ANGRY = null;
        org.bukkit.entity.Wolf.SoundVariant BIG = null;
        org.bukkit.entity.Wolf.SoundVariant CLASSIC = null;
        org.bukkit.entity.Wolf.SoundVariant CUTE = null;
        org.bukkit.entity.Wolf.SoundVariant GRUMPY = null;
        org.bukkit.entity.Wolf.SoundVariant PUGLIN = null;
        org.bukkit.entity.Wolf.SoundVariant SAD = null;
        static org.bukkit.entity.Wolf.SoundVariant getSoundVariant(java.lang.String p0) { throw new UnsupportedOperationException("stub"); }
    }
    public interface Variant extends org.bukkit.Keyed {
        org.bukkit.entity.Wolf.Variant ASHEN = null;
        org.bukkit.entity.Wolf.Variant BLACK = null;
        org.bukkit.entity.Wolf.Variant CHESTNUT = null;
        org.bukkit.entity.Wolf.Variant PALE = null;
        org.bukkit.entity.Wolf.Variant RUSTY = null;
        org.bukkit.entity.Wolf.Variant SNOWY = null;
        org.bukkit.entity.Wolf.Variant SPOTTED = null;
        org.bukkit.entity.Wolf.Variant STRIPED = null;
        org.bukkit.entity.Wolf.Variant WOODS = null;
        static org.bukkit.entity.Wolf.Variant getVariant(java.lang.String p0) { throw new UnsupportedOperationException("stub"); }
    }
}
