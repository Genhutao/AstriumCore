package org.bukkit.inventory.meta;

public interface BookMeta extends org.bukkit.inventory.meta.WritableBookMeta, net.kyori.adventure.inventory.Book {
    boolean hasTitle();
    java.lang.String getTitle();
    boolean setTitle(java.lang.String p0);
    boolean hasAuthor();
    java.lang.String getAuthor();
    void setAuthor(java.lang.String p0);
    boolean hasGeneration();
    org.bukkit.inventory.meta.BookMeta.Generation getGeneration();
    void setGeneration(org.bukkit.inventory.meta.BookMeta.Generation p0);
    org.bukkit.inventory.meta.BookMeta clone();
    java.lang.String getPage(int p0);
    void setPage(int p0, java.lang.String p1);
    java.util.List<java.lang.String> getPages();
    void setPages(java.util.List<java.lang.String> p0);
    void setPages(java.lang.String[] p0);
    void addPage(java.lang.String[] p0);
    net.kyori.adventure.text.Component title();
    org.bukkit.inventory.meta.BookMeta title(net.kyori.adventure.text.Component p0);
    net.kyori.adventure.text.Component author();
    org.bukkit.inventory.meta.BookMeta author(net.kyori.adventure.text.Component p0);
    net.kyori.adventure.text.Component page(int p0);
    void page(int p0, net.kyori.adventure.text.Component p1);
    void addPages(net.kyori.adventure.text.Component[] p0);
    org.bukkit.inventory.meta.BookMeta.BookMetaBuilder toBuilder();
    org.bukkit.inventory.meta.BookMeta.Spigot spigot();
    public interface BookMetaBuilder extends net.kyori.adventure.inventory.Book.Builder {
        org.bukkit.inventory.meta.BookMeta.BookMetaBuilder title(net.kyori.adventure.text.Component p0);
        org.bukkit.inventory.meta.BookMeta.BookMetaBuilder author(net.kyori.adventure.text.Component p0);
        org.bukkit.inventory.meta.BookMeta.BookMetaBuilder addPage(net.kyori.adventure.text.Component p0);
        org.bukkit.inventory.meta.BookMeta.BookMetaBuilder pages(net.kyori.adventure.text.Component[] p0);
        org.bukkit.inventory.meta.BookMeta.BookMetaBuilder pages(java.util.Collection<net.kyori.adventure.text.Component> p0);
        org.bukkit.inventory.meta.BookMeta build();
    }
    public class Spigot { }
    enum Generation {
        ORIGINAL, COPY_OF_ORIGINAL, COPY_OF_COPY, TATTERED;
    }
}
