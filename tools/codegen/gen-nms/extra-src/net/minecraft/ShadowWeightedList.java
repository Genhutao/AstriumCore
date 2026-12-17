package net.minecraft;

import java.util.List;

/**
 * Real bodies for {@code WeightedList} construction, which the generator left as parameter-dropping
 * stubs.
 *
 * <p>biomeswevegone calls {@code WeightedList.builder()...build()} while registering its biomes and
 * died with {@code UnsupportedOperationException: WeightedList$Builder#build()}. Following that down:
 * {@code Builder.build()} was a C++-dispatch stub, and the constructors it needs
 * ({@code WeightedList(List)}, {@code Compact(List)}, {@code Flat(List,int)}) were generated from
 * ctor-plan rows whose field-assignment column was empty - so they accepted their arguments and
 * stored nothing.
 *
 * <p>Semantics copied from the decompiled server class:
 * <pre>
 *   WeightedList(List items) {
 *       this.items = List.copyOf(items);
 *       this.totalWeight = WeightedRandom.getTotalWeight(items, Weighted::weight);
 *       if (totalWeight == 0)        this.selector = null;
 *       else if (totalWeight &lt; 64)   this.selector = new Flat(items, totalWeight);
 *       else                         this.selector = new Compact(items);
 *   }
 *   Builder.build() = new WeightedList(this.result.build());
 * </pre>
 *
 * <p>Mapping facts verified against the generated classes:
 * {@code WeightedList} = {@code class_6012}, {@code items} = {@code field_29935},
 * {@code totalWeight} = {@code field_29934}, {@code selector} = {@code field_55647};
 * {@code Flat} = {@code class_10580(List,int)}; {@code Compact} = {@code class_10579(List)};
 * {@code Weighted} weight = {@code class_6010.comp_2543};
 * {@code WeightedRandom.getTotalWeight} = {@code class_6011.method_34984(List,ToIntFunction)};
 * {@code Builder.result} = {@code class_6006.field_29926} (Guava ImmutableList.Builder).
 */
@SuppressWarnings({"rawtypes", "unchecked"})
public final class ShadowWeightedList {
    private ShadowWeightedList() {}

    /** {@code WeightedList(List)} - the real constructor body. */
    public static void initList(class_6012 self, List items) {
        self.field_29935 = List.copyOf(items);
        self.field_29934 = class_6011.method_34984(items,
                weighted -> ((class_6010) weighted).comp_2543);
        if (self.field_29934 == 0) {
            self.field_55647 = null;
            return;
        }
        // Build the selector and seed its array directly: the Flat/Compact constructors accept
        // their list and store nothing (empty ctor-plan rows), so calling them would leave the
        // selector with a null entries array and NPE on the first get().
        if (self.field_29934 < 64) {
            class_6012.class_10580 flat = new class_6012.class_10580();
            initFlat(flat, self.field_29935, self.field_29934);
            self.field_55647 = flat;
        } else {
            class_6012.class_10579 compact = new class_6012.class_10579();
            initCompact(compact, self.field_29935);
            self.field_55647 = compact;
        }
    }

    /** {@code WeightedList.of()} - an empty list (selector is null, as in vanilla). */
    public static class_6012 empty() {
        class_6012 list = new class_6012();
        initList(list, java.util.List.of());
        return list;
    }

    /** {@code WeightedList.of(E)} - one element with weight 1. */
    public static class_6012 single(Object element) {
        class_6012 list = new class_6012();
        initList(list, java.util.List.of(new class_6010(element, 1)));
        return list;
    }

    /** {@code WeightedList.of(List)}. */
    public static class_6012 fromList(java.util.List items) {
        class_6012 list = new class_6012();
        initList(list, items);
        return list;
    }

    /** {@code WeightedList.of(Weighted...)}. */
    public static class_6012 fromWeights(Object[] items) {
        class_6012 list = new class_6012();
        initList(list, java.util.Arrays.asList(items));
        return list;
    }

    /** {@code WeightedList.builder()}. */
    public static class_6012.class_6006 newBuilder() {
        return new class_6012.class_6006();
    }

    /**
     * {@code WeightedList.Builder.build()}.
     *
     * <p>Deliberately does NOT call {@code new WeightedList(List)}: the generated constructor for
     * that signature accepts the list and stores nothing (its ctor-plan row has no field
     * assignments, because the real body calls List.copyOf and branches on the total weight). It
     * would also require the Flat/Compact constructors to store their arrays, which they likewise
     * do not. Allocating with the no-arg constructor and seeding the three fields directly keeps the
     * observable state identical to the real constructor without depending on those stubs.
     */
    public static class_6012 build(class_6012.class_6006 builder) {
        // field_29926 is slot-backed (ShadowMemory ref slot S_10FBDE77): the generated
        // getField_29926/setField_29926 accessors are what read/write it, and Builder.add(E,int)
        // seeds the same slot through ensureInstanceRef. Reading the plain Java field here would
        // always yield null, because nothing ever assigns it.
        com.google.common.collect.ImmutableList.Builder result = builder.getField_29926();
        if (result == null) {
            // build() on an empty Builder: seed the slot so a second add/build sees one builder.
            result = com.google.common.collect.ImmutableList.builder();
            builder.setField_29926(result);
        }
        class_6012 list = new class_6012();
        initList(list, result.build());
        return list;
    }

    /** {@code Compact(List)} - stores the entries as a {@code Weighted[]} array. */
    public static void initCompact(class_6012.class_10579 self, List items) {
        self.field_55648 = (class_6010[]) items.toArray(new class_6010[0]);
    }

    /** {@code Flat(List,int)} - expands each entry into {@code size} slots by weight. */
    public static void initFlat(class_6012.class_10580 self, List items, int size) {
        Object[] entries = new Object[size];
        int index = 0;
        for (Object item : items) {
            int weight = ((class_6010) item).comp_2543;
            for (int i = 0; i < weight; ++i) {
                if (index < size) {
                    entries[index++] = item;
                }
            }
        }
        self.field_55649 = entries;
    }
}
