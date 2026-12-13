package net.minecraftforge.fml.common;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

import net.minecraftforge.api.distmarker.Dist;

/**
 * Forge mod 主类注解（与真实 Forge 1.20.x 同名同结构）。
 *
 * <p>加载器用 ASM 直接读该注解，不依赖反射（注解类型缺失也不影响识别）；mod 类本身是
 * 由本实现构造的。</p>
 */
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.TYPE)
public @interface Mod {

    /** mod id。 */
    String value();

    /**
     * 自动注册事件订阅类（静态 {@code @SubscribeEvent} 方法）。
     */
    @Retention(RetentionPolicy.RUNTIME)
    @Target(ElementType.TYPE)
    @interface EventBusSubscriber {

        /** 生效的物理端（默认两端都生效）。 */
        Dist[] value() default {Dist.CLIENT, Dist.DEDICATED_SERVER};

        /** 限定 mod id（空串 = 不限定）。 */
        String modid() default "";

        /** 注册到哪条总线。 */
        Bus bus() default Bus.FORGE;

        enum Bus {
            FORGE,
            MOD
        }
    }

    /** 标记"从这里取 mod 实例"的字段（真实 Forge 的 @Mod.Instance；本实现保留注解以兼容编译产物）。 */
    @Retention(RetentionPolicy.RUNTIME)
    @Target(ElementType.FIELD)
    @interface Instance {
    }
}
