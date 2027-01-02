package probe;

import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.Item;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.block.Block;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerItemHeldEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;

/** Use the survival shaft coordinates and the real hand slot involved in the original mis-refund. */
public final class PlacementReceiptProbe extends JavaPlugin implements Listener {
    private static final int X = 23, Y = 90, Z = -43;
    private static final Material TABLE = Material.CRAFTING_TABLE;
    private String mode = "none", error = "-";
    private int interacts, placements, breaks, vetoes, restored, first, last;
    private Player actor, mirror;
    private int arrived, selected;
    private boolean heldAfterWorld;

    @EventHandler public void arrival(PlayerChangedWorldEvent event) {
        if (event.getPlayer().getName().equals("ReceiptMirror")) ++arrived;
    }

    @EventHandler public void held(PlayerItemHeldEvent event) {
        if (event.getPlayer().getName().equals("ReceiptMirror") && event.getNewSlot() == 8) {
            ++selected;
            heldAfterWorld = arrived == 1 && Bukkit.isPrimaryThread();
        }
    }

    private int otherPlacements, otherVetoes, suppressions, slowMillis;
    private boolean breakTrial() {
        return mode.equals("slowcancel") || mode.equals("suppressrepeat") || mode.equals("suppressedrestore");
    }
    private static final NamespacedKey KEY = new NamespacedKey("receipt", "marker");
    private boolean creative() { return mode.contains("creative"); }
    private boolean tagged() { return mode.startsWith("tag") || mode.equals("offcancel"); }

    private ItemStack marked(String mark, int count) {
        ItemStack item = new ItemStack(TABLE, count);
        var meta = item.getItemMeta();
        meta.getPersistentDataContainer().set(KEY, PersistentDataType.STRING, mark);
        if (mode.equals("tagdrop")) {
            meta.getPersistentDataContainer().set(new NamespacedKey("receipt", "binary"),
                    PersistentDataType.BYTE_ARRAY, new byte[] {0, 1, -1, 42, -128});
            meta.displayName(net.kyori.adventure.text.Component.text("receipt-bound"));
            meta.lore(java.util.List.of(net.kyori.adventure.text.Component.text("overflow-proof")));
            meta.setUnbreakable(true);
            meta.setMaxStackSize(1);
            meta.setEnchantmentGlintOverride(true);
        }
        if (!item.setItemMeta(meta)) throw new IllegalStateException("Missing test metadata");
        if (mode.equals("tagdrop")) item.unsetData(io.papermc.paper.datacomponent.DataComponentTypes.GLIDER);
        return item;
    }

    private static String marker(ItemStack item) {
        if (item == null || item.getType() != TABLE || !item.hasItemMeta()) return "-";
        return item.getItemMeta().getPersistentDataContainer().getOrDefault(KEY, PersistentDataType.STRING, "-");
    }

    private void eventItem(ItemStack item, EquipmentSlot hand, String stage) {
        if (creative() || mode.equals("quantity") || mode.equals("tagmerge")) {
            check(item != null && item.getAmount() == (mode.equals("tagmerge") ? 3 : 4), stage + "-quantity");
        }
        if (!tagged()) return;
        check("debited".equals(marker(item)), stage + "-components");
        check(hand == (mode.equals("offcancel") ? EquipmentSlot.OFF_HAND : EquipmentSlot.HAND), stage + "-hand");
    }

    @Override public void onEnable() {
        getServer().getPluginManager().registerEvents(this, this);
    }

    private void check(boolean ok, String stage) {
        if (!ok && error.equals("-")) error = stage;
    }

    private boolean target(Player player, Block block, int y) {
        return player == actor && block != null && block.getWorld() == actor.getWorld() &&
                block.getX() == X && block.getY() == y && block.getZ() == Z;
    }

    private void mark() {
        last = Bukkit.getCurrentTick();
        if (first == 0) first = last;
        check(Bukkit.isPrimaryThread(), "thread");
    }

    @EventHandler public void interact(PlayerInteractEvent event) {
        if (event.getAction() != Action.RIGHT_CLICK_BLOCK ||
                !target(event.getPlayer(), event.getClickedBlock(), Y - 1)) return;
        mark();
        ++interacts;
        check(event.getItem() != null && event.getItem().getType() == TABLE, "interact-item");
        eventItem(event.getItem(), event.getHand(), "interact");
        if (mode.equals("tagged")) event.getItem().setItemMeta(null);
        if (mode.equals("interact")) {
            event.setCancelled(true);
            ++vetoes;
        }
    }

    private void restore(Block block) {
        check(block.getType() == TABLE, "not-placed");
        block.setType(Material.AIR, false);
        check(block.getType().isAir(), "not-cleared");
        ++restored;
        mark();
    }

    @EventHandler public void place(BlockPlaceEvent event) {
        if (mirror != null && event.getPlayer() == mirror) {
            Block site = event.getBlockPlaced();
            check(site.getWorld() == mirror.getWorld() && site.getWorld() != actor.getWorld()
                    && site.getX() == X && site.getY() == Y && site.getZ() == Z &&
                    event.getItemInHand().getType() == TABLE && !event.isCancelled(), "mirror-placement");
            ++otherPlacements;
            if (mode.equals("mirror")) {
                event.setCancelled(true);
                ++otherVetoes;
            } else {
                site.setType(Material.AIR, false);
            }
            mark();
            return;
        }
        if (!target(event.getPlayer(), event.getBlockPlaced(), Y)) return;
        mark();
        ++placements;
        Material old = mode.equals("grass") ? Material.SHORT_GRASS : Material.AIR;
        check(interacts == placements && !event.isCancelled() && event.getBlockReplacedState().getType() == old
                && event.getItemInHand().getType() == TABLE, "place-order");
        eventItem(event.getItemInHand(), event.getHand(), "placed");
        if (creative()) {
            if (mode.endsWith("cancel")) {
                event.setCancelled(true);
                ++vetoes;
            }
            return;
        }
        if (mode.equals("menurefund")) {
            delay();
            actor.getInventory().setItem(8, new ItemStack(Material.STONE, 7));
            event.setCancelled(true);
            ++vetoes;
            return;
        }
        if (tagged() || mode.equals("plainfull")) {
            if (mode.equals("tagquit") || mode.equals("tagquitaccepted")) delay();
            if (mode.equals("tagged")) event.getItemInHand().setItemMeta(null);
            if (mode.equals("tagaccept") || mode.equals("tagquitaccepted")) {
                restore(event.getBlockPlaced());
                return;
            }
            var inv = actor.getInventory();
            switch (mode) {
                case "tagreplace" -> inv.setItem(8, marked("different", 1));
                case "tagfull" -> inv.setItem(8, marked("debited", 64));
                case "plainfull" -> inv.setItem(8, new ItemStack(TABLE, 64));
                case "tagshift" -> inv.setHeldItemSlot(7);
                case "tagdrop" -> {
                    for (int i = 0; i < 36; ++i) inv.setItem(i, new ItemStack(Material.STONE, 64));
                }
            }
            event.setCancelled(true);
            ++vetoes;
            return;
        }
        if (mode.startsWith("queued")) {
            delay();
            if (mode.equals("queuedcancel")) {
                event.setCancelled(true);
                ++vetoes;
            }
            return;
        }
        if (mode.equals("quantity")) {
            event.setCancelled(true);
            ++vetoes;
        } else if (mode.equals("canbuild")) {
            event.setBuild(false);
            check(!event.canBuild() && !event.isCancelled(), "build-veto");
            ++vetoes;
        } else if (mode.equals("mirrorcancel") || mode.equals("cancel") || mode.equals("both") || mode.equals("retry") && placements == 1 ||
                mode.equals("mixed") && placements == 2) {
            event.setCancelled(true);
            ++vetoes;
        } else if (mode.equals("mirror") || mode.equals("air") || mode.equals("mixed") && placements == 1) {
            restore(event.getBlockPlaced());
        } else if (mode.equals("later")) {
            Block block = event.getBlockPlaced();
            getServer().getScheduler().runTaskLater(this, () -> restore(block), 2);
        } else if (mode.equals("previous") || mode.equals("grass")) {
            Block block = event.getBlockPlaced();
            block.setBlockData(event.getBlockReplacedState().getBlockData(), false);
            check(block.getType() == old, "previous-state");
            ++restored;
        }
    }

    private void delay() {
        long start = System.nanoTime();
        try {
            Thread.sleep(800);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            check(false, "interrupted");
        }
        slowMillis = (int) ((System.nanoTime() - start) / 1_000_000L);
    }

    @EventHandler public void broken(BlockBreakEvent event) {
        if (mode.startsWith("queued") && event.getPlayer().getName().equals("ReceiptReader")) {
            var site = event.getBlock();
            check(site.getX() == X && site.getY() == Y && site.getZ() == Z &&
                    site.getType() == TABLE && slowMillis >= 700, "out-of-order-break");
            mark();
            ++breaks;
            return;
        }
        if (!target(event.getPlayer(), event.getBlock(), Y)) return;
        mark();
        ++breaks;
        check(!event.isCancelled(), "prior-veto");
        if (mode.equals("slowcancel") && breaks == 1) {
            // Exceed the old 600 ms observation deadline while this exact event is in flight.
            delay();
            event.setCancelled(true);
            ++vetoes;
        } else if ((mode.equals("suppressrepeat") || mode.equals("suppressedrestore")) && breaks == 1) {
            event.setDropItems(false);
            ++suppressions;
            if (mode.equals("suppressedrestore")) {
                actor.getWorld().getBlockAt(X, Y, Z).setType(TABLE, false);
                ++restored;
            }
        } else if (mode.equals("breakveto") && breaks == 1) {
            event.setCancelled(true);
            ++vetoes;
        }
    }

    @Override public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        try {
            if (args.length == 3 && args[0].equals("arm")) {
                actor = Bukkit.getPlayerExact("ReceiptRunner");
                if (actor == null) throw new IllegalStateException("No builder");
                if (!actor.getWorld().getBlockAt(X, Y, Z).getType().isAir()) {
                    throw new IllegalStateException("Uncleared worksite");
                }
                mode = args[1];
                if (mode.equals("grass")) {
                    actor.getWorld().getBlockAt(X, Y - 1, Z).setType(Material.GRASS_BLOCK, false);
                    actor.getWorld().getBlockAt(X, Y, Z).setType(Material.SHORT_GRASS, false);
                }
                mirror = mode.startsWith("mirror") ? Bukkit.getPlayerExact("ReceiptMirror") : null;
                otherPlacements = otherVetoes = suppressions = slowMillis = 0;
                if (mirror != null) {
                    check(arrived == 1 && selected == 1 && heldAfterWorld &&
                            mirror.getInventory().getHeldItemSlot() == 8, "arrival-before-first-input");
                    check(actor.getWorld() != mirror.getWorld(), "world-isolation");
                    var world = mirror.getWorld();
                    world.getBlockAt(X, Y - 1, Z).setType(Material.STONE, false);
                    world.getBlockAt(X, Y, Z).setType(Material.AIR, false);
                    mirror.getInventory().setItem(8, new ItemStack(TABLE, 4));
                    mirror.updateInventory();
                }
                interacts = placements = breaks = vetoes = restored = first = last = 0;
                actor.getInventory().clear();
                int amount = Integer.parseInt(args[2]);
                if (mode.equals("offcancel")) {
                    actor.getInventory().setItemInOffHand(marked("debited", amount));
                    actor.getInventory().setItem(8, new ItemStack(Material.STONE, 3));
                } else {
                    actor.getInventory().setItem(8, tagged() ? marked("debited", amount) : new ItemStack(TABLE, amount));
                }
                actor.getInventory().setItem(7, new ItemStack(Material.DIAMOND_AXE));
                if (mode.equals("menurefund")) {
                    actor.getWorld().getBlockAt(X + 1, Y, Z).setType(TABLE, false);
                }
                if (mode.equals("invalidated") || mode.equals("menurefund")) {
                    actor.getInventory().setItem(9, new ItemStack(Material.COBBLESTONE, 5));
                }
                actor.updateInventory();
            } else if (args.length == 1 && args[0].equals("removeother")) {
                check(mode.equals("menurefund"), "unrelated-menu");
                actor.getWorld().getBlockAt(X + 1, Y, Z).setType(Material.AIR, false);
            } else if (args.length == 1 && args[0].equals("rejoin")) {
                var current = Bukkit.getPlayerExact("ReceiptRunner");
                check(current != null && actor != current && actor.getUniqueId().equals(current.getUniqueId()),
                        "not-a-new-session");
                actor = current;
            } else if (args.length == 1 && args[0].equals("space")) {
                check(mode.equals("tagdrop") && placements == 1 && vetoes == 1, "space-order");
                actor.getInventory().clear(0);
                actor.updateInventory();
            } else if (args.length == 1 && args[0].equals("invalidate")) {
                check(mode.equals("invalidated") && placements == 1 && restored == 0, "invalidate-order");
                restore(actor.getWorld().getBlockAt(X, Y, Z));
            }
            var inventory = actor.getInventory();
            var hotbar = inventory.getItem(8);
            int total = 0, supplies = 0, marked = 0, overflow = 0, dropped = 0;
            for (ItemStack item : inventory.getContents()) {
                if (item != null && item.getType() == TABLE) {
                    total += item.getAmount();
                    if (marker(item).equals("debited")) marked += item.getAmount();
                    if (mode.equals("tagdrop")) check(item.isSimilar(marked("debited", 1)), "recovered-metadata");
                    check(item.getAmount() <= item.getMaxStackSize(), "overstack");
                }
                if (item != null && item.getType() == Material.COBBLESTONE) supplies += item.getAmount();
            }
            int count = hotbar == null || hotbar.isEmpty() ? 0 : hotbar.getAmount();
            if (!tagged() && !mode.equals("plainfull") && !mode.equals("menurefund") && !breakTrial()) {
                check(count == total && (count == 0 || hotbar.getType() == TABLE), "unexpected-refund-slot");
            }
            ItemStack spare = inventory.getItem(0);
            if (spare != null && spare.getType() == TABLE) overflow = spare.getAmount();
            if (mode.equals("tagdrop")) {
                for (Item entity : actor.getWorld().getEntitiesByClass(Item.class)) {
                    var stack = entity.getItemStack();
                    if (stack.getType() != TABLE) continue;
                    check(actor.getUniqueId().equals(entity.getOwner()), "refund-owner");
                    check(stack.isSimilar(marked("debited", 1)), "refund-entity-components");
                    dropped += stack.getAmount();
                }
            }
            var tool = inventory.getItem(7);
            int wear = tool != null && tool.getItemMeta() instanceof org.bukkit.inventory.meta.Damageable meta
                    ? meta.getDamage() : 0;
            sender.sendMessage("REC mode=" + mode + " interact=" + interacts + " place=" + placements +
                    " break=" + breaks + " veto=" + vetoes + " restored=" + restored +
                    " first=" + first + " last=" + last + " now=" + Bukkit.getCurrentTick() +
                    " block=" + actor.getWorld().getBlockAt(X, Y, Z).getType() +
                    " count=" + count + " held=" + inventory.getHeldItemSlot() + " supplies=" + supplies +
                    " slow=" + slowMillis + " nodrop=" + suppressions + " wear=" + wear +
                    " total=" + total + " marked=" + marked + " marker=" + marker(hotbar) +
                    " overflow=" + overflow + " dropped=" + dropped +
                    " other=" + otherPlacements + " otherveto=" + otherVetoes +
                    " otherblock=" + (mirror == null ? "-" : mirror.getWorld().getBlockAt(X, Y, Z).getType()) +
                    " othercount=" + (mirror == null ? 0 : mirror.getInventory().getItem(8).getAmount()) +
                    " errors=" + error + " end");
        } catch (RuntimeException | LinkageError failure) {
            failure.printStackTrace();
            sender.sendMessage("PROBE ERROR " + failure);
        }
        return true;
    }
}
