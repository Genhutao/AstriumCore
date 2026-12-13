package net.neoforged.fml.common;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

import net.neoforged.api.distmarker.Dist;

/**
 * 自动注册事件订阅类（NeoForge 侧）。
 *
 * <p>新版 NeoForge 不再写 {@code bus}：加载器按事件类型自动判定 mod 总线（实现
 * {@code IModBusEvent} 的事件）还是游戏总线。本注解保留旧版 {@link Bus} 元素以兼容老
 * 编译产物：显式写了 {@code bus} 就按它路由，没写则自动判定。</p>
 */
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.TYPE)
public @interface EventBusSubscriber {

    Dist[] value() default {Dist.CLIENT, Dist.DEDICATED_SERVER};

    String modid() default "";

    Bus bus() default Bus.AUTO;

    enum Bus {
        /** 自动判定（新版 NeoForge 行为）。 */
        AUTO,
        /** 强制 mod 事件总线（旧版写法）。 */
        MOD,
        /** 强制游戏事件总线（旧版写法）。 */
        GAME
    }
}
