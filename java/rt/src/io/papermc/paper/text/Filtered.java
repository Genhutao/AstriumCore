package io.papermc.paper.text;

import java.util.Objects;

public interface Filtered<T> {
    static <T> Filtered<T> of(T raw, T filtered) {
        record Value<T>(T raw, T filtered) implements Filtered<T> {}
        return new Value<>(Objects.requireNonNull(raw, "raw"), filtered);
    }

    T raw();
    T filtered();
}
