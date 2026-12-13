package org.bukkit.structure;

public interface Structure extends org.bukkit.persistence.PersistentDataHolder {
    org.bukkit.util.BlockVector getSize();
    java.util.List<org.bukkit.structure.Palette> getPalettes();
    int getPaletteCount();
    java.util.List<org.bukkit.entity.Entity> getEntities();
    int getEntityCount();
    void place(org.bukkit.Location p0, boolean p1, org.bukkit.block.structure.StructureRotation p2, org.bukkit.block.structure.Mirror p3, int p4, float p5, java.util.Random p6);
    void place(org.bukkit.Location p0, boolean p1, org.bukkit.block.structure.StructureRotation p2, org.bukkit.block.structure.Mirror p3, int p4, float p5, java.util.Random p6, java.util.Collection<org.bukkit.util.BlockTransformer> p7, java.util.Collection<org.bukkit.util.EntityTransformer> p8);
    void place(org.bukkit.RegionAccessor p0, org.bukkit.util.BlockVector p1, boolean p2, org.bukkit.block.structure.StructureRotation p3, org.bukkit.block.structure.Mirror p4, int p5, float p6, java.util.Random p7);
    void place(org.bukkit.RegionAccessor p0, org.bukkit.util.BlockVector p1, boolean p2, org.bukkit.block.structure.StructureRotation p3, org.bukkit.block.structure.Mirror p4, int p5, float p6, java.util.Random p7, java.util.Collection<org.bukkit.util.BlockTransformer> p8, java.util.Collection<org.bukkit.util.EntityTransformer> p9);
    void fill(org.bukkit.Location p0, org.bukkit.Location p1, boolean p2);
    void fill(org.bukkit.Location p0, org.bukkit.util.BlockVector p1, boolean p2);
}
