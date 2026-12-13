package com.mcchajian.rt.mixin.annotation;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Injection point selector (subset of {@code org.spongepowered.asm.mixin.injection.At}).
 *
 * <p>Supported {@link #value()}: {@code "HEAD"} and {@code "RETURN"}. Every other
 * selector ({@code INVOKE}, {@code TAIL}, {@code FIELD}, {@code CONSTANT}, ...) raises
 * {@code UnsupportedMixinFeatureException} at scan time. The extra Mixin attributes
 * ({@code target}, {@code ordinal}, {@code shift}, {@code args}, {@code slice}) are
 * declared for source compatibility only and are rejected when set.</p>
 */
@Retention(RetentionPolicy.RUNTIME)
@Target({})
public @interface At {

    /** Injection point kind: {@code HEAD} or {@code RETURN}. */
    String value();

    /** Unsupported (must stay empty). */
    String target() default "";

    /** Unsupported (must stay -1). */
    int ordinal() default -1;

    /** Unsupported (must stay 0). */
    int shift() default 0;

    /** Unsupported (must stay empty). */
    String[] args() default {};
}
