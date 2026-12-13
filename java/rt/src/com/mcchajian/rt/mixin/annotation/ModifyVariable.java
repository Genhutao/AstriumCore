package com.mcchajian.rt.mixin.annotation;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Local-variable modification, compatible subset of
 * {@code org.spongepowered.asm.mixin.injection.ModifyVariable}.
 *
 * <p>v1 supports only {@code at = @At("HEAD")} and a required parameter {@link #index()}
 * (the local variable slot of a method parameter). Non-parameter slots, {@code ordinal}
 * and the redirect-style forms raise {@code UnsupportedMixinFeatureException}.</p>
 *
 * <p>Accepted handler signature: exactly one parameter, non-void return, same
 * (primitive) type as the local variable.</p>
 */
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.METHOD)
public @interface ModifyVariable {

    /** Exactly one target method name (no descriptor syntax in v1). */
    String[] method() default {};

    /** Optional explicit JVM descriptor, e.g. {@code "(II)V"}; empty means "any signature". */
    String[] desc() default {};

    /** Exactly one injection point; must be {@code HEAD}. */
    At[] at() default {};

    /** Local variable slot (parameter slot) to rewrite; required in v1. */
    int index() default -1;

    /** Unsupported local ordinal selector (must stay -1). */
    int ordinal() default -1;

    /** Unsupported (must stay false). */
    boolean argsOnly() default false;

    /** Minimum number of matched injection points; -1 means "use config defaultRequire". */
    int require() default -1;

    /** Unsupported debug printing (must stay false). */
    boolean print() default false;
}
