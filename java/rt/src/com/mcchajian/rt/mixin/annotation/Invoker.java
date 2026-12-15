package com.mcchajian.rt.mixin.annotation;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Declares an invoker method on a mixin: the mixin method itself is rewritten to call a
 * method of the target class (subset of {@code org.spongepowered.asm.mixin.gen.Invoker}).
 *
 * <p>Semantics implemented by this runtime:</p>
 * <ul>
 *   <li>{@code value} is the target method name. When empty the name is derived from the
 *       method name ({@code callFoo}/{@code invokeFoo} → {@code foo}, then {@code foo});</li>
 *   <li>the target method is looked up by name and descriptor: the accessor's parameter
 *       types plus its return type (the mixin method has the same descriptor as the target
 *       method). Static ties follow the target method: static accessor → invokestatic,
 *       instance accessor → invokevirtual with {@code this} as the receiver.</li>
 * </ul>
 */
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.METHOD)
public @interface Invoker {

    /** Target method name; empty means "derive from the method name". */
    String value() default "";
}
