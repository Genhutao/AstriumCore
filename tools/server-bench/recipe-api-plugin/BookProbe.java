package probe;

import java.util.*;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerRecipeDiscoverEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;

public final class BookProbe extends JavaPlugin implements Listener {
    private static final NamespacedKey MELON = NamespacedKey.minecraft("melon");
    private static final NamespacedKey MAP = NamespacedKey.minecraft("map");
    private static final NamespacedKey DYE = NamespacedKey.minecraft("armor_dye");
    private static final NamespacedKey TERRA = NamespacedKey.minecraft("yellow_terracotta");
    private final Map<UUID, Set<NamespacedKey>> onJoin = new HashMap<>();
    private final Set<UUID> restored = new HashSet<>();
    private final Map<NamespacedKey, Integer> events = new HashMap<>();
    private int checks;
    private Player nested;
    private boolean valid = true;

    @Override public void onEnable() {
        getServer().getPluginManager().registerEvents(this, this);
    }

    @EventHandler public void join(PlayerJoinEvent event) {
        Player p = event.getPlayer();
        valid &= Bukkit.isPrimaryThread() && p == Bukkit.getPlayerExact(p.getName()) && p.isOnline();
        onJoin.put(p.getUniqueId(), p.getDiscoveredRecipes());
        var item = p.getInventory().getItem(7);
        if (item != null && item.getType() == Material.COPPER_INGOT && item.getAmount() == 9
                && p.getInventory().getHeldItemSlot() == 7 && p.getLevel() == 19) {
            restored.add(p.getUniqueId());
        }
    }

    @EventHandler public void discovery(PlayerRecipeDiscoverEvent event) {
        final NamespacedKey key = event.getRecipe();
        if (!key.equals(MELON) && !key.equals(TERRA) && !key.equals(MAP)) return;
        final var p = event.getPlayer();
        valid &= Bukkit.isPrimaryThread() && p == Bukkit.getPlayerExact(p.getName())
                && !p.hasDiscoveredRecipe(key) && !event.isCancelled();
        events.merge(key, 1, Integer::sum);
        if (key.equals(MELON)) {
            valid &= event.shouldShowNotification();
            event.shouldShowNotification(false);
            valid &= !event.shouldShowNotification() && !p.discoverRecipe(MELON);
        }
        if (key.equals(MAP)) event.setCancelled(true);
    }

    private void check(boolean ok, String what) {
        if (!ok) throw new AssertionError(what);
        checks++;
    }

    private void invalid(Runnable call) {
        try {
            call.run();
            throw new AssertionError("invalid argument accepted");
        } catch (IllegalArgumentException expected) {
            checks++;
        }
    }

    @Override public boolean onCommand(CommandSender sender, Command cmd, String label, String[] args) {
        if (args[0].equals("nested")) {
            nested = (Player) sender;
            return true;
        }
        try {
            checks = 0;
            var p = (Player) sender;
            final var joined = Objects.requireNonNull(onJoin.get(p.getUniqueId()), "join missing");
            switch (args[0]) {
                case "grant" -> {
                    check(!p.hasDiscoveredRecipe(TERRA), "fixture already knows terracotta");
                    check(!joined.contains(MELON) && !joined.contains(MAP), "existing recipes");
                    check(p.discoverRecipes(List.of(MELON, MELON, MAP, DYE, NamespacedKey.minecraft("not_here"))) == 1,
                            "grant count");
                    check(p.hasDiscoveredRecipe(MELON) && !p.hasDiscoveredRecipe(MAP), "membership");
                    check(!p.hasDiscoveredRecipe(DYE), "special");
                    check(!p.discoverRecipe(MELON), "duplicate");
                    check(events.get(MELON) == 1 && events.get(MAP) == 1 && !events.containsKey(DYE), "events");
                    check(!joined.contains(MELON), "join snapshot changed");
                    var snapshot = p.getDiscoveredRecipes();
                    check(snapshot.contains(MELON), "snapshot missing");
                    try {
                        snapshot.clear();
                        throw new AssertionError("mutable snapshot");
                    } catch (UnsupportedOperationException expected) {
                        checks++;
                    }
                    invalid(() -> p.discoverRecipes(Arrays.asList(TERRA, null)));
                    invalid(() -> p.discoverRecipe(null));
                    invalid(() -> p.hasDiscoveredRecipe(null));
                    check(!p.hasDiscoveredRecipe(TERRA), "partial grant");
                    check(p.performCommand("bookprobe nested") && nested == p, "execution identity");
                    invalid(() -> p.performCommand(null));
                    check(p.getTotalExperience() == 0 && p.getLevel() == 0 && p.getExp() == 0, "xp fixture");
                    p.sendExperienceChange(.625f, 321);
                    p.sendExperienceChange(.75f);
                    invalid(() -> p.sendExperienceChange(Float.NaN));
                    invalid(() -> p.sendExperienceChange(-.01f));
                    invalid(() -> p.sendExperienceChange(1.1f));
                    invalid(() -> p.sendExperienceChange(.5f, -1));
                    check(p.getTotalExperience() == 0 && p.getLevel() == 0 && p.getExp() == 0, "XP mutated");
                }
                case "peer" -> {
                    check(!p.hasDiscoveredRecipe(MELON), "peer unlocked");
                    check(!p.undiscoverRecipe(MELON), "peer removed");
                    check(p.getLevel() == 0 && p.getExp() == 0, "peer XP");
                }
                case "take" -> {
                    check(events.get(MAP) == 2, "command bypassed cancellation");
                    check(p.undiscoverRecipes(List.of(MELON, MAP, MELON, DYE)) == 1, "take");
                    check(!p.undiscoverRecipe(MELON) && !p.hasDiscoveredRecipe(MELON), "duplicate take");
                }
                case "save" -> {
                    check(p.discoverRecipe(MELON), "unlock");
                    check(p.discoverRecipe(TERRA), "table");
                    p.setLevel(19);
                    p.getInventory().setItem(7, new ItemStack(Material.COPPER_INGOT, 9));
                    p.getInventory().setHeldItemSlot(7);
                    p.saveData();
                    check(p.undiscoverRecipes(List.of(MELON, TERRA)) == 2, "remove both");
                    p.loadData();
                    check(p.hasDiscoveredRecipe(TERRA) && p.hasDiscoveredRecipe(MELON), "reload");
                    check(events.get(MELON) == 2 && events.get(TERRA) == 1, "reload fired event");
                }
                case "cold" -> {
                    check(restored.contains(p.getUniqueId()), "JoinEvent before inventory/stats");
                    check(joined.contains(MELON) && joined.contains(TERRA), "JoinEvent before book");
                    check(p.hasDiscoveredRecipe(TERRA) && p.hasDiscoveredRecipe(MELON), "cold book");
                    check(p.undiscoverRecipes(List.of(MELON, TERRA, MELON)) == 2, "cold take");
                    check(!p.hasDiscoveredRecipe(TERRA), "stale book");
                    check(!events.containsKey(MELON), "unexpected discovery");
                }
                default -> throw new IllegalArgumentException(args[0]);
            }
            check(valid, "event contract failed");
            sender.sendMessage("BOOK " + args[0] + " ok " + checks);
        } catch (Throwable failure) {
            failure.printStackTrace();
            sender.sendMessage("PROBE ERROR " + failure);
        }
        return true;
    }
}
