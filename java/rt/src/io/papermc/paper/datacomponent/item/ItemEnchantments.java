package io.papermc.paper.datacomponent.item;

import io.papermc.paper.datacomponent.DataComponentBuilder;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import org.bukkit.enchantments.Enchantment;

/** Value shared by the active and stored enchantment components. */
public interface ItemEnchantments {
    static ItemEnchantments itemEnchantments(Map<Enchantment, Integer> enchantments) {
        return itemEnchantments().addAll(enchantments).build();
    }

    static Builder itemEnchantments() {
        return new Builder() {
            private final Map<Enchantment, Integer> values = new LinkedHashMap<>();

            @Override public Builder add(Enchantment enchantment, int level) {
                if (level < 1 || level > 255) throw new IllegalArgumentException("Invalid enchantment level " + level);
                values.put(Objects.requireNonNull(enchantment, "enchantment"), level);
                return this;
            }

            @Override public Builder addAll(Map<Enchantment, Integer> enchantments) {
                enchantments.forEach(this::add);
                return this;
            }

            @Override public ItemEnchantments build() {
                return new EnchantmentValues(Collections.unmodifiableMap(new LinkedHashMap<>(values)));
            }
        };
    }

    Map<Enchantment, Integer> enchantments();

    interface Builder extends DataComponentBuilder<ItemEnchantments> {
        Builder add(Enchantment enchantment, int level);
        Builder addAll(Map<Enchantment, Integer> enchantments);
    }
}

record EnchantmentValues(Map<Enchantment, Integer> enchantments) implements ItemEnchantments {}
