package probe;

import io.papermc.paper.datacomponent.DataComponentTypes;
import io.papermc.paper.datacomponent.item.WrittenBookContent;
import io.papermc.paper.text.Filtered;
import net.kyori.adventure.inventory.Book;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerEditBookEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.BookMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;

/** Exercise a live book editor using public Paper signatures only. */
@SuppressWarnings({"deprecation", "removal"})
public final class BookProbe extends JavaPlugin implements Listener {
    private static final NamespacedKey OWNER = new NamespacedKey("astrium", "scribe");
    private String mode = "normal", error = "-";
    private int calls, slot = -1;

    @Override public void onEnable() {
        Bukkit.getPluginManager().registerEvents(this, this);
    }

    private static void check(boolean value, String reason) {
        if (!value) throw new AssertionError(reason);
    }

    @EventHandler public void use(PlayerInteractEvent event) {
        if (mode.equals("deny") && event.getItem() != null &&
                (event.getItem().getType() == Material.WRITABLE_BOOK ||
                 event.getItem().getType() == Material.WRITTEN_BOOK)) event.setCancelled(true);
    }

    @EventHandler public void edit(PlayerEditBookEvent event) {
        ++calls;
        slot = event.getSlot();
        try {
            check(Bukkit.isPrimaryThread(), "off-thread");
            var inv = event.getPlayer().getInventory();
            var before = inv.getItem(slot);
            check(before != null && before.getType() == Material.WRITABLE_BOOK, "source");
            var old = event.getPreviousBookMeta();
            var next = event.getNewBookMeta();
            check(old.getPages().equals(((BookMeta)before.getItemMeta()).getPages()), "original-pages");
            old.setPages("noalias");
            check(!old.getPages().equals(event.getPreviousBookMeta().getPages()), "old-alias");
            if (event.isSigning()) {
                check(event.getPlayer().getName().equals(next.getAuthor()), "author");
                check(next.getGeneration() == BookMeta.Generation.ORIGINAL, "generation");
                if (next.hasPages()) check(next.page(1).clickEvent() == null, "interpreted-player-text");
            }
            if ("cancel".equals(mode)) event.setCancelled(true);
            if ("replace".equals(mode)) inv.setItem(slot, new ItemStack(Material.APPLE, 2));
            if ("equal".equals(mode)) inv.setItem(slot, before.clone());
            if ("switch".equals(mode)) inv.setHeldItemSlot(3);
            if ("unsign".equals(mode)) event.setSigning(false);
            if ("rewrite".equals(mode)) {
                next.setTitle("Listener");
                next.setAuthor("Editor");
                next.page(1, Component.text("Revised", NamedTextColor.AQUA));
                check(!"Listener".equals(event.getNewBookMeta().getTitle()), "new-alias");
                event.setNewBookMeta(next);
                next.setTitle("late");
                check("Listener".equals(event.getNewBookMeta().getTitle()), "write-alias");
            }
        } catch (Throwable t) {
            t.printStackTrace();
            error = t.toString().replace(' ', '_');
            event.setCancelled(true);
        }
    }

    private static ItemStack draft(Player owner) {
        var item = new ItemStack(Material.WRITABLE_BOOK);
        var meta = (BookMeta)item.getItemMeta();
        meta.addPage("initial");
        meta.getPersistentDataContainer().set(OWNER, PersistentDataType.STRING, owner.getName());
        item.setItemMeta(meta);
        return item;
    }

    @Override public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof Player player)) return false;
        var inv = player.getInventory();
        String action = args[0];
        switch (action) {
            case "seed" -> {
                inv.clear();
                inv.setHeldItemSlot(0);
                inv.setItem(0, draft(player));
                inv.setItem(4, new ItemStack(Material.WRITABLE_BOOK));
                inv.setItemInOffHand(draft(player));
                player.updateInventory();
                mode = "normal";
                calls = 0;
                slot = -1;
            }
            case "mode" -> mode = args[1];
            case "check" -> {
                var item = inv.getItem(Integer.parseInt(args[1]));
                check(item != null && item.getType().name().equals(args[2]), "type");
                var meta = (BookMeta)item.getItemMeta();
                check(player.getName().equals(meta.getPersistentDataContainer()
                        .get(OWNER, PersistentDataType.STRING)), "pdc");
                check(meta.getPageCount() == Integer.parseInt(args[3]), "pages");
                check(args[4].equals(meta.hasTitle() ? meta.getTitle() : "-"), "title");
                check(args[5].equals(meta.hasAuthor() ? meta.getAuthor() : "-"), "author");
                check(args[6].equals(meta.page(1).equals(Component.text("Revised", NamedTextColor.AQUA))
                        ? "aqua" : meta.getPage(1)), "first");
            }
            case "preview" -> {
                var fake = new ItemStack(Material.WRITTEN_BOOK);
                fake.setData(DataComponentTypes.WRITTEN_BOOK_CONTENT,
                        WrittenBookContent.writtenBookContent(Filtered.of("Preview", "Alternative"), "Paper")
                        .generation(1).resolved(true).addFilteredPage(Filtered.of(Component.text("page"),
                                Component.text("alternate"))));
                player.openBook(fake);
            }
            case "adventure" -> player.openBook(Book.book(Component.text("Story"), Component.text("Reader"),
                    Component.text("shown")));
            case "state" -> {}
            default -> { return false; }
        }
        player.sendMessage("BOOK " + action + " count=" + calls + " slot=" + slot + " error=" + error);
        return true;
    }
}
