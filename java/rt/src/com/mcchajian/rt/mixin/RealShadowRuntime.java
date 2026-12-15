package com.mcchajian.rt.mixin;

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
        }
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
        final LinkedHashMap<String, Object> byId = new LinkedHashMap<String, Object>();
        final LinkedHashMap<Object, String> ids = new LinkedHashMap<Object, String>();
        final LinkedHashMap<String, Integer> numeric = new LinkedHashMap<String, Integer>();

        RegistryData(final String registryId) {
            this.registryId = registryId;
        }

        synchronized int idOf(final String id) {
            Integer n = numeric.get(id);
            if (n == null) {
                n = Integer.valueOf(numeric.size());
                numeric.put(id, n);
            }
            return n.intValue();
        }
    }

    private static final Map<Object, RegistryData> REGISTRY_DATA =
            Collections.synchronizedMap(new java.util.IdentityHashMap<Object, RegistryData>());

    /** 类初始化顺序：REGISTRY_DATA 必须在首次使用前存在。 */
    private static RegistryData dataOf(final Object registry) {
        RegistryData data = REGISTRY_DATA.get(registry);
        if (data == null && registry != null) {
            data = UNMANAGED_REGISTRY_DATA.get(registry);
            if (data == null) {
                data = new RegistryData("unmanaged:" + Integer.toHexString(System.identityHashCode(registry)));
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
        final boolean root = "field_41167".equals(field);
        final String path = root ? "root" : BUILTIN_FIELDS.get(field);
        final String registryId = root ? "minecraft:root"
                : "minecraft:" + (path == null ? field : path);
        final RegistryData data = new RegistryData(registryId);
        data.rootRegistry = root;
        proxy = Proxy.newProxyInstance(iface.getClassLoader(), new Class<?>[] { iface },
                new RegistryHandler(data));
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

    /** 创建 ResourceKey 真实对象：registryName/identifier 写入生成的两个字段。 */
    static Object newResourceKey(final Class<?> keyClass, final String registryNameText,
                                 final String identifierText) {
        try {
            final String[] reg = splitLocation(registryNameText, ':');
            final String[] id = splitLocation(identifierText, ':');
            final Object key = keyClass.getDeclaredConstructor().newInstance();
            keyClass.getMethod("setField_25137", shadowClass("net/minecraft/class_2960"))
                    .invoke(key, newIdentifier(reg[0], reg[1]));
            keyClass.getMethod("setField_25138", shadowClass("net/minecraft/class_2960"))
                    .invoke(key, newIdentifier(id[0], id[1]));
            return key;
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
        synchronized (data) {
            if (data.byId.containsKey(id)) {
                throw new IllegalStateException("Adding duplicate key '" + id + "' for registry "
                        + data.registryId);
            }
            data.byId.put(id, value);
            data.ids.put(value, id);
            data.idOf(id);
        }
        return value;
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
                        || "method_35842".equals(name))) {
                // BuiltInRegistries.REGISTRY (root): getValue/get/getOptional/containsKey(id)
                // resolves to the same managed proxy as the corresponding BuiltInRegistries.X field.
                final String full = registryIdText(args[0]);
                final int colon = full.indexOf(':');
                final String regPath = colon >= 0 ? full.substring(colon + 1) : full;
                final String targetField = BUILTIN_PATH_TO_FIELD.get(regPath);
                final Object reg = targetField == null ? null
                        : builtinRegistry(shadowClass("net/minecraft/class_2378"), targetField);
                if ("method_10250".equals(name) || "method_35842".equals(name)) {
                    return Boolean.valueOf(reg != null);
                }
                if ("method_10223".equals(name) || "method_17966".equals(name)
                        || "method_31189".equals(name)) {
                    return Optional.ofNullable(reg);
                }
                return reg;
            }
            switch (name) {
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
                    case "method_63535": // getValue(Identifier)
                    case "method_29107": // getValue(ResourceKey)
                        return data.byId.get(registryIdText(args[0]));
                    case "method_10223": // get(Identifier) -> Optional
                    case "method_17966": // getOptional(Identifier)
                    case "method_31189": // getOptional(ResourceKey)
                    case "method_46746": // RegistryLookup.get(ResourceKey) -> Optional (values, not Holder)
                        return Optional.ofNullable(data.byId.get(registryIdText(args[0])));
                    case "method_10221": // getKey(value) -> Identifier
                        return identifierFor(data, data.ids.get(args[0]));
                    case "method_10206": // getId(value)
                    {
                        final String id = data.ids.get(args[0]);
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
                    case "method_10220": // stream()
                    case "method_42017": // stream() (alternate)
                        return new ArrayList<Object>(data.byId.values()).stream();
                    case "method_46765": // key() -> ResourceKey<? extends Registry<T>>
                        return resourceKeyFor(data, data.registryId);
                    case "method_40276": // freeze() -> this
                    case "method_40274":
                        return proxy;
                    case "method_60385": // getAny()
                    case "method_40265": // get(int)
                    case "method_10240": // getRandom(RandomSource)
                    case "method_57058": // registrationInfo(ResourceKey)
                        return Optional.empty();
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
                    case "method_39673": // byNameCodec -> real DFU Codec (Codec.STRING placeholder;
                    case "method_40294": // holderByNameCodec      name/value mapping not built)
                        try {
                            return Class.forName("com.mojang.serialization.Codec")
                                    .getField("STRING").get(null);
                        } catch (ReflectiveOperationException codecMissing) {
                            throw new UnsupportedOperationException("real-shadow registry "
                                    + data.registryId + ": Codec.STRING unavailable");
                        }
                    case "method_40295": // asHolderIdMap
                    case "method_57059": // referenceHolderWithLifecycle
                    case "method_40269": // createIntrusiveHolder
                    case "method_47983": // wrapAsHolder
                    case "method_47985": // registerForHolder(Identifier)
                    case "method_47984": // registerForHolder(ResourceKey)
                    case "method_46747": // getOrThrow(ResourceKey) -> Holder.Reference (not constructible)
                    case "method_57061": // safeCastToReference
                    case "method_62683": // prepareTagReload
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
}
