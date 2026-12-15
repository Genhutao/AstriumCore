package net.minecraft;

/**
 * Concrete {@link class_2941} (EntityDataSerializer) implementation supplied to the generated
 * shadow tree: the mapped type is an interface whose default methods cannot be instantiated, so
 * {@code EntityDataSerializer.forValueType(StreamCodec)} returns this real object instead of null.
 *
 * <p>Semantics: {@code codec()} returns the wrapped real StreamCodec shadow object;
 * {@code copy(value)} returns the value unchanged; {@code createAccessor(id)} returns a real
 * EntityDataAccessor shadow shell.  Full tracker serialization / network sync is not emulated
 * (documented limitation), but object identity and the codec accessor are real.</p>
 */
public class ShadowEntityDataSerializer implements class_2941 {
    public final class_9139 streamCodec;

    public ShadowEntityDataSerializer(final class_9139 streamCodec) {
        this.streamCodec = streamCodec;
    }

    @Override
    public class_9139 codec() {
        return this.streamCodec;
    }

    @Override
    public Object method_12714(final Object value) {
        return value;
    }

    @Override
    public class_2940 method_12717(final int id) {
        return new class_2940(id, this);
    }
}
