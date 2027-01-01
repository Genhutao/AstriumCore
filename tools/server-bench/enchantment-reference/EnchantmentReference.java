import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mcchajian.rt.inventory.ItemRegistryIds;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.zip.ZipFile;
import org.bukkit.Material;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.inventory.ItemStack;

/** Optional independent comparison against a local 1.21.11 server jar. No game resources are exported. */
public final class EnchantmentReference {
    private final ZipFile reference;
    private final Map<String, Set<String>> tags = new HashMap<>();
    private final Set<String> visiting = new HashSet<>();
    private int checks, failures;

    private EnchantmentReference(ZipFile reference) {
        this.reference = reference;
    }

    private JsonObject read(String path) throws IOException {
        var entry = reference.getEntry(path);
        if (entry == null) throw new IOException("Reference jar is missing " + path);
        if (entry.getSize() > 1024 * 1024) throw new IOException("Unexpectedly large reference entry " + path);
        try (var data = reference.getInputStream(entry);
             var reader = new InputStreamReader(data, StandardCharsets.UTF_8)) {
            return JsonParser.parseReader(reader).getAsJsonObject();
        }
    }

    private Set<String> tag(String registry, String id) throws IOException {
        String name = id.startsWith("minecraft:") ? id.substring(10) : id;
        String path = "data/minecraft/tags/" + registry + "/" + name + ".json";
        Set<String> cached = tags.get(path);
        if (cached != null) return cached;
        if (visiting.size() >= 32 || !visiting.add(path)) throw new IOException("Invalid reference graph " + path);
        try {
            Set<String> values = members(registry, read(path).get("values"));
            tags.put(path, values);
            return values;
        } finally {
            visiting.remove(path);
        }
    }

    private Set<String> members(String registry, JsonElement value) throws IOException {
        if (value == null) return Set.of();
        if (value.isJsonArray()) {
            var result = new LinkedHashSet<String>();
            for (JsonElement child : value.getAsJsonArray()) result.addAll(members(registry, child));
            return result;
        }
        String raw = value.isJsonObject() ? value.getAsJsonObject().get("id").getAsString() : value.getAsString();
        if (raw.startsWith("#")) return tag(registry, raw.substring(1));
        return Set.of(raw.contains(":") ? raw : "minecraft:" + raw);
    }

    private static int cost(JsonObject definition, String key, int level) {
        JsonObject value = definition.getAsJsonObject(key);
        return value.get("base").getAsInt() + (level - 1) * value.get("per_level_above_first").getAsInt();
    }

    private void check(boolean correct, String label) {
        ++checks;
        if (!correct && ++failures <= 16) System.err.println("FAIL " + label);
    }

    private void compare() throws IOException {
        var definitions = new HashMap<String, JsonObject>();
        for (var entry : reference.stream().toList()) {
            String name = entry.getName();
            String prefix = "data/minecraft/enchantment/";
            if (name.startsWith(prefix) && name.endsWith(".json")) {
                definitions.put("minecraft:" + name.substring(prefix.length(), name.length() - 5), read(name));
            }
        }
        if (definitions.size() != 43) throw new IOException("Expected 43 reference enchantments for 1.21.11");
        var discoverable = new HashSet<String>();
        for (String group : List.of("in_enchanting_table", "on_random_loot", "on_mob_spawn_equipment",
                "tradeable", "on_traded_equipment")) discoverable.addAll(tag("enchantment", group));
        var all = Enchantment.values();
        var items = new ArrayList<ItemStack>();
        var itemNames = new HashSet<String>();
        for (var item : Material.values()) {
            if (ItemRegistryIds.idOf(item) <= 0) continue;
            items.add(new ItemStack(item));
            itemNames.add(item.getKey().toString());
        }
        var seen = new HashSet<String>();
        int levels = 0;
        for (var enchantment : all) {
            String key = enchantment.getKey().toString();
            var definition = definitions.get(key);
            if (definition == null || !seen.add(key)) throw new AssertionError("Unexpected registration " + key);
            check(Enchantment.getByKey(enchantment.getKey()) == enchantment, key + " registry");
            check(enchantment.getMaxLevel() == definition.get("max_level").getAsInt(), key + " max level");
            check(enchantment.getWeight() == definition.get("weight").getAsInt(), key + " weight");
            check(enchantment.getAnvilCost() == definition.get("anvil_cost").getAsInt(), key + " anvil");
            check(enchantment.isTreasure() == tag("enchantment", "treasure").contains(key), key + " treasure");
            check(enchantment.isCursed() == tag("enchantment", "curse").contains(key), key + " curse");
            check(enchantment.isTradeable() == tag("enchantment", "tradeable").contains(key), key + " tradeable");
            check(enchantment.isDiscoverable() == discoverable.contains(key), key + " discoverable");
            for (int level = 1; level <= definition.get("max_level").getAsInt(); ++level) {
                ++levels;
                check(enchantment.getMinModifiedCost(level) == cost(definition, "min_cost", level), key + " min " + level);
                check(enchantment.getMaxModifiedCost(level) == cost(definition, "max_cost", level), key + " max " + level);
            }
            var support = members("item", definition.get("supported_items"));
            for (String required : support) check(itemNames.contains(required), key + " missing registered item " + required);
            for (var item : items) {
                String name = item.getType().getKey().toString();
                check(enchantment.canEnchantItem(item) == support.contains(name), key + " supports " + name);
            }
            var exclusions = members("enchantment", definition.get("exclusive_set"));
            for (var other : all) {
                String name = other.getKey().toString();
                var reverse = members("enchantment", definitions.get(name).get("exclusive_set"));
                boolean conflict = key.equals(name) || exclusions.contains(name) || reverse.contains(key);
                check(enchantment.conflictsWith(other) == conflict, key + " conflicts " + name);
            }
        }
        check(seen.equals(definitions.keySet()), "registry membership");
        check(levels == 128, "level count");
        System.out.printf("checks=%d failures=%d enchantments=%d levels=%d items=%d item_pairs=%d conflicts=%d%n",
                checks, failures, all.length, levels, items.size(), all.length * items.size(), all.length * all.length);
        if (failures != 0) throw new AssertionError("Enchantment mismatches: " + failures);
    }

    public static void main(String[] args) throws Exception {
        if (args.length != 1) throw new IllegalArgumentException("Pass one local 1.21.11 server jar");
        try (var zip = new ZipFile(Path.of(args[0]).toFile())) {
            new EnchantmentReference(zip).compare();
        }
    }
}
