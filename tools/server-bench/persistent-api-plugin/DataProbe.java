package probe;

import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import java.util.Objects;
import org.bukkit.Bukkit;
import org.bukkit.NamespacedKey;
import org.bukkit.GameMode;
import org.bukkit.Material;
import org.bukkit.Location;
import org.bukkit.inventory.ItemStack;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.World;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;

public final class DataProbe extends JavaPlugin implements Listener {
    private static final NamespacedKey KEY = new NamespacedKey("probe", "label");
    private static final NamespacedKey BYTES = new NamespacedKey("probe", "bytes");
    private static final NamespacedKey NESTED = new NamespacedKey("probe", "nested");
    private static final NamespacedKey LIST = new NamespacedKey("probe", "list");
    private static final NamespacedKey OTHER = new NamespacedKey("other", "prior");
    private static final NamespacedKey EXIT = new NamespacedKey("probe", "exit");
    private final Map<String, UUID> ids = new HashMap<>();
    private final Map<String, String> seen = new HashMap<>();
    private final Map<String, Player> sessions = new HashMap<>();
    private final Set<UUID> onExit = new HashSet<>();
    private int checks;
    private UUID cancel;
    private final Map<UUID, Location> checkpoints = new HashMap<>();

    @EventHandler public void teleport(PlayerTeleportEvent event) {
        if (event.getPlayer().getUniqueId().equals(cancel)) event.setCancelled(true);
    }

    @Override public void onEnable() {
        getServer().getPluginManager().registerEvents(this, this);
    }

    @EventHandler public void join(PlayerJoinEvent event) {
        Player p = event.getPlayer();
        ids.put(p.getName(), p.getUniqueId());
        sessions.put(p.getName(), p);
        try {
            var data = p.getPersistentDataContainer();
            seen.put(p.getName(), data.getOrDefault(KEY, PersistentDataType.STRING, ""));
        } catch (IllegalStateException bad) {
            seen.put(p.getName(), "invalid");
        }
    }

    @EventHandler public void quit(PlayerQuitEvent event) {
        Player p = event.getPlayer();
        sessions.remove(p.getName(), p);
        if (!onExit.remove(p.getUniqueId())) return;
        check(Bukkit.isPrimaryThread() && Bukkit.getPlayer(p.getUniqueId()) == p && p.isOnline(),
                "quit must precede unregister");
        var data = p.getPersistentDataContainer();
        int previous = data.getOrDefault(EXIT, PersistentDataType.INTEGER, 0);
        data.set(EXIT, PersistentDataType.INTEGER, previous + 1);
    }

    private void check(boolean ok, String what) {
        if (!ok) throw new AssertionError(what);
        checks++;
    }

    private void put(PersistentDataContainer data, String name) {
        byte[] buffer = {1, -13, 22};
        data.set(KEY, PersistentDataType.STRING, name);
        data.set(BYTES, PersistentDataType.BYTE_ARRAY, buffer);
        buffer[0] = 0;
        var nested = data.getAdapterContext().newPersistentDataContainer();
        nested.set(LIST, PersistentDataType.LIST.longs(), List.of(12345L, Long.MIN_VALUE));
        data.set(NESTED, PersistentDataType.TAG_CONTAINER, nested);
        nested.remove(LIST);
        verify(data, name);
        try {
            data.set(BYTES, PersistentDataType.BYTE_ARRAY, new byte[2097152]);
            throw new AssertionError("expected storage quota");
        } catch (IllegalArgumentException expected) {
            checks++;
        }
        verify(data, name);
    }

    private void verify(PersistentDataContainer data, String name) {
        check(name.equals(data.get(KEY, PersistentDataType.STRING)), "label " + name);
        var bytes = data.get(BYTES, PersistentDataType.BYTE_ARRAY);
        check(Arrays.equals(bytes, new byte[]{1, -13, 22}), "bytes");
        bytes[0] = 0;
        check(data.get(BYTES, PersistentDataType.BYTE_ARRAY)[0] == 1, "aliased bytes");
        var nested = data.get(NESTED, PersistentDataType.TAG_CONTAINER);
        check(nested != null && List.of(12345L, Long.MIN_VALUE)
                .equals(nested.get(LIST, PersistentDataType.LIST.longs())), "list");
    }

    private void clear(PersistentDataContainer data) {
        data.remove(KEY);
        data.remove(BYTES);
        data.remove(NESTED);
        check(!data.has(KEY) && !data.has(BYTES) && !data.has(NESTED), "clear");
    }

    private void world(World w, String action) {
        if (action.equals("invalid")) {
            try { w.getPersistentDataContainer(); }
            catch (IllegalStateException expected) { checks++; return; }
            throw new AssertionError("malformed world data accepted");
        }
        var data = w.getPersistentDataContainer();
        String name = w.getName();
        check(data == Bukkit.getWorld(name).getPersistentDataContainer(), "unstable handle");
        if (name.equals("world")) {
            check(Objects.equals(data.get(OTHER, PersistentDataType.INTEGER), 391), "existing value");
        }
        switch (action) {
            case "init" -> {
                check(!data.has(KEY), "unexpected preexisting label");
                put(data, name);
            }
            case "read" -> verify(data, name);
            case "save" -> {
                verify(data, name);
                w.save();
                verify(data, name);
            }
            case "conflict" -> {
                try { w.save(); }
                catch (IllegalStateException expected) { checks++; verify(data, name); return; }
                throw new AssertionError("external change silently lost");
            }
            case "clear" -> {
                verify(data, name);
                clear(data);
                w.save(true);
            }
            case "empty" -> check(!data.has(KEY) && (name.equals("world") || data.isEmpty()), "empty");
            default -> throw new IllegalArgumentException(action);
        }
    }

    private void seed(Player p) {
        final var inventory = p.getInventory();
        inventory.clear();
        final var item = new ItemStack(Material.DIAMOND, 13);
        var meta = item.getItemMeta();
        meta.getPersistentDataContainer().set(KEY, PersistentDataType.STRING, "kept");
        item.setItemMeta(meta);
        inventory.setItem(4, item);
        inventory.setItemInOffHand(new ItemStack(Material.GOLD_INGOT, 2));
        inventory.setHeldItemSlot(4);
        p.setGameMode(GameMode.CREATIVE);
        p.setHealth(16);
        p.setFoodLevel(15);
        p.setSaturation(2.5f);
        p.setExhaustion(.125f);
        p.setWalkSpeed(.4f);
        p.setFlySpeed(.3f);
        p.setLevel(5);
        p.setExp(.25f);
        p.setTotalExperience(71);
        p.setLastDeathLocation(new Location(p.getWorld(), 11, 64, -5));
        p.setRespawnLocation(new Location(p.getWorld(), -4, 63, 8, 25, 5), true);
        put(p.getPersistentDataContainer(), p.getName());
        checkpoints.put(p.getUniqueId(), p.getLocation());
    }

    private void verifyCheckpoint(Player p, String expected) {
        var inventory = p.getInventory();
        check(inventory.getHeldItemSlot() == 4, "held");
        var item = inventory.getItemInMainHand();
        check(item.getType() == Material.DIAMOND && item.getAmount() == 13, "main hand");
        check("kept".equals(item.getItemMeta().getPersistentDataContainer()
                .get(KEY, PersistentDataType.STRING)), "metadata");
        check(inventory.getItemInOffHand().getAmount() == 2, "offhand");
        check(p.getGameMode() == GameMode.CREATIVE, "mode");
        check(p.getHealth() == 16 && p.getFoodLevel() == 15 && p.getSaturation() == 2.5f, "stats");
        check(p.getExhaustion() == .125f, "exhaustion");
        check(p.getWalkSpeed() == .4f && p.getFlySpeed() == .3f, "speeds");
        check(p.getLevel() == 5 && p.getExp() == .25f && p.getTotalExperience() == 71, "xp");
        check(p.getLastDeathLocation().getBlockZ() == -5, "last death");
        check(p.getRespawnLocation().getBlockX() == -4, "respawn");
        var before = checkpoints.get(p.getUniqueId());
        if (before != null) check(p.getLocation().equals(before), "position " + p.getLocation() + " vs " + before);
        verify(p.getPersistentDataContainer(), expected);
    }

    private void player(String name, String action) {
        if ("offline".equals(action)) {
            var offline = Bukkit.getOfflinePlayer(Objects.requireNonNull(ids.get(name)));
            check(!offline.isOnline(), "still online");
            var view = offline.getPersistentDataContainer();
            check(!(view instanceof PersistentDataContainer), "mutable offline view");
            check(name.equals(view.get(KEY, PersistentDataType.STRING)), "offline label");
            check(view.get(EXIT, PersistentDataType.INTEGER) == 1, "quit not saved");
            return;
        }
        var p = Objects.requireNonNull(Bukkit.getPlayerExact(name));
        if ("invalid".equals(action)) {
            check("invalid".equals(seen.get(name)), "invalid during join");
            try { p.getPersistentDataContainer(); }
            catch (IllegalStateException expected) { checks++; return; }
            throw new AssertionError("invalid player data accepted");
        }
        var data = p.getPersistentDataContainer();
        check(data == p.getPersistentDataContainer(), "player handle");
        boolean admin = name.equals("DataReader");
        check(data.has(OTHER) == admin, "foreign key isolation");
        if (admin) check(data.get(OTHER, PersistentDataType.INTEGER) == 391, "imported player tag");
        switch (action) {
            case "new" -> {
                data.set(KEY, PersistentDataType.STRING, "first");
                p.loadData();
                check("first".equals(data.get(KEY, PersistentDataType.STRING)), "missing profile");
                seed(p);
                p.saveData();
                verifyCheckpoint(p, name);
            }
            case "restore" -> {
                var before = checkpoints.get(p.getUniqueId());
                var alternate = before.clone().add(2, 1, -1);
                alternate.setYaw(90);
                check(p.teleport(alternate), "move");
                clear(data);
                p.getInventory().clear();
                p.getInventory().setHeldItemSlot(1);
                p.setGameMode(GameMode.SURVIVAL);
                p.setHealth(2);
                p.setFoodLevel(1);
                p.setSaturation(0);
                p.setExhaustion(10);
                p.setLevel(0);
                p.setExp(0);
                p.setTotalExperience(0);
                p.setWalkSpeed(.2f);
                p.setFlySpeed(.1f);
                p.setRespawnLocation(null);
                p.setLastDeathLocation(null);
                cancel = p.getUniqueId();
                try {
                    p.loadData();
                    throw new AssertionError("cancelled load accepted");
                } catch (IllegalStateException expected) {
                    check(!data.has(KEY) && p.getHealth() == 2 && p.getLocation().equals(alternate),
                            "cancelled partial restore");
                } finally {
                    cancel = null;
                }
                p.loadData();
                check(p.getPersistentDataContainer() == data, "container replaced");
                verifyCheckpoint(p, name);
            }
            case "external" -> {
                p.loadData();
                verifyCheckpoint(p, "External");
                check(data == p.getPersistentDataContainer(), "stable on external reload");
                data.set(KEY, PersistentDataType.STRING, name);
                p.saveData();
            }
            case "corrupt" -> {
                try {
                    p.loadData();
                    throw new AssertionError("bad file accepted");
                } catch (IllegalStateException | IllegalArgumentException expected) {
                    verifyCheckpoint(p, name);
                }
            }
            case "conflict" -> {
                try {
                    p.saveData();
                    throw new AssertionError("overwrote external change");
                } catch (IllegalStateException expected) {
                    verifyCheckpoint(p, name);
                }
            }
            case "verify" -> verifyCheckpoint(p, name);
            case "all" -> {
                data.set(KEY, PersistentDataType.STRING, "savePlayers");
                Bukkit.savePlayers();
                check(data.has(KEY), "savePlayers");
            }
            case "back" -> {
                if (name.equals("DataSave")) {
                    check(Integer.valueOf(1).equals(data.get(EXIT, PersistentDataType.INTEGER)), "exit after checkpoint");
                    data.remove(EXIT);
                }
                clear(data);
                p.setLastDeathLocation(null);
                p.setRespawnLocation(null);
                p.setFlySpeed(.1f);
                p.setWalkSpeed(.2f);
                p.getInventory().clear();
                p.getInventory().setHeldItemSlot(0);
                check(data.isEmpty(), "revert pollution");
            }
            case "write" -> {
                check("".equals(seen.get(name)), "join label before write");
                put(data, name);
                onExit.add(p.getUniqueId());
            }
            case "read" -> {
                check(sessions.get(name) == p, "first command preceded this connection's join event");
                check(name.equals(seen.get(name)), "join label on reload");
                verify(data, name);
                check(data.get(EXIT, PersistentDataType.INTEGER) == 1, "exit count");
            }
            case "remove" -> {
                clear(data);
                data.remove(EXIT);
                check(!data.has(EXIT), "last key");
            }
            case "clean" -> check(!data.has(KEY) && (admin || data.isEmpty()), "empty label");
            default -> throw new IllegalArgumentException(action);
        }
    }

    @Override public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        try {
            checks = 0;
            if (args[0].startsWith("Data")) player(args[0], args[1]);
            else world(Objects.requireNonNull(Bukkit.getWorld(args[0])), args[1]);
            sender.sendMessage("DATA " + args[0] + " " + args[1] + " ok " + checks);
        } catch (Throwable failure) {
            failure.printStackTrace();
            sender.sendMessage("PROBE ERROR " + failure);
        }
        return true;
    }
}
