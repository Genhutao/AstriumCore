package io.papermc.paper.datacomponent.item;

import com.mcchajian.rt.inventory.ChargedShots;
import io.papermc.paper.datacomponent.DataComponentBuilder;
import java.util.ArrayList;
import java.util.List;
import org.bukkit.inventory.ItemStack;

public interface ChargedProjectiles {
    List<ItemStack> projectiles();

    static ChargedProjectiles chargedProjectiles(List<ItemStack> shots) {
        return new ChargedShots(shots);
    }

    static Builder chargedProjectiles() {
        return new Builder() {
            private final List<ItemStack> shots = new ArrayList<>();
            @Override public Builder add(ItemStack shot) {
                shots.add(shot.clone());
                return this;
            }
            @Override public Builder addAll(List<ItemStack> items) {
                for (var item : items) add(item);
                return this;
            }
            @Override public ChargedProjectiles build() {
                return new ChargedShots(shots);
            }
        };
    }

    interface Builder extends DataComponentBuilder<ChargedProjectiles> {
        Builder add(ItemStack shot);
        Builder addAll(List<ItemStack> shots);
    }
}
