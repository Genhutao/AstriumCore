package net.minecraft;

/**
 * Minimal real {@code LerpFunction} (net.minecraft.class_12210) implementations for the
 * {@code LerpFunction.of*} static factories, which the C++ dispatch cannot return (the
 * generated return type is the generated interface, not a concrete shadow class) and which
 * {@code AttributeType.ofNotInterpolated/ofInterpolated} need.
 *
 * <p>Semantics follow the decompiled 1.21.11 source for Step/Constant/Float/Degrees; the
 * color factory falls back to linear float lerp (ARGB packing not reproduced; only init
 * and non-render paths use these shells).</p>
 */
public final class ShadowLerpFunction implements class_12210 {

    /** 0 = constant, 1 = step(threshold), 2 = float linear, 3 = degrees(maxDelta), 4 = color. */
    private final int kind;
    private final float param;

    private ShadowLerpFunction(final int kind, final float param) {
        this.kind = kind;
        this.param = param;
    }

    public static ShadowLerpFunction constant() {
        return new ShadowLerpFunction(0, 0.0F);
    }

    public static ShadowLerpFunction step(final float threshold) {
        return new ShadowLerpFunction(1, threshold);
    }

    public static ShadowLerpFunction ofFloat() {
        return new ShadowLerpFunction(2, 0.0F);
    }

    public static ShadowLerpFunction ofDegrees(final float maxDelta) {
        return new ShadowLerpFunction(3, maxDelta);
    }

    public static ShadowLerpFunction ofColor() {
        return new ShadowLerpFunction(4, 0.0F);
    }

    @Override
    public Object apply(final float delta, final Object start, final Object end) {
        switch (kind) {
            case 0:
                return start;
            case 1:
                return delta >= param ? end : start;
            case 3: {
                if (start instanceof Number && end instanceof Number) {
                    float s = ((Number) start).floatValue();
                    float e = ((Number) end).floatValue();
                    float f = ((e - s + 180.0F) % 360.0F) - 180.0F;
                    if (Math.abs(f) >= param) {
                        return end;
                    }
                    return s + delta * f;
                }
                return delta >= 0.5F ? end : start;
            }
            case 2:
            case 4:
            default:
                if (start instanceof Number && end instanceof Number) {
                    float s = ((Number) start).floatValue();
                    float e = ((Number) end).floatValue();
                    return s + delta * (e - s);
                }
                return start;
        }
    }
}
