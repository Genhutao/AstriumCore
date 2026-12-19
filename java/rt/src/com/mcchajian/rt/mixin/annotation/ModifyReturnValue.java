package com.mcchajian.rt.mixin.annotation;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * MixinExtras-style return-value transformation, compatible subset of
 * {@code com.llamalad7.mixinextras.injector.ModifyReturnValue}.
 *
 * <p>Supported: exactly one target method (optionally with an explicit descriptor), an optional
 * {@code at} that is {@code @At("RETURN")} (all returns; default) or {@code @At("TAIL")} (last
 * return only). Handler signature: {@code (returnValue[, target-arg-prefix...]) -> returnValue};
 * the first parameter and the return type match the target method's return type (or Object for
 * reference values). Handlers with MixinExtras {@code @Local}/{@code @Share} parameters are not
 * supported and are rejected/skipped.</p>
 */
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.METHOD)
public @interface ModifyReturnValue {

    /** Exactly one target method name. */
    String[] method() default {};

    /** Optional explicit JVM descriptor, e.g. {@code "(I)I"}; empty means "any signature". */
    String[] desc() default {};

    /** Return injection selector: RETURN (default) or TAIL. */
    At[] at() default {};

    /** Kept for source compatibility with MixinExtras; remapping is handled by the scanner. */
    boolean remap() default true;

    /** Minimum number of matched return points; -1 means "use config defaultRequire". */
    int require() default -1;

    /** Expected number of matched return points; -1 means "do not check". */
    int expect() default -1;
}
