package com.mcchajian.rt.mixin;

/**
 * Thrown when a mixin uses a feature (annotation, injector, {@code @At} selector,
 * handler signature, ...) that the v1 converter does not implement.
 *
 * <p>This is intentionally a hard error: unsupported mixin surface must never be
 * "silently ignored", because that would produce a mod that loads but does not do what
 * its author wrote.</p>
 */
public class UnsupportedMixinFeatureException extends MixinException {

    private static final long serialVersionUID = 1L;

    private final String feature;
    private final String location;

    public UnsupportedMixinFeatureException(String feature, String location, String detail) {
        super("unsupported mixin feature '" + feature + "'"
                + (location == null || location.isEmpty() ? "" : " at " + location)
                + ": " + detail);
        this.feature = feature;
        this.location = location == null ? "" : location;
    }

    /** The unsupported feature id, e.g. {@code @Redirect} or {@code @At("INVOKE")}. */
    public String feature() {
        return feature;
    }

    /** Where the feature was found (class / member), never {@code null}. */
    public String location() {
        return location;
    }
}
