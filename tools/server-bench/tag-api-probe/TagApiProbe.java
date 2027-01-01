package org.astrium.probe;

import io.papermc.paper.registry.RegistryKey;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.bukkit.Bukkit;
import org.bukkit.Fluid;
import org.bukkit.GameEvent;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Registry;
import org.bukkit.Tag;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.damage.DamageType;
import org.bukkit.entity.EntityType;
import org.bukkit.plugin.java.JavaPlugin;

/** Compiled against the Paper dependency only, independent of the classes being exercised. */
@SuppressWarnings("deprecation")
public final class TagApiProbe extends JavaPlugin {
    private static final NamespacedKey WATCHED = new NamespacedKey("tagcheck", "watched");
    private static final NamespacedKey MIXED = new NamespacedKey("tagcheck", "mixed");
    private final LootApiChecks loot = new LootApiChecks();
    private Tag<EntityType> held;

    @Override public void onEnable() {
        getServer().getPluginManager().registerEvents(loot, this);
    }
    private Set<EntityType> original;

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    private static void invalid(CommandSender sender, String text) {
        try {
            Bukkit.selectEntities(sender, text);
            throw new AssertionError("accepted invalid selector " + text);
        } catch (IllegalArgumentException expected) {
            // A bad selector is distinct from a well-formed one with no hits.
        }
    }

    private void selectors(CommandSender sender, boolean granted) {
        var second = getServer().getPlayer("ProbeB");
        check(second != null && !second.isOp(), "non-operator");
        check(Bukkit.selectEntities(sender, "@s").getFirst() == sender, "sender identity");
        check(Bukkit.selectEntities(sender, "@p[name=ProbeB]").equals(List.of(second)), "nearest match");
        check(Bukkit.selectEntities(second, "@s").getFirst() == second, "non-op query");
        check(Bukkit.selectEntities(sender, second.getUniqueId().toString()).equals(List.of(second)), "UUID");
        check(Bukkit.selectEntities(sender, "\"ProbeB\"").equals(List.of(second)), "quoted name");
        check(Bukkit.selectEntities(sender, "NobodyHere").isEmpty(), "missing player");
        var players = Bukkit.selectEntities(second, "@e[ type = #tagcheck:watched ]");
        check(players.size() == 2 && players.contains(second) && players.contains(sender), "plugin selector access");
        players.clear();
        check(getServer().selectEntities(second, "@a").size() == 2, "detached mutable list");
        check(Bukkit.selectEntities(sender, "@a[advancements={story/mine_stone=true}]")
                .equals(granted ? List.of(second) : List.of()), "completion");
        check(Bukkit.selectEntities(second, "@e[advancements={minecraft:story/mine_stone={get_stone=true}}]")
                .equals(granted ? List.of(second) : List.of()), "criteria");
        if (granted) {
            check(Bukkit.selectEntities(sender, "@a[nbt={Tags:[\"tagged\"],SelectedItem:{id:\"minecraft:stick\"}}]")
                    .equals(List.of(second)), "NBT projection");
        }
        invalid(null, "@a");
        for (String bad : new String[]{null, "", "@a ", "ProbeB extra", "@z", "@a[limit=0]",
                "@a[advancements={story/mine_stone={nope=false}}]"}) invalid(sender, bad);
    }

    private void test(String phase) {
        boolean enabled = !phase.equals("disabled");
        boolean changed = phase.equals("changed");
        check(Tag.CARPETS == Tag.WOOL_CARPETS && Tag.ITEMS_OAK_LOGS.isTagged(Material.OAK_LOG), "legacy aliases");
        check(Tag.ENTITY_TYPES_ARROWS.getValues().equals(Set.of(EntityType.ARROW, EntityType.SPECTRAL_ARROW)), "arrows");
        check(Registry.GAME_EVENT.get(GameEvent.SHRIEK.getKey()) == GameEvent.SHRIEK, "game event lookup");
        check(GameEvent.SHRIEK.getRange() == 32 && GameEvent.ENTITY_DIE.getVibrationLevel() == 15, "event values");
        check(Tag.FLUIDS_WATER.isTagged(Fluid.FLOWING_WATER) && !Tag.FLUIDS_WATER.isTagged(Fluid.LAVA), "fluid");
        check(Bukkit.getTag("damage_types", NamespacedKey.minecraft("is_fire"), DamageType.class)
                .isTagged(DamageType.LAVA), "damage");
        check(Bukkit.getTag(Tag.REGISTRY_BLOCKS, Tag.OAK_LOGS.getKey(), Material.class) == Tag.OAK_LOGS,
                "constant identity");
        check(Tag.OAK_LOGS.isTagged(Material.OAK_LOG) != enabled
                && Tag.OAK_LOGS.isTagged(Material.BIRCH_LOG) == enabled, "block override");
        var blocks = Bukkit.getTag(Tag.REGISTRY_BLOCKS, MIXED, Material.class);
        var items = Bukkit.getTag(Tag.REGISTRY_ITEMS, MIXED, Material.class);
        if (enabled) {
            check(blocks != null && blocks.getValues().equals(Set.of(Material.BIRCH_LOG, Material.SPRUCE_LOG)), "blocks");
            check(items != null && items.getValues().equals(Set.of(Material.COAL, Material.CHARCOAL, Material.DIAMOND)),
                    "items");
        } else {
            check(blocks == null && items == null, "disabled layers");
        }

        var tag = Bukkit.getTag(Tag.REGISTRY_ENTITY_TYPES, WATCHED, EntityType.class);
        var names = new HashSet<NamespacedKey>();
        for (var entry : Bukkit.getTags(Tag.REGISTRY_ENTITY_TYPES, EntityType.class)) {
            check(names.add(entry.getKey()), "duplicate tag " + entry.getKey());
        }
        check(names.contains(WATCHED) == enabled && (tag != null) == enabled, "discovery");
        var key = RegistryKey.ENTITY_TYPE.tagKey("tagcheck:watched");
        check(Registry.ENTITY_TYPE.hasTag(key) == enabled, "typed presence");
        check(!Registry.ENTITY_TYPE.hasTag(RegistryKey.ENTITY_TYPE.tagKey("tagcheck:cycle")), "illegal graph");
        Set<EntityType> expected = !enabled ? Set.of() : changed ? Tag.ENTITY_TYPES_ARROWS.getValues()
                : Set.of(EntityType.PLAYER);
        if (enabled) {
            check(tag.getValues().equals(expected), "Bukkit members");
            check(Set.copyOf(Registry.ENTITY_TYPE.getTagValues(key)).equals(expected), "Paper members");
            if (held == null) {
                held = tag;
                original = held.getValues();
            }
        }
        check(held != null && held.getValues().equals(expected), "retained view");
        check(original.equals(changed ? expected : Set.of(EntityType.PLAYER)), "immutable snapshot");
        try {
            original.clear();
            throw new AssertionError("mutable members");
        } catch (UnsupportedOperationException expectedFailure) {
            // The old snapshot stays immutable even after the layer disappears.
        }
    }

    @Override public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (args.length != 1) return false;
        try {
            if (args[0].equals("selectors") || args[0].equals("granted")) selectors(sender, args[0].equals("granted"));
            else if (args[0].startsWith("loot")) loot.run((org.bukkit.entity.Player) sender, args[0]);
            else test(args[0]);
            sender.sendMessage("TAGCHECK PASS " + args[0]);
        } catch (Throwable error) {
            error.printStackTrace();
            sender.sendMessage("TAGCHECK FAIL " + args[0] + " " + error);
        }
        return true;
    }
}
