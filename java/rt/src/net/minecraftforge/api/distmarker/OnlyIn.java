package net.minecraftforge.api.distmarker;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 标记某个类/成员只在指定物理端存在（Forge 侧最小实现）。
 *
 * <p>本实现是专用服务端，因此 {@code @OnlyIn(Dist.CLIENT)} 的成员在加载器侧不被执行；
 * 注解本身只是"可见性声明"，不做字节码裁剪。</p>
 */
@Retention(RetentionPolicy.RUNTIME)
@Target({ElementType.TYPE, ElementType.METHOD, ElementType.FIELD, ElementType.CONSTRUCTOR})
public @interface OnlyIn {
    Dist[] value();
}
