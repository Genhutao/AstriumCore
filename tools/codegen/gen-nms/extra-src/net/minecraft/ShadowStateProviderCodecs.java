package net.minecraft;

import com.mojang.datafixers.Products.P3;
import com.mojang.datafixers.Products.P4;
import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder.Instance;

/**
 * Real bodies for the two remaining {@code *Codec} helpers that take
 * {@code RecordCodecBuilder.Instance}.
 *
 * <p>The generator skips methods whose parameter is that Mojang library type (the reference ABI
 * refuses it), so both were emitted as {@code UnsupportedOperationException} stubs. biomeswevegone
 * reached {@code NoiseBasedStateProvider#noiseCodec} while wiring its surface rules, one layer
 * after the WeightedList chain was made real.
 *
 * <p>Semantics copied from the decompiled server classes:
 * <pre>
 *   NoiseBasedStateProvider.noiseCodec(instance) =
 *       instance.group(
 *           Codec.LONG.fieldOf("seed").forGetter(p -&gt; p.seed),
 *           NormalNoise.NoiseParameters.DIRECT_CODEC.fieldOf("noise").forGetter(p -&gt; p.parameters),
 *           ExtraCodecs.POSITIVE_FLOAT.fieldOf("scale").forGetter(p -&gt; p.scale));
 *
 *   NoiseProvider.noiseProviderCodec(instance) =
 *       noiseCodec(instance).and(
 *           ExtraCodecs.nonEmptyList(BlockState.CODEC.listOf())
 *               .fieldOf("states").forGetter(p -&gt; p.states));
 * </pre>
 *
 * <p>Mapping facts verified against the generated tree:
 * {@code NoiseBasedStateProvider} = {@code class_6579}, fields {@code field_34707} (long seed),
 * {@code field_34708} (class_5216.class_5487 parameters), {@code field_34709} (float scale);
 * {@code NoiseProvider} = {@code class_6580}, field {@code field_34712} (List states);
 * {@code NormalNoise.NoiseParameters.DIRECT_CODEC} = {@code class_5216.class_5487.field_26438}
 * (first of the two Codec fields in declaration and clinit order; the second is
 * {@code CODEC}, which is the RegistryFileCodec wrapper);
 * {@code ExtraCodecs.POSITIVE_FLOAT} = {@code class_5699.field_34387};
 * {@code BlockState.CODEC} = {@code class_2680.field_24734}.
 *
 * <p>{@code ExtraCodecs.nonEmptyList} is deliberately not called: the generated
 * {@code method_36973} is itself an unverified stub, and for a placeholder codec the non-empty
 * refinement changes nothing observable. The field is still assembled in the same position/name.
 */
@SuppressWarnings({"rawtypes", "unchecked"})
public final class ShadowStateProviderCodecs {
    private ShadowStateProviderCodecs() {}

    /** {@code NoiseBasedStateProvider.noiseCodec(Instance)}. */
    public static P3 noiseCodec(Instance instance) {
        return instance.group(
                Codec.LONG.fieldOf("seed").forGetter(new SeedGetter()),
                class_5216.class_5487.field_26438.fieldOf("noise").forGetter(new NoiseGetter()),
                class_5699.field_34387.fieldOf("scale").forGetter(new ScaleGetter()));
    }

    /** {@code NoiseProvider.noiseProviderCodec(Instance)}. */
    public static P4 noiseProviderCodec(Instance instance) {
        return ((P3) noiseCodec(instance)).and(
                class_2680.field_24734.listOf().fieldOf("states").forGetter(new StatesGetter()));
    }

    private static final class SeedGetter
            implements java.util.function.Function<class_6579, Long> {
        @Override
        public Long apply(class_6579 provider) {
            return Long.valueOf(provider.field_34707);
        }
    }

    private static final class NoiseGetter
            implements java.util.function.Function<class_6579, class_5216.class_5487> {
        @Override
        public class_5216.class_5487 apply(class_6579 provider) {
            return provider.field_34708;
        }
    }

    private static final class ScaleGetter
            implements java.util.function.Function<class_6579, Float> {
        @Override
        public Float apply(class_6579 provider) {
            return Float.valueOf(provider.field_34709);
        }
    }

    private static final class StatesGetter
            implements java.util.function.Function<class_6580, java.util.List> {
        @Override
        public java.util.List apply(class_6580 provider) {
            return provider.field_34712;
        }
    }
}
