package org.bukkit.generator.structure;

public interface GeneratedStructure extends org.bukkit.persistence.PersistentDataHolder {
    org.bukkit.util.BoundingBox getBoundingBox();
    org.bukkit.generator.structure.Structure getStructure();
    java.util.Collection<org.bukkit.generator.structure.StructurePiece> getPieces();
}
