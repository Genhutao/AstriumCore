package com.mcchajian.rt.inventory;

import static com.mcchajian.rt.inventory.BookContents.*;
import static com.mcchajian.rt.inventory.ItemComponentCodec.readVarInt;
import io.papermc.paper.text.Filtered;
import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import net.kyori.adventure.text.Component;
import org.bukkit.Material;
import org.bukkit.inventory.ItemStack;

/** The client supplies only literal text. Material, author and other components come from the session. */
public record BookEdit(int slot, List<String> pages, String title) {
    public BookEdit { pages = List.copyOf(pages); }

    private static String text(DataInputStream in, int max, boolean multiline) throws IOException {
        int size = readVarInt(in);
        if (size < 0 || size > max * 3 || size > in.available()) throw new IOException("Invalid book string size");
        String value = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(in.readNBytes(size))).toString();
        if (value.length() > max) throw new IOException("Book string too long");
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (multiline && (c == '\n' || c == '\r' || c == '\t')) continue;
            if (c < ' ' || c == 127) throw new IOException("Control character in book");
        }
        return value;
    }

    public static BookEdit parse(byte[] bytes) throws IOException {
        var in = new DataInputStream(new ByteArrayInputStream(bytes));
        int slot = readVarInt(in);
        if (slot != InventoryLayout.SLOT_OFFHAND && (slot < 0 || slot > 8)) throw new IOException("Invalid book slot");
        int count = readVarInt(in);
        if (count < 0 || count > MAX_PAGES) throw new IOException("Invalid number of pages");
        var pages = new ArrayList<String>(count);
        for (int i = 0; i < count; ++i) pages.add(text(in, EDIT_LENGTH, true));
        int signing = in.readUnsignedByte();
        String title = signing == 1 ? text(in, TITLE_LENGTH, false).strip() : null;
        if (signing > 1 || title != null && title.isEmpty() || in.available() != 0)
            throw new IOException("Invalid book signing data");
        return new BookEdit(slot, pages, title);
    }

    public ItemStack proposal(ItemStack source, String author) {
        var result = source.clone();
        if (title == null) {
            var values = pages.stream().map(p -> Filtered.of(p, (String)null)).toList();
            result.setData(io.papermc.paper.datacomponent.DataComponentTypes.WRITABLE_BOOK_CONTENT, new Draft(values));
        } else {
            result.setType(Material.WRITTEN_BOOK);
            var values = pages.stream().map(p -> Filtered.<Component>of(Component.text(p), null)).toList();
            result.setData(io.papermc.paper.datacomponent.DataComponentTypes.WRITTEN_BOOK_CONTENT,
                    new Signed(Filtered.of(title, null), author, 0, values, true));
        }
        return result;
    }
}
