package com.mcchajian.rt.mixin.annotation;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Declares an accessor method on a mixin: the mixin method itself is rewritten to read or
 * write a field of the target class (subset of
 * {@code org.spongepowered.asm.mixin.gen.Accessor}).
 *
 * <p>Semantics implemented by this runtime:</p>
 * <ul>
 *   <li>{@code value} is the target field name. When empty the field name is derived from
 *       the method name ({@code getFoo}/{@code isFoo}/{@code setFoo} → {@code foo}, then
 *       {@code foo});</li>
 *   <li>no-arg non-void method → getter ({@code getstatic}/{@code getfield});</li>
 *   <li>one-arg void method → setter ({@code putstatic}/{@code putfield});</li>
 *   <li>static-ness follows the target field: the accessor method must be static exactly
 *       when the target field is static (the rewritten body uses getstatic/putstatic for
 *       static fields and getfield/putfield for instance fields).</li>
 * </ul>
 */
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.METHOD)
public @interface Accessor {

    /** Target field name; empty means "derive from the method name". */
    String value() default "";
}
