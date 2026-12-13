package com.mcchajian.rt.mixin;

/**
 * Base runtime exception of the hand-rolled mixin converter.
 *
 * <p>Unlike real Mixin's lenient "log and continue" behaviour, this converter is
 * deliberately fail-fast: a mixin that cannot be applied completely aborts class
 * transformation with one of these exceptions (or its subclass
 * {@link UnsupportedMixinFeatureException}). There is no silent skip.</p>
 */
public class MixinException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    public MixinException(String message) {
        super(message);
    }

    public MixinException(String message, Throwable cause) {
        super(message, cause);
    }
}
