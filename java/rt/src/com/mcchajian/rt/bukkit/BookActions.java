package com.mcchajian.rt.bukkit;

import com.mcchajian.rt.Bootstrap;
import com.mcchajian.rt.NativeBridge;
import com.mcchajian.rt.inventory.BookEdit;
import com.mcchajian.rt.inventory.ContainerStackCodec;
import com.mcchajian.rt.inventory.ItemComponentCodec;
import com.mcchajian.rt.inventory.ItemMetaImpl;
import com.mcchajian.rt.inventory.ItemRegistryIds;
import com.mcchajian.rt.inventory.PlayerInventoryImpl;
import com.mcchajian.rt.player.PlayerRegistry;
import java.io.IOException;
import java.util.function.BooleanSupplier;
import net.kyori.adventure.inventory.Book;
import org.bukkit.GameMode;
import org.bukkit.Material;
import org.bukkit.event.player.PlayerEditBookEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.BookMeta;

/** One outstanding vanilla book editor per connection. Mutations run only on the primary tick. */
final class BookActions {
    private final McPlayer player;
    private Session pending;

    private record Session(PlayerInventoryImpl inventory, PlayerInventoryImpl.HandSlot source,
                           BooleanSupplier stillHeld, org.bukkit.World world, GameMode mode) {}

    BookActions(McPlayer player) { this.player = player; }

    void close() { pending = null; }

    String begin(EquipmentSlot hand) {
        var inventory = PlayerProtection.inventory(player);
        var source = inventory.handSlot(hand);
        if (source == null || source.before() == null) return "UNAVAILABLE";
        if (source.before().getType() == Material.WRITTEN_BOOK) {
            return "READ_BOOK";
        }
        if (source.before().getType() != Material.WRITABLE_BOOK || source.before().getAmount() != 1)
            return "UNAVAILABLE";
        // A writable book opens locally. Bind the eventual save to this exact stack.
        pending = new Session(inventory, source, inventory.watchHand(source), player.getWorld(), player.getGameMode());
        return "EDIT_BOOK";
    }

    private boolean valid(Session session) {
        return player.isOnline() && PlayerRegistry.get(player.getNetworkEntityId()) == player
                && player.getHealth() > 0 && !PlayerTeleports.transferring(player)
                && player.getWorld() == session.world && player.getGameMode() == session.mode
                && session.mode != GameMode.SPECTATOR && PlayerProtection.inventory(player) == session.inventory
                && session.stillHeld.getAsBoolean();
    }

    private boolean save(BookEdit edit) {
        var session = pending;
        close();
        if (session == null || edit == null || session.source.index() != edit.slot() || !valid(session)) return false;
        var before = session.source.before();
        var proposed = edit.proposal(before, player.getName());
        var plugins = BukkitBridge.pluginManager();
        if (plugins != null && PlayerEditBookEvent.getHandlerList().getRegisteredListeners().length != 0) {
            var event = new PlayerEditBookEvent(player, edit.slot(), (BookMeta)before.getItemMeta(),
                    (BookMeta)proposed.getItemMeta(), edit.title() != null);
            plugins.call(event);
            if (event.isCancelled() || !valid(session) || pending != null) return false;
            proposed.setType(event.isSigning() ? Material.WRITTEN_BOOK : Material.WRITABLE_BOOK);
            if (!proposed.setItemMeta(event.getNewBookMeta())) return false;
            if (event.isSigning()) {
                var meta = (BookMeta)proposed.getItemMeta();
                if (!meta.hasTitle()) return false;
                if (!meta.hasAuthor()) {
                    meta.setAuthor(player.getName());
                    proposed.setItemMeta(meta);
                }
            }
        }
        // Reject unrepresentable listener output before replacing the source.
        byte[] disk = ContainerStackCodec.encodeDiskStack(proposed);
        if (disk != null && disk.length > 1024 * 1024 || !valid(session)) return false;
        synchronized (session.inventory) {
            if (!session.stillHeld.getAsBoolean()) return false;
            session.inventory.setItem(session.source.index(), proposed);
        }
        return true;
    }

    static int handle(int entity, byte[] bytes) {
        var owner = PlayerRegistry.get(entity);
        if (owner == null) return -1;
        BookEdit parsed = null;
        try {
            parsed = BookEdit.parse(bytes);
        } catch (IOException | IllegalArgumentException invalid) {
            // Consume a stale/invalid editor once and resync the real hand.
        }
        final BookEdit edit = parsed;
        var result = Bootstrap.runMenuAction(entity, () -> owner.books.save(edit) ? "SAVED" : "REJECTED");
        return "SAVED".equals(result) ? edit.slot() : -1;
    }

    void show(Book book) {
        var stack = new ItemStack(Material.WRITTEN_BOOK);
        var meta = (BookMeta)stack.getItemMeta();
        meta.title(book.title()).author(book.author()).pages(book.pages());
        stack.setItemMeta(meta);
        show(stack);
    }

    void show(ItemStack book) {
        if (book == null || book.getType() != Material.WRITTEN_BOOK)
            throw new IllegalArgumentException("Expected a written book");
        int id = player.getNetworkEntityId();
        if (id <= 0 || PlayerRegistry.get(id) != player || !player.isOnline()) return;
        var bytes = ItemComponentCodec.encodePatch((ItemMetaImpl)book.getItemMeta());
        if (bytes.length > 1024 * 1024) throw new IllegalArgumentException("Book is too large to display");
        NativeBridge.openBookPreview(id, ItemRegistryIds.idOf(Material.WRITTEN_BOOK), bytes);
    }
}
