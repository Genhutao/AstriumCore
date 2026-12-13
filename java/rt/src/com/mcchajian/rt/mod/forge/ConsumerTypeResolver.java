package com.mcchajian.rt.mod.forge;

import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.util.function.Consumer;

/**
 * 从 {@link Consumer} 实例里解析它监听的事件类型。
 *
 * <p>真实 Forge/NeoForge 的 {@code IEventBus#addListener(Consumer<T>)} 需要知道 {@code T}。
 * Java 的泛型在 lambda 上被擦除（lambda 类只实现 raw {@code Consumer}），真实 FML 依赖
 * {@code TypeResolver} 读 lambda 类的常量池（需要 {@code --add-opens}）。本实现分两步：</p>
 * <ol>
 *   <li>如果消费者是<b>显式类</b>（如 {@code class Handler implements Consumer<FMLCommonSetupEvent>}）
 *       或匿名类，泛型接口还在，直接解析出实参；</li>
 *   <li>lambda / 方法引用解析不出来时返回 {@code null}，由
 *       {@link EventBusCore} 退化为"调用期动态类型过滤"（在 lambda 入口 checkcast 失败即跳过）。</li>
 * </ol>
 */
final class ConsumerTypeResolver {

    private ConsumerTypeResolver() {
    }

    /**
     * @return 解析出的具体事件类；解析不出来（lambda）返回 null
     */
    static Class<?> resolve(final Consumer<?> consumer, final Class<?> baseEvent) {
        final Class<?> found = resolveFromGenericInterface(consumer.getClass());
        if (found != null && baseEvent.isAssignableFrom(found)) {
            return found;
        }
        return null;
    }

    /** 沿类/接口层级找 {@code Consumer<X>}，解析出 X（只处理可直接落地为 Class 的情形）。 */
    private static Class<?> resolveFromGenericInterface(final Class<?> type) {
        for (Type itf : type.getGenericInterfaces()) {
            final Class<?> found = resolveConsumer(itf);
            if (found != null) {
                return found;
            }
        }
        final Type superType = type.getGenericSuperclass();
        if (superType instanceof ParameterizedType) {
            final Class<?> raw = rawClass(superType);
            if (raw != null) {
                final Class<?> found = resolveFromGenericInterface(raw);
                if (found != null) {
                    return found;
                }
            }
        } else if (type.getSuperclass() != null && type.getSuperclass() != Object.class) {
            final Class<?> found = resolveFromGenericInterface(type.getSuperclass());
            if (found != null) {
                return found;
            }
        }
        return null;
    }

    /** 判断一个泛型父类型是否是 {@code Consumer<X>} 并取出 X。 */
    private static Class<?> resolveConsumer(final Type type) {
        if (!(type instanceof ParameterizedType)) {
            return null;
        }
        final ParameterizedType parameterized = (ParameterizedType) type;
        if (rawClass(parameterized) != Consumer.class) {
            return null;
        }
        final Type[] arguments = parameterized.getActualTypeArguments();
        if (arguments.length != 1) {
            return null;
        }
        final Type argument = arguments[0];
        if (argument instanceof Class<?>) {
            return (Class<?>) argument;
        }
        return null;
    }

    private static Class<?> rawClass(final Type type) {
        if (type instanceof Class<?>) {
            return (Class<?>) type;
        }
        if (type instanceof ParameterizedType) {
            final Type raw = ((ParameterizedType) type).getRawType();
            return raw instanceof Class<?> ? (Class<?>) raw : null;
        }
        return null;
    }
}
