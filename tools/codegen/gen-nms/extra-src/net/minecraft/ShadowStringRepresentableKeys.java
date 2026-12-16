package net.minecraft;

import com.mojang.serialization.DynamicOps;
import com.mojang.serialization.Keyable;
import java.util.Arrays;
import java.util.stream.Stream;

/**
 * Real {@code StringRepresentable.keys(StringRepresentable[])} semantics: the decompiled
 * method returns a {@code Keyable} whose {@code keys(DynamicOps)} streams
 * {@code ops.createString(each.getSerializedName())}. The generated static method cannot
 * cross the C++ dispatch ABI (array parameter of a generated interface), so a
 * {@code java_native} rule instantiates this helper instead.
 */
public final class ShadowStringRepresentableKeys implements Keyable {

    private final class_3542[] values;

    public ShadowStringRepresentableKeys(final class_3542[] values) {
        this.values = values;
    }

    @Override
    public <T> Stream<T> keys(final DynamicOps<T> ops) {
        return Arrays.stream(values).map(class_3542::method_15434).map(ops::createString);
    }
}
