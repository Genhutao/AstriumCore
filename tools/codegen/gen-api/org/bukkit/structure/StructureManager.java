package org.bukkit.structure;

public interface StructureManager {
    java.util.Map<org.bukkit.NamespacedKey, org.bukkit.structure.Structure> getStructures();
    org.bukkit.structure.Structure getStructure(org.bukkit.NamespacedKey p0);
    org.bukkit.structure.Structure registerStructure(org.bukkit.NamespacedKey p0, org.bukkit.structure.Structure p1);
    org.bukkit.structure.Structure unregisterStructure(org.bukkit.NamespacedKey p0);
    org.bukkit.structure.Structure loadStructure(org.bukkit.NamespacedKey p0, boolean p1);
    org.bukkit.structure.Structure loadStructure(org.bukkit.NamespacedKey p0);
    void saveStructure(org.bukkit.NamespacedKey p0);
    void saveStructure(org.bukkit.NamespacedKey p0, org.bukkit.structure.Structure p1) throws java.io.IOException;
    void deleteStructure(org.bukkit.NamespacedKey p0) throws java.io.IOException;
    void deleteStructure(org.bukkit.NamespacedKey p0, boolean p1) throws java.io.IOException;
    java.io.File getStructureFile(org.bukkit.NamespacedKey p0);
    org.bukkit.structure.Structure loadStructure(java.io.File p0) throws java.io.IOException;
    org.bukkit.structure.Structure loadStructure(java.io.InputStream p0) throws java.io.IOException;
    void saveStructure(java.io.File p0, org.bukkit.structure.Structure p1) throws java.io.IOException;
    void saveStructure(java.io.OutputStream p0, org.bukkit.structure.Structure p1) throws java.io.IOException;
    org.bukkit.structure.Structure createStructure();
    org.bukkit.structure.Structure copy(org.bukkit.structure.Structure p0);
}
