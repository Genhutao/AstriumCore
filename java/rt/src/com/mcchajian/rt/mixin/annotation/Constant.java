package com.mcchajian.rt.mixin.annotation;

import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;

/**
 * Constant selector for {@link ModifyConstant}: exactly one of the members is set explicitly.
 * Supported kinds: int, long, float, double, String and class literal.
 */
@Retention(RetentionPolicy.RUNTIME)
public @interface Constant {

    int intValue() default 0;

    long longValue() default 0L;

    float floatValue() default 0F;

    double doubleValue() default 0D;

    String stringValue() default "";

    Class<?> classValue() default Object.class;
}
