package net.minecraft;

/**
 * DFU helpers for vanilla codec factories whose return type is a concrete DFU class.
 *
 * <p>{@code RegistryOps.retrieveGetter(ResourceKey)} and {@code retrieveElement(ResourceKey)}
 * return {@code RecordCodecBuilder<O, ...>} built with
 * {@code ExtraCodecs.retrieveContext(...).forGetter(o -> null)}. The generated shadow methods were
 * ABI-dispatch stubs ("reference return type com.mojang.serialization.codecs.RecordCodecBuilder is
 * not a concrete generated shadow class"), so moderner-beta's codec builder threw
 * UnsupportedOperationException during init. A real RecordCodecBuilder from DFU's own
 * {@code MapCodec.unit(null).forGetter(o -> null)} has the right type and App behaviour; values
 * decoded through it are null (registry lookup is not reproduced).
 */
public final class ShadowCodecs {
    private ShadowCodecs() {}

    public static com.mojang.serialization.codecs.RecordCodecBuilder retrieveContext() {
        final com.mojang.serialization.MapCodec<Object> unit =
                com.mojang.serialization.MapCodec.unit((Object) null);
        return unit.forGetter(o -> null);
    }

    /**
     * {@code ExtraCodecs.retrieveContext(Function)} -> a real MapCodec shell. The function maps
     * DynamicOps to a DataResult; decoding/encoding through the placeholder yields null (registry
     * context lookup is not reproduced), but codec construction (forGetter/fieldOf chains) works.
     */
    public static com.mojang.serialization.MapCodec retrieveContextMap(Object opsFunction) {
        return com.mojang.serialization.MapCodec.unit((Object) null);
    }
}
