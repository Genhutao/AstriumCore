package io.papermc.paper.datacomponent.item;

import com.mcchajian.rt.inventory.StewEffects;
import io.papermc.paper.datacomponent.DataComponentBuilder;
import io.papermc.paper.potion.SuspiciousEffectEntry;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Objects;

public interface SuspiciousStewEffects {
    List<SuspiciousEffectEntry> effects();

    static SuspiciousStewEffects suspiciousStewEffects(Collection<SuspiciousEffectEntry> entries) {
        return new StewEffects(List.copyOf(entries));
    }

    static Builder suspiciousStewEffects() {
        return new Builder() {
            private final ArrayList<SuspiciousEffectEntry> entries = new ArrayList<>();

            @Override public Builder add(SuspiciousEffectEntry entry) {
                entries.add(Objects.requireNonNull(entry, "entry"));
                return this;
            }

            @Override public Builder addAll(Collection<SuspiciousEffectEntry> values) {
                entries.addAll(List.copyOf(values));
                return this;
            }

            @Override public SuspiciousStewEffects build() {
                return new StewEffects(entries);
            }
        };
    }

    interface Builder extends DataComponentBuilder<SuspiciousStewEffects> {
        Builder add(SuspiciousEffectEntry entry);
        Builder addAll(Collection<SuspiciousEffectEntry> entries);
    }
}
