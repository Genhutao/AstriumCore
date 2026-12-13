package org.bukkit.block;

public interface Structure extends org.bukkit.block.TileState {
    java.lang.String getStructureName();
    void setStructureName(java.lang.String p0);
    java.lang.String getAuthor();
    void setAuthor(java.lang.String p0);
    void setAuthor(org.bukkit.entity.LivingEntity p0);
    org.bukkit.util.BlockVector getRelativePosition();
    void setRelativePosition(org.bukkit.util.BlockVector p0);
    org.bukkit.util.BlockVector getStructureSize();
    void setStructureSize(org.bukkit.util.BlockVector p0);
    void setMirror(org.bukkit.block.structure.Mirror p0);
    org.bukkit.block.structure.Mirror getMirror();
    void setRotation(org.bukkit.block.structure.StructureRotation p0);
    org.bukkit.block.structure.StructureRotation getRotation();
    void setUsageMode(org.bukkit.block.structure.UsageMode p0);
    org.bukkit.block.structure.UsageMode getUsageMode();
    void setIgnoreEntities(boolean p0);
    boolean isIgnoreEntities();
    void setShowAir(boolean p0);
    boolean isShowAir();
    void setBoundingBoxVisible(boolean p0);
    boolean isBoundingBoxVisible();
    void setIntegrity(float p0);
    float getIntegrity();
    void setSeed(long p0);
    long getSeed();
    void setMetadata(java.lang.String p0);
    java.lang.String getMetadata();
}
