package net.minecraft;

/**
 * Real body for {@code PlacementUtils.countExtra(int baseValue, float chance, int addedAmount)}.
 *
 * <p>biomeswevegone calls it from BWGOverworldTreePlacedFeatures.&lt;clinit&gt;; it was a
 * C++-dispatch stub. Real implementation (decompiled):
 * <pre>
 *   float f = 1.0F / chance;
 *   if (Math.abs(f - (float) ((int) f)) &gt; 1.0E-5F)
 *       throw new IllegalStateException("Chance data cannot be represented as list weight");
 *   WeightedList&lt;IntProvider&gt; weightedList = WeightedList.&lt;IntProvider&gt;builder()
 *       .add(ConstantInt.of(baseValue), (int) f - 1)
 *       .add(ConstantInt.of(baseValue + addedAmount), 1)
 *       .build();
 *   return CountPlacement.of(new WeightedListInt(weightedList));
 * </pre>
 *
 * <p>Mapping verified on the generated tree: WeightedList=class_6012, Builder=class_6012$class_6006
 * (method_34975 add(E,int), method_34974 build), ConstantInt.of=class_6016.method_34998,
 * WeightedListInt=class_6642(class_6012), CountPlacement.of(IntProvider)=class_6793.method_39624.
 */
public final class ShadowPlacementUtils {
    private ShadowPlacementUtils() {}

    /** {@code PlacementUtils.countExtra(int, float, int)}. */
    public static class_6797 countExtra(int baseValue, float chance, int addedAmount) {
        float f = 1.0F / chance;
        if (Math.abs(f - (float) ((int) f)) > 1.0E-5F) {
            throw new IllegalStateException("Chance data cannot be represented as list weight");
        }
        class_6012.class_6006 builder = new class_6012.class_6006();
        builder.method_34975(net.minecraft.class_6016.method_34998(baseValue), (int) f - 1);
        builder.method_34975(net.minecraft.class_6016.method_34998(baseValue + addedAmount), 1);
        class_6012 weightedList = builder.method_34974();
        return net.minecraft.class_6793.method_39624(new net.minecraft.class_6642(weightedList));
    }
}
