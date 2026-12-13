package com.mcchajian.rt.mixin.annotation;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Declares that a field or method of the mixin class is only a compile-time shadow of a
 * member of the target class (subset of {@code org.spongepowered.asm.mixin.Shadow}).
 *
 * <p>v1 semantics: the member is <b>scanned and validated</b> — the target class must
 * contain a member with the same name and descriptor, otherwise the transform aborts with
 * an explicit exception. Shadow <i>call resolution</i> inside handler bodies is not
 * implemented yet (a handler must access the target through
 * {@code CallbackInfo#getTarget()} instead of calling a shadow member).</p>
 */
@Retention(RetentionPolicy.RUNTIME)
@Target({ElementType.FIELD, ElementType.METHOD})
public @interface Shadow {

    /** Unsupported accessor-prefix form (must stay empty). */
    String prefix() default "";
}
