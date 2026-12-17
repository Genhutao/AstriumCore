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

    /**
     * Placeholder {@code MapCodec} for static MapCodec fields (e.g. StructureSettings.CODEC).
     *
     * <p>Unlike {@code MapCodec.unit("")}, this does NOT override {@code codec()}: the inherited
     * {@code MapCodec.codec()} wraps it in a real {@code MapCodecCodec}. AutoCodec's
     * {@code DFU2AutoCoder.getKeys()} only reports keys when the wrapped Codec is a
     * {@code MapCodecCodec} (it returns null otherwise); big-globe's worldgen structure coder
     * inlines StructureSettings, so a null key stream made RecordCoder.getKeys() null and
     * Auto2DFUMapCodec threw "Coder must have keys". keys() here is a non-null empty stream.
     */
    public static com.mojang.serialization.MapCodec<Object> emptyMapCodec() {
        return EMPTY_MAP_CODEC;
    }

    private static final com.mojang.serialization.MapCodec<Object> EMPTY_MAP_CODEC =
            new com.mojang.serialization.MapCodec<Object>() {
                @Override
                public <T> java.util.stream.Stream<T> keys(com.mojang.serialization.DynamicOps<T> ops) {
                    return java.util.stream.Stream.empty();
                }

                @Override
                public <T> com.mojang.serialization.DataResult<Object> decode(
                        com.mojang.serialization.DynamicOps<T> ops,
                        com.mojang.serialization.MapLike<T> input) {
                    return com.mojang.serialization.DataResult.success((Object) "");
                }

                @Override
                public <T> com.mojang.serialization.RecordBuilder<T> encode(
                        Object input,
                        com.mojang.serialization.DynamicOps<T> ops,
                        com.mojang.serialization.RecordBuilder<T> prefix) {
                    return prefix;
                }
            };
}
