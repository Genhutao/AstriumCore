package net.minecraft;

import com.mojang.serialization.Codec;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.Lifecycle;
import java.util.Optional;

/** Registry codecs hold the registry, not a snapshot taken before mod bootstrap. */
@SuppressWarnings("unchecked")
final class ShadowRegistryCodecs {
    private ShadowRegistryCodecs() {}

    static Codec<Object> byName(class_2378 registry, boolean holders) {
        return Codec.STRING.flatXmap(name -> {
            class_2960 id = class_2960.method_12829(name);
            Optional<class_6880.class_6883> found = id == null ? Optional.empty() : registry.method_10223(id);
            if (found.isEmpty()) return DataResult.error(() -> "Unknown registry key in " + registry + ": " + name);
            var ref = found.get();
            return DataResult.success(holders ? ref : ref.comp_349(), lifecycle(registry, ref));
        }, input -> {
            Object holder = holders ? input : registry.method_47983(input);
            if (!(holder instanceof class_6880.class_6883 ref) || !ref.method_40227()) {
                return DataResult.error(() -> "Unregistered holder in " + registry);
            }
            class_2960 id = registry.method_10221(ref.comp_349());
            if (id == null || registry.method_10223(id).orElse(null) != ref) {
                return DataResult.error(() -> "Unregistered value in " + registry);
            }
            return DataResult.success(id.toString(), lifecycle(registry, ref));
        });
    }

    private static Lifecycle lifecycle(class_2378 registry, class_6880.class_6883 ref) {
        Optional<class_9248> info = registry.method_57058(ref.method_40237());
        return info.map(i -> i.comp_2355).orElse(Lifecycle.experimental());
    }
}
