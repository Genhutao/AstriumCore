import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import net.minecraft.SharedConstants;
import net.minecraft.core.Holder;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.server.Bootstrap;
import net.minecraft.tags.TagKey;
import net.minecraft.tags.TagLoader;
import net.minecraft.world.flag.FeatureFlags;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.entity.FuelValues;

/** Run only in the isolated generator JVM. The bootstrap registry has no tags
 * until we apply the same resolved 1.21.11 membership used in the native build. */
public final class ItemRulesProbe {
    public static void main(String[] args) throws Exception {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        var items = BuiltInRegistries.ITEM;
        Map<TagKey<Item>, List<Holder<Item>>> tags = new HashMap<>();
        for (String line : Files.readAllLines(Path.of(args[0]))) {
            String[] parts = line.split("\t");
            var key = TagKey.create(Registries.ITEM, Identifier.parse(parts[0]));
            var group = tags.computeIfAbsent(key, ignored -> new ArrayList<>());
            for (int i = 1; i < parts.length; i++) {
                var name = Identifier.parse(parts[i]);
                var value = items.getValue(name);
                if (!items.getKey(value).equals(name)) throw new AssertionError(name);
                group.add(items.wrapAsHolder(value));
            }
        }
        items.prepareTagReload(new TagLoader.LoadResult<>(Registries.ITEM, tags)).apply();
        var registries = RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY);
        var fuels = FuelValues.vanillaBurnTimes(registries, FeatureFlags.DEFAULT_FLAGS);
        int fuelCount = 0, remainderCount = 0;
        try (var out = Files.newBufferedWriter(Path.of(args[1]))) {
            for (Item item : items) {
                int ticks = fuels.burnDuration(new ItemStack(item));
                ItemStack left = item.getCraftingRemainder();
                if (ticks != 0) ++fuelCount;
                if (!left.isEmpty()) {
                    ++remainderCount;
                    if (left.getCount() != 1 || !left.getComponentsPatch().isEmpty())
                        throw new AssertionError("Non-prototype remainder " + item);
                }
                out.write(items.getId(item) + "\t" + items.getKey(item) + "\t" + ticks + "\t" +
                        (left.isEmpty() ? "" : items.getKey(left.getItem()).toString()) + "\n");
            }
        }
        System.out.println("items=" + items.size() + " fuels=" + fuelCount + " remainders=" + remainderCount);
    }
}
