package probe;

import java.util.*;
import net.kyori.adventure.text.Component;
import org.bukkit.*;
import org.bukkit.block.*;
import org.bukkit.command.*;
import org.bukkit.entity.Player;
import org.bukkit.inventory.*;
import org.bukkit.inventory.meta.Damageable;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;

/** No implementation classes. Linked against Paper by an isolated host. */
public final class TileProbe extends JavaPlugin {
    private static final NamespacedKey NOTE = new NamespacedKey("tileprobe", "note");
    private static final NamespacedKey COUNT = new NamespacedKey("tileprobe", "count");
    private static final String LABEL = "仓库 ⚒";
    private Inventory retained;
    private Container expired;
    private int checks;

    private void check(boolean ok, String message) {
        checks++;
        if (!ok) throw new AssertionError(message);
    }

    private void item(ItemStack actual, Material type, int amount) {
        check(actual != null && actual.getType() == type && actual.getAmount() == amount,
                "expected " + type + "*" + amount + " got " + actual);
    }

    private static ItemStack blade() {
        var stack = new ItemStack(Material.DIAMOND_SWORD);
        var meta = (Damageable) stack.getItemMeta();
        meta.setDamage(53);
        stack.setItemMeta(meta);
        return stack;
    }

    private void inspect(Chest chest, boolean hasNote) {
        check(chest.isPlaced() && chest.isSnapshot(), "snapshot");
        check(chest.getBlockInventory().getSize() == 27 && chest.getInventory().getSize() == 27, "single size");
        check(chest.getInventory().getHolder(false) instanceof Chest holder && !holder.isSnapshot(), "live holder");
        check(chest.getBlockInventory().getHolder() instanceof Chest copy && copy.isSnapshot(), "frozen holder");
        check(chest.getInventory().getLocation().getBlockX() == 2, "placed location");
        var data = chest.getPersistentDataContainer();
        check(hasNote == data.has(NOTE), "presence");
        if (hasNote) {
            check(LABEL.equals(data.get(NOTE, PersistentDataType.STRING)), "text");
            check(Objects.equals(data.get(COUNT, PersistentDataType.LONG), 314159265358979L), "long");
            check(Component.text(LABEL).equals(chest.customName()), "name " + chest.customName());
        }
        var contents = chest.getBlockInventory();
        item(contents.getItem(0), Material.DIAMOND, 7);
        item(contents.getItem(10), Material.OAK_LOG, 11);
        item(contents.getItem(26), Material.DIAMOND_SWORD, 1);
        check(((Damageable) contents.getItem(26).getItemMeta()).getDamage() == 53, "durability");
    }

    private void single(Block block) {
        check(block.getState() instanceof Chest, "not a chest " + block.getState().getClass());
        var state = (Chest) block.getState();
        var frozen = state.getSnapshotInventory();
        var live = state.getInventory();
        check(frozen.isEmpty() && live.isEmpty() && !state.isBlocked(), "fresh");
        frozen.setItem(0, new ItemStack(Material.DIAMOND, 7));
        frozen.setItem(26, blade());
        state.customName(Component.text(LABEL));
        state.getPersistentDataContainer().set(NOTE, PersistentDataType.STRING, LABEL);
        state.getPersistentDataContainer().set(COUNT, PersistentDataType.LONG, 314159265358979L);
        check(live.isEmpty() && !((Chest) block.getState()).getPersistentDataContainer().has(NOTE), "leaked");
        check(state.update(), "snapshot commit");
        item(live.getItem(0), Material.DIAMOND, 7);
        var stale = (Chest) block.getState();
        var stashed = stale.getSnapshotInventory();
        stashed.clear();
        stale.customName(Component.text("Rejected"));
        live.setItem(10, new ItemStack(Material.OAK_LOG, 15));
        live.getItem(10).setAmount(11);
        check(!stale.update(), "accepted stale transaction");
        check(frozen.getItem(10) == null, "snapshot followed live inventory");
        var now = (Chest) block.getState();
        inspect(now, true);
        Container detached = (Container) now.copy();
        check(!detached.isPlaced() && detached.getInventory().getLocation() == null, "unplaced");
        detached.getInventory().clear();
        detached.getPersistentDataContainer().remove(NOTE);
        check(detached.update() && detached.getSnapshotInventory().isEmpty(), "detached update");
        inspect((Chest) block.getState(), true);
    }

    private void typed(Block block, String kind) {
        var container = (Container) block.getState();
        var frozen = container.getSnapshotInventory();
        var live = container.getInventory();
        check(container.getType().name().equals(kind), "block type " + container.getType());
        check(frozen.getType() == live.getType() && frozen.getSize() == live.getSize(), "shape");
        check(live.getViewers().isEmpty() && live.close() == 0, "no viewers");
        switch (kind) {
            case "FURNACE", "SMOKER", "BLAST_FURNACE" -> {
                var oven = (Furnace) container;
                var inv = oven.getInventory();
                check((oven instanceof Smoker) == kind.equals("SMOKER"), "smoker");
                check((oven instanceof BlastFurnace) == kind.equals("BLAST_FURNACE"), "blast");
                check(inv.getHolder().getType() == container.getType() && inv.getSize() == 3, "holder");
                check(inv.isFuel(new ItemStack(Material.COAL)) && inv.isFuel(new ItemStack(Material.OAK_LOG))
                        && !inv.isFuel(null) && !inv.isFuel(new ItemStack(Material.STONE)), "fuel");
                check(inv.canSmelt(new ItemStack(Material.RAW_IRON)) != (oven instanceof Smoker), "raw iron");
                check(inv.canSmelt(new ItemStack(Material.BEEF)) != (oven instanceof BlastFurnace), "beef");
                check(!inv.canSmelt(null) && !inv.canSmelt(new ItemStack(Material.DIAMOND_SWORD)), "bad input");
                var stored = oven.getSnapshotInventory();
                stored.setResult(new ItemStack(Material.IRON_INGOT, 2));
                stored.setFuel(new ItemStack(Material.COAL, 3));
                check(oven.update() && inv.getSmelting() == null, "furnace snapshot");
                item(inv.getResult(), Material.IRON_INGOT, 2);
                item(inv.getFuel(), Material.COAL, 3);
            }
            case "BREWING_STAND" -> {
                var brew = (BrewingStand) container;
                brew.setFuelLevel(13);
                var inv = brew.getInventory();
                check(inv.getSize() == 5 && inv.getHolder() != null, "brewer");
                brew.getSnapshotInventory().setIngredient(new ItemStack(Material.NETHER_WART, 7));
                check(brew.update() && ((BrewingStand) block.getState()).getFuelLevel() == 13, "brew fuel");
                item(inv.getIngredient(), Material.NETHER_WART, 7);
                check(inv.getFuel() == null, "fuel slot");
            }
            case "HOPPER" -> {
                var hopper = (Hopper) container;
                check(live.getSize() == 5, "hopper size");
                hopper.setTransferCooldown(320);
                check(hopper.update(), "timer only");
                check(((Hopper) block.getState()).getTransferCooldown() > 200, "cooldown ignored");
            }
            default -> {
                check(switch (kind) {
                    case "BARREL" -> container instanceof Barrel;
                    case "DISPENSER" -> container instanceof Dispenser;
                    case "DROPPER" -> container instanceof Dropper;
                    case "SHULKER_BOX" -> container instanceof ShulkerBox box && box.getColor() == null;
                    case "LIGHT_BLUE_SHULKER_BOX" -> container instanceof ShulkerBox box && box.getColor() == DyeColor.LIGHT_BLUE;
                    case "TRAPPED_CHEST" -> container instanceof Chest;
                    default -> false;
                }, "wrong subclass");
                int n = live.getSize();
                check(n == (container instanceof Dropper || container instanceof Dispenser ? 9 : 27), "size");
                frozen.setItem(n - 1, new ItemStack(Material.APPLE, 2));
                check(live.isEmpty() && container.update(), "staged");
                item(live.getItem(n - 1), Material.APPLE, 2);
            }
        }
        var current = (Container) block.getState(false);
        check(!current.isSnapshot(), "getState(false)");
        current.getPersistentDataContainer().set(NOTE, PersistentDataType.STRING, kind);
        check(kind.equals(((TileState) block.getState()).getPersistentDataContainer()
                .get(NOTE, PersistentDataType.STRING)), "direct tag");
    }

    private void pair(Block block, boolean write) {
        var left = (Chest) block.getState();
        var right = (Chest) block.getRelative(1, 0, 0).getState();
        check(left.getBlockInventory().getSize() == 27 && left.getSnapshotInventory().getSize() == 27, "half");
        var combined = (DoubleChestInventory) left.getInventory();
        check(combined.getSize() == 54 && right.getInventory().getSize() == 54, "double");
        var both = combined.getHolder();
        check(both.getInventory() == combined && both.getX() == 6.5 && both.getY() == 221, "center");
        check(((Chest) both.getLeftSide()).getX() == 7 && ((Chest) both.getRightSide(false)).getX() == 6, "order");
        if (write) {
            var patch = new ItemStack[54];
            patch[26] = blade();
            patch[27] = new ItemStack(Material.STONE, 41);
            patch[53] = new ItemStack(Material.DIAMOND, 3);
            combined.setContents(patch);
        }
        item(right.getBlockInventory().getItem(26), Material.DIAMOND_SWORD, 1);
        item(left.getBlockInventory().getItem(0), Material.STONE, 41);
        item(right.getInventory().getItem(53), Material.DIAMOND, 3);
        check(combined.getLeftSide().getLocation().getBlockX() == 7 && combined.getRightSide().getLocation()
                .getBlockX() == 6, "split");
    }

    // All calls in a round must execute before the host drains any queued
    // ordinary writes. No commands or scheduler turns between mutations.
    private void replace(Block block, Material kind, Material next) {
        block.setType(kind,false);
        check(block.getState() instanceof Container, "new "+kind+" has no container");
        var seed=(Container)block.getState();
        seed.getPersistentDataContainer().set(NOTE,PersistentDataType.STRING,kind.name());
        int slot = kind==Material.BREWING_STAND ? 3 : 0;
        Material input = slot==3 ? Material.NETHER_WART : Material.DIAMOND;
        Material output = slot==3 ? Material.NETHER_WART : Material.EMERALD;
        seed.getSnapshotInventory().setItem(slot,new ItemStack(input));
        check(seed.update(false,false), "cannot seed "+kind);
        var old=(Container)block.getState();
        var live=old.getInventory();
        item(live.getItem(slot),input,1);
        old.getSnapshotInventory().setItem(slot,new ItemStack(input,4));
        if (next==kind) block.setType(Material.AIR,false);
        block.setType(next,false);
        check(block.getType()==next && block.getState() instanceof Container,"replacement "+kind);
        var replacement=(Container)block.getState();
        check(!replacement.getPersistentDataContainer().has(NOTE),"inherited metadata "+kind);
        check(replacement.getSnapshotInventory().isEmpty(), "inherited slots "+kind);
        check(!old.update(true,false),"expired snapshot "+kind);
        try {
            live.setItem(slot,new ItemStack(input,4));
            throw new AssertionError("expired inventory "+kind);
        } catch (IllegalStateException expected) {}
        var current=(Container)block.getState();
        current.getPersistentDataContainer().set(NOTE,PersistentDataType.STRING,next.name());
        current.getSnapshotInventory().setItem(slot,new ItemStack(output));
        check(current.update(false,false),"new owner "+next);
        item(((Container)block.getState()).getInventory().getItem(slot),output,1);
    }

    private void allContainers(Block block) {
        for (var type : List.of(Material.CHEST,Material.TRAPPED_CHEST,Material.BARREL,Material.FURNACE,
                Material.SMOKER,Material.BLAST_FURNACE,Material.DISPENSER,Material.DROPPER,
                Material.BREWING_STAND,Material.HOPPER,Material.SHULKER_BOX)) {
            replace(block,type,type);
            block.setType(Material.AIR,false);
        }
        for (var color : DyeColor.values()) {
            var type=Material.valueOf(color.name()+"_SHULKER_BOX");
            replace(block,type,type);
            block.setType(Material.AIR,false);
        }
        replace(block,Material.RED_SHULKER_BOX,Material.BLUE_SHULKER_BOX);
    }

    private void verifyReplacement(Block block) {
        check(block.getType()==Material.BLUE_SHULKER_BOX,"final color");
        var box=(ShulkerBox)block.getState();
        check(block.getType().name().equals(box.getPersistentDataContainer().get(NOTE,PersistentDataType.STRING)),
                "new marker");
        item(box.getInventory().getItem(0), Material.EMERALD,1);
    }

    private void gateway(Block block) {
        block.setType(Material.END_GATEWAY,false);
        var original=(EndGateway)block.getState();
        original.setExitLocation(block.getRelative(6,0,0).getLocation());
        original.setAge(71);
        original.getPersistentDataContainer().set(NOTE,PersistentDataType.STRING,"old");
        check(original.update(false,false),"gateway init");
        var loaded=(EndGateway)block.getState();
        check(loaded.getAge()==71 && loaded.getExitLocation()!=null,"gateway write");
        block.setType(Material.AIR,false);
        block.setType(Material.END_GATEWAY,false);
        check(!loaded.update(false,false),"gateway stale");
        emptyGateway(block);
        // Physical replacement with identical NBT used to defeat document-only CAS.
        var stale=(EndGateway)block.getState();
        var live=(EndGateway)block.getState(false);
        var pdc=live.getPersistentDataContainer();
        var copy=(EndGateway)loaded.copy(block.getLocation());
        block.setType(Material.AIR,false);
        block.setType(Material.END_GATEWAY,false);
        check(!stale.update(false,false),"identical gateway no-op");
        stale.setAge(444);
        check(!stale.update(true,false),"identical gateway forced update");
        check(!copy.update(true,false),"identical gateway copy destination");
        try {
            live.setExactTeleport(true);
            check(false,"detached gateway live setter");
        } catch (IllegalStateException expected) { checks++; }
        try {
            pdc.set(NOTE,PersistentDataType.STRING,"stale");
            check(false,"detached gateway retained PDC");
        } catch (IllegalStateException expected) { checks++; }
        try {
            live.getAge();
            check(false,"detached gateway live read");
        } catch (IllegalStateException expected) { checks++; }
        emptyGateway(block);
        var present=(EndGateway)block.getState(false);
        var written=(EndGateway)block.getState();
        written.setAge(49);
        check(written.update() && present.getAge()==49,"live gateway lost during edit");
        present.setAge(0);
        emptyGateway(block);
    }
    private void emptyGateway(Block block) {
        var fresh=(EndGateway)block.getState();
        check(fresh.getExitLocation()==null && fresh.getAge()==0 &&
                !fresh.getPersistentDataContainer().has(NOTE),"gateway inherited old data");
    }

    @Override public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        try {
            var p = (Player) sender;
            var block = p.getWorld().getBlockAt(Integer.parseInt(args[1]), 221, 2);
            checks = 0;
            switch (args[0]) {
                case "replace" -> allContainers(block);
                case "replaced" -> verifyReplacement(block);
                case "gateway" -> gateway(block);
                case "gatewayread" -> emptyGateway(block);
                case "single" -> single(block);
                case "read" -> inspect((Chest) block.getState(), true);
                case "clear" -> {
                    var chest = (Chest) block.getState();
                    chest.getPersistentDataContainer().remove(COUNT);
                    chest.getPersistentDataContainer().remove(NOTE);
                    chest.customName(null);
                    check(chest.update() && ((Chest) block.getState()).customName() == null, "erase");
                    inspect((Chest) block.getState(), false);
                }
                case "typed" -> typed(block, args[2]);
                case "pair" -> pair(block, true);
                case "reopen" -> pair(block, false);
                case "retain" -> {
                    expired = (Container) block.getState();
                    retained = expired.getInventory();
                    expired.getSnapshotInventory().setItem(0, blade());
                    check(retained.getSize() == 27, "retained");
                }
                case "stale" -> {
                    check(!expired.update(true), "replaced snapshot committed");
                    try {
                        retained.setItem(0, new ItemStack(Material.STONE));
                        throw new AssertionError("replaced live handle accepted");
                    } catch (IllegalStateException expected) {}
                    check(((Chest) block.getState()).getInventory().isEmpty(), "leaked write");
                }
                case "named" -> {
                    var chest = (Chest) block.getState();
                    chest.setLock("Entry");
                    check(chest.update() && chest.isLocked() && chest.getLock().equals("Entry"), "named lock");
                    p.getInventory().setItemInMainHand(null);
                }
                case "key" -> {
                    var key = new ItemStack(Material.PAPER);
                    var meta = key.getItemMeta();
                    meta.displayName(Component.text(args[2]));
                    key.setItemMeta(meta);
                    p.getInventory().setItemInMainHand(key);
                    check(key.isSimilar(p.getInventory().getItemInMainHand()), "key serialization");
                }
                case "typedkey" -> {
                    var chest = (Chest) block.getState();
                    chest.setLockItem(blade());
                    check(chest.update() && chest.isLocked(), "damage lock");
                    p.getInventory().setItemInMainHand(new ItemStack(Material.DIAMOND_SWORD));
                }
                case "blade" -> {
                    p.getInventory().setItemInMainHand(blade());
                    check(blade().equals(p.getInventory().getItemInMainHand()), "key damage");
                }
                case "unseal" -> {
                    var chest = (Chest) block.getState();
                    check(chest.isLocked(), "lock vanished");
                    chest.setLock(null);
                    check(chest.update() && !((Chest) block.getState()).isLocked(), "unlock");
                    p.getInventory().setItemInMainHand(null);
                }
                case "denied" -> check(p.getOpenInventory().getType() ==
                        org.bukkit.event.inventory.InventoryType.CRAFTING, "unexpected open");
                case "title" -> {
                    var v = p.getOpenInventory();
                    check(LABEL.equals(v.getTitle()) && LABEL.equals(v.getOriginalTitle()), "title " + v.getTitle());
                    check(v.getTopInventory().getHolder(false) instanceof Chest, "no owner");
                }
                case "doubleview" -> {
                    var both = (DoubleChestInventory) p.getOpenInventory().getTopInventory();
                    check(both.getHolder().getX() == 6.5 && both.getLocation().getX() == 6.5, "view location");
                    item(both.getLeftSide().getItem(26), Material.DIAMOND_SWORD, 1);
                    item(both.getRightSide().getItem(0), Material.STONE, 41);
                }
                case "blocked" -> check(((Chest) block.getState()).isBlocked(), "not blocked");
                case "view" -> {
                    var inventory = ((Chest) block.getState()).getInventory();
                    var menu = p.getOpenInventory().getTopInventory();
                    check(menu.getHolder() instanceof Chest && ((Chest) menu.getHolder(false)).getX() == 2,
                            "view holder");
                    check(inventory.getViewers().size() == 2 && menu.getViewers().size() == 2, "viewers");
                    inventory.setItem(13, new ItemStack(Material.GOLD_INGOT, 9));
                }
                default -> throw new IllegalArgumentException(args[0]);
            }
            sender.sendMessage("TILE " + args[0] + " ok " + checks);
        } catch (Throwable e) {
            e.printStackTrace();
            sender.sendMessage("PROBE ERROR " + e);
        }
        return true;
    }
}
