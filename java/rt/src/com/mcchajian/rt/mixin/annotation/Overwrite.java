package com.mcchajian.rt.mixin.annotation;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * <b>Unsupported</b> in v1. Declared so that real mixin sources still compile against our
 * annotation package; {@code MixinScanner} rejects it with
 * {@code UnsupportedMixinFeatureException} instead of silently ignoring the overwrite.
 */
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.METHOD)
public @interface Overwrite {

    /** Target method constraints (unsupported). */
    String[] method() default {};

    /** Unsupported (must stay false). */
    boolean remap() default true;
}
