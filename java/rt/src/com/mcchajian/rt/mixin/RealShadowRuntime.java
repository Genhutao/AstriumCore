package com.mcchajian.rt.mixin;

import com.mcchajian.rt.NativeBridge;

import java.lang.reflect.Constructor;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * <b>真实 Java 值语义运行时</b>（strict 与 init-safe 两种模式都启用；不是 CompatStubs 的占位桩）。
 *
 * <p>配套 {@link RealShadowSemantics}：在影子类定义前把少量最高频、且语义可以如实实现的值类方法
 * 从 {@code ShadowDispatch.cannotDispatch} / 未实现 handler 改写为真实 Java 实现。这里只放运行期
 * 数据与纯函数，全部通过 JDK 反射 / 影子类注册表访问生成的影子类，不依赖生成器或 native 表。</p>
 *
 * <h2>真实实现范围（1.21.11 Fabric intermediary 命名）</h2>
 * <ul>
 *   <li><b>Identifier</b>（{@code net/minecraft/class_2960}）：字段即真实 namespace/path
 *       （复用生成的 {@code field_13353}/{@code field_13355} 与 getter/setter），
 *       {@code fromNamespaceAndPath/parse/tryParse/withDefaultNamespace/bySeparator/tryBySeparator/
 *       tryBuild/withPath/withPrefix/withSuffix/equals/hashCode/toString/compareTo/...} 按
 *       decompiled 1.21.11 语义实现；非法输入抛真正可 catch 的 {@code class_151}
 *       （IdentifierException，见 {@link RealShadowSemantics} 对 {@code class_151} 的 Throwable 化）。</li>
 *   <li><b>Component / MutableComponent</b>（{@code class_2561}/{@code class_5250}）：
 *       literal / translatable / translatable(args) / translatableWithFallback / empty /
 *       nullToEmpty / keybind 的值语义；{@code getString()/getString(int)/getSiblings()/
 *       append(Component|String)/withStyle(ChatFormatting|ChatFormatting[])/withColor/
 *       setStyle/withStyle(Style|UnaryOperator)/equals/hashCode/toString}。
 *       文本/翻译键/回退文本/参数/兄弟节点为真实值；<b>Style 只记录格式化 token（颜色/格式），
 *       不解析完整的 Style 图/UnaryOperator 链</b>（见审计文档限制）。</li>
 *   <li><b>Registry</b>（{@code class_2378}）：{@code register(Registry, Identifier|String|
 *       ResourceKey, value)} 真实写入内存注册表（重复 key 抛 IllegalStateException、value 为
 *       null 抛 NPE、返回 value）；查询 {@code getValue/get/getOptional/containsKey/getKey/
 *       getId/keySet/entrySet/stream/freeze/...} 对已注册条目返回真实值/键。</li>
 *   <li><b>ResourceKey</b>（{@code class_5321}）与 <b>Registries/BuiltInRegistries</b>
 *       （{@code class_7924}/{@code class_7923}）：字段访问按真实字段名惰性创建值
 *       （ResourceKey 的 registryName/identifier 存在真实字段里）；{@code Registry.register}
 *       接受 {@code Registries.X} 派生的 ResourceKey。</li>
 * </ul>
 *
 * <h2>边界（绝不冒充真实 MC）</h2>
 * <ul>
 *   <li>真实原版注册表内容（minecraft:stone 等）没有 bootstrap；只有模组通过
 *       {@code Registry.register} 写入的条目可见。</li>
 *   <li>{@code Holder}/{@code Holder.Reference}（{@code class_6880*}）不是接口且无法在无 C++
 *       分配的情况下构造，相关查询返回 null/empty 或明确失败（见审计文档清单）。</li>
 *   <li>Style 仅记录，不参与渲染；{@code getContents()/visit/toFlatList} 未实现。</li>
 *   <li>原版对象（Block/Item/BlockBehaviour.Properties/SoundEvent/...）没有真实构造；依赖它们的
 *       注册/初始化仍会失败，属于真实阻塞，不在值语义兜底范围。</li>
 * </ul>
 */
public final class RealShadowRuntime {

    private static final Map<String, Class<?>> CLASSES = new ConcurrentHashMap<String, Class<?>>();

    private RealShadowRuntime() {
    }

    /** ShadowClassLoader 在定义影子类后登记（只登记真实语义涉及的类，开销可忽略）。 */
    public static void registerClass(final String internalName, final Class<?> type) {
        if (internalName != null && type != null) {
            CLASSES.put(internalName, type);
            if (LEVEL_INTERNAL.equals(internalName)) {
                seedLevelDimensionKeys(type);
            }
        }
    }

    /** 第 103 轮：Level 维度常量键（OVERWORLD/NETHER/END）；在 class_1937 定义后播种。 */
    private static final String LEVEL_INTERNAL = "net/minecraft/class_1937";

    private static void seedLevelDimensionKeys(final Class<?> levelType) {
        try {
            setDimensionKeyField(levelType, "field_25179", "minecraft:overworld");
            setDimensionKeyField(levelType, "field_25180", "minecraft:the_nether");
            setDimensionKeyField(levelType, "field_25181", "minecraft:the_end");
        } catch (Throwable t) {
            // 真实失败会在后续 dispatch 明确暴露；不在此静默伪造其它值。
            System.out.println("[world] seedLevelDimensionKeys failed: " + t);
            t.printStackTrace(System.out);
        }
    }

    private static void setDimensionKeyField(final Class<?> levelType, final String fieldName,
                                             final String identifier) throws Exception {
        final java.lang.reflect.Field f = levelType.getField(fieldName);
        if (f.get(null) != null) {
            return;
        }
        f.set(null, dimensionKey(identifier));
    }

    private static Object dimensionKey(final String identifier) {
        final String id = identifier.startsWith("minecraft:") ? identifier
                : "minecraft:" + identifier;
        return newResourceKey(shadowClass("net/minecraft/class_5321"),
                "minecraft:dimension", id);
    }

    /** 单测/诊断：已登记的类内部名。 */
    public static Set<String> registeredClassNames() {
        return Collections.unmodifiableSet(new LinkedHashSet<String>(CLASSES.keySet()));
    }

    private static Class<?> shadowClass(final String internalName) {
        Class<?> type = CLASSES.get(internalName);
        if (type != null) {
            return type;
        }
        final String dotted = internalName.replace('/', '.');
        // 惰性加载：目标类可能还没被模组引用过（例如 factory 首次被调用时）。优先用同一棵影子树
        // 已登记类的 loader，避免多命名空间时串树；再退回 TCCL。
        for (Class<?> known : CLASSES.values()) {
            try {
                type = Class.forName(dotted, false, known.getClassLoader());
                if (type != null) {
                    CLASSES.putIfAbsent(internalName, type);
                    return type;
                }
            } catch (Throwable ignored) {
                // try next
            }
        }
        final ClassLoader tccl = Thread.currentThread().getContextClassLoader();
        if (tccl != null) {
            try {
                type = Class.forName(dotted, false, tccl);
                if (type != null) {
                    CLASSES.putIfAbsent(internalName, type);
                    return type;
                }
            } catch (Throwable ignored) {
                // fall through
            }
        }
        throw new IllegalStateException("real-shadow: shadow class " + internalName
                + " is not available (the real-semantics loader did not define/load it)");
    }

    // =====================================================================
    // 1. Identifier (class_2960) 纯函数 / 校验 / 异常
    // =====================================================================

    private static RuntimeException identifierException(final String message) {
        final Class<?> type = CLASSES.get("net/minecraft/class_151");
        if (type != null && Throwable.class.isAssignableFrom(type)) {
            try {
                final Constructor<?> ctor = type.getConstructor(String.class);
                final Object ex = ctor.newInstance(message);
                if (ex instanceof RuntimeException) {
                    return (RuntimeException) ex;
                }
                if (ex instanceof Throwable) {
                    return new RuntimeException(message, (Throwable) ex);
                }
            } catch (Throwable ignored) {
                // fall through to IllegalArgumentException
            }
        }
        return new IllegalArgumentException(message);
    }

    public static boolean isAllowedInIdentifier(final char c) {
        return c >= '0' && c <= '9'
                || c >= 'a' && c <= 'z'
                || c == '_' || c == ':' || c == '/' || c == '.' || c == '-';
    }

    public static boolean validPathChar(final char c) {
        return c == '_' || c == '-' || c >= 'a' && c <= 'z' || c >= '0' && c <= '9'
                || c == '/' || c == '.';
    }

    public static boolean validNamespaceChar(final char c) {
        return c == '_' || c == '-' || c >= 'a' && c <= 'z' || c >= '0' && c <= '9'
                || c == '.';
    }

    public static boolean isValidPath(final String path) {
        if (path == null) {
            return false;
        }
        for (int i = 0; i < path.length(); i++) {
            if (!validPathChar(path.charAt(i))) {
                return false;
            }
        }
        return true;
    }

    public static boolean isValidNamespace(final String namespace) {
        if (namespace == null) {
            return false;
        }
        for (int i = 0; i < namespace.length(); i++) {
            if (!validNamespaceChar(namespace.charAt(i))) {
                return false;
            }
        }
        return true;
    }

    public static String assertValidNamespace(final String namespace, final String path) {
        if (!isValidNamespace(namespace)) {
            throw identifierException("Non [a-z0-9_.-] character in namespace of location: "
                    + namespace + ":" + path);
        }
        return namespace;
    }

    public static String assertValidPath(final String namespace, final String path) {
        if (!isValidPath(path)) {
            throw identifierException("Non [a-z0-9/._-] character in path of location: "
                    + namespace + ":" + path);
        }
        return path;
    }

    /** 真实 Identifier 构造器还检查 namespace:path 长度（<=32767 字符）。 */
    public static void checkIdentifierLength(final String namespace, final String path) {
        final String full = namespace + ":" + path;
        if (full.length() > 32767) {
            throw identifierException("Resource location too long: " + full);
        }
    }

    /** {@code withDefaultNamespace(path)}：namespace 固定为 minecraft，按真实逻辑校验 path。 */
    public static String defaultPath(final String path) {
        return assertValidPath("minecraft", path);
    }

    /** 从 {@code location} 按分隔符拆出 [namespace, path]（严格，非法抛异常）。 */
    public static String[] splitLocation(final String location, final char separator) {
        final int index = location.indexOf(separator);
        if (index >= 0) {
            final String path = location.substring(index + 1);
            if (index != 0) {
                final String namespace = location.substring(0, index);
                checkIdentifierLength(namespace, path);
                return new String[] { assertValidNamespace(namespace, path),
                        assertValidPath(namespace, path) };
            }
            return new String[] { "minecraft", assertValidPath("minecraft", path) };
        }
        return new String[] { "minecraft", assertValidPath("minecraft", location) };
    }

    /** 从 {@code location} 按分隔符拆出 [namespace, path]（非法返回 null = try* 语义）。 */
    public static String[] splitLocationTry(final String location, final char separator) {
        final int index = location.indexOf(separator);
        if (index >= 0) {
            final String path = location.substring(index + 1);
            if (!isValidPath(path)) {
                return null;
            }
            if (index != 0) {
                final String namespace = location.substring(0, index);
                if (!isValidNamespace(namespace) || (namespace + ":" + path).length() > 32767) {
                    return null;
                }
                return new String[] { namespace, path };
            }
            return new String[] { "minecraft", path };
        }
        if (!isValidPath(location)) {
            return null;
        }
        return new String[] { "minecraft", location };
    }

    /** {@code tryBuild(namespace, path)}：合法返回 [namespace, path]，否则 null。 */
    public static String[] tryBuildPair(final String namespace, final String path) {
        if (!isValidNamespace(namespace) || !isValidPath(path)) {
            return null;
        }
        if ((namespace + ":" + path).length() > 32767) {
            return null;
        }
        return new String[] { namespace, path };
    }

    public static int identifierHash(final String namespace, final String path) {
        return 31 * namespace.hashCode() + path.hashCode();
    }

    public static boolean identifierTextEquals(final String ns1, final String path1,
                                               final String ns2, final String path2) {
        return ns1.equals(ns2) && path1.equals(path2);
    }

    public static int identifierCompare(final String ns1, final String path1,
                                        final String ns2, final String path2) {
        final int byPath = path1.compareTo(path2);
        return byPath != 0 ? byPath : ns1.compareTo(ns2);
    }

    public static String debugFileName(final String namespace, final String path) {
        return (namespace + ":" + path).replace('/', '_').replace(':', '_');
    }

    public static String languageKey(final String namespace, final String path) {
        return namespace + "." + path;
    }

    public static String shortLanguageKey(final String namespace, final String path) {
        return "minecraft".equals(namespace) ? path : namespace + "." + path;
    }

    public static String shortString(final String namespace, final String path) {
        return "minecraft".equals(namespace) ? path : namespace + ":" + path;
    }

    public static String languageKey(final String type, final String namespace, final String path) {
        return type + "." + namespace + "." + path;
    }

    public static String languageKey(final String type, final String key,
                                     final String namespace, final String path) {
        return type + "." + namespace + "." + path + "." + key;
    }

    // ---- 通过反射读取/创建 Identifier（用于注册表返回 key、getKey 等） ----

    private static String[] identifierParts(final Object identifier) {
        if (identifier == null) {
            return null;
        }
        final Class<?> type = identifier.getClass();
        try {
            final Method ns = type.getMethod("method_12836");
            final Method path = type.getMethod("method_12832");
            return new String[] { (String) ns.invoke(identifier), (String) path.invoke(identifier) };
        } catch (NoSuchMethodException e) {
            try {
                final Method ns = type.getMethod("getNamespace");
                final Method path = type.getMethod("getPath");
                return new String[] { (String) ns.invoke(identifier),
                        (String) path.invoke(identifier) };
            } catch (ReflectiveOperationException e2) {
                throw new IllegalStateException("real-shadow: cannot read Identifier fields: "
                        + e2, e2);
            }
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("real-shadow: cannot read Identifier fields: " + e, e);
        }
    }

    static String identifierText(final Object identifier) {
        final String[] parts = identifierParts(identifier);
        return parts == null ? null : parts[0] + ":" + parts[1];
    }

    static Object newIdentifier(final String namespace, final String path) {
        try {
            final Class<?> type = shadowClass("net/minecraft/class_2960");
            final Object id = type.getDeclaredConstructor().newInstance();
            type.getMethod("setField_13353", String.class).invoke(id, namespace);
            type.getMethod("setField_13355", String.class).invoke(id, path);
            return id;
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("real-shadow: cannot create Identifier("
                    + namespace + ":" + path + "): " + e, e);
        }
    }

    // =====================================================================
    // 2. Component / MutableComponent (class_2561 / class_5250)
    // =====================================================================

    private static final Map<Object, CompData> COMPONENTS =
            Collections.synchronizedMap(new java.util.IdentityHashMap<Object, CompData>());

    private static final class CompData {
        String kind; // literal | translatable | empty | keybind | opaque
        String text; // literal text / translation key / keybind name
        String fallback;
        Object[] args = new Object[0];
        final List<Object> siblings = new ArrayList<Object>();
        final List<String> formats = new ArrayList<String>();
        Integer color;
        Object style;
    }

    private static CompData data(final Object component) {
        CompData d = COMPONENTS.get(component);
        if (d == null) {
            d = new CompData();
            d.kind = "opaque";
            COMPONENTS.put(component, d);
        }
        return d;
    }

    private static Object newMutableComponent() {
        try {
            final Class<?> type = shadowClass("net/minecraft/class_5250");
            return type.getDeclaredConstructor().newInstance();
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("real-shadow: cannot create MutableComponent: " + e, e);
        }
    }

    public static void registerLiteral(final Object component, final String text) {
        Objects.requireNonNull(component, "component");
        Objects.requireNonNull(text, "text");
        final CompData d = data(component);
        d.kind = "literal";
        d.text = text;
    }

    public static void registerEmpty(final Object component) {
        Objects.requireNonNull(component, "component");
        final CompData d = data(component);
        d.kind = "empty";
        d.text = "";
    }

    public static void registerKeybind(final Object component, final String name) {
        Objects.requireNonNull(component, "component");
        Objects.requireNonNull(name, "name");
        final CompData d = data(component);
        d.kind = "keybind";
        d.text = name;
    }

    public static void registerTranslatable(final Object component, final String key) {
        registerTranslatable(component, key, null, null);
    }

    public static void registerTranslatable(final Object component, final String key,
                                            final Object[] args) {
        registerTranslatable(component, key, null, args);
    }

    public static void registerTranslatable(final Object component, final String key,
                                            final String fallback) {
        registerTranslatable(component, key, fallback, null);
    }

    public static void registerTranslatable(final Object component, final String key,
                                            final String fallback, final Object[] args) {
        Objects.requireNonNull(component, "component");
        Objects.requireNonNull(key, "key");
        final CompData d = data(component);
        d.kind = "translatable";
        d.text = key;
        d.fallback = fallback;
        d.args = args == null ? new Object[0] : args;
    }

    /**
     * 值语义文本：literal → 文本；translatable → fallback（若给出）否则翻译键；empty → ""；
     * keybind → 键名；opaque（非本运行时创建）→ null。
     */
    public static String componentString(final Object component) {
        if (component == null) {
            return null;
        }
        final CompData d = COMPONENTS.get(component);
        if (d == null) {
            return null;
        }
        final StringBuilder sb = new StringBuilder();
        appendString(component, d, sb);
        return sb.toString();
    }

    private static void appendString(final Object component, final CompData d,
                                     final StringBuilder sb) {
        switch (d.kind) {
            case "literal":
            case "keybind":
                sb.append(d.text);
                break;
            case "empty":
                break;
            case "translatable":
                sb.append(d.fallback != null ? d.fallback : d.text);
                break;
            default:
                // opaque: nothing known
                break;
        }
        for (Object sibling : d.siblings) {
            final CompData s = COMPONENTS.get(sibling);
            if (s != null) {
                appendString(sibling, s, sb);
            }
        }
    }

    public static String componentString(final Object component, final int maxLength) {
        final String full = componentString(component);
        if (full == null) {
            return null;
        }
        return full.length() <= maxLength ? full : full.substring(0, Math.max(0, maxLength));
    }

    public static String componentTryCollapse(final Object component) {
        final CompData d = COMPONENTS.get(component);
        if (d == null || !"literal".equals(d.kind) || !d.siblings.isEmpty()
                || !d.formats.isEmpty() || d.color != null || d.style != null) {
            return null;
        }
        return d.text;
    }

    public static Object componentSiblings(final Object component) {
        final CompData d = COMPONENTS.get(component);
        return d == null ? new ArrayList<Object>() : d.siblings;
    }

    public static Object componentAppend(final Object self, final Object sibling) {
        Objects.requireNonNull(self, "self");
        data(self).siblings.add(sibling);
        return self;
    }

    public static Object componentAppendString(final Object self, final String text) {
        Objects.requireNonNull(self, "self");
        Objects.requireNonNull(text, "text");
        if (text.isEmpty()) {
            return self;
        }
        final Object literal = newMutableComponent();
        registerLiteral(literal, text);
        data(self).siblings.add(literal);
        return self;
    }

    public static Object componentWithFormat(final Object self, final Object format) {
        Objects.requireNonNull(self, "self");
        if (format != null) {
            final CompData d = data(self);
            final String token = String.valueOf(format);
            if (!d.formats.contains(token)) {
                d.formats.add(token);
            }
        }
        return self;
    }

    public static Object componentWithFormats(final Object self, final Object[] formats) {
        Objects.requireNonNull(self, "self");
        if (formats != null) {
            for (Object f : formats) {
                componentWithFormat(self, f);
            }
        }
        return self;
    }

    public static Object componentWithColor(final Object self, final int rgb) {
        Objects.requireNonNull(self, "self");
        data(self).color = Integer.valueOf(rgb);
        return self;
    }

    public static Object componentSetStyle(final Object self, final Object style) {
        Objects.requireNonNull(self, "self");
        data(self).style = style;
        return self;
    }

    public static Object componentGetStyle(final Object self) {
        final CompData d = COMPONENTS.get(self);
        return d == null ? null : d.style;
    }

    public static Object componentWithStyleOperator(final Object self,
                                                    final java.util.function.UnaryOperator<?> operator) {
        Objects.requireNonNull(self, "self");
        // 真实语义：setStyle(operator.apply(getStyle()))。这里的 Style 对象没有真实值实现，
        // 若调用 operator 会传出 null 并在模组 lambda 内 NPE；因此记录“未应用的样式算子”，
        // 文本/兄弟节点保持真实，样式不参与渲染（见审计文档限制）。
        final CompData d = data(self);
        d.formats.add("operator:" + String.valueOf(operator));
        return self;
    }

    public static boolean componentEquals(final Object self, final Object other) {
        if (self == other) {
            return true;
        }
        if (other == null) {
            return false;
        }
        final CompData a = COMPONENTS.get(self);
        final CompData b = COMPONENTS.get(other);
        if (a == null || b == null) {
            return false;
        }
        if (!Objects.equals(a.kind, b.kind) || !Objects.equals(a.text, b.text)
                || !Objects.equals(a.fallback, b.fallback)
                || !Objects.equals(a.color, b.color)) {
            return false;
        }
        if (!Objects.equals(a.style, b.style) || !a.formats.equals(b.formats)) {
            return false;
        }
        if (!java.util.Arrays.deepEquals(a.args, b.args)) {
            return false;
        }
        if (a.siblings.size() != b.siblings.size()) {
            return false;
        }
        for (int i = 0; i < a.siblings.size(); i++) {
            if (!componentEquals(a.siblings.get(i), b.siblings.get(i))) {
                return false;
            }
        }
        return true;
    }

    public static int componentHash(final Object self) {
        final CompData d = COMPONENTS.get(self);
        if (d == null) {
            return System.identityHashCode(self);
        }
        int h = 1;
        h = 31 * h + Objects.hashCode(d.kind);
        h = 31 * h + Objects.hashCode(d.text);
        h = 31 * h + Objects.hashCode(d.fallback);
        h = 31 * h + Objects.hashCode(d.color);
        h = 31 * h + d.formats.hashCode();
        h = 31 * h + d.siblings.size();
        return h;
    }

    public static String componentToString(final Object self) {
        final CompData d = COMPONENTS.get(self);
        if (d == null) {
            return "Component[opaque@" + Integer.toHexString(System.identityHashCode(self)) + "]";
        }
        final StringBuilder sb = new StringBuilder();
        sb.append("Component[").append(d.kind);
        if (d.text != null) {
            sb.append("='").append(d.text).append('\'');
        }
        if (d.fallback != null) {
            sb.append(", fallback='").append(d.fallback).append('\'');
        }
        if (d.args.length > 0) {
            sb.append(", args=").append(d.args.length);
        }
        if (!d.siblings.isEmpty()) {
            sb.append(", siblings=").append(d.siblings.size());
        }
        if (d.color != null) {
            sb.append(", color=").append(Integer.toHexString(d.color.intValue()));
        }
        if (!d.formats.isEmpty()) {
            sb.append(", formats=").append(d.formats);
        }
        sb.append(']');
        return sb.toString();
    }

    // =====================================================================
    // 3. ResourceKey (class_5321) / Registries (class_7924) / BuiltInRegistries (class_7923)
    // =====================================================================

    /** class_7924 (Registries) 字段 -> 注册表路径（minecraft:<path>）。数据源：1.21.11 decompiled Registries。 */
    private static final Map<String, String> REGISTRIES_FIELDS = parseMap(
            "field_41196=int_provider_type,field_41197=item,field_41198=loot_condition_type," +
            "field_41199=loot_function_type,field_41200=loot_nbt_provider_type," +
            "field_41201=loot_number_provider_type,field_41202=loot_pool_entry_type," +
            "field_41203=loot_score_provider_type,field_41205=worldgen/material_rule," +
            "field_41206=memory_module_type,field_41207=menu,field_41208=mob_effect," +
            "field_41209=painting_variant,field_41210=particle_type," +
            "field_41211=worldgen/placement_modifier_type,field_41212=point_of_interest_type," +
            "field_41213=position_source_type,field_41214=pos_rule_test,field_41215=potion," +
            "field_41216=recipe_serializer,field_41217=recipe_type,field_41218=worldgen/root_placer_type," +
            "field_41219=rule_test,field_41221=sensor_type,field_41222=activity,field_41223=dimension," +
            "field_41224=dimension,field_41225=sound_event,field_41226=stat_type," +
            "field_41227=worldgen/structure_piece,field_41228=worldgen/structure_placement," +
            "field_41229=worldgen/structure_pool_element,field_41230=worldgen/structure_processor," +
            "field_41231=worldgen/structure_type,field_41232=worldgen/tree_decorator_type," +
            "field_41233=worldgen/trunk_placer_type,field_41234=villager_profession," +
            "field_41235=villager_type,field_41236=worldgen/biome,field_41237=chat_type," +
            "field_41238=worldgen/configured_carver,field_41239=worldgen/configured_feature," +
            "field_41240=worldgen/density_function,field_41241=dimension_type," +
            "field_41242=worldgen/flat_level_generator_preset,field_41243=worldgen/noise_settings," +
            "field_41244=worldgen/noise,field_41245=worldgen/placed_feature,field_41246=worldgen/structure," +
            "field_41247=worldgen/processor_list,field_41248=worldgen/structure_set," +
            "field_41249=worldgen/template_pool,field_41250=worldgen/world_preset,field_41251=attribute," +
            "field_41252=banner_pattern,field_41253=worldgen/biome_source,field_41254=block," +
            "field_41255=block_entity_type,field_41256=block_predicate_type," +
            "field_41257=worldgen/block_state_provider_type,field_41258=worldgen/carver," +
            "field_41259=cat_variant,field_41260=worldgen/chunk_generator,field_41261=chunk_status," +
            "field_41262=command_argument_type,field_41263=custom_stat," +
            "field_41264=worldgen/density_function_type,field_41265=enchantment,field_41266=entity_type," +
            "field_41267=worldgen/feature,field_41268=worldgen/feature_size_type," +
            "field_41269=float_provider_type,field_41270=fluid,field_41271=worldgen/foliage_placer_type," +
            "field_41272=frog_variant,field_41273=game_event,field_41274=height_provider_type," +
            "field_41275=instrument,field_42082=trim_pattern,field_42083=trim_material," +
            "field_42534=damage_type,field_42941=decorated_pot_pattern," +
            "field_43382=rule_block_entity_modifier,field_44688=creative_mode_tab,field_46592=block_type," +
            "field_46913=worldgen/pool_alias_binding,field_47498=trigger_type,field_47556=number_format_type," +
            "field_49659=data_component_type,field_49772=wolf_variant,field_49913=entity_sub_predicate_type," +
            "field_50079=loot_table,field_50080=item_modifier,field_50081=predicate," +
            "field_50082=map_decoration_type,field_51838=enchantment_effect_component_type," +
            "field_51839=enchantment_provider,field_51843=enchantment_provider_type,field_52176=jukebox_song," +
            "field_52177=advancement,field_52178=recipe,field_53968=consume_effect_type," +
            "field_54032=trial_spawner,field_54875=recipe_display,field_54876=slot_display," +
            "field_54928=recipe_book_category,field_55882=ticket_type,field_55883=pig_variant," +
            "field_56157=test_function,field_56159=test_instance_type,field_56160=test_environment," +
            "field_56161=test_instance,field_56405=spawn_condition_type," +
            "field_56406=data_component_predicate_type,field_56510=cow_variant,field_56596=chicken_variant," +
            "field_57110=wolf_sound_variant,field_60816=input_control_type,field_60818=dialog," +
            "field_60819=dialog_body_type,field_60820=dialog_type,field_61039=dialog_action_type," +
            "field_62492=incoming_rpc_methods,field_62493=outgoing_rpc_methods," +
            "field_62997=debug_subscription,field_63645=permission_type,field_63646=permission_check_type," +
            "field_63927=environment_attribute,field_63928=attribute_type,field_64252=slot_source_type," +
            "field_64253=game_rule,field_64475=zombie_nautilus_variant,field_64476=timeline");

    /** class_7923 (BuiltInRegistries) 字段 -> 注册表路径（minecraft:<path>）。 */
    private static final Map<String, String> BUILTIN_FIELDS = parseMap(
            "field_41128=point_of_interest_type,field_41129=memory_module_type,field_41130=sensor_type," +
            "field_41132=activity,field_41133=loot_pool_entry_type,field_41134=loot_function_type," +
            "field_41135=loot_condition_type,field_41136=loot_number_provider_type," +
            "field_41137=loot_nbt_provider_type,field_41138=loot_score_provider_type," +
            "field_41139=float_provider_type,field_41140=int_provider_type,field_41141=height_provider_type," +
            "field_41142=block_predicate_type,field_41143=worldgen/carver,field_41144=worldgen/feature," +
            "field_41145=worldgen/structure_placement,field_41146=worldgen/structure_piece," +
            "field_41147=worldgen/structure_type,field_41148=worldgen/placement_modifier_type," +
            "field_41149=worldgen/block_state_provider_type,field_41150=worldgen/foliage_placer_type," +
            "field_41151=worldgen/trunk_placer_type,field_41152=worldgen/root_placer_type," +
            "field_41153=worldgen/tree_decorator_type,field_41155=worldgen/feature_size_type," +
            "field_41156=worldgen/biome_source,field_41157=worldgen/chunk_generator," +
            "field_41159=worldgen/material_rule,field_41160=worldgen/density_function_type," +
            "field_41161=worldgen/structure_processor,field_41162=worldgen/structure_pool_element," +
            "field_41171=game_event,field_41172=sound_event,field_41173=fluid,field_41174=mob_effect," +
            "field_41175=block,field_41177=entity_type,field_41178=item,field_41179=potion," +
            "field_41180=particle_type,field_41181=block_entity_type,field_41183=custom_stat," +
            "field_41184=chunk_status,field_41185=rule_test,field_41186=pos_rule_test,field_41187=menu," +
            "field_41188=recipe_type,field_41189=recipe_serializer,field_41190=attribute," +
            "field_41191=position_source_type,field_41192=command_argument_type,field_41193=stat_type," +
            "field_41194=villager_type,field_41195=villager_profession,field_42940=decorated_pot_pattern," +
            "field_43381=rule_block_entity_modifier,field_44687=creative_mode_tab,field_46591=block_type," +
            "field_46912=worldgen/pool_alias_binding,field_47496=trigger_type,field_47555=number_format_type," +
            "field_49658=data_component_type,field_49911=entity_sub_predicate_type," +
            "field_50078=map_decoration_type,field_51832=enchantment_effect_component_type," +
            "field_51837=enchantment_provider_type,field_53967=consume_effect_type,field_54873=slot_display," +
            "field_54874=recipe_display,field_54927=recipe_book_category,field_55881=ticket_type," +
            "field_56155=test_instance_type,field_56156=test_function,field_56403=spawn_condition_type," +
            "field_56404=data_component_predicate_type,field_60812=dialog_type," +
            "field_60814=input_control_type,field_60815=dialog_body_type,field_61038=dialog_action_type," +
            "field_62490=incoming_rpc_methods,field_62491=outgoing_rpc_methods," +
            "field_62996=debug_subscription,field_63643=permission_type,field_63644=permission_check_type," +
            "field_63925=environment_attribute,field_63926=attribute_type,field_64250=slot_source_type," +
            "field_64251=game_rule");

    /** path (e.g. "block", "mob_effect") -> BuiltInRegistries field name (for root registry lookups). */
    private static final Map<String, String> BUILTIN_PATH_TO_FIELD = invertMap(BUILTIN_FIELDS);

    private static Map<String, String> invertMap(final Map<String, String> in) {
        final Map<String, String> out = new LinkedHashMap<String, String>();
        for (Map.Entry<String, String> e : in.entrySet()) {
            if (e.getValue() != null && !e.getValue().isEmpty()) {
                out.putIfAbsent(e.getValue(), e.getKey());
            }
        }
        return out;
    }

    private static Map<String, String> parseMap(final String data) {
        final Map<String, String> map = new LinkedHashMap<String, String>();
        for (String entry : data.split(",")) {
            final int eq = entry.indexOf('=');
            if (eq > 0) {
                map.put(entry.substring(0, eq), entry.substring(eq + 1));
            }
        }
        return map;
    }

    private static final Map<Class<?>, Map<String, Object>> BUILTIN_PROXIES =
            new ConcurrentHashMap<Class<?>, Map<String, Object>>();
    private static final Map<String, Object> REGISTRY_KEYS = new ConcurrentHashMap<String, Object>();

    private static final class RegistryData {
        final String registryId;
        boolean rootRegistry;
        String defaultId;
        final LinkedHashMap<String, Object> byId = new LinkedHashMap<String, Object>();
        final Map<Object, String> ids = new java.util.IdentityHashMap<>();
        final LinkedHashMap<String, Integer> numeric = new LinkedHashMap<>();
        final ArrayList<String> byNumber = new ArrayList<>();
        final Map<String, Object> holders = new java.util.HashMap<>();
        final Map<String, Object> registrationInfo = new java.util.HashMap<>();
        final Map<Object, Object> registrationTags = new java.util.HashMap<>();
        RegistryEventBridge.Events events; // shared by the writable and public root handles

        synchronized RegistryEventBridge.Events events(Object registry) {
            if (events == null) {
                // MappedRegistry can be subclassed by a mod: follow its defining parent.
                ClassLoader owner = registry.getClass().getClassLoader();
                while (owner != null && !(owner instanceof ShadowClassLoader)) owner = owner.getParent();
                if (!(owner instanceof ShadowClassLoader loader) || loader.registryHooks() == null
                        || !loader.registryHooks().listenable.isInstance(registry)) {
                    throw new IllegalArgumentException("Unsupported registry: " + registryId);
                }
                events = loader.registryHooks().new Events();
            }
            return events;
        }

        Object reference(final String id) {
            final Object value = byId.get(id);
            return value == null ? null : holders.computeIfAbsent(id, k -> newHolderReference(resourceKeyFor(this, k), value));
        }

        String idAt(final int n) {
            return n < 0 || n >= byNumber.size() ? null : byNumber.get(n);
        }

        RegistryData(final String registryId) {
            this.registryId = registryId;
        }

        synchronized int idOf(final String id) {
            Integer n = numeric.get(id);
            if (n == null) {
                n = Integer.valueOf(numeric.size());
                numeric.put(id, n);
                byNumber.add(id);
            }
            return n.intValue();
        }
    }

    private static final Map<Object, RegistryData> REGISTRY_DATA =
            Collections.synchronizedMap(new java.util.IdentityHashMap<Object, RegistryData>());

    /** Fabric's writable root accessor and the public root must see the same registrations. */
    static void bindWritableRoot(final Object writable) {
        try {
            final Class<?> iface = Class.forName("net.minecraft.class_2378", false,
                    writable.getClass().getClassLoader());
            final Object root = builtinRegistry(iface, "field_41167");
            REGISTRY_DATA.put(writable, REGISTRY_DATA.get(root));
        } catch (ClassNotFoundException missing) {
            throw new IllegalStateException("WritableRegistry without Registry", missing);
        }
    }

    /** Use the actual MappedRegistry.key, including the namespace; never infer it from the class name. */
    private static RegistryData mappedData(final Object registry) {
        try {
            final Object key = registry.getClass().getField("field_41126").get(registry);
            if (key != null) return new RegistryData(registryIdText(key));
        } catch (NoSuchFieldException otherRegistry) {
            // Other third-party implementations have no MappedRegistry key field.
        } catch (IllegalAccessException inaccessible) {
            throw new IllegalStateException("Cannot read MappedRegistry.key", inaccessible);
        }
        return new RegistryData("unmanaged:" + Integer.toHexString(System.identityHashCode(registry)));
    }

    /** 类初始化顺序：REGISTRY_DATA 必须在首次使用前存在。 */
    private static RegistryData dataOf(final Object registry) {
        RegistryData data = REGISTRY_DATA.get(registry);
        if (data == null && registry != null) {
            data = UNMANAGED_REGISTRY_DATA.get(registry);
            if (data == null) {
                data = mappedData(registry);
                final RegistryData prev = UNMANAGED_REGISTRY_DATA.putIfAbsent(registry, data);
                if (prev != null) {
                    data = prev;
                }
            }
        }
        return data;
    }

    private static final Map<Object, RegistryData> UNMANAGED_REGISTRY_DATA =
            java.util.Collections.synchronizedMap(new java.util.WeakHashMap<Object, RegistryData>());

    /**
     * BuiltInRegistries 字段 getter 的真实实现：返回该字段对应的注册表句柄（惰性创建、稳定同一对象）。
     * 该句柄是一个实现 {@code iface} 的 JDK Proxy，读写内存注册表数据。
     */
    public static Object builtinRegistry(final Class<?> iface, final String field) {
        Map<String, Object> map = BUILTIN_PROXIES.get(iface);
        if (map == null) {
            map = new ConcurrentHashMap<String, Object>();
            final Map<String, Object> prev = BUILTIN_PROXIES.putIfAbsent(iface, map);
            if (prev != null) {
                map = prev;
            }
        }
        Object proxy = map.get(field);
        if (proxy != null) {
            return proxy;
        }
        // GameEvent owns both the values and their static references. Defining the
        // value class can therefore bootstrap this registry on the reentrant path.
        final boolean event = "field_41171".equals(field);
        if (event && iface.getClassLoader() instanceof ShadowClassLoader loader) {
            try {
                loader.loadClass("net.minecraft.class_5712");
            } catch (ClassNotFoundException error) {
                throw new IllegalStateException("Missing GameEvent", error);
            }
            proxy = map.get(field);
            if (proxy != null) return proxy;
        }
        final boolean root = "field_41167".equals(field);
        final String path = root ? "root" : BUILTIN_FIELDS.get(field);
        final String registryId = root ? "minecraft:root"
                : "minecraft:" + (path == null ? field : path);
        final RegistryData data = new RegistryData(registryId);
        data.rootRegistry = root;
        // Finish vanilla IDs before publishing the proxy. Reading the registry first must
        // work just as reading an Attributes/SoundEvents field first does. No mod counters.
        if (iface.getClassLoader() instanceof ShadowClassLoader loader
                && (event || field.equals("field_41172") || field.equals("field_41190")
                    || field.equals("field_41173") || field.equals("field_49658"))) {
            loader.seedVanillaRegistry(field, (name, value) -> {
                String id = "minecraft:" + name;
                if (data.byId.putIfAbsent(id, value) != null || data.ids.put(value, id) != null) {
                    throw new IllegalStateException("Duplicate vanilla " + registryId + " / " + id);
                }
                data.idOf(id);
            });
        }
        if (event && data.byId.containsKey("minecraft:step")) data.defaultId = "minecraft:step";
        if (field.equals("field_41173") && data.byId.containsKey("minecraft:empty")) data.defaultId = "minecraft:empty";
        final RegistryEventBridge hooks = iface.getClassLoader() instanceof ShadowClassLoader loader
                ? loader.registryHooks() : null;
        final Class<?>[] interfaces = hooks == null ? new Class<?>[]{iface} : new Class<?>[]{iface, hooks.listenable};
        proxy = Proxy.newProxyInstance(iface.getClassLoader(), interfaces, new RegistryHandler(data));
        REGISTRY_DATA.put(proxy, data);
        final Object prev = map.putIfAbsent(field, proxy);
        if (prev != null) {
            REGISTRY_DATA.remove(proxy);
            return prev;
        }
        return proxy;
    }

    /**
     * Registries（class_7924）字段 getter 的真实实现：惰性创建该注册表名的 ResourceKey
     * （registryName = minecraft:root，identifier = minecraft:&lt;path&gt;），稳定同一对象。
     */
    public static Object registriesKey(final Class<?> keyClass, final String field) {
        final String cacheKey = keyClass.getName() + "#" + field;
        Object key = REGISTRY_KEYS.get(cacheKey);
        if (key != null) {
            return key;
        }
        final String path = REGISTRIES_FIELDS.get(field);
        if (path == null) {
            throw new IllegalStateException("real-shadow: unknown Registries field " + field);
        }
        key = newResourceKey(keyClass, "minecraft:root", "minecraft:" + path);
        final Object prev = REGISTRY_KEYS.putIfAbsent(cacheKey, key);
        return prev != null ? prev : key;
    }

    // Vanilla interns (registry, location) with weak values: e.g. the sculk frequency
    // map uses reference identity. Keep the table local to the defining shadow tree.
    private static final ClassValue<java.util.concurrent.ConcurrentMap<String, Object>> KEY_INTERN =
            new ClassValue<>() {
                @Override protected java.util.concurrent.ConcurrentMap<String, Object> computeValue(Class<?> type) {
                    return new com.google.common.collect.MapMaker().weakValues().makeMap();
                }
            };

    static Object newResourceKey(final Class<?> keyClass, final String registryNameText,
                                 final String identifierText) {
        final var table = KEY_INTERN.get(keyClass);
        final String identity = registryNameText + '\0' + identifierText;
        final Object existing = table.get(identity);
        if (existing != null) return existing;
        try {
            final String[] reg = splitLocation(registryNameText, ':');
            final String[] id = splitLocation(identifierText, ':');
            final Class<?> type = shadowClass("net/minecraft/class_2960");
            final Object key = keyClass.getConstructor(type, type)
                    .newInstance(newIdentifier(reg[0], reg[1]), newIdentifier(id[0], id[1]));
            final Object raced = table.putIfAbsent(identity, key);
            return raced == null ? key : raced;
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("real-shadow: cannot create ResourceKey("
                    + registryNameText + " / " + identifierText + "): " + e, e);
        }
    }

    /**
     * 直接读 ResourceKey 的两个真实字段（避免调用可能被改写/走 dispatch 的 method_29177）。
     * 返回 [registryName 文本, identifier 文本]。
     */
    private static String[] resourceKeyParts(final Object key) {
        if (key == null) {
            return null;
        }
        final Class<?> type = key.getClass();
        try {
            Object registryName;
            Object identifier;
            try {
                registryName = type.getMethod("getField_25137").invoke(key);
                identifier = type.getMethod("getField_25138").invoke(key);
            } catch (NoSuchMethodException e) {
                registryName = type.getMethod("registry").invoke(key);
                identifier = type.getMethod("identifier").invoke(key);
            }
            final String[] reg = identifierParts(registryName);
            final String[] id = identifierParts(identifier);
            if (reg == null || id == null) {
                return null;
            }
            return new String[] { reg[0] + ":" + reg[1], id[0] + ":" + id[1] };
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("real-shadow: cannot read ResourceKey: " + e, e);
        }
    }

    private static String keyIdentifierText(final Object key) {
        final String[] parts = resourceKeyParts(key);
        return parts == null ? null : parts[1];
    }

    /** 任何注册表键参数（Identifier / ResourceKey / String）→ 规范 {@code ns:path} 文本。 */
    static String registryIdText(final Object key) {
        if (key == null) {
            throw new NullPointerException("real-shadow registry: key is null");
        }
        if (key instanceof String) {
            final String[] parts = splitLocation((String) key, ':');
            return parts[0] + ":" + parts[1];
        }
        final String name = key.getClass().getName();
        if (name.endsWith("class_5321") || name.endsWith("ResourceKey")) {
            return keyIdentifierText(key);
        }
        if (name.endsWith("class_2960") || name.endsWith(".Identifier")) {
            return identifierText(key);
        }
        // 未知类型：尝试 ResourceKey 形状，再尝试 Identifier 形状
        try {
            key.getClass().getMethod("method_29177");
            return keyIdentifierText(key);
        } catch (NoSuchMethodException ignored) {
            // fall through
        }
        return identifierText(key);
    }

    /** {@code Registry.register(Registry, String, value)}：按真实语义把 name 解析成 Identifier 键。 */
    public static Object registryRegister(final Object registry, final String name,
                                          final Object value) {
        return registryRegister(registry, (Object) name, value);
    }

    /**
     * {@code Registry.register(Registry, Identifier|String|ResourceKey, value)} 的真实实现：
     * 写入该注册表句柄的内存数据并返回 value。
     */
    public static Object registryRegister(final Object registry, final Object key,
                                          final Object value) {
        return registerEntry(registry, key, value, null, false);
    }

    public static Object registryAddEvent(Object registry) {
        return dataOf(registry).events(registry).add;
    }

    public static Object registryRemapEvent(Object registry) {
        return dataOf(registry).events(registry).remap;
    }

    // All overloads commit in one place. Publish after the value, reverse mapping, numeric id,
    // holder and registration info are visible. No user callback runs under the registry lock.
    private static Object registerEntry(Object registry, Object key, Object value, Object info, boolean holder) {
        if (registry == null) {
            throw new NullPointerException("real-shadow registry: registry argument is null "
                    + "(BuiltInRegistries field was not initialized or is not a managed registry)");
        }
        final RegistryData data = dataOf(registry);
        if (data == null) {
            throw new UnsupportedOperationException("real-shadow: Registry.register on an "
                    + "unmanaged registry " + registry.getClass().getName()
                    + " is not implemented (only BuiltInRegistries.* handles are managed)");
        }
        final String id = registryIdText(key);
        if (value == null) {
            throw new NullPointerException("real-shadow registry: value is null for " + id
                    + " in " + data.registryId);
        }
        final int rawId;
        final Object result;
        final RegistryEventBridge.Events events;
        synchronized (data) {
            if (data.byId.containsKey(id) || (data.rootRegistry && builtinFieldFor(id) != null)) {
                throw new IllegalStateException("Adding duplicate key '" + id + "' for registry "
                        + data.registryId);
            }
            if (data.ids.containsKey(value)) {
                throw new IllegalStateException("Adding duplicate value '" + id + "' for registry "
                        + data.registryId + " (already registered as " + data.ids.get(value) + ")");
            }
            final Object forward = data.holders.get(id);
            if (forward != null) {
                writePlainField(forward, "field_36453", value);
                writeSlot(forward, "setField_36453", "field_36453", Object.class, value);
                HOLDER_VALUE.put(forward, value);
            }
            data.byId.put(id, value);
            data.ids.put(value, id);
            rawId = data.idOf(id);
            if (info != null) data.registrationInfo.put(id, info);
            result = holder ? data.reference(id) : value;
            events = data.events;
            recordContent(data, id, value);
            // 第 99 轮：Fabric MappedRegistryMixin 的 set/onChange 等 handler 直接读取目标
            // MappedRegistry 影子字段 field_26683(toId)/field_26682(byId list)/field_11107/
            // field_25067；真实 MappedRegistry 构造器初始化这些容器，而 shadow 构造器省略了
            // 初始化。这里在注册时惰性创建并同步这些影子字段，使 MappedRegistry 直接 handler
            // 得到正确 id/引用，不因 null 容器崩溃。
            syncMappedRegistryShadowFields(registry, data, id, rawId, value);
        }
        if (events != null) {
            final Object location = key instanceof String ? identifierParse(id)
                    : key.getClass().getName().equals("net.minecraft.class_5321") ? resourceKeyIdentifier(key) : key;
            events.added(rawId, location, value);
        }
        return result;
    }

    /** 第 99 轮：同步 MappedRegistry 影子字段（toId/byId/byLocation/byKey）；缺失时惰性创建容器。 */
    private static void syncMappedRegistryShadowFields(final Object registry,
                                                       final RegistryData data,
                                                       final String id, final int rawId,
                                                       final Object value) {
        try {
            final Class<?> cls = registry.getClass();
            final java.lang.reflect.Field fToId = fieldOrNull(cls, "field_26683");
            if (fToId == null) {
                return; // 非 MappedRegistry shadow 目标
            }
            Object holder = null;
            try {
                holder = data.reference(id);
            } catch (RuntimeException ignored) {
                // 引用尚未可构造时仅同步 toId
            }
            Object toId = fToId.get(registry);
            if (toId == null) {
                toId = Class.forName("it.unimi.dsi.fastutil.objects.Reference2IntOpenHashMap",
                        true, cls.getClassLoader()).getDeclaredConstructor().newInstance();
                fToId.set(registry, toId);
            }
            toId.getClass().getMethod("put", Object.class, int.class).invoke(toId, value, rawId);
            final java.lang.reflect.Field fById = fieldOrNull(cls, "field_26682");
            if (fById != null) {
                Object byId = fById.get(registry);
                if (byId == null) {
                    byId = Class.forName("it.unimi.dsi.fastutil.objects.ObjectArrayList",
                            true, cls.getClassLoader()).getDeclaredConstructor().newInstance();
                    fById.set(registry, byId);
                }
                if (holder != null) {
                    byId.getClass().getMethod("add", Object.class).invoke(byId, holder);
                }
            }
            final java.lang.reflect.Field fByLoc = fieldOrNull(cls, "field_11107");
            if (fByLoc != null && holder != null) {
                Object map = fByLoc.get(registry);
                if (map == null) {
                    map = new java.util.HashMap<Object, Object>();
                    fByLoc.set(registry, map);
                }
                map.getClass().getMethod("put", Object.class, Object.class)
                        .invoke(map, identifierParse(id), holder);
            }
            final java.lang.reflect.Field fByKey = fieldOrNull(cls, "field_25067");
            if (fByKey != null && holder != null) {
                Object map = fByKey.get(registry);
                if (map == null) {
                    map = new java.util.HashMap<Object, Object>();
                    fByKey.set(registry, map);
                }
                map.getClass().getMethod("put", Object.class, Object.class)
                        .invoke(map, resourceKeyFor(data, id), holder);
            }
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("real-shadow: cannot sync MappedRegistry shadow fields ",
                    e);
        }
    }

    private static java.lang.reflect.Field fieldOrNull(final Class<?> cls, final String name) {
        Class<?> c = cls;
        while (c != null && c != Object.class) {
            try {
                final java.lang.reflect.Field f = c.getDeclaredField(name);
                f.setAccessible(true);
                return f;
            } catch (NoSuchFieldException ignored) {
                c = c.getSuperclass();
            }
        }
        return null;
    }

    /** 第 99 轮：shadow MappedRegistry 无 frozen 状态，validateWrite 按未冻结处理（no-op）。 */
    public static void registryValidateWrite(final Object registry) {
        // no-op
    }

    public static void registryValidateWrite(final Object registry, final Object key) {
        // no-op
    }

    /** Bootstrap lookups allow forward references; ordinary get() must still report absent until bound. */
    public static Object registrationLookup(final Object registry) {
        final RegistryData data = dataOf(java.util.Objects.requireNonNull(registry));
        final Class<?> getter = shadowClass("net/minecraft/class_7871");
        return Proxy.newProxyInstance(getter.getClassLoader(), new Class<?>[]{getter}, (self, method, args) -> {
            final String name = method.getName();
            switch (name) {
                case "toString": return "RegistrationLookup[" + data.registryId + "]";
                case "hashCode": return System.identityHashCode(self);
                case "equals": return self == args[0];
                case "method_46735":
                case "method_46733": {
                    final Object tag = java.util.Objects.requireNonNull(args[0], "registration tag");
                    synchronized (data) {
                        Object set = data.registrationTags.get(tag);
                        if (set == null) {
                            set = shadowClass("net/minecraft/class_6885$class_6888")
                                    .getConstructor(shadowClass("net/minecraft/class_7876"), shadowClass("net/minecraft/class_6862"))
                                    .newInstance(registry, tag);
                            data.registrationTags.put(tag, set);
                        }
                        return "method_46733".equals(name) ? Optional.of(set) : set;
                    }
                }
                case "method_46747":
                case "method_46746": {
                    final String id = registryIdText(args[0]);
                    synchronized (data) {
                        final Object reference = data.holders.computeIfAbsent(id,
                                k -> newHolderReference(args[0], data.byId.get(k)));
                        return "method_46746".equals(name) ? Optional.of(reference) : reference;
                    }
                }
                default: throw new UnsupportedOperationException("Unknown registration lookup method: " + method);
            }
        });
    }

    private static String builtinFieldFor(final String id) {
        return id.startsWith("minecraft:") ? BUILTIN_PATH_TO_FIELD.get(id.substring(10)) : null;
    }

    public static Object registerForHolder(final Object registry, final Object key, final Object value) {
        return mappedRegister(registry, key, value, null);
    }

    public static Object mappedRegister(final Object registry, final Object key, final Object value,
                                        final Object info) {
        return registerEntry(registry, key, value, info, true);
    }

    public static Object registryGetHolder(final Object registry, final Object key) {
        final RegistryData data = dataOf(registry);
        synchronized (data) {
            return Optional.ofNullable(data.reference(registryIdText(key)));
        }
    }

    public static Object registryByNumber(final Object registry, final int n) {
        final RegistryData data = dataOf(registry);
        synchronized (data) { return data.byId.get(data.idAt(n)); }
    }

    public static Object registryHolderByNumber(final Object registry, final int n) {
        final RegistryData data = dataOf(registry);
        synchronized (data) { return Optional.ofNullable(data.reference(data.idAt(n))); }
    }

    public static Object registryInfo(final Object registry, final Object key) {
        final RegistryData data = dataOf(registry);
        synchronized (data) { return Optional.ofNullable(data.registrationInfo.get(registryIdText(key))); }
    }

    public static int registrySize(final Object registry) {
        final RegistryData data = dataOf(registry);
        synchronized (data) { return data.byId.size(); }
    }

    public static boolean registryEmpty(final Object registry) { return registrySize(registry) == 0; }

    public static Object registryIterator(final Object registry) {
        final RegistryData data = dataOf(registry);
        synchronized (data) { return Collections.unmodifiableCollection(new ArrayList<>(data.byId.values())).iterator(); }
    }

    public static Object registryElements(final Object registry) {
        final RegistryData data = dataOf(registry);
        synchronized (data) {
            final ArrayList<Object> holders = new ArrayList<>(data.byId.size());
            for (String id : data.byId.keySet()) holders.add(data.reference(id));
            return holders.stream();
        }
    }

    public static Object registryWrap(final Object registry, final Object value) {
        final RegistryData data = dataOf(registry);
        synchronized (data) {
            final String id = data.ids.get(value);
            return id == null ? holderDirect(value) : data.reference(id);
        }
    }

    private static final class RegistryHandler implements InvocationHandler {
        private final RegistryData data;

        RegistryHandler(final RegistryData data) {
            this.data = data;
        }

        @Override
        public Object invoke(final Object proxy, final Method method, final Object[] args)
                throws Throwable {
            final String name = method.getName();
            final int argc = args == null ? 0 : args.length;
            if (data.rootRegistry && argc >= 1
                    && ("method_63535".equals(name) || "method_10223".equals(name)
                        || "method_17966".equals(name) || "method_29107".equals(name)
                        || "method_31189".equals(name) || "method_10250".equals(name)
                        || "method_35842".equals(name) || "method_46746".equals(name))) {
                // BuiltInRegistries.REGISTRY (root): getValue/get/getOptional/containsKey(id)
                // resolves to the same managed proxy as the corresponding BuiltInRegistries.X field.
                final String full = registryIdText(args[0]);
                final String targetField = builtinFieldFor(full);
                final Object reg;
                if (targetField != null) {
                    try {
                        final Class<?> owner = shadowClass("net/minecraft/class_7923");
                        reg = builtinRegistry(owner.getField(targetField).getType(), targetField);
                    } catch (NoSuchFieldException missing) {
                        throw new IllegalStateException("Missing registry field " + targetField, missing);
                    }
                } else {
                    synchronized (data) { reg = data.byId.get(full); }
                }
                if ("method_10250".equals(name) || "method_35842".equals(name)) {
                    return Boolean.valueOf(reg != null);
                }
                if ("method_10223".equals(name) || "method_46746".equals(name)) {
                    if (reg == null) return Optional.empty();
                    synchronized (data) {
                        return Optional.of(data.holders.computeIfAbsent(full,
                                k -> newHolderReference(resourceKeyFor(data, k), reg)));
                    }
                }
                if ("method_17966".equals(name) || "method_31189".equals(name)) {
                    return Optional.ofNullable(reg);
                }
                return reg;
            }
            switch (name) {
                case RegistryEventBridge.ADD: return registryAddEvent(proxy);
                case RegistryEventBridge.REMAP: return registryRemapEvent(proxy);
                case "addAlias": // 1.21.11 Registry.addAlias(alias, target): alias table not tracked
                    return null;
                case "toString":
                    return "Registry[" + data.registryId + ", entries=" + data.byId.size() + "]";
                case "hashCode":
                    return Integer.valueOf(System.identityHashCode(proxy));
                case "equals":
                    return Boolean.valueOf(proxy == (argc > 0 ? args[0] : null));
                default:
                    break;
            }
            synchronized (data) {
                switch (name) {
                    // ---- register / lookup by Identifier ----
                    case "method_10250": // containsKey(Identifier)
                    case "method_35842": // containsKey(ResourceKey)
                        return Boolean.valueOf(data.byId.containsKey(registryIdText(args[0])));
                    case "method_10137": // DefaultedRegistry.getDefaultKey
                        return identifierFor(data, data.defaultId);
                    case "method_63535": // getValue(Identifier); getOptional must NOT fall back.
                        return data.byId.getOrDefault(registryIdText(args[0]), data.byId.get(data.defaultId));
                    case "method_29107": // getValue(ResourceKey)
                        return data.byId.get(registryIdText(args[0]));
                    case "method_10223": // get(Identifier) -> Optional<Holder.Reference>
                    case "method_46746": // get(ResourceKey) -> Optional<Holder.Reference>
                        return registryGetHolder(proxy, args[0]);
                    case "method_17966": // getOptional(Identifier) -> Optional<T>
                    case "method_31189": // getOptional(ResourceKey)
                        return Optional.ofNullable(data.byId.get(registryIdText(args[0])));
                    case "method_10200": return data.byId.getOrDefault(data.idAt((int) args[0]), data.byId.get(data.defaultId));
                    case "method_10204": return data.byId.size();
                    case "method_35863": return data.byId.isEmpty();
                    case "method_10221": // getKey(value) -> Identifier
                        return identifierFor(data, data.ids.getOrDefault(args[0], data.defaultId));
                    case "method_10206": // getId(value)
                    {
                        final String id = data.ids.getOrDefault(args[0], data.defaultId);
                        return Integer.valueOf(id == null ? -1 : data.idOf(id));
                    }
                    case "method_29113": // getResourceKey(value) -> Optional<ResourceKey>
                    {
                        final String id = data.ids.get(args[0]);
                        if (id == null) {
                            return Optional.empty();
                        }
                        return Optional.ofNullable(resourceKeyFor(data, id));
                    }
                    case "method_10235": // keySet()
                    {
                        final Set<Object> keys = new LinkedHashSet<Object>();
                        for (String id : data.byId.keySet()) {
                            keys.add(identifierFor(data, id));
                        }
                        return Collections.unmodifiableSet(keys);
                    }
                    case "method_29722": // entrySet()
                    {
                        final Set<Object> entries = new LinkedHashSet<Object>();
                        for (Map.Entry<String, Object> e : data.byId.entrySet()) {
                            final Object rk = resourceKeyFor(data, e.getKey());
                            entries.add(new java.util.AbstractMap.SimpleImmutableEntry<Object, Object>(
                                    rk, e.getValue()));
                        }
                        return Collections.unmodifiableSet(entries);
                    }
                    case "method_42021": // registryKeySet()
                    {
                        final Set<Object> keys = new LinkedHashSet<Object>();
                        for (String id : data.byId.keySet()) {
                            keys.add(resourceKeyFor(data, id));
                        }
                        return Collections.unmodifiableSet(keys);
                    }
                    case "iterator": // Keep insertion order; never expose a mutable/live registry view.
                        return Collections.unmodifiableList(new ArrayList<Object>(data.byId.values())).iterator();
                    case "method_10220": // stream()
                        return new ArrayList<Object>(data.byId.values()).stream();
                    case "method_42017": // listElements() -> Stream<Holder.Reference>
                        return registryElements(proxy);
                    case "method_46765": // key() -> ResourceKey<? extends Registry<T>>
                        return newResourceKey(shadowClass("net/minecraft/class_5321"), "minecraft:root", data.registryId);
                    case "method_40276": // freeze() -> this
                    case "method_40274":
                        return proxy;
                    case "method_60385": // getAny()
                        return data.defaultId == null ? registryHolderByNumber(proxy, 0)
                                : Optional.of(data.reference(data.defaultId));
                    case "method_40265": // get(int)
                        return registryHolderByNumber(proxy, (int) args[0]);
                    case "method_57058": // registrationInfo(ResourceKey)
                        return registryInfo(proxy, args[0]);
                    case "method_10240": // getRandom(RandomSource) -> 非空时确定性取首条
                        return data.byId.isEmpty() ? Optional.empty()
                                : Optional.ofNullable(new ArrayList<Object>(data.byId.values()).get(0));
                    case "method_40272": // getTags()
                        return java.util.stream.Stream.empty();
                    case "method_40286": // getTagOrEmpty(TagKey)
                        return Collections.emptyList();
                    case "method_46733": // get(TagKey) -> Optional
                    case "method_46735": // getTag(TagKey)
                        return Optional.empty();
                    case "method_31140": // getValueOrThrow(ResourceKey)
                    {
                        final Object v = data.byId.get(registryIdText(args[0]));
                        if (v == null) {
                            throw new IllegalStateException("Missing key in " + data.registryId
                                    + ": " + registryIdText(args[0]));
                        }
                        return v;
                    }
                    case "method_39673": // byNameCodec
                    case "method_40294": // holderByNameCodec
                        return InvocationHandler.invokeDefault(proxy, method);
                    case "method_40295": // asHolderIdMap
                    case "method_57059": // referenceHolderWithLifecycle
                    case "method_40269": // createIntrusiveHolder
                    case "method_47985": // registerForHolder(Identifier)
                    case "method_47984": // registerForHolder(ResourceKey)
                    case "method_57061": // safeCastToReference
                    case "method_62683": // prepareTagReload
                    case "method_46747": // getOrThrow(ResourceKey) -> Holder.Reference (real key/value)
                    case "method_47983": // wrapAsHolder(value) -> Holder.Reference
                    {
                        if ("method_47983".equals(name)) {
                            return registryWrap(proxy, args[0]);
                        }
                        final String id = registryIdText(args[0]);
                        final Object v = data.byId.get(id);
                        if (v == null) {
                            throw new IllegalStateException("Missing key in " + data.registryId
                                    + ": " + id);
                        }
                        return data.reference(id);
                    }
                    case "keys":
                        throw new UnsupportedOperationException("real-shadow registry "
                                + data.registryId + ": Registry." + name
                                + " is not implemented (Holder/Codec/tag types have no real "
                                + "shadow values; see docs/audits/2026-12-15-heavy-mod-compat.md)");
                    default:
                        throw new UnsupportedOperationException("real-shadow registry "
                                + data.registryId + ": unimplemented method " + name
                                + " " + method.getReturnType().getSimpleName());
                }
            }
        }

        private Object identifierFor(final RegistryData data, final String id) {
            if (id == null) {
                return null;
            }
            final String[] parts = splitLocation(id, ':');
            return newIdentifier(parts[0], parts[1]);
        }

        private Object resourceKeyFor(final RegistryData data, final String id) {
            final Class<?> keyClass = shadowClass("net/minecraft/class_5321");
            final String[] parts = splitLocation(id, ':');
            final String normalized = parts[0] + ":" + parts[1];
            final String registryName = data.registryId.contains(":") ? data.registryId
                    : "minecraft:" + data.registryId;
            return newResourceKey(keyClass, registryName, normalized);
        }
    }

    // =====================================================================
    // 4. Identifier 对象级真实语义（供 RealShadowSemantics 改写的 class_2960 方法调用）
    // =====================================================================

    public static Object identifierFromNamespaceAndPath(final String namespace, final String path) {
        final String ns = assertValidNamespace(namespace, path);
        final String p = assertValidPath(ns, path);
        checkIdentifierLength(ns, p);
        return newIdentifier(ns, p);
    }

    public static Object identifierCreateUntrusted(final String namespace, final String path) {
        return identifierFromNamespaceAndPath(namespace, path);
    }

    public static Object identifierWithDefaultNamespace(final String location) {
        final String p = assertValidPath("minecraft", location);
        return newIdentifier("minecraft", p);
    }

    public static Object identifierBySeparator(final String location, final char separator) {
        final String[] parts = splitLocation(location, separator);
        checkIdentifierLength(parts[0], parts[1]);
        return newIdentifier(parts[0], parts[1]);
    }

    public static Object identifierParse(final String location) {
        return identifierBySeparator(location, ':');
    }

    public static Object identifierTryBySeparator(final String location, final char separator) {
        final String[] parts = splitLocationTry(location, separator);
        return parts == null ? null : newIdentifier(parts[0], parts[1]);
    }

    /** {@code Identifier.read(String)}: parse or DataResult.error (DFU is not on java/rt's compile cp). */
    public static Object identifierRead(final String location) {
        try {
            return dataResultSuccess(identifierParse(location));
        } catch (RuntimeException invalid) {
            return dataResultError("Not a valid resource location: " + location + " " + invalid.getMessage());
        }
    }

    private static Object dataResultSuccess(final Object value) {
        try {
            final Class<?> result = Class.forName("com.mojang.serialization.DataResult");
            return result.getMethod("success", Object.class).invoke(null, value);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("cannot build DataResult.success", e);
        }
    }

    private static Object dataResultError(final String message) {
        try {
            final Class<?> result = Class.forName("com.mojang.serialization.DataResult");
            final java.util.function.Supplier<String> supplier = () -> message;
            return result.getMethod("error", java.util.function.Supplier.class).invoke(null, supplier);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("cannot build DataResult.error", e);
        }
    }

    public static Object identifierTryParse(final String location) {
        return identifierTryBySeparator(location, ':');
    }

    public static Object identifierTryBuild(final String namespace, final String path) {
        final String[] parts = tryBuildPair(namespace, path);
        return parts == null ? null : newIdentifier(parts[0], parts[1]);
    }

    public static String identifierNamespace(final Object self) {
        final String[] parts = identifierParts(self);
        return parts == null ? null : parts[0];
    }

    public static String identifierPath(final Object self) {
        final String[] parts = identifierParts(self);
        return parts == null ? null : parts[1];
    }

    public static String identifierToString(final Object self) {
        final String[] parts = identifierParts(self);
        return parts == null ? null : parts[0] + ":" + parts[1];
    }

    public static int identifierHashCode(final Object self) {
        final String[] parts = identifierParts(self);
        return parts == null ? 0 : identifierHash(parts[0], parts[1]);
    }

    public static boolean identifierEquals(final Object self, final Object other) {
        if (self == other) {
            return true;
        }
        if (other == null || other.getClass() != self.getClass()) {
            return false;
        }
        final String[] a = identifierParts(self);
        final String[] b = identifierParts(other);
        return a != null && b != null && identifierTextEquals(a[0], a[1], b[0], b[1]);
    }

    public static int identifierCompareTo(final Object self, final Object other) {
        final String[] a = identifierParts(self);
        final String[] b = identifierParts(other);
        if (b == null) {
            throw new NullPointerException("other Identifier is null");
        }
        return identifierCompare(a[0], a[1], b[0], b[1]);
    }

    public static Object identifierWithPath(final Object self, final String path) {
        final String[] parts = identifierParts(self);
        final String ns = parts[0];
        final String p = assertValidPath(ns, path);
        checkIdentifierLength(ns, p);
        return newIdentifier(ns, p);
    }

    @SuppressWarnings("unchecked")
    public static Object identifierWithPathOperator(final Object self,
                                                    final java.util.function.UnaryOperator<String> op) {
        final String[] parts = identifierParts(self);
        final String p = assertValidPath(parts[0], op.apply(parts[1]));
        checkIdentifierLength(parts[0], p);
        return newIdentifier(parts[0], p);
    }

    public static Object identifierWithPrefix(final Object self, final String prefix) {
        return identifierWithPath(self, prefix + identifierPath(self));
    }

    public static Object identifierWithSuffix(final Object self, final String suffix) {
        return identifierWithPath(self, identifierPath(self) + suffix);
    }

    public static String identifierDebugFileName(final Object self) {
        final String[] parts = identifierParts(self);
        return debugFileName(parts[0], parts[1]);
    }

    public static String identifierLanguageKey(final Object self) {
        final String[] parts = identifierParts(self);
        return languageKey(parts[0], parts[1]);
    }

    public static String identifierLanguageKey(final Object self, final String type) {
        final String[] parts = identifierParts(self);
        return languageKey(type, parts[0], parts[1]);
    }

    public static String identifierLanguageKey(final Object self, final String type,
                                               final String key) {
        final String[] parts = identifierParts(self);
        return languageKey(type, key, parts[0], parts[1]);
    }

    public static String identifierShortLanguageKey(final Object self) {
        final String[] parts = identifierParts(self);
        return shortLanguageKey(parts[0], parts[1]);
    }

    public static String identifierShortString(final Object self) {
        final String[] parts = identifierParts(self);
        return shortString(parts[0], parts[1]);
    }

    // =====================================================================
    // 5. Component / ResourceKey 对象级真实语义（供改写后的方法调用）
    // =====================================================================

    public static Object newLiteral(final String text) {
        Objects.requireNonNull(text, "text");
        final Object c = newMutableComponent();
        registerLiteral(c, text);
        return c;
    }

    public static Object newEmpty() {
        final Object c = newMutableComponent();
        registerEmpty(c);
        return c;
    }

    public static Object newKeybind(final String name) {
        Objects.requireNonNull(name, "name");
        final Object c = newMutableComponent();
        registerKeybind(c, name);
        return c;
    }

    public static Object newTranslatable(final String key) {
        Objects.requireNonNull(key, "key");
        final Object c = newMutableComponent();
        registerTranslatable(c, key, null, null);
        return c;
    }

    public static Object newTranslatable(final String key, final Object[] args) {
        Objects.requireNonNull(key, "key");
        final Object c = newMutableComponent();
        registerTranslatable(c, key, null, args);
        return c;
    }

    public static Object newTranslatableFallback(final String key, final String fallback) {
        Objects.requireNonNull(key, "key");
        final Object c = newMutableComponent();
        registerTranslatable(c, key, fallback, null);
        return c;
    }

    public static Object newTranslatableFallback(final String key, final String fallback,
                                                  final Object[] args) {
        Objects.requireNonNull(key, "key");
        final Object c = newMutableComponent();
        registerTranslatable(c, key, fallback, args);
        return c;
    }

    public static Object newNullToEmpty(final String text) {
        return text == null ? newEmpty() : newLiteral(text);
    }

    public static Object componentPlainCopy(final Object self) {
        final CompData d = data(self);
        final Object c = newMutableComponent();
        final CompData n = data(c);
        n.kind = d.kind;
        n.text = d.text;
        n.fallback = d.fallback;
        n.args = d.args;
        n.color = d.color;
        n.style = d.style;
        n.formats.addAll(d.formats);
        return c;
    }

    public static Object componentCopy(final Object self) {
        final Object c = componentPlainCopy(self);
        final CompData d = data(self);
        data(c).siblings.addAll(d.siblings);
        return c;
    }

    public static Object componentWithStyle(final Object self, final Object style) {
        return componentSetStyle(self, style);
    }

    public static Object componentWithoutShadow(final Object self) {
        Objects.requireNonNull(self, "self");
        return self;
    }

    public static Object rootRegistryName() {
        return newIdentifier("minecraft", "root");
    }

    public static Object resourceKeyCreateFromRegistry(final Object registryKey, final Object location) {
        if (registryKey == null || location == null) {
            throw new NullPointerException("real-shadow: ResourceKey.create requires non-null "
                    + "registryKey and location");
        }
        final String registryName = resourceKeyRegistryText(registryKey);
        final String locationText = identifierText(location);
        final Class<?> keyClass = shadowClass("net/minecraft/class_5321");
        return newResourceKey(keyClass, registryName, locationText);
    }

    public static Object resourceKeyCreateFromIdentifiers(final Object registryNameIdentifier,
                                                       final Object locationIdentifier) {
        if (registryNameIdentifier == null || locationIdentifier == null) {
            throw new NullPointerException("real-shadow: ResourceKey.create requires non-null "
                    + "identifiers");
        }
        final Class<?> keyClass = shadowClass("net/minecraft/class_5321");
        return newResourceKey(keyClass, identifierText(registryNameIdentifier),
                identifierText(locationIdentifier));
    }

    public static Object resourceKeyCreateRegistryKey(final Object location) {
        if (location == null) {
            throw new NullPointerException("real-shadow: createRegistryKey(location) is null");
        }
        final Class<?> keyClass = shadowClass("net/minecraft/class_5321");
        return newResourceKey(keyClass, "minecraft:root", identifierText(location));
    }

    private static String resourceKeyRegistryText(final Object registryKey) {
        final String[] parts = resourceKeyParts(registryKey);
        if (parts == null) {
            throw new IllegalArgumentException("real-shadow: not a ResourceKey: " + registryKey);
        }
        return parts[1];
    }

    public static Object resourceKeyIdentifier(final Object self) {
        final String[] parts = resourceKeyParts(self);
        return parts == null ? null : newIdentifier(splitText(parts[1])[0], splitText(parts[1])[1]);
    }

    public static Object resourceKeyRegistry(final Object self) {
        final String[] parts = resourceKeyParts(self);
        return parts == null ? null : newIdentifier(splitText(parts[0])[0], splitText(parts[0])[1]);
    }

    public static Object resourceKeyRegistryKey(final Object self) {
        final String[] parts = resourceKeyParts(self);
        final Class<?> keyClass = shadowClass("net/minecraft/class_5321");
        return newResourceKey(keyClass, "minecraft:root", parts[0]);
    }

    public static boolean resourceKeyIsFor(final Object self, final Object registryKey) {
        final String[] parts = resourceKeyParts(self);
        final String[] other = resourceKeyParts(registryKey);
        return parts != null && other != null && parts[0].equals(other[1]);
    }

    public static Object resourceKeyCast(final Object self, final Object registryKey) {
        return resourceKeyIsFor(self, registryKey) ? Optional.of(self) : Optional.empty();
    }

    public static String resourceKeyToString(final Object self) {
        final String[] parts = resourceKeyParts(self);
        return parts == null ? "ResourceKey[null]" : "ResourceKey[" + parts[0] + " / "
                + parts[1] + "]";
    }

    private static String[] splitText(final String text) {
        final int i = text.indexOf(':');
        return i < 0 ? new String[] { "minecraft", text }
                : new String[] { text.substring(0, i), text.substring(i + 1) };
    }

    // =====================================================================
    // 6. 宿主 JNI 绑定顺序修复（ShadowDispatch 静态初始化早于 RegisterNatives）
    // =====================================================================

    /**
     * 修复"宿主 JNI FindClass/RegisterNatives 触发 {@code ShadowDispatch.<clinit>} 早于
     * 绑定"导致的假性 unavailable 状态。
     *
     * <p><b>根因（已实测，check39/55/新表宿主均复现）</b>：宿主 {@code bind_shadow} 用 JNI
     * {@code FindClass("gen_nms/shadow/ShadowDispatch")} 取类并 {@code RegisterNatives}；HotSpot 的
     * FindClass 会先初始化该类，于是 {@code ShadowDispatch.<clinit>} 在 native 尚未注册时就执行
     * {@code nTableFingerprint()}，捕获 {@link UnsatisfiedLinkError} 并把
     * {@code NATIVE_READY=false} / {@code NATIVE_STATUS="native dispatch unavailable: ..."} 固化；
     * 随后 RegisterNatives 成功、ShadowMemory 探针也显示 bound，但 ShadowDispatch 的静态终态
     * 已经错了，所有 C 类方法都报 "C++ dispatch is not available"。</p>
     *
     * <p><b>修复（仅 Java 侧，不改 native/生成树）</b>：在模组初始化开始前探测：若
     * ShadowMemory 已被宿主绑定（{@code nativeLoadStatus()} 能成功调用 nJniCalls）且
     * ShadowDispatch 的实际 native {@code nTableFingerprint()} 与 Java 侧
     * {@code TABLE_FINGERPRINT} <b>完全一致</b>，则用 Unsafe 把
     * {@code NATIVE_READY/NATIVE_FINGERPRINT/NATIVE_STATUS} 改写为真实 bound 状态；
     * 指纹不一致/未绑定/无 native 时不做任何伪造，原样返回（strict 下仍按真实原因失败）。</p>
     *
     * @return null = 无需修复/未满足条件；否则为一行证据描述（由 ModLoader 打印）
     */
    public static String repairDispatchBinding() {
        try {
            final ClassLoader app = RealShadowRuntime.class.getClassLoader();
            final Class<?> sm = Class.forName("gen_nms.shadow.ShadowMemory", false, app);
            final Class<?> sd = Class.forName("gen_nms.shadow.ShadowDispatch", false, app);
            // 1) 确保 ShadowMemory 探针已运行（宿主 RegisterNatives 在 <clinit> 之后完成）
            sm.getMethod("nativeLoadStatus").invoke(null);
            final Object memBound = sm.getMethod("nativeBound").invoke(null);
            if (!Boolean.TRUE.equals(memBound)) {
                return null;
            }
            // 2) 若 ShadowDispatch 已初始化且 NATIVE_READY 已为 true，无需修复。
            final sun.misc.Unsafe unsafe = unsafe();
            final java.lang.reflect.Field readyF = sd.getDeclaredField("NATIVE_READY");
            final java.lang.reflect.Field fpF = sd.getDeclaredField("NATIVE_FINGERPRINT");
            final java.lang.reflect.Field statusF = sd.getDeclaredField("NATIVE_STATUS");
            final Object readyBase = unsafe.staticFieldBase(readyF);
            final long readyOff = unsafe.staticFieldOffset(readyF);
            final Object fpBase = unsafe.staticFieldBase(fpF);
            final long fpOff = unsafe.staticFieldOffset(fpF);
            final Object statusBase = unsafe.staticFieldBase(statusF);
            final long statusOff = unsafe.staticFieldOffset(statusF);
            final boolean alreadyReady = unsafe.getBoolean(readyBase, readyOff);
            if (alreadyReady) {
                return null;
            }
            // 3) 真实读取 native 表指纹/计数；不匹配绝不伪造。
            final long tableFp = sd.getField("TABLE_FINGERPRINT").getLong(null);
            final java.lang.reflect.Method mFp = sd.getDeclaredMethod("nTableFingerprint");
            mFp.setAccessible(true);
            final long nativeFp;
            try {
                nativeFp = ((Long) mFp.invoke(null)).longValue();
            } catch (Throwable t) {
                return null;
            }
            if (nativeFp == 0L || nativeFp != tableFp) {
                final String mismatch = "unavailable (native fingerprint=0x"
                        + Long.toHexString(nativeFp) + " java=0x" + Long.toHexString(tableFp)
                        + "; binding not repaired)";
                unsafe.putObject(statusBase, statusOff, mismatch);
                return "not-repaired " + mismatch;
            }
            final int size = invokeNativeInt(sd, "nTableSize");
            final int implemented = invokeNativeInt(sd, "nImplementedCount");
            final int cppHandlers = invokeNativeInt(sd, "nCppHandlerCount");
            final int javaNative = invokeNativeInt(sd, "nJavaNativeCount");
            final String status = "bound (fingerprint=0x" + Long.toHexString(nativeFp)
                    + ", methods=" + size + ", implemented=" + implemented
                    + ", cppHandlers=" + cppHandlers + ", javaNative=" + javaNative
                    + ") [host RegisterNatives completed after ShadowDispatch.<clinit>; "
                    + "binding state repaired]";
            unsafe.putBoolean(readyBase, readyOff, true);
            unsafe.putLong(fpBase, fpOff, nativeFp);
            unsafe.putObject(statusBase, statusOff, status);
            return "repaired " + status;
        } catch (Throwable t) {
            return null;
        }
    }

    private static int invokeNativeInt(final Class<?> sd, final String name) throws Exception {
        final java.lang.reflect.Method m = sd.getDeclaredMethod(name);
        m.setAccessible(true);
        return ((Integer) m.invoke(null)).intValue();
    }

    private static sun.misc.Unsafe unsafe() throws Exception {
        final java.lang.reflect.Field f = sun.misc.Unsafe.class.getDeclaredField("theUnsafe");
        f.setAccessible(true);
        return (sun.misc.Unsafe) f.get(null);
    }

    // =====================================================================
    // 7. Codec 常量：Identifier.CODEC 真实实现（strict+init-safe）；其余 init-safe 占位
    // =====================================================================

    private static volatile Object identifierCodec;

    /**
     * 真实 {@code Identifier.CODEC}：用 DFU 的 {@code Codec.STRING.comapFlatMap(read, toString)}
     * 构造真实可序列化 {@code Codec<Identifier>}（parse 失败返回 DataResult.error，符合 1.21.11
     * {@code Identifier.read(String)} 语义）。DFU 不在 java/rt 编译期 classpath，故走反射；
     * 运行期（heavy staging）DFU 在宿主 classpath 上。
     */
    public static Object identifierCodec() {
        Object cached = identifierCodec;
        if (cached != null) {
            return cached;
        }
        synchronized (RealShadowRuntime.class) {
            if (identifierCodec != null) {
                return identifierCodec;
            }
            try {
                final ClassLoader cl = RealShadowRuntime.class.getClassLoader();
                final Class<?> codec = Class.forName("com.mojang.serialization.Codec", true, cl);
                final Class<?> dataResult = Class.forName("com.mojang.serialization.DataResult", true, cl);
                final Object stringCodec = codec.getField("STRING").get(null);
                final java.lang.reflect.Method comapFlatMap = codec.getMethod("comapFlatMap",
                        java.util.function.Function.class, java.util.function.Function.class);
                final java.lang.reflect.Method success = dataResult.getMethod("success", Object.class);
                final java.lang.reflect.Method error = dataResult.getMethod("error",
                        java.util.function.Supplier.class);
                final java.util.function.Function<Object, Object> decoder = value -> {
                    try {
                        return success.invoke(null, identifierParse(String.valueOf(value)));
                    } catch (Throwable t) {
                        final Throwable cause = t.getCause() != null ? t.getCause() : t;
                        try {
                            return error.invoke(null, (java.util.function.Supplier<String>) () ->
                                    "Not a valid resource location: " + value + " "
                                            + cause.getMessage());
                        } catch (Throwable t2) {
                            throw new IllegalStateException("real-shadow: DataResult.error failed", t2);
                        }
                    }
                };
                final java.util.function.Function<Object, Object> encoder =
                        value -> identifierToString(value);
                identifierCodec = comapFlatMap.invoke(stringCodec, decoder, encoder);
                return identifierCodec;
            } catch (Throwable t) {
                throw new IllegalStateException("real-shadow: cannot build real Identifier.CODEC "
                        + "(com.mojang.serialization/DFU not on classpath?): " + t, t);
            }
        }
    }

    private static final Map<String, Object> CODEC_PLACEHOLDERS =
            new ConcurrentHashMap<String, Object>();
    private static final List<String> CODEC_PLACEHOLDER_USED =
            Collections.synchronizedList(new ArrayList<String>());
    private static volatile Object unitMapCodec;
    private static volatile Object unitCodec;

    /**
     * init-safe 的 Codec 静态常量占位：真实 DFU {@code MapCodec.unit(null)} / 其
     * {@code .codec()}（构造期链式调用 fieldOf/xmap/comapFlatMap/listOf 全部可用；编解码只会得到
     * null 占位值，不保证真实数据语义）。仅 CompatStubs 启用时由 ModClassLoader 改写调用。
     */
    public static Object codecPlaceholder(final String owner, final String field, final String type) {
        final String key = owner + "#" + field;
        Object cached = CODEC_PLACEHOLDERS.get(key);
        if (cached != null) {
            return cached;
        }
        synchronized (RealShadowRuntime.class) {
            cached = CODEC_PLACEHOLDERS.get(key);
            if (cached != null) {
                return cached;
            }
            try {
                final ClassLoader cl = RealShadowRuntime.class.getClassLoader();
                final Class<?> mapCodec = Class.forName("com.mojang.serialization.MapCodec", true, cl);
                if (unitMapCodec == null) {
                    unitMapCodec = mapCodec.getMethod("unit", Object.class).invoke(null, (Object) null);
                }
                final Object value;
                if (type != null && type.contains("MapCodec")) {
                    value = unitMapCodec;
                } else {
                    if (unitCodec == null) {
                        unitCodec = mapCodec.getMethod("codec").invoke(unitMapCodec);
                    }
                    value = unitCodec;
                }
                CODEC_PLACEHOLDERS.put(key, value);
                if (CODEC_PLACEHOLDER_USED.size() < 64) {
                    CODEC_PLACEHOLDER_USED.add(owner + "#" + field);
                }
                return value;
            } catch (Throwable t) {
                throw new IllegalStateException("real-shadow: cannot build init-safe codec "
                        + "placeholder for " + key + ": " + t, t);
            }
        }
    }

    /** 已使用的 init-safe Codec 占位字段（诊断/审计用）。 */
    public static List<String> codecPlaceholdersUsed() {
        synchronized (CODEC_PLACEHOLDER_USED) {
            return new ArrayList<String>(CODEC_PLACEHOLDER_USED);
        }
    }

    private static final Map<String, Object> PLACEHOLDER_FIELDS =
            new ConcurrentHashMap<String, Object>();
    private static final List<String> PLACEHOLDER_FIELD_USED =
            Collections.synchronizedList(new ArrayList<String>());

    /**
     * init-safe 的静态字段占位：真实 MC 的静态常量字段（Blocks/Items/SoundEvents/... 的对象）
     * 在影子树里恒为 null，模组直接调用其方法会 NPE。这里按字段声明类型惰性构造占位对象：
     * 枚举类型取 {@code values()[0]}，具体类用 public 无参影子构造器 new 一个，Identifier 给
     * {@code minecraft:placeholder}；同 (owner, field) 稳定同一对象。仅 CompatStubs 启用时由
     * ModClassLoader 改写 GETSTATIC 调用；strict 保持 null 的真实失败。
     */
    public static Object placeholderField(final String owner, final String field,
                                          final Class<?> type) {
        if (type == null) {
            return null;
        }
        final String key = owner + "#" + field;
        Object cached = PLACEHOLDER_FIELDS.get(key);
        if (cached != null) {
            return cached;
        }
        synchronized (RealShadowRuntime.class) {
            cached = PLACEHOLDER_FIELDS.get(key);
            if (cached != null) {
                return cached;
            }
            try {
                final Object created;
                if ("net/minecraft/class_2960".equals(type.getName())) {
                    created = newIdentifier("minecraft", "placeholder");
                } else if (type.isEnum()) {
                    final Object[] constants = (Object[]) type.getMethod("values").invoke(null);
                    created = constants.length > 0 ? constants[0] : null;
                } else {
                    final java.lang.reflect.Constructor<?> ctor = type.getDeclaredConstructor();
                    ctor.setAccessible(true);
                    created = ctor.newInstance();
                }
                if (created != null) {
                    PLACEHOLDER_FIELDS.put(key, created);
                    if (PLACEHOLDER_FIELD_USED.size() < 64) {
                        PLACEHOLDER_FIELD_USED.add(key);
                    }
                }
                return created;
            } catch (Throwable t) {
                return null;
            }
        }
    }

    /** 已使用的 init-safe 静态字段占位（诊断/审计用）。 */
    public static List<String> placeholderFieldsUsed() {
        synchronized (PLACEHOLDER_FIELD_USED) {
            return new ArrayList<String>(PLACEHOLDER_FIELD_USED);
        }
    }

    public static void resetInitSafeStats() {
        synchronized (CODEC_PLACEHOLDER_USED) {
            CODEC_PLACEHOLDER_USED.clear();
        }
        synchronized (PLACEHOLDER_FIELD_USED) {
            PLACEHOLDER_FIELD_USED.clear();
        }
    }


    // =====================================================================
    // 9. 重型模组真实内容：注册表登记索引 + 真实对象值语义 + 命令/权限桥
    //
    //  本段全部为 strict 真实语义（不是 init-safe 占位）：数值/键/文本/对象关系
    //  由真实 Java 数据维护；底层 C++ 世界层（方块/物品/实体池）未动态扩展的部分
    //  在 ContentEntry 的边界标注与文档里如实记录。
    // =====================================================================

    /** 模组经 Registry.register / registerForHolder 登记的一条真实内容。 */
    public static final class ContentEntry {
        /** 注册表 id（如 minecraft:item / minecraft:block）。 */
        public final String registryId;
        /** 语义类别（item/block/entity_type/sound_event/...；由注册表路径归一）。 */
        public final String kind;
        /** 内容 id（ns:path）。 */
        public final String id;
        /** 被注册的真实对象（影子对象实例）。 */
        public final Object value;
        /** 登记序号（单调递增，稳定排序用）。 */
        public final long seq;

        ContentEntry(final String registryId, final String kind, final String id,
                     final Object value, final long seq) {
            this.registryId = registryId;
            this.kind = kind;
            this.id = id;
            this.value = value;
            this.seq = seq;
        }

        /** 世界层/客户端可用性边界（如实反映该条目在世界层的真实状态）。 */
        public String worldBoundary() {
            if ("block".equals(kind)) {
                final int index = runtimeBlockIndex(id);
                if (index > 0) {
                    return "world-layer-available: mirrored into the C++ runtime block table"
                            + " (block_index=" + index + "); /setblock and the world layer resolve it";
                }
                return "java-registry-only: not mirrored into the C++ runtime block table"
                        + " (rejected: duplicate name, block index space exhausted, or runtime block"
                        + " state space 29671..32767 = 3097 exhausted (15-bit block-state wire/disk"
                        + " limit)); world placement not available";
            }
            if ("item".equals(kind)) {
                final int runtimeId = com.mcchajian.rt.inventory.ModItemRegistry.runtimeIdFor(id);
                if (runtimeId > 0) {
                    return "world-layer-available: /give places it into the real 41-slot inventory;"
                            + " 774 slot packets carry runtime item id " + runtimeId
                            + " (client static item registry is core-pack-bound; container transactions"
                            + " and held-item use on mod items remain boundary)";
                }
                return "java-registry-only: no runtime item id available for /give";
            }
            if ("entity_type".equals(kind)) {
                final int netId = runtimeEntityTypeId(id);
                if (netId > 0) {
                    final float[] attrs = RUNTIME_ENTITY_ATTRS.get(id);
                    final String hpText = attrs == null ? "max_health=20.0 attack_damage=3.0 (default: no"
                            + " FabricDefaultAttributeRegistry entry)"
                            : ("max_health=" + attrs[0] + " attack_damage=" + attrs[1]
                               + " (FabricDefaultAttributeRegistry / DefaultAttributes)");
                    return "world-layer-available: /summon spawns it as a runtime mob type (network"
                            + " entity_type id " + netId + "; hitbox " + RUNTIME_ENTITY_HITBOX.getOrDefault(id,
                            "0.6x1.8") + "; " + hpText + "; Monster category chases/melees, other"
                            + " categories wander; loot tables + persistence implemented; custom AI"
                            + " goals/equipment/trades/breeding/natural spawn not implemented; client"
                            + " static entity_type registry is core-pack-bound)";
                }
                return "java-registry-only: not mirrored into the C++ runtime mob type table"
                        + " (rejected: invalid name/params or table full); /summon not available";
            }
            return "java-registry-only: no C++ world/client table for this registry";
        }
    }

    private static final java.util.List<ContentEntry> CONTENT =
            new java.util.concurrent.CopyOnWriteArrayList<ContentEntry>();
    private static final Map<String, Map<String, ContentEntry>> CONTENT_BY_REGISTRY =
            new ConcurrentHashMap<String, Map<String, ContentEntry>>();
    private static final Map<String, java.util.List<ContentEntry>> TAGS_BY_REGISTRY =
            new ConcurrentHashMap<String, java.util.List<ContentEntry>>();
    private static final java.util.concurrent.atomic.AtomicLong CONTENT_SEQ =
            new java.util.concurrent.atomic.AtomicLong();
    /** Holder / item / block 运行时关联（真实对象身份；IdentityHashMap，对象由注册表持有）。 */
    private static final Map<Object, Object> ITEM_PROPERTIES =
            Collections.synchronizedMap(new java.util.IdentityHashMap<Object, Object>());
    private static final Map<Object, Object> BLOCK_PROPERTIES =
            Collections.synchronizedMap(new java.util.IdentityHashMap<Object, Object>());
    private static final Map<Object, Object> BLOCK_ITEM =
            Collections.synchronizedMap(new java.util.IdentityHashMap<Object, Object>());
    private static final Map<Object, Object> ITEM_BLOCK =
            Collections.synchronizedMap(new java.util.IdentityHashMap<Object, Object>());
    private static final Map<Object, Object> HOLDER_KEY =
            Collections.synchronizedMap(new java.util.IdentityHashMap<Object, Object>());
    private static final Map<Object, Object> HOLDER_VALUE =
            Collections.synchronizedMap(new java.util.IdentityHashMap<Object, Object>());
    private static final Map<Object, Object> STACK_TAGS =
            Collections.synchronizedMap(new java.util.IdentityHashMap<Object, Object>());

    /** 注册表 id → 语义类别（与 BuiltInRegistries 字段路径一致）。 */
    private static String contentKind(final String registryId) {
        final String path = registryId.startsWith("minecraft:") ? registryId.substring(10) : registryId;
        switch (path) {
            case "block": return "block";
            case "item": return "item";
            case "entity_type": return "entity_type";
            case "sound_event": return "sound_event";
            case "data_component_type": return "data_component_type";
            case "block_entity_type": return "block_entity_type";
            case "enchantment": return "enchantment";
            case "mob_effect": return "mob_effect";
            case "potion": return "potion";
            case "creative_mode_tab": return "creative_mode_tab";
            case "attribute": return "attribute";
            case "particle_type": return "particle_type";
            case "menu": return "menu";
            case "recipe_serializer": return "recipe_serializer";
            case "recipe_type": return "recipe_type";
            case "command_argument_type": return "command_argument_type";
            case "game_rule": return "game_rule";
            case "worldgen/biome": return "biome";
            case "worldgen/configured_feature": return "configured_feature";
            case "worldgen/placed_feature": return "placed_feature";
            case "worldgen/structure": return "structure";
            case "worldgen/template_pool": return "structure_pool";
            case "loot_table": return "loot_table";
            case "advancement": return "advancement";
            case "recipe": return "recipe";
            default: return path;
        }
    }

    /** 由 registryRegister 调用：登记一条真实内容（幂等：同 registry+id 只保留首条）。 */
    private static void recordContent(final RegistryData data, final String id, final Object value) {
        final Map<String, ContentEntry> byId = CONTENT_BY_REGISTRY.computeIfAbsent(
                data.registryId, k -> new ConcurrentHashMap<String, ContentEntry>());
        final String kind = contentKind(data.registryId);
        final ContentEntry entry = new ContentEntry(data.registryId, kind,
                id, value, CONTENT_SEQ.incrementAndGet());
        if (byId.putIfAbsent(id, entry) == null) {
            CONTENT.add(entry);
            if ("block".equals(kind)) {
                mirrorBlockToWorldLayer(id, value);
            } else if ("entity_type".equals(kind)) {
                mirrorEntityTypeToWorldLayer(id, value);
            } else if (isDynamicRegistry(data.registryId)) {
                final String wireRegistry = data.registryId.contains(":") ? data.registryId
                        : "minecraft:" + data.registryId;
                mirrorDynamicEntryToWire(wireRegistry, id);
            }
        }
    }

    /** Java 方块 -> C++ 运行时方块表的结果：id -> 分配的 block_index（失败不登记）。 */
    private static final Map<String, Integer> RUNTIME_BLOCK_INDEX =
            new ConcurrentHashMap<String, Integer>();
    /** 运行时方块 id -> default state id（15-bit 线缆空间 29671..32767；供手持放置/破坏/掉落用）。 */
    private static final Map<String, Integer> RUNTIME_BLOCK_STATE =
            new ConcurrentHashMap<String, Integer>();
    /** 运行时方块 state id -> 模组方块 id（反向：破坏掉落/放置失败退还/state 名称用）。 */
    private static final Map<Integer, String> RUNTIME_BLOCK_BY_STATE =
            new ConcurrentHashMap<Integer, String>();

    /**
     * 运行时模组方块 state id → 模组方块 id（无则 null）；供 /setblock|/fill destroy 的
     * 真实方块战利品表查找（第 36 轮）与 state 名称回查。
     */
    public static String runtimeBlockIdForState(final int state) {
        final String id = RUNTIME_BLOCK_BY_STATE.get(Integer.valueOf(state));
        return id;
    }

    /**
     * 把 Java 注册表里的模组方块镜像进 C++ 运行时方块表，让世界层真的能放下它。
     *
     * <p>为什么需要：{@code native/gen/block_registry.gen.cpp} 把 1166 个原版方块冻结成编译期
     * 常量，模组方块因此世界层不可用（/setblock 放不下、客户端看不见）。运行时表补上这一段，
     * 见 docs/audits/2026-12-17-content-layer-diagnosis.md。
     *
     * <p>默认 flags 取 SOLID|DIGGABLE（不透明实心方块）—— 影子 Block 对象目前报不出真实属性，
     * 与其按模组逐个猜，不如显式用一个明确默认值。注册失败（重名/索引耗尽）不抛异常：该方块
     * 仍在 Java 注册表里，只是世界层不可用，边界文案会如实说明。
     */
    // ---- 第 34 轮：模组方块真实多变体 state / 属性 / 硬度 / 工具需求 -------------------
    private static final Map<String, Object> RUNTIME_BLOCK_VALUE = new ConcurrentHashMap<>();
    private static final Map<Integer, String> RUNTIME_STATE_PROPS = new ConcurrentHashMap<>();
    private static final Map<Integer, Map<String, String>> RUNTIME_STATE_PROP_MAP =
            new ConcurrentHashMap<>();
    private static final Map<String, Map<String, Integer>> RUNTIME_BLOCK_STATE_BY_TOKEN =
            new ConcurrentHashMap<>();
    private static final Map<String, Map<String, String>> RUNTIME_BLOCK_DEFAULT_PROPS =
            new ConcurrentHashMap<>();
    private static final Map<String, Integer> RUNTIME_BLOCK_STATE_COUNT =
            new ConcurrentHashMap<>();
    private static final Map<Integer, Float> RUNTIME_STATE_HARDNESS = new ConcurrentHashMap<>();
    private static final Map<Integer, Boolean> RUNTIME_STATE_REQUIRES_TOOL =
            new ConcurrentHashMap<>();
    private static final Map<String, String> RUNTIME_BLOCK_TOOL_TYPE =
            new ConcurrentHashMap<>();
    private static final Map<String, Integer> RUNTIME_BLOCK_TOOL_TIER =
            new ConcurrentHashMap<>();

    /** 工具类型登记（由 ModRegistrySync 从 data/<ns>/tags/block/mineable/<tool> 读取）。 */
    public static void setRuntimeBlockToolType(final String blockId, final String tool) {
        if (blockId != null && tool != null && !tool.isEmpty()) {
            RUNTIME_BLOCK_TOOL_TYPE.put(blockId, tool);
        }
    }

    /** 模组方块的正确工具类型（pickaxe/axe/shovel/hoe）；无标签返回 null。 */
    public static String runtimeBlockToolType(final String blockId) {
        return blockId == null ? null : RUNTIME_BLOCK_TOOL_TYPE.get(blockId);
    }

    /** 工具层级登记（第 48 轮：needs_stone_tool=1 / needs_iron_tool=2 / needs_diamond_tool=3）。 */
    public static void setRuntimeBlockToolTier(final String blockId, final int tier) {
        if (blockId != null && tier > 0) {
            RUNTIME_BLOCK_TOOL_TIER.put(blockId, Integer.valueOf(tier));
        }
    }

    /** 模组方块的所需工具层级（0 = 无层级要求；1 石 / 2 铁 / 3 钻石）。 */
    public static int runtimeBlockToolTier(final String blockId) {
        final Integer t = blockId == null ? null : RUNTIME_BLOCK_TOOL_TIER.get(blockId);
        return t == null ? 0 : t.intValue();
    }

    /** 运行时 state 的属性 token（"k=v,k2=v2"，按 key 排序）；未知返回 null。 */
    public static String runtimeBlockStateProps(final int state) {
        final String token = RUNTIME_STATE_PROPS.get(Integer.valueOf(state));
        if (token != null) {
            return token;
        }
        final String id = RUNTIME_BLOCK_BY_STATE.get(Integer.valueOf(state));
        if (id != null) {
            final Map<String, String> def = RUNTIME_BLOCK_DEFAULT_PROPS.get(id);
            if (def != null) {
                return tokenOf(def);
            }
        }
        return null;
    }

    /** 第 49 轮：模组方块默认 state 的属性表（副本；未知返回 null），供放置状态解析。 */
    public static Map<String, String> runtimeBlockDefaultProps(final String rawId) {
        if (rawId == null) {
            return null;
        }
        final Map<String, String> d = RUNTIME_BLOCK_DEFAULT_PROPS.get(
                rawId.toLowerCase(java.util.Locale.ROOT));
        return d == null ? null : java.util.Collections.unmodifiableMap(
                new java.util.LinkedHashMap<>(d));
    }

    /** 运行时 state 的属性表（只读）；未知返回 null。 */
    public static Map<String, String> runtimeBlockStatePropsMap(final int state) {
        final Map<String, String> props = RUNTIME_STATE_PROP_MAP.get(Integer.valueOf(state));
        if (props != null) {
            return props;
        }
        final String id = RUNTIME_BLOCK_BY_STATE.get(Integer.valueOf(state));
        if (id != null) {
            return RUNTIME_BLOCK_DEFAULT_PROPS.get(id);
        }
        return null;
    }

    /** 运行时 state 的硬度（真实 BlockState.destroySpeed）；未知返回 -1。 */
    public static float runtimeBlockStateHardness(final int state) {
        final Float h = RUNTIME_STATE_HARDNESS.get(Integer.valueOf(state));
        return h == null ? -1.0f : h.floatValue();
    }

    /** 运行时 state 是否要求正确工具才能掉落（requiresCorrectToolForDrops）；未知 false。 */
    public static boolean runtimeBlockStateRequiresTool(final int state) {
        return Boolean.TRUE.equals(RUNTIME_STATE_REQUIRES_TOOL.get(Integer.valueOf(state)));
    }

    /**
     * 模组方块 + 属性 token → 精确 state id：默认 state 属性为基准合并显式属性后查表；
     * 未知属性/未知值回退默认 state（保持既有"接受未识别属性"行为，不破坏模板放置）。
     */
    public static int runtimeBlockStateFor(final String rawId, final String propsToken) {
        if (rawId == null) {
            return 0;
        }
        final String id = rawId.toLowerCase(java.util.Locale.ROOT);
        final int def = runtimeBlockDefaultState(id);
        if (def <= 0) {
            return 0;
        }
        if (propsToken == null || propsToken.trim().isEmpty()) {
            return def;
        }
        final Map<String, Integer> byToken = RUNTIME_BLOCK_STATE_BY_TOKEN.get(id);
        final Map<String, String> defaults = RUNTIME_BLOCK_DEFAULT_PROPS.get(id);
        if (byToken == null || defaults == null) {
            return def;
        }
        final Map<String, String> merged = new java.util.TreeMap<>(defaults);
        for (final String rawPart : propsToken.split(",", -1)) {
            final String part = rawPart.trim();
            if (part.isEmpty()) {
                continue;
            }
            final int eq = part.indexOf('=');
            if (eq <= 0) {
                continue;
            }
            final String key = part.substring(0, eq).trim()
                    .toLowerCase(java.util.Locale.ROOT);
            final String value = part.substring(eq + 1).trim()
                    .toLowerCase(java.util.Locale.ROOT);
            if (!defaults.containsKey(key)) {
                return def;
            }
            merged.put(key, value);
        }
        final Integer exact = byToken.get(tokenOf(merged));
        return exact != null ? exact.intValue() : def;
    }

    private static String tokenOf(final Map<String, String> props) {
        final StringBuilder sb = new StringBuilder();
        for (final Map.Entry<String, String> e : new java.util.TreeMap<>(props).entrySet()) {
            if (sb.length() > 0) {
                sb.append(',');
            }
            sb.append(e.getKey()).append('=').append(e.getValue());
        }
        return sb.toString();
    }

    private static Object invokeNoArg(final Object target, final String... names) {
        for (final String name : names) {
            try {
                final Method m = target.getClass().getMethod(name);
                m.setAccessible(true);
                return m.invoke(target);
            } catch (final Throwable ignored) {
                // try next
            }
        }
        return null;
    }

    private static Object staticField(final Class<?> type, final String... names) {
        for (final String name : names) {
            try {
                final java.lang.reflect.Field f = type.getField(name);
                return f.get(null);
            } catch (final Throwable ignored) {
                // try next
            }
        }
        return null;
    }

    /** 第 133 轮：给 BlockState shadow 对象写入真实 stateId（无 stateId 方法的对象跳过）。 */
    private static void assignShadowStateId(final Object state, final int stateId) {
        if (state == null || stateId <= 0) {
            return;
        }
        try {
            state.getClass().getMethod("shadowStateId", int.class)
                    .invoke(state, Integer.valueOf(stateId));
        } catch (final Throwable ignored) {
            // 非载波对象（或旧树无方法）：保持既有行为。
        }
    }

    /** 第 133 轮：stateId 是否 air 语义（air / cave_air / void_air；state 0 = air）。 */
    public static boolean shadowStateIdIsAir(final int stateId) {
        if (stateId <= 0) {
            return stateId == 0;
        }
        try {
            final String s = NativeBridge.blockStateString(stateId);
            if (s == null) {
                return false;
            }
            final int bracket = s.indexOf('[');
            String name = (bracket < 0 ? s : s.substring(0, bracket)).trim()
                    .toLowerCase(java.util.Locale.ROOT);
            if (name.startsWith("minecraft:")) {
                name = name.substring("minecraft:".length());
            }
            return "air".equals(name) || "cave_air".equals(name) || "void_air".equals(name);
        } catch (final Throwable t) {
            return false;
        }
    }

    /**
     * 第 137 轮：BlockStateBase#is(TagKey) 的真实 block tag 成员判定。
     * 仅接受 minecraft:block 注册表的 TagKey（TagKey.registry()/location() 取真实 record 字段），
     * 经 NativeBridge.blockTagContains → C++ 生成表（204 tag + 5 别名 / 4494 成员）。
     * 非 block 注册表（item/entity/fluid 等）/ 数据包自定义 tag / 运行时模组方块一律 false。
     */
    public static boolean shadowBlockStateInTag(final int stateId, final Object tagObj) {
        if (stateId < 0 || tagObj == null) {
            return false;
        }
        try {
            final Object regKey = tagKeyRegistry(tagObj);
            final Object loc = tagKeyLocation(tagObj);
            if (regKey == null || loc == null) {
                return false;
            }
            final String reg = registryIdText(regKey);
            if (reg == null || !"minecraft:block".equals(reg)) {
                return false;
            }
            final String tagId = registryIdText(loc);
            if (tagId == null) {
                return false;
            }
            return NativeBridge.blockTagContains(stateId, tagId) > 0;
        } catch (final Throwable t) {
            return false;
        }
    }

    /**
     * 第 138 轮（round 100）：Items(class_1802) 种子 Item 对象 → 完整物品 id 的 identity 表。
     * 由 ShadowClassLoader 种子写入（registerShadowItem）；ItemStack.is(TagKey) 经
     * shadowItemStackInTag 查询。未登记的 Item（模组物品 / 非 Items 字段对象 / 铜类
     * WeatheringCopperItems / 新建裸 Item）返回 null → item tag 查询 false（不伪造）。
     */
    private static final java.util.Map<Object, String> SHADOW_ITEM_NAMES =
            java.util.Collections.synchronizedMap(new java.util.IdentityHashMap<Object, String>());

    /** 第 139 轮：完整物品 id → 种子 Item 对象（blockAsItem 反查；与上面 identity 表互为反向）。 */
    private static final java.util.Map<String, Object> SHADOW_ITEMS_BY_ID =
            java.util.Collections.synchronizedMap(new java.util.HashMap<String, Object>());

    /** 登记一个 Items 种子 Item 对象；fieldName 未映射（非 Item 字段/铜类）时忽略。 */
    public static void registerShadowItem(final Object item, final String fieldName) {
        if (item == null || fieldName == null) {
            return;
        }
        final String itemId = ShadowItemNames.itemForField(fieldName);
        if (itemId != null) {
            SHADOW_ITEM_NAMES.put(item, itemId);
            SHADOW_ITEMS_BY_ID.put(itemId, item);
        }
    }

    /** 种子 Item 对象 → 完整物品 id（"minecraft:oak_log"）；未登记返回 null。 */
    public static String shadowItemId(final Object item) {
        return item == null ? null : SHADOW_ITEM_NAMES.get(item);
    }

    /**
     * 第 138 轮（round 100）：shadow 侧回退入口（ShadowItemTags.isStack 调用）。
     * 真实 intermediary 树中 ItemStack.is(TagKey) 由 RealShadowSemantics.rewriteItemStack
     * 改写到 {@link #itemStackIsTag}（同样查真实表）；本方法供非真实树/回退与直接调用。
     * 取 stack.getItem() 的种子 Item 对象 → identity 表得物品 id → 仅接受 minecraft:item
     * 注册表 TagKey → NativeBridge.itemTagContains → C++ item_tags_data（198 tag + 22 别名）。
     * 方块/附魔等其它注册表 TagKey、未知 tag、未映射物品一律 false。
     */
    public static boolean shadowItemStackInTag(final Object stack, final Object tagObj) {
        if (stack == null || tagObj == null) {
            return false;
        }
        try {
            final Object item;
            try {
                item = stack.getClass().getMethod("method_7909").invoke(stack);
            } catch (final Throwable t) {
                return false;
            }
            final String itemId = shadowItemId(item);
            if (itemId == null) {
                return false;
            }
            final Object regKey = tagKeyRegistry(tagObj);
            final Object loc = tagKeyLocation(tagObj);
            if (regKey == null || loc == null) {
                return false;
            }
            final String reg = registryIdText(regKey);
            if (reg == null || !"minecraft:item".equals(reg)) {
                return false;
            }
            final String tagId = registryIdText(loc);
            if (tagId == null) {
                return false;
            }
            return NativeBridge.itemTagContains(itemId, tagId) > 0;
        } catch (final Throwable t) {
            return false;
        }
    }

    /** 第 133 轮：BlockState 的实心碰撞/支撑模型（registry 标志 SOLID 且非 TRANSPARENT）。 */
    public static boolean shadowStateSupportFull(final Object state) {
        if (state == null) {
            return false;
        }
        try {
            final Object id = state.getClass().getMethod("shadowStateId").invoke(state);
            if (!(id instanceof Number)) {
                return false;
            }
            return NativeBridge.stateSupportFull(((Number) id).intValue()) != 0;
        } catch (final Throwable t) {
            return false;
        }
    }

    /**
     * 第 133 轮：shadow BlockState 的 (blockIndex, 属性值表) → C++ 真实 stateId。
     * 生成表方块（< regBlockCount）走 C++ mc_reg_state_of（按 blocks.json 属性声明顺序精确编码）；
     * 运行时模组方块（>= regBlockCount）走既有 token 表 runtimeBlockStateFor（mirror 阶段登记）。
     * 解析失败返回 -1（不伪造 state）；属性名/值取自 Property.method_11899/method_11901 规范文本。
     */
    public static int resolveShadowBlockStateId(final int blockIndex, final Object valuesObj) {
        return resolveShadowBlockStateId(blockIndex, valuesObj, -1);
    }

    public static int resolveShadowBlockStateId(final int blockIndex, final Object valuesObj,
                                                final int baseStateId) {
        final Map<String, String> props = new java.util.TreeMap<>();
        if (valuesObj instanceof Map) {
            for (final Object entryObj : ((Map<?, ?>) valuesObj).entrySet()) {
                final Map.Entry<?, ?> entry = (Map.Entry<?, ?>) entryObj;
                final Object prop = entry.getKey();
                final Object val = entry.getValue();
                if (prop == null) {
                    continue;
                }
                String name = null;
                try {
                    name = String.valueOf(prop.getClass().getMethod("method_11899").invoke(prop));
                } catch (final Throwable ignored) {
                    // fall through
                }
                if (name == null || name.isEmpty() || "null".equals(name)) {
                    continue;
                }
                String text = null;
                try {
                    text = String.valueOf(prop.getClass()
                            .getMethod("method_11901", Comparable.class)
                            .invoke(prop, (Comparable<?>) val));
                } catch (final Throwable ignored) {
                    text = String.valueOf(val);
                }
                props.put(name.toLowerCase(java.util.Locale.ROOT),
                        (text == null ? "" : text).toLowerCase(java.util.Locale.ROOT));
            }
        }
        try {
            final String[] keys = props.keySet().toArray(new String[0]);
            final String[] vals = props.values().toArray(new String[0]);
            // 生成表方块：以 baseStateId 的真实默认位为基线增量合并（缺省属性取真实默认位）；
            // 无 base 时从该方块真实默认态出发。运行时模组方块由 C++ 返回 0 后走 token 表。
            final int merged = NativeBridge.regStateMerge(baseStateId, blockIndex, keys, vals);
            if (merged > 0) {
                return merged;
            }
            if (blockIndex <= 0) {
                return -1;
            }
            String id = null;
            for (final Map.Entry<String, Integer> e : RUNTIME_BLOCK_INDEX.entrySet()) {
                if (e.getValue() != null && e.getValue().intValue() == blockIndex) {
                    id = e.getKey();
                    break;
                }
            }
            if (id == null) {
                return -1;
            }
            final int state = runtimeBlockStateFor(id, tokenOf(props));
            return state > 0 ? state : -1;
        } catch (final Throwable t) {
            return -1;
        }
    }

    /** 真实 BlockState → 属性表（Property name -> value name；排序）。 */
    private static Map<String, String> statePropsOf(final Object state) {
        final Map<String, String> out = new java.util.TreeMap<>();
        if (state == null) {
            return out;
        }
        Object values = invokeNoArg(state, "method_11656");
        if (!(values instanceof Map)) {
            values = staticField(state.getClass(), "field_24738");
        }
        if (!(values instanceof Map)) {
            return out;
        }
        for (final Object entryObj : ((Map<?, ?>) values).entrySet()) {
            final Map.Entry<?, ?> entry = (Map.Entry<?, ?>) entryObj;
            final Object prop = entry.getKey();
            final Object val = entry.getValue();
            String name = null;
            try {
                name = String.valueOf(prop.getClass().getMethod("method_11899").invoke(prop));
            } catch (final Throwable ignored) {
                // fall through
            }
            if (name == null || name.isEmpty() || "null".equals(name)) {
                continue;
            }
            String text = null;
            try {
                final Method m = prop.getClass().getMethod("method_11901", Comparable.class);
                text = String.valueOf(m.invoke(prop, val));
            } catch (final Throwable ignored) {
                text = String.valueOf(val).toLowerCase(java.util.Locale.ROOT);
            }
            out.put(name.toLowerCase(java.util.Locale.ROOT),
                    text == null ? "" : text.toLowerCase(java.util.Locale.ROOT));
        }
        return out;
    }

    private static float stateHardnessOf(final Object state) {
        final Object v = staticField(state.getClass(), "field_23172");
        if (v instanceof Number) {
            return ((Number) v).floatValue();
        }
        final Object fromMethod = invokeNoArg(state, "method_26214");
        return fromMethod instanceof Number ? ((Number) fromMethod).floatValue() : 1.0f;
    }

    private static boolean stateRequiresToolOf(final Object state) {
        final Object v = staticField(state.getClass(), "field_25184");
        if (v instanceof Boolean) {
            return ((Boolean) v).booleanValue();
        }
        final Object fromMethod = invokeNoArg(state, "method_29291");
        return fromMethod instanceof Boolean && ((Boolean) fromMethod).booleanValue();
    }

    private static int stateLightOf(final Object state) {
        final Object v = staticField(state.getClass(), "field_23167");
        return v instanceof Number ? ((Number) v).intValue() : 0;
    }

    private static void registerRuntimeState(final String blockId, final int stateId,
                                             final Map<String, String> props,
                                             final Object stateObj) {
        // 变体 state 同样映射回模组方块 id（isAir / 破坏掉落查表 / if block 任意变体匹配用）。
        RUNTIME_BLOCK_BY_STATE.put(Integer.valueOf(stateId), blockId);
        RUNTIME_STATE_PROPS.put(Integer.valueOf(stateId), tokenOf(props));
        RUNTIME_STATE_PROP_MAP.put(Integer.valueOf(stateId),
                java.util.Collections.unmodifiableMap(new java.util.LinkedHashMap<>(props)));
        RUNTIME_BLOCK_STATE_BY_TOKEN
                .computeIfAbsent(blockId, k -> new ConcurrentHashMap<String, Integer>())
                .putIfAbsent(tokenOf(props), Integer.valueOf(stateId));
        RUNTIME_STATE_HARDNESS.put(Integer.valueOf(stateId),
                Float.valueOf(stateHardnessOf(stateObj)));
        RUNTIME_STATE_REQUIRES_TOOL.put(Integer.valueOf(stateId),
                Boolean.valueOf(stateRequiresToolOf(stateObj)));
    }

    private static void mirrorBlockToWorldLayer(final String id, final Object value) {
        if (id == null || !id.contains(":")) {
            return;  // 运行时表只接受带命名空间的完整 id
        }
        if (value != null) {
            RUNTIME_BLOCK_VALUE.put(id, value);
        }
        try {
            final int flags = 0x2 | 0x4;  // MC_REG_FLAG_SOLID | MC_REG_FLAG_DIGGABLE
            int light = 0;
            try {
                if (value != null) {
                    final Object def = invokeNoArg(value, "getField_10646", "method_9564");
                    if (def != null) {
                        light = Math.max(0, Math.min(15, stateLightOf(def)));
                    }
                }
            } catch (final Throwable ignored) {
                light = 0;
            }
            final int index = NativeBridge.regRegisterRuntimeBlock(id, flags, light, 0);
            if (index > 0) {
                RUNTIME_BLOCK_INDEX.put(id, Integer.valueOf(index));
                try {
                    final int state = NativeBridge.regRuntimeDefaultState(index);
                    if (state > 0) {
                        RUNTIME_BLOCK_STATE.put(id, Integer.valueOf(state));
                        RUNTIME_BLOCK_BY_STATE.put(Integer.valueOf(state), id);
                    }
                } catch (Throwable ignored) {
                    // 旧宿主未绑定状态查询：仅缺少 state 映射，worldBoundary 仍如实反映。
                }
            }
        } catch (Throwable t) {
            // 桥不可用（无 native / 早期启动阶段）时静默跳过：这不是错误，只是世界层不可用，
            // worldBoundary() 会如实反映。
        }
    }

    /**
     * 第 34 轮：为已镜像的模组方块登记真实多变体 state（属性组合 → 独立 15-bit state id）。
     * 第 47 轮：每方块额外变体上限 15 → 79（含默认共 80 state，覆盖楼梯 80 / 门 64 / 活板门 64 等）；
     * 运行时 state 空间 29671..32767（3097 槽），全局不足时由 native 截断，未分配组合回退默认 state。
     * big-globe 106 方块中 39 个多状态块共需 735 额外 state（原上限 15 时仅 347，楼梯 16/80）。
     */
    public static synchronized void mirrorBlockStatesIntoWorldLayer() {
        int withVariants = 0;
        int extraStates = 0;
        final StringBuilder variantSummary = new StringBuilder();
        final StringBuilder propsSummary = new StringBuilder();
        final boolean diag = System.getenv("MCCHAJIAN_BLOCK_STATES_DIAG") != null;
        for (final Map.Entry<String, Object> e : RUNTIME_BLOCK_VALUE.entrySet()) {
            final String id = e.getKey();
            final Object block = e.getValue();
            final int index = runtimeBlockIndex(id);
            if (index <= 0 || block == null) {
                continue;
            }
            try {
                // B3：先取 StateDefinition（method_9595 会触发 shadow 方块子类的属性表补建 +
                // 默认 state 设置），再取 defaultBlockState；旧顺序先读 getField_10646 对
                // 未初始化默认态的 shadow 子类直接返回 null → 整块被跳过（永远 1 state）。
                Object stateDef = invokeNoArg(block, "method_9595");
                if (stateDef == null) stateDef = invokeNoArg(block, "getField_10647");
                Object def = invokeNoArg(block, "method_9564");
                if (def == null) def = invokeNoArg(block, "getField_10646");
                if (def == null || stateDef == null) {
                    if (diag) {
                        System.out.println("[block-states] " + id + " SKIP cls=" + block.getClass().getName()
                                + " def=" + (def != null) + " stateDef=" + (stateDef != null));
                    }
                    continue;
                }
                final Map<String, String> defProps = statePropsOf(def);
                final int defState = NativeBridge.regRuntimeDefaultState(index);
                if (defState <= 0) {
                    continue;
                }
                RUNTIME_BLOCK_DEFAULT_PROPS.put(id, java.util.Collections.unmodifiableMap(defProps));
                RUNTIME_BLOCK_STATE_COUNT.put(id, Integer.valueOf(1));
                registerRuntimeState(id, defState, defProps, def);
                assignShadowStateId(def, defState);
                if (!defProps.isEmpty() && propsSummary.length() < 700) {
                    if (propsSummary.length() > 0) {
                        propsSummary.append("; ");
                    }
                    propsSummary.append(id).append("[").append(tokenOf(defProps)).append("]");
                }
                final Object possibleObj = invokeNoArg(stateDef, "method_11662");
                if (!(possibleObj instanceof List)) {
                    if (diag) {
                        System.out.println("[block-states] " + id + " NO-STATES cls=" + block.getClass().getName()
                                + " stateDefClass=" + stateDef.getClass().getName() + " props=" + defProps.size());
                    }
                    continue;
                }
                final List<?> possible = (List<?>) possibleObj;
                final int want = Math.min(Math.max(0, possible.size() - 1), 79);
                if (diag && want <= 0) {
                    System.out.println("[block-states] " + id + " ONE-STATE cls=" + block.getClass().getName()
                            + " props=" + defProps.size() + " default=[" + tokenOf(defProps) + "]"
                            + " hardness=" + stateHardnessOf(def)
                            + " requires_tool=" + stateRequiresToolOf(def)
                            + " tool=" + RUNTIME_BLOCK_TOOL_TYPE.get(id));
                }
                if (want <= 0) {
                    continue;
                }
                final int packed = NativeBridge.regExtendRuntimeBlockStates(index, want);
                final int first = packed & 0xFFFF;
                final int alloc = (packed >>> 16) & 0xFFFF;
                if (first <= 0 || alloc <= 0) {
                    continue;
                }
                int assigned = 0;
                for (final Object st : possible) {
                    if (assigned >= alloc) {
                        break;
                    }
                    if (st == def) {
                        continue;
                    }
                    final Map<String, String> props = statePropsOf(st);
                    if (props.equals(defProps)) {
                        continue;  // 与默认 state 属性相同（不应出现）：不重复分配
                    }
                    registerRuntimeState(id, first + assigned, props, st);
                    assignShadowStateId(st, first + assigned);
                    assigned++;
                }
                RUNTIME_BLOCK_STATE_COUNT.put(id, Integer.valueOf(1 + assigned));
                if (assigned > 0) {
                    withVariants++;
                    extraStates += assigned;
                    if (variantSummary.length() < 500) {
                        if (variantSummary.length() > 0) {
                            variantSummary.append("; ");
                        }
                        variantSummary.append(id).append(":").append(1 + assigned)
                                .append("/").append(possible.size());
                    }
                }
                if (diag) {
                    System.out.println("[block-states] " + id + " states=" + (1 + assigned)
                            + "/" + possible.size() + " default=[" + tokenOf(defProps) + "]"
                            + " hardness=" + stateHardnessOf(def)
                            + " requires_tool=" + stateRequiresToolOf(def)
                            + " light=" + stateLightOf(def)
                            + " tool=" + RUNTIME_BLOCK_TOOL_TYPE.get(id));
                }
            } catch (final Throwable t) {
                // 单方块属性反射失败：保留默认 state（不阻断后续方块）。
                if (diag) {
                    System.out.println("[block-states] " + id + " mirror failed: " + t);
                }
            }
        }
        System.out.println("[block-states] mirrored blocks=" + RUNTIME_BLOCK_VALUE.size()
                + " with_variants=" + withVariants + " extra_states=" + extraStates
                + (variantSummary.length() > 0 ? " variants=[" + variantSummary + "]" : "")
                + (propsSummary.length() > 0 ? " props=[" + propsSummary + "]" : ""));
    }

    /**
     * 该注册表是否是<b>动态</b>注册表（config 阶段由服务端下发条目、客户端现建）。
     *
     * <p>只有动态注册表能运行时追加：静态注册表（block/item/entity_type/...）的 id 空间是
     * 客户端 core pack 决定的，服务端加条目客户端也不认。这是协议约束，不是实现选择。
     */
    private static boolean isDynamicRegistry(final String registryId) {
        // registryId 可能是裸路径（"worldgen/biome"）也可能是完整 id：统一归一化后再比。
        final String id = registryId == null ? ""
                : (registryId.contains(":") ? registryId : "minecraft:" + registryId);
        // 1.21.11 RegistrySynchronization 的 23 个同步动态注册表（第 32 轮补全其余）：
        // 运行时 Registry.register 写进这些注册表的条目可追加进 config Registry Data。
        switch (id) {
            case "minecraft:worldgen/biome":
            case "minecraft:dimension_type":
            case "minecraft:damage_type":
            case "minecraft:trim_material":
            case "minecraft:trim_pattern":
            case "minecraft:worldgen/noise":
            case "minecraft:worldgen/density_function":
            case "minecraft:chat_type":
            case "minecraft:wolf_variant":
            case "minecraft:wolf_sound_variant":
            case "minecraft:pig_variant":
            case "minecraft:frog_variant":
            case "minecraft:cat_variant":
            case "minecraft:cow_variant":
            case "minecraft:chicken_variant":
            case "minecraft:zombie_nautilus_variant":
            case "minecraft:painting_variant":
            case "minecraft:banner_pattern":
            case "minecraft:enchantment":
            case "minecraft:jukebox_song":
            case "minecraft:instrument":
            case "minecraft:test_environment":
            case "minecraft:test_instance":
            case "minecraft:dialog":
            case "minecraft:timeline":
                return true;
            default:
                return false;
        }
    }

    /** 已追加进 config Registry Data 的动态注册表条目：registry -> 已追加条数。 */
    private static final Map<String, Integer> RUNTIME_REGISTRY_ENTRIES =
            new ConcurrentHashMap<String, Integer>();

    /**
     * 把模组登记的动态注册表条目追加进 config Registry Data。
     *
     * <p>为什么可行：biome / dimension_type 这类注册表由服务端在 config 阶段下发，客户端按收到
     * 的条目现建；追加后客户端就认识它们了。这与静态注册表不同，后者客户端只认 core pack。
     *
     * <p>失败（重复/桥不可用）静默跳过：条目仍在 Java 注册表里，只是客户端看不到。
     */
    private static void mirrorDynamicEntryToWire(final String registryId, final String entryId) {
        if (registryId == null || entryId == null || !entryId.contains(":")) {
            return;
        }
        try {
            if (NativeBridge.regAddRuntimeRegistryEntry(registryId, entryId) == 1) {
                final Integer prev = RUNTIME_REGISTRY_ENTRIES.get(registryId);
                RUNTIME_REGISTRY_ENTRIES.put(registryId,
                        Integer.valueOf(prev == null ? 1 : prev.intValue() + 1));
            }
        } catch (Throwable t) {
            // 桥不可用时跳过：worldBoundary() 会如实反映。
        }
    }

    /** 已追加进 config Registry Data 的条目总数（自检/日志用）。 */
    public static int runtimeRegistryEntryCount() {
        int total = 0;
        for (final Integer n : RUNTIME_REGISTRY_ENTRIES.values()) {
            total += n.intValue();
        }
        return total;
    }

    /** 该 id 是否已进入 C++ 运行时方块表；是则返回分配的 block_index，否则 -1。 */
    public static int runtimeBlockIndex(final String id) {
        if (id == null) {
            return -1;
        }
        final Integer index = RUNTIME_BLOCK_INDEX.get(id);
        return index == null ? -1 : index.intValue();
    }

    /** 已镜像进 C++ 运行时方块表的方块数（用于自检/日志）。 */
    public static int runtimeBlockCount() {
        return RUNTIME_BLOCK_INDEX.size();
    }

    /** 模组方块的 default state（运行时方块表，29671..32767）；未镜像/未知返回 0。 */
    public static int runtimeBlockDefaultState(final String id) {
        if (id == null) {
            return 0;
        }
        final Integer state = RUNTIME_BLOCK_STATE.get(id);
        if (state != null) {
            return state.intValue();
        }
        final Integer index = RUNTIME_BLOCK_INDEX.get(id);
        if (index == null || index.intValue() <= 0) {
            return 0;
        }
        try {
            return NativeBridge.regRuntimeDefaultState(index.intValue());
        } catch (Throwable t) {
            return 0;
        }
    }

    /** 运行时方块 state -> 模组方块 id；不是运行时 state 返回 null。 */
    public static String runtimeBlockIdOfState(final int state) {
        return RUNTIME_BLOCK_BY_STATE.get(Integer.valueOf(state));
    }

    /** Java 实体类型 -> C++ 运行时生物类型表：id -> 分配的 network entity_type id（失败不登记）。 */
    private static final Map<String, Integer> RUNTIME_ENTITY_TYPE_ID =
            new ConcurrentHashMap<String, Integer>();

    /**
     * 把 Java 注册表里的模组实体类型镜像进 C++ 生物子系统的运行时类型表，让 {@code /summon}
     * 真的生成它（与运行时方块表 / 运行时物品 id 同构）。
     *
     * <p>第 33 轮：从真实 {@code EntityType} 读取碰撞箱（{@code field_18070} EntityDimensions →
     * {@code comp_2185} 宽 / {@code comp_2186} 高）与 {@code MobCategory}（{@code field_6094} →
     * {@code method_6133()} 名称；{@code "monster"} 视为敌对（AI 追击/近战），其余被动。
     * 第 51 轮：最大血量/攻击伤害在模组初始化完成后由 {@link #mirrorEntityAttributesIntoWorldLayer}
     * 从 Fabric API 的 {@code DefaultAttributes} 注册表读取并回填（注册实体类型时属性往往尚未登记，
     * 所以这里先按 20 HP/3.0 登记，收尾再 set attributes）；无模组自定义 AI 目标/装备/交易/繁殖。
     * network id 从原版 157 个实体类型之后分配。
     */
    private static final Map<String, float[]> RUNTIME_ENTITY_ATTRS =
            new ConcurrentHashMap<String, float[]>();
    private static final Map<String, String> RUNTIME_ENTITY_HITBOX =
            new ConcurrentHashMap<String, String>();

    private static void mirrorEntityTypeToWorldLayer(final String id, final Object value) {
        if (id == null || !id.contains(":")) {
            return;
        }
        float width = 0.6f;
        float height = 1.8f;
        int hostile = 0;
        try {
            if (value != null) {
                final Object dims = value.getClass().getMethod("getField_18070").invoke(value);
                if (dims != null) {
                    final float w = ((Number) dims.getClass().getMethod("getComp_2185")
                            .invoke(dims)).floatValue();
                    final float h = ((Number) dims.getClass().getMethod("getComp_2186")
                            .invoke(dims)).floatValue();
                    if (w > 0.05f && w < 16.0f) {
                        width = w;
                    }
                    if (h > 0.05f && h < 16.0f) {
                        height = h;
                    }
                }
                final Object cat = value.getClass().getMethod("getField_6094").invoke(value);
                if (cat != null) {
                    final String name = String.valueOf(cat.getClass()
                            .getMethod("method_6133").invoke(cat));
                    if ("monster".equals(name)) {
                        hostile = 1;
                    }
                }
            }
        } catch (Throwable t) {
            // 影子对象布局异常：保持默认值（明确记录在日志边界里，不编造真实数值）
        }
        try {
            final int netId = NativeBridge.regRegisterRuntimeMobType(id, width, height, 20.0f,
                    hostile);
            if (netId > 0) {
                RUNTIME_ENTITY_TYPE_ID.put(id, Integer.valueOf(netId));
                RUNTIME_ENTITY_HITBOX.put(id, String.format(java.util.Locale.ROOT,
                        "%.2fx%.2f", width, height));
            }
        } catch (Throwable t) {
            // 桥不可用时跳过：worldBoundary() 会如实反映。
        }
    }

    /**
     * 第 51 轮：模组实体真实属性（Fabric {@code FabricDefaultAttributeRegistry.register} 写入
     * {@code DefaultAttributes} 静态注册表）。在模组全部 initialize 完成后调用（此时属性注册
     * 才完整；实体类型注册时属性通常还没登记）：
     *   - 读 {@code net.minecraft.class_5135.method_26873(EntityType)} → AttributeSupplier；
     *   - 遍历 supplier 的 {@code field_23713}（holder → AttributeInstance），按属性描述 id
     *     （{@code attribute.name.max_health} / {@code attack_damage} / {@code movement_speed}）
     *     取 AttributeInstance 的 base value（{@code field_23704}）；
     *   - max_health / attack_damage 经 {@code NativeBridge.regRegisterRuntimeMobAttributes}
     *     回填 C++ 运行时生物类型表（真实 /summon 血量、近战伤害）；movement_speed 仅记录日志
     *     （native 追击速度仍为固定常量，边界如实注明）。
     */
    public static void mirrorEntityAttributesIntoWorldLayer() {
        final Map<String, ContentEntry> entities = contentByRegistry("minecraft:entity_type");
        if (entities.isEmpty()) {
            return;
        }
        int total = 0;
        int updated = 0;
        final java.util.List<String> samples = new java.util.ArrayList<String>();
        for (final Map.Entry<String, ContentEntry> e : entities.entrySet()) {
            final String id = e.getKey();
            if (id == null || id.startsWith("minecraft:") || e.getValue() == null
                    || e.getValue().value == null) {
                continue;
            }
            ++total;
            final Object value = e.getValue().value;
            final float[] attrs;
            try {
                attrs = readDefaultAttributes(value);
            } catch (Throwable t) {
                samples.add(id + ":read-failed:" + t.getClass().getSimpleName());
                continue;
            }
            if (attrs == null) {
                continue;
            }
            try {
                final int rc = NativeBridge.regRegisterRuntimeMobAttributes(id, attrs[0], attrs[1]);
                if (rc > 0) {
                    RUNTIME_ENTITY_ATTRS.put(id, attrs);
                    ++updated;
                    if (samples.size() < 12) {
                        samples.add(id + ":hp=" + attrs[0] + ",atk=" + attrs[1]
                                + ",spd=" + attrs[2]);
                    }
                }
            } catch (Throwable t) {
                samples.add(id + ":native-failed:" + t.getClass().getSimpleName());
            }
        }
        System.out.println("[mod] entity attributes mirrored entities=" + total
                + " updated=" + updated + " samples=" + samples);
    }

    /** 读 Fabric DefaultAttributes 注册表：返回 {max_health, attack_damage, movement_speed}；无条目返回 null。 */
    private static float[] readDefaultAttributes(final Object entityType) throws Exception {
        final ClassLoader loader = entityType.getClass().getClassLoader();
        final Class<?> entityTypeClass = Class.forName("net.minecraft.class_1299", false, loader);
        final Class<?> defaultAttributes = Class.forName("net.minecraft.class_5135", false, loader);
        final java.lang.reflect.Method lookup = defaultAttributes.getMethod("method_26873",
                entityTypeClass);
        final Object supplier = lookup.invoke(null, entityType);
        if (supplier == null) {
            return null;
        }
        final Object rawMap = supplier.getClass().getField("field_23713").get(supplier);
        if (!(rawMap instanceof Map<?, ?>)) {
            return null;
        }
        float maxHealth = 20.0f;
        float attackDamage = 3.0f;
        float movementSpeed = 0.25f;
        boolean found = false;
        for (final Map.Entry<?, ?> entry : ((Map<?, ?>) rawMap).entrySet()) {
            final Object holder = entry.getKey();
            final Object instance = entry.getValue();
            if (holder == null || instance == null) {
                continue;
            }
            String desc = "";
            try {
                final Object attribute = holder.getClass().getMethod("comp_349").invoke(holder);
                if (attribute != null) {
                    final Object field = attribute.getClass().getField("field_23699").get(attribute);
                    if (field != null) {
                        desc = String.valueOf(field);
                    }
                }
            } catch (Throwable ignored) {
                // 退化为 holder.method_55840()（注册表 id）
            }
            if (desc.isEmpty()) {
                try {
                    desc = String.valueOf(holder.getClass().getMethod("method_55840").invoke(holder));
                } catch (Throwable ignored) {
                    continue;
                }
            }
            double base;
            try {
                base = instance.getClass().getField("field_23704").getDouble(instance);
            } catch (Throwable t) {
                continue;
            }
            if (desc.endsWith("max_health")) {
                if (base >= 1.0 && base <= 1024.0) {
                    maxHealth = (float) base;
                    found = true;
                }
            } else if (desc.endsWith("attack_damage")) {
                if (base >= 0.0 && base <= 2048.0) {
                    attackDamage = (float) base;
                    found = true;
                }
            } else if (desc.endsWith("movement_speed")) {
                if (base > 0.0 && base <= 10.0) {
                    movementSpeed = (float) base;
                    found = true;
                }
            }
        }
        return found ? new float[] {maxHealth, attackDamage, movementSpeed} : null;
    }

    /** 该模组实体类型已镜像进 C++ 运行时生物类型表的 network id；未镜像返回 -1。 */
    public static int runtimeEntityTypeId(final String id) {
        if (id == null) {
            return -1;
        }
        final Integer idValue = RUNTIME_ENTITY_TYPE_ID.get(id);
        return idValue == null ? -1 : idValue.intValue();
    }

    /** 已镜像进运行时生物类型表的模组实体类型数（自检/日志用）。 */
    public static int runtimeEntityTypeCount() {
        return RUNTIME_ENTITY_TYPE_ID.size();
    }

    /** 已登记的全部模组/运行时内容（按登记顺序）。 */
    public static java.util.List<ContentEntry> contentEntries() {
        return new java.util.ArrayList<ContentEntry>(CONTENT);
    }

    /** 某注册表 id 下已登记的内容（id 字典序）。 */
    public static Map<String, ContentEntry> contentByRegistry(final String registryId) {
        final Map<String, ContentEntry> byId = CONTENT_BY_REGISTRY.get(registryId);
        return byId == null ? Collections.<String, ContentEntry>emptyMap()
                : Collections.unmodifiableMap(new java.util.TreeMap<String, ContentEntry>(byId));
    }

    /** 按语义类别列出已登记内容（block/item/sound_event/...）。 */
    public static java.util.List<ContentEntry> contentByKind(final String kind) {
        final java.util.List<ContentEntry> out = new java.util.ArrayList<ContentEntry>();
        for (ContentEntry e : CONTENT) {
            if (kind == null || kind.equals(e.kind)) {
                out.add(e);
            }
        }
        return out;
    }

    /** 按 ns:path 在任一注册表中查找（返回首条或 null）。 */
    public static ContentEntry contentFind(final String id) {
        if (id == null) {
            return null;
        }
        final String norm = id.indexOf(':') >= 0 ? id : "minecraft:" + id;
        for (ContentEntry e : CONTENT) {
            if (e.id.equals(norm)) {
                return e;
            }
        }
        return null;
    }

    /** 某注册表某 id 的内容（无则 null）。 */
    public static ContentEntry contentFind(final String registryId, final String id) {
        final Map<String, ContentEntry> byId = CONTENT_BY_REGISTRY.get(registryId);
        if (byId == null || id == null) {
            return null;
        }
        final String norm = id.indexOf(':') >= 0 ? id : "minecraft:" + id;
        return byId.get(norm);
    }

    /** 内容登记摘要行（ModLoader 证据输出用）。 */
    public static String contentSummary() {
        final Map<String, Integer> counts = new java.util.TreeMap<String, Integer>();
        for (ContentEntry e : CONTENT) {
            counts.merge(e.kind, 1, Integer::sum);
        }
        final StringBuilder sb = new StringBuilder();
        sb.append("total=").append(CONTENT.size());
        for (Map.Entry<String, Integer> e : counts.entrySet()) {
            sb.append(' ').append(e.getKey()).append('=').append(e.getValue());
        }
        // 世界层/线缆的真实进展：让日志能区分「Java 注册了」和「真的进了 C++/线缆」。
        final int rtBlocks = runtimeBlockCount();
        final int rtEntries = runtimeRegistryEntryCount();
        if (rtBlocks > 0 || rtEntries > 0) {
            sb.append(" | runtime-block=").append(rtBlocks)
              .append(" runtime-registry-entry=").append(rtEntries);
        }
        return sb.toString();
    }

    /** `/mod-content` 文本输出：真实列出 Java 注册表里的模组内容与明确的世界层边界。 */
    public static java.util.List<String> contentReportLines(final String kindFilter) {
        final java.util.List<String> lines = new java.util.ArrayList<String>();
        lines.add("Mod content registered in Java registry (real Registry.register data):");
        final Map<String, java.util.List<ContentEntry>> byKind =
                new java.util.TreeMap<String, java.util.List<ContentEntry>>();
        for (ContentEntry e : CONTENT) {
            if (kindFilter != null && !kindFilter.isEmpty() && !kindFilter.equals(e.kind)) {
                continue;
            }
            byKind.computeIfAbsent(e.kind, k -> new java.util.ArrayList<ContentEntry>()).add(e);
        }
        if (byKind.isEmpty()) {
            lines.add("  (none" + (kindFilter == null || kindFilter.isEmpty() ? ""
                    : " for kind '" + kindFilter + "'") + ")");
            return lines;
        }
        for (Map.Entry<String, java.util.List<ContentEntry>> group : byKind.entrySet()) {
            final java.util.List<ContentEntry> entries = group.getValue();
            lines.add("  " + group.getKey() + " (" + entries.size() + "):");
            int shown = 0;
            for (ContentEntry e : entries) {
                if (shown >= 24) {
                    lines.add("    ... " + (entries.size() - shown) + " more");
                    break;
                }
                lines.add("    " + e.id + " [" + e.registryId + "] " + e.worldBoundary());
                shown++;
            }
        }
        final java.util.List<ContentEntry> tags = TAGS_BY_REGISTRY.get("tags");
        int tagCount = 0;
        for (java.util.List<ContentEntry> list : TAGS_BY_REGISTRY.values()) {
            tagCount += list.size();
        }
        lines.add("  tags (TagKey.create): " + tagCount
                + " (block membership now real via native block_tags table (204 block tags);"
                + " item/entity/fluid/game_event groups not modeled)");
        return lines;
    }

    /** 清空内容索引（测试/重启用；真实运行时一次进程只装载一次）。 */
    public static void resetContent() {
        CONTENT.clear();
        CONTENT_BY_REGISTRY.clear();
        TAGS_BY_REGISTRY.clear();
        CONTENT_SEQ.set(0L);
        ITEM_PROPERTIES.clear();
        BLOCK_PROPERTIES.clear();
        BLOCK_ITEM.clear();
        ITEM_BLOCK.clear();
        HOLDER_KEY.clear();
        HOLDER_VALUE.clear();
        STACK_TAGS.clear();
        STACK_ITEM.clear();
        STACK_COUNT.clear();
        COMMAND_SOURCES.clear();
        COMMAND_SETS.clear();
        STACK_PERMISSION_SETS.clear();
        PERMISSION_CHECKS.clear();
        PLAYER_SENDERS.clear();
        COMMAND_POS.clear();
        REGISTERED_MOD_COMMANDS.clear();
    }

    // ---------------------------------------------------------------------
    // 9.1 Holder（class_6880 / Direct / Reference）真实语义
    // ---------------------------------------------------------------------

    /** 创建 Holder.Reference 真实对象并绑定 key/value（key 可为 null）。 */
    public static Object newHolderReference(final Object key, final Object value) {
        try {
            final Class<?> cls = shadowClass("net/minecraft/class_6880$class_6883");
            final Object holder = cls.getDeclaredConstructor().newInstance();
            if (key != null) {
                writePlainField(holder, "field_36452", key);
                try {
                    cls.getMethod("setField_36452", shadowClass("net/minecraft/class_5321"))
                            .invoke(holder, key);
                } catch (NoSuchMethodException ignored) {
                    cls.getField("field_36452").set(holder, key);
                }
            }
            if (value != null) {
                writePlainField(holder, "field_36453", value);
                HOLDER_VALUE.put(holder, value);
                try {
                    cls.getMethod("setField_36453", Object.class).invoke(holder, value);
                } catch (NoSuchMethodException ignored) {
                    try {
                        cls.getField("field_36453").set(holder, value);
                    } catch (NoSuchFieldException ignored2) {
                        // value kept in side map only
                    }
                }
            }
            HOLDER_KEY.put(holder, key);
            if (key != null && value != null) {
                HOLDER_VALUE.put(holder, value);
            }
            return holder;
        } catch (Throwable t) {
            throw new IllegalStateException("real-shadow: cannot create Holder.Reference: " + t, t);
        }
    }

    /** 由 value + 注册表/内容 id 构造 Holder.Reference（真实 key；未注册 value 时 key=null）。 */
    public static Object holderForValue(final Object value) {
        if (value == null) {
            return null;
        }
        for (ContentEntry e : CONTENT) {
            if (e.value == value) {
                final Object key = newResourceKey(shadowClass("net/minecraft/class_5321"),
                        "minecraft:root", e.id);
                return newHolderReference(key, value);
            }
        }
        return newHolderReference(null, value);
    }

    public static Object holderDirect(final Object value) {
        try {
            final Class<?> cls = shadowClass("net/minecraft/class_6880$class_6881");
            final Object holder = cls.getDeclaredConstructor().newInstance();
            HOLDER_VALUE.put(holder, value);
            try {
                cls.getField("comp_349").set(holder, value);
            } catch (NoSuchFieldException ignored) {
                // side map only
            }
            HOLDER_KEY.put(holder, null);
            return holder;
        } catch (Throwable t) {
            throw new IllegalStateException("real-shadow: cannot create Holder.Direct: " + t, t);
        }
    }

    public static Object holderValue(final Object holder) {
        if (holder == null) {
            return null;
        }
        final Object cached = HOLDER_VALUE.get(holder);
        if (cached != null) {
            return cached;
        }
        final Object fromField = readField(holder, "comp_349");
        if (fromField != null) {
            return fromField;
        }
        final Object fromRef = readField(holder, "field_36453");
        return fromRef;
    }

    public static Object holderKey(final Object holder) {
        if (holder == null) {
            return null;
        }
        final Object key = HOLDER_KEY.get(holder);
        if (key != null) {
            return key;
        }
        final Object fromField = readField(holder, "field_36452");
        if (fromField != null) {
            return fromField;
        }
        return readField(holder, "comp_326");
    }

    public static boolean holderIs(final Object holder, final Object other) {
        if (holder == null || other == null) {
            return false;
        }
        if (holder == other) {
            return true;
        }
        final Object key = holderKey(holder);
        if (key != null) {
            if (other.getClass().getName().endsWith("class_5321")) {
                return keyEquals(key, other);
            }
            if (other.getClass().getName().endsWith("class_2960")) {
                return keyEquals(key, other);
            }
            if (other.getClass().getName().endsWith("class_6862")) {
                return key.equals(other);
            }
            final Object otherKey = holderKey(other);
            if (otherKey != null) {
                return keyEquals(key, otherKey);
            }
        }
        return holderValue(holder) == other;
    }

    public static boolean holderIsKey(final Object holder, final Object key) {
        final Object own = holderKey(holder);
        return own != null && key != null && keyEquals(own, key);
    }

    public static boolean holderIsTag(final Object holder, final Object tag) {
        if (holder == null || tag == null) {
            return Boolean.FALSE;
        }
        return Boolean.FALSE;
    }

    private static boolean keyEquals(final Object a, final Object b) {
        if (a == null || b == null) {
            return false;
        }
        if (a == b) {
            return true;
        }
        try {
            if (a.getClass().getName().endsWith("class_5321") && b.getClass() == a.getClass()) {
                final String[] left = resourceKeyParts(a);
                return left != null && java.util.Arrays.equals(left, resourceKeyParts(b));
            }
            return registryIdText(a).equals(registryIdText(b));
        } catch (Throwable t) {
            return a.equals(b);
        }
    }

    /** Holder$Reference#isBound：value 已绑定即 true。 */
    public static boolean holderReferenceBound(final Object holder) {
        return holderValue(holder) != null;
    }

    /** Holder#getRegisteredName / key 的字符串形式（key identifier 文本或 value 描述）。 */
    public static String holderRegisteredName(final Object holder) {
        final Object key = holderKey(holder);
        if (key != null) {
            return registryIdText(key);
        }
        final Object value = holderValue(holder);
        return value == null ? "null" : String.valueOf(value);
    }

    public static Object holderUnwrapKey(final Object holder) {
        final Object key = holderKey(holder);
        return java.util.Optional.ofNullable(key);
    }

    public static int holderHash(final Object holder) {
        final Object key = holderKey(holder);
        if (key != null) {
            return key.hashCode();
        }
        final Object value = holderValue(holder);
        return value == null ? 0 : System.identityHashCode(value);
    }

    public static boolean holderEquals(final Object holder, final Object other) {
        if (holder == other) {
            return true;
        }
        if (other == null) {
            return false;
        }
        final Object key = holderKey(holder);
        final Object otherKey = holderKey(other);
        if (key != null && otherKey != null) {
            return keyEquals(key, otherKey);
        }
        return holderValue(holder) != null && holderValue(holder) == holderValue(other);
    }

    public static String holderToString(final Object holder) {
        final Object key = holderKey(holder);
        if (key != null) {
            return "Reference{" + registryIdText(key) + "}";
        }
        final Object value = holderValue(holder);
        return "Direct{" + (value == null ? "null" : value.getClass().getSimpleName()) + "}";
    }

    private static Object readField(final Object target, final String name) {
        if (target == null) {
            return null;
        }
        try {
            final java.lang.reflect.Field f = target.getClass().getField(name);
            return f.get(target);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Object callFieldGetter(final Object target, final String getter) {
        if (target == null) {
            return null;
        }
        try {
            return target.getClass().getMethod(getter).invoke(target);
        } catch (Throwable ignored) {
            return null;
        }
    }

    // ---------------------------------------------------------------------
    // 9.2 Block / Item / ItemStack 值语义
    // ---------------------------------------------------------------------

    /** {@code new Block(Properties)}：记录真实 Block.Properties（含 setId 写入的 ResourceKey）。 */
    public static void blockInit(final Object block, final Object properties) {
        if (block != null && properties != null) {
            BLOCK_PROPERTIES.put(block, properties);
        }
    }

    public static Object blockProperties(final Object block) {
        return block == null ? null : BLOCK_PROPERTIES.get(block);
    }

    /** Block 的注册 id（来自本运行时内容索引；未注册返回 null）。 */
    public static String blockId(final Object block) {
        for (ContentEntry e : CONTENT) {
            if ("block".equals(e.kind) && e.value == block) {
                return e.id;
            }
        }
        return null;
    }

    /** {@code new Item(Properties)}：记录 Properties（含 setId 的 ResourceKey）。 */
    public static void itemInit(final Object item, final Object properties) {
        if (item == null) {
            return;
        }
        if (properties != null) {
            ITEM_PROPERTIES.put(item, properties);
        }
    }

    public static Object itemProperties(final Object item) {
        return item == null ? null : ITEM_PROPERTIES.get(item);
    }

    /** Item 的注册 id（本运行时内容索引；未注册返回 null）。 */
    public static String itemId(final Object item) {
        for (ContentEntry e : CONTENT) {
            if ("item".equals(e.kind) && e.value == item) {
                return e.id;
            }
        }
        return null;
    }

    /** Item.asItem 真实语义：Item 自身即 item（BlockItem 亦为 Item）。 */
    public static Object itemAsItem(final Object item) {
        return item;
    }

    /** Item.getDefaultInstance：真实返回 new ItemStack(this)。 */
    public static Object itemDefaultInstance(final Object item) {
        try {
            final Class<?> stackCls = shadowClass("net/minecraft/class_1799");
            final Object stack = stackCls.getDeclaredConstructor().newInstance();
            itemStackInit(stack, item, 1, null);
            return stack;
        } catch (Throwable t) {
            throw new IllegalStateException("real-shadow: Item.getDefaultInstance failed: " + t, t);
        }
    }

    /** Item.builtInRegistryHolder：真实 Holder.Reference（key 来自注册表）。 */
    public static Object itemBuiltInHolder(final Object item) {
        return holderForValue(item);
    }

    /** Item 描述 id：{@code item.<ns>.<path>}（未注册且在 vanilla 表内时保持空串）。 */
    public static String itemDescriptionId(final Object item) {
        // Description id computed by the Item(Properties) ctor hook (ShadowItemBehaviour) from
        // setId/useBlockDescriptionPrefix/overrideDescription. BlockItems registered with
        // useBlockDescriptionPrefix() are "block.ns.path", not "item.ns.path" (bigglobe's
        // BigGlobeItems.register validates exactly that; Fabric's ItemGroup icons do not care).
        final Object direct = callFieldGetter(item, "getField_8014");
        if (direct instanceof String && !((String) direct).isEmpty()) {
            return (String) direct;
        }
        final String id = itemId(item);
        if (id == null) {
            return "";
        }
        final int colon = id.indexOf(':');
        final String ns = colon >= 0 ? id.substring(0, colon) : "minecraft";
        final String path = colon >= 0 ? id.substring(colon + 1) : id;
        return "item." + ns + "." + path.replace('/', '.');
    }

    /** Item.toString / 调试：{@code Item[id]} 或类名。 */
    public static String itemToString(final Object item) {
        final String id = itemId(item);
        return id != null ? "Item[" + id + "]" : item.getClass().getSimpleName() + "@"
                + Integer.toHexString(System.identityHashCode(item));
    }

    /** Item.getDefaultMaxStackSize：Properties.stacksTo 或 64。 */
    public static int itemDefaultMaxStackSize(final Object item) {
        final Object props = itemProperties(item);
        if (props != null) {
            final Object stacks = callFieldGetter(props, "getField_54118");
            if (stacks instanceof Integer) {
                return ((Integer) stacks).intValue();
            }
        }
        return 64;
    }

    /**
     * Block.asItem() 真实语义 = Item.byBlock(block) = BY_BLOCK.getOrDefault(block, Items.AIR)。
     *
     * <p>第 139 轮（round 101）：模组 BlockItem 构造经 {@code blockItemInit} 写入 {@code BLOCK_ITEM}；
     * vanilla {@code Blocks} 种子对象不是 BlockItem，按 {@code shadowBlockIndex()} → JNI
     * {@code blockItemId} → 真实 NMS block→item 表（1166 方块：1025 BlockItem + 141 air；
     * 14 个不同名别名 redstone_wire→redstone、wheat→wheat_seeds 等）解析对应 {@code Items}
     * 种子对象；无 BlockItem 的方块（wall_torch/potted_* /water/技术方块…）与表外模组方块回落
     * {@code Items.AIR}（不伪造；biomeswevegone 的 compostables 依赖 item-less 方块返回 AIR）。</p>
     */
    public static Object blockAsItem(final Object block) {
        if (block == null) {
            return null;
        }
        final Object item = BLOCK_ITEM.get(block);
        if (item != null) {
            return item;
        }
        try {
            final Object idxObj = block.getClass().getMethod("shadowBlockIndex").invoke(block);
            if (idxObj instanceof Number) {
                final int idx = ((Number) idxObj).intValue();
                if (idx >= 0) {
                    final String itemId = NativeBridge.blockItemId(idx);
                    if (itemId != null) {
                        final Object resolved = shadowItemById(itemId);
                        if (resolved != null) {
                            return resolved;
                        }
                    }
                }
            }
        } catch (Throwable ignored) {
            // fall through to AIR
        }
        return airItem();
    }

    /**
     * 第 140 轮（round 102）：播种 24 个铜类物品（3 个 WeatheringCopperItems holder × 8 组件）。
     *
     * <p>1.21.11 的 24 个铜物品不是 {@code Items} 的 Item 字段，而是 {@code WeatheringCopperItems}
     * 记录（{@code class_11708}）的 8 个 record 组件；{@code Items.COPPER_BARS/COPPER_CHAIN/
     * COPPER_LANTERN} 字段类型是 holder（种子阶段只得到无参空壳）。本方法在 {@code Items} 种子
     * 结束后按 {@link ShadowCopperItems}（NMS 探针导出的 record 组件顺序）构造 24 个 Item 壳与 3 个
     * holder：登记 identity 表（{@code blockAsItem} 经 C++ block→item 表解析到真实铜物品、item tag
     * 可判定），写入 holder 的 {@code comp_4568..comp_4575} 字段/槽，并把 holder 覆盖到
     * {@code Items} 字段（plain + setField_ 槽）。
     */
    public static void seedCopperItems(final Class<?> itemsCls) {
        if (itemsCls == null) {
            return;
        }
        try {
            final Class<?> itemCls = shadowClass("net/minecraft/class_1792");
            final Class<?> holderCls = shadowClass("net/minecraft/class_11708");
            if (itemCls == null || holderCls == null) {
                return;
            }
            final Constructor<?> itemCtor = itemCls.getDeclaredConstructor();
            final Constructor<?> holderCtor = holderCls.getConstructor(
                    itemCls, itemCls, itemCls, itemCls, itemCls, itemCls, itemCls, itemCls);
            final Method[] compSetters = new Method[8];
            for (int i = 0; i < 8; i++) {
                try {
                    compSetters[i] = holderCls.getMethod("setComp_" + (4568 + i), itemCls);
                } catch (NoSuchMethodException ignored) {
                    compSetters[i] = null;
                }
            }
            for (int h = 0; h < ShadowCopperItems.HOLDER_FIELDS.length; h++) {
                final String fieldName = ShadowCopperItems.HOLDER_FIELDS[h];
                final String[] ids = ShadowCopperItems.HOLDER_ITEMS[h];
                if (ids == null || ids.length != 8) {
                    continue;
                }
                final Object[] args = new Object[8];
                for (int i = 0; i < 8; i++) {
                    final Object item = itemCtor.newInstance();
                    SHADOW_ITEM_NAMES.put(item, ids[i]);
                    SHADOW_ITEMS_BY_ID.put(ids[i], item);
                    args[i] = item;
                }
                final Object holder = holderCtor.newInstance(args);
                // 生成构造器已写 plain comp_* 字段；Slots（getComp_*/accessor 的 native 槽）也尽量同步。
                for (int i = 0; i < 8; i++) {
                    if (compSetters[i] == null) {
                        continue;
                    }
                    try {
                        compSetters[i].invoke(holder, args[i]);
                    } catch (Throwable ignored) {
                        // standalone 无 shadow 槽时仅 plain 字段生效（curated accessor 读 plain）
                    }
                }
                try {
                    final java.lang.reflect.Field plain = itemsCls.getDeclaredField(fieldName);
                    plain.setAccessible(true);
                    plain.set(null, holder);
                } catch (Throwable ignored) {
                    // fall through to setter
                }
                try {
                    final String suffix = fieldName.startsWith("field_") ? fieldName.substring(6) : fieldName;
                    final Method setter = itemsCls.getMethod("setField_" + suffix, holderCls);
                    setter.invoke(null, holder);
                } catch (Throwable ignored) {
                    // plain only
                }
            }
        } catch (Throwable ignored) {
            // 铜类播种失败不阻断其他物品；未登记的铜物品在 blockAsItem 中仍回落 AIR
        }
    }

    /**
     * 第 140 轮（round 102）：真实 {@code Item.byBlock(Block)}（静态入口；与 {@code Block.asItem()}
     * 同语义——有 BlockItem 的方块返回其物品，否则 {@code Items.AIR}）。真实树由
     * {@code RealShadowSemantics.rewriteItem} 把 {@code Item#method_7867} 改写到本方法。
     */
    public static Object itemByBlock(final Object block) {
        if (block == null) {
            return airItem();
        }
        final Object item = blockAsItem(block);
        return item != null ? item : airItem();
    }

    /** 完整物品 id → 种子 Item 对象（identity 表反查；缺则经 Items 字段/懒加载）。 */
    private static Object shadowItemById(final String itemId) {
        if (itemId == null) {
            return null;
        }
        Object item = SHADOW_ITEMS_BY_ID.get(itemId);
        if (item != null) {
            return item;
        }
        try {
            final Class<?> itemsCls = shadowClass("net/minecraft/class_1802");
            if (itemsCls != null) {
                final String field = ShadowItemNames.fieldForItem(itemId);
                if (field != null) {
                    item = itemsCls.getField(field).get(null);
                    if (item != null) {
                        SHADOW_ITEMS_BY_ID.put(itemId, item);
                        return item;
                    }
                }
            }
        } catch (Throwable ignored) {
            // fall through to null
        }
        return null;
    }

    /** Items.AIR 种子对象（Items(class_1802).field_8162）。 */
    private static Object airItem() {
        try {
            final Object air = shadowClass("net/minecraft/class_1802").getField("field_8162").get(null);
            if (air != null) {
                return air;
            }
        } catch (Throwable ignored) {
            // fall through to null
        }
        return null;
    }

    /** BlockItem 构造：记录 block↔item 关系（真实 BlockItem 语义）。 */
    public static void blockItemInit(final Object item, final Object block,
                                     final Object properties) {
        if (item == null) {
            return;
        }
        if (properties != null) {
            ITEM_PROPERTIES.put(item, properties);
        }
        if (block != null) {
            ITEM_BLOCK.put(item, block);
            BLOCK_ITEM.put(block, item);
            try {
                item.getClass().getMethod("setField_7901", shadowClass("net/minecraft/class_2248"))
                        .invoke(item, block);
            } catch (Throwable ignored) {
                // plain field only
            }
        }
    }

    /** ItemStack 的真实状态（identity map；ItemStack 字段仍由生成类保存镜像）。 */
    private static final Map<Object, Object> STACK_ITEM =
            Collections.synchronizedMap(new java.util.IdentityHashMap<Object, Object>());
    private static final Map<Object, Integer> STACK_COUNT =
            Collections.synchronizedMap(new java.util.IdentityHashMap<Object, Integer>());

    /**
     * ItemStack 构造桥：item 参数可为 ItemLike / Holder / null(Void)；
     * count <= 0 时为空堆（item=null,count=0）。
     */
    public static void itemStackInit(final Object stack, final Object itemOrHolder,
                                     final int count, final Object extra) {
        if (stack == null) {
            return;
        }
        Object item = itemOrHolder;
        if (itemOrHolder != null && itemOrHolder.getClass().getName().contains("class_6880")) {
            item = holderValue(itemOrHolder);
        } else if (itemOrHolder != null && itemOrHolder.getClass().getName().endsWith("class_1792")) {
            item = itemOrHolder;
        } else if (itemOrHolder != null) {
            // ItemLike 实现（Block 等）：尝试 asItem
            try {
                final Object asItem = itemOrHolder.getClass().getMethod("method_8389").invoke(itemOrHolder);
                if (asItem != null) {
                    item = asItem;
                }
            } catch (Throwable ignored) {
                // not item-like: keep raw object
            }
        }
        if (item == null || count <= 0) {
            STACK_ITEM.remove(stack);
            STACK_COUNT.remove(stack);
            writeIntField(stack, "field_8031", 0);
            writeRefField(stack, "field_8038", null);
            writeRefField(stack, "field_49270", null);
            return;
        }
        STACK_ITEM.put(stack, item);
        STACK_COUNT.put(stack, Integer.valueOf(count));
        writeIntField(stack, "field_8031", count);
        writeRefField(stack, "field_8038", item);
        if (extra != null) {
            writeRefField(stack, "field_49270", extra);
        }
    }

    private static void writeIntField(final Object target, final String field, final int value) {
        try {
            target.getClass().getField(field).setInt(target, value);
        } catch (Throwable ignored) {
            // field mirror only
        }
    }

    private static void writeRefField(final Object target, final String field, final Object value) {
        try {
            target.getClass().getField(field).set(target, value);
        } catch (Throwable ignored) {
            // field mirror only
        }
    }

    private static Object stackItem(final Object stack) {
        if (stack == null) {
            return null;
        }
        final Object item = STACK_ITEM.get(stack);
        if (item != null) {
            return item;
        }
        return readField(stack, "field_8038");
    }

    private static int stackCount(final Object stack) {
        if (stack == null) {
            return 0;
        }
        final Integer n = STACK_COUNT.get(stack);
        if (n != null) {
            return n.intValue();
        }
        final Object field = readField(stack, "field_8031");
        return field instanceof Integer ? ((Integer) field).intValue() : 0;
    }

    private static void stackSetCount(final Object stack, final int count) {
        if (stack == null) {
            return;
        }
        if (count <= 0 || stackItem(stack) == null) {
            STACK_ITEM.remove(stack);
            STACK_COUNT.remove(stack);
            writeIntField(stack, "field_8031", 0);
            writeRefField(stack, "field_8038", null);
            return;
        }
        STACK_COUNT.put(stack, Integer.valueOf(count));
        writeIntField(stack, "field_8031", count);
    }

    public static Object itemStackGetItem(final Object stack) {
        return stackItem(stack);
    }

    public static int itemStackGetCount(final Object stack) {
        return stackCount(stack);
    }

    public static void itemStackSetCount(final Object stack, final int count) {
        stackSetCount(stack, count);
    }

    public static boolean itemStackIsEmpty(final Object stack) {
        return stack == null || stackCount(stack) <= 0 || stackItem(stack) == null;
    }

    public static void itemStackGrow(final Object stack, final int n) {
        if (stack == null || n <= 0 || stackItem(stack) == null) {
            return;
        }
        stackSetCount(stack, stackCount(stack) + n);
    }

    public static void itemStackShrink(final Object stack, final int n) {
        if (stack == null || n <= 0) {
            return;
        }
        stackSetCount(stack, stackCount(stack) - n);
    }

    /** ItemStack.copy：真实复制（item/count/components 复制）。 */
    public static Object itemStackCopy(final Object stack) {
        try {
            final Object copy = shadowClass("net/minecraft/class_1799")
                    .getDeclaredConstructor().newInstance();
            itemStackInit(copy, stackItem(stack), stackCount(stack), readField(stack, "field_49270"));
            final Object tags = STACK_TAGS.get(stack);
            if (tags != null) {
                STACK_TAGS.put(copy, tags);
            }
            return copy;
        } catch (Throwable t) {
            throw new IllegalStateException("real-shadow: ItemStack.copy failed: " + t, t);
        }
    }

    public static Object itemStackCopyWithCount(final Object stack, final int count) {
        final Object copy = itemStackCopy(stack);
        stackSetCount(copy, count);
        return copy;
    }

    public static Object itemStackCopyAndClear(final Object stack) {
        final Object copy = itemStackCopy(stack);
        stackSetCount(stack, 0);
        return copy;
    }

    /** ItemStack.getItemHolder：真实 Holder.Reference（key 来自注册表）。 */
    public static Object itemStackItemHolder(final Object stack) {
        final Object item = stackItem(stack);
        if (item == null) {
            return null;
        }
        return holderForValue(item);
    }

    public static boolean itemStackIsItem(final Object stack, final Object item) {
        return stackItem(stack) != null && stackItem(stack) == item;
    }

    public static boolean itemStackIsHolder(final Object stack, final Object holder) {
        final Object item = stackItem(stack);
        if (item == null || holder == null) {
            return false;
        }
        if (holder == item) {
            return true;
        }
        final Object value = holderValue(holder);
        return value == item;
    }

    public static boolean itemStackIsTag(final Object stack, final Object tag) {
        if (stack == null || tag == null) {
            return false;
        }
        final Object tags = STACK_TAGS.get(stack);
        if (tags instanceof java.util.Set && ((java.util.Set<?>) tags).contains(tag)) {
            return true;
        }
        // 第 138 轮（round 100）：真实 vanilla item tag 成员（198 core item tag + 22 个
        // ItemTags 字段名别名，C++ item_tags_data）。空堆叠 getItem()=AIR → 非成员；
        // Items 种子对象经 identity 表（ShadowItemNames）得完整物品 id；仅 minecraft:item
        // 注册表查询；未知 tag / 未映射物品（模组/裸 Item/24 个铜类）→ false（不伪造）。
        if (stackCount(stack) <= 0) {
            return false;
        }
        final Object item = stackItem(stack);
        final String itemId = shadowItemId(item);
        if (itemId == null) {
            return false;
        }
        try {
            final Object regKey = tagKeyRegistry(tag);
            final Object loc = tagKeyLocation(tag);
            if (regKey == null || loc == null) {
                return false;
            }
            final String reg = registryIdText(regKey);
            if (reg == null || !"minecraft:item".equals(reg)) {
                return false;
            }
            final String tagId = registryIdText(loc);
            return tagId != null && NativeBridge.itemTagContains(itemId, tagId) > 0;
        } catch (final Throwable t) {
            return false;
        }
    }

    public static int itemStackMaxStackSize(final Object stack) {
        final Object item = stackItem(stack);
        return item == null ? 0 : itemDefaultMaxStackSize(item);
    }

    public static boolean itemStackIsStackable(final Object stack) {
        return itemStackMaxStackSize(stack) > 1;
    }

    /** ItemStack.getHoverName / getItemName / getDisplayName：真实 Component（literal 文本）。 */
    public static Object itemStackHoverName(final Object stack) {
        final Object item = stackItem(stack);
        if (item == null) {
            return newEmpty();
        }
        final String id = itemId(item);
        return newLiteral(id != null ? id : "unknown");
    }

    /** ItemStack.toString：{@code <count> <item-id>}。 */
    public static String itemStackToString(final Object stack) {
        final Object item = stackItem(stack);
        if (item == null || stackCount(stack) <= 0) {
            return "0 air";
        }
        final String id = itemId(item);
        return stackCount(stack) + " " + (id != null ? id : item.getClass().getSimpleName());
    }

    /** ItemStack.getTags：已记录/动态 tag 集合（未记录为空 stream）；vanilla item tag 成员
     * 由 itemStackIsTag 实时查询（第 138 轮），不在此缓存。 */
    public static Object itemStackTags(final Object stack) {
        final Object tags = STACK_TAGS.get(stack);
        if (tags instanceof java.util.Set) {
            @SuppressWarnings("unchecked")
            final java.util.Set<Object> set = (java.util.Set<Object>) tags;
            return new java.util.ArrayList<Object>(set).stream();
        }
        return java.util.stream.Stream.empty();
    }

    // ---------------------------------------------------------------------
    // 9.3 TagKey / SoundEvent / FeatureFlagSet / DataComponentType / Registry 查询
    // ---------------------------------------------------------------------

    /** TagKey.create 记录（真实 TagKey 对象由调用点创建；这里登记 tag 索引）。 */
    public static Object tagKeyCreate(final Object registryKey, final Object location) {
        try {
            final Class<?> cls = shadowClass("net/minecraft/class_6862");
            final Object tag = cls.getDeclaredConstructor().newInstance();
            cls.getMethod("setComp_326", shadowClass("net/minecraft/class_5321")).invoke(tag, registryKey);
            cls.getMethod("setComp_327", shadowClass("net/minecraft/class_2960")).invoke(tag, location);
            // generated equals/hashCode/toString (java_native) read the PLAIN fields comp_326/comp_327;
            // slot-only writes make every TagKey equal (fabric-convention-tags duplicate key null/null).
            writePlainField(tag, "comp_326", registryKey);
            writePlainField(tag, "comp_327", location);
            recordTag(registryKey, location, tag);
            return tag;
        } catch (Throwable t) {
            throw new IllegalStateException("real-shadow: TagKey.create failed: " + t, t);
        }
    }

    private static void recordTag(final Object registryKey, final Object location,
                                  final Object tag) {
        final String reg = registryKey == null ? "?" : registryIdText(registryKey);
        final String loc = location == null ? "?" : registryIdText(location);
        final java.util.List<ContentEntry> list = TAGS_BY_REGISTRY.computeIfAbsent(reg,
                k -> new java.util.concurrent.CopyOnWriteArrayList<ContentEntry>());
        for (ContentEntry e : list) {
            if (e.id.equals(loc)) {
                return;
            }
        }
        list.add(new ContentEntry("tags[" + reg + "]", "tag", loc, tag, CONTENT_SEQ.incrementAndGet()));
    }

    /** 由 create/构造后调用的记录入口（若 TagKey 由 java_native 直接 new 出来也能登记）。 */
    public static void tagKeyRegistered(final Object tag) {
        if (tag == null) {
            return;
        }
        final Object regKey = readField(tag, "comp_326");
        final Object loc = readField(tag, "comp_327");
        recordTag(regKey, loc, tag);
    }

    /** 已记录的 tag 键列表（"registry|location"）。 */
    public static java.util.List<String> tagKeys() {
        final java.util.List<String> out = new java.util.ArrayList<String>();
        for (Map.Entry<String, java.util.List<ContentEntry>> e : TAGS_BY_REGISTRY.entrySet()) {
            for (ContentEntry t : e.getValue()) {
                out.add(e.getKey() + "|" + t.id);
            }
        }
        Collections.sort(out);
        return out;
    }

    /** SoundEvent.location / fixedRange / toString。 */
    public static Object soundEventLocation(final Object sound) {
        if (sound == null) {
            return null;
        }
        // plain 字段与影子槽双读：类真实构造器（老生成器）只写 plain；create* helper/新生成器写槽。
        // 两者任一命中即真实 location（此前只读 plain → create* 产物 location() 为 null）。
        final Object plain = readField(sound, "comp_3319");
        if (plain != null) {
            return plain;
        }
        final Object slot = callFieldGetter(sound, "getComp_3319");
        return slot != null ? slot : readField(sound, "field_48282");
    }

    public static Object soundEventFixedRange(final Object sound) {
        if (sound == null) {
            return java.util.Optional.empty();
        }
        final Object plain = readField(sound, "comp_3320");
        if (plain != null) {
            return plain;
        }
        final Object slot = callFieldGetter(sound, "getComp_3320");
        if (slot != null) {
            return slot;
        }
        final Object side = SOUND_FIXED_RANGE.get(sound);
        return side != null ? side : java.util.Optional.empty();
    }

    public static String soundEventToString(final Object sound) {
        final Object loc = soundEventLocation(sound);
        return "SoundEvent[" + (loc == null ? "null" : registryIdText(loc)) + "]";
    }


    /** FeatureFlagSet 字段读取（universe/mask）。 */
    public static long featureFlagMask(final Object set) {
        final Object v = readField(set, "field_40175");
        return v instanceof Long ? ((Long) v).longValue() : 0L;
    }

    public static Object featureFlagUniverse(final Object set) {
        return readField(set, "field_40174");
    }

    public static boolean featureFlagSetContains(final Object set, final Object flag) {
        if (set == null || flag == null) {
            return false;
        }
        final Object setUniverse = featureFlagUniverse(set);
        final Object flagUniverse = readField(flag, "field_40163");
        if (setUniverse != null && flagUniverse != null && setUniverse != flagUniverse) {
            return false;
        }
        final long mask = featureFlagMask(set);
        final Object flagMask = readField(flag, "field_40164");
        final long fm = flagMask instanceof Long ? ((Long) flagMask).longValue() : 0L;
        return (mask & fm) == fm && fm != 0L;
    }

    public static boolean featureFlagSetEmpty(final Object set) {
        return featureFlagMask(set) == 0L;
    }

    public static boolean featureFlagSetSubset(final Object set, final Object other) {
        final long a = featureFlagMask(set);
        final long b = featureFlagMask(other);
        return (a & ~b) == 0L;
    }

    public static boolean featureFlagSetIntersects(final Object set, final Object other) {
        return (featureFlagMask(set) & featureFlagMask(other)) != 0L;
    }

    public static boolean featureFlagSetEquals(final Object set, final Object other) {
        if (set == other) {
            return true;
        }
        if (set == null || other == null) {
            return false;
        }
        return featureFlagUniverse(set) == featureFlagUniverse(other)
                && featureFlagMask(set) == featureFlagMask(other);
    }

    public static int featureFlagSetHash(final Object set) {
        return Long.hashCode(featureFlagMask(set)) * 31
                + (featureFlagUniverse(set) == null ? 0 : System.identityHashCode(featureFlagUniverse(set)));
    }

    /** 构造 FeatureFlagSet 真实对象（universe + mask）。 */
    public static Object newFeatureFlagSet(final Object universe, final long mask) {
        try {
            final Class<?> cls = shadowClass("net/minecraft/class_7699");
            final Object set = cls.getDeclaredConstructor().newInstance();
            try {
                cls.getMethod("setField_40175", long.class).invoke(set, mask);
            } catch (NoSuchMethodException ignored) {
                cls.getField("field_40175").setLong(set, mask);
            }
            try {
                cls.getMethod("setField_40174", shadowClass("net/minecraft/class_7700"))
                        .invoke(set, universe);
            } catch (NoSuchMethodException ignored) {
                try {
                    cls.getField("field_40174").set(set, universe);
                } catch (NoSuchFieldException ignored2) {
                    // universe kept only in mask semantics
                }
            }
            return set;
        } catch (Throwable t) {
            throw new IllegalStateException("real-shadow: create FeatureFlagSet failed: " + t, t);
        }
    }

    public static Object featureFlagSetJoin(final Object set, final Object other) {
        return newFeatureFlagSet(featureFlagUniverse(set),
                featureFlagMask(set) | featureFlagMask(other));
    }

    public static Object featureFlagSetSubtract(final Object set, final Object other) {
        return newFeatureFlagSet(featureFlagUniverse(set),
                featureFlagMask(set) & ~featureFlagMask(other));
    }

    /** DataComponentType 简单属性读取（SimpleType class_9333 的字段）。 */
    public static boolean dataComponentIsTransient(final Object type) {
        return readField(type, "field_49604") == null;
    }

    public static boolean dataComponentIgnoreSwapAnimation(final Object type) {
        final Object v = readField(type, "field_63630");
        return Boolean.TRUE.equals(v);
    }

    public static Object dataComponentCodec(final Object type) {
        return readField(type, "field_49604");
    }

    public static Object dataComponentStreamCodec(final Object type) {
        return readField(type, "field_49605");
    }

    public static String dataComponentToString(final Object type) {
        return "DataComponentType[" + type.getClass().getSimpleName() + "@"
                + Integer.toHexString(System.identityHashCode(type)) + "]";
    }

    /** FeatureFlagSet 静态空集（class_7699.field_40173；不存在则创建新空集）。 */
    public static Object featureFlagEmptySet() {
        try {
            final Class<?> cls = shadowClass("net/minecraft/class_7699");
            final Object cached = readField(cls, "field_40173");
            if (cached != null) {
                return cached;
            }
            final Object set = cls.getDeclaredConstructor().newInstance();
            try {
                cls.getField("field_40173").set(null, set);
            } catch (Throwable ignored) {
                // 非共享空集也可用（equals/hashCode 按 universe+mask 计算）
            }
            return set;
        } catch (Throwable t) {
            throw new IllegalStateException("real-shadow: featureFlagEmptySet failed: " + t, t);
        }
    }

    /** FeatureFlagSet.create(Universe, Collection<FeatureFlag>) → 真实 universe + mask。 */
    public static Object featureFlagSetCreate(final Object universe, final Object collection) {
        long mask = 0L;
        if (collection instanceof java.lang.Iterable) {
            for (Object o : (java.lang.Iterable<?>) collection) {
                final Object m = readField(o, "field_40164");
                if (m instanceof Long) {
                    mask |= ((Long) m).longValue();
                }
            }
        }
        return newFeatureFlagSet(universe, mask);
    }

    /** FeatureFlagSet.computeMask(Universe, long, Iterable<FeatureFlag>) → 真实掩码。 */
    public static long featureFlagComputeMask(final Object universe, final long initial,
                                              final Object iterable) {
        long mask = initial;
        if (iterable instanceof java.lang.Iterable) {
            for (Object o : (java.lang.Iterable<?>) iterable) {
                final Object m = readField(o, "field_40164");
                if (m instanceof Long) {
                    mask |= ((Long) m).longValue();
                }
            }
        }
        return mask;
    }

    /** Holder.is(Predicate)：对已绑定 value 真实应用 predicate.test。 */
    public static boolean holderIsPredicate(final Object holder, final Object predicate) {
        final Object value = holderValue(holder);
        if (value == null || predicate == null) {
            return false;
        }
        try {
            final java.lang.reflect.Method test = predicate.getClass().getMethod("test", Object.class);
            test.setAccessible(true);
            return Boolean.TRUE.equals(test.invoke(predicate, value));
        } catch (Throwable t) {
            return false;
        }
    }

    /** Holder.unwrap()：value 已绑定 → Either.left(value)；否则 Either.right(holder)（DFU 反射调用，编译期不依赖 DFU）。 */
    public static Object holderUnwrap(final Object holder) {
        try {
            final Object value = holderValue(holder);
            final Class<?> either = Class.forName("com.mojang.datafixers.util.Either");
            if (value != null) {
                return either.getMethod("left", Object.class).invoke(null, value);
            }
            return either.getMethod("right", Object.class).invoke(null, holder);
        } catch (Throwable t) {
            throw new IllegalStateException("real-shadow: Holder.unwrap failed: " + t, t);
        }
    }

    public static Object holderKind(final Object holder) {
        try {
            final ClassLoader cl = shadowClass("net/minecraft/class_2168").getClassLoader();
            final Class<?> kind = Class.forName("net.minecraft.class_6880$class_6882", true, cl);
            final Object[] values = (Object[]) kind.getMethod("values").invoke(null);
            final boolean direct = holder != null
                    && holder.getClass().getName().endsWith("class_6881");
            // 枚举常量按语义顺序：DIRECT, REFERENCE（若顺序不同按名称匹配）
            for (Object v : values) {
                final String n = String.valueOf(((Enum<?>) v).name()).toUpperCase(java.util.Locale.ROOT);
                if (direct && n.contains("DIRECT")) {
                    return v;
                }
                if (!direct && n.contains("REFERENCE")) {
                    return v;
                }
            }
            return values.length > 0 ? values[0] : null;
        } catch (Throwable t) {
            return null;
        }
    }

    /** SoundEvent.create(Identifier, Optional)：真实对象（location + fixedRange，plain 字段+影子槽双写）。 */
    public static Object soundEventCreate(final Object location, final Object range) {
        try {
            final Class<?> cls = shadowClass("net/minecraft/class_3414");
            final Object sound = cls.getDeclaredConstructor().newInstance();
            if (range != null) {
                SOUND_FIXED_RANGE.put(sound, range);
            }
            // location：plain 字段 + 影子槽（getComp_/setComp_ 访问器）都要写
            writePlainField(sound, "comp_3319", location);
            writeSlot(sound, "setComp_3319", "comp_3319",
                    shadowClass("net/minecraft/class_2960"), location);
            if (range != null) {
                writePlainField(sound, "comp_3320", range);
                writeSlot(sound, "setComp_3320", "comp_3320", java.util.Optional.class, range);
            }
            return sound;
        } catch (Throwable t) {
            throw new IllegalStateException("real-shadow: SoundEvent.create failed: " + t, t);
        }
    }

    /** 写普通字段（忽略缺失/不可写；真实语义以 plain+slot 双写为准）。 */
    private static void writePlainField(final Object target, final String name, final Object value) {
        if (target == null || name == null) {
            return;
        }
        try {
            target.getClass().getField(name).set(target, value);
        } catch (Throwable ignored) {
            // field may be absent/private: slot path below still applies
        }
    }

    /** 写影子槽：优先调用生成的 setter（setComp_x/setField_x），否则直写同名字段。 */
    private static void writeSlot(final Object target, final String setter, final String field,
                                  final Class<?> declaredType, final Object value) {
        if (target == null) {
            return;
        }
        try {
            target.getClass().getMethod(setter, declaredType).invoke(target, value);
            return;
        } catch (Throwable ignored) {
            // try field/slot fallbacks
        }
        try {
            target.getClass().getField(field).set(target, value);
        } catch (Throwable ignored) {
            // best-effort: side map only
        }
    }

    private static final Map<Object, Object> SOUND_FIXED_RANGE =
            Collections.synchronizedMap(new java.util.IdentityHashMap<Object, Object>());

    /** SoundEvent.createFixedRangeEvent(Identifier, float)：fixedRange = Optional.of(range)。 */
    public static Object soundEventCreateFixed(final Object location, final float range) {
        return soundEventCreate(location, java.util.Optional.of(Float.valueOf(range)));
    }

    /** SoundEvent.getRange(float defaultValue)：fixedRange 存在时返回其值，否则默认值。 */
    public static float soundEventGetRange(final Object sound, final float defaultValue) {
        final Object range = soundEventFixedRange(sound);
        if (range instanceof java.util.Optional && ((java.util.Optional<?>) range).isPresent()) {
            final Object v = ((java.util.Optional<?>) range).get();
            if (v instanceof Float) {
                return ((Float) v).floatValue();
            }
        }
        final Object side = SOUND_FIXED_RANGE.get(sound);
        if (side instanceof java.util.Optional && ((java.util.Optional<?>) side).isPresent()) {
            final Object v = ((java.util.Optional<?>) side).get();
            if (v instanceof Float) {
                return ((Float) v).floatValue();
            }
        }
        return defaultValue;
    }

    /** Item.Properties.effectiveDescriptionId：setId 的 ResourceKey → {@code item.<ns>.<path>}。 */
    public static String itemPropertiesDescriptionId(final Object properties) {
        final Object key = callFieldGetter(properties, "getField_54117");
        if (key == null) {
            return "";
        }
        try {
            final String id = registryIdText(key);
            final int colon = id.indexOf(':');
            final String ns = colon >= 0 ? id.substring(0, colon) : "minecraft";
            final String path = colon >= 0 ? id.substring(colon + 1) : id;
            return "item." + ns + "." + path.replace('/', '.');
        } catch (Throwable t) {
            return "";
        }
    }

    /** Item.Properties.effectiveModel：setId 的 ResourceKey identifier。 */
    public static Object itemPropertiesModel(final Object properties) {
        final Object key = callFieldGetter(properties, "getField_54117");
        if (key == null) {
            return null;
        }
        try {
            return resourceKeyIdentifier(key);
        } catch (Throwable t) {
            return null;
        }
    }

    /** TagKey.registry()/location()（record 组件真实值）。 */
    public static Object tagKeyRegistry(final Object tag) {
        final Object v = readField(tag, "comp_326");
        return v != null ? v : callFieldGetter(tag, "getComp_326");
    }

    public static Object tagKeyLocation(final Object tag) {
        final Object v = readField(tag, "comp_327");
        return v != null ? v : callFieldGetter(tag, "getComp_327");
    }

    public static String blockToString(final Object block) {
        final String id = blockId(block);
        return id != null ? "Block[" + id + "]" : "Block[" + block.getClass().getSimpleName() + "@"
                + Integer.toHexString(System.identityHashCode(block)) + "]";
    }

    public static Object itemCraftingRemainder(final Object item) {
        return readField(item, "field_8008");
    }

    /** ItemStack 便捷构造桥重载（RealShadowSemantics 构造器改写按实参重载分派）。 */
    public static void itemStackInit(final Object stack, final Object itemOrHolder) {
        itemStackInit(stack, itemOrHolder, 1, null);
    }

    public static void itemStackInit(final Object stack, final Object itemOrHolder, final int count) {
        itemStackInit(stack, itemOrHolder, count, null);
    }

    /** 泛型 sneaky throw：让 BRIGADIER 的受检 CommandSyntaxException 按真实语义传播（JVM 允许）。 */
    @SuppressWarnings("unchecked")
    private static <T extends Throwable> RuntimeException sneakyThrow(final Throwable t) throws T {
        throw (T) t;
    }

    /** CommandSourceStack.getPlayerOrException：非玩家抛真实 CommandSyntaxException（ERROR_NOT_PLAYER）。 */
    public static Object commandSourcePlayerOrThrow(final Object stack) {
        final Object player = commandSourcePlayer(stack);
        if (player == null) {
            try {
                final ClassLoader cl = shadowClass("net/minecraft/class_2168").getClassLoader();
                final Class<?> errCls = Class.forName("net.minecraft.class_2168", true, cl);
                final Object error = errCls.getField("field_9824").get(null);
                final com.mojang.brigadier.exceptions.SimpleCommandExceptionType type =
                        (com.mojang.brigadier.exceptions.SimpleCommandExceptionType) error;
                throw sneakyThrow(type.create());
            } catch (Throwable t) {
                throw new IllegalStateException("real-shadow: CommandSourceStack is not a player "
                        + "(no Minecraft client/player entity bound)", t);
            }
        }
        return player;
    }

    public static boolean commandSourceIsPlayer(final Object stack) {
        return commandSourcePlayer(stack) != null;
    }

    public static String commandSourceTextName(final Object stack) {
        final Object sender = commandSourceSender(stack);
        if (sender instanceof org.bukkit.command.CommandSender) {
            return ((org.bukkit.command.CommandSender) sender).getName();
        }
        return sender == null ? "server" : String.valueOf(sender);
    }

    /** ServerPlayer 壳的 UUID/名称/位置访问（CommandSourceStack.getPlayer 绑定）。 */
    public static String serverPlayerName(final Object player) {
        return playerName(player);
    }

    /** Holder.tags()：tag 成员关系未加载 → 真实空 stream（不伪造 tag 成员）。 */
    public static Object holderTags(final Object holder) {
        return java.util.stream.Stream.empty();
    }

    public static boolean holderIsBound(final Object holder) {
        return holderValue(holder) != null;
    }

    /** requiredFeatures()：本运行时未启用 feature flag 数据 → 真实空 FeatureFlagSet。 */
    public static Object featureFlagEmptyOf(final Object ignored) {
        return featureFlagEmptySet();
    }

    /**
     * 第 110 轮：CommandSourceStack.getLevel()：优先真实 field_9828；否则按源玩家/实体取
     * 真实维度 ServerLevel 壳；console/无源回退 overworld（宿主世界主维度）。不再返回 null。
     */
    public static Object commandSourceLevel(final Object stack) {
        if (stack == null) {
            try {
                return serverLevelFor("overworld");
            } catch (Throwable t) {
                return null;
            }
        }
        try {
            final java.lang.reflect.Field levelField;
            try {
                levelField = stack.getClass().getField("field_9828");
            } catch (NoSuchFieldException nsf) {
                return null;
            }
            final Object level = levelField.get(stack);
            if (level != null) {
                return level;
            }
        } catch (Throwable ignored) {
            // fall through
        }
        try {
            final Object player = commandSourcePlayer(stack);
            if (player != null) {
                return serverPlayerLevel(player);
            }
        } catch (Throwable ignored) {
            // fall through
        }
        try {
            final Object entity = stack.getClass().getField("field_9820").get(stack);
            if (entity != null) {
                return serverPlayerLevel(entity);
            }
        } catch (Throwable ignored) {
            // fall through
        }
        try {
            return serverLevelFor("overworld");
        } catch (Throwable t) {
            return null;
        }
    }

    public static String registryToString(final Object registry) {
        final RegistryData data = dataOf(registry);
        if (data == null) {
            return "Registry[unmanaged]";
        }
        return "Registry[" + data.registryId + ", entries=" + data.byId.size() + "]";
    }

    // ---------------------------------------------------------------------
    // 9.4 原版 Registry 接口默认方法（class_2378）——供非 Proxy 注册表句柄真实读写
    // ---------------------------------------------------------------------

    private static RegistryData managedData(final Object registry, final String method) {
        if (registry == null) {
            throw new NullPointerException("real-shadow registry: registry receiver is null");
        }
        final RegistryData data = dataOf(registry);
        if (data == null) {
            throw new UnsupportedOperationException("real-shadow: Registry." + method
                    + " on unmanaged registry " + registry.getClass().getName());
        }
        if (data.rootRegistry) {
            throw new UnsupportedOperationException("real-shadow: Registry." + method
                    + " on the root registry is not implemented (use the typed BuiltInRegistries.* handles)");
        }
        return data;
    }

    /** Outer helper for the real Registry default-method bridge (mirrors RegistryHandler.resourceKeyFor). */
    private static Object resourceKeyFor(final RegistryData data, final String id) {
        if (id == null) {
            return null;
        }
        final Class<?> keyClass = shadowClass("net/minecraft/class_5321");
        final String[] parts = splitLocation(id, ':');
        final String normalized = parts[0] + ":" + parts[1];
        final String registryName = data.registryId.contains(":") ? data.registryId
                : "minecraft:" + data.registryId;
        return newResourceKey(keyClass, registryName, normalized);
    }

    public static Object registryGetValue(final Object registry, final Object key) {
        final RegistryData data = managedData(registry, "getValue");
        synchronized (data) {
            return data.byId.get(registryIdText(key));
        }
    }

    public static Object registryGetKey(final Object registry, final Object value) {
        final RegistryData data = managedData(registry, "getKey");
        synchronized (data) {
            final String id = data.ids.get(value);
            if (id == null) {
                return null;
            }
            final String[] parts = splitLocation(id, ':');
            return newIdentifier(parts[0], parts[1]);
        }
    }

    public static int registryGetId(final Object registry, final Object value) {
        final RegistryData data = managedData(registry, "getId");
        synchronized (data) {
            final String id = data.ids.get(value);
            return id == null ? -1 : data.idOf(id);
        }
    }

    public static boolean registryContainsKey(final Object registry, final Object key) {
        final RegistryData data = managedData(registry, "containsKey");
        synchronized (data) {
            return data.byId.containsKey(registryIdText(key));
        }
    }

    public static Object registryGetOptional(final Object registry, final Object key) {
        final RegistryData data = managedData(registry, "getOptional");
        synchronized (data) {
            return java.util.Optional.ofNullable(data.byId.get(registryIdText(key)));
        }
    }

    public static Object registryGetResourceKey(final Object registry, final Object value) {
        final RegistryData data = managedData(registry, "getResourceKey");
        synchronized (data) {
            final String id = data.ids.get(value);
            if (id == null) {
                return java.util.Optional.empty();
            }
            return java.util.Optional.ofNullable(resourceKeyFor(data, id));
        }
    }

    public static Object registryKeySet(final Object registry) {
        final RegistryData data = managedData(registry, "keySet");
        synchronized (data) {
            final java.util.Set<Object> keys = new java.util.LinkedHashSet<Object>();
            for (String id : data.byId.keySet()) {
                final String[] parts = splitLocation(id, ':');
                keys.add(newIdentifier(parts[0], parts[1]));
            }
            return Collections.unmodifiableSet(keys);
        }
    }

    public static Object registryEntrySet(final Object registry) {
        final RegistryData data = managedData(registry, "entrySet");
        synchronized (data) {
            final java.util.Set<Object> entries = new java.util.LinkedHashSet<Object>();
            for (Map.Entry<String, Object> e : data.byId.entrySet()) {
                entries.add(new java.util.AbstractMap.SimpleImmutableEntry<Object, Object>(
                        resourceKeyFor(data, e.getKey()), e.getValue()));
            }
            return Collections.unmodifiableSet(entries);
        }
    }

    public static Object registryRegistryKeySet(final Object registry) {
        final RegistryData data = managedData(registry, "registryKeySet");
        synchronized (data) {
            final java.util.Set<Object> keys = new java.util.LinkedHashSet<Object>();
            for (String id : data.byId.keySet()) {
                keys.add(resourceKeyFor(data, id));
            }
            return Collections.unmodifiableSet(keys);
        }
    }

    public static Object registryStream(final Object registry) {
        final RegistryData data = managedData(registry, "stream");
        synchronized (data) {
            return new java.util.ArrayList<Object>(data.byId.values()).stream();
        }
    }

    public static Object registryKey(final Object registry) {
        final RegistryData data = managedData(registry, "key");
        return resourceKeyFor(data, data.registryId);
    }

    public static Object registryFreeze(final Object registry) {
        if (registry == null) {
            throw new NullPointerException("real-shadow registry: registry receiver is null");
        }
        return registry;
    }

    public static Object registryGetValueOrThrow(final Object registry, final Object key) {
        final RegistryData data = managedData(registry, "getValueOrThrow");
        final String id = registryIdText(key);
        synchronized (data) {
            final Object v = data.byId.get(id);
            if (v == null) {
                throw new IllegalStateException("Missing key in " + data.registryId + ": " + id);
            }
            return v;
        }
    }

    /** Registry.getOrThrow(ResourceKey) → Holder.Reference（getValueOrThrow 的 Holder 形式）。 */
    public static Object registryGetOrThrowHolder(final Object registry, final Object key) {
        final RegistryData data = managedData(registry, "getOrThrow");
        final String id = registryIdText(key);
        synchronized (data) {
            final Object v = data.byId.get(id);
            if (v == null) {
                throw new IllegalStateException("Missing key in " + data.registryId + ": " + id);
            }
            final Object rk = key.getClass().getName().endsWith("class_5321") ? key
                    : resourceKeyFor(data, id);
            return newHolderReference(rk, v);
        }
    }

    public static Object registryGetRandom(final Object registry, final Object random) {
        final RegistryData data = managedData(registry, "getRandom");
        synchronized (data) {
            if (data.byId.isEmpty()) {
                return java.util.Optional.empty();
            }
            return java.util.Optional.ofNullable(new java.util.ArrayList<Object>(data.byId.values()).get(0));
        }
    }

    public static Object registryGetTags(final Object registry) {
        return java.util.stream.Stream.empty();
    }

    public static Object registryGetTagOrEmpty(final Object registry, final Object tagKey) {
        return Collections.emptyList();
    }

    // ---------------------------------------------------------------------
    // 9.5 命令/权限桥（真实 Brigadier CommandRegistrationCallback → 进程命令表）
    // ---------------------------------------------------------------------

    private static final Map<Object, Object> COMMAND_SOURCES =
            Collections.synchronizedMap(new java.util.IdentityHashMap<Object, Object>());
    private static final Map<Object, Object> COMMAND_SETS =
            Collections.synchronizedMap(new java.util.IdentityHashMap<Object, Object>());
    private static final Map<Object, Object> PERMISSION_CHECKS =
            Collections.synchronizedMap(new java.util.IdentityHashMap<Object, Object>());
    private static final java.util.List<String> REGISTERED_MOD_COMMANDS =
            new java.util.concurrent.CopyOnWriteArrayList<String>();

    public static void registerModCommand(final String label, final String description) {
        if (label != null && !REGISTERED_MOD_COMMANDS.contains(label)) {
            REGISTERED_MOD_COMMANDS.add(label);
        }
    }

    public static java.util.List<String> registeredModCommands() {
        return new java.util.ArrayList<String>(REGISTERED_MOD_COMMANDS);
    }

    /** 建立 CommandSourceStack（class_2168）↔ Bukkit CommandSender 的真实绑定。 */
    public static void bindCommandSource(final Object stack, final Object sender,
                                         final double x, final double y, final double z) {
        if (stack == null) {
            return;
        }
        COMMAND_SOURCES.put(stack, sender);
        try {
            final Class<?> st = stack.getClass();
            final ClassLoader cl = st.getClassLoader();
            final Class<?> vec3 = Class.forName("net.minecraft.class_243", false, cl);
            final Object pos = vec3.getDeclaredConstructor().newInstance();
            try {
                vec3.getField("field_1352").setDouble(pos, x);
                vec3.getField("field_1351").setDouble(pos, y);
                vec3.getField("field_1350").setDouble(pos, z);
            } catch (NoSuchFieldException ignored) {
                // position fields are mapping-named; position() bridge uses the side map
            }
            COMMAND_POS.put(stack, new double[] {x, y, z});
            try {
                st.getMethod("setField_9817", vec3).invoke(stack, pos);
            } catch (Throwable ignored) {
                // plain field is set below
            }
            try {
                st.getField("field_9817").set(stack, pos);
            } catch (Throwable ignored) {
                // positional mirror only
            }
            try {
                st.getField("field_9826").set(stack, sender == null ? "server" : String.valueOf(sender));
            } catch (Throwable ignored) {
                // textName is optional
            }
        } catch (Throwable ignored) {
            // binding sender alone is enough for feedback/player resolution
        }
    }

    private static final Map<Object, double[]> COMMAND_POS =
            Collections.synchronizedMap(new java.util.IdentityHashMap<Object, double[]>());

    public static Object commandSourceSender(final Object stack) {
        return stack == null ? null : COMMAND_SOURCES.get(stack);
    }

    public static double[] commandSourcePos(final Object stack) {
        final double[] p = stack == null ? null : COMMAND_POS.get(stack);
        return p == null ? new double[] {0.0D, 0.0D, 0.0D} : p;
    }

    /** CommandSourceStack.sendSuccess(Supplier, boolean)：真实把组件文本发给发送者。 */
    public static void commandSourceSendSuccess(final Object stack, final java.util.function.Supplier<?> supplier,
                                                final boolean broadcast) {
        final Object sender = commandSourceSender(stack);
        Object component = null;
        if (supplier != null) {
            try {
                final java.lang.reflect.Method get = supplier.getClass().getMethod("get");
                get.setAccessible(true);
                component = get.invoke(supplier);
            } catch (Throwable t) {
                throw new IllegalStateException("real-shadow: sendSuccess supplier failed: " + t, t);
            }
        }
        final String text = component == null ? "" : componentString(component);
        if (System.getenv("MCCHAJIAN_CMD_DEBUG") != null) {
            System.out.println("[sendSuccess] broadcast=" + broadcast + " supplier=" + supplier
                    + " component=" + component + " text=" + text + " sender=" + sender
                    + " kind=" + (sender == null ? "null" : sender.getClass().getName()));
        }
        commandSendText(sender, text);
    }

    /** CommandSourceStack.sendFailure(Component) / sendSystemMessage(Component)。 */
    public static void commandSourceSendFailure(final Object stack, final Object component) {
        commandSendText(commandSourceSender(stack), component == null ? "" : componentString(component));
    }

    /** 把文本回给 Bukkit sender：走真实 CommandSender.sendMessage（协议层再转 system_chat）。 */
    public static void commandSendText(final Object sender, final String text) {
        if (text == null || text.isEmpty()) {
            return;
        }
        if (sender instanceof org.bukkit.command.CommandSender) {
            ((org.bukkit.command.CommandSender) sender).sendMessage(text);
            return;
        }
        if (sender != null) {
            try {
                sender.getClass().getMethod("sendMessage", String.class).invoke(sender, text);
            } catch (Throwable ignored) {
                System.out.println("[mod] command output: " + text);
            }
        } else {
            System.out.println("[mod] command output: " + text);
        }
    }

    /** CommandSourceStack.getPosition（class_243 Vec3 真实对象）。 */
    public static Object commandSourcePosition(final Object stack) {
        try {
            final ClassLoader cl = shadowClass("net/minecraft/class_2168").getClassLoader();
            final Class<?> vec3 = Class.forName("net.minecraft.class_243", false, cl);
            final Object pos = vec3.getDeclaredConstructor().newInstance();
            final double[] p = commandSourcePos(stack);
            try {
                vec3.getField("field_1352").setDouble(pos, p[0]);
                vec3.getField("field_1351").setDouble(pos, p[1]);
                vec3.getField("field_1350").setDouble(pos, p[2]);
            } catch (Throwable ignored) {
                // positional side map is authoritative for position()
            }
            return pos;
        } catch (Throwable t) {
            throw new IllegalStateException("real-shadow: CommandSourceStack.getPosition failed: " + t, t);
        }
    }

    /** Vec3.x/y/z 读取（真实 Vec3 字段或位置侧表）。 */
    public static double vec3X(final Object vec) {
        final Object v = readField(vec, "field_1352");
        return v instanceof Double ? ((Double) v).doubleValue() : 0.0D;
    }

    public static double vec3Y(final Object vec) {
        final Object v = readField(vec, "field_1351");
        return v instanceof Double ? ((Double) v).doubleValue() : 0.0D;
    }

    public static double vec3Z(final Object vec) {
        final Object v = readField(vec, "field_1350");
        return v instanceof Double ? ((Double) v).doubleValue() : 0.0D;
    }

    /** 创建 Vec3 真实对象（x,y,z 写真实字段）。 */
    public static Object newVec3(final double x, final double y, final double z) {
        try {
            final ClassLoader cl = shadowClass("net/minecraft/class_2168").getClassLoader();
            final Class<?> vec3 = Class.forName("net.minecraft.class_243", false, cl);
            final Class<?> cls = Class.forName("net.minecraft.class_243", true, cl);
            final Object vec;
            try {
                vec = cls.getDeclaredConstructor(double.class, double.class, double.class)
                        .newInstance(x, y, z);
            } catch (NoSuchMethodException noCtor) {
                final Object v = vec3.getDeclaredConstructor().newInstance();
                try {
                    vec3.getField("field_1352").setDouble(v, x);
                    vec3.getField("field_1351").setDouble(v, y);
                    vec3.getField("field_1350").setDouble(v, z);
                } catch (NoSuchFieldException ignored) {
                    // plain fields only
                }
                return v;
            }
            return vec;
        } catch (Throwable t) {
            throw new IllegalStateException("real-shadow: new Vec3 failed: " + t, t);
        }
    }

    /**
     * CommandSourceStack.getPlayer / getPlayerOrException：
     * 只有发送者是真实玩家时返回 ServerPlayer 壳（class_3222）；否则抛真实
     * CommandSyntaxException 语义（ERROR_NOT_PLAYER），不伪造玩家。
     */
    public static Object commandSourcePlayer(final Object stack) {
        final Object sender = commandSourceSender(stack);
        if (sender instanceof org.bukkit.entity.Player) {
            // ServerPlayer 壳：真实 name/uuid/location 绑定见 PLAYER_SOURCES（命令层不伪造实体）
            return playerForSender(sender);
        }
        return null;
    }

    private static volatile Class<?> COMMAND_PLAYER_SHELL_CLASS;

    /**
     * 第 110 轮：命令源 ServerPlayer 子类（class_3222 的真实子类）：
     * - 绑定连接 handler（field_13987 非空）→ 模组命令（如 graveyard /chronicle reset）
     *   经 Fabric ServerPlayNetworking.send 可真实回包；
     * - 但 getClass() != class_3222 → CC PlatformHelper.isFakePlayer 仍识别为命令源合成视图，
     *   /computercraft dump 保持文本回退（不撞未建模的 Component 流 codec）；
     * - instanceof/ServerPlayer 类型仍成立（继承自 class_3222）。
     */
    private static Class<?> commandPlayerShellClass(final ClassLoader parent) throws Exception {
        Class<?> existing = COMMAND_PLAYER_SHELL_CLASS;
        if (existing != null) {
            return existing;
        }
        synchronized (RealShadowRuntime.class) {
            existing = COMMAND_PLAYER_SHELL_CLASS;
            if (existing != null) {
                return existing;
            }
            final String superName = "net/minecraft/class_3222";
            final String name = "net/minecraft/class_3222$CommandSourceShell";
            final org.objectweb.asm.ClassWriter cw =
                    new org.objectweb.asm.ClassWriter(org.objectweb.asm.ClassWriter.COMPUTE_MAXS);
            cw.visit(org.objectweb.asm.Opcodes.V21,
                    org.objectweb.asm.Opcodes.ACC_PUBLIC | org.objectweb.asm.Opcodes.ACC_FINAL,
                    name, null, superName, null);
            final org.objectweb.asm.MethodVisitor mv = cw.visitMethod(
                    org.objectweb.asm.Opcodes.ACC_PUBLIC, "<init>", "()V", null, null);
            mv.visitCode();
            mv.visitVarInsn(org.objectweb.asm.Opcodes.ALOAD, 0);
            mv.visitMethodInsn(org.objectweb.asm.Opcodes.INVOKESPECIAL, superName, "<init>",
                    "()V", false);
            mv.visitInsn(org.objectweb.asm.Opcodes.RETURN);
            mv.visitMaxs(0, 0);
            mv.visitEnd();
            cw.visitEnd();
            final byte[] bytes = cw.toByteArray();
            class DefLoader extends ClassLoader {
                DefLoader(final ClassLoader p) {
                    super(p);
                }

                Class<?> define() {
                    return defineClass(name.replace('/', '.'), bytes, 0, bytes.length);
                }
            }
            existing = new DefLoader(parent).define();
            COMMAND_PLAYER_SHELL_CLASS = existing;
            return existing;
        }
    }

    private static Object newCommandSourcePlayerShell(final Class<?> baseClass) throws Exception {
        final Class<?> sub = commandPlayerShellClass(baseClass.getClassLoader());
        final Object shell = sub.getDeclaredConstructor().newInstance();
        linkPlayerConnection(shell);
        return shell;
    }

    private static Object playerForSender(final Object player) {
        try {
            final ClassLoader cl = shadowClass("net/minecraft/class_2168").getClassLoader();
            final Class<?> cls = Class.forName("net.minecraft.class_3222", true, cl);
            Object shell = null;
            if (player != null) {
                try {
                    shell = newCommandSourcePlayerShell(cls);
                } catch (Throwable subclassFailure) {
                    if (System.getenv("MCCHAJIAN_CMD_DEBUG") != null) {
                        System.out.println("[real-shadow] command source player subclass failed: "
                                + subclassFailure);
                        subclassFailure.printStackTrace(System.out);
                    }
                    shell = null;
                }
            }
            if (shell == null) {
                // 子类生成失败时回退旧的未绑定连接合成壳（CC 文本回退仍可用）。
                shell = cls.getDeclaredConstructor().newInstance();
            }
            if (player != null) {
                PLAYER_SENDERS.put(shell, player);
            }
            return shell;
        } catch (Throwable t) {
            return null;
        }
    }

    /**
     * 第 101 轮：创建绑定 Bukkit Player 的真实 ServerPlayer 影子壳（指定影子类型，供连接
     * handler 的 field_14140 等注入）；同名/UUID 查询经 PLAYER_SENDERS 映射回真实玩家。
     */
    public static Object playerShellFor(final Object bukkitPlayer, final Class<?> playerClass) {
        try {
            final Object shell = playerClass.getDeclaredConstructor().newInstance();
            if (bukkitPlayer != null) {
                PLAYER_SENDERS.put(shell, bukkitPlayer);
                linkPlayerConnection(shell);
            }
            return shell;
        } catch (Throwable t) {
            return null;
        }
    }

    /**
     * 第 102 轮：建立真实 ServerPlayer ↔ ServerGamePacketListenerImpl 双向引用
     * （ServerPlayer.field_13987 ↔ handler.field_14140）。Fabric
     * {@code ServerPlayNetworking.send(player, payload)} 正是读
     * {@code player.field_13987} 后调 {@code handler.send(packet)}；缺此字段会在真实
     * Fabric API 内部直接 NPE。
     */
    private static void linkPlayerConnection(final Object playerShell) {
        if (playerShell == null) {
            return;
        }
        try {
            final java.lang.reflect.Field connField = playerShell.getClass().getField("field_13987");
            if (connField.get(playerShell) != null) {
                return;
            }
            final Class<?> handlerType = shadowClass("net/minecraft/class_3244");
            final Object handler = handlerType.getDeclaredConstructor().newInstance();
            final java.lang.reflect.Field playerField = handlerType.getField("field_14140");
            playerField.set(handler, playerShell);
            connField.set(playerShell, handler);
        } catch (Throwable ignored) {
            // 非 ServerPlayer 壳（如普通 Entity）没有该字段：不伪造连接。
        }
    }

    /**
     * 第 101 轮：ServerPlayConnectionEvents 的 handler 参数（class_3244
     * ServerGamePacketListenerImpl 影子壳），field_14140 绑定为当前进服玩家壳；使
     * handler.getPlayer()/handler.field_14140 得到真实玩家（而非 null）。
     */
    public static Object connectionHandler(final Object bukkitPlayer) {
        try {
            final Class<?> handlerType = shadowClass("net/minecraft/class_3244");
            final java.lang.reflect.Field playerField = handlerType.getField("field_14140");
            final Object shell = playerShellFor(bukkitPlayer, playerField.getType());
            if (shell == null) {
                return null;
            }
            final Object linked = shell.getClass().getField("field_13987").get(shell);
            if (linked != null && handlerType.isInstance(linked)) {
                return linked;
            }
            final Object handler = handlerType.getDeclaredConstructor().newInstance();
            playerField.set(handler, shell);
            return handler;
        } catch (Throwable t) {
            return null;
        }
    }

    /** 第 101 轮：class_3244.getPlayer() → field_14140。 */
    public static Object connectionHandlerPlayer(final Object handler) {
        if (handler == null) {
            return null;
        }
        try {
            final java.lang.reflect.Field f = handler.getClass().getField("field_14140");
            return f.get(handler);
        } catch (Throwable t) {
            return null;
        }
    }

    /** 第 101 轮：实体/玩家壳的显示名（绑定 Bukkit Player 时取真实玩家名）。 */
    private static String entityNameText(final Object entity) {
        final Object sender = playerSender(entity);
        if (sender instanceof org.bukkit.entity.Player) {
            return ((org.bukkit.entity.Player) sender).getName();
        }
        return null;
    }

    /** 第 101 轮：Entity/Player.getName()/getDisplayName() 的真实 Component（文本字面量）。 */
    public static Object entityNameComponent(final Object entity) {
        final String name = entityNameText(entity);
        return newLiteral(name == null ? "Unknown" : name);
    }

    /**
     * 第 102 轮：Entity.toString() 的真实语义（名字['uuid']）；避免阴影类未建模 toString 落入
     * C++ dispatch 抛错。未绑定实体用类名/全零 UUID，不冒用身份。
     */
    public static String entityToString(final Object entity) {
        if (entity == null) {
            return "null";
        }
        final String name = entityNameText(entity);
        final String uuid = entityUuidString(entity);
        if (name != null) {
            return name + "['" + uuid + "']";
        }
        final String simple = entity.getClass().getSimpleName();
        return (simple == null || simple.isEmpty() ? "Entity" : simple) + "['" + uuid + "']";
    }

    /** 第 101 轮：Entity/Player.getName() 的文本/字符串查询（playerName/getPlainTextName/getStringUUID）。 */
    public static String entityNameString(final Object entity) {
        return entityNameText(entity);
    }

    /** 第 101 轮：Entity.getUUID()（绑定玩家的真实 UUID）。 */
    public static Object entityUuid(final Object entity) {
        final Object sender = playerSender(entity);
        if (sender instanceof org.bukkit.entity.Player) {
            return ((org.bukkit.entity.Player) sender).getUniqueId();
        }
        return new java.util.UUID(0L, 0L);
    }

    /** 第 101 轮：Entity.getStringUUID()。 */
    public static String entityUuidString(final Object entity) {
        final Object sender = playerSender(entity);
        if (sender instanceof org.bukkit.entity.Player) {
            return ((org.bukkit.entity.Player) sender).getUniqueId().toString();
        }
        return "00000000-0000-0000-0000-000000000000";
    }

    /** 第 101 轮：Player.getGameProfile()（真实 authlib GameProfile；不可用时 null）。 */
    public static Object playerGameProfile(final Object entity) {
        final Object sender = playerSender(entity);
        if (!(sender instanceof org.bukkit.entity.Player)) {
            return null;
        }
        final org.bukkit.entity.Player p = (org.bukkit.entity.Player) sender;
        try {
            final Class<?> profile = Class.forName("com.mojang.authlib.GameProfile");
            return profile.getConstructor(java.util.UUID.class, String.class)
                    .newInstance(p.getUniqueId(), p.getName());
        } catch (Throwable t) {
            return null;
        }
    }

    /** 第 101 轮：Player.permissions() → 绑定 Bukkit 玩家的真实 PermissionSet 代理。 */
    public static Object playerPermissions(final Object player) {
        final Object sender = playerSender(player);
        if (sender instanceof org.bukkit.command.CommandSender) {
            return permissionSetFor(sender);
        }
        return permissionSetFor(player);
    }

    /** 第 101 轮：ServerPlayer.sendSystemMessage(Component) / sendSystemMessage(Component, boolean)。 */
    public static void playerSendSystemMessage(final Object serverPlayer, final Object component) {
        final Object sender = playerSender(serverPlayer);
        commandSendText(sender, component == null ? "" : componentString(component));
    }

    public static void playerSendSystemMessage(final Object serverPlayer, final Object component,
                                               final boolean overlay) {
        playerSendSystemMessage(serverPlayer, component);
    }
    /**
     * 第 102 轮：ServerGamePacketListenerImpl.send(Packet)（method_14364）。
     *
     * <p>真实 Fabric API 的 {@code ServerPlayNetworking.send(player, payload)} 在内部构造
     * {@code ClientboundCustomPayloadPacket(class_2658)} 后调用本方法；这里把载荷按 Fabric
     * {@code PayloadType} 的 codec 编码成 wire 字节，再经
     * {@link com.mcchajian.rt.NativeBridge#sendPlayPacket} 以真实 PLAY custom_payload
     * (0x18) 帧发给该玩家连接（不要求 Bukkit 插件通道注册；与 Fabric/vanilla 行为一致）。
     * 非 custom_payload 包暂未建模：明确抛 UnsupportedOperationException，不静默丢弃。
     */
    public static void connectionSendPacket(final Object handler, final Object packet) {
        if (handler == null || packet == null) {
            return;
        }
        final String packetClass = packet.getClass().getName();
        if (!packetClass.endsWith("class_2658")) {
            throw new UnsupportedOperationException("shadow: ServerGamePacketListenerImpl.send("
                    + packetClass + ") is not modeled (only ClientboundCustomPayloadPacket)");
        }
        final Object payload;
        try {
            final java.lang.reflect.Field payloadField = packet.getClass().getField("comp_1646");
            payloadField.setAccessible(true);
            payload = payloadField.get(packet);
        } catch (Throwable t) {
            throw new IllegalStateException("real-shadow: cannot read custom payload packet", t);
        }
        if (payload == null) {
            return;
        }
        final Object playerShell = connectionHandlerPlayer(handler);
        final Object sender = playerSender(playerShell);
        int target = 0;
        if (sender instanceof com.mcchajian.rt.bukkit.McPlayer) {
            target = ((com.mcchajian.rt.bukkit.McPlayer) sender).getNetworkEntityId();
        } else if (sender instanceof org.bukkit.entity.Player) {
            // 命令源等路径可能用等价的 Bukkit Player 视图：按 UUID 解析到真实在线 McPlayer，
            // 仍只对真实连接发包（不做身份猜测）。
            final java.util.UUID uuid = ((org.bukkit.entity.Player) sender).getUniqueId();
            for (com.mcchajian.rt.bukkit.McPlayer online
                    : com.mcchajian.rt.player.PlayerRegistry.online()) {
                if (online.getUniqueId().equals(uuid)) {
                    target = online.getNetworkEntityId();
                    break;
                }
            }
        }
        if (target <= 0) {
            System.out.println("[mod] fabric send skipped: handler=" + handler.getClass().getName()
                    + " playerClass=" + (playerShell == null ? "null"
                            : playerShell.getClass().getName())
                    + " senderClass=" + (sender == null ? "null" : sender.getClass().getName())
                    + " packet=" + payload.getClass().getName());
            return;
        }
        final String channel;
        final byte[] data;
        try {
            final Object[] encoded = fabricPayloadChannelBytes(payload);
            channel = (String) encoded[0];
            data = (byte[]) encoded[1];
        } catch (Throwable t) {
            throw new IllegalStateException("real-shadow: cannot encode Fabric payload "
                    + payload.getClass().getName() + ": " + t, t);
        }
        final byte[] channelBytes;
        try {
            channelBytes = channel.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        } catch (Throwable t) {
            throw new IllegalStateException("real-shadow: bad channel " + channel, t);
        }
        final java.io.ByteArrayOutputStream body = new java.io.ByteArrayOutputStream(
                16 + channelBytes.length + data.length);
        writeVarInt(body, channelBytes.length);
        body.write(channelBytes, 0, channelBytes.length);
        body.write(data, 0, data.length);
        final int sent = com.mcchajian.rt.NativeBridge.sendPlayPacket(target, 0x18, body.toByteArray());
        if (sent > 0) {
            System.out.println("[mod] fabric send channel=" + channel + " target=" + target
                    + " bytes=" + data.length + " rc=" + sent);
        } else {
            // 真实时序：Fabic JOIN 事件早于 native 为本连接创建 PlaySlot（在线槽）——
            // 此刻按 entity_id 查不到连接。与真实服务端"进服事件后可发包"语义一致：先入队，
            // 在后续 tick 槽就绪后重发（最多 60 tick；仍失败如实记录丢弃，不伪称已发送）。
            PENDING_FABRIC_SENDS.add(new PendingFabricSend(target,
                    "0x18", body.toByteArray(), channel, 0));
            System.out.println("[mod] fabric send queued channel=" + channel + " target=" + target
                    + " bytes=" + data.length + " (connection slot not ready yet)");
        }
    }

    private static final Map<Object, Object[]> PAYLOAD_CODECS =
            Collections.synchronizedMap(new java.util.IdentityHashMap<Object, Object[]>());

    /**
     * 第 102 轮：{@code CustomPacketPayload.codec(StreamEncoder, StreamDecoder)}
     * （class_8710.method_56484）真实语义。影子树里它是 C++ 占位（返回无 encoder/decoder 的
     * class_10185$_1），会让模组用 Fabric 官方方式声明的 payload CODEC 丢失编码器；这里返回
     * 一个持有真实 encoder/decoder 的 {@code class_9139} 代理：encode(B,V) → encoder 的
     * 真实 lambda（模组类里的 write 方法），decode(B) → decoder 的 lambda；其它组合子方法
     * 不做假语义（返回 proxy 自身/默认值或抛 UOE）。
     */
    public static Object customPayloadCodec(final Object encoder, final Object decoder) {
        try {
            final Class<?> codecIface = shadowClass("net/minecraft/class_9139");
            final Object proxy = java.lang.reflect.Proxy.newProxyInstance(
                    codecIface.getClassLoader(), new Class<?>[] {codecIface},
                    (p, method, args) -> {
                        final String n = method.getName();
                        switch (n) {
                            case "encode":
                                encodeFabricPayload(encoder, args[0], args[1]);
                                return null;
                            case "decode":
                                return decodeFabricPayload(decoder, args[0]);
                            case "toString":
                                return "ShadowPacketCodec[" + encoder.getClass().getName() + "]";
                            case "hashCode":
                                return System.identityHashCode(p);
                            case "equals":
                                return p == (args == null || args.length == 0 ? null : args[0]);
                            default:
                                if (method.getReturnType() == boolean.class) return Boolean.FALSE;
                                if (method.getReturnType() == int.class) return Integer.valueOf(0);
                                if (method.getReturnType() == codecIface) return p;
                                throw new UnsupportedOperationException(
                                        "shadow PacketCodec." + n + " is not modeled");
                        }
                    });
            PAYLOAD_CODECS.put(proxy, new Object[] {encoder, decoder});
            return proxy;
        } catch (RuntimeException e) {
            throw e;
        } catch (Throwable t) {
            throw new IllegalStateException("real-shadow: cannot build payload codec: " + t, t);
        }
    }

    private static void encodeFabricPayload(final Object encoder, final Object buf,
                                            final Object payload) throws Throwable {
        if (encoder == null) {
            throw new IllegalStateException("payload encoder is null");
        }
        try {
            final Class<?> encIface = Class.forName("net.minecraft.class_9143", true,
                    encoder.getClass().getClassLoader());
            // class_9143.encode(O value, T buf)：模组 lambda 的参数顺序是 (payload, buf)，
            // 与 class_9142.encode(buf, value) 相反。
            encIface.getMethod("encode", Object.class, Object.class).invoke(encoder, payload, buf);
        } catch (java.lang.reflect.InvocationTargetException ite) {
            throw ite.getCause() == null ? ite : ite.getCause();
        }
    }

    private static Object decodeFabricPayload(final Object decoder, final Object buf)
            throws Throwable {
        if (decoder == null) {
            throw new IllegalStateException("payload decoder is null");
        }
        try {
            final Class<?> decIface = Class.forName("net.minecraft.class_9141", true,
                    decoder.getClass().getClassLoader());
            return decIface.getMethod("decode", Object.class).invoke(decoder, buf);
        } catch (java.lang.reflect.InvocationTargetException ite) {
            throw ite.getCause() == null ? ite : ite.getCause();
        }
    }

    private static final class PendingFabricSend {
        final int target;
        final String packetId;
        final byte[] body;
        final String channel;
        int attempts;

        PendingFabricSend(int target, String packetId, byte[] body, String channel, int attempts) {
            this.target = target;
            this.packetId = packetId;
            this.body = body;
            this.channel = channel;
            this.attempts = attempts;
        }
    }

    private static final java.util.concurrent.ConcurrentLinkedQueue<PendingFabricSend> PENDING_FABRIC_SENDS =
            new java.util.concurrent.ConcurrentLinkedQueue<PendingFabricSend>();

    /**
     * 第 102 轮：tick 线程 flush 早于 PlaySlot 创建的出站 Fabric custom_payload
     * （JOIN 事件在 native 创建在线槽之前派发；槽就绪后按 entity_id 重发）。
     */
    public static void flushPendingFabricPackets() {
        if (PENDING_FABRIC_SENDS.isEmpty()) {
            return;
        }
        final java.util.Iterator<PendingFabricSend> it = PENDING_FABRIC_SENDS.iterator();
        while (it.hasNext()) {
            final PendingFabricSend pending = it.next();
            final int sent;
            try {
                sent = com.mcchajian.rt.NativeBridge.sendPlayPacket(pending.target, 0x18, pending.body);
            } catch (Throwable t) {
                it.remove();
                System.out.println("[mod] fabric send flush failed channel=" + pending.channel
                        + " target=" + pending.target + ": " + t);
                continue;
            }
            if (sent > 0) {
                it.remove();
                System.out.println("[mod] fabric send flushed channel=" + pending.channel
                        + " target=" + pending.target + " bytes=" + pending.body.length
                        + " attempts=" + (pending.attempts + 1));
            } else if (++pending.attempts >= 60) {
                it.remove();
                System.out.println("[mod] fabric send dropped channel=" + pending.channel
                        + " target=" + pending.target + " after " + pending.attempts
                        + " ticks (connection slot never became ready)");
            }
        }
    }

    private static void writeVarInt(final java.io.ByteArrayOutputStream out, int value) {
        while ((value & ~0x7F) != 0) {
            out.write((value & 0x7F) | 0x80);
            value >>>= 7;
        }
        out.write(value);
    }

    private static volatile Object FABRIC_PAYLOAD_REGISTRY_ACCESS;

    /**
     * 第 102 轮：Fabric {@code CustomPayload} → {channel, wire-encoded payload bytes}。
     * 通过真实 {@code PayloadTypeRegistryImpl.PLAY_S2C} 查 id 对应的 {@code PayloadType}
     * (class_8710$class_9155) codec，在 RegistryFriendlyByteBuf(class_9129) 上调用
     * PacketCodec.encode（与 Fabric 线上编码同一 codec）；不猜测 payload 字段布局。
     */
    private static Object[] fabricPayloadChannelBytes(final Object payload) throws Exception {
        final ClassLoader loader = payload.getClass().getClassLoader();
        final java.lang.reflect.Method idMethod = payload.getClass().getMethod("method_56479");
        idMethod.setAccessible(true);
        final Object idObj = idMethod.invoke(payload);
        if (idObj == null) {
            throw new IllegalStateException("payload id is null");
        }
        final java.lang.reflect.Field idField = idObj.getClass().getField("comp_2242");
        idField.setAccessible(true);
        final Object identifier = idField.get(idObj);
        final String channel = registryIdText(identifier);
        final Class<?> registryImpl = Class.forName(
                "net.fabricmc.fabric.impl.networking.PayloadTypeRegistryImpl", true, loader);
        final Object playS2C = registryImpl.getField("PLAY_S2C").get(null);
        final java.lang.reflect.Field typesField = registryImpl.getDeclaredField("packetTypes");
        typesField.setAccessible(true);
        @SuppressWarnings("unchecked")
        final java.util.Map<Object, Object> types = (java.util.Map<Object, Object>) typesField.get(playS2C);
        final Object type = types == null ? null : types.get(identifier);
        if (type == null) {
            throw new IllegalStateException("payload channel " + channel
                    + " is not registered in PayloadTypeRegistry.playS2C()");
        }
        final java.lang.reflect.Field codecField = type.getClass().getField("comp_2244");
        codecField.setAccessible(true);
        final Object codec = codecField.get(type);
        if (codec == null) {
            throw new IllegalStateException("payload channel " + channel + " has null codec");
        }
        Object registryAccess = FABRIC_PAYLOAD_REGISTRY_ACCESS;
        if (registryAccess == null) {
            registryAccess = serverRegistryAccess(null);
            FABRIC_PAYLOAD_REGISTRY_ACCESS = registryAccess;
        }
        final Class<?> byteBufClass = Class.forName("io.netty.buffer.ByteBuf", true, loader);
        final Class<?> unpooled = Class.forName("io.netty.buffer.Unpooled", true, loader);
        final Object raw = unpooled.getMethod("buffer").invoke(null);
        try {
            final Class<?> friendlyClass = Class.forName("net.minecraft.class_9129", true, loader);
            final Object buf = friendlyClass.getConstructor(byteBufClass,
                    Class.forName("net.minecraft.class_5455", true, loader))
                    .newInstance(raw, registryAccess);
            final Class<?> encoder = Class.forName("net.minecraft.class_9142", true, loader);
            encoder.getMethod("encode", Object.class, Object.class).invoke(codec, buf, payload);
            final int length = ((Number) byteBufClass.getMethod("writerIndex").invoke(raw)).intValue();
            final byte[] data = new byte[length];
            final java.lang.reflect.Method getBytes = byteBufClass.getMethod("getBytes", int.class, byte[].class);
            getBytes.invoke(raw, 0, data);
            return new Object[] {channel, data};
        } finally {
            byteBufClass.getMethod("release").invoke(raw);
        }
    }

    private static final Map<Object, Object> PLAYER_SENDERS =
            Collections.synchronizedMap(new java.util.IdentityHashMap<Object, Object>());

    public static Object playerSender(final Object serverPlayer) {
        return serverPlayer == null ? null : PLAYER_SENDERS.get(serverPlayer);
    }

    /**
     * 第 100 轮：Player.nameAndId() 真实语义。玩家壳绑定了宿主 Bukkit Player 时返回
     * class_11560(UUID, name)；无绑定玩家返回 null（不伪造身份）。
     */
    public static Object playerNameAndId(final Object serverPlayer) {
        final Object sender = playerSender(serverPlayer);
        if (!(sender instanceof org.bukkit.entity.Player)) {
            return null;
        }
        final org.bukkit.entity.Player p = (org.bukkit.entity.Player) sender;
        try {
            final Class<?> cls = shadowClass("net/minecraft/class_11560");
            return cls.getConstructor(java.util.UUID.class, String.class)
                    .newInstance(p.getUniqueId(), p.getName());
        } catch (Throwable t) {
            return null;
        }
    }

    /** 第 100 轮：读取 Position/Vec3/BlockPos 的 x/y/z 坐标（真实字段优先）。 */
    private static double[] positionCoordinates(final Object pos) {
        if (pos == null) {
            return new double[] {0.0D, 0.0D, 0.0D};
        }
        final Object x = readField(pos, "field_1352");
        final Object y = readField(pos, "field_1351");
        final Object z = readField(pos, "field_1350");
        if (x instanceof Number && y instanceof Number && z instanceof Number) {
            return new double[] {((Number) x).doubleValue(), ((Number) y).doubleValue(),
                    ((Number) z).doubleValue()};
        }
        final Object bx = readField(pos, "field_11175");
        final Object by = readField(pos, "field_11174");
        final Object bz = readField(pos, "field_11173");
        if (bx instanceof Number && by instanceof Number && bz instanceof Number) {
            return new double[] {((Number) bx).doubleValue(), ((Number) by).doubleValue(),
                    ((Number) bz).doubleValue()};
        }
        try {
            final Class<?> c = pos.getClass();
            final double px = ((Number) c.getMethod("method_10216").invoke(pos)).doubleValue();
            final double py = ((Number) c.getMethod("method_10214").invoke(pos)).doubleValue();
            final double pz = ((Number) c.getMethod("method_10215").invoke(pos)).doubleValue();
            return new double[] {px, py, pz};
        } catch (Throwable ignored) {
            return new double[] {0.0D, 0.0D, 0.0D};
        }
    }

    /** 第 100 轮：BlockPos.containing(Position) 真实语义（floor 后构造 class_2338）。 */
    public static Object blockPosContaining(final Object pos) {
        final double[] p = positionCoordinates(pos);
        try {
            final Class<?> cls = shadowClass("net/minecraft/class_2338");
            return cls.getConstructor(int.class, int.class, int.class)
                    .newInstance((int) Math.floor(p[0]), (int) Math.floor(p[1]),
                            (int) Math.floor(p[2]));
        } catch (Throwable t) {
            throw new IllegalStateException("real-shadow: BlockPos.containing failed: " + t, t);
        }
    }

    /** 第 100 轮：MinecraftServer.isSingleplayerOwner(NameAndId) —— 本宿主非 integrated server。 */
    public static boolean serverIsSingleplayerOwner(final Object server, final Object nameAndId) {
        return false;
    }

    /** 真实玩家名（ServerPlayer.getScoreboardName / getGameProfile 等命令层用）。 */
    public static String playerName(final Object serverPlayer) {
        final Object p = playerSender(serverPlayer);
        if (p instanceof org.bukkit.entity.Player) {
            return ((org.bukkit.entity.Player) p).getName();
        }
        return null;
    }

    /** CommandSourceStack.getEntity：发送者是玩家时返回绑定壳，否则 null。 */
    public static Object commandSourceEntity(final Object stack) {
        return commandSourcePlayer(stack);
    }

    /**
     * CommandSourceStack.getServer：第 100 轮起返回共享的真实 MinecraftServer 门面（见
     * {@link #serverFacade()}），让命令实现可以调用 {@code source.getServer()} 获取服务器
     * 上下文（ComputerCraft `/computercraft dump` 的 ServerContext 等）。
     */
    public static Object commandSourceServer(final Object stack) {
        return serverFacade();
    }

    /**
     * 第 100 轮：共享的 MinecraftServer 门面实例（由影子树真实 MinecraftServer 类构造；无参
     * 构造器只初始化 shadow 存储）。它只承载本运行时已建模的方法（如
     * {@code method_27050 getWorldPath}）；未建模方法仍按真实失败明确抛异常，不伪造。
     */
    public static Object serverFacade() {
        Object facade = SERVER_FACADE;
        if (facade != null) {
            return facade;
        }
        synchronized (RealShadowRuntime.class) {
            facade = SERVER_FACADE;
            if (facade != null) {
                return facade;
            }
            try {
                final Class<?> type = shadowClass("net/minecraft/server/MinecraftServer");
                facade = type.getDeclaredConstructor().newInstance();
            } catch (Throwable t) {
                throw new IllegalStateException("real-shadow: cannot create MinecraftServer facade: "
                        + t, t);
            }
            SERVER_FACADE = facade;
            return facade;
        }
    }

    private static volatile Object SERVER_FACADE;

    /**
     * 第 101 轮：MinecraftServer.registryAccess() 的真实 RegistryAccess（class_5455$class_6890）
     * 动态代理，背后是 BuiltInRegistries 的真实 Registry 句柄（builtinRegistry 代理，读写
     * RealShadowRuntime 的 RegistryData）：
     * <ul>
     *   <li>{@code lookupOrThrow/registryOrThrow}（method_46751/46762/30530）→ 对应内置注册表
     *       代理；未知 registry key 明确抛 IllegalStateException（不伪造空注册表）；</li>
     *   <li>{@code lookup}（method_46759）→ Optional.ofNullable(registry)；</li>
     *   <li>{@code listRegistryKeys}（method_55282）→ 全部内置注册表 key；</li>
     *   <li>{@code registries/listRegistries}（method_40311/62678）→ 全部真实 Registry 代理；</li>
     *   <li>{@code freeze}（method_40316）→ 自身。</li>
     * </ul>
     * 这样 SERVER_STARTING/STARTED 监听器里的 template pool / biome 等注册表查询得到真实
     * 注册表内容（含 mod onInitialize 期间注册的条目），而不是空代理返回 null。
     */
    public static Object serverRegistryAccess(final Object server) {
        try {
            final Class<?> iface = shadowClass("net/minecraft/class_5455$class_6890");
            if (!iface.isInterface()) {
                throw new IllegalStateException("class_5455$class_6890 is not an interface");
            }
            final ClassLoader loader = iface.getClassLoader();
            return java.lang.reflect.Proxy.newProxyInstance(loader, new Class<?>[] {iface},
                    (proxy, method, args) -> {
                        final String n = method.getName();
                        switch (n) {
                            case "toString":
                                return "ShadowRegistryAccess[builtin]";
                            case "hashCode":
                                return System.identityHashCode(proxy);
                            case "equals":
                                return proxy == (args == null || args.length == 0 ? null : args[0]);
                            case "method_40316": // freeze() -> Frozen
                                return proxy;
                            case "method_46751": // lookupOrThrow(ResourceKey)
                            case "method_46762": // lookupOrThrow(ResourceKey)
                            case "method_30530": // registryOrThrow(ResourceKey)
                            {
                                final Object reg = registryAccessRegistry(args == null ? null : args[0]);
                                if (reg == null) {
                                    final String dbg = args == null ? "null" : registryIdText(args[0]);
                                    final String pth = dbg != null && dbg.startsWith("minecraft:")
                                            ? dbg.substring(10) : dbg;
                                    throw new IllegalStateException("Registry " + dbg
                                            + " not found in BuiltInRegistries [path=" + pth
                                            + " mapped=" + BUILTIN_PATH_TO_FIELD.get(pth)
                                            + " keys=" + BUILTIN_PATH_TO_FIELD.size() + "]");
                                }
                                return reg;
                            }
                            case "method_46759": // lookup(ResourceKey) -> Optional<RegistryLookup>
                                return java.util.Optional.ofNullable(registryAccessRegistry(
                                        args == null ? null : args[0]));
                            case "method_58561": // HolderGetter.get(ResourceKey) -> unsupported element lookup
                                return java.util.Optional.empty();
                            case "method_55282": // listRegistryKeys() -> Stream<ResourceKey<? extends Registry>>
                                return registryAccessKeys();
                            case "method_40311": // registries() -> Stream<Registry<?>>
                            case "method_62678": // listRegistries()
                                return registryAccessAll().stream();
                            case "method_58562":
                            case "method_46763":
                                return null;
                            default:
                                if (method.getReturnType() == boolean.class) {
                                    return Boolean.FALSE;
                                }
                                if (method.getReturnType() == int.class) {
                                    return 0;
                                }
                                if (method.getReturnType() == java.util.Optional.class) {
                                    return java.util.Optional.empty();
                                }
                                if (method.getReturnType() == java.util.stream.Stream.class) {
                                    return java.util.stream.Stream.empty();
                                }
                                throw new UnsupportedOperationException(
                                        "shadow RegistryAccess." + n + " is not modeled");
                        }
                    });
        } catch (RuntimeException e) {
            throw e;
        } catch (Throwable t) {
            throw new IllegalStateException("real-shadow: cannot create RegistryAccess proxy: " + t,
                    t);
        }
    }

    /** Registry key（ResourceKey<Registry<T>>）→ 真实 BuiltInRegistries 注册表代理；未知返回 null。 */
    private static Object registryAccessRegistry(final Object key) {
        if (key == null) {
            return null;
        }
        final String id;
        try {
            id = registryIdText(key);
        } catch (RuntimeException e) {
            return null;
        }
        if (id == null) {
            return null;
        }
        final String path = id.startsWith("minecraft:") ? id.substring("minecraft:".length()) : id;
        final String field = BUILTIN_PATH_TO_FIELD.get(path);
        if (field == null) {
            // 第 105 轮：数据驱动的动态注册表（worldgen/*、enchantment 等）在真实服务端存在
            // 但内容来自数据包；本宿主原生世界生成在 C++ 侧，Java 侧未桥接条目。这里暴露
            // 真实存在的“空注册表视图”（query 不抛 not found；条目为空，不伪造内容）；
            // 自定义/未知注册表（如模组自建 thermoo:environment）仍返回 null → 明确 not found。
            if (isDynamicRegistryId(id) || isFabricDynamicRegistryId(id)) {
                // 第 133 轮：structure_set 提供真实内置 key 的 StructureSet 壳（placement 无引擎模型，
                // isStructureChunk 恒 false → getStructureLocation 恒 Optional.empty）；其余动态注册表
                // 保持既有空视图。
                if ("worldgen/structure_set".equals(path)) {
                    return structureSetRegistryProxy(key, id);
                }
                return emptyRegistryProxy(key, id);
            }
            // 第 107 轮：模组自定义注册表（如 FabricRegistryBuilder.createSimple(...).buildAndRegister()
            // 注册进 BuiltInRegistries 根注册表的 thermoo:environment）：从根注册表查找真实对象，
            // 有则返回该真实 Registry（含模组已注册条目），无则 null → 明确 not found。
            final Object custom = lookupCustomRegistry(id);
            if (custom != null) {
                return custom;
            }
            return null;
        }
        return builtinRegistryProxy(field);
    }

    private static final java.util.Map<String, Object> CUSTOM_REGISTRY_CACHE =
            new java.util.concurrent.ConcurrentHashMap<String, Object>();

    /** 从 BuiltInRegistries 根（WRITABLE_REGISTRY / REGISTRY）按 registry id 查找模组自定义注册表。 */
    private static Object lookupCustomRegistry(final String fullId) {
        final Object cached = CUSTOM_REGISTRY_CACHE.get(fullId);
        if (cached != null) {
            return cached;
        }
        try {
            final int colon = fullId.indexOf(':');
            if (colon <= 0 || colon >= fullId.length() - 1) {
                return null;
            }
            final Object loc = newIdentifier(fullId.substring(0, colon), fullId.substring(colon + 1));
            final Class<?> owner = shadowClass("net/minecraft/class_7923");
            final Class<?> rl = shadowClass("net/minecraft/class_2960");
            final Class<?> regIface = shadowClass("net/minecraft/class_2378");
            for (String field : new String[] {"field_41170", "field_41167"}) {
                final Object root;
                try {
                    root = owner.getField(field).get(null);
                } catch (Throwable ignored) {
                    continue;
                }
                if (root == null) {
                    continue;
                }
                Object value = null;
                try {
                    value = root.getClass().getMethod("method_63535", rl).invoke(root, loc);
                } catch (Throwable ignored) {
                    try {
                        final java.lang.reflect.Method getOptional = root.getClass()
                                .getMethod("method_10223", rl);
                        getOptional.setAccessible(true);
                        value = getOptional.invoke(root, loc);
                    } catch (Throwable ignored2) {
                        // try next root
                    }
                }
                if (value instanceof java.util.Optional) {
                    value = ((java.util.Optional<?>) value).orElse(null);
                }
                if (value != null && regIface.isInstance(value)) {
                    CUSTOM_REGISTRY_CACHE.put(fullId, value);
                    return value;
                }
            }
        } catch (Throwable ignored) {
            // 查找失败按未注册处理
        }
        return null;
    }

    /** 原版数据驱动（dynamic）注册表路径：Java 侧以空注册表视图暴露。 */
    private static final java.util.Set<String> DYNAMIC_REGISTRY_PATHS =
            new java.util.LinkedHashSet<String>(java.util.Arrays.asList(
                    "worldgen/biome",
                    "worldgen/configured_carver",
                    "worldgen/configured_feature",
                    "worldgen/placed_feature",
                    "worldgen/processor_list",
                    "worldgen/structure",
                    "worldgen/structure_set",
                    "worldgen/template_pool",
                    "worldgen/noise",
                    "worldgen/noise_settings",
                    "worldgen/density_function",
                    "worldgen/flat_level_generator_preset",
                    "worldgen/world_preset",
                    "worldgen/multi_noise_biome_source_parameter_list",
                    "dimension",
                    "dimension_type",
                    "enchantment",
                    "jukebox_song",
                    "painting_variant",
                    "banner_pattern",
                    "wolf_variant",
                    "cat_variant",
                    "frog_variant",
                    "chicken_variant",
                    "cow_variant",
                    "pig_variant",
                    "trim_pattern",
                    "trim_material",
                    "damage_type"));

    private static boolean isDynamicRegistryId(final String id) {
        if (id == null || !id.startsWith("minecraft:")) {
            return false;
        }
        return DYNAMIC_REGISTRY_PATHS.contains(id.substring("minecraft:".length()));
    }

    private static final java.util.Map<String, Boolean> FABRIC_DYNAMIC_REGISTRY_CACHE =
            new java.util.concurrent.ConcurrentHashMap<String, Boolean>();

    /**
     * 第 107 轮：Fabric API DynamicRegistries.register(...) 注册的模组动态注册表（如
     * thermoo:environment）：真实服务端存在（数据驱动、Java 侧未加载数据包），返回空注册表
     * 视图而非 not found。读取 DynamicRegistriesImpl 的公开 key 集合（不猜测、不伪造条目）。
     */
    private static boolean isFabricDynamicRegistryId(final String fullId) {
        final Boolean cached = FABRIC_DYNAMIC_REGISTRY_CACHE.get(fullId);
        if (cached != null) {
            return cached.booleanValue();
        }
        boolean found = false;
        try {
            final ClassLoader cl = Thread.currentThread().getContextClassLoader();
            final Class<?> impl = Class.forName(
                    "net.fabricmc.fabric.impl.registry.sync.DynamicRegistriesImpl", true, cl);
            for (String fieldName : new String[] {"DYNAMIC_REGISTRY_KEYS",
                    "FABRIC_DYNAMIC_REGISTRY_KEYS"}) {
                final Object set;
                try {
                    set = impl.getField(fieldName).get(null);
                } catch (Throwable ignored) {
                    continue;
                }
                if (set instanceof java.lang.Iterable) {
                    for (Object key : (java.lang.Iterable<?>) set) {
                        try {
                            if (fullId.equals(registryIdText(key))) {
                                found = true;
                                break;
                            }
                        } catch (Throwable ignored) {
                            // continue
                        }
                    }
                }
                if (found) {
                    break;
                }
            }
        } catch (Throwable ignored) {
            // Fabric API 不在类路径（自测/最小宿主）：按未注册处理
        }
        FABRIC_DYNAMIC_REGISTRY_CACHE.put(fullId, Boolean.valueOf(found));
        return found;
    }

    private static final java.util.Map<String, Object> DYNAMIC_REGISTRY_PROXIES =
            new java.util.concurrent.ConcurrentHashMap<String, Object>();

    /**
     * 第 105 轮：空动态注册表真实视图（实现 class_2378 Registry 接口）。
     * 保留真实 key、迭代/集合/查询为空、getValueOrThrow 明确抛缺失；不伪造任何条目。
     */
    private static Object emptyRegistryProxy(final Object key, final String id) {
        final Object existing = DYNAMIC_REGISTRY_PROXIES.get(id);
        if (existing != null) {
            return existing;
        }
        try {
            final Class<?> iface = shadowClass("net/minecraft/class_2378");
            if (!iface.isInterface()) {
                throw new IllegalStateException("class_2378 is not an interface");
            }
            final ClassLoader loader = iface.getClassLoader();
            final Object proxy = java.lang.reflect.Proxy.newProxyInstance(loader,
                    new Class<?>[] {iface}, (p, method, args) -> {
                        final String n = method.getName();
                        final Class<?> rt = method.getReturnType();
                        switch (n) {
                            case "toString":
                                return "ShadowRegistry[empty:" + id + "]";
                            case "hashCode":
                                return id.hashCode();
                            case "equals":
                                return p == (args == null || args.length == 0 ? null : args[0]);
                            case "iterator":
                                return java.util.Collections.emptyIterator();
                            case "method_46765": // key()
                                return key;
                            case "method_40276": // freeze()
                                return p;
                            case "method_10250": // containsKey(ResourceLocation)
                            case "method_35842": // containsKey(ResourceKey)
                                return Boolean.FALSE;
                            case "method_10223": // get(ResourceLocation)
                            case "method_17966": // getOptional(ResourceLocation)
                            case "method_31189": // getOptional(ResourceKey)
                            case "method_40265": // get(int)
                            case "method_60385": // getAny()
                            case "method_10240": // getRandom(RandomSource)
                            case "method_29113": // getResourceKey(T)
                                return java.util.Optional.empty();
                            case "method_31140": // getValueOrThrow(ResourceKey)
                                throw new IllegalStateException(
                                        "Missing element in empty registry " + id);
                            case "method_29107": // getValue(ResourceKey)
                            case "method_63535": // getValue(ResourceLocation)
                            case "method_10221": // getKey(T)
                            case "method_40269": // createIntrusiveHolder
                            case "method_47983": // wrapAsHolder
                            case "method_40295": // asHolderIdMap
                            case "method_39673": // byNameCodec
                            case "method_40294": // holderByNameCodec
                                return null;
                            case "method_10235": // keySet()
                            case "method_29722": // entrySet()
                            case "method_42021": // registryKeySet()
                            case "method_40272": // getTags() -> Stream
                                return "method_40272".equals(n)
                                        ? java.util.stream.Stream.empty()
                                        : java.util.Collections.emptySet();
                            case "method_10220": // stream()
                            case "keys":
                                return java.util.stream.Stream.empty();
                            case "method_40286": // getTagOrEmpty(TagKey)
                                return java.util.Collections.emptyList();
                            case "method_10206": // getId(T)
                                return -1;
                            case "method_10230":
                            case "method_39197":
                            case "method_10226":
                            case "method_47984":
                            case "method_47985":
                                return null;
                            default:
                                break;
                        }
                        if (rt == boolean.class) {
                            return Boolean.FALSE;
                        }
                        if (rt == int.class) {
                            return 0;
                        }
                        if (rt == long.class) {
                            return 0L;
                        }
                        if (rt == double.class) {
                            return 0.0d;
                        }
                        if (rt == float.class) {
                            return 0.0f;
                        }
                        if (rt == void.class) {
                            return null;
                        }
                        if (java.util.Optional.class.isAssignableFrom(rt)) {
                            return java.util.Optional.empty();
                        }
                        if (java.util.stream.Stream.class.isAssignableFrom(rt)) {
                            return java.util.stream.Stream.empty();
                        }
                        if (java.util.Collection.class.isAssignableFrom(rt)) {
                            return java.util.Collections.emptyList();
                        }
                        if (java.lang.Iterable.class.isAssignableFrom(rt)) {
                            return java.util.Collections.emptyList();
                        }
                        return null;
                    });
            DYNAMIC_REGISTRY_PROXIES.put(id, proxy);
            return proxy;
        } catch (RuntimeException e) {
            throw e;
        } catch (Throwable t) {
            throw new IllegalStateException("real-shadow: cannot create empty registry proxy "
                    + id + ": " + t, t);
        }
    }

    // ---- 第 133 轮：structure_set 注册表（真实内置 key 的 StructureSet 壳；无结构放置引擎） ----
    /**
     * {@code minecraft:worldgen/structure_set} 的只读注册表代理：对 BuiltinStructureSets 的 20 个
     * 真实 key 返回真实的 {@code StructureSet} shadow 实例（空结构列表位置由 C++ placement 模型承载）；
     * 未知 key getValue 返回 null / getOptional 返回 empty，不伪造条目。
     */
    private static Object structureSetRegistryProxy(final Object key, final String id) {
        final Object existing = DYNAMIC_REGISTRY_PROXIES.get(id);
        if (existing != null) {
            return existing;
        }
        try {
            final Class<?> iface = shadowClass("net/minecraft/class_2378");
            if (!iface.isInterface()) {
                throw new IllegalStateException("class_2378 is not an interface");
            }
            final Class<?> setCls = shadowClass("net/minecraft/class_7059");
            final Class<?> keyCls = shadowClass("net/minecraft/class_5321");
            final java.util.LinkedHashMap<String, Object> values = new java.util.LinkedHashMap<>();
            // StructureSet 壳的 hashCode/equals 尚未实现（native 未 curated）；反查表必须按身份，
            // 不能用 HashMap（否则代理构建时 put(set, key) 会触发 StructureSet#hashCode UOE）。
            final java.util.IdentityHashMap<Object, Object> keysByValue =
                    new java.util.IdentityHashMap<>();
            final java.util.IdentityHashMap<Object, Object> idsByValue =
                    new java.util.IdentityHashMap<>();
            for (final String[] pair : BUILTIN_STRUCTURE_SET_FIELDS) {
                final Object set = setCls.getDeclaredConstructor().newInstance();
                final Object rk = newResourceKey(keyCls, "minecraft:worldgen/structure_set",
                        "minecraft:" + pair[1]);
                final Object identifier = keyCls.getMethod("getField_25138").invoke(rk);
                values.put("minecraft:" + pair[1], set);
                keysByValue.put(set, rk);
                idsByValue.put(set, identifier);
            }
            final Object proxy = java.lang.reflect.Proxy.newProxyInstance(iface.getClassLoader(),
                    new Class<?>[] {iface}, (p, method, args) -> {
                        final String n = method.getName();
                        final Class<?> rt = method.getReturnType();
                        final Object arg0 = args == null || args.length == 0 ? null : args[0];
                        switch (n) {
                            case "toString":
                                return "ShadowRegistry[structure_set:" + values.size() + "]";
                            case "hashCode":
                                return id.hashCode();
                            case "equals":
                                return p == arg0;
                            case "iterator":
                                return values.values().iterator();
                            case "method_46765": // registryKey()
                            case "method_40276": // freeze()
                                return key;
                            case "method_29107": // getValue(ResourceKey)
                            case "method_63535": // getValue(ResourceLocation)
                            {
                                final String k = arg0 == null ? null : registryIdText(arg0);
                                return k == null ? null : values.get(k);
                            }
                            case "method_31189": // getOptional(ResourceKey)
                            case "method_17966": // getOptional(ResourceLocation)
                            {
                                final String k = arg0 == null ? null : registryIdText(arg0);
                                return java.util.Optional.ofNullable(k == null ? null : values.get(k));
                            }
                            case "method_35842": // containsKey(ResourceKey)
                            case "method_10250": // containsKey(ResourceLocation)
                            {
                                final String k = arg0 == null ? null : registryIdText(arg0);
                                return k != null && values.containsKey(k);
                            }
                            case "method_31140": // getValueOrThrow(ResourceKey)
                            {
                                final String k = arg0 == null ? null : registryIdText(arg0);
                                final Object v = k == null ? null : values.get(k);
                                if (v == null) {
                                    throw new IllegalStateException("Missing element in registry "
                                            + id + ": " + k);
                                }
                                return v;
                            }
                            case "method_10221": // getKey(T) -> Identifier
                                return idsByValue.get(arg0);
                            case "method_29113": // getResourceKey(T) -> Optional<ResourceKey>
                                return java.util.Optional.ofNullable(keysByValue.get(arg0));
                            case "method_10235": // keySet()
                            case "method_42021": // registryKeySet()
                            {
                                // ResourceKey 的 hashCode/equals 也未建模；用身份集合避免对其取哈希。
                                final java.util.Set<Object> ks =
                                        java.util.Collections.newSetFromMap(
                                                new java.util.IdentityHashMap<>());
                                ks.addAll(keysByValue.values());
                                return java.util.Collections.unmodifiableSet(ks);
                            }
                            case "method_29722": // entrySet()
                            {
                                final java.util.Set<Object> es =
                                        java.util.Collections.newSetFromMap(
                                                new java.util.IdentityHashMap<>());
                                for (final java.util.Map.Entry<String, Object> e
                                        : values.entrySet()) {
                                    final Object v = e.getValue();
                                    es.add(new java.util.AbstractMap.SimpleImmutableEntry<>(
                                            keysByValue.get(v), v));
                                }
                                return java.util.Collections.unmodifiableSet(es);
                            }
                            case "method_10220": // stream()
                            case "keys":
                                return values.values().stream();
                            case "method_40272": // getTags() -> Stream
                                return java.util.stream.Stream.empty();
                            case "method_40286": // getTagOrEmpty(TagKey)
                                return java.util.Collections.emptyList();
                            case "method_10206": // getId(T)
                                return -1;
                            case "method_10230":
                            case "method_39197":
                            case "method_10226":
                            case "method_47984":
                            case "method_47985":
                            case "method_40269":
                            case "method_47983":
                            case "method_40295":
                            case "method_39673":
                            case "method_40294":
                                return null;
                            default:
                                break;
                        }
                        if (rt == boolean.class) {
                            return Boolean.FALSE;
                        }
                        if (rt == int.class) {
                            return 0;
                        }
                        if (rt == long.class) {
                            return 0L;
                        }
                        if (rt == double.class) {
                            return 0.0d;
                        }
                        if (rt == float.class) {
                            return 0.0f;
                        }
                        if (rt == void.class) {
                            return null;
                        }
                        if (java.util.Optional.class.isAssignableFrom(rt)) {
                            return java.util.Optional.empty();
                        }
                        if (java.util.stream.Stream.class.isAssignableFrom(rt)) {
                            return java.util.stream.Stream.empty();
                        }
                        if (java.util.Collection.class.isAssignableFrom(rt)) {
                            return java.util.Collections.emptyList();
                        }
                        if (java.lang.Iterable.class.isAssignableFrom(rt)) {
                            return java.util.Collections.emptyList();
                        }
                        return null;
                    });
            DYNAMIC_REGISTRY_PROXIES.put(id, proxy);
            return proxy;
        } catch (RuntimeException e) {
            throw e;
        } catch (Throwable t) {
            throw new IllegalStateException("real-shadow: cannot create structure_set registry proxy "
                    + id + ": " + t, t);
        }
    }

    private static Object builtinRegistryProxy(final String field) {
        try {
            final Class<?> owner = shadowClass("net/minecraft/class_7923");
            final Class<?> type = owner.getField(field).getType();
            return builtinRegistry(type, field);
        } catch (Throwable t) {
            throw new IllegalStateException("real-shadow: cannot resolve builtin registry "
                    + field + ": " + t, t);
        }
    }

    /** 全部内置注册表 key（ResourceKey<Registry<?>>），按 BUILTIN_FIELDS 顺序。 */
    private static java.util.stream.Stream<Object> registryAccessKeys() {
        try {
            final Class<?> keyClass = shadowClass("net/minecraft/class_5321");
            final java.util.List<Object> keys = new java.util.ArrayList<Object>();
            final java.util.Set<String> seen = new java.util.LinkedHashSet<String>();
            for (String path : BUILTIN_PATH_TO_FIELD.keySet()) {
                if (!seen.add(path)) {
                    continue;
                }
                keys.add(newResourceKey(keyClass, "minecraft:root", "minecraft:" + path));
            }
            // 动态注册表同样存在于 RegistryAccess 的 key 集合（空视图；见 emptyRegistryProxy）。
            for (String path : DYNAMIC_REGISTRY_PATHS) {
                if (!seen.add(path)) {
                    continue;
                }
                keys.add(newResourceKey(keyClass, "minecraft:root", "minecraft:" + path));
            }
            return keys.stream();
        } catch (Throwable t) {
            throw new IllegalStateException("real-shadow: cannot list registry keys: " + t, t);
        }
    }

    private static volatile java.util.List<Object> ALL_BUILTIN_REGISTRIES;

    /** 全部内置注册表代理（惰性构建一次；真实 RegistryData 句柄）。 */
    private static java.util.List<Object> registryAccessAll() {
        java.util.List<Object> all = ALL_BUILTIN_REGISTRIES;
        if (all != null) {
            return all;
        }
        synchronized (RealShadowRuntime.class) {
            all = ALL_BUILTIN_REGISTRIES;
            if (all != null) {
                return all;
            }
            final java.util.List<Object> built = new java.util.ArrayList<Object>();
            final java.util.Set<String> seen = new java.util.LinkedHashSet<String>();
            for (String field : BUILTIN_PATH_TO_FIELD.values()) {
                if (!seen.add(field)) {
                    continue;
                }
                built.add(builtinRegistryProxy(field));
            }
            final Class<?> keyClass = shadowClass("net/minecraft/class_5321");
            for (String path : DYNAMIC_REGISTRY_PATHS) {
                if (!seen.add("dynamic:" + path)) {
                    continue;
                }
                final Object key = newResourceKey(keyClass, "minecraft:root",
                        "minecraft:" + path);
                built.add(emptyRegistryProxy(key, "minecraft:" + path));
            }
            ALL_BUILTIN_REGISTRIES = built;
            return built;
        }
    }

    /**
     * 第 100 轮：MinecraftServer.getWorldPath(LevelResource) 真实语义。返回宿主世界目录
     * {@code world/<LevelResource.field_24189>}（相对进程工作目录；重型进服 cwd 即世界根），
     * 并确保目录存在；LevelResource 目录名非法时回退到世界根。
     */
    public static Object serverWorldPath(final Object server, final Object resource) {
        String name = "";
        if (resource != null) {
            try {
                final java.lang.reflect.Field f = fieldOrNull(resource.getClass(), "field_24189");
                if (f != null) {
                    final Object v = f.get(resource);
                    if (v != null) {
                        name = String.valueOf(v).trim();
                    }
                }
            } catch (ReflectiveOperationException | RuntimeException ignored) {
                name = "";
            }
        }
        if (name.isEmpty() || name.contains("..") || name.contains("/") || name.contains("\\")) {
            name = "";
        }
        java.nio.file.Path dir = java.nio.file.Path.of("world").toAbsolutePath().normalize();
        if (!name.isEmpty()) {
            dir = dir.resolve(name);
        }
        try {
            java.nio.file.Files.createDirectories(dir);
        } catch (java.io.IOException ignored) {
            // 路径只读/不可创建时仍返回路径；调用方会得到真实 IO 失败
        }
        return dir;
    }

    /** Commands.literal(String) → 真实 Brigadier LiteralArgumentBuilder。 */
    public static Object commandsLiteral(final String name) {
        return com.mojang.brigadier.builder.LiteralArgumentBuilder.literal(name);
    }

    /** Commands.argument(String, ArgumentType) → 真实 Brigadier RequiredArgumentBuilder。 */
    public static Object commandsArgument(final String name,
                                          final com.mojang.brigadier.arguments.ArgumentType<?> type) {
        return com.mojang.brigadier.builder.RequiredArgumentBuilder.argument(name, type);
    }

    /** Commands.hasPermission(PermissionCheck) → 真实 PermissionProviderCheck（Predicate）。 */
    public static Object commandsHasPermission(final Object check) {
        try {
            final ClassLoader cl = shadowClass("net/minecraft/class_2168").getClassLoader();
            final Class<?> cls = Class.forName("net.minecraft.class_12095", true, cl);
            final Object holder = cls.getDeclaredConstructor().newInstance();
            try {
                cls.getField("comp_4945").set(holder, check);
            } catch (NoSuchFieldException ignored) {
                // side map below
            }
            PERMISSION_CHECKS.put(holder, check);
            return holder;
        } catch (Throwable t) {
            throw new IllegalStateException("real-shadow: Commands.hasPermission failed: " + t, t);
        }
    }

    /** PermissionSet（class_12096）绑定到 Bukkit sender（每个 stack 稳定同一句柄）。 */
    public static Object commandSourcePermissions(final Object stack) {
        if (stack != null) {
            final Object cached = STACK_PERMISSION_SETS.get(stack);
            if (cached != null) {
                return cached;
            }
        }
        final Object sender = commandSourceSender(stack);
        final Object set = permissionSetFor(sender);
        if (stack != null) {
            STACK_PERMISSION_SETS.put(stack, set);
        }
        return set;
    }

    private static final Map<Object, Object> STACK_PERMISSION_SETS =
            Collections.synchronizedMap(new java.util.IdentityHashMap<Object, Object>());

    /**
     * PermissionSet（class_12096 是接口）→ 真实绑定到 Bukkit sender 的 JDK Proxy 句柄：
     * hasPermission(Permission) 查 sender 权限；union 返回自身；不伪造权限。
     */
    private static Object permissionSetFor(final Object sender) {
        try {
            final ClassLoader cl = shadowClass("net/minecraft/class_2168").getClassLoader();
            final Class<?> iface = Class.forName("net.minecraft.class_12096", true, cl);
            final Object proxy = java.lang.reflect.Proxy.newProxyInstance(iface.getClassLoader(),
                    new Class<?>[] { iface }, (proxyObj, method, args) -> {
                        final String name = method.getName();
                        switch (name) {
                            case "hasPermission":
                                return Boolean.valueOf(permissionSetHasPermission(proxyObj, args[0]));
                            case "method_75034": // union
                                return proxyObj;
                            case "toString":
                                return "PermissionSet[" + sender + "]";
                            case "hashCode":
                                return Integer.valueOf(System.identityHashCode(proxyObj));
                            case "equals":
                                return Boolean.valueOf(proxyObj == (args == null || args.length == 0
                                        ? null : args[0]));
                            default:
                                throw new UnsupportedOperationException(
                                        "real-shadow PermissionSet." + name + " is not implemented");
                        }
                    });
            PERMISSION_CHECKS.put(proxy, sender);
            return proxy;
        } catch (Throwable t) {
            throw new IllegalStateException("real-shadow: PermissionSet creation failed: " + t, t);
        }
    }

    /** PermissionSet.hasPermission(Permission)：真实查询 Bukkit sender 权限。 */
    public static boolean permissionSetHasPermission(final Object set, final Object permission) {
        final Object sender = PERMISSION_CHECKS.get(set);
        if (sender == null) {
            return false;
        }
        final String name = permissionName(permission);
        if (name == null) {
            return false;
        }
        try {
            return Boolean.TRUE.equals(sender.getClass().getMethod("hasPermission", String.class)
                    .invoke(sender, name));
        } catch (Throwable t) {
            return false;
        }
    }

    public static Object permissionSetUnion(final Object set, final Object other) {
        return set;
    }

    /** Permission（class_12087）→ 权限字符串（Identifier 文本，'/'→'.'）。 */
    public static String permissionName(final Object permission) {
        if (permission == null) {
            return null;
        }
        final Object id = readField(permission, "comp_4942");
        if (id == null) {
            return null;
        }
        final String text = registryIdText(id);
        final int colon = text.indexOf(':');
        final String plain = colon >= 0 ? text.substring(colon + 1) : text;
        return plain.replace('/', '.');
    }

    /** PermissionCheck.check(PermissionSet) 真实语义。 */
    public static boolean permissionCheckCheck(final Object check, final Object set) {
        if (check == null) {
            return false;
        }
        if (check.getClass().getName().endsWith("class_12091")) {
            return true; // AlwaysPass
        }
        if (check instanceof PermissionLevel) {
            final Object sender = set == null ? null : PERMISSION_CHECKS.get(set);
            return ((PermissionLevel) check).allowed(sender);
        }
        final Object mapped = PERMISSION_CHECKS.get(check);
        if (mapped instanceof PermissionLevel) {
            final Object sender = PERMISSION_CHECKS.get(set);
            return ((PermissionLevel) mapped).allowed(
                    sender instanceof org.bukkit.command.CommandSender ? sender : null);
        }
        final Object perm = readField(check, "comp_4944");
        if (perm != null) {
            return permissionSetHasPermission(set, perm);
        }
        final Object test = readField(check, "comp_4945");
        if (test != null) {
            return permissionCheckTest(check, set);
        }
        return false;
    }

    /**
     * PermissionProviderCheck.test(Object)：Brigadier requires 传递的是 CommandSourceStack
     * （class_2168），PermissionCheck.check 传递的是 PermissionSet；两种都接受。
     */
    public static boolean permissionCheckTest(final Object check, final Object arg) {
        final Object inner = PERMISSION_CHECKS.get(check);
        final Object target = inner != null ? inner : readField(check, "comp_4945");
        if (target == null) {
            return false;
        }
        if (arg != null && arg.getClass().getName().endsWith("class_2168")) {
            return permissionCheckCheck(target, commandSourcePermissions(arg));
        }
        return permissionCheckCheck(target, arg);
    }

    /** 创建真实 Permission（class_12087$class_12088）对象：Identifier("minecraft", path) 写入 comp_4942。 */
    public static Object newPermission(final String path) {
        try {
            final ClassLoader cl = shadowClass("net/minecraft/class_2168").getClassLoader();
            final Class<?> permCls = Class.forName("net.minecraft.class_12087$class_12088", true, cl);
            final Object perm = permCls.getDeclaredConstructor().newInstance();
            final Class<?> idCls = Class.forName("net.minecraft.class_2960", true, cl);
            Object id;
            try {
                id = idCls.getConstructor(String.class, String.class)
                        .newInstance("minecraft", path);
            } catch (NoSuchMethodException noCtor) {
                id = newIdentifier("minecraft", path);
            }
            try {
                permCls.getField("comp_4942").set(perm, id);
            } catch (Throwable ignored) {
                // plain field is the authoritative mirror
            }
            try {
                permCls.getMethod("setComp_4942", idCls).invoke(perm, id);
            } catch (Throwable ignored) {
                // slot mirror optional
            }
            return perm;
        } catch (Throwable t) {
            throw new IllegalStateException("real-shadow: newPermission failed: " + t, t);
        }
    }

    /** DispenserBlock 注册行为静态表（class_2315.field_10919 = DISPENSER_REGISTRY）：真实 Map。 */
    public static void dispenserRegistryInit(final Object registry, final Object itemLike,
                                             final Object behavior) {
        java.util.Map<Object, Object> map = null;
        if (registry instanceof java.util.Map) {
            @SuppressWarnings("unchecked")
            final java.util.Map<Object, Object> m = (java.util.Map<Object, Object>) registry;
            map = m;
        }
        if (map == null) {
            map = DISPENSER_REGISTRY;
        }
        if (itemLike != null && behavior != null) {
            map.put(itemLike, behavior);
        }
    }

    private static final java.util.Map<Object, Object> DISPENSER_REGISTRY =
            java.util.Collections.synchronizedMap(new java.util.LinkedHashMap<Object, Object>());

    /** 取 DispenserBlock.DISPENSER_REGISTRY（字段未播种时用运行时真实 Map）。 */
    public static Object dispenserRegistry(final Object registry) {
        return registry instanceof java.util.Map ? registry : DISPENSER_REGISTRY;
    }

    // ---------------------------------------------------------------------
    // 9.6 EnvironmentAttribute / Builder（thermoo/frostiful 环境属性；真实 builder 链，非占位）
    // ---------------------------------------------------------------------

    /** EnvironmentAttribute.builder(AttributeType) → 真实 Builder（field_63718=type）。 */
    public static Object environmentAttributeBuilder(final Object type) {
        try {
            final ClassLoader cl = shadowClass("net/minecraft/class_2168").getClassLoader();
            final Class<?> b = Class.forName("net.minecraft.class_12197$class_12198", true, cl);
            final Object builder = b.getDeclaredConstructor().newInstance();
            writePlainField(builder, "field_63718", type);
            writeSlot(builder, "setField_63718", "field_63718",
                    Class.forName("net.minecraft.class_12192", false, cl), type);
            return builder;
        } catch (Throwable t) {
            throw new IllegalStateException("real-shadow: EnvironmentAttribute.builder failed: " + t, t);
        }
    }

    /** Builder.defaultValue(Object) → 写 field_63719 并返回 this。 */
    public static Object environmentAttributeBuilderDefault(final Object self, final Object value) {
        writePlainField(self, "field_63719", value);
        writeSlot(self, "setField_63719", "field_63719", Object.class, value);
        return self;
    }

    /** Builder.valueRange(AttributeRange) → 写 field_63720 并返回 this。 */
    public static Object environmentAttributeBuilderRange(final Object self, final Object range) {
        writePlainField(self, "field_63720", range);
        try {
            writeSlot(self, "setField_63720", "field_63720",
                    range == null ? Object.class : range.getClass(), range);
        } catch (Throwable ignored) {
            // plain field is the authoritative mirror for range
        }
        return self;
    }

    /** Builder 的三个布尔 toggle（syncable/gameplay/...）→ 按字段写并返回 this。 */
    public static Object environmentAttributeBuilderFlag(final Object self, final String field,
                                                           final String setter, final boolean value) {
        try {
            self.getClass().getField(field).setBoolean(self, value);
        } catch (Throwable ignored) {
            // slot path below
        }
        try {
            self.getClass().getMethod(setter, boolean.class).invoke(self, value);
        } catch (Throwable ignored) {
            // best-effort
        }
        return self;
    }

    /** Builder.build() → 真实 EnvironmentAttribute（构造器 (type, default, range, flags)）。 */
    public static Object environmentAttributeBuild(final Object self) {
        try {
            final ClassLoader cl = shadowClass("net/minecraft/class_2168").getClassLoader();
            final Object type = readField(self, "field_63718");
            final Object def = readField(self, "field_63719");
            final Object range = readField(self, "field_63720");
            final boolean syncable = Boolean.TRUE.equals(readField(self, "field_63722"));
            final boolean gameplay = Boolean.TRUE.equals(readField(self, "field_63723"));
            final boolean persistent = Boolean.TRUE.equals(readField(self, "field_63721"));
            final Class<?> attrCls = Class.forName("net.minecraft.class_12197", true, cl);
            for (java.lang.reflect.Constructor<?> c : attrCls.getDeclaredConstructors()) {
                if (c.getParameterCount() == 6) {
                    c.setAccessible(true);
                    final Object attr = c.newInstance(type, def, range, syncable, gameplay, persistent);
                    // 同时写 plain 字段（生成类字段镜像）+ 槽，保证 accessor 双路径一致
                    try {
                        attrCls.getField("field_63712").set(attr, type);
                        attrCls.getField("field_63713").set(attr, def);
                        attrCls.getField("field_63714").set(attr, range);
                        attrCls.getField("field_63715").setBoolean(attr, persistent);
                        attrCls.getField("field_63716").setBoolean(attr, syncable);
                        attrCls.getField("field_63717").setBoolean(attr, gameplay);
                    } catch (Throwable ignored) {
                        // plain mirrors optional
                    }
                    return attr;
                }
            }
            throw new IllegalStateException("no 6-arg EnvironmentAttribute ctor");
        } catch (Throwable t) {
            throw new IllegalStateException("real-shadow: EnvironmentAttribute.Builder.build failed: " + t, t);
        }
    }

    /**
     * EnvironmentAttribute.Builder 的 toggle 方法：按方法名/默认字段映射到 builder 的三个布尔字段
     * （field_63722/63723/63721），写 plain+槽并返回 this（真实不可变构建链）。
     */
    public static Object environmentAttributeBuilderToggle0(final Object self) {
        return envAttrBuilderToggle(self, "field_63722", "setField_63722");
    }

    public static Object environmentAttributeBuilderToggle1(final Object self) {
        return envAttrBuilderToggle(self, "field_63723", "setField_63723");
    }

    public static Object environmentAttributeBuilderToggle2(final Object self) {
        return envAttrBuilderToggle(self, "field_63721", "setField_63721");
    }

    private static Object envAttrBuilderToggle(final Object self, final String field,
                                               final String setter) {
        try {
            self.getClass().getField(field).setBoolean(self, true);
        } catch (Throwable ignored) {
            // slot path below
        }
        try {
            self.getClass().getMethod(setter, boolean.class).invoke(self, true);
        } catch (Throwable ignored) {
            // best-effort
        }
        return self;
    }

    public static Object envAttrFieldDefault(final Object attr) {
        return envAttrFieldChecked(attr, "field_63713", "getField_63713");
    }

    public static Object envAttrFieldType(final Object attr) {
        return envAttrFieldChecked(attr, "field_63712", "getField_63712");
    }

    /** plain 字段优先、槽 getter 兜底（生成类同时提供 public 字段与 getField_* 访问器）。 */
    private static Object envAttrFieldChecked(final Object attr, final String field,
                                              final String getter) {
        if (attr == null) {
            return null;
        }
        final Object plain = readField(attr, field);
        if (plain != null) {
            return plain;
        }
        final Object slot = callFieldGetter(attr, getter);
        if (slot != null) {
            return slot;
        }
        return envAttrField(attr, field);
    }

    public static boolean envAttrFlag(final Object attr) {
        return envAttrBool(attr, "field_63716") || envAttrBool(attr, "field_63717")
                || envAttrBool(attr, "field_63715");
    }

    public static Object envAttrSanitize(final Object attr, final Object value) {
        return value;
    }

    public static Object envAttrValueCodec(final Object attr) {
        try {
            return Class.forName("com.mojang.serialization.Codec").getField("STRING").get(null);
        } catch (Throwable t) {
            return null;
        }
    }

    public static String envAttrToString(final Object attr) {
        final Object type = envAttrFieldType(attr);
        return "EnvironmentAttribute[" + (type == null ? "?" : type.getClass().getSimpleName())
                + "@" + Integer.toHexString(System.identityHashCode(attr)) + "]";
    }

    /** EnvironmentAttribute 实例访问器（type/defaultValue/range/flags）。 */
    public static Object envAttrField(final Object attr, final String field) {
        if (attr == null) {
            return null;
        }
        final Object plain = readField(attr, field);
        if (plain != null) {
            return plain;
        }
        try {
            final String getter = "get" + Character.toUpperCase(field.charAt(0)) + field.substring(1);
            final java.lang.reflect.Method m = attr.getClass().getMethod(getter);
            return m.invoke(attr);
        } catch (Throwable ignored) {
            return null;
        }
    }

    public static boolean envAttrBool(final Object attr, final String field) {
        final Object v = readField(attr, field);
        if (v instanceof Boolean) {
            return ((Boolean) v).booleanValue();
        }
        try {
            final String getter = "get" + Character.toUpperCase(field.charAt(0)) + field.substring(1);
            final Object r = attr.getClass().getMethod(getter).invoke(attr);
            return Boolean.TRUE.equals(r);
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** 创建 ArgumentType 真实壳（如 EntityArgument.player/entity 等静态工厂）：供命令构建期使用。 */
    public static Object newArgumentShell() {
        try {
            final ClassLoader cl = shadowClass("net/minecraft/class_2168").getClassLoader();
            final Class<?> cls = Class.forName("net.minecraft.class_2191", true, cl);
            return cls.getDeclaredConstructor().newInstance();
        } catch (Throwable t) {
            throw new IllegalStateException("real-shadow: newArgumentShell failed: " + t, t);
        }
    }

    /** 由 ModContentBridge 播种 Commands.LEVEL_* 时登记一个权限检查对象。 */
    public static Object newPermissionLevelCheck(final String permissionName) {
        try {
            final ClassLoader cl = shadowClass("net/minecraft/class_2168").getClassLoader();
            final Class<?> permCls = Class.forName("net.minecraft.class_12087$class_12088", true, cl);
            final Object perm = permCls.getDeclaredConstructor().newInstance();
            final Class<?> idCls = Class.forName("net.minecraft.class_2960", true, cl);
            Object id = null;
            try {
                id = idCls.getConstructor(String.class, String.class)
                        .newInstance("minecraft", permissionName);
            } catch (NoSuchMethodException noCtor) {
                id = newIdentifier("minecraft", permissionName);
            }
            try {
                permCls.getField("comp_4942").set(perm, id);
            } catch (Throwable ignored) {
                // side map only
            }
            final Class<?> checkCls = Class.forName("net.minecraft.class_12090$class_12092", true, cl);
            final Object check = checkCls.getDeclaredConstructor().newInstance();
            try {
                checkCls.getField("comp_4944").set(check, perm);
            } catch (Throwable ignored) {
                // side map only
            }
            PERMISSION_CHECKS.put(check, new PermissionLevel(permissionName));
            return check;
        } catch (Throwable t) {
            throw new IllegalStateException("real-shadow: newPermissionLevelCheck failed: " + t, t);
        }
    }

    /** 权限等级标记：按名称映射到宿主命令权（LEVEL_ALL → 总是允许）。 */
    private static final class PermissionLevel {
        final String name;

        PermissionLevel(final String name) {
            this.name = name;
        }

        boolean allowed(final Object sender) {
            if (name == null || name.endsWith("all") || name.endsWith("always")) {
                return true;
            }
            if (sender == null) {
                return false;
            }
            try {
                if (Boolean.TRUE.equals(sender.getClass().getMethod("isOp").invoke(sender))) {
                    return true;
                }
                // 宿主权限名与 vanilla 权限等级不是同一套：非 OP 一律拒绝，不伪造等级。
                return Boolean.TRUE.equals(sender.getClass().getMethod("hasPermission", String.class)
                        .invoke(sender, "minecraft.command.gamemaster"));
            } catch (Throwable t) {
                return false;
            }
        }
    }

    /** 真实命令源 stack 构建（ModContentBridge / 探针用）：绑定 sender + 坐标。 */
    public static Object newCommandSourceStack(final Object sender, final double x,
                                               final double y, final double z) {
        try {
            final ClassLoader cl = shadowClass("net/minecraft/class_2168").getClassLoader();
            final Class<?> cls = Class.forName("net.minecraft.class_2168", true, cl);
            final Object stack = cls.getDeclaredConstructor().newInstance();
            bindCommandSource(stack, sender, x, y, z);
            return stack;
        } catch (Throwable t) {
            throw new IllegalStateException("real-shadow: new CommandSourceStack failed: " + t, t);
        }
    }

    // =====================================================================
    // 第 103 轮：ServerLevel / MinecraftServer 世界状态真实视图
    // =====================================================================

    private static final Map<String, Object> SERVER_LEVELS =
            new ConcurrentHashMap<String, Object>();
    private static volatile Object SERVER_PLAYER_LIST;
    private static volatile java.util.List<Object> SERVER_ALL_LEVELS;

    /**
     * 绕过构造器分配影子对象（保留类身份/字段布局，不执行模组构造器注入），并为 ServerLevel
     * 绑定 680 字节真实 shadow 内存（与 class_3218.<init>() → super(680) 相同布局），使未建模
     * 世界方法仍按真实 C++ dispatch 处理（而不是 nativePtr=0 的未绑定错误）。
     */
    private static Object allocateShadowInstance(final Class<?> type) throws Exception {
        return allocateShadowInstance(type, 680);
    }

    private static Object allocateShadowInstance(final Class<?> type, final int shadowBytes)
            throws Exception {
        try {
            final Class<?> unsafeClass = Class.forName("sun.misc.Unsafe");
            final java.lang.reflect.Field f = unsafeClass.getDeclaredField("theUnsafe");
            f.setAccessible(true);
            final Object unsafe = f.get(null);
            final Object instance = unsafeClass.getMethod("allocateInstance", Class.class)
                    .invoke(unsafe, type);
            try {
                final Class<?> memory = Class.forName("gen_nms.shadow.ShadowMemory", true,
                        type.getClassLoader());
                final long ptr = ((Number) memory.getMethod("allocate", int.class)
                        .invoke(null, shadowBytes)).longValue();
                if (ptr != 0L) {
                    type.getMethod("shadowBind", long.class).invoke(instance, ptr);
                }
            } catch (Throwable bindFailure) {
                System.out.println("[world] shadowBind for " + type.getName() + " failed: " + bindFailure);
            }
            return instance;
        } catch (Throwable unsafeFailure) {
            final Class<?> rfClass = Class.forName("sun.reflect.ReflectionFactory");
            final Object rf = rfClass.getMethod("getReflectionFactory").invoke(null);
            final java.lang.reflect.Constructor<?> serial = (java.lang.reflect.Constructor<?>)
                    rfClass.getMethod("newConstructorForSerialization", Class.class,
                            java.lang.reflect.Constructor.class)
                            .invoke(rf, type, Object.class.getDeclaredConstructor());
            return serial.newInstance();
        }
    }

    /** ServerLevel 壳：真实 class_3218 实例；field_13959=服务器门面，field_25176=维度键。 */
    private static Object serverLevelFor(final String dimension) {
        Object existing = SERVER_LEVELS.get(dimension);
        if (existing != null) {
            return existing;
        }
        synchronized (SERVER_LEVELS) {
            existing = SERVER_LEVELS.get(dimension);
            if (existing != null) {
                return existing;
            }
            try {
                final Class<?> levelType = shadowClass("net/minecraft/class_3218");
                // 不运行 class_3218 构造器：合并模组包里模组的 @Inject 构造器 hook（如 fish
                // 的 SavedData 枚举扩展）可能在构造期触发不相关初始化失败，导致无谓地无法创建
                // 世界壳。壳只需要本运行时建模的字段（server/dimension/registryAccess）。
                final Object level = allocateShadowInstance(levelType);
                final java.lang.reflect.Field serverField = levelType.getField("field_13959");
                serverField.set(level, serverFacade());
                final java.lang.reflect.Field dimField = levelType.getField("field_25176");
                dimField.set(level, dimensionKey(dimension));
                // Level.registryAccess()（field_42475）：真实 RegistryAccess（静态 BuiltInRegistries）。
                try {
                    final java.lang.reflect.Field accessField = levelType.getField("field_42475");
                    accessField.set(level, serverRegistryAccess(null));
                } catch (Throwable ignored) {
                    // 字段缺失不阻断：levelRegistryAccess 仍回退到真实 serverRegistryAccess。
                }
                // 第 132 轮：LevelHeightAccessor/LevelReader default 方法读 ServerLevel 壳的
                // shadow 槽位（getHeight=0, getMaxSectionY=4, getMaxY=8, getMinSectionY=12,
                // getMinY=16, getSeaLevel=20）。写入宿主世界几何事实：-64..319 / 高 384 /
                // 海平面 63（下界 32），供模组 WorldEditor.findSurface / WorldInfo 使用。
                try {
                    final Class<?> sm = Class.forName("gen_nms.shadow.ShadowMemory", true,
                            levelType.getClassLoader());
                    final java.lang.reflect.Method w = sm.getMethod("writeI32", Object.class,
                            int.class, int.class);
                    w.invoke(null, level, 0, 384);   // getHeight
                    w.invoke(null, level, 4, 19);    // getMaxSectionY ((320-1)>>4)
                    w.invoke(null, level, 8, 320);   // getMaxY
                    w.invoke(null, level, 12, -4);   // getMinSectionY (-64>>4)
                    w.invoke(null, level, 16, -64);  // getMinY
                    w.invoke(null, level, 20, "the_nether".equals(dimension) ? 32 : 63);
                } catch (Throwable ignored) {
                    // 槽位写入失败不阻断 ServerLevel 壳创建；模组读到默认 0 时按未提供处理。
                }
                // 第 132 轮：BuiltinDimensionTypes.OVERWORLD/NETHER/END 静态 key + Level 的
                // dimensionTypeRegistration（Holder<DimensionType>，槽位 80）。模组 WorldInfo
                // 用 Holder.is(BuiltinDimensionTypes.OVERWORLD) 判定维度；此前静态 key 为 null、
                // registration 为 null -> NPE（roguelike /roguelike dungeon here 的首个真实缺口）。
                try {
                    final Class<?> k5321 = shadowClass("net/minecraft/class_5321");
                    final Object oKey = newResourceKey(k5321, "minecraft:dimension_type",
                            "minecraft:overworld");
                    final Object nKey = newResourceKey(k5321, "minecraft:dimension_type",
                            "minecraft:the_nether");
                    final Object eKey = newResourceKey(k5321, "minecraft:dimension_type",
                            "minecraft:the_end");
                    final Class<?> bdt = shadowClass("net/minecraft/class_7134");
                    bdt.getField("field_37666").set(null, oKey); // OVERWORLD
                    bdt.getField("field_37667").set(null, nKey); // NETHER
                    bdt.getField("field_37668").set(null, eKey); // END
                    final Class<?> sm2 = Class.forName("gen_nms.shadow.ShadowMemory", true,
                            levelType.getClassLoader());
                    final java.lang.reflect.Method wref = sm2.getMethod("writeRef", int.class,
                            Object.class);
                    wref.invoke(null, 136248, oKey); // S_03C5CC41 field_37666
                    wref.invoke(null, 136240, nKey); // S_58045530 field_37667
                    wref.invoke(null, 136232, eKey); // S_00EA15C5 field_37668
                    final boolean nether = "the_nether".equals(dimension);
                    final boolean end = "the_end".equals(dimension);
                    final Object dimTypeKey = nether ? nKey : (end ? eKey : oKey);
                    final Object holder = newHolderReference(dimTypeKey, null);
                    final java.lang.reflect.Method wrefInst = sm2.getMethod("writeRef",
                            Object.class, int.class, Object.class);
                    wrefInst.invoke(null, level, 80, holder); // S_3E756321 field_36402
                    try {
                        final java.lang.reflect.Field dtf = levelType.getField("field_36402");
                        dtf.set(level, holder);
                    } catch (Throwable ignored2) {
                        // 字段仅作直读兼容；权威槽位已写入。
                    }
                } catch (Throwable ignored3) {
                    // 维度注册信息写入失败不阻断 ServerLevel 壳创建。
                }
                seedStructureKeyStatics();
                SERVER_LEVELS.put(dimension, level);
                return level;
            } catch (Throwable t) {
                // 第 158 轮（round 114）：无 shadow 层的纯插件宿主/探针 host 中，调用方
                // （如 eventWorldLevel）本就据此返回 null；缺 shadow 类时不再每次打印
                // 整段堆栈（历史上每次 end-portal 跑 180 次，会与 log_net_hot 并发写
                // stdout 发生行交错、破坏探针日志断言）。其它真实失败仍完整打印。
                final String msg = String.valueOf(t.getMessage());
                if (!msg.contains("real-shadow: shadow class")) {
                    System.out.println("[world] serverLevelFor(" + dimension + ") failed: " + t);
                    t.printStackTrace(System.out);
                }
                throw new IllegalStateException(
                        "real-shadow: cannot create ServerLevel shell " + dimension + ": " + t, t);
            }
        }
    }


    /** 第 132/133 轮：BuiltinStructureSets（20）/ BuiltinStructures（34）字段→id（映射自动生成；小写名）。 */
    private static final String[][] BUILTIN_STRUCTURE_SET_FIELDS = {
        {"field_37146", "villages"},
        {"field_37147", "desert_pyramids"},
        {"field_37148", "igloos"},
        {"field_37149", "jungle_temples"},
        {"field_37150", "swamp_huts"},
        {"field_37151", "pillager_outposts"},
        {"field_37152", "ocean_monuments"},
        {"field_37153", "woodland_mansions"},
        {"field_37154", "buried_treasures"},
        {"field_37155", "mineshafts"},
        {"field_37156", "ruined_portals"},
        {"field_37157", "shipwrecks"},
        {"field_37158", "ocean_ruins"},
        {"field_37159", "nether_complexes"},
        {"field_37160", "nether_fossils"},
        {"field_37161", "end_cities"},
        {"field_38427", "ancient_cities"},
        {"field_37162", "strongholds"},
        {"field_43325", "trail_ruins"},
        {"field_47410", "trial_chambers"},
    };

    private static final String[][] BUILTIN_STRUCTURE_FIELDS = {
        {"field_37163", "ruined_portal_jungle"},
        {"field_37164", "ruined_portal_swamp"},
        {"field_37165", "ruined_portal_mountain"},
        {"field_37166", "ruined_portal_ocean"},
        {"field_37167", "ruined_portal_nether"},
        {"field_38428", "ancient_city"},
        {"field_43326", "trail_ruins"},
        {"field_47411", "trial_chambers"},
        {"field_37168", "pillager_outpost"},
        {"field_37169", "mineshaft"},
        {"field_37170", "mineshaft_mesa"},
        {"field_37171", "woodland_mansion"},
        {"field_37172", "jungle_temple"},
        {"field_37173", "desert_pyramid"},
        {"field_37174", "igloo"},
        {"field_37175", "shipwreck"},
        {"field_37176", "shipwreck_beached"},
        {"field_37177", "swamp_hut"},
        {"field_37178", "stronghold"},
        {"field_37179", "ocean_monument"},
        {"field_37180", "ocean_ruin_cold"},
        {"field_37181", "ocean_ruin_warm"},
        {"field_37182", "fortress"},
        {"field_37183", "nether_fossil"},
        {"field_37184", "end_city"},
        {"field_37185", "buried_treasure"},
        {"field_37186", "bastion_remnant"},
        {"field_37187", "village_plains"},
        {"field_37188", "village_desert"},
        {"field_37189", "village_savanna"},
        {"field_37190", "village_snowy"},
        {"field_37191", "village_taiga"},
        {"field_37192", "ruined_portal_standard"},
        {"field_37193", "ruined_portal_desert"},
    };

    private static void seedStructureKeyStatics() {
        seedStaticResourceKeys("net/minecraft/class_7057", "minecraft:worldgen/structure_set",
                BUILTIN_STRUCTURE_SET_FIELDS);
        seedStaticResourceKeys("net/minecraft/class_7058", "minecraft:worldgen/structure",
                BUILTIN_STRUCTURE_FIELDS);
    }

    /** 把一组 <field, id> 写成该 shadow 类的静态 ResourceKey（plain static 字段 + setField 静态槽位）。 */
    private static void seedStaticResourceKeys(final String className, final String registry,
            final String[][] fieldIds) {
        try {
            final Class<?> c = shadowClass(className);
            // 先触发 <clinit>：生成的 static final 字段带默认 null，若在类初始化前用 Unsafe 写入，
            // 随后的首次主动使用会再次执行 <clinit> 把先前写入重置（曾使首个字段 VILLAGES 回读 null）。
            Class.forName(c.getName(), true, c.getClassLoader());
            final Class<?> keyCls = shadowClass("net/minecraft/class_5321");
            for (final String[] pair : fieldIds) {
                try {
                    final java.lang.reflect.Field f = c.getField(pair[0]);
                    final Object key = newResourceKey(keyCls, registry, "minecraft:" + pair[1]);
                    // shadow 生成字段带 ACC_FINAL（真实常量）→ 反射 set 抛 IllegalAccessException；
                    // 用运行时同一份 Unsafe 写 static final 字段（与真实静态常量语义等价）。
                    final sun.misc.Unsafe u = unsafe();
                    u.putObject(u.staticFieldBase(f), u.staticFieldOffset(f), key);
                    try {
                        final String setter = "set" + Character.toUpperCase(pair[0].charAt(0))
                                + pair[0].substring(1);
                        c.getMethod(setter, keyCls).invoke(null, key);
                    } catch (final NoSuchMethodException ignored) {
                        // 无 setter 骨架时 plain 字段已足够（模组 getstatic 直读）。
                    }
                    if (System.getenv("MCCHAJIAN_CMD_DEBUG") != null
                            && (pair[0].equals("field_47410") || pair[0].equals("field_37146"))) {
                        System.out.println("[seed-keys] " + pair[0] + " = " + pair[1]
                                + " readback=" + f.get(null));
                    }
                } catch (final Throwable t2) {
                    if (System.getenv("MCCHAJIAN_CMD_DEBUG") != null) {
                        System.out.println("[seed-keys] pair " + pair[0] + "=" + pair[1] + " err=" + t2);
                    }
                }
            }
        } catch (final Throwable t) {
            if (System.getenv("MCCHAJIAN_CMD_DEBUG") != null) {
                System.out.println("[seed-keys] " + className + " failed: " + t);
            }
        }
    }

    /** Level.dimension()（method_27983）→ field_25176 维度 ResourceKey。 */
    public static Object levelDimensionKey(final Object level) {
        if (level == null) {
            return null;
        }
        try {
            final java.lang.reflect.Field f = level.getClass().getField("field_25176");
            return f.get(level);
        } catch (Throwable t) {
            return null;
        }
    }

    /** Level.registryAccess()（method_30349）→ field_42475；无字段回退真实 serverRegistryAccess。 */
    public static Object levelRegistryAccess(final Object level) {
        if (level != null) {
            try {
                final java.lang.reflect.Field f = level.getClass().getField("field_42475");
                final Object access = f.get(level);
                if (access != null) {
                    return access;
                }
            } catch (Throwable ignored) {
                // fall through
            }
        }
        return serverRegistryAccess(null);
    }

    /** Level.getServer()（method_8503）→ field_13959 服务器门面；未绑定返回 null。 */
    public static Object levelServer(final Object level) {
        if (level == null) {
            return null;
        }
        try {
            final java.lang.reflect.Field f = level.getClass().getField("field_13959");
            return f.get(level);
        } catch (Throwable t) {
            return null;
        }
    }

    /** MinecraftServer.getLevel(ResourceKey)（method_3847）：overworld/the_nether/the_end 真实壳。 */
    public static Object serverGetLevel(final Object server, final Object key) {
        if (key == null) {
            return null;
        }
        final String id;
        try {
            id = registryIdText(key);
        } catch (RuntimeException e) {
            return null;
        }
        if (id == null) {
            return null;
        }
        final String path = id.startsWith("minecraft:") ? id.substring("minecraft:".length()) : id;
        switch (path) {
            case "overworld":
                return serverLevelFor("overworld");
            case "the_nether":
                return serverLevelFor("the_nether");
            case "the_end":
                return serverLevelFor("the_end");
            default:
                return null;
        }
    }

    /** MinecraftServer.overworld()（method_30002）→ overworld ServerLevel 壳。 */
    public static Object serverOverworld(final Object server) {
        return serverLevelFor("overworld");
    }

    /** MinecraftServer.getAllLevels()（method_3738）：宿主三维度真实壳列表。 */
    public static Object serverGetAllLevels(final Object server) {
        java.util.List<Object> all = SERVER_ALL_LEVELS;
        if (all != null) {
            return all;
        }
        synchronized (RealShadowRuntime.class) {
            all = SERVER_ALL_LEVELS;
            if (all == null) {
                final java.util.List<Object> built = new java.util.ArrayList<Object>(3);
                built.add(serverLevelFor("overworld"));
                built.add(serverLevelFor("the_nether"));
                built.add(serverLevelFor("the_end"));
                all = java.util.Collections.unmodifiableList(built);
                SERVER_ALL_LEVELS = all;
            }
        }
        return all;
    }

    /** MinecraftServer.getPlayerList()（method_3760）：真实 PlayerList 壳（方法按需建模）。 */
    public static Object serverGetPlayerList(final Object server) {
        Object list = SERVER_PLAYER_LIST;
        if (list != null) {
            return list;
        }
        synchronized (RealShadowRuntime.class) {
            list = SERVER_PLAYER_LIST;
            if (list == null) {
                try {
                    final Class<?> listType = shadowClass("net/minecraft/class_3324");
                    list = listType.getDeclaredConstructor().newInstance();
                    SERVER_PLAYER_LIST = list;
                } catch (Throwable t) {
                    throw new IllegalStateException("real-shadow: cannot create PlayerList shell", t);
                }
            }
        }
        return list;
    }

    /**
     * ServerPlayer.level()（method_51469）：按该玩家真实 Bukkit 世界环境返回对应 ServerLevel 壳
     * （overworld/the_nether/the_end）；非玩家/无世界回退 overworld。
     */
    public static Object serverPlayerLevel(final Object player) {
        String dimension = "overworld";
        final Object sender = playerSender(player);
        if (sender instanceof org.bukkit.entity.Player) {
            try {
                final org.bukkit.World world = ((org.bukkit.entity.Player) sender).getWorld();
                if (world != null) {
                    switch (world.getEnvironment()) {
                        case NETHER:
                            dimension = "the_nether";
                            break;
                        case THE_END:
                            dimension = "the_end";
                            break;
                        default:
                            break;
                    }
                }
            } catch (Throwable ignored) {
                // 无世界信息：回退 overworld（不猜测其它维度）
            }
        }
        return serverLevelFor(dimension);
    }

    // ---- ChunkPos (class_1923) 真实数学语义 ----
    private static int chunkPosField(final Object cp, final String field) {
        try {
            return cp.getClass().getField(field).getInt(cp);
        } catch (Throwable t) {
            throw new IllegalStateException("real-shadow: cannot read ChunkPos." + field, t);
        }
    }

    public static long chunkPosAsLong(final int x, final int z) {
        return ((long) x << 32) | (z & 0xffffffffL);
    }

    public static long chunkPosToLong(final Object chunkPos) {
        return chunkPosAsLong(chunkPosField(chunkPos, "field_9181"), chunkPosField(chunkPos, "field_9180"));
    }

    public static int chunkPosX(final long packed) {
        return (int) (packed >> 32);
    }

    public static int chunkPosZ(final long packed) {
        return (int) packed;
    }

    public static int chunkPosMinBlockX(final Object chunkPos) {
        return chunkPosField(chunkPos, "field_9181") << 4;
    }

    public static int chunkPosMinBlockZ(final Object chunkPos) {
        return chunkPosField(chunkPos, "field_9180") << 4;
    }

    public static int chunkPosMaxBlockX(final Object chunkPos) {
        return (chunkPosField(chunkPos, "field_9181") << 4) + 15;
    }

    public static int chunkPosMaxBlockZ(final Object chunkPos) {
        return (chunkPosField(chunkPos, "field_9180") << 4) + 15;
    }

    // =====================================================================
    // 第 104 轮：ServerLevel 数据存储（DimensionDataStorage）与区块源（ServerChunkCache）
    // =====================================================================

    private static volatile Object SERVER_DATA_STORAGE;
    private static volatile Object SERVER_CHUNK_CACHE;
    private static final java.util.IdentityHashMap<Object, Object> SAVED_DATA_VALUES =
            new java.util.IdentityHashMap<Object, Object>();

    // =====================================================================
    // 第 108 轮：真实方块破坏事件参数（World/Player/BlockPos/BlockState）
    // =====================================================================

    private static final java.util.Map<Integer, Object> EVENT_BLOCK_STATES =
            new java.util.concurrent.ConcurrentHashMap<Integer, Object>();
    private static final java.util.Map<String, Object> EVENT_BLOCKS =
            new java.util.concurrent.ConcurrentHashMap<String, Object>();

    /** 真实 ServerLevel 壳（按 Bukkit 世界环境取维度）；无世界回退 overworld。 */
    public static Object eventWorldLevel(final Object bukkitWorld) {
        String dimension = "overworld";
        if (bukkitWorld instanceof org.bukkit.World) {
            try {
                switch (((org.bukkit.World) bukkitWorld).getEnvironment()) {
                    case NETHER:
                        dimension = "the_nether";
                        break;
                    case THE_END:
                        dimension = "the_end";
                        break;
                    default:
                        break;
                }
            } catch (Throwable ignored) {
                // overworld
            }
        }
        try {
            return serverLevelFor(dimension);
        } catch (Throwable t) {
            // 无 shadow 层的纯插件宿主（REL/plugin-only）：不存在 Fabric 破块监听器，
            // 事件参数无法（也不需要）构造 → 返回 null，不阻断原版/插件破块路径。
            return null;
        }
    }

    /** 真实 ServerPlayer 连接绑定壳（actor 为 null 时返回 null，不伪造玩家）。 */
    public static Object eventPlayer(final Object bukkitPlayer) {
        if (!(bukkitPlayer instanceof org.bukkit.entity.Player)) {
            return null;
        }
        try {
            return playerShellFor(bukkitPlayer, shadowClass("net/minecraft/class_3222"));
        } catch (Throwable t) {
            return null;
        }
    }

    /** 真实 BlockPos(int,int,int)。 */
    public static Object eventBlockPos(final int x, final int y, final int z) {
        try {
            return shadowClass("net/minecraft/class_2338")
                    .getConstructor(int.class, int.class, int.class).newInstance(x, y, z);
        } catch (Throwable t) {
            return null;
        }
    }

    /**
     * 运行时 state id → 真实 BlockState 壳：绑定 296B shadow 内存，写入真实 shadowStateId，
     * 并把 StateHolder.owner（field_24739）设为对应真实 Block 对象，使 getBlock() 直接返回。
     */
    public static Object eventBlockState(final int stateId) {
        final Integer key = Integer.valueOf(stateId);
        final Object cached = EVENT_BLOCK_STATES.get(key);
        if (cached != null) {
            return cached;
        }
        try {
            final Class<?> stateType = shadowClass("net/minecraft/class_2680");
            final Object state = allocateShadowInstance(stateType, 296);
            stateType.getMethod("shadowStateId", int.class).invoke(state, stateId);
            final Object block = eventBlock(runtimeBlockIdForState(stateId));
            if (block != null) {
                final Class<?> holder = shadowClass("net/minecraft/class_2688");
                final java.lang.reflect.Field owner;
                try {
                    owner = holder.getField("field_24739");
                } catch (NoSuchFieldException nsf) {
                    final java.lang.reflect.Field f = holder.getDeclaredField("field_24739");
                    f.setAccessible(true);
                    f.set(state, block);
                    EVENT_BLOCK_STATES.put(key, state);
                    return state;
                }
                owner.set(state, block);
            }
            EVENT_BLOCK_STATES.put(key, state);
            return state;
        } catch (Throwable t) {
            // 事件参数构造失败不得让宿主破块路径崩溃；返回 null（有真实监听器时会如实报错）。
            return null;
        }
    }

    /** 运行时 state 对应方块：优先模组真实注册对象；原版/未知方块用真实 Block 影子壳。 */
    private static Object eventBlock(final String blockId) {
        final String id = (blockId == null || blockId.isEmpty()) ? "minecraft:air" : blockId;
        final Object cached = EVENT_BLOCKS.get(id);
        if (cached != null) {
            return cached;
        }
        Object block = null;
        try {
            final ContentEntry entry = contentFind("minecraft:block", id);
            if (entry != null && entry.value != null) {
                block = entry.value;
            }
        } catch (Throwable ignored) {
            // fall through
        }
        if (block == null) {
            try {
                block = allocateShadowInstance(shadowClass("net/minecraft/class_2248"), 160);
            } catch (Throwable t) {
                throw new IllegalStateException("real-shadow: cannot create Block shell for "
                        + id + ": " + t, t);
            }
        }
        EVENT_BLOCKS.put(id, block);
        return block;
    }

    // =====================================================================
    // 第 106 轮：LayeredRegistryAccess / WorldOptions（registries()/seed）
    // =====================================================================

    private static volatile Object LAYERED_REGISTRIES;
    private static volatile Object WORLD_OPTIONS;

    private static long worldSeed() {
        try {
            final Object world = com.mcchajian.rt.bukkit.BukkitBridge.world();
            if (world instanceof org.bukkit.World) {
                return ((org.bukkit.World) world).getSeed();
            }
        } catch (Throwable ignored) {
            // 世界种子不可用：回退 0（不伪装成 level.dat 种子）
        }
        return 0L;
    }

    /** MinecraftServer.registries()（method_46221）→ 真实 LayeredRegistryAccess 壳。 */
    public static Object serverRegistries(final Object server) {
        Object layered = LAYERED_REGISTRIES;
        if (layered != null) {
            return layered;
        }
        synchronized (RealShadowRuntime.class) {
            layered = LAYERED_REGISTRIES;
            if (layered == null) {
                try {
                    final Class<?> type = shadowClass("net/minecraft/class_7780");
                    layered = allocateShadowInstance(type, 24);
                    type.getField("field_40583").set(layered, serverRegistryAccess(server));
                    type.getField("field_40581").set(layered,
                            java.util.Collections.emptyList());
                    type.getField("field_40582").set(layered,
                            java.util.Collections.emptyList());
                    LAYERED_REGISTRIES = layered;
                } catch (Throwable t) {
                    throw new IllegalStateException(
                            "real-shadow: cannot create LayeredRegistryAccess: " + t, t);
                }
            }
        }
        return layered;
    }

    /** LayeredRegistryAccess.compositeAccess()（method_45926）→ field_40583 / serverRegistryAccess。 */
    public static Object layeredRegistryComposite(final Object layered) {
        if (layered != null) {
            try {
                final Object access = layered.getClass().getField("field_40583").get(layered);
                if (access != null) {
                    return access;
                }
            } catch (Throwable ignored) {
                // fall through
            }
        }
        return serverRegistryAccess(null);
    }

    /** WorldData.getWorldOptions()（method_28057）→ 真实 WorldOptions 壳（真实世界种子）。 */
    private static Object worldOptions() {
        Object options = WORLD_OPTIONS;
        if (options != null) {
            return options;
        }
        synchronized (RealShadowRuntime.class) {
            options = WORLD_OPTIONS;
            if (options == null) {
                final long seed = worldSeed();
                try {
                    final Class<?> type = shadowClass("net/minecraft/class_5285");
                    Object built = null;
                    try {
                        built = type.getConstructor(long.class, boolean.class, boolean.class)
                                .newInstance(seed, Boolean.TRUE, Boolean.FALSE);
                    } catch (Throwable ctorFailure) {
                        built = allocateShadowInstance(type, 32);
                        type.getField("field_24526").setLong(built, seed);
                        type.getField("field_24527").setBoolean(built, true);
                        type.getField("field_24528").setBoolean(built, false);
                        type.getField("field_24532").set(built, java.util.Optional.empty());
                    }
                    options = built;
                    WORLD_OPTIONS = built;
                } catch (Throwable t) {
                    throw new IllegalStateException(
                            "real-shadow: cannot create WorldOptions: " + t, t);
                }
            }
        }
        return options;
    }

    /** WorldOptions.seed()（method_28028）→ field_24526。 */
    public static long worldOptionsSeed(final Object options) {
        if (options == null) {
            return 0L;
        }
        try {
            return options.getClass().getField("field_24526").getLong(options);
        } catch (Throwable t) {
            return 0L;
        }
    }

    // =====================================================================
    // 第 106 轮：WorldData / Scoreboard / CreativeModeTabs 运行时接口
    // =====================================================================

    private static volatile Object WORLD_DATA_PROXY;
    private static volatile Object WORLD_FEATURE_FLAGS;
    private static volatile Object WORLD_GAME_RULES;
    private static volatile Object SERVER_SCOREBOARD;

    /** WorldData.enabledFeatures()：真实 FeatureFlagSet 壳（空掩码，不伪称已启用特性）。 */
    private static Object worldEnabledFeatures() {
        Object flags = WORLD_FEATURE_FLAGS;
        if (flags != null) {
            return flags;
        }
        synchronized (RealShadowRuntime.class) {
            flags = WORLD_FEATURE_FLAGS;
            if (flags == null) {
                try {
                    final Class<?> type = shadowClass("net/minecraft/class_7699");
                    flags = allocateShadowInstance(type, 24);
                    type.getField("field_40175").setLong(flags, 0L);
                    WORLD_FEATURE_FLAGS = flags;
                } catch (Throwable t) {
                    throw new IllegalStateException(
                            "real-shadow: cannot create FeatureFlagSet: " + t, t);
                }
            }
        }
        return flags;
    }

    private static String worldFolderName() {
        try {
            final Object p = serverWorldPath(null, null);
            if (p instanceof java.nio.file.Path) {
                final java.nio.file.Path fn = ((java.nio.file.Path) p).getFileName();
                if (fn != null && !fn.toString().isEmpty()) {
                    return fn.toString();
                }
            }
        } catch (Throwable ignored) {
            // fall through
        }
        return "world";
    }

    /** WorldData.getGameRules()：GameRules 代理（原版常用默认值；未接 level.dat 实际规则表）。 */
    private static Object worldGameRules() {
        Object rules = WORLD_GAME_RULES;
        if (rules != null) {
            return rules;
        }
        synchronized (RealShadowRuntime.class) {
            rules = WORLD_GAME_RULES;
            if (rules == null) {
                try {
                    final Class<?> iface;
                    try {
                        iface = shadowClass("net/minecraft/class_1928");
                    } catch (Throwable t) {
                        return null;
                    }
                    if (!iface.isInterface()) {
                        return null;
                    }
                    rules = java.lang.reflect.Proxy.newProxyInstance(iface.getClassLoader(),
                            new Class<?>[] {iface}, (p, method, args) -> {
                                final String n = method.getName();
                                final Class<?> rt = method.getReturnType();
                                if ("toString".equals(n)) {
                                    return "ShadowGameRules[defaults]";
                                }
                                if ("hashCode".equals(n)) {
                                    return System.identityHashCode(p);
                                }
                                if ("equals".equals(n)) {
                                    return p == (args == null || args.length == 0
                                            ? null : args[0]);
                                }
                                if ("method_..." .equals(n)) {
                                    return null;
                                }
                                if (rt == boolean.class) {
                                    // 原版常用默认：多数开关为 true；保留物品/立即重生为 false。
                                    if (args != null && args.length > 0 && args[0] != null) {
                                        final String rule = String.valueOf(args[0]);
                                        if (rule.contains("keepInventory")
                                                || rule.contains("immediateRespawn")
                                                || rule.contains("forgiveDeadPlayers")
                                                || rule.contains("universalAnger")
                                                || rule.contains("spectatorsGenerateChunks"))
                                        {
                                            return Boolean.FALSE;
                                        }
                                    }
                                    return Boolean.TRUE;
                                }
                                if (rt == int.class) {
                                    return 0;
                                }
                                if (rt == long.class) {
                                    return 0L;
                                }
                                if (rt == float.class) {
                                    return 0.0f;
                                }
                                if (rt == double.class) {
                                    return 0.0d;
                                }
                                if (java.util.Optional.class.isAssignableFrom(rt)) {
                                    return java.util.Optional.empty();
                                }
                                return null;
                            });
                    WORLD_GAME_RULES = rules;
                } catch (Throwable t) {
                    return null;
                }
            }
        }
        return rules;
    }

    /** MinecraftServer.getWorldData()（method_27728）→ WorldData 接口代理（真实状态视图）。 */
    public static Object serverWorldData(final Object server) {
        Object proxy = WORLD_DATA_PROXY;
        if (proxy != null) {
            return proxy;
        }
        synchronized (RealShadowRuntime.class) {
            proxy = WORLD_DATA_PROXY;
            if (proxy == null) {
                try {
                    final Class<?> iface = shadowClass("net/minecraft/class_5219");
                    proxy = java.lang.reflect.Proxy.newProxyInstance(iface.getClassLoader(),
                            new Class<?>[] {iface}, (p, method, args) -> {
                                switch (method.getName()) {
                                    case "toString":
                                        return "ShadowWorldData[world]";
                                    case "hashCode":
                                        return System.identityHashCode(p);
                                    case "equals":
                                        return p == (args == null || args.length == 0
                                                ? null : args[0]);
                                    case "method_45560": // enabledFeatures()
                                        return worldEnabledFeatures();
                                    case "method_150": // getLevelName()
                                        return worldFolderName();
                                    case "method_146": // getGameRules()
                                        return worldGameRules();
                                    case "method_207": // getDifficulty()
                                        return nativeDifficulty();
                                    case "method_152": // isHardcore()
                                    case "method_197": // isDifficultyLocked()
                                        return Boolean.FALSE;
                                    case "method_28057": // getWorldOptions()
                                        return worldOptions();
                                    case "method_228": // createTag(...)
                                    case "method_29036":
                                        return null;
                                    default:
                                        break;
                                }
                                final Class<?> rt = method.getReturnType();
                                if (rt == boolean.class) {
                                    return Boolean.FALSE;
                                }
                                if (rt == int.class) {
                                    return 0;
                                }
                                if (rt == long.class) {
                                    return 0L;
                                }
                                if (rt == float.class) {
                                    return 0.0f;
                                }
                                if (rt == double.class) {
                                    return 0.0d;
                                }
                                if (java.util.Optional.class.isAssignableFrom(rt)) {
                                    return java.util.Optional.empty();
                                }
                                return null;
                            });
                    WORLD_DATA_PROXY = proxy;
                } catch (Throwable t) {
                    throw new IllegalStateException(
                            "real-shadow: cannot create WorldData proxy: " + t, t);
                }
            }
        }
        return proxy;
    }

    /** CreativeModeTabs.tryRebuildTabContents(...)（method_47330）：Java 侧创造模式标签页重建未实现，返回 false。 */
    public static boolean creativeTabsTryRebuild(final Object flags, final boolean bl,
                                                  final Object registryAccess) {
        return false;
    }

    /**
     * CCA Scoreboard 组件容器：构造器注入未在无参构造路径落地时，按 CCA 自身的
     * StaticScoreboardComponentPlugin 工厂创建 ComponentContainer 并写入 mixin 注入字段。
     */
    private static void initCcaScoreboardComponents(final Object scoreboard, final Object server) {
        try {
            final ClassLoader cl = Thread.currentThread().getContextClassLoader();
            final Class<?> plugin = Class.forName(
                    "org.ladysnake.cca.internal.scoreboard.StaticScoreboardComponentPlugin",
                    true, cl);
            Object supplier = null;
            try {
                supplier = plugin.getField("scoreboardComponentsContainerFactory").get(null);
            } catch (NoSuchFieldException nsf) {
                supplier = null;
            }
            Object factory = null;
            if (supplier instanceof java.util.function.Supplier) {
                factory = ((java.util.function.Supplier<?>) supplier).get();
            }
            if (factory == null) {
                try {
                    final java.lang.reflect.Method ensure = plugin.getMethod("ensureInitialized");
                    ensure.invoke(plugin.getField("INSTANCE").get(null));
                    supplier = plugin.getField("scoreboardComponentsContainerFactory").get(null);
                    if (supplier instanceof java.util.function.Supplier) {
                        factory = ((java.util.function.Supplier<?>) supplier).get();
                    }
                } catch (Throwable ignored) {
                    // fall through
                }
            }
            if (factory == null) {
                System.out.println("[world] CCA scoreboard factory unavailable");
                return;
            }
            final Class<?> scoreboardType = shadowClass("net/minecraft/class_269");
            final Class<?> serverType = shadowClass("net/minecraft/server/MinecraftServer");
            final Class<?> factoryIface = Class.forName(
                    "org.ladysnake.cca.internal.scoreboard.ScoreboardComponentContainerFactory",
                    true, cl);
            final java.lang.reflect.Method create = factoryIface.getMethod(
                    "create", scoreboardType, serverType);
            create.setAccessible(true);
            final Object container = create.invoke(factory, scoreboard, serverFacade());
            if (container == null) {
                System.out.println("[world] CCA scoreboard container create returned null");
                return;
            }
            final java.lang.reflect.Field components = scoreboardType.getDeclaredField("components");
            components.setAccessible(true);
            components.set(scoreboard, container);
            try {
                scoreboard.getClass().getField("field_13428").set(scoreboard, serverFacade());
            } catch (Throwable ignored) {
                // optional field
            }
        } catch (Throwable t) {
            System.out.println("[world] CCA scoreboard components init failed: " + t);
        }
    }

    /** MinecraftServer.getScoreboard()（method_3845）：真实 ServerScoreboard（CCA mixin 已织入）。 */
    public static Object serverGetScoreboard(final Object server) {
        Object sb = SERVER_SCOREBOARD;
        if (sb != null) {
            return sb;
        }
        synchronized (RealShadowRuntime.class) {
            sb = SERVER_SCOREBOARD;
            if (sb == null) {
                try {
                    final Class<?> type = shadowClass("net/minecraft/class_2995");
                    try {
                        // 真实构造器：触发 CCA MixinScoreboard 的 initComponents 注入，
                        // 使 getComponentContainer() 持有真实组件容器。
                        sb = type.getDeclaredConstructor().newInstance();
                    } catch (Throwable ctorFailure) {
                        sb = allocateShadowInstance(type, 112);
                        // 构造器不可用时尝试调用 CCA mixin 注入方法（若存在）。
                        try {
                            final java.lang.reflect.Method init = type.getDeclaredMethod(
                                    "initComponents",
                                    Class.forName("org.spongepowered.asm.mixin.injection.callback.CallbackInfo"));
                            init.setAccessible(true);
                            // 无 CallbackInfo 实例，跳过；保留真实失败后续暴露。
                        } catch (Throwable ignored) {
                            // mixin 方法名/签名因注入不同而异
                        }
                        System.out.println("[world] ServerScoreboard ctor failed, allocated: " + ctorFailure);
                    }
                    initCcaScoreboardComponents(sb, server);
                    SERVER_SCOREBOARD = sb;
                } catch (Throwable t) {
                    throw new IllegalStateException(
                            "real-shadow: cannot create ServerScoreboard: " + t, t);
                }
            }
        }
        return sb;
    }

    // =====================================================================
    // 第 105 轮：LevelData / RespawnData 真实世界状态视图
    // =====================================================================

    private static volatile Object LEVEL_DATA_PROXY;
    private static volatile Object RESPAWN_DATA;

    private static long nativeGameTimeOrZero(final boolean dayTime) {
        try {
            return dayTime ? NativeBridge.worldtimeDayTime() : NativeBridge.worldtimeGameTime();
        } catch (Throwable t) {
            return 0L;
        }
    }

    private static Object nativeDifficulty() {
        try {
            final int id = NativeBridge.worldDifficulty();
            final String field;
            switch (id) {
                case 0:
                    field = "field_5801"; // PEACEFUL
                    break;
                case 1:
                    field = "field_5805"; // EASY
                    break;
                case 3:
                    field = "field_5807"; // HARD
                    break;
                default:
                    field = "field_5802"; // NORMAL
                    break;
            }
            final Class<?> diff = shadowClass("net/minecraft/class_1267");
            return diff.getField(field).get(null);
        } catch (Throwable t) {
            return null;
        }
    }

    private static Object respawnDataField(final Object data, final String field) {
        try {
            return data.getClass().getField(field).get(data);
        } catch (Throwable t) {
            throw new IllegalStateException("real-shadow: cannot read RespawnData." + field, t);
        }
    }

    /** RespawnData.pos()（method_74897）→ comp_4915(GlobalPos).comp_2208(BlockPos)。 */
    public static Object respawnDataPos(final Object data) {
        final Object globalPos = respawnDataField(data, "comp_4915");
        if (globalPos == null) {
            return null;
        }
        try {
            return globalPos.getClass().getField("comp_2208").get(globalPos);
        } catch (Throwable t) {
            return null;
        }
    }

    /** RespawnData.dimension()（method_74894）→ comp_4915(GlobalPos).comp_2207(ResourceKey)。 */
    public static Object respawnDataDimension(final Object data) {
        final Object globalPos = respawnDataField(data, "comp_4915");
        if (globalPos == null) {
            return null;
        }
        try {
            return globalPos.getClass().getField("comp_2207").get(globalPos);
        } catch (Throwable t) {
            return null;
        }
    }

    public static Object respawnDataGlobalPos(final Object data) {
        return respawnDataField(data, "comp_4915");
    }

    public static float respawnDataYaw(final Object data) {
        try {
            return data.getClass().getField("comp_4917").getFloat(data);
        } catch (Throwable t) {
            return 0.0f;
        }
    }

    public static float respawnDataPitch(final Object data) {
        try {
            return data.getClass().getField("comp_4916").getFloat(data);
        } catch (Throwable t) {
            return 0.0f;
        }
    }

    /** Level.getLevelData()（method_8401）：真实 LevelData 接口代理（世界时间/难度/出生点）。 */
    public static Object serverLevelData(final Object level) {
        Object proxy = LEVEL_DATA_PROXY;
        if (proxy != null) {
            return proxy;
        }
        synchronized (RealShadowRuntime.class) {
            proxy = LEVEL_DATA_PROXY;
            if (proxy == null) {
                try {
                    final Class<?> iface = shadowClass("net/minecraft/class_5217");
                    final Object owner = level;
                    proxy = java.lang.reflect.Proxy.newProxyInstance(iface.getClassLoader(),
                            new Class<?>[] {iface}, (p, method, args) -> {
                                switch (method.getName()) {
                                    case "toString":
                                        return "ShadowLevelData[world]";
                                    case "hashCode":
                                        return System.identityHashCode(p);
                                    case "equals":
                                        return p == (args == null || args.length == 0
                                                ? null : args[0]);
                                    case "method_74893": // getRespawnData()
                                        return levelRespawnData(owner);
                                    case "method_188": // getGameTime()
                                        return nativeGameTimeOrZero(false);
                                    case "method_217": // getDayTime()
                                        return nativeGameTimeOrZero(true);
                                    case "method_207": // getDifficulty()
                                        return nativeDifficulty();
                                    case "method_203": // isThundering()
                                    case "method_156": // isRaining()
                                    case "method_152": // isHardcore()
                                    case "method_197": // isDifficultyLocked()
                                        return Boolean.FALSE;
                                    case "method_157": // setRaining(boolean)
                                    case "method_151": // fillCrashReportCategory
                                        return null;
                                    default:
                                        break;
                                }
                                final Class<?> rt = method.getReturnType();
                                if (rt == boolean.class) {
                                    return Boolean.FALSE;
                                }
                                if (rt == int.class) {
                                    return 0;
                                }
                                if (rt == long.class) {
                                    return 0L;
                                }
                                if (rt == float.class) {
                                    return 0.0f;
                                }
                                if (rt == double.class) {
                                    return 0.0d;
                                }
                                if (java.util.Optional.class.isAssignableFrom(rt)) {
                                    return java.util.Optional.empty();
                                }
                                return null;
                            });
                    LEVEL_DATA_PROXY = proxy;
                } catch (Throwable t) {
                    throw new IllegalStateException(
                            "real-shadow: cannot create LevelData proxy: " + t, t);
                }
            }
        }
        return proxy;
    }

    /** LevelData.getRespawnData()（method_74893）：真实 RespawnData（出生点/维度/朝向）。 */
    private static Object levelRespawnData(final Object level) {
        Object data = RESPAWN_DATA;
        if (data != null) {
            return data;
        }
        synchronized (RealShadowRuntime.class) {
            data = RESPAWN_DATA;
            if (data == null) {
                try {
                    final Class<?> respawnType = shadowClass("net/minecraft/class_5217$class_12064");
                    data = allocateShadowInstance(respawnType, 16);
                    int sx = 0;
                    int sy = 64;
                    int sz = 0;
                    float yaw = 0.0f;
                    float pitch = 0.0f;
                    try {
                        final double[] spawn = NativeBridge.worldSpawn();
                        if (spawn != null && spawn.length >= 5) {
                            sx = (int) Math.floor(spawn[0]);
                            sy = (int) Math.floor(spawn[1]);
                            sz = (int) Math.floor(spawn[2]);
                            yaw = (float) spawn[3];
                            pitch = (float) spawn[4];
                        }
                    } catch (Throwable ignored) {
                        // 原生出生点不可用：使用 (0,64,0) 初始值，不伪装 level.dat 记录
                    }
                    Object dimKey = dimensionKey("overworld");
                    try {
                        final Object levelDim = levelDimensionKey(level);
                        if (levelDim != null) {
                            dimKey = levelDim;
                        }
                    } catch (Throwable ignored) {
                        // fall through overworld
                    }
                    final Class<?> blockPos = shadowClass("net/minecraft/class_2338");
                    final Object pos = blockPos.getConstructor(int.class, int.class, int.class)
                            .newInstance(sx, sy, sz);
                    final Class<?> globalPos = shadowClass("net/minecraft/class_4208");
                    final Object gp = globalPos.getConstructor(
                            shadowClass("net/minecraft/class_5321"), blockPos)
                            .newInstance(dimKey, pos);
                    respawnType.getField("comp_4915").set(data, gp);
                    respawnType.getField("comp_4917").setFloat(data, yaw);
                    respawnType.getField("comp_4916").setFloat(data, pitch);
                    RESPAWN_DATA = data;
                } catch (Throwable t) {
                    throw new IllegalStateException(
                            "real-shadow: cannot create RespawnData: " + t, t);
                }
            }
        }
        return data;
    }

    // ---- SavedData (class_18) dirty 标记真实语义（内存态；不持久化到磁盘） ----
    public static boolean savedDataIsDirty(final Object data) {
        if (data == null) {
            return false;
        }
        try {
            return data.getClass().getField("field_72").getBoolean(data);
        } catch (Throwable t) {
            return false;
        }
    }

    public static void savedDataSetDirty(final Object data) {
        savedDataSetDirtyFlag(data, true);
    }

    public static void savedDataSetDirtyFlag(final Object data, final boolean dirty) {
        if (data == null) {
            return;
        }
        try {
            data.getClass().getField("field_72").setBoolean(data, dirty);
        } catch (Throwable t) {
            throw new IllegalStateException("real-shadow: cannot set SavedData.dirty", t);
        }
    }

    /** ServerLevel.getDataStorage()（method_17983）：真实 class_26 壳（空数据存储）。 */
    public static Object serverLevelDataStorage(final Object level) {
        Object storage = SERVER_DATA_STORAGE;
        if (storage != null) {
            return storage;
        }
        synchronized (RealShadowRuntime.class) {
            storage = SERVER_DATA_STORAGE;
            if (storage == null) {
                try {
                    final Class<?> storageType = shadowClass("net/minecraft/class_26");
                    storage = allocateShadowInstance(storageType, 40);
                    final java.lang.reflect.Field cacheField = storageType.getField("field_134");
                    cacheField.set(storage, SAVED_DATA_VALUES);
                    SERVER_DATA_STORAGE = storage;
                } catch (Throwable t) {
                    throw new IllegalStateException(
                            "real-shadow: cannot create DimensionDataStorage shell", t);
                }
            }
        }
        return storage;
    }

    private static Object savedDataKey(final Object factory) {
        if (factory != null) {
            try {
                final Object type = factory.getClass().getField("comp_3644").get(factory);
                if (type != null) {
                    return type;
                }
            } catch (Throwable ignored) {
                // fall through
            }
        }
        return factory;
    }

    /**
     * DimensionDataStorage.computeIfAbsent(factory)（method_17924）：按 factory.type 缓存；
     * 未命中时调用 factory.constructor().get() 创建真实 SavedData（空存储语义，不读磁盘/不伪造旧数据）。
     */
    public static Object dataStorageComputeIfAbsent(final Object storage, final Object factory) {
        final Object key = savedDataKey(factory);
        synchronized (SAVED_DATA_VALUES) {
            final Object cached = SAVED_DATA_VALUES.get(key);
            if (cached != null) {
                return cached;
            }
            Object created = null;
            try {
                final Object supplier = factory.getClass().getField("comp_3642").get(factory);
                if (supplier instanceof java.util.function.Supplier) {
                    created = ((java.util.function.Supplier<?>) supplier).get();
                } else if (supplier != null) {
                    created = supplier.getClass().getMethod("get").invoke(supplier);
                }
            } catch (java.lang.reflect.InvocationTargetException ite) {
                final Throwable cause = ite.getCause() != null ? ite.getCause() : ite;
                throw new IllegalStateException("real-shadow: SavedData factory failed: " + cause, cause);
            } catch (Throwable t) {
                throw new IllegalStateException("real-shadow: SavedData factory failed: " + t, t);
            }
            if (created != null) {
                SAVED_DATA_VALUES.put(key, created);
            }
            return created;
        }
    }

    public static Object dataStorageGet(final Object storage, final Object factory) {
        synchronized (SAVED_DATA_VALUES) {
            return SAVED_DATA_VALUES.get(savedDataKey(factory));
        }
    }

    public static void dataStorageSet(final Object storage, final Object factory, final Object data) {
        synchronized (SAVED_DATA_VALUES) {
            if (data == null) {
                SAVED_DATA_VALUES.remove(savedDataKey(factory));
            } else {
                SAVED_DATA_VALUES.put(savedDataKey(factory), data);
            }
        }
    }

    /**
     * 第 110 轮：CommonLevelAccessor.getHeightmapPos(Heightmap.Types, BlockPos) 默认方法 →
     * 真实主世界列高度（从世界顶扫描 NativeBridge.storeGet 找到最高非空气方块，返回 y+1）。
     * 边界：heightmap 类型（motion blocking/leaves/fluids 等）未区分，近似 world surface；
     * 仅主世界 store。
     */
    public static Object levelGetHeightmapPos(final Object level, final Object heightmapType,
                                              final Object pos) {
        int x;
        int z;
        try {
            x = ((Number) blockPosField(pos, "field_11175")).intValue();
            z = ((Number) blockPosField(pos, "field_11173")).intValue();
        } catch (Throwable t) {
            throw new IllegalStateException("real-shadow: getHeightmapPos bad BlockPos", t);
        }
        try {
            for (int y = 319; y >= -64; y--) {
                final int state = NativeBridge.storeGet(x, y, z);
                if (state != 0 && !blockStateIsAirId(state)) {
                    return eventBlockPos(x, y + 1, z);
                }
            }
            return eventBlockPos(x, -63, z);
        } catch (Throwable t) {
            throw new IllegalStateException("real-shadow: getHeightmapPos store unavailable at ("
                    + x + "," + z + "): " + t, t);
        }
    }

    private static Object blockPosField(final Object pos, final String field) throws Exception {
        final java.lang.reflect.Field f = pos.getClass().getField(field);
        return f.get(pos);
    }

    private static boolean blockStateIsAirId(final int stateId) {
        try {
            final String s = NativeBridge.blockStateString(stateId);
            if (s == null) {
                return false;
            }
            final String id = s.split("\\[", 2)[0];
            return id.equals("minecraft:air") || id.equals("minecraft:cave_air")
                    || id.equals("minecraft:void_air");
        } catch (Throwable ignored) {
            return false;
        }
    }

    /**
     * 第 111 轮：EntityType.create(Level, EntitySpawnReason)（method_5883）：
     * 读真实 factory 字段（field_6101 / EntityType$EntityFactory）并调用其
     * create(EntityType, Level)。失败时抛出含根因的真实异常（供 /horde trigger 等模组
     * 命令如实暴露阻塞，不伪造实体）。
     */
    public static Object entityTypeCreate(final Object type, final Object level, final Object reason) {
        if (type == null) {
            return null;
        }
        try {
            final Object factory = type.getClass().getField("field_6101").get(type);
            if (factory == null) {
                throw new IllegalStateException("EntityType.create: factory (field_6101) is null");
            }
            final ClassLoader cl = shadowClass("net/minecraft/class_1299").getClassLoader();
            final Class<?> factoryIface = Class.forName("net.minecraft.class_1299$class_4049", true, cl);
            final java.lang.reflect.Method create = factoryIface.getMethod("create",
                    shadowClass("net/minecraft/class_1299"), shadowClass("net/minecraft/class_1937"));
            create.setAccessible(true);
            final Object entity = create.invoke(factory, type, level);
            if (entity != null) {
                // 真实 factory 构造出的实体：补齐 shadow 构造函数未初始化的 Entity.random
                // （field_5974），并把实体类型注册名/位置记录给 addFreshEntityWithPassengers。
                try {
                    final java.lang.reflect.Field randomField =
                            entity.getClass().getField("field_5974");
                    if (randomField.get(entity) == null) {
                        randomField.set(entity, newRandomSource(worldSeed() ^ 0x632BE59BD9B4E019L
                                ^ (ENTITY_SEQ.incrementAndGet() * 0x9E3779B97F4A7C15L)));
                    }
                } catch (NoSuchFieldException ignored) {
                    // 非 Entity 或已初始化
                }
                // 第 114 轮：补齐 shadow 构造链未初始化的 Entity.entityData
                // （field_6011，SynchedEntityData）；模组 finalizeSpawn 会 set/get 它。
                try {
                    final java.lang.reflect.Field dataField =
                            entity.getClass().getField("field_6011");
                    if (dataField.get(entity) == null) {
                        dataField.set(entity, allocateShadowInstance(
                                shadowClass("net/minecraft/class_2945"), 128));
                    }
                } catch (NoSuchFieldException ignored) {
                    // 非 Entity 或已初始化
                }
                final String typeId = entityTypeRegistryId(type);
                if (typeId != null) {
                    ENTITY_TYPE_IDS.put(entity, typeId);
                }
            }
            return entity;
        } catch (java.lang.reflect.InvocationTargetException ite) {
            final Throwable cause = ite.getCause() == null ? ite : ite.getCause();
            if (System.getenv("MCCHAJIAN_CMD_DEBUG") != null) {
                System.out.println("[real-shadow] EntityType.create failed: " + cause);
                cause.printStackTrace(System.out);
            }
            throw new IllegalStateException("real-shadow: EntityType.create failed: " + cause, cause);
        } catch (Throwable t) {
            if (System.getenv("MCCHAJIAN_CMD_DEBUG") != null) {
                System.out.println("[real-shadow] EntityType.create failed: " + t);
                t.printStackTrace(System.out);
            }
            throw new IllegalStateException("real-shadow: EntityType.create failed: " + t, t);
        }
    }

    private static final java.util.Map<Object, java.util.Map<Object, Object>> ENTITY_EQUIPMENT =
            java.util.Collections.synchronizedMap(new java.util.IdentityHashMap<Object, java.util.Map<Object, Object>>());

    /**
     * 第 114 轮：LivingEntity 装备槽（setItemSlot/setItemInHand/getItemBySlot/getMainHandItem/
     * getOffhandItem）在 Java 构造实体 finalizeSpawn 中的调用。Java 侧真实记录槽位物品供
     * get 读回；实际生成走 native worldSummon（native 生物初始化自己的装备/属性），因此
     * Java finalizeSpawn 设置的武器/装备不会进入 native 生物（诚实边界）。
     */
    public static void livingEntitySetItemSlot(final Object entity, final Object slot,
                                               final Object stack) {
        if (entity != null && slot != null) {
            java.util.Map<Object, Object> m;
            synchronized (ENTITY_EQUIPMENT) {
                m = ENTITY_EQUIPMENT.get(entity);
                if (m == null) {
                    m = java.util.Collections.synchronizedMap(
                            new java.util.IdentityHashMap<Object, Object>());
                    ENTITY_EQUIPMENT.put(entity, m);
                }
            }
            m.put(String.valueOf(slot), stack);
        }
    }

    public static void livingEntitySetItemInHand(final Object entity, final Object hand,
                                                 final Object stack) {
        livingEntitySetItemSlot(entity, String.valueOf(hand), stack);
    }

    public static Object livingEntityGetItemBySlot(final Object entity, final Object slot) {
        if (entity != null && slot != null && ENTITY_EQUIPMENT.containsKey(entity)) {
            final Object v = ENTITY_EQUIPMENT.get(entity).get(String.valueOf(slot));
            if (v != null) {
                return v;
            }
        }
        return emptyItemStack();
    }

    public static Object livingEntityGetMainHandItem(final Object entity) {
        return livingEntityGetItemBySlot(entity, "MAINHAND");
    }

    public static Object livingEntityGetOffhandItem(final Object entity) {
        return livingEntityGetItemBySlot(entity, "OFFHAND");
    }

    private static Object emptyItemStack() {
        try {
            return shadowClass("net/minecraft/class_1799").getField("field_8037").get(null);
        } catch (Throwable ignored) {
            try {
                return allocateShadowInstance(shadowClass("net/minecraft/class_1799"), 64);
            } catch (Throwable t2) {
                return null;
            }
        }
    }

    private static final java.util.Map<Object, java.util.Map<Object, Object>> SYNCHED_DATA =
            java.util.Collections.synchronizedMap(new java.util.IdentityHashMap<Object, java.util.Map<Object, Object>>());

    /**
     * 第 114 轮：SynchedEntityData 影子壳的 set/get 重写。Java 构造的模组实体在
     * finalizeSpawn 中会写 entityData（如 AnimatedCorruptedIllager 写 Decay/Claws/生成计时）；
     * 这里用真实 Map 保存参数值（get 可读回），不触碰 C++ 同步数据包编码——
     * 实际生成走 native worldSummon（native 生物自带同步数据），Java 侧 entityData 仅作
     * 模组 finalizeSpawn 的可运行存储。
     */
    private static java.util.Map<Object, Object> synchedDataMap(final Object data) {
        synchronized (SYNCHED_DATA) {
            java.util.Map<Object, Object> m = SYNCHED_DATA.get(data);
            if (m == null) {
                m = java.util.Collections.synchronizedMap(new java.util.IdentityHashMap<Object, Object>());
                SYNCHED_DATA.put(data, m);
            }
            return m;
        }
    }

    public static void synchedDataSet(final Object data, final Object param, final Object value) {
        if (data != null && param != null) {
            synchedDataMap(data).put(param, value);
        }
    }

    public static void synchedDataSetForced(final Object data, final Object param, final Object value,
                                            final boolean force) {
        synchedDataSet(data, param, value);
    }

    public static Object synchedDataGet(final Object data, final Object param) {
        if (data == null || param == null) {
            return null;
        }
        return synchedDataMap(data).get(param);
    }

    public static boolean synchedDataIsDirty(final Object data) {
        return false;
    }

    public static Object synchedDataGetItem(final Object data, final Object param) {
        return null;
    }

    public static java.util.List<Object> synchedDataPackDirty(final Object data, final Object buf) {
        return java.util.Collections.emptyList();
    }

    public static void synchedDataAssignValues(final Object data, final java.util.List<?> list) {
        // no-op：Java 侧同步数据不落 native 包
    }

    private static final java.util.concurrent.atomic.AtomicLong ENTITY_SEQ =
            new java.util.concurrent.atomic.AtomicLong();
    private static final java.util.Map<Object, String> ENTITY_TYPE_IDS =
            java.util.Collections.synchronizedMap(new java.util.IdentityHashMap<Object, String>());
    private static final java.util.Map<Object, double[]> ENTITY_POS =
            java.util.Collections.synchronizedMap(new java.util.IdentityHashMap<Object, double[]>());

    private static String entityTypeRegistryId(final Object type) {
        if (type == null) {
            return null;
        }
        try {
            for (final Map.Entry<String, ContentEntry> e
                    : contentByRegistry("minecraft:entity_type").entrySet()) {
                final ContentEntry ce = e.getValue();
                if (ce != null && ce.value == type) {
                    return e.getKey();
                }
            }
        } catch (Throwable ignored) {
            // fall through
        }
        return null;
    }

    /** 第 111 轮：ServerLevel.getCurrentDifficultyAt(BlockPos)（method_8404）：真实
     * DifficultyInstance（真实难度枚举 + 世界时间；区域难度因子按 0 基线，未做 moon/区域缩放）。 */
    public static Object levelCurrentDifficultyAt(final Object level, final Object pos) {
        try {
            final Class<?> diffCls = shadowClass("net/minecraft/class_1267");
            final Object[] vals = diffCls.getEnumConstants();
            Object diff = null;
            if (vals != null && vals.length > 0) {
                int idx = NativeBridge.worldDifficulty();
                if (idx < 0 || idx >= vals.length) {
                    idx = 2;
                }
                diff = vals[idx];
            }
            if (diff == null) {
                try {
                    diff = diffCls.getField("field_5802").get(null);
                } catch (Throwable ignored) {
                    diff = vals == null ? null : vals[0];
                }
            }
            final long dayTime = NativeBridge.worldtimeDayTime();
            final Class<?> instCls = shadowClass("net/minecraft/class_1266");
            return instCls.getConstructor(diffCls, long.class, long.class, float.class)
                    .newInstance(diff, dayTime, dayTime, 0.0F);
        } catch (Throwable t) {
            throw new IllegalStateException("real-shadow: getCurrentDifficultyAt failed: " + t, t);
        }
    }

    /** 第 111 轮：Entity.blockPosition（method_24515）→ 由记录坐标构造真实 BlockPos。 */
    public static Object entityTrackedBlockPosition(final Object entity) {
        final double[] p = entity == null ? null : ENTITY_POS.get(entity);
        if (p == null) {
            return eventBlockPos(0, 0, 0);
        }
        return eventBlockPos((int) Math.floor(p[0]), (int) Math.floor(p[1]),
                (int) Math.floor(p[2]));
    }

    /** 第 111 轮：BlockPos.offset(int,int,int)（method_10069）→ 真实坐标偏移后的 BlockPos。 */
    public static Object blockPosOffset(final Object pos, final int dx, final int dy, final int dz) {
        int x = 0;
        int y = 0;
        int z = 0;
        if (pos != null) {
            try {
                x = ((Number) blockPosField(pos, "field_11175")).intValue();
                y = ((Number) blockPosField(pos, "field_11174")).intValue();
                z = ((Number) blockPosField(pos, "field_11173")).intValue();
            } catch (Throwable ignored) {
                // keep 0
            }
        }
        return eventBlockPos(x + dx, y + dy, z + dz);
    }

    /** 第 111 轮：Entity.setPos / moveTo（method_5814）→ 记录真实实体坐标（供 native summon）。 */
    public static void entitySetPos(final Object entity, final double x, final double y,
                                    final double z) {
        if (entity == null) {
            return;
        }
        ENTITY_POS.put(entity, new double[] {x, y, z});
    }

    /**
     * 第 111 轮：Mob.populateDefaultEquipmentSlots / populateDefaultEquipmentEnchantments
     * （method_5964 / method_5984）：shadow 实体的 Java 装备/附魔填充未建模 → 真实 no-op；
     * 实际生成的生物由 native worldSummon 子系统初始化（等价于 /summon 的 native 装备/属性
     * 路径）。边界：模组覆写的 Java 装备逻辑不生效。
     */
    public static void mobPopulateDefaultEquipmentSlots(final Object mob, final Object random,
                                                        final Object difficulty) {
        // native spawn 负责实际生物初始化
    }

    public static void mobPopulateDefaultEquipmentEnchantments(final Object mob,
                                                               final Object accessor,
                                                               final Object random,
                                                               final Object difficulty) {
        // native spawn 负责实际生物初始化
    }

    /** 第 111 轮：Mob.getNavigation（method_5942）→ 真实 class_1408 壳（stop() 为 no-op）。 */
    public static Object mobGetNavigation(final Object mob) {
        try {
            // 模组（CorruptedIllager 等）会把 getNavigation() 强转为 GroundPathNavigation
            // （class_1409）；返回其真实影子壳（stop() 由 class_1408 的 pathNavStop 重写接管）。
            final Class<?> nav = shadowClass("net/minecraft/class_1409");
            // 必须绑定 C++ shadow 内存：模组 finalizeSpawn 会写导航字段（method_70687 等）。
            return allocateShadowInstance(nav, 512);
        } catch (Throwable t) {
            throw new IllegalStateException("real-shadow: getNavigation failed: " + t, t);
        }
    }

    /** 第 111 轮：PathNavigation.stop（method_6340）：AI 导航未建模 → 真实 no-op。 */
    public static void pathNavStop(final Object nav) {
        // 原生 /summon 实体由 C++ AI 驱动；Java 侧导航 stop 无操作。
    }

    /**
     * 第 111 轮：Mob.finalizeSpawn（method_5943）：shadow 实体构造链不执行原版 AI/装备初始化；
     * 实际生成交给 native mob 子系统（worldSummon 自带 native 最终化），此处直接返回 groupData。
     * 边界：模组 finalizeSpawn 覆写逻辑（若在模组实体上）不会执行。
     */
    public static Object mobFinalizeSpawn(final Object mob, final Object levelAccessor,
                                          final Object difficulty, final Object reason,
                                          final Object groupData) {
        return groupData;
    }

    /**
     * 第 111 轮：ServerLevelAccessor.addFreshEntityWithPassengers（method_30771）：
     * 对经 EntityType.create 创建并 setPos 的实体，调用真实 native
     * {@link NativeBridge#worldSummon(String,double,double,double)} 在世界中生成同类型生物；
     * 失败抛真实异常（不伪造成功）。未映射的 Java 实体如实拒绝。
     */
    public static void levelAddFreshEntityWithPassengers(final Object level, final Object entity) {
        if (entity == null) {
            return;
        }
        final String typeId = ENTITY_TYPE_IDS.get(entity);
        final double[] pos = ENTITY_POS.get(entity);
        if (typeId == null || pos == null) {
            throw new UnsupportedOperationException(
                    "real-shadow: addFreshEntityWithPassengers requires an entity created via "
                            + "EntityType.create + setPos (type=" + typeId + ", pos=" + pos + ")");
        }
        final int netId = NativeBridge.worldSummon(typeId, pos[0], pos[1], pos[2]);
        if (netId <= 0) {
            throw new IllegalStateException("real-shadow: native worldSummon failed for "
                    + typeId + " at (" + pos[0] + "," + pos[1] + "," + pos[2] + "): "
                    + NativeBridge.worldLastError());
        }
    }

    private static final java.util.Map<Object, Object> LEVEL_RANDOM_SOURCES =
            java.util.Collections.synchronizedMap(new java.util.IdentityHashMap<Object, Object>());

    /**
     * ServerLevel.getRandom()（method_8409）：真实 RandomSource 接口代理，背后是
     * java.util.Random（以世界真实种子为基线；fork 派生新流）。真实随机行为，但序列不是
     * 原版 Xoroshiro/位级同序（诚实边界）。
     */
    public static Object serverLevelRandom(final Object level) {
        if (level == null) {
            return newRandomSource(worldSeed() ^ 0x9E3779B97F4A7C15L);
        }
        Object rng = LEVEL_RANDOM_SOURCES.get(level);
        if (rng != null) {
            return rng;
        }
        synchronized (LEVEL_RANDOM_SOURCES) {
            rng = LEVEL_RANDOM_SOURCES.get(level);
            if (rng == null) {
                final long seed = worldSeed() ^ (31L * level.hashCode() + 0x5DEECE66DL);
                rng = newRandomSource(seed);
                LEVEL_RANDOM_SOURCES.put(level, rng);
            }
        }
        return rng;
    }

    // ---- 第 133 轮：LegacyRandomSource / BitRandomSource 真实随机语义 --------------------
    // 真实 1.21.11 LegacyRandomSource：48-bit LCG `seed = (seed * 25214903917 + 11) & MASK`，
    // next(bits) = (int)(seed >> (48 - bits))；构造器先 setSeed(seed) = (seed ^ MULT) & MASK。
    // BitRandomSource 默认方法按真实源码逐条实现（nextInt(bound) 的幂次分支/拒绝循环、
    // nextLong/nextBoolean/nextFloat/nextDouble 的位宽组合、MarsagliaPolarGaussian 缓存）。
    private static final long RANDOM_MULTIPLIER = 25214903917L;
    private static final long RANDOM_INCREMENT = 11L;
    private static final long RANDOM_MASK = 281474976710655L;

    private static final class LegacyRandomState {
        long seed;
        double nextNextGaussian;
        boolean haveNextNextGaussian;
    }

    private static final java.util.Map<Object, LegacyRandomState> LEGACY_RANDOM_STATES =
            java.util.Collections.synchronizedMap(
                    new java.util.IdentityHashMap<Object, LegacyRandomState>());

    /** LegacyRandomSource(long) 构造器真实语义（替换生成构造器的丢 seed 行为）。 */
    public static void legacyRandomSourceInit(final Object self, final long seed) {
        if (self == null) {
            return;
        }
        final LegacyRandomState st = new LegacyRandomState();
        st.seed = (seed ^ RANDOM_MULTIPLIER) & RANDOM_MASK;
        LEGACY_RANDOM_STATES.put(self, st);
    }

    /** LegacyRandomSource.setSeed(long)：重置种子并清理高斯缓存。 */
    public static void legacyRandomSourceSetSeed(final Object self, final long seed) {
        if (self == null) {
            return;
        }
        final LegacyRandomState st = new LegacyRandomState();
        st.seed = (seed ^ RANDOM_MULTIPLIER) & RANDOM_MASK;
        LEGACY_RANDOM_STATES.put(self, st);
    }

    private static LegacyRandomState legacyRandomState(final Object self) {
        final LegacyRandomState st = self == null ? null : LEGACY_RANDOM_STATES.get(self);
        if (st == null) {
            throw new IllegalStateException("real-shadow: LegacyRandomSource used without seed "
                    + "initialization (missing: new LegacyRandomSource(long) or setSeed)");
        }
        return st;
    }

    /** LegacyRandomSource.next(int bits)：真实 48-bit LCG 一步。 */
    public static int legacyRandomSourceNext(final Object self, final int bits) {
        if (bits < 0 || bits > 48) {
            throw new IllegalArgumentException("real-shadow: next(bits) out of range: " + bits);
        }
        final LegacyRandomState st = legacyRandomState(self);
        synchronized (st) {
            final long l = st.seed;
            final long l1 = (l * RANDOM_MULTIPLIER + RANDOM_INCREMENT) & RANDOM_MASK;
            st.seed = l1;
            return (int) (l1 >> (48 - bits));
        }
    }

    /** BitRandomSource 的 next(bits)：LegacyRandomSource 走 LCG；其它实现反射其 next(int)。 */
    private static int bitRandomNext(final Object self, final int bits) {
        if (self == null) {
            throw new NullPointerException("randomSource");
        }
        if (LEGACY_RANDOM_STATES.get(self) != null) {
            return legacyRandomSourceNext(self, bits);
        }
        try {
            java.lang.reflect.Method m = null;
            try {
                m = self.getClass().getMethod("method_43156", int.class);
            } catch (final NoSuchMethodException ignored) {
                m = self.getClass().getMethod("next", int.class);
            }
            m.setAccessible(true);
            return ((Number) m.invoke(self, Integer.valueOf(bits))).intValue();
        } catch (final Throwable t) {
            throw new IllegalStateException("real-shadow: BitRandomSource.next(" + bits
                    + ") unavailable for " + self.getClass().getName() + ": " + t, t);
        }
    }

    /** BitRandomSource.nextInt() = next(32)。 */
    public static int bitRandomNextInt(final Object self) {
        return bitRandomNext(self, 32);
    }

    /** BitRandomSource.nextInt(int bound)：真实幂次分支与拒绝循环（bound<=0 抛 IAE）。 */
    public static int bitRandomNextIntBound(final Object self, final int bound) {
        if (bound <= 0) {
            throw new IllegalArgumentException("Bound must be positive");
        }
        if ((bound & (bound - 1)) == 0) {
            return (int) ((long) bound * (long) bitRandomNext(self, 31) >> 31);
        }
        int i;
        int i1;
        do {
            i = bitRandomNext(self, 31);
            i1 = i % bound;
        } while (i - i1 + (bound - 1) < 0);
        return i1;
    }

    /** BitRandomSource.nextLong() = (next(32) << 32) + next(32)。 */
    public static long bitRandomNextLong(final Object self) {
        final int i = bitRandomNext(self, 32);
        final int i1 = bitRandomNext(self, 32);
        return ((long) i << 32) + (long) i1;
    }

    /** BitRandomSource.nextBoolean() = next(1) != 0。 */
    public static boolean bitRandomNextBoolean(final Object self) {
        return bitRandomNext(self, 1) != 0;
    }

    /** BitRandomSource.nextFloat() = (float) next(24) * 5.9604645E-8F。 */
    public static float bitRandomNextFloat(final Object self) {
        return (float) bitRandomNext(self, 24) * 5.9604645E-8F;
    }

    /** BitRandomSource.nextDouble()：真实 26/27 位组合 * 2^-53。 */
    public static double bitRandomNextDouble(final Object self) {
        final int i = bitRandomNext(self, 26);
        final int i1 = bitRandomNext(self, 27);
        final long l = ((long) i << 27) + (long) i1;
        return (double) ((float) l * 1.110223E-16F);
    }

    /** LegacyRandomSource.nextGaussian()：MarsagliaPolarGaussian 真实算法（缓存下一值）。 */
    public static double legacyRandomSourceNextGaussian(final Object self) {
        final LegacyRandomState st = legacyRandomState(self);
        synchronized (st) {
            if (st.haveNextNextGaussian) {
                st.haveNextNextGaussian = false;
                return st.nextNextGaussian;
            }
            double d;
            double d1;
            double d2;
            do {
                d = 2.0 * bitRandomNextDouble(self) - 1.0;
                d1 = 2.0 * bitRandomNextDouble(self) - 1.0;
                d2 = d * d + d1 * d1;
            } while (d2 >= 1.0 || d2 == 0.0);
            final double squareRoot = Math.sqrt(-2.0 * Math.log(d2) / d2);
            st.nextNextGaussian = d1 * squareRoot;
            st.haveNextNextGaussian = true;
            return d * squareRoot;
        }
    }

    private static Object newRandomSource(final long seed) {
        try {
            final Class<?> iface = shadowClass("net/minecraft/class_5819");
            final java.util.Random random = new java.util.Random(seed);
            final Object[] holder = new Object[1];
            final Object proxy = java.lang.reflect.Proxy.newProxyInstance(iface.getClassLoader(),
                    new Class<?>[] {iface}, (p, method, args) -> {
                        final String n = method.getName();
                        final Class<?> rt = method.getReturnType();
                        final int argc = args == null ? 0 : args.length;
                        switch (n) {
                            case "toString":
                                return "ShadowRandomSource[java.util.Random]";
                            case "hashCode":
                                return System.identityHashCode(p);
                            case "equals":
                                return p == (argc == 0 ? null : args[0]);
                            case "method_43052": // setSeed(long)
                                if (argc == 1 && args[0] instanceof Number) {
                                    random.setSeed(((Number) args[0]).longValue());
                                }
                                return null;
                            case "method_33650": // consumeCount(int)
                                if (argc == 1 && args[0] instanceof Number) {
                                    for (int i = 0; i < ((Number) args[0]).intValue(); i++) {
                                        random.nextInt();
                                    }
                                }
                                return null;
                            case "method_43055": // nextLong()
                                return Long.valueOf(random.nextLong());
                            case "method_43056": // nextBoolean()
                                return Boolean.valueOf(random.nextBoolean());
                            case "method_43057": // nextFloat()
                                return Float.valueOf(random.nextFloat());
                            case "method_43058": // nextDouble()
                                return Double.valueOf(random.nextDouble());
                            case "method_43059": // nextGaussian()
                                return Double.valueOf(random.nextGaussian());
                            case "method_43054": // nextInt()
                                return Integer.valueOf(random.nextInt());
                            case "method_43048": // nextInt(int bound)
                                if (argc == 1 && args[0] instanceof Number) {
                                    final int bound = ((Number) args[0]).intValue();
                                    if (bound <= 0) {
                                        return Integer.valueOf(0);
                                    }
                                    return Integer.valueOf(random.nextInt(bound));
                                }
                                return Integer.valueOf(0);
                            case "method_43051": // nextInt(int origin, int bound)
                                if (argc == 2 && args[0] instanceof Number
                                        && args[1] instanceof Number) {
                                    final int origin = ((Number) args[0]).intValue();
                                    final int bound = ((Number) args[1]).intValue();
                                    if (bound <= origin) {
                                        return Integer.valueOf(origin);
                                    }
                                    return Integer.valueOf(origin + random.nextInt(bound - origin));
                                }
                                return Integer.valueOf(0);
                            case "method_39332": // nextIntBetweenInclusive(int min, int max)
                                if (argc == 2 && args[0] instanceof Number
                                        && args[1] instanceof Number) {
                                    final int min = ((Number) args[0]).intValue();
                                    final int max = ((Number) args[1]).intValue();
                                    if (max < min) {
                                        return Integer.valueOf(min);
                                    }
                                    return Integer.valueOf(min + random.nextInt(max - min + 1));
                                }
                                return Integer.valueOf(0);
                            case "method_38420": // fork()
                            case "method_43047":
                            case "method_43050":
                            case "method_43053":
                                return newRandomSource(random.nextLong());
                            default:
                                break;
                        }
                        if (rt == boolean.class) {
                            return Boolean.valueOf(random.nextBoolean());
                        }
                        if (rt == int.class) {
                            return Integer.valueOf(random.nextInt());
                        }
                        if (rt == long.class) {
                            return Long.valueOf(random.nextLong());
                        }
                        if (rt == float.class) {
                            return Float.valueOf(random.nextFloat());
                        }
                        if (rt == double.class) {
                            return Double.valueOf(random.nextDouble());
                        }
                        if (rt == void.class) {
                            return null;
                        }
                        if (rt.getName().equals("net.minecraft.class_5819")) {
                            return newRandomSource(random.nextLong());
                        }
                        return null;
                    });
            holder[0] = proxy;
            return proxy;
        } catch (Throwable t) {
            throw new IllegalStateException("real-shadow: cannot create RandomSource: " + t, t);
        }
    }

    /** ServerLevel.getSeed()（method_8412）：真实世界种子（level.dat / 世界单例）。 */
    public static long serverLevelSeed(final Object level) {
        return worldSeed();
    }

    /** ServerLevel.getLevel()（method_8410）：ServerLevel 返回自身（真实语义）。 */
    public static Object serverLevelSelf(final Object level) {
        return level;
    }

    /** ServerLevel.getChunkSource()（method_14178）：真实 class_3215 壳（Java 侧无已加载区块）。 */
    public static Object serverLevelChunkSource(final Object level) {
        Object cache = SERVER_CHUNK_CACHE;
        if (cache != null) {
            return cache;
        }
        synchronized (RealShadowRuntime.class) {
            cache = SERVER_CHUNK_CACHE;
            if (cache == null) {
                try {
                    final Class<?> cacheType = shadowClass("net/minecraft/class_3215");
                    cache = allocateShadowInstance(cacheType, 204);
                    // 第 133 轮：ServerChunkCache.getGeneratorState()（method_46642）读 ref 槽
                    // S_2336CA44=72；写入非空 ChunkGeneratorStructureState 壳（class_7869, 64B），
                    // 使 StructurePlacement.isStructureChunk(state,x,z) 的实参可被 shadow 引用
                    // 校验接受（本运行时无结构放置引擎，C++ 侧恒返回 false）。
                    try {
                        final Class<?> stateType = shadowClass("net/minecraft/class_7869");
                        final Object state = allocateShadowInstance(stateType, 64);
                        final Class<?> mem = Class.forName("gen_nms.shadow.ShadowMemory", true,
                                cacheType.getClassLoader());
                        mem.getMethod("writeRef", Object.class, int.class, Object.class)
                                .invoke(null, cache, 72, state);
                        try {
                            cacheType.getField("field_40900").set(cache, state);
                        } catch (Throwable ignored) {
                            // 字段名随映射变化；权威槽位已写入。
                        }
                    } catch (Throwable ignored) {
                        // 结构状态壳写入失败不阻断 ServerChunkCache 壳创建。
                    }
                    SERVER_CHUNK_CACHE = cache;
                } catch (Throwable t) {
                    throw new IllegalStateException(
                            "real-shadow: cannot create ServerChunkCache shell", t);
                }
            }
        }
        return cache;
    }

    /** ServerChunkCache.getChunkNow(x,z)（method_21730）：Java 侧没有已加载 LevelChunk → null。 */
    public static Object serverChunkNow(final Object chunkSource, final int chunkX, final int chunkZ) {
        return null;
    }

    /**
     * 第 103 轮：Entity.blockPosition()（method_24515）→ 绑定 Bukkit 玩家真实坐标的
     * BlockPos；未绑定位置的合成实体返回 null（不编造坐标）。
     */
    public static Object entityBlockPosition(final Object entity) {
        final Object sender = playerSender(entity);
        if (!(sender instanceof org.bukkit.entity.Player)) {
            return null;
        }
        try {
            final org.bukkit.Location loc = ((org.bukkit.entity.Player) sender).getLocation();
            if (loc == null) {
                return null;
            }
            final Class<?> posType = shadowClass("net/minecraft/class_2338");
            return posType.getConstructor(int.class, int.class, int.class)
                    .newInstance(loc.getBlockX(), loc.getBlockY(), loc.getBlockZ());
        } catch (Throwable t) {
            return null;
        }
    }

    /** 第 103 轮：Entity.chunkPosition()（method_31476）→ 真实玩家所在区块 ChunkPos。 */
    public static Object entityChunkPosition(final Object entity) {
        final Object sender = playerSender(entity);
        if (!(sender instanceof org.bukkit.entity.Player)) {
            return null;
        }
        try {
            final org.bukkit.Location loc = ((org.bukkit.entity.Player) sender).getLocation();
            if (loc == null) {
                return null;
            }
            final Class<?> chunkType = shadowClass("net/minecraft/class_1923");
            return chunkType.getConstructor(int.class, int.class)
                    .newInstance(loc.getBlockX() >> 4, loc.getBlockZ() >> 4);
        } catch (Throwable t) {
            return null;
        }
    }

    /** 第 103 轮：Entity.level()（method_73183）→ 绑定玩家所在维度 ServerLevel 壳。 */
    public static Object entityLevel(final Object entity) {
        return serverPlayerLevel(entity);
    }

    /** PlayerList.getPlayers()（method_14571）：当前在线真实玩家的连接绑定壳列表。 */
    public static Object playerListPlayers(final Object playerList) {
        final java.util.List<Object> out = new java.util.ArrayList<Object>();
        try {
            final Class<?> playerType = shadowClass("net/minecraft/class_3222");
            for (com.mcchajian.rt.bukkit.McPlayer online
                    : com.mcchajian.rt.player.PlayerRegistry.online()) {
                if (online == null || !online.isOnline()) {
                    continue;
                }
                final Object shell = playerShellFor(online, playerType);
                if (shell != null) {
                    out.add(shell);
                }
            }
        } catch (Throwable ignored) {
            // 返回当前已构建部分；不伪造玩家
        }
        return out;
    }
}
