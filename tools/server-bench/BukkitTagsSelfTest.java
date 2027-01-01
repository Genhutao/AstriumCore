import com.mcchajian.rt.bukkit.McServer;
import com.mcchajian.rt.command.CommandFunctions;
import io.papermc.paper.registry.RegistryKey;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;
import org.bukkit.Bukkit;
import org.bukkit.Fluid;
import org.bukkit.GameEvent;
import org.bukkit.Keyed;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Registry;
import org.bukkit.Tag;
import org.bukkit.damage.DamageType;
import org.bukkit.entity.EntityType;
import org.bukkit.plugin.SimplePluginManager;

/** Static Bukkit and Paper tag views, followed by a disposable directory-backed layer. */
@SuppressWarnings("deprecation")
public final class BukkitTagsSelfTest {
    private static final Set<Tag<?>> instances = Collections.newSetFromMap(new IdentityHashMap<>());
    private static int assertions;

    private static void check(boolean test, Object description) {
        if (!test) throw new AssertionError(description);
        assertions++;
    }

    private static void rejected(Runnable call) {
        try {
            call.run();
        } catch (UnsupportedOperationException | IllegalArgumentException expected) {
            assertions++;
            return;
        }
        throw new AssertionError("Expected rejection");
    }

    private static <T extends Keyed> void verify(String name, Class<T> type, int tags, int entries,
                                                Registry<T> registry, RegistryKey<T> key) {
        int members = 0;
        var keys = new HashSet<NamespacedKey>();
        for (Tag<T> tag : Bukkit.getTags(name, type)) {
            check(keys.add(tag.getKey()), tag);
            check(Bukkit.getTag(name, tag.getKey(), type) == tag, tag);
            var values = tag.getValues();
            check(values == tag.getValues(), tag);
            rejected(values::clear);
            for (T member : values) {
                check(type.isInstance(member) && tag.isTagged(member), tag);
                check(member.getKey() != null, tag);
                members++;
            }
            if (key != null) {
                var typed = key.tagKey(tag.getKey().toString());
                check(registry.hasTag(typed), typed);
                check(Set.copyOf(registry.getTagValues(typed)).equals(values), typed);
            }
            if (key != RegistryKey.DAMAGE_TYPE) check(instances.contains(tag), tag);
        }
        check(keys.size() == tags && members == entries, name + ": " + keys.size() + " tags, " + members + " entries");
        if (registry != null) check(registry.getTags().size() == tags, registry);
    }

    private static void layers(Path root) throws Exception {
        Path directory = Files.createDirectories(root.resolve("data/bench/tags/entity_type"));
        Path named = directory.resolve("shots.json");
        Files.writeString(named, """
                {"values":["#minecraft:arrows","minecraft:ender_pearl",
                           {"id":"minecraft:not_an_entity","required":false}]}
                """);
        Files.writeString(directory.resolve("broken.json"), "{\"values\":[\"#bench:broken\"]}");
        Files.writeString(directory.resolve("bad.json"), "{\"values\":[\"minecraft:fake\"]}");
        Path defaults = Files.createDirectories(root.resolve("data/minecraft/tags/block"));
        Files.writeString(defaults.resolve("oak_logs.json"), "{\"replace\":true,\"values\":[\"stone\"]}");
        CommandFunctions.invalidateTagCache();
        var tag = Bukkit.getTag("entity_types", new NamespacedKey("bench", "shots"), EntityType.class);
        check(tag != null && tag.getValues().equals(Set.of(EntityType.ARROW, EntityType.SPECTRAL_ARROW,
                EntityType.ENDER_PEARL)), "pack members");
        var typed = RegistryKey.ENTITY_TYPE.tagKey("bench:shots");
        check(Registry.ENTITY_TYPE.hasTag(typed), "pack tag in Paper registry");
        check(Tag.OAK_LOGS.getValues().equals(Set.of(Material.STONE)), "built-in replacement");
        check(Tag.ITEMS_LOGS.isTagged(Material.OAK_LOG), "registry isolation");
        for (String invalid : List.of("bad", "broken")) {
            var malformed = Bukkit.getTag("entity_types", new NamespacedKey("bench", invalid), EntityType.class);
            rejected(malformed::getValues);
            check(!Registry.ENTITY_TYPE.hasTag(RegistryKey.ENTITY_TYPE.tagKey("bench:" + invalid)), invalid);
        }
        Set<EntityType> prior = tag.getValues();
        Files.writeString(named, "{\"values\":[\"player\"]}");
        Files.delete(defaults.resolve("oak_logs.json"));
        CommandFunctions.invalidateTagCache();
        check(tag.getValues().equals(Set.of(EntityType.PLAYER)), "held view after reload");
        check(prior.size() == 3, "old snapshot stayed immutable");
        check(Tag.OAK_LOGS.isTagged(Material.OAK_LOG) && !Tag.OAK_LOGS.isTagged(Material.STONE), "restore builtin");
        check(Registry.ENTITY_TYPE.getTagValues(typed).equals(List.of(EntityType.PLAYER)), "Paper refresh");
        Files.delete(named);
        CommandFunctions.invalidateTagCache();
        check(tag.getValues().isEmpty(), "removed view");
        check(!Registry.ENTITY_TYPE.hasTag(typed), "removed Paper tag");
    }

    public static void main(String[] args) throws Exception {
        Path root = Files.createTempDirectory("registry-tag-check-");
        String previous = System.getProperty("mcchajian.datapacks.dir");
        try {
            System.setProperty("mcchajian.datapacks.dir", root.toString());
            int fields = 0;
            for (var field : Tag.class.getFields()) {
                if (field.getType() != Tag.class) continue;
                Tag<?> tag = (Tag<?>) field.get(null);
                check(tag != null, field);
                instances.add(tag);
                fields++;
            }
            check(fields == 466 && instances.size() == 455, fields);
            check(Tag.CARPETS == Tag.WOOL_CARPETS && Tag.ENTITY_TYPES_DEFLECTS_ARROWS
                    == Tag.ENTITY_TYPES_DEFLECTS_PROJECTILES, "aliases");
            var manager = new SimplePluginManager();
            Bukkit.setServer(new McServer(manager, "tag-registry-probe"));
            Bukkit.setPluginManager(manager);
            verify("blocks", Material.class, 204, 3655, null, null);
            verify("items", Material.class, 198, 1897, null, null);
            verify("fluids", Fluid.class, 2, 4, Registry.FLUID, RegistryKey.FLUID);
            verify("entity_types", EntityType.class, 46, 368, Registry.ENTITY_TYPE, RegistryKey.ENTITY_TYPE);
            verify("game_events", GameEvent.class, 5, 119, Registry.GAME_EVENT, RegistryKey.GAME_EVENT);
            verify("damage_types", DamageType.class, 33, 196, Registry.DAMAGE_TYPE, RegistryKey.DAMAGE_TYPE);
            check(Tag.FLUIDS_WATER.isTagged(Fluid.FLOWING_WATER) && !Tag.FLUIDS_WATER.isTagged(Fluid.LAVA), "fluids");
            check(Bukkit.getRegistry(Fluid.class) == Registry.FLUID && Bukkit.getRegistry(GameEvent.class)
                    == Registry.GAME_EVENT, "canonical registries");
            check(Fluid.values().length == 5 && Fluid.valueOf("FLOWING_WATER") == Fluid.FLOWING_WATER, "fluid names");
            check(Fluid.valueOf("minecraft:lava") == Fluid.LAVA, "namespaced fluid");
            rejected(() -> Fluid.valueOf("missing"));
            check(GameEvent.values().size() == 60 && GameEvent.ENTITY_DYING == GameEvent.ENTITY_DIE, "events");
            check(GameEvent.SHRIEK.getRange() == 32 && GameEvent.ENTITY_DIE.getVibrationLevel() == 15
                    && GameEvent.JUKEBOX_PLAY.getRange() == 10, "game event properties");
            check(GameEvent.getByKey(GameEvent.EAT.getKey()) == GameEvent.EAT, "game event key");
            NamespacedKey logs = NamespacedKey.minecraft("logs");
            rejected(() -> Bukkit.getTag("blocks", logs, EntityType.class));
            rejected(() -> Bukkit.getTag("bad", logs, EntityType.class));
            check(Bukkit.getTag("items", NamespacedKey.minecraft("missing"), Material.class) == null, "absent");
            layers(root);
            System.out.println("BukkitTagsSelfTest PASS " + assertions + " assertions, 466 fields, 488 tags, 6239 members");
        } finally {
            if (previous == null) System.clearProperty("mcchajian.datapacks.dir");
            else System.setProperty("mcchajian.datapacks.dir", previous);
            CommandFunctions.invalidateTagCache();
            try (var files = Files.walk(root)) {
                for (Path path : files.sorted(java.util.Comparator.reverseOrder()).toList()) Files.deleteIfExists(path);
            }
        }
    }
}
