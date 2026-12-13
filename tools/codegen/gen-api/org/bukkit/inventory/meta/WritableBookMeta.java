package org.bukkit.inventory.meta;

public interface WritableBookMeta extends org.bukkit.inventory.meta.ItemMeta {
    boolean hasPages();
    java.lang.String getPage(int p0);
    void setPage(int p0, java.lang.String p1);
    java.util.List<java.lang.String> getPages();
    void setPages(java.util.List<java.lang.String> p0);
    void setPages(java.lang.String[] p0);
    void addPage(java.lang.String[] p0);
    int getPageCount();
    org.bukkit.inventory.meta.WritableBookMeta clone();
}
