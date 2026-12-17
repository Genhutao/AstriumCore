package net.minecraft;

import com.mojang.datafixers.Products.P3;
import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder.Instance;

/**
 * Real bodies for {@code TrunkPlacer.trunkPlacerParts} and {@code RootPlacer.rootPlacerParts}.
 *
 * <p>Same generator gap as {@link ShadowFoliagePlacerParts}: the parameter type
 * {@code RecordCodecBuilder.Instance} is a Mojang library type the reference ABI refuses, so the
 * methods were emitted as {@code UnsupportedOperationException} stubs. moderner-beta calls them
 * while registering its tree features, which aborted {@code onInitialize}.
 *
 * <p>Semantics copied from the decompiled server classes:
 * <pre>
 *   TrunkPlacer.trunkPlacerParts(instance) =
 *       instance.group(
 *           Codec.intRange(0, 32).fieldOf("base_height").forGetter(p -&gt; p.baseHeight),
 *           Codec.intRange(0, 24).fieldOf("height_rand_a").forGetter(p -&gt; p.heightRandA),
 *           Codec.intRange(0, 24).fieldOf("height_rand_b").forGetter(p -&gt; p.heightRandB));
 *
 *   RootPlacer.rootPlacerParts(instance) =
 *       instance.group(
 *           IntProvider.CODEC.fieldOf("trunk_offset_y").forGetter(p -&gt; p.trunkOffsetY),
 *           BlockStateProvider.CODEC.fieldOf("root_provider").forGetter(p -&gt; p.rootProvider),
 *           AboveRootPlacement.CODEC.optionalFieldOf("above_root_placement")
 *               .forGetter(p -&gt; p.aboveRootPlacement));
 * </pre>
 *
 * <p>Mapping facts verified against the shadow tree and the generated constructors (field order
 * taken from the bytecode, not guessed):
 * {@code TrunkPlacer} = {@code class_5141}, fields {@code field_23760/field_23761/field_23762}
 * assigned from constructor args 1/2/3;
 * {@code RootPlacer} = {@code class_7387}, fields {@code field_38868/field_38780/field_38869}
 * assigned from constructor args 1/2/3;
 * {@code IntProvider.CODEC} = {@code class_6017.field_29946};
 * {@code BlockStateProvider.CODEC} = {@code class_4651.field_24937};
 * {@code AboveRootPlacement.CODEC} = {@code class_7398.field_38865}.
 */
@SuppressWarnings({"rawtypes", "unchecked"})
public final class ShadowTreePlacerParts {
    private ShadowTreePlacerParts() {}

    /** {@code TrunkPlacer.trunkPlacerParts(Instance)}. */
    public static P3 trunkPlacerParts(Instance instance) {
        return instance.group(
                Codec.intRange(0, 32).fieldOf("base_height").forGetter(new BaseHeightGetter()),
                Codec.intRange(0, 24).fieldOf("height_rand_a").forGetter(new HeightRandAGetter()),
                Codec.intRange(0, 24).fieldOf("height_rand_b").forGetter(new HeightRandBGetter()));
    }

    /** {@code RootPlacer.rootPlacerParts(Instance)}. */
    public static P3 rootPlacerParts(Instance instance) {
        return instance.group(
                class_6017.field_29946.fieldOf("trunk_offset_y").forGetter(new TrunkOffsetYGetter()),
                class_4651.field_24937.fieldOf("root_provider").forGetter(new RootProviderGetter()),
                class_7398.field_38865.optionalFieldOf("above_root_placement")
                        .forGetter(new AboveRootGetter()));
    }

    private static final class BaseHeightGetter
            implements java.util.function.Function<class_5141, Integer> {
        @Override
        public Integer apply(class_5141 placer) {
            return Integer.valueOf(placer.field_23760);
        }
    }

    private static final class HeightRandAGetter
            implements java.util.function.Function<class_5141, Integer> {
        @Override
        public Integer apply(class_5141 placer) {
            return Integer.valueOf(placer.field_23761);
        }
    }

    private static final class HeightRandBGetter
            implements java.util.function.Function<class_5141, Integer> {
        @Override
        public Integer apply(class_5141 placer) {
            return Integer.valueOf(placer.field_23762);
        }
    }

    private static final class TrunkOffsetYGetter
            implements java.util.function.Function<class_7387, class_6017> {
        @Override
        public class_6017 apply(class_7387 placer) {
            return placer.field_38868;
        }
    }

    private static final class RootProviderGetter
            implements java.util.function.Function<class_7387, class_4651> {
        @Override
        public class_4651 apply(class_7387 placer) {
            return placer.field_38780;
        }
    }

    private static final class AboveRootGetter
            implements java.util.function.Function<class_7387, java.util.Optional> {
        @Override
        public java.util.Optional apply(class_7387 placer) {
            return placer.field_38869;
        }
    }
}
