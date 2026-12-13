package com.mcchajian.rt.mixin.annotation;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Hand-rolled minimal Mixin marker, drop-in compatible with the subset of
 * {@code org.spongepowered.asm.mixin.Mixin} that the runtime converter understands.
 *
 * <p>Only the fields used by our converter are declared. {@code value} is the
 * class-literal form ({@code @Mixin(SomeTarget.class)}); {@code targets} is the
 * string form ({@code @Mixin(targets = "net.minecraft.world.level.Level")}). String
 * targets are preferred for shadow classes that are not on the mixin compile classpath.</p>
 *
 * <p>See {@code MixinScanner} for the exact accepted subset; anything unsupported in a
 * mixin class is rejected with an explicit exception instead of being ignored.</p>
 */
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.TYPE)
public @interface Mixin {

    /** Target class literals. */
    Class<?>[] value() default {};

    /** Target class names (dotted FQN or internal name). */
    String[] targets() default {};

    /** Accepted for source compatibility; ordering is not implemented (must be 1000). */
    int priority() default 1000;
}
