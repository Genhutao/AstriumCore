package org.bukkit.inventory.meta;

import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import net.kyori.adventure.inventory.Book;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.gson.GsonComponentSerializer;
import net.md_5.bungee.api.chat.BaseComponent;
import net.md_5.bungee.chat.ComponentSerializer;

/** Bukkit and Adventure views of a book, including the legacy component bridge. */
@SuppressWarnings("deprecation")
public interface BookMeta extends WritableBookMeta, Book {
    enum Generation { ORIGINAL, COPY_OF_ORIGINAL, COPY_OF_COPY, TATTERED }

    boolean hasTitle();
    String getTitle();
    boolean setTitle(String title);
    boolean hasAuthor();
    String getAuthor();
    void setAuthor(String author);
    boolean hasGeneration();
    Generation getGeneration();
    void setGeneration(Generation generation);
    @Override BookMeta clone();
    @Override String getPage(int page);
    @Override void setPage(int page, String text);
    @Override List<String> getPages();
    @Override void setPages(List<String> pages);
    @Override void setPages(String... pages);
    @Override void addPage(String... pages);
    @Override Component title();
    @Override BookMeta title(Component title);
    @Override Component author();
    @Override BookMeta author(Component author);
    Component page(int page);
    void page(int page, Component text);
    void addPages(Component... pages);
    @Override BookMetaBuilder toBuilder();
    Spigot spigot();

    interface BookMetaBuilder extends Book.Builder {
        @Override BookMetaBuilder title(Component title);
        @Override BookMetaBuilder author(Component author);
        @Override BookMetaBuilder addPage(Component page);
        @Override BookMetaBuilder pages(Component... pages);
        @Override BookMetaBuilder pages(Collection<Component> pages);
        @Override BookMeta build();
    }

    class Spigot {
        private final BookMeta meta;

        public Spigot() { this(null); }
        public Spigot(BookMeta meta) { this.meta = meta; }

        private static BaseComponent[] encode(Component value) {
            return ComponentSerializer.parse(GsonComponentSerializer.gson().serialize(value));
        }
        private static Component decode(BaseComponent[] value) {
            return GsonComponentSerializer.gson().deserialize(ComponentSerializer.toString(value));
        }
        public BaseComponent[] getPage(int page) { return encode(meta.page(page)); }
        public void setPage(int page, BaseComponent... text) { meta.page(page, decode(text)); }
        public List<BaseComponent[]> getPages() { return meta.pages().stream().map(Spigot::encode).toList(); }
        public void setPages(List<BaseComponent[]> pages) { meta.pages(pages.stream().map(Spigot::decode).toList()); }
        public void setPages(BaseComponent[]... pages) { setPages(Arrays.asList(pages)); }
        public void addPage(BaseComponent[]... pages) {
            meta.addPages(Arrays.stream(pages).map(Spigot::decode).toArray(Component[]::new));
        }
    }
}
