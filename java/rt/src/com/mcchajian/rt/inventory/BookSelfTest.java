package com.mcchajian.rt.inventory;

import static io.papermc.paper.datacomponent.DataComponentTypes.*;
import static io.papermc.paper.datacomponent.item.ItemContainerContents.containerContents;
import io.papermc.paper.datacomponent.item.WritableBookContent;
import io.papermc.paper.datacomponent.item.WrittenBookContent;
import io.papermc.paper.text.Filtered;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.BookMeta;
import org.bukkit.persistence.PersistentDataType;

@SuppressWarnings("deprecation")
public final class BookSelfTest {
    private static int assertions;
    private static void check(boolean ok, String label) {
        if (!ok) throw new AssertionError(label);
        assertions++;
    }

    private static void reject(Runnable work) {
        try {
            work.run();
        } catch (IllegalArgumentException | IllegalStateException | UnsupportedOperationException
                 | java.io.UncheckedIOException expected) {
            assertions++;
            return;
        }
        throw new AssertionError("Malformed book accepted");
    }

    private static byte[] patch(ItemStack stack) {
        return ItemComponentCodec.encodePatch((ItemMetaImpl)stack.getItemMeta());
    }

    private static void roundTrip(ItemStack original) {
        var wire = patch(original);
        var restored = new ItemStack(original.getType());
        restored.setItemMeta(ItemComponentCodec.decodePatch(wire));
        check(restored.equals(original), "network");
        check(restored.hashCode() == original.hashCode(), "hash");
        check(Arrays.equals(wire, patch(restored)), "network bytes");
        check(original.equals(ItemStack.deserialize(original.serialize())), "Bukkit map");
        check(original.equals(ItemStack.deserializeBytes(original.serializeAsBytes())), "Bukkit bytes");
        var id = original.getType().name().toLowerCase(java.util.Locale.ROOT);
        var bytes = ContainerStackCodec.encodeDiskStack(original);
        var reloaded = ContainerStackCodec.decodeDiskStack("minecraft:" + id, original.getAmount(), bytes);
        check(original.equals(reloaded), "disk");
        check(Arrays.equals(wire, patch(reloaded)), "disk to network");
    }

    public static void main(String[] args) {
        var item = new ItemStack(Material.WRITABLE_BOOK);
        check(item.getData(WRITABLE_BOOK_CONTENT).pages().isEmpty(), "prototype");
        var meta = (BookMeta)item.getItemMeta();
        check(!meta.hasPages() && !meta.setTitle("not signed") && meta.getGeneration() == null, "blank draft");
        meta.addPage("abc", "");
        item.setItemMeta(meta);
        check(Arrays.equals(patch(item), new byte[]{1,0,52,2,3,97,98,99,0,0,0}), "raw wire");
        roundTrip(item);
        var unicode = "联机 🌍\n" + Character.toString(0) + " §a {\"text\":\"literal\"}";
        var builder = WritableBookContent.writeableBookContent().addFilteredPage(Filtered.of(unicode, "filtered"))
                .addPage("line two");
        item.setData(WRITABLE_BOOK_CONTENT, builder);
        builder.addPage("late edit");
        check(item.getData(WRITABLE_BOOK_CONTENT).pages().size() == 2, "builder isolation");
        meta = (BookMeta)item.getItemMeta();
        meta.setPage(2, "patched");
        var key = new NamespacedKey("astrium", "owner");
        meta.getPersistentDataContainer().set(key, PersistentDataType.STRING, "source");
        item.setItemMeta(meta);
        meta.setPage(1, "local only");
        var pages = item.getData(WRITABLE_BOOK_CONTENT).pages();
        check(pages.getFirst().raw().equals(unicode) && pages.getFirst().filtered().equals("filtered"), "filter");
        reject(() -> pages.clear());
        var copy = meta.clone();
        reject(() -> copy.getPage(0));
        reject(() -> copy.setPage(3, "no"));
        copy.setPages(Collections.nCopies(102, "a".repeat(1023) + "🎶"));
        check(copy.getPageCount() == 100 && copy.getPage(1).length() == 1023, "bounded draft");
        roundTrip(item);
        var signed = item.withType(Material.WRITTEN_BOOK);
        var book = (BookMeta)signed.getItemMeta();
        check(book.page(1).equals(Component.text(unicode)), "literal signing");
        check(book.setTitle("印".repeat(32)) && !book.setTitle("x".repeat(33)), "title limit");
        book.setAuthor("test");
        book.setGeneration(BookMeta.Generation.COPY_OF_ORIGINAL);
        var color = Component.text("二", NamedTextColor.AQUA).append(Component.text("!"));
        book.page(2, color);
        signed.setItemMeta(book);
        check(signed.getData(WRITTEN_BOOK_CONTENT).pages().getFirst().filtered().equals(Component.text("filtered")),
                "signed filter");
        var edited = book.toBuilder().author(Component.text("editor")).addPage(Component.text("new")).build();
        check(edited.getPageCount() == 3 && book.getPageCount() == 2 && edited.getAuthor().equals("editor"), "builder");
        check("source".equals(edited.getPersistentDataContainer().get(key, PersistentDataType.STRING)), "PDC");
        check(!signed.hasData(WRITABLE_BOOK_CONTENT) && signed.hasData(WRITTEN_BOOK_CONTENT), "signed type");
        roundTrip(signed);
        var plain = signed.withType(Material.BOOK);
        check(!plain.hasData(WRITTEN_BOOK_CONTENT) && "source".equals(plain.getItemMeta()
                .getPersistentDataContainer().get(key, PersistentDataType.STRING)), "book to plain");
        var legacy = book.clone();
        legacy.spigot().setPage(2, new net.md_5.bungee.api.chat.TextComponent("legacy"));
        check(legacy.getPage(2).equals("legacy") && legacy.spigot().getPage(2).length > 0, "Spigot page");
        check(book.page(2).equals(color), "Spigot clone isolation");
        var other = new ItemStack(Material.WRITTEN_BOOK);
        other.setData(WRITTEN_BOOK_CONTENT, WrittenBookContent.writtenBookContent(Filtered.of("orig", "copy"), "Alice")
                .generation(2).resolved(false).addFilteredPage(Filtered.of(color, Component.text("filtered"))));
        roundTrip(other);
        var box = new ItemStack(Material.RED_SHULKER_BOX);
        box.setData(CONTAINER, containerContents().add(item).add(signed).add(other));
        roundTrip(box);
        reject(() -> item.setData(WRITTEN_BOOK_CONTENT, other.getData(WRITTEN_BOOK_CONTENT)));
        reject(() -> WritableBookContent.writeableBookContent().addPage("a".repeat(1025)).build());
        reject(() -> WritableBookContent.writeableBookContent().addPages(Collections.nCopies(101, "x")).build());
        reject(() -> WrittenBookContent.writtenBookContent("x", "a").generation(4).build());
        reject(() -> WrittenBookContent.writtenBookContent("x".repeat(33), "a").build());
        for (byte[] bad : List.of(new byte[]{1,0,52,101}, new byte[]{1,0,52,1,1,-1,0},
                new byte[]{1,0,52,1,0,2}, new byte[]{1,0,52,1,2,97}, new byte[]{1,0,53,0,0,0,4,0,0},
                new byte[]{1,0,53,0,0,0,0,1,9,8,127,127,127,127}, new byte[]{2,0,52,0,53,0,0,0,0,0,1})) {
            reject(() -> ItemComponentCodec.decodePatch(bad));
        }
        System.out.println("PASS book components " + assertions + " checks");
    }
}
