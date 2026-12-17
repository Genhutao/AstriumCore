package net.minecraft;

/**
 * Real {@code CustomData} (class_9279) behaviour: immutable {@code CompoundTag} wrapper used as
 * the {@code minecraft:custom_data} / bucket-entity-data item component.
 *
 * <p>fish-of-thieves' {@code createRandomBucket} calls
 * {@code CustomData.update(DataComponents.BUCKET_ENTITY_DATA, stack, tag -> ...)} while building
 * villager trades in {@code onInitialize}. The generated methods were dispatch stubs. This helper
 * implements the real bodies on top of the real ItemStack component map
 * ({@code method_58695} getOrDefault, {@code method_57379} set, {@code method_57381} remove) and
 * the map-backed {@link ShadowNbt}.
 */
public final class ShadowCustomData {
    private ShadowCustomData() {
    }

    /** CustomData.EMPTY: an empty compound wrapper. */
    public static class_9279 empty() {
        return new class_9279(ShadowNbt.newCompound());
    }

    public static class_9279 of(class_2487 tag) {
        return new class_9279(ShadowNbt.copy(tag == null ? ShadowNbt.newCompound() : tag));
    }

    public static boolean isEmpty(class_9279 self) {
        return self == null || ShadowNbt.isEmpty(self.field_49306);
    }

    /** {@code update(Consumer<CompoundTag>)}: copy tag, run updater, wrap the copy. */
    public static class_9279 update(class_9279 self, java.util.function.Consumer updater) {
        final class_2487 tag = ShadowNbt.copy(self == null ? ShadowNbt.newCompound()
                : (self.field_49306 == null ? ShadowNbt.newCompound() : self.field_49306));
        if (updater != null) {
            updater.accept(tag);
        }
        return new class_9279(tag);
    }

    /** {@code static update(DataComponentType, ItemStack, Consumer<CompoundTag>)}. */
    public static void updateStatic(class_9331 component, class_1799 stack,
                                    java.util.function.Consumer updater) {
        if (stack == null || component == null) {
            return;
        }
        final Object existing = stack.method_58695(component, empty());
        final class_9279 current = existing instanceof class_9279 data ? data : empty();
        final class_9279 updated = update(current, updater);
        if (isEmpty(updated)) {
            stack.method_57381(component);
        } else {
            stack.method_57379(component, updated);
        }
    }

    /** {@code static set(DataComponentType, ItemStack, CompoundTag)}. */
    public static void setStatic(class_9331 component, class_1799 stack, class_2487 tag) {
        if (stack == null || component == null) {
            return;
        }
        if (tag != null && !ShadowNbt.isEmpty(tag)) {
            stack.method_57379(component, of(tag));
        } else {
            stack.method_57381(component);
        }
    }

    public static class_2487 copyTag(class_9279 self) {
        return ShadowNbt.copy(self == null || self.field_49306 == null
                ? ShadowNbt.newCompound() : self.field_49306);
    }

    public static boolean matchedBy(class_9279 self, class_2487 other) {
        final java.util.Map<String, Object> left = self == null
                ? java.util.Map.of() : ShadowNbt.mapOf(self.field_49306);
        return java.util.Objects.equals(left, ShadowNbt.mapOf(other));
    }
}
