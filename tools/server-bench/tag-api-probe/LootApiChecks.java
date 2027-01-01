package org.astrium.probe;

import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.Random;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Registry;
import org.bukkit.block.Container;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.world.LootGenerateEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.loot.LootContext;
import org.bukkit.loot.LootTable;
import org.bukkit.loot.LootTables;

@SuppressWarnings("deprecation")
final class LootApiChecks implements Listener {
    private static final NamespacedKey SIMPLE = new NamespacedKey("tagcheck", "simple");
    private LootTable simple;
    private LootContext context;
    private Inventory target;
    private int callbacks;
    private String mode = "";
    private String error;

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    private static int total(Collection<ItemStack> values, Material material) {
        return values.stream().filter(s -> s != null && s.getType() == material).mapToInt(ItemStack::getAmount).sum();
    }

    private static int total(Inventory inventory, Material material) {
        return total(Arrays.asList(inventory.getStorageContents()), material);
    }

    private static void mustFail(Runnable action) {
        try {
            action.run();
        } catch (IllegalArgumentException | IllegalStateException expected) {
            return;
        }
        throw new AssertionError("Unexpected loot success");
    }

    @EventHandler public void generate(LootGenerateEvent event) {
        if (!event.getLootTable().getKey().equals(SIMPLE)) return;
        ++callbacks;
        try {
            check(event.isPlugin(), "missing plugin flag");
            check(event.getLootContext() == context && event.getWorld() == context.getLocation().getWorld(), "context");
            check(event.getEntity() == context.getLootedEntity(), "entity");
            check(total(event.getLoot(), Material.APPLE) == 1, "input");
            switch (mode) {
                case "cancel" -> event.setCancelled(true);
                case "clear" -> event.setLoot(null);
                case "nested" -> {
                    target.setItem(1, new ItemStack(Material.EMERALD, 2));
                    mode = "inside";
                    simple.fillInventory(target, new Random(16), context);
                    event.setLoot(List.of(new ItemStack(Material.DIAMOND, 5)));
                }
                case "inside" -> event.setLoot(List.of(new ItemStack(Material.REDSTONE)));
                case "rewrite" -> event.setLoot(List.of(new ItemStack(Material.DIAMOND, 5)));
                case "bad" -> event.setLoot(List.of(new ItemStack(Material.STONE, Integer.MAX_VALUE)));
                default -> throw new AssertionError("unexpected callback " + mode);
            }
        } catch (Throwable problem) {
            error = problem.toString();
            event.setCancelled(true);
        }
    }

    private void fill(String operation, Inventory inv) {
        mode = operation;
        target = inv;
        int before = callbacks;
        simple.fillInventory(inv, new Random(21), context);
        check(error == null, error);
        check(callbacks - before == (operation.equals("nested") ? 2 : 1), "callback count " + operation);
    }

    void run(Player player, String phase) {
        switch (phase) {
            case "loot" -> {
                int count = 0;
                for (LootTables table : LootTables.values()) {
                    check(Registry.LOOT_TABLES.get(table.getKey()) == table, "registry " + table);
                    var handle = table.getLootTable();
                    check(handle != null && handle.getKey().equals(table.getKey()), "key " + table);
                    ++count;
                }
                check(count == 224 && Bukkit.getRegistry(LootTables.class) == Registry.LOOT_TABLES, "enum");
                check(Bukkit.getLootTable(new NamespacedKey("tagcheck", "missing")) == null, "unknown");
                simple = Bukkit.getLootTable(SIMPLE);
                check(simple != null, "pack table");
                Location location = player.getLocation();
                double x = location.getX();
                var builder = new LootContext.Builder(location).lootedEntity(player).killer(player);
                location.setX(x + 16);
                context = builder.build();
                context.getLocation().setX(x + 32);
                check(context.getLocation().getX() == x && context.getLootingModifier() == -1, "origin snapshot");
                check(total(simple.populateLoot(null, context), Material.APPLE) == 1, "plain roll");
                var lucky = builder.luck(1.5f).build();
                check(total(simple.populateLoot(new Random(17), lucky), Material.DIAMOND) == 4, "weighted bonus");
                check(simple.populateLoot(null, builder.luck(-1).build()).isEmpty(), "negative luck");
                mustFail(() -> simple.populateLoot(null, builder.luck(Float.MAX_VALUE).build()));
                var seeded = Bukkit.getLootTable(new NamespacedKey("tagcheck", "seeded"));
                var one = seeded.populateLoot(new Random(90210), context);
                var two = seeded.populateLoot(new Random(90210), context);
                check(!one.isEmpty() && one.equals(two), "seeded rolls");
                one.iterator().next().setAmount(1);
                check(!one.equals(two), "independent rolls");
                check(callbacks == 0, "populate must not fire inventory event");
            }
            case "loot-fill" -> {
                var inventory = Bukkit.createInventory(player, 9);
                inventory.setItem(0, new ItemStack(Material.IRON_INGOT, 7));
                fill("cancel", inventory);
                fill("clear", inventory);
                check(total(inventory, Material.APPLE) == 0 && total(inventory, Material.IRON_INGOT) == 7, "cancel");
                fill("nested", inventory);
                check(total(inventory, Material.DIAMOND) == 5 && total(inventory, Material.REDSTONE) == 1
                        && inventory.getItem(0).getAmount() == 7 && inventory.getItem(1).getAmount() == 2, "nested");
                var first = Bukkit.createInventory(null, 9);
                var second = Bukkit.createInventory(null, 9);
                fill("rewrite", first);
                fill("rewrite", second);
                check(Arrays.equals(first.getContents(), second.getContents()), "repeatable distribution");
                var bad = Bukkit.createInventory(null, 9);
                mustFail(() -> fill("bad", bad));
                check(total(bad, Material.STONE) == 0, "invalid output changed inventory");
                mode = "rewrite";
                var raced = Bukkit.createInventory(null, 9);
                mustFail(() -> simple.fillInventory(raced, new Random(2) {
                    boolean once;
                    @Override public int nextInt(int limit) {
                        if (!once) {
                            once = true;
                            for (int i = 0; i < 9; i++) raced.setItem(i, new ItemStack(Material.GOLD_INGOT));
                        }
                        return super.nextInt(limit);
                    }
                }, context));
                check(total(raced, Material.GOLD_INGOT) == 9, "random callback overwrote slots");
            }
            case "loot-live" -> {
                var state = (Container) player.getWorld().getBlockAt(14, 161, 11).getState();
                var inventory = state.getInventory();
                fill("rewrite", inventory);
                check(total(inventory, Material.DIAMOND) == 5, "live loot");
                check(inventory.getItem(0).getType() == Material.EMERALD, "live marker");
                fill("rewrite", player.getEnderChest());
                fill("rewrite", player.getInventory());
            }
            case "loot-off" -> {
                check(Bukkit.getLootTable(SIMPLE) == null, "disabled lookup");
                mustFail(() -> simple.populateLoot(null, context));
            }
            case "loot-on" -> {
                check(Bukkit.getLootTable(SIMPLE) != null, "enabled lookup");
                check(total(simple.populateLoot(null, context), Material.APPLE) == 1, "held table refresh");
            }
            default -> throw new IllegalArgumentException(phase);
        }
    }
}
