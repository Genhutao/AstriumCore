package com.mcchajian.rt.mixin.annotation;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Constant rewriting, compatible subset of
 * {@code org.spongepowered.asm.mixin.injection.ModifyConstant}.
 *
 * <p>Supported: exactly one target method name (optionally one explicit descriptor), one
 * {@link Constant} selector (int/long/float/double/String/class literal) and an optional
 * {@code @At("HEAD")} (or no {@code at}, which selects the whole method). Every matching
 * constant instruction is replaced by the handler result. Handler signature:
 * {@code (constant[, target-arg-prefix...][, CallbackInfo]) -> constant}; the value
 * parameter and return type match the constant type (or Object for reference constants /
 * boxed rewriting).</p>
 */
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.METHOD)
public @interface ModifyConstant {

    /** Exactly one target method name. */
    String[] method() default {};

    /** Optional explicit JVM descriptor, e.g. {@code "(I)I"}; empty means "any signature". */
    String[] desc() default {};

    /** Constant selector; exactly one {@link Constant} in v1. */
    Constant[] constant() default {};

    /** Optional injection selector; only HEAD / absent is implemented in v1. */
    At[] at() default {};

    /** Ordered match selector: -1 = every matching constant, >=0 = the Nth match. */
    int ordinal() default -1;

    /** Minimum number of replaced constants; -1 means "use config defaultRequire". */
    int require() default -1;

    /** Expected number of replaced constants; -1 means "do not check". */
    int expect() default -1;
}
