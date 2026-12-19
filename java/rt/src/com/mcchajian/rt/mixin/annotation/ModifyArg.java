package com.mcchajian.rt.mixin.annotation;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Parameter modification at a method call, compatible subset of
 * {@code org.spongepowered.asm.mixin.injection.ModifyArg}.
 *
 * <p>Supported: exactly one target method name (optionally one explicit descriptor), exactly
 * one {@link At} whose value is {@code INVOKE} with an explicit method-call {@code target},
 * and {@link #index()} (default 0) selecting the argument of the matched call to replace.
 * Handler signature: {@code (arg[, CallbackInfo]) -> arg}, where {@code arg} matches the
 * selected argument type (or {@code Object} for boxing/casting).</p>
 */
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.METHOD)
public @interface ModifyArg {

    /** Exactly one target method name. */
    String[] method() default {};

    /** Optional explicit JVM descriptor, e.g. {@code "(I)I"}; empty means "any signature". */
    String[] desc() default {};

    /** Exactly one injection point; must be {@code INVOKE} (or {@code @At(target=...)}). */
    At[] at() default {};

    /** Argument index of the matched call to replace (default 0). */
    int index() default 0;

    /** Minimum number of matched injection points; -1 means "use config defaultRequire". */
    int require() default -1;

    /** Expected number of matched injection points; -1 means "do not check". */
    int expect() default -1;
}
