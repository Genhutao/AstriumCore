package net.minecraft;

/**
 * Concrete {@code StreamCodec.CodecOperation} (class_9139.class_9140) used by ByteBufCodecs
 * factory rules.  Real semantics for init: {@code apply(codec)} returns the supplied StreamCodec
 * shadow object unchanged (the real list/collection/length-prefix framing is not emulated;
 * documented limitation).  This keeps factories non-null so mods can build codec chains
 * (e.g. artifacts components: ByteBufCodecs.list().apply(...)).
 */
public class ShadowCodecOperation implements class_9139.class_9140 {
    @Override
    public class_9139 apply(final class_9139 codec) {
        return codec;
    }
}
