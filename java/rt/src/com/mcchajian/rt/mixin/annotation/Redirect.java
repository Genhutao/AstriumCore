package com.mcchajian.rt.mixin.annotation;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Call redirection, compatible subset of
 * {@code org.spongepowered.asm.mixin.injection.Redirect}.
 *
 * <p>Supported: exactly one target method name (optionally one explicit descriptor), exactly
 * one {@link At} whose value is {@code INVOKE} with an explicit method-call {@code target}.
 * The handler replaces the matched invocation: its parameters are the invocation receiver
 * (for non-static calls) followed by the invocation arguments, and its return type is the
 * invocation return type (void for void calls).</p>
 */
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.METHOD)
public @interface Redirect {

    /** Exactly one target method name. */
    String[] method() default {};

    /** Optional explicit JVM descriptor, e.g. {@code "(I)I"}; empty means "any signature". */
    String[] desc() default {};

    /** Exactly one injection point; must be {@code INVOKE} (or {@code @At(target=...)}). */
    At[] at() default {};

    /** Minimum number of matched injection points; -1 means "use config defaultRequire". */
    int require() default -1;

    /** Expected number of matched injection points; -1 means "do not check". */
    int expect() default -1;
}
