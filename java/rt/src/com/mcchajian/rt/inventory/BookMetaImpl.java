package com.mcchajian.rt.inventory;

import static com.mcchajian.rt.inventory.BookContents.*;
import io.papermc.paper.text.Filtered;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.Objects;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import org.bukkit.inventory.meta.BookMeta;

/** Bukkit pages are one-based. Only a replaced page should lose its old filtered alternative. */
@SuppressWarnings("deprecation")
final class BookMetaImpl extends ItemMetaImpl implements BookMeta {
    final boolean signed;
    BookMetaImpl(boolean signed) { this.signed = signed; }

    private static Component rich(String text) {
        return text == null ? null : LegacyComponentSerializer.legacySection().deserialize(text);
    }

    private static String legacy(Component text) {
        return text == null ? null : LegacyComponentSerializer.legacySection().serialize(text);
    }

    private static String limit(String text, int length) {
        if (text == null) return "";
        if (text.length() <= length) return text;
        return text.substring(0, Character.isHighSurrogate(text.charAt(length - 1)) ? length - 1 : length);
    }

    private static Filtered<Component> literal(Filtered<String> page) {
        return Filtered.of(Component.text(page.raw()), page.filtered() == null ? null : Component.text(page.filtered()));
    }

    private static Filtered<String> editable(Filtered<Component> page) {
        return Filtered.of(limit(legacy(page.raw()), EDIT_LENGTH),
                page.filtered() == null ? null : limit(legacy(page.filtered()), EDIT_LENGTH));
    }

    void convert() {
        if (signed) {
            book = new Signed(EMPTY_SIGNED.title(), "", 0,
                    ((Draft)book).pages().stream().map(BookMetaImpl::literal).toList(), true);
        } else {
            book = new Draft(((Signed)book).pages().stream().map(BookMetaImpl::editable).toList());
        }
    }

    private Signed content() { return book instanceof Signed b ? b : EMPTY_SIGNED; }
    private Draft draft() { return book instanceof Draft b ? b : EMPTY_DRAFT; }

    private void update(Filtered<String> title, String author, int generation, List<Filtered<Component>> pages) {
        book = new Signed(title, author, generation, pages, content().resolved());
    }

    @Override public boolean hasTitle() { return getTitle() != null; }
    @Override public String getTitle() {
        var value = content().title().raw();
        return value.isEmpty() ? null : value;
    }
    @Override public boolean setTitle(String title) {
        if (!signed || title != null && title.length() > TITLE_LENGTH) return false;
        var b = content();
        update(Filtered.of(Objects.requireNonNullElse(title, ""), null), b.author(), b.generation(), b.pages());
        return true;
    }
    @Override public Component title() { return rich(getTitle()); }
    @Override public BookMeta title(Component title) { setTitle(legacy(title)); return this; }

    @Override public boolean hasAuthor() { return getAuthor() != null; }
    @Override public String getAuthor() {
        var author = content().author();
        return author.isEmpty() ? null : author;
    }
    @Override public void setAuthor(String author) {
        if (!signed) return;
        var b = content();
        update(b.title(), Objects.requireNonNullElse(author, ""), b.generation(), b.pages());
    }
    @Override public Component author() { return rich(getAuthor()); }
    @Override public BookMeta author(Component author) { setAuthor(legacy(author)); return this; }

    @Override public boolean hasGeneration() { return content().generation() != 0; }
    @Override public Generation getGeneration() { return signed ? Generation.values()[content().generation()] : null; }
    @Override public void setGeneration(Generation generation) {
        if (!signed) return;
        var b = content();
        update(b.title(), b.author(), generation == null ? 0 : generation.ordinal(), b.pages());
    }

    @Override public int getPageCount() { return signed ? content().pages().size() : draft().pages().size(); }
    @Override public boolean hasPages() { return getPageCount() != 0; }

    private int index(int page) {
        if (page < 1 || page > getPageCount()) throw new IllegalArgumentException("Invalid book page " + page);
        return page - 1;
    }

    @Override public Component page(int page) {
        return signed ? content().pages().get(index(page)).raw() : rich(getPage(page));
    }

    @Override public String getPage(int page) {
        return signed ? legacy(page(page)) : draft().pages().get(index(page)).raw();
    }

    private void signedPages(List<Filtered<Component>> pages) {
        var b = content();
        update(b.title(), b.author(), b.generation(), pages);
    }

    @Override public void page(int page, Component value) {
        if (!signed) { setPage(page, legacy(value)); return; }
        var pages = new ArrayList<>(content().pages());
        pages.set(index(page), Filtered.of(Objects.requireNonNullElse(value, Component.empty()), null));
        signedPages(pages);
    }

    @Override public void setPage(int page, String text) {
        if (signed) { page(page, rich(limit(text, SIGNED_LENGTH))); return; }
        var pages = new ArrayList<>(draft().pages());
        pages.set(index(page), Filtered.of(limit(text, EDIT_LENGTH), null));
        book = new Draft(pages);
    }

    @Override public List<Component> pages() {
        return signed ? content().pages().stream().map(Filtered::raw).toList()
                : draft().pages().stream().map(p -> rich(p.raw())).toList();
    }

    @Override public List<String> getPages() {
        return signed ? content().pages().stream().map(p -> legacy(p.raw())).toList()
                : draft().pages().stream().map(Filtered::raw).toList();
    }

    private void strings(List<String> values, boolean append) {
        if (signed) {
            components(values.stream().limit(MAX_PAGES).map(s -> rich(limit(s, SIGNED_LENGTH))).toList(), append);
            return;
        }
        var pages = append ? new ArrayList<>(draft().pages()) : new ArrayList<Filtered<String>>();
        for (String value : values) {
            if (pages.size() >= MAX_PAGES) break;
            pages.add(Filtered.of(limit(value, EDIT_LENGTH), null));
        }
        book = pages.isEmpty() ? null : new Draft(pages);
    }

    private void components(List<Component> values, boolean append) {
        if (!signed) {
            strings(values.stream().limit(MAX_PAGES).map(BookMetaImpl::legacy).toList(), append);
            return;
        }
        var pages = append ? new ArrayList<>(content().pages()) : new ArrayList<Filtered<Component>>();
        for (Component value : values) {
            if (pages.size() >= MAX_PAGES) break;
            pages.add(Filtered.of(Objects.requireNonNullElse(value, Component.empty()), null));
        }
        signedPages(pages);
    }

    @Override public void setPages(String... pages) { setPages(Arrays.asList(pages)); }
    @Override public void setPages(List<String> pages) { strings(pages, false); }
    @Override public void addPage(String... pages) { strings(Arrays.asList(pages), true); }
    @Override public BookMeta pages(List<Component> pages) { components(pages, false); return this; }
    @Override public void addPages(Component... pages) { components(Arrays.asList(pages), true); }
    @Override public BookMetaImpl clone() { return (BookMetaImpl)copy(); }

    @Override public BookMetaBuilder toBuilder() {
        var target = clone();
        return new BookMetaBuilder() {
            @Override public BookMetaBuilder title(Component title) { target.title(title); return this; }
            @Override public BookMetaBuilder author(Component author) { target.author(author); return this; }
            @Override public BookMetaBuilder addPage(Component page) { target.addPages(page); return this; }
            @Override public BookMetaBuilder pages(Component... pages) { return pages(Arrays.asList(pages)); }
            @Override public BookMetaBuilder pages(Collection<Component> pages) {
                target.pages(List.copyOf(pages));
                return this;
            }
            @Override public BookMeta build() { return target.clone(); }
        };
    }

    @Override public BookMeta.Spigot spigot() { return new BookMeta.Spigot(this); }
}
