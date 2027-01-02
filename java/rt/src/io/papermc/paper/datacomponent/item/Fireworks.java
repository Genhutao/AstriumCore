package io.papermc.paper.datacomponent.item;

import com.mcchajian.rt.inventory.RocketFlight;
import io.papermc.paper.datacomponent.DataComponentBuilder;
import java.util.List;
import org.bukkit.FireworkEffect;

/** Data component for rockets. The host currently supports starless flight. */
public interface Fireworks {
    static Fireworks fireworks(List<FireworkEffect> effects, int duration) {
        return RocketFlight.of(effects, duration);
    }

    static Builder fireworks() {
        return new Builder() {
            private int duration;

            @Override public Builder flightDuration(int value) {
                duration = new RocketFlight(value).flightDuration();
                return this;
            }

            @Override public Builder addEffect(FireworkEffect effect) {
                return addEffects(List.of(effect));
            }

            @Override public Builder addEffects(List<FireworkEffect> effects) {
                RocketFlight.of(effects, duration);
                return this;
            }

            @Override public Fireworks build() {
                return new RocketFlight(duration);
            }
        };
    }

    List<FireworkEffect> effects();
    int flightDuration();

    interface Builder extends DataComponentBuilder<Fireworks> {
        Builder flightDuration(int value);
        Builder addEffect(FireworkEffect effect);
        Builder addEffects(List<FireworkEffect> effects);
    }
}
