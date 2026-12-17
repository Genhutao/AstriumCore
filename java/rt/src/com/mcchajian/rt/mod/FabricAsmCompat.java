package com.mcchajian.rt.mod;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.ClassNode;

/**
 * Fabric-ASM / mm_kilt 兼容层（不依赖 Sponge Mixin）。
 *
 * <p>真实 Fabric-ASM（{@code xyz.bluspring.fork.mm}，jar-in-jar 于 fish-of-thieves）在真实
 * Fabric 上由 mixin 插件 {@code Plugin.onLoad} 接线：反射进 Sponge Mixin 的 transformer 取得
 * {@code Extensions}，注册 {@code Extension}/{@code ExtensionClassExporter}，把
 * {@code ClassTinkerers} 的转换/替换/枚举扩展挂到 mixin 的类变换管线。本运行时没有 Sponge
 * Mixin，因此这里做等价接线：
 *
 * <ol>
 *   <li><b>hookUp</b>：反射调用 {@code ClassTinkerers.INSTANCE.hookUp(...)}，传入本类持有的
 *       {@code clazzes}/{@code replacers}/{@code tinkerers}/{@code enumExtensions}/
 *       {@code postTinkerers} 容器（真实插件传的是 UnremovableMap/Plugin$1..$4；这里直接用自己的
 *       容器，事后再做与 {@code Plugin$4} 相同的登记）；</li>
 *   <li><b>early risers</b>：{@code ModLoader} 执行 {@code mm_kilt:early_risers} 入口（fish-of-thieves
 *       的 {@code EarlyRisers.run()} 会调用 {@code ClassTinkerers.enumBuilder(...).addEnumSubclass(...)
 *       .build()}），{@code build()} 把 {@code EnumAdder} 放进本类的 {@code enumExtensions} 集合；</li>
 *   <li><b>finishEarlyRisers</b>：对每个 {@code EnumAdder} 反射调用 Fabric-ASM 自己的
 *       {@code EnumExtender.makeEnumExtender(adder)} 得到枚举类变换器并登记为
 *       {@code addTransformation(adder.type, ...)}；对 {@code addEnumSubclass} 的
 *       {@code structClass} 调 {@code EnumSubclasser.makeStructFixer(...)} 并登记为
 *       {@code addReplacement(structClass, ...)}（父 struct 同理，等价 {@code Plugin$4} +
 *       {@code Plugin.getMixins}）；生成出来的常量子类字节由 {@code ClassTinkerers.define}
 *       写入 {@code clazzes}；</li>
 *   <li><b>应用</b>：{@code ShadowClassLoader} 定义影子类前应用对应 transformation（如
 *       {@code net/minecraft/class_4763$class_5486} 的枚举扩展），并能按内部名直接提供
 *       {@code clazzes} 里的生成类；{@code ModClassLoader} 定义模组类前应用 replacer /
 *       tinkerer / postTinkerer（如 {@code TropicalIslandGrassColorModifier}/{@code FOTGrassModifier}
 *       的 struct fixer）。</li>
 * </ol>
 *
 * <p>失败时如实打印原因（不静默伪造）：枚举扩展登记失败会让后续 {@code ClassTinkerers.getEnum}
 * 找不到常量而令对应模组初始化失败，日志里会先出现本类的 ERROR 行。
 */
public final class FabricAsmCompat {
    private static final String PREFIX = "[mod] fabric-asm: ";
    private static final String CLASS_TINKERERS = "xyz.bluspring.fork.mm.api.ClassTinkerers";
    private static final String ENUM_ADDER = "xyz.bluspring.fork.mm.api.EnumAdder";
    private static final String ENUM_EXTENDER = "xyz.bluspring.fork.mm.EnumExtender";
    private static final String ENUM_SUBCLASSER = "xyz.bluspring.fork.mm.EnumSubclasser";

    private static volatile boolean available;
    private static volatile Class<?> tinkerersClass;
    private static volatile Object tinkerersInstance;
    private static volatile Set<Object> enumExtensions;

    /** {@code ClassTinkerers.define} 写入的生成类字节（key 形如 {@code /net/minecraft/X.class}）。 */
    private static volatile Map<String, byte[]> generated;
    /** {@code addTransformation}: 内部名（斜杠）→ 变换器集合。 */
    private static volatile Map<String, Set<Consumer<ClassNode>>> transformers;
    /** {@code addReplacement}: 内部名（斜杠）→ 替换器。 */
    private static volatile Map<String, Consumer<ClassNode>> replacers;
    /** {@code addPostTransformation}: 内部名（斜杠）→ 变换器集合。 */
    private static volatile Map<String, Set<Consumer<ClassNode>>> postTransformers;

    private static volatile boolean finished;

    private FabricAsmCompat() {
    }

    public static boolean available() {
        return available;
    }

    /**
     * 检测 Fabric-ASM 是否存在并完成 {@code ClassTinkerers.hookUp}。不存在时静默返回；
     * 存在但接线失败时打印原因并保持 {@link #available()} 为 false（early risers 随后不会执行，
     * 对应模组会在 {@code getEnum} 处如实失败）。
     */
    @SuppressWarnings({"unchecked", "rawtypes"})
    public static synchronized void prepare(final ClassLoader loader) {
        if (available || loader == null) {
            return;
        }
        try {
            final Class<?> ct = Class.forName(CLASS_TINKERERS, true, loader);
            final Object instance = ct.getField("INSTANCE").get(null);
            final Map<String, byte[]> clazzes = new java.util.concurrent.ConcurrentHashMap<String, byte[]>();
            final Map<String, Consumer<ClassNode>> replacerMap = new java.util.concurrent.ConcurrentHashMap<String, Consumer<ClassNode>>();
            final Map<String, Set<Consumer<ClassNode>>> tinkererMap = new java.util.concurrent.ConcurrentHashMap<String, Set<Consumer<ClassNode>>>();
            final Map<String, Set<Consumer<ClassNode>>> postMap = new java.util.concurrent.ConcurrentHashMap<String, Set<Consumer<ClassNode>>>();
            final Set<Object> enums = java.util.Collections.synchronizedSet(new LinkedHashSet<Object>());
            final Consumer<java.net.URL> urlConsumer = url -> {
            };
            final Method hookUp = ct.getMethod("hookUp", Consumer.class, Map.class, Map.class,
                    Map.class, Set.class, Map.class);
            hookUp.invoke(instance, urlConsumer, clazzes, replacerMap, tinkererMap, enums, postMap);
            generated = clazzes;
            replacers = replacerMap;
            transformers = tinkererMap;
            postTransformers = postMap;
            tinkerersClass = ct;
            tinkerersInstance = instance;
            enumExtensions = enums;
            available = true;
            System.out.println(PREFIX + "hookUp ok (" + ct.getName() + ")");
        } catch (ClassNotFoundException absent) {
            // 没有模组携带 Fabric-ASM：正常情况，保持静默。
        } catch (Throwable t) {
            System.out.println(PREFIX + "ERROR hookUp failed: " + t);
        }
    }

    /**
     * early risers 执行完毕后的登记：把 {@code enumExtensions} 里的每个 {@code EnumAdder} 转成
     * 实际的枚举变换器 + struct fixer（复用 Fabric-ASM 自己的 {@code EnumExtender}/
     * {@code EnumSubclasser} 字节码生成器）。
     */
    public static synchronized void finishEarlyRisers(final ClassLoader loader) {
        if (!available || finished || enumExtensions == null) {
            return;
        }
        finished = true;
        final List<Object> adders;
        synchronized (enumExtensions) {
            adders = new ArrayList<Object>(enumExtensions);
        }
        if (adders.isEmpty()) {
            System.out.println(PREFIX + "no enum extensions registered");
            return;
        }
        int transformersAdded = 0;
        int fixersAdded = 0;
        try {
            final Class<?> adderClass = Class.forName(ENUM_ADDER, true, loader);
            final Class<?> additionClass = Class.forName(ENUM_ADDER + "$EnumAddition", true, loader);
            final Class<?> extenderClass = Class.forName(ENUM_EXTENDER, true, loader);
            final Class<?> subclasserClass = Class.forName(ENUM_SUBCLASSER, true, loader);
            final Method makeEnumExtender = extenderClass.getDeclaredMethod("makeEnumExtender", adderClass);
            makeEnumExtender.setAccessible(true);
            final Method addTransformation = tinkerersClass.getMethod("addTransformation", String.class, Consumer.class);
            final Method addReplacement = tinkerersClass.getMethod("addReplacement", String.class, Consumer.class);
            final Method isEnumSubclass = additionClass.getMethod("isEnumSubclass");
            final java.lang.reflect.Field structClassField = additionClass.getField("structClass");
            final Method makeStructFixerAddition = subclasserClass.getDeclaredMethod("makeStructFixer", additionClass, String.class);
            makeStructFixerAddition.setAccessible(true);
            final Method makeStructFixerParent = subclasserClass.getDeclaredMethod("makeStructFixer", String.class, String.class);
            makeStructFixerParent.setAccessible(true);
            final Method getParentStructs = subclasserClass.getDeclaredMethod("getParentStructs", String.class);
            getParentStructs.setAccessible(true);
            final Method getAdditions = adderClass.getMethod("getAdditions");
            final java.lang.reflect.Field typeField = adderClass.getField("type");
            final Map<String, String> enumStructParents = new LinkedHashMap<String, String>();
            for (Object adder : adders) {
                final String type = String.valueOf(typeField.get(adder));
                try {
                    final Object extender = makeEnumExtender.invoke(null, adder);
                    addTransformation.invoke(null, type, extender);
                    transformersAdded++;
                    final Collection<?> additions = (Collection<?>) getAdditions.invoke(adder);
                    for (Object addition : additions) {
                        final boolean subclass = Boolean.TRUE.equals(isEnumSubclass.invoke(addition));
                        if (!subclass) {
                            continue;
                        }
                        final String structClass = String.valueOf(structClassField.get(addition));
                        final Object fixer = makeStructFixerAddition.invoke(null, addition, type);
                        addReplacement.invoke(null, structClass, fixer);
                        fixersAdded++;
                        try {
                            final List<?> parents = (List<?>) getParentStructs.invoke(null, structClass);
                            for (Object parent : parents) {
                                final String parentName = String.valueOf(
                                        parent.getClass().getField("name").get(parent));
                                enumStructParents.put(parentName, type);
                            }
                        } catch (Throwable t) {
                            System.out.println(PREFIX + "warning: parent structs of " + structClass
                                    + " unavailable: " + describe(t));
                        }
                    }
                } catch (Throwable t) {
                    System.out.println(PREFIX + "ERROR enum extension " + type + " failed: "
                            + describe(t));
                }
            }
            for (Map.Entry<String, String> entry : enumStructParents.entrySet()) {
                final String structName = entry.getKey();
                if (replacers.containsKey(structName)) {
                    continue;
                }
                try {
                    final Object fixer = makeStructFixerParent.invoke(null, structName, entry.getValue());
                    addReplacement.invoke(null, structName, fixer);
                    fixersAdded++;
                } catch (Throwable t) {
                    System.out.println(PREFIX + "ERROR parent struct fixer " + structName + " failed: "
                            + describe(t));
                }
            }
        } catch (Throwable t) {
            System.out.println(PREFIX + "ERROR finishEarlyRisers failed: " + describe(t));
        }
        System.out.println(PREFIX + "enum-extensions=" + transformersAdded
                + " replacements=" + fixersAdded
                + " generated-classes=" + (generated == null ? 0 : generated.size()));
        if (transformers != null) {
            for (String key : transformers.keySet()) {
                System.out.println(PREFIX + "enum transform key=" + key);
            }
        }
    }

    /** 生成类（{@code ClassTinkerers.define} 写入 {@code clazzes}）的字节；无则 null。 */
    public static byte[] generatedClass(final String internalName) {
        final Map<String, byte[]> map = generated;
        if (map == null || internalName == null || map.isEmpty()) {
            return null;
        }
        final String base = internalName.replace('.', '/');
        byte[] bytes = map.get("/" + base + ".class");
        if (bytes == null) {
            bytes = map.get(base + ".class");
        }
        return bytes;
    }

    /**
     * 影子类定义前应用 Fabric-ASM transformation（如枚举扩展）。
     *
     * @param loader 用于 {@code COMPUTE_FRAMES} 的类型层级解析（影子类加载器）
     */
    public static byte[] applyShadowHooks(final String internalName, final byte[] bytes,
                                          final ClassLoader loader) {
        final Map<String, Set<Consumer<ClassNode>>> map = transformers;
        if (map == null || internalName == null || bytes == null) {
            return bytes;
        }
        final Set<Consumer<ClassNode>> patches = map.get(internalName);
        if (patches == null || patches.isEmpty()) {
            return bytes;
        }
        return apply(internalName, bytes, loader, null, patches, null);
    }

    /**
     * 模组类定义前应用 Fabric-ASM replacement / transformation / postTransformation。
     *
     * @param loader 模组类加载器（{@code COMPUTE_FRAMES} 层级解析）
     */
    public static byte[] applyModHooks(final String internalName, final byte[] bytes,
                                       final ClassLoader loader) {
        if (internalName == null || bytes == null) {
            return bytes;
        }
        final Consumer<ClassNode> replacer = replacers == null ? null : replacers.get(internalName);
        final Set<Consumer<ClassNode>> tinkerers = transformers == null ? null : transformers.get(internalName);
        final Set<Consumer<ClassNode>> post = postTransformers == null ? null : postTransformers.get(internalName);
        if (replacer == null && (tinkerers == null || tinkerers.isEmpty())
                && (post == null || post.isEmpty())) {
            return bytes;
        }
        return apply(internalName, bytes, loader, replacer, tinkerers, post);
    }

    private static byte[] apply(final String internalName, final byte[] bytes,
                                final ClassLoader loader, final Consumer<ClassNode> replacer,
                                final Set<Consumer<ClassNode>> tinkerers,
                                final Set<Consumer<ClassNode>> post) {
        final ClassNode cn = new ClassNode();
        new ClassReader(bytes).accept(cn, ClassReader.SKIP_FRAMES);
        try {
            if (replacer != null) {
                replacer.accept(cn);
            }
            if (tinkerers != null) {
                for (Consumer<ClassNode> patch : tinkerers) {
                    patch.accept(cn);
                }
            }
            if (post != null) {
                for (Consumer<ClassNode> patch : post) {
                    patch.accept(cn);
                }
            }
        } catch (Throwable t) {
            System.out.println(PREFIX + "ERROR applying hooks to " + internalName + ": "
                    + describe(t));
            return bytes;
        }
        final ClassWriter writer = new HierarchyWriter(
                ClassWriter.COMPUTE_FRAMES | ClassWriter.COMPUTE_MAXS, loader, internalName);
        cn.accept(writer);
        return writer.toByteArray();
    }

    /** Cause chain + first few frames for diagnostics (InvocationTargetException hides the cause). */
    private static String describe(final Throwable thrown) {
        final StringBuilder sb = new StringBuilder(String.valueOf(thrown));
        Throwable cause = thrown == null ? null : thrown.getCause();
        for (int depth = 0; cause != null && cause != thrown && depth < 4; depth++) {
            sb.append(" <- ").append(cause);
            final StackTraceElement[] frames = cause.getStackTrace();
            for (int i = 0; i < Math.min(4, frames.length); i++) {
                sb.append(" | ").append(frames[i]);
            }
            cause = cause.getCause();
        }
        return sb.toString();
    }

    /**
     * {@code COMPUTE_FRAMES} 的类型层级解析：不触发正在定义类的递归加载；解析失败退回
     * {@code java/lang/Object}（ASM 默认行为会抛 TypeNotPresentException，这里必须容错）。
     */
    private static final class HierarchyWriter extends ClassWriter {
        private final ClassLoader loader;
        private final String defining;

        HierarchyWriter(final int flags, final ClassLoader loader, final String defining) {
            super(flags);
            this.loader = loader;
            this.defining = defining;
        }

        @Override
        protected String getCommonSuperClass(final String type1, final String type2) {
            if (type1.equals(type2)) {
                return type1;
            }
            if (type1.equals(defining) || type2.equals(defining)) {
                return "java/lang/Object";
            }
            try {
                final Class<?> c1 = load(type1);
                final Class<?> c2 = load(type2);
                if (c1 == null || c2 == null) {
                    return "java/lang/Object";
                }
                if (c1.isAssignableFrom(c2)) {
                    return type1;
                }
                if (c2.isAssignableFrom(c1)) {
                    return type2;
                }
                if (c1.isInterface() || c2.isInterface()) {
                    return "java/lang/Object";
                }
                Class<?> cur = c1;
                do {
                    cur = cur.getSuperclass();
                } while (cur != null && !cur.isAssignableFrom(c2));
                return cur == null ? "java/lang/Object" : cur.getName().replace('.', '/');
            } catch (Throwable t) {
                return "java/lang/Object";
            }
        }

        private Class<?> load(final String internalName) {
            try {
                return Class.forName(internalName.replace('/', '.'), false,
                        loader == null ? FabricAsmCompat.class.getClassLoader() : loader);
            } catch (Throwable t) {
                return null;
            }
        }
    }
}
