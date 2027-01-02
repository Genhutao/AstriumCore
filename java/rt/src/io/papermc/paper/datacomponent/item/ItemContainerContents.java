package io.papermc.paper.datacomponent.item;

import com.mcchajian.rt.inventory.ContainerContents;
import io.papermc.paper.datacomponent.DataComponentBuilder;
import java.util.ArrayList;
import java.util.List;
import org.bukkit.inventory.ItemStack;

/** Ordered slots of a portable container, including holes between occupied slots. */
public interface ItemContainerContents {
    List<ItemStack> contents();

    static ItemContainerContents containerContents(List<ItemStack> items) {
        return ContainerContents.of(items);
    }

    static Builder containerContents() {
        return new Builder() {
            private final List<ItemStack> items = new ArrayList<>();

            @Override public Builder add(ItemStack item) {
                if (items.size() == ContainerContents.MAX_SIZE || item == null)
                    throw new IllegalArgumentException("Invalid container slot");
                items.add(item.clone());
                return this;
            }

            @Override public Builder addAll(List<ItemStack> source) {
                if (source.size() > ContainerContents.MAX_SIZE - items.size())
                    throw new IllegalArgumentException("Too many container slots");
                for (var item : source) if (item == null)
                    throw new IllegalArgumentException("Null container slot");
                for (var item : source) add(item);
                return this;
            }

            @Override public ItemContainerContents build() {
                return containerContents(items);
            }
        };
    }

    interface Builder extends DataComponentBuilder<ItemContainerContents> {
        Builder add(ItemStack item);
        Builder addAll(List<ItemStack> items);
    }
}
