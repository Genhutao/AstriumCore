package com.mcchajian.rt.mixin.annotation;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Method injection, compatible subset of
 * {@code org.spongepowered.asm.mixin.injection.Inject}.
 *
 * <p>Supported: exactly one target method name (optionally one explicit descriptor),
 * exactly one {@link At} whose value is {@code HEAD} or {@code RETURN}, and
 * {@code cancellable}. Handler signatures accepted by the converter:</p>
 * <ul>
 *   <li>{@code void handler()} — fire and forget</li>
 *   <li>{@code void handler(CallbackInfo ci)} — can inspect/cancel via {@code ci}</li>
 * </ul>
 *
 * <p>{@code locals}, {@code expect} with a mismatch, or handler signatures other than the
 * two above are rejected explicitly.</p>
 */
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.METHOD)
public @interface Inject {

    /** Exactly one target method name (no descriptor syntax in v1). */
    String[] method() default {};

    /** Optional explicit JVM descriptor, e.g. {@code "(I)V"}; empty means "any signature". */
    String[] desc() default {};

    /** Exactly one injection point. */
    At[] at() default {};

    /** If true, the injected code checks {@code ci.isCancelled()} and returns early. */
    boolean cancellable() default false;

    /** Minimum number of matched injection points; -1 means "use config defaultRequire". */
    int require() default -1;

    /** Expected number of matched injection points; -1 means "do not check". */
    int expect() default -1;

    /** Unsupported local capture (must stay empty). */
    String[] locals() default {};
}
