package org.bukkit.inventory.meta;

public interface KnowledgeBookMeta extends org.bukkit.inventory.meta.ItemMeta {
    boolean hasRecipes();
    java.util.List<org.bukkit.NamespacedKey> getRecipes();
    void setRecipes(java.util.List<org.bukkit.NamespacedKey> p0);
    void addRecipe(org.bukkit.NamespacedKey[] p0);
    org.bukkit.inventory.meta.KnowledgeBookMeta clone();
}
