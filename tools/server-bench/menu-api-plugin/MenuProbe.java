package probe;

import org.bukkit.Bukkit;
import org.bukkit.Keyed;
import org.bukkit.Material;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.*;
import org.bukkit.inventory.*;
import org.bukkit.inventory.meta.Damageable;
import org.bukkit.plugin.java.JavaPlugin;

/** Compiled against Paper only. All clicks originate from the protocol client. */
public final class MenuProbe extends JavaPlugin implements Listener {
    private String mode = "normal", last = "none", closed = "none";
    private int calls;
    private InventoryView stale;
    private static String item(ItemStack stack) {
        return stack == null || stack.isEmpty() ? "-" : stack.getType() + "*" + stack.getAmount();
    }

    @Override public void onEnable() { Bukkit.getPluginManager().registerEvents(this, this); }

    private Inventory shared;
    private InventoryView proposed;
    private String observed = "none";
    private int opened;
    private boolean deny;

    @EventHandler public void onOpen(InventoryOpenEvent event) {
        if (!Bukkit.isPrimaryThread()) throw new AssertionError("off-thread open");
        if (mode.startsWith("open-")) {
            var inv = event.getInventory();
            var loc = inv.getLocation();
            if (loc == null || loc.getBlockX() != 2 || loc.getBlockY() != 221 || loc.getBlockZ() != 2)
                throw new AssertionError("proposed inventory location");
            proposed = event.getView();
            observed = inv.getType() + "/" + inv.getSize() + "/" + item(inv.getItem(0));
            if ("open-deny".equals(mode)) event.setCancelled(true);
            if ("open-edit".equals(mode)) {
                inv.setItem(1, new ItemStack(Material.OAK_LOG, 4));
                event.titleOverride(net.kyori.adventure.text.Component.text("Allowed"));
            }
        }
        if (event.getInventory() != shared) return;
        ++opened;
        if (deny) event.setCancelled(true);
        else event.titleOverride(net.kyori.adventure.text.Component.text("Shared 仓库"));
    }

    private void inspect(Player p) {
        var v = p.getOpenInventory();
        if (v.getTopInventory() != shared || v.getMenuType() != MenuType.GENERIC_9X6 ||
                !v.getTitle().equals("Shared 仓库") || !v.getOriginalTitle().equals("Original") ||
                !v.getTopInventory().getViewers().contains(p) ||
                v.convertSlot(53) != 53 || v.convertSlot(81) != 0 || v.countSlots() != 95)
            throw new AssertionError("shared view " + v.getTitle());
    }

    @EventHandler public void onClose(InventoryCloseEvent event) {
        closed = event.getReason() + "/" + event.getView().getType() + "/" + Bukkit.isPrimaryThread()
                + "/" + event.getPlayer().getName();
    }

    private int drags, drops;
    private String drag = "-", dropped = "-";

    @EventHandler public void onDrag(InventoryDragEvent event) {
        ++drags;
        try {
            var p = (Player) event.getWhoClicked();
            if (!Bukkit.isPrimaryThread() || p.getOpenInventory() != event.getView() ||
                    !event.getRawSlots().equals(event.getNewItems().keySet()))
                throw new AssertionError("drag view");
            var old = event.getOldCursor();
            drag = event.getType() + "/" + item(old) + "/" + item(event.getCursor()) + "/" +
                    new java.util.TreeSet<>(event.getInventorySlots());
            for (int raw : new java.util.TreeSet<>(event.getRawSlots()))
                drag += "/" + raw + "=" + item(event.getNewItems().get(raw));
            switch (mode) {
                case "drag-veto" -> event.setCancelled(true);
                case "drag-edit" -> event.setCursor(new ItemStack(Material.GOLD_INGOT, 3));
                case "drag-mutate" -> p.getInventory().setItem(12, new ItemStack(Material.IRON_INGOT, 4));
                case "drag-close" -> p.closeInventory();
            }
        } catch (Throwable failure) {
            failure.printStackTrace();
            drag = "ERROR " + failure;
            event.setCancelled(true);
        }
    }

    @EventHandler public void onDrop(org.bukkit.event.player.PlayerDropItemEvent event) {
        ++drops;
        var item = event.getItemDrop();
        dropped = item(item.getItemStack()) + "/" + Bukkit.isPrimaryThread() + "/" +
                event.getPlayer().getUniqueId().equals(item.getThrower());
        switch (mode) {
            case "drop-veto" -> event.setCancelled(true);
            case "drop-edit" -> event.getPlayer().getInventory().setItem(0, new ItemStack(Material.STONE, 3));
            case "drop-cursor" -> event.getPlayer().setItemOnCursor(new ItemStack(Material.GOLD_INGOT, 8));
        }
    }

    @EventHandler public void onClick(InventoryClickEvent event) {
        ++calls;
        try {
            var view = event.getView();
            var player = (Player) event.getWhoClicked();
            if (!Bukkit.isPrimaryThread() || player.getOpenInventory() != view || player != view.getPlayer()
                    || view.getBottomInventory() != player.getInventory() || !event.getViewers().contains(player)
                    || event.getInventory() != view.getTopInventory()
                    || event.getHandlers() != InventoryClickEvent.getHandlerList())
                throw new AssertionError("event identity");
            String recipe = "-";
            if (event instanceof CraftItemEvent craft) {
                if (craft.getRecipe() != craft.getInventory().getRecipe()) throw new AssertionError("recipe");
                recipe = ((Keyed) craft.getRecipe()).getKey().toString();
            }
            last = view.getType() + "/" + event.getRawSlot() + "/" + event.getSlot() + "/"
                    + event.getSlotType() + "/" + event.getClick() + "/" + event.getAction() + "/"
                    + event.getHotbarButton() + "/" + (event.getClickedInventory() == null ? "-"
                       : event.getClickedInventory() == event.getInventory() ? "top" : "bottom")
                    + "/" + item(event.getCurrentItem()) + "/" + item(event.getCursor()) + "/" + recipe;
            switch (mode) {
                case "creative-edit" -> {
                    if (!(event instanceof InventoryCreativeEvent)) throw new AssertionError("creative subclass");
                    event.setCursor(new ItemStack(Material.EMERALD, 6));
                }
                case "veto" -> event.setCancelled(true);
                case "replace" -> event.setCurrentItem(new ItemStack(Material.IRON_INGOT, 3));
                case "alias" -> event.getCurrentItem().setAmount(2);
                case "cursor" -> {
                    event.setCursor(new ItemStack(Material.GOLD_INGOT, 6));
                    event.setCancelled(true);
                }
                case "close" -> player.closeInventory();
            }
        } catch (Throwable ex) {
            ex.printStackTrace();
            last = "ERROR " + ex;
            event.setCancelled(true);
        }
    }

    @Override public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        try {
            var p = (Player) sender;
            switch (args[0]) {
                case "reset" -> {
                    p.getInventory().clear();
                    p.getInventory().setItem(0, new ItemStack(Material.OAK_LOG, 7));
                    p.getInventory().setItem(1, new ItemStack(Material.DIAMOND, 5));
                    mode = "normal";
                    last = closed = "none";
                    drag = dropped = "-";
                    calls = drags = drops = 0;
                    p.updateInventory();
                }
                case "mode" -> mode = args[1];
                case "seen" -> {
                    sender.sendMessage("MENU " + calls + " " + last + " " + closed);
                    return true;
                }
                case "gestures" -> {
                    sender.sendMessage("MENU drag " + drags + " " + drag + " drop " + drops + " " + dropped);
                    return true;
                }
                case "store" -> stale = p.getOpenInventory();
                case "stale" -> {
                    try {
                        stale.getTopInventory().setItem(1, new ItemStack(Material.DIAMOND, 8));
                        throw new AssertionError("expired view accepted");
                    } catch (IllegalStateException expected) {}
                }
                case "pocket" -> {
                    var v = p.getOpenInventory();
                    if (v.getType() != InventoryType.CRAFTING || v.countSlots() != 46 ||
                            v.convertSlot(5) != 39 || v.convertSlot(8) != 36 || v.convertSlot(9) != 9 ||
                            v.convertSlot(36) != 0 || v.convertSlot(45) != 40 || v.convertSlot(-999) != -999 ||
                            v.getInventory(-999) != null || v.getInventory(-1) != null ||
                            v.getSlotType(8) != InventoryType.SlotType.ARMOR ||
                            v.getSlotType(45) != InventoryType.SlotType.QUICKBAR ||
                            v.getSlotType(-999) != InventoryType.SlotType.OUTSIDE ||
                            v.getTopInventory().getHolder() != p ||
                            !v.getTitle().equals(v.getOriginalTitle()) || v.title() == null)
                        throw new AssertionError("bad pocket layout");
                }
                case "matrix" -> {
                    var grid = (CraftingInventory) p.getOpenInventory().getTopInventory();
                    grid.setMatrix(new ItemStack[]{new ItemStack(Material.OAK_LOG, 4)});
                    if (!item(grid.getResult()).equals("OAK_PLANKS*4") || grid.getRecipe() == null ||
                            grid.getMatrix().length != grid.getSize() - 1 ||
                            !item(grid.getStorageContents()[0]).equals("OAK_LOG*4"))
                        throw new AssertionError("matrix write-through");
                }
                case "sword" -> {
                    var sword = new ItemStack(Material.DIAMOND_SWORD);
                    var meta = (Damageable) sword.getItemMeta();
                    meta.setDamage(53);
                    sword.setItemMeta(meta);
                    p.setItemOnCursor(sword);
                    if (((Damageable) p.getOpenInventory().getCursor().getItemMeta()).getDamage() != 53)
                        throw new AssertionError("cursor patch");
                }
                case "clearhand" -> p.setItemOnCursor(null);
                case "close" -> p.closeInventory();
                case "block" -> {
                    var v = p.getOpenInventory();
                    var upper = v.getTopInventory();
                    var loc = upper.getLocation();
                    if (loc == null || loc.getBlockX() != 2 || loc.getBlockY() != 221 || loc.getBlockZ() != 2
                            || v.getType() != InventoryType.CHEST || v.countSlots() != 68
                            || v.convertSlot(27) != 9 || v.convertSlot(54) != 0 || v.convertSlot(62) != 8
                            || v.getSlotType(54) != InventoryType.SlotType.QUICKBAR)
                        throw new AssertionError("chest");
                    upper.setItem(0, new ItemStack(Material.DIAMOND, 7));
                }
                case "observed" -> {
                    sender.sendMessage("MENU open " + observed + "/" + (proposed == p.getOpenInventory()));
                    return true;
                }
                case "init" -> {
                    for (int bad : new int[]{-9, 0, 1, 8, 28, 63}) {
                        try {
                            Bukkit.createInventory(p, bad);
                            throw new AssertionError("invalid size " + bad);
                        } catch (IllegalArgumentException expected) {}
                    }
                    for (int n = 9; n <= 54; n += 9) {
                        var test = Bukkit.createInventory(null, n);
                        if (test.getSize() != n || test.getType() != InventoryType.CHEST ||
                                test.getHolder() != null || !test.isEmpty() || !test.getViewers().isEmpty())
                            throw new AssertionError("inventory defaults");
                    }
                    var chest = InventoryType.CHEST;
                    if (chest.getMenuType() != MenuType.GENERIC_9X3 || chest.getDefaultSize() != 27 ||
                            !chest.isCreatable() || InventoryType.CRAFTING.isCreatable() ||
                            !chest.getMenuType().getKey().toString().equals("minecraft:generic_9x3"))
                        throw new AssertionError("menu identity");
                    shared = Bukkit.createInventory(p, 54, net.kyori.adventure.text.Component.text("Original"));
                    if (shared.getHolder() != p || shared.getHolder(false) != p)
                        throw new AssertionError("holder");
                    shared.setItem(53, new ItemStack(Material.DIAMOND, 9));
                    shared.setItem(17, new ItemStack(Material.STONE, 12));
                    var sword = new ItemStack(Material.DIAMOND_SWORD);
                    var meta = (Damageable) sword.getItemMeta();
                    meta.setDamage(43);
                    sword.setItemMeta(meta);
                    shared.setItem(29, sword);
                    opened = 0;
                }
                case "deny" -> {
                    deny = true;
                    if (p.openInventory(shared) != null || opened != 1 || !shared.getViewers().isEmpty()
                            || p.getOpenInventory().getType() != InventoryType.CRAFTING)
                        throw new AssertionError("vetoed inventory opened");
                    deny = false;
                }
                case "shared" -> {
                    if (p.openInventory(shared) != p.getOpenInventory()) throw new AssertionError("view identity");
                    inspect(p);
                }
                case "title" -> {
                    var v = p.getOpenInventory();
                    v.setTitle("Renamed");
                    if (!v.getTitle().equals("Renamed") || !v.getOriginalTitle().equals("Original"))
                        throw new AssertionError("retitle");
                }
                case "alias" -> {
                    if (shared.getViewers().size() != 2 || opened != 3)
                        throw new AssertionError("viewer count");
                    shared.getItem(17).setAmount(31);
                }
                case "check" -> {
                    sender.sendMessage("MENU shared " + item(shared.getItem(53)) + "/" +
                            item(shared.getItem(17)) + "/" + item(shared.getItem(29)) + "/" +
                            shared.getViewers().size() + "/" + item(p.getItemOnCursor()));
                    return true;
                }
                case "allclose" -> {
                    if (shared.close() != 2 || !shared.getViewers().isEmpty())
                        throw new AssertionError("close viewers");
                }
                case "builder" -> {
                    var builder = MenuType.GENERIC_9X1.builder()
                            .title(net.kyori.adventure.text.Component.text("Single"));
                    var copy = builder.copy();
                    builder.title(net.kyori.adventure.text.Component.text("Discard"));
                    var v = copy.build(p);
                    v.getTopInventory().setItem(8, new ItemStack(Material.IRON_INGOT, 3));
                    v.open();
                    if (p.getOpenInventory() != v || v.getMenuType() != MenuType.GENERIC_9X1)
                        throw new AssertionError("builder identity");
                }
                case "openkind" -> {
                    var kind = InventoryType.valueOf(args[1]);
                    var inv = Bukkit.createInventory(p, kind, "By type");
                    inv.setItem(inv.getSize() - 1, new ItemStack(Material.IRON_INGOT, 3));
                    var view = p.openInventory(inv);
                    if (view.getType() != kind || view.getTopInventory() != inv)
                        throw new AssertionError("typed inventory");
                }
                default -> throw new IllegalArgumentException(args[0]);
            }
            sender.sendMessage("MENU " + args[0] + " ok");
        } catch (Throwable failure) {
            failure.printStackTrace();
            sender.sendMessage("PROBE ERROR " + failure);
        }
        return true;
    }
}
