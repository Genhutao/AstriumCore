package com.mcchajian.rt.mixin;

/**
 * A single mixin-to-target binding: "apply this mixin's injection requests to this target
 * shadow class".
 *
 * <p>The registry creates one application per (mixin class, target class) pair; the
 * {@link MixinTransformer} receives all applications for the target class being defined.</p>
 */
public final class MixinApplication {

    private final String mixinFqn;
    private final String targetInternalName;
    private final MixinInfo info;

    final byte[] inlineSource;

    MixinApplication(String mixinFqn, String targetInternalName, MixinInfo info) {
        this(mixinFqn, targetInternalName, info, null);
    }

    MixinApplication(String mixinFqn, String targetInternalName, MixinInfo info, byte[] inlineSource) {
        this.inlineSource = inlineSource;
        this.mixinFqn = mixinFqn;
        this.targetInternalName = targetInternalName;
        this.info = info;
    }

    /** Fully qualified mixin class name. */
    public String mixinFqn() {
        return mixinFqn;
    }

    /** Target class in internal form. */
    public String targetInternalName() {
        return targetInternalName;
    }

    /** Scanned mixin description. */
    public MixinInfo info() {
        return info;
    }

    @Override
    public String toString() {
        return "MixinApplication[" + mixinFqn + " -> " + targetInternalName + "]";
    }
}
