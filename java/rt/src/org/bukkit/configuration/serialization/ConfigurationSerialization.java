package org.bukkit.configuration.serialization;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.HashMap;
import java.util.Map;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * <b>功能实现</b>的配置序列化注册表 / 反序列化器。
 *
 * <p>与 Bukkit 的 {@code ConfigurationSerialization} 语义一致：
 * <ul>
 *   <li>{@code deserializeObject(Map)}：按 {@value #SERIALIZED_TYPE_KEY} 键查别名注册表 →
 *       依次尝试静态 {@code deserialize(Map)}、静态 {@code valueOf(Map)}、
 *       {@code (Map)} 构造器；</li>
 *   <li>{@link #registerClass(Class)} / {@link #registerClass(Class, String)} /
 *       {@link #unregisterClass(String)}；别名默认取 {@link SerializableAs} 注解，否则类名；</li>
 *   <li>反序列化失败会记录原因并返回 null（由调用方决定报错）。</li>
 * </ul>
 *
 * <p><b>本运行时的扩展（不伪造，只是更宽容的解析）</b>：别名不在注册表时，
 * {@link #getClassByAlias(String)} 会尝试按类名 {@code Class.forName} 加载，
 * 且仅接受实现 {@link ConfigurationSerializable} 的类。真实 Bukkit 里
 * {@code ItemStack}/{@code Vector} 等靠静态块注册，本运行时这些手写类没有注册动作，
 * 没有该回退就无法从 YAML 读回 {@code ==} 对象。
 */
public class ConfigurationSerialization {

    /** 序列化对象在 map 里的类型键。 */
    public static final String SERIALIZED_TYPE_KEY = "==";

    private final Class<? extends ConfigurationSerializable> clazz;
    private static final Map<String, Class<? extends ConfigurationSerializable>> ALIASES =
            new HashMap<>();

    protected ConfigurationSerialization(final Class<? extends ConfigurationSerializable> clazz) {
        this.clazz = clazz;
    }

    /**
     * 找静态/实例的 {@code name(Map)} 方法（返回类型必须是 {@link ConfigurationSerializable}）。
     */
    protected Method getMethod(final String name, final boolean isStatic) {
        try {
            final Method method = clazz.getDeclaredMethod(name, Map.class);
            if (!ConfigurationSerializable.class.isAssignableFrom(method.getReturnType())) {
                return null;
            }
            if (Modifier.isStatic(method.getModifiers()) != isStatic) {
                return null;
            }
            return method;
        } catch (final NoSuchMethodException | SecurityException ex) {
            return null;
        }
    }

    /**
     * 找 {@code (Map)} 构造器。
     */
    protected Constructor<? extends ConfigurationSerializable> getConstructor() {
        try {
            return clazz.getConstructor(Map.class);
        } catch (final NoSuchMethodException | SecurityException ex) {
            return null;
        }
    }

    /**
     * 通过方法反序列化；失败返回 null（原因写日志）。
     */
    protected ConfigurationSerializable deserializeViaMethod(final Method method,
                                                             final Map<String, ?> args) {
        try {
            final ConfigurationSerializable result =
                    (ConfigurationSerializable) method.invoke(null, args);
            if (result != null) {
                return result;
            }
            Logger.getLogger(ConfigurationSerialization.class.getName()).log(Level.SEVERE,
                    "Could not call method ''{0}'' of {1} for deserialization: "
                            + "method returned null", new Object[] {method, clazz});
        } catch (final Throwable ex) {
            Logger.getLogger(ConfigurationSerialization.class.getName()).log(Level.SEVERE,
                    "Could not call method ''{0}'' of {1} for deserialization",
                    new Object[] {method, clazz});
            Logger.getLogger(ConfigurationSerialization.class.getName()).log(Level.SEVERE,
                    ex.getMessage(), ex);
        }
        return null;
    }

    /**
     * 通过构造器反序列化；失败返回 null（原因写日志）。
     */
    protected ConfigurationSerializable deserializeViaCtor(
            final Constructor<? extends ConfigurationSerializable> ctor,
            final Map<String, ?> args) {
        try {
            return ctor.newInstance(args);
        } catch (final Throwable ex) {
            Logger.getLogger(ConfigurationSerialization.class.getName()).log(Level.SEVERE,
                    "Could not call constructor ''{0}'' of {1} for deserialization",
                    new Object[] {ctor, clazz});
            Logger.getLogger(ConfigurationSerialization.class.getName()).log(Level.SEVERE,
                    ex.getMessage(), ex);
        }
        return null;
    }

    /**
     * 用本实例的类反序列化 args。
     */
    public ConfigurationSerializable deserialize(final Map<String, ?> args) {
        if (args == null) {
            throw new IllegalArgumentException("Args must not be null");
        }
        ConfigurationSerializable result = null;
        Method method = null;
        if (result == null && (method = getMethod("deserialize", true)) != null) {
            result = deserializeViaMethod(method, args);
        }
        if (result == null && (method = getMethod("valueOf", true)) != null) {
            result = deserializeViaMethod(method, args);
        }
        if (result == null) {
            final Constructor<? extends ConfigurationSerializable> constructor = getConstructor();
            if (constructor != null) {
                result = deserializeViaCtor(constructor, args);
            }
        }
        return result;
    }

    /**
     * 用指定类反序列化 args。
     */
    public static ConfigurationSerializable deserializeObject(final Map<String, ?> args,
            final Class<? extends ConfigurationSerializable> clazz) {
        return new ConfigurationSerialization(clazz).deserialize(args);
    }

    /**
     * 按 map 里的 {@value #SERIALIZED_TYPE_KEY} 别名反序列化。
     *
     * @throws IllegalArgumentException 缺类型键 / 别名为 null / 类不存在 / 反序列化失败
     */
    public static ConfigurationSerializable deserializeObject(final Map<String, ?> args) {
        final Class<? extends ConfigurationSerializable> clazz;
        if (args.containsKey(SERIALIZED_TYPE_KEY)) {
            try {
                final String alias = (String) args.get(SERIALIZED_TYPE_KEY);
                if (alias == null) {
                    throw new IllegalArgumentException("Cannot have null alias");
                }
                clazz = getClassByAlias(alias);
                if (clazz == null) {
                    throw new IllegalArgumentException(
                            "Specified class does not exist ('" + alias + "')");
                }
            } catch (final ClassCastException ex) {
                ex.fillInStackTrace();
                throw ex;
            }
        } else {
            throw new IllegalArgumentException(
                    "Args doesn't contain type key ('" + SERIALIZED_TYPE_KEY + "')");
        }
        final ConfigurationSerializable result = new ConfigurationSerialization(clazz).deserialize(args);
        if (result == null) {
            throw new IllegalArgumentException(
                    "Could not deserialize object of class " + clazz.getName()
                            + "（该类没有可用的静态 deserialize/valueOf(Map) 或 (Map) 构造器）");
        }
        return result;
    }

    /**
     * 注册类（别名 = {@link #getAlias(Class)} 与类名）。
     */
    public static void registerClass(final Class<? extends ConfigurationSerializable> clazz) {
        if (clazz == null) {
            throw new IllegalArgumentException("Class cannot be null");
        }
        final DelegateDeserialization delegate =
                clazz.getAnnotation(DelegateDeserialization.class);
        if (delegate == null) {
            registerClass(clazz, getAlias(clazz));
            registerClass(clazz, clazz.getName());
        }
    }

    /**
     * 按指定别名注册类。
     */
    public static void registerClass(final Class<? extends ConfigurationSerializable> clazz,
                                     final String alias) {
        if (clazz == null || alias == null) {
            throw new IllegalArgumentException("Class and alias cannot be null");
        }
        synchronized (ALIASES) {
            ALIASES.put(alias, clazz);
        }
    }

    /**
     * 注销别名。
     */
    public static void unregisterClass(final String alias) {
        synchronized (ALIASES) {
            ALIASES.remove(alias);
        }
    }

    /**
     * 注销类（别名 + 类名）。
     */
    public static void unregisterClass(final Class<? extends ConfigurationSerializable> clazz) {
        if (clazz == null) {
            throw new IllegalArgumentException("Class cannot be null");
        }
        unregisterClass(getAlias(clazz));
        unregisterClass(clazz.getName());
    }

    /**
     * 别名 → 类；未注册时尝试按类名加载（见类注释的扩展说明）。
     */
    @SuppressWarnings("unchecked")
    public static Class<? extends ConfigurationSerializable> getClassByAlias(final String alias) {
        if (alias == null) {
            return null;
        }
        synchronized (ALIASES) {
            final Class<? extends ConfigurationSerializable> registered = ALIASES.get(alias);
            if (registered != null) {
                return registered;
            }
        }
        // 扩展：未注册时按 FQN 尝试加载（仅接受 ConfigurationSerializable）
        try {
            final Class<?> loaded = Class.forName(alias, false,
                    Thread.currentThread().getContextClassLoader());
            if (ConfigurationSerializable.class.isAssignableFrom(loaded)) {
                final Class<? extends ConfigurationSerializable> serializable =
                        (Class<? extends ConfigurationSerializable>) loaded;
                registerClass(serializable, alias);
                return serializable;
            }
        } catch (final ClassNotFoundException | LinkageError ignored) {
            // 不存在 → 返回 null，由调用方明确报错
        }
        return null;
    }

    /**
     * 类 → 别名：{@link DelegateDeserialization} 优先，其次 {@link SerializableAs}，否则类名。
     */
    public static String getAlias(final Class<? extends ConfigurationSerializable> clazz) {
        final DelegateDeserialization delegate =
                clazz.getAnnotation(DelegateDeserialization.class);
        if (delegate != null && clazz != delegate.value()) {
            return getAlias(delegate.value());
        }
        final SerializableAs alias = clazz.getAnnotation(SerializableAs.class);
        if (alias != null) {
            return alias.value();
        }
        return clazz.getName();
    }
}
