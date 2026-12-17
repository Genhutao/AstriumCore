package net.minecraft;

import com.mojang.datafixers.Products.P2;
import com.mojang.datafixers.Products.P3;
import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder.Instance;

/**
 * Real bodies for the two {@code *Parts} helpers that the generator skips because their parameter is
 * {@code RecordCodecBuilder.Instance}, a Mojang library type the reference ABI refuses.
 *
 * <p>Semantics copied from the decompiled server classes:
 * <pre>
 *   FoliagePlacer.foliagePlacerParts(instance) =
 *       instance.group(
 *           IntProvider.codec(0, 16).fieldOf("radius").forGetter(p -&gt; p.radius),
 *           IntProvider.codec(0, 16).fieldOf("offset").forGetter(p -&gt; p.offset));
 *
 *   BlobFoliagePlacer.blobParts(instance) =
 *       foliagePlacerParts(instance).and(
 *           Codec.intRange(0, 16).fieldOf("height").forGetter(p -&gt; p.height));
 * </pre>
 *
 * <p>Mapping facts verified against the shadow tree:
 * {@code IntProvider} = {@code class_6017} (NOT {@code class_6018}, which is
 * {@code IntProviderType}); {@code IntProvider.codec(int,int)} = {@code class_6017.method_35004};
 * {@code FoliagePlacer.radius} = {@code class_4647.field_23753};
 * {@code FoliagePlacer.offset} = {@code class_4647.field_21296};
 * {@code BlobFoliagePlacer.height} = {@code class_4646.field_23752}.
 */
@SuppressWarnings({"rawtypes", "unchecked"})
public final class ShadowFoliagePlacerParts {
    private ShadowFoliagePlacerParts() {}

    /** {@code FoliagePlacer.foliagePlacerParts(Instance)}. */
    public static P2 foliagePlacerParts(Instance instance) {
        Codec codec = class_6017.method_35004(0, 16);
        return instance.group(
                codec.fieldOf("radius").forGetter(new RadiusGetter()),
                codec.fieldOf("offset").forGetter(new OffsetGetter()));
    }

    /** {@code BlobFoliagePlacer.blobParts(Instance)}. */
    public static P3 blobParts(Instance instance) {
        return ((P2) foliagePlacerParts(instance)).and(
                Codec.intRange(0, 16).fieldOf("height").forGetter(new HeightGetter()));
    }

    private static final class RadiusGetter
            implements java.util.function.Function<class_4647, class_6017> {
        @Override
        public class_6017 apply(class_4647 placer) {
            return placer.field_23753;
        }
    }

    private static final class OffsetGetter
            implements java.util.function.Function<class_4647, class_6017> {
        @Override
        public class_6017 apply(class_4647 placer) {
            return placer.field_21296;
        }
    }

    private static final class HeightGetter
            implements java.util.function.Function<class_4646, Integer> {
        @Override
        public Integer apply(class_4646 placer) {
            return Integer.valueOf(placer.field_23752);
        }
    }
}
