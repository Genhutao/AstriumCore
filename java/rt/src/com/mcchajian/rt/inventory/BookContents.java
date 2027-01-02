package com.mcchajian.rt.inventory;

import static com.mcchajian.rt.inventory.ItemComponentCodec.*;
import static com.mcchajian.rt.inventory.Nbt.*;
import io.papermc.paper.datacomponent.item.WritableBookContent;
import io.papermc.paper.datacomponent.item.WrittenBookContent;
import io.papermc.paper.text.Filtered;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import net.kyori.adventure.text.Component;

/** Immutable page data shared by item meta, data components and both item codecs. */
public sealed interface BookContents {
    int MAX_PAGES = 100;
    int EDIT_LENGTH = 1024;
    int TITLE_LENGTH = 32;
    int SIGNED_LENGTH = 32767;

    Draft EMPTY_DRAFT = new Draft(List.of());
    Signed EMPTY_SIGNED = new Signed(Filtered.of("", null), "", 0, List.of(), true);

    record Draft(List<Filtered<String>> pages) implements BookContents, WritableBookContent {
        public Draft {
            checkCount(pages.size());
            pages = pages.stream().map(v -> checked(v, EDIT_LENGTH)).toList();
        }
    }

    record Signed(Filtered<String> title, String author, int generation, List<Filtered<Component>> pages,
                  boolean resolved) implements BookContents, WrittenBookContent {
        public Signed {
            title = checked(title, TITLE_LENGTH);
            author = checked(author, SIGNED_LENGTH);
            if (generation < 0 || generation > 3) throw new IllegalArgumentException("Invalid book generation");
            checkCount(pages.size());
            pages = pages.stream().map(v -> Filtered.of(v.raw(), v.filtered())).toList();
        }
    }

    private static void checkCount(int count) {
        if (count < 0 || count > MAX_PAGES) throw new IllegalArgumentException("Invalid book page count " + count);
    }

    private static String checked(String value, int limit) {
        Objects.requireNonNull(value, "book text");
        if (value.length() > limit) throw new IllegalArgumentException("Book text exceeds " + limit);
        for (int i = 0; i < value.length(); i++) {
            final char c = value.charAt(i);
            if (Character.isSurrogate(c) && (!Character.isHighSurrogate(c) || ++i == value.length()
                    || !Character.isLowSurrogate(value.charAt(i)))) {
                throw new IllegalArgumentException("Invalid surrogate in book text");
            }
        }
        return value;
    }

    private static Filtered<String> checked(Filtered<String> text, int limit) {
        return Filtered.of(checked(text.raw(), limit), text.filtered() == null ? null : checked(text.filtered(), limit));
    }

    static Draft draft(WritableBookContent content) {
        return content == null ? null : content instanceof Draft d ? d : new Draft(content.pages());
    }

    static Signed signed(WrittenBookContent content) {
        return content == null ? null : content instanceof Signed s ? s
                : new Signed(content.title(), content.author(), content.generation(), content.pages(), content.resolved());
    }

    private static void string(ByteArrayOutputStream out, String value) {
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        writeVarInt(out, bytes.length);
        out.writeBytes(bytes);
    }

    private static void strings(ByteArrayOutputStream out, Filtered<String> text) {
        string(out, text.raw());
        out.write(text.filtered() == null ? 0 : 1);
        if (text.filtered() != null) string(out, text.filtered());
    }

    private static Tag pageTag(Component page) {
        if (net.kyori.adventure.text.serializer.gson.GsonComponentSerializer.gson().serialize(page).length() > SIGNED_LENGTH) {
            throw new IllegalArgumentException("Written page exceeds " + SIGNED_LENGTH);
        }
        var tag = componentTag(page);
        // Network component codecs expect a component root even for literal-only pages.
        return tag instanceof StringTag str ? new CompoundTag().putString("text", str.value()) : tag;
    }

    default byte[] wire() {
        var out = new ByteArrayOutputStream();
        if (this instanceof Draft draft) {
            writeVarInt(out, draft.pages.size());
            for (var page : draft.pages) strings(out, page);
        } else {
            var book = (Signed)this;
            strings(out, book.title);
            string(out, book.author);
            writeVarInt(out, book.generation);
            writeVarInt(out, book.pages.size());
            for (var page : book.pages) {
                out.writeBytes(Nbt.toBytes(pageTag(page.raw())));
                out.write(page.filtered() == null ? 0 : 1);
                if (page.filtered() != null) out.writeBytes(Nbt.toBytes(pageTag(page.filtered())));
            }
            out.write(book.resolved ? 1 : 0);
        }
        return out.toByteArray();
    }

    private static boolean flag(DataInputStream in) throws IOException {
        int value = in.readUnsignedByte();
        if (value > 1) throw new IOException("Invalid book flag");
        return value != 0;
    }

    private static String string(DataInputStream in, int max) throws IOException {
        int bytes = readVarInt(in);
        if (bytes < 0 || bytes > max * 3 || bytes > in.available()) throw new IOException("Invalid book string size");
        String value = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(in.readNBytes(bytes))).toString();
        return checked(value, max);
    }

    private static Filtered<String> strings(DataInputStream in, int max) throws IOException {
        return Filtered.of(string(in, max), flag(in) ? string(in, max) : null);
    }

    private static Component page(DataInputStream in) throws IOException {
        return componentFromTag(Nbt.readLimitedTag(in, 64, 16384));
    }

    static BookContents read(int id, DataInputStream in) throws IOException {
        if (id == WRITABLE_BOOK_CONTENT) {
            int n = readVarInt(in);
            checkCount(n);
            var pages = new ArrayList<Filtered<String>>(n);
            for (int i = 0; i < n; i++) pages.add(strings(in, EDIT_LENGTH));
            return new Draft(pages);
        }
        var title = strings(in, TITLE_LENGTH);
        var author = string(in, SIGNED_LENGTH);
        int generation = readVarInt(in);
        int n = readVarInt(in);
        checkCount(n);
        var pages = new ArrayList<Filtered<Component>>(n);
        for (int i = 0; i < n; i++) pages.add(Filtered.of(page(in), flag(in) ? page(in) : null));
        return new Signed(title, author, generation, pages, flag(in));
    }

    private static <T> CompoundTag filteredTag(Filtered<T> text, Function<T, Tag> encode) {
        var value = new CompoundTag().put("raw", encode.apply(text.raw()));
        if (text.filtered() != null) value.put("filtered", encode.apply(text.filtered()));
        return value;
    }

    default CompoundTag disk() {
        var tag = new CompoundTag();
        var pages = new ArrayList<Tag>();
        if (this instanceof Draft draft) {
            for (var page : draft.pages) pages.add(filteredTag(page, StringTag::new));
        } else {
            var book = (Signed)this;
            tag.put("title", filteredTag(book.title, StringTag::new)).putString("author", book.author);
            if (book.generation != 0) tag.putInt("generation", book.generation);
            if (book.resolved) tag.putByte("resolved", (byte)1);
            for (var page : book.pages) pages.add(filteredTag(page, BookContents::pageTag));
        }
        if (!pages.isEmpty()) tag.put("pages", new ListTag(TAG_COMPOUND, pages));
        return tag;
    }

    default void put(CompoundTag parent) {
        parent.put(this instanceof Signed ? "minecraft:written_book_content" : "minecraft:writable_book_content", disk());
    }

    private static String text(Tag tag) {
        if (tag instanceof StringTag str) return str.value();
        throw new IllegalArgumentException("Expected book string");
    }

    private static <T> Filtered<T> filtered(Tag tag, Function<Tag, T> decode) {
        if (tag instanceof CompoundTag pair && pair.get("raw") != null) {
            var alternate = pair.get("filtered");
            if (pair.entries().size() != (alternate == null ? 1 : 2)) {
                throw new IllegalArgumentException("Unrecognized book filter fields");
            }
            return Filtered.of(decode.apply(pair.get("raw")), alternate == null ? null : decode.apply(alternate));
        }
        return Filtered.of(decode.apply(tag), null);
    }

    private static Component fromPage(Tag page) {
        var result = componentFromTag(page);
        // Do not silently convert an external text form into a different component.
        if (!(page instanceof StringTag) && !Nbt.toJson(page).equals(Nbt.toJson(pageTag(result)))) {
            throw new IllegalArgumentException("Unsupported written page data");
        }
        return result;
    }

    static BookContents fromDisk(int id, byte[] payload) {
        if (!(Nbt.fromBoundedBytes(payload, false, 2 << 20, 72, 131072) instanceof CompoundTag root)) {
            throw new IllegalArgumentException("Expected book compound");
        }
        boolean signed = id == WRITTEN_BOOK_CONTENT;
        var allowed = signed ? Set.of("title", "author", "pages", "generation", "resolved") : Set.of("pages");
        if (!allowed.containsAll(root.entries().keySet())) throw new IllegalArgumentException("Unknown book field");
        var pageTag = root.get("pages");
        if (pageTag != null && !(pageTag instanceof ListTag)) throw new IllegalArgumentException("Expected book list");
        List<Tag> pages = pageTag == null ? List.of() : ((ListTag)pageTag).values();
        checkCount(pages.size());
        if (!signed) return new Draft(pages.stream().map(p -> filtered(p, BookContents::text)).toList());
        Tag generation = root.get("generation"), resolved = root.get("resolved");
        if (generation != null && !(generation instanceof IntTag) ||
                resolved != null && (!(resolved instanceof ByteTag v) || v.value() < 0 || v.value() > 1)) {
            throw new IllegalArgumentException("Invalid written book flags");
        }
        return new Signed(filtered(root.get("title"), BookContents::text), text(root.get("author")),
                generation == null ? 0 : ((IntTag)generation).value(),
                pages.stream().map(p -> filtered(p, BookContents::fromPage)).toList(),
                resolved != null && ((ByteTag)resolved).value() == 1);
    }
}
