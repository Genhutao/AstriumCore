package net.neoforged.fml.common;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * NeoForge mod 主类注解（与 NeoForge 1.21.x 同名同结构）。
 *
 * <p>加载器用 ASM 直接读该注解，不依赖反射。</p>
 */
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.TYPE)
public @interface Mod {

    /** mod id。 */
    String value();
}
