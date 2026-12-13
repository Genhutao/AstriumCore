package org.bukkit.event;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 标注监听器方法：方法必须 public、且恰好 1 个 {@link Event} 子类参数。
 *
 * <p>运行期保留，供 {@code SimplePluginManager} 反射扫描。
 */
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
public @interface EventHandler {

    /** 派发优先级，默认 {@link EventPriority#NORMAL}。 */
    EventPriority priority() default EventPriority.NORMAL;

    /** 为 true 时，事件已取消则跳过该方法（默认 false）。 */
    boolean ignoreCancelled() default false;
}
