package net.minecraft;

/**
 * Real StringRepresentable codecs.
 *
 * <p>Vanilla {@code StringRepresentable.fromEnum(Supplier)} /
 * {@code fromEnumWithMapping} / {@code fromValues} build an {@code EnumCodec} whose
 * {@code decode}/{@code encode} resolve the serialized name against the enum constants. The
 * generated shadow tree returned an empty {@code class_7292} shell whose {@code decode} was a
 * cannotDispatch stub, and the generator additionally overrode the real DFU {@code Codec} default
 * methods ({@code fieldOf}, {@code xmap}, ...) with bogus {@code MapCodec.unit("")} placeholders.
 * moderner-beta decodes {@code CaveGeneration.CODEC} at class-init, so the SeedMethod field came
 * back as "" instead of the enum constant ("String cannot be cast to
 * CaveGeneration$SeedMethod").
 *
 * <p>{@link CodecImpl} is a real subclass of the shadow EnumCodec: it decodes a string to the
 * constant whose {@code getSerializedName()} matches (through the optional key mapping) and
 * encodes back to that name. The real DFU {@code Codec} defaults (fieldOf/optionalFieldOf/xmap/
 * listOf/parse) then work because they delegate to decode/encode.
 */
@SuppressWarnings({"rawtypes", "unchecked"})
public final class ShadowStringRepresentable {
    private ShadowStringRepresentable() {}

    /** Real codec for StringRepresentable constants. */
    public static final class CodecImpl<T extends class_3542> extends class_3542.class_7292<T> {
        private final T[] values;
        private final java.util.Map<String, T> byName;

        CodecImpl(T[] values, java.util.function.Function<String, String> keyFunction) {
            this.values = values;
            this.byName = new java.util.HashMap<>();
            for (T value : values) {
                this.byName.put(keyFunction.apply(value.method_15434()), value);
            }
        }

        @Override
        public com.mojang.serialization.DataResult decode(com.mojang.serialization.DynamicOps ops,
                                                          Object value) {
            return ops.getStringValue(value).flatMap(raw -> {
                final T found = this.byName.get(String.valueOf(raw));
                return found == null
                        ? com.mojang.serialization.DataResult.error(
                                () -> "Unknown StringRepresentable: " + raw)
                        : com.mojang.serialization.DataResult.success(
                                com.mojang.datafixers.util.Pair.of(found, value));
            });
        }

        @Override
        public com.mojang.serialization.DataResult encode(Object input,
                                                          com.mojang.serialization.DynamicOps ops,
                                                          Object prefix) {
            if (input instanceof class_3542 value) {
                return com.mojang.serialization.DataResult.success(
                        ops.createString(value.method_15434()));
            }
            return com.mojang.serialization.DataResult.error(
                    () -> "Not a StringRepresentable: " + input);
        }

        @Override
        public com.mojang.serialization.DataResult parse(
                com.mojang.serialization.DynamicOps ops, Object input) {
            return decode(ops, input).map(pair -> ((com.mojang.datafixers.util.Pair) pair).getFirst());
        }
    }

    public static class_3542.class_7292 fromEnum(java.util.function.Supplier supplier) {
        return new CodecImpl((class_3542[]) supplier.get(), s -> s);
    }

    public static class_3542.class_7292 fromEnumWithMapping(java.util.function.Supplier supplier,
                                                             java.util.function.Function keyFunction) {
        return new CodecImpl((class_3542[]) supplier.get(), keyFunction);
    }

    public static com.mojang.serialization.Codec fromValues(java.util.function.Supplier supplier) {
        return new CodecImpl((class_3542[]) supplier.get(), s -> s);
    }

    public static <T> java.util.function.Function<String, T> lookup(T[] values,
                                                                     java.util.function.Function<T, String> serializer) {
        final java.util.Map<String, T> map = new java.util.HashMap<>();
        for (T value : values) {
            map.put(serializer.apply(value), value);
        }
        return map::get;
    }

    public static java.util.function.Function lookupValues(class_3542[] values) {
        return lookup(values, s -> s.method_15434());
    }

    public static java.util.function.Function lookupGeneric(Object[] values,
                                                             java.util.function.Function serializer) {
        return lookup(values, serializer);
    }
}
