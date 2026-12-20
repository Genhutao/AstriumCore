package com.mcchajian.rt.mixin.annotation;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Injection point selector (subset of {@code org.spongepowered.asm.mixin.injection.At}).
 *
 * <p>Supported {@link #value()}: {@code HEAD}, {@code RETURN}, {@code TAIL},
 * {@code INVOKE} and {@code FIELD}. Other selectors raise
 * {@code UnsupportedMixinFeatureException} at scan time. {@code target} is supported for
 * INVOKE/FIELD; {@code ordinal} for INVOKE/FIELD/RETURN; {@code shift} (BEFORE/AFTER/BY
 * with {@code by}) for INVOKE/FIELD; {@code opcode} for FIELD. {@code args} remains
 * rejected.</p>
 */
@Retention(RetentionPolicy.RUNTIME)
@Target({})
public @interface At {

    /** Injection point kind: {@code HEAD} or {@code RETURN}. */
    String value();

    /** Unsupported (must stay empty). */
    String target() default "";

    /** Unsupported (must stay -1). */
    int ordinal() default -1;

    /** Field/instruction shift: {@code BEFORE} (default) or {@code AFTER}. */
    Shift shift() default Shift.BEFORE;

    /** Field access opcode filter for {@code FIELD} (e.g. 181=PUTFIELD, 178=GETSTATIC); -1 = any. */
    int opcode() default -1;

    /** Unsupported (must stay empty). */
    String[] args() default {};

    /** Shift enum mirroring Mixin {@code At.Shift} (subset). */
    enum Shift {
        BEFORE,
        AFTER
    }
}
