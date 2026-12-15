package com.mcchajian.rt.mod;

import java.util.LinkedHashMap;
import java.util.Map;

import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

/**
 * <b>Fabric Loader API 面</b>（{@code net.fabricmc.loader.api.*} / {@code net.fabricmc.api.*}）的
 * 运行时提供者。
 *
 * <p>真实 Fabric 模组与真实 Fabric API 0.141.7 模块的 class 常量池里直接引用
 * {@code FabricLoader.getInstance().getModContainer(id)}、{@code ModMetadata}、
 * {@code Version}、{@code EnvType} 等 Loader 类；这些类由 Fabric Loader 提供，模组 jar 自身不带。
 * 旧实现只有 3 个入口点接口（{@link FabricApiStubs}）与 Fabric API 合成面，缺 Loader API 时真实
 * 模块一加载就 {@code NoClassDefFoundError}。</p>
 *
 * <p>本加载器用 ASM 按需合成这些类（只生成真实被引用的成员；行为尽可能真实：{@code FabricLoader}
 * 的方法委托给 {@link FabricLoaderBridge}，后者读取本运行时真实的模组元数据/目录；{@code Version}
 * 解析/比较复用 {@link VersionRange}；{@code MappingResolver} 在影子命名空间下返回恒等映射并明确
 * 声明当前命名空间）。<b>不伪造</b>：未实现的接口方法返回空集合/空 Optional 或抛出明确的
 * {@code UnsupportedOperationException}，不会静默返回假成功。</p>
 *
 * <p>父链：{@code ModLoader -> FabricApiClassLoader -> FabricLoaderApiClassLoader -> ShadowClassLoader}。
 * 本加载器只定义 {@code net.fabricmc.api.*} / {@code net.fabricmc.loader.*} 名字，不碰
 * {@code net.minecraft.*}。</p>
 */
final class FabricLoaderApiClassLoader extends ClassLoader {

    static {
        ClassLoader.registerAsParallelCapable();
    }

    static final String API = "net/fabricmc/loader/api/";
    static final String BRIDGE = "com/mcchajian/rt/mod/FabricLoaderBridge";

    private final java.util.concurrent.atomic.AtomicInteger defined =
            new java.util.concurrent.atomic.AtomicInteger();

    FabricLoaderApiClassLoader(final ClassLoader parent) {
        super(parent);
    }

    int definedCount() {
        return defined.get();
    }

    @Override
    protected Class<?> findClass(final String name) throws ClassNotFoundException {
        final byte[] bytes = classBytes(name.replace('.', '/'));
        if (bytes == null) {
            throw new ClassNotFoundException(name);
        }
        definePackageFor(name);
        final Class<?> cls = defineClass(name, bytes, 0, bytes.length);
        defined.incrementAndGet();
        return cls;
    }

    private void definePackageFor(final String name) {
        final int dot = name.lastIndexOf('.');
        if (dot < 0 || getDefinedPackage(name.substring(0, dot)) != null) {
            return;
        }
        try {
            definePackage(name.substring(0, dot), null, null, null, null, null, null, null);
        } catch (IllegalArgumentException ignored) {
            // 并发/保留包：defineClass 本身不需要预定义包
        }
    }

    @Override
    public String toString() {
        return "FabricLoaderApiClassLoader(defined=" + defined.get() + ")";
    }

    // ------------------------------------------------------------------ generation

    private static final Map<String, byte[]> CACHE = new LinkedHashMap<String, byte[]>();

    static synchronized byte[] classBytes(final String internal) {
        byte[] cached = CACHE.get(internal);
        if (cached != null) {
            return cached;
        }
        final byte[] generated = generate(internal);
        if (generated != null) {
            CACHE.put(internal, generated);
        }
        return generated;
    }

    private static byte[] generate(final String internal) {
        switch (internal) {
            case "net/fabricmc/api/ModInitializer":
                return iface(internal, new String[] {"onInitialize", "()V"});
            case "net/fabricmc/api/DedicatedServerModInitializer":
                return iface(internal, new String[] {"onInitializeServer", "()V"});
            case "net/fabricmc/api/ClientModInitializer":
                return iface(internal, new String[] {"onInitializeClient", "()V"});
            case "net/fabricmc/api/EnvType":
                return envType(internal);
            case "net/fabricmc/api/Environment":
                return environmentAnnotation(internal);
            case "net/fabricmc/api/EnvironmentInterface":
                return environmentInterface(internal);
            case "net/fabricmc/api/EnvironmentInterfaces":
                return iface(internal, new String[] {"value", "()[Lnet/fabricmc/api/EnvironmentInterface;"});
            case "net/fabricmc/loader/api/FabricLoader":
                return fabricLoaderInterface(internal);
            case "net/fabricmc/loader/impl/FabricLoaderImpl":
                return fabricLoaderImpl(internal);
            case "net/fabricmc/loader/api/Version":
                return versionInterface(internal);
            case "net/fabricmc/loader/api/MappingResolver":
                return mappingResolverInterface(internal);
            case "net/fabricmc/loader/api/ModContainer":
                return modContainerInterface(internal);
            case "net/fabricmc/loader/api/metadata/ModMetadata":
                return modMetadataInterface(internal);
            case "net/fabricmc/loader/api/metadata/ContactInformation":
                return contactInterface(internal);
            case "net/fabricmc/loader/api/metadata/Person":
                return iface(internal, new String[] {"getName", "()Ljava/lang/String;"});
            case "net/fabricmc/loader/api/metadata/ModDependency":
                return modDependencyInterface(internal);
            case "net/fabricmc/loader/api/metadata/ModDependency$Kind":
                return dependencyKindEnum(internal);
            case "net/fabricmc/loader/api/metadata/CustomValue":
                return customValueInterface(internal);
            case "net/fabricmc/loader/api/metadata/CustomValue$CvArray":
                return cvArrayInterface(internal);
            case "net/fabricmc/loader/api/metadata/CustomValue$CvObject":
                return cvObjectInterface(internal);
            case "net/fabricmc/loader/api/metadata/version/VersionPredicate":
                return versionPredicateInterface(internal);
            case "net/fabricmc/loader/api/entrypoint/EntrypointContainer":
                return entrypointContainerInterface(internal);
            case "net/fabricmc/loader/api/entrypoint/PreLaunchEntrypoint":
                return iface(internal, new String[] {"onPreLaunch", "()V"});
            case "net/fabricmc/loader/api/EntrypointException":
                return throwable(internal, "java/lang/RuntimeException");
            case "net/fabricmc/loader/api/LanguageAdapter":
                return languageAdapterInterface(internal);
            case "net/fabricmc/loader/api/VersionParsingException":
                return throwable(internal, "java/lang/Exception");
            case "net/fabricmc/loader/impl/util/DefaultLanguageAdapter":
                return defaultLanguageAdapter(internal);
            case "net/fabricmc/loader/impl/ModContainerImpl":
                return modContainerImpl(internal);
            case "net/fabricmc/loader/impl/entrypoint/EntrypointStorage":
                return emptyClass(internal, "java/lang/Object", null);
            default:
                return null;
        }
    }

    // ------------------------------------------------------------------ helpers

    private static void visitClass(final ClassWriter w, final int access, final String internal,
                                   final String superInternal, final String[] interfaces) {
        w.visit(Opcodes.V21, access, internal, null, superInternal, interfaces);
    }

    private static byte[] iface(final String internal, final String... methods) {
        final ClassWriter w = new ClassWriter(ClassWriter.COMPUTE_MAXS);
        visitClass(w, Opcodes.ACC_PUBLIC | Opcodes.ACC_ABSTRACT | Opcodes.ACC_INTERFACE,
                internal, "java/lang/Object", null);
        for (int i = 0; i + 1 < methods.length; i += 2) {
            w.visitMethod(Opcodes.ACC_PUBLIC | Opcodes.ACC_ABSTRACT, methods[i], methods[i + 1],
                    null, null).visitEnd();
        }
        w.visitEnd();
        return w.toByteArray();
    }

    private static byte[] emptyClass(final String internal, final String superInternal,
                                     final String[] interfaces) {
        final ClassWriter w = new ClassWriter(ClassWriter.COMPUTE_MAXS);
        visitClass(w, Opcodes.ACC_PUBLIC | Opcodes.ACC_SUPER, internal, superInternal, interfaces);
        defaultCtor(w, superInternal);
        w.visitEnd();
        return w.toByteArray();
    }

    private static void defaultCtor(final ClassWriter w, final String superInternal) {
        final MethodVisitor m = w.visitMethod(Opcodes.ACC_PUBLIC, "<init>", "()V", null, null);
        m.visitCode();
        m.visitVarInsn(Opcodes.ALOAD, 0);
        m.visitMethodInsn(Opcodes.INVOKESPECIAL, superInternal, "<init>", "()V", false);
        m.visitInsn(Opcodes.RETURN);
        m.visitMaxs(1, 1);
        m.visitEnd();
    }

    /** 生成一个委托给 {@link FabricLoaderBridge} 的静态方法。 */
    private static void bridgeCall(final MethodVisitor m, final String bridgeName,
                                   final String bridgeDesc, final String returnInternal) {
        m.visitMethodInsn(Opcodes.INVOKESTATIC, BRIDGE, bridgeName, bridgeDesc, false);
        if (returnInternal != null) {
            m.visitTypeInsn(Opcodes.CHECKCAST, returnInternal);
        }
    }

    private static void emitBridgeMethod(final ClassWriter w, final String name, final String desc,
                                         final String bridgeName, final String bridgeDesc,
                                         final String returnInternal) {
        final MethodVisitor m = w.visitMethod(Opcodes.ACC_PUBLIC, name, desc, null, null);
        m.visitCode();
        // 实例方法：局部变量 0 = this，参数从槽 1 开始按描述符压栈（long/double 占 2 槽）。
        final org.objectweb.asm.Type[] args = org.objectweb.asm.Type.getArgumentTypes(desc);
        int slot = 1;
        for (org.objectweb.asm.Type arg : args) {
            switch (arg.getSort()) {
                case org.objectweb.asm.Type.BOOLEAN:
                case org.objectweb.asm.Type.BYTE:
                case org.objectweb.asm.Type.CHAR:
                case org.objectweb.asm.Type.SHORT:
                case org.objectweb.asm.Type.INT:
                    m.visitVarInsn(Opcodes.ILOAD, slot);
                    break;
                case org.objectweb.asm.Type.LONG:
                    m.visitVarInsn(Opcodes.LLOAD, slot);
                    break;
                case org.objectweb.asm.Type.FLOAT:
                    m.visitVarInsn(Opcodes.FLOAD, slot);
                    break;
                case org.objectweb.asm.Type.DOUBLE:
                    m.visitVarInsn(Opcodes.DLOAD, slot);
                    break;
                default:
                    m.visitVarInsn(Opcodes.ALOAD, slot);
                    break;
            }
            slot += arg.getSize();
        }
        bridgeCall(m, bridgeName, bridgeDesc, returnInternal);
        m.visitInsn(returnOpcode(desc));
        m.visitMaxs(0, 0);
        m.visitEnd();
    }

    private static int returnOpcode(final String desc) {
        final int end = desc.indexOf(')');
        final char c = desc.charAt(end + 1);
        switch (c) {
            case 'V': return Opcodes.RETURN;
            case 'Z': case 'B': case 'C': case 'S': case 'I': return Opcodes.IRETURN;
            case 'J': return Opcodes.LRETURN;
            case 'F': return Opcodes.FRETURN;
            case 'D': return Opcodes.DRETURN;
            default: return Opcodes.ARETURN;
        }
    }

    // ------------------------------------------------------------------ specific classes

    private static byte[] envType(final String internal) {
        final ClassWriter w = new ClassWriter(ClassWriter.COMPUTE_MAXS);
        visitClass(w, Opcodes.ACC_PUBLIC | Opcodes.ACC_FINAL | Opcodes.ACC_SUPER | Opcodes.ACC_ENUM,
                internal, "java/lang/Enum", null);
        w.visitField(Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC | Opcodes.ACC_FINAL | Opcodes.ACC_ENUM,
                "CLIENT", "L" + internal + ";", null, null).visitEnd();
        w.visitField(Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC | Opcodes.ACC_FINAL | Opcodes.ACC_ENUM,
                "SERVER", "L" + internal + ";", null, null).visitEnd();
        // <init>(String, int)
        final MethodVisitor ctor = w.visitMethod(Opcodes.ACC_PRIVATE, "<init>",
                "(Ljava/lang/String;I)V", null, null);
        ctor.visitCode();
        ctor.visitVarInsn(Opcodes.ALOAD, 0);
        ctor.visitVarInsn(Opcodes.ALOAD, 1);
        ctor.visitVarInsn(Opcodes.ILOAD, 2);
        ctor.visitMethodInsn(Opcodes.INVOKESPECIAL, "java/lang/Enum", "<init>",
                "(Ljava/lang/String;I)V", false);
        ctor.visitInsn(Opcodes.RETURN);
        ctor.visitMaxs(0, 0);
        ctor.visitEnd();
        // <clinit>
        final MethodVisitor clinit = w.visitMethod(Opcodes.ACC_STATIC, "<clinit>", "()V", null, null);
        clinit.visitCode();
        clinit.visitTypeInsn(Opcodes.NEW, internal);
        clinit.visitInsn(Opcodes.DUP);
        clinit.visitLdcInsn("CLIENT");
        clinit.visitInsn(Opcodes.ICONST_0);
        clinit.visitMethodInsn(Opcodes.INVOKESPECIAL, internal, "<init>",
                "(Ljava/lang/String;I)V", false);
        clinit.visitFieldInsn(Opcodes.PUTSTATIC, internal, "CLIENT", "L" + internal + ";");
        clinit.visitTypeInsn(Opcodes.NEW, internal);
        clinit.visitInsn(Opcodes.DUP);
        clinit.visitLdcInsn("SERVER");
        clinit.visitInsn(Opcodes.ICONST_1);
        clinit.visitMethodInsn(Opcodes.INVOKESPECIAL, internal, "<init>",
                "(Ljava/lang/String;I)V", false);
        clinit.visitFieldInsn(Opcodes.PUTSTATIC, internal, "SERVER", "L" + internal + ";");
        clinit.visitInsn(Opcodes.RETURN);
        clinit.visitMaxs(0, 0);
        clinit.visitEnd();
        // values()
        final MethodVisitor values = w.visitMethod(Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC,
                "values", "()[L" + internal + ";", null, null);
        values.visitCode();
        values.visitInsn(Opcodes.ICONST_2);
        values.visitTypeInsn(Opcodes.ANEWARRAY, internal);
        values.visitInsn(Opcodes.DUP);
        values.visitInsn(Opcodes.ICONST_0);
        values.visitFieldInsn(Opcodes.GETSTATIC, internal, "CLIENT", "L" + internal + ";");
        values.visitInsn(Opcodes.AASTORE);
        values.visitInsn(Opcodes.DUP);
        values.visitInsn(Opcodes.ICONST_1);
        values.visitFieldInsn(Opcodes.GETSTATIC, internal, "SERVER", "L" + internal + ";");
        values.visitInsn(Opcodes.AASTORE);
        values.visitInsn(Opcodes.ARETURN);
        values.visitMaxs(0, 0);
        values.visitEnd();
        // valueOf(String)
        final MethodVisitor valueOf = w.visitMethod(Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC,
                "valueOf", "(Ljava/lang/String;)L" + internal + ";", null, null);
        valueOf.visitCode();
        valueOf.visitLdcInsn(org.objectweb.asm.Type.getObjectType(internal));
        valueOf.visitVarInsn(Opcodes.ALOAD, 0);
        valueOf.visitMethodInsn(Opcodes.INVOKESTATIC, "java/lang/Enum", "valueOf",
                "(Ljava/lang/Class;Ljava/lang/String;)Ljava/lang/Enum;", false);
        valueOf.visitTypeInsn(Opcodes.CHECKCAST, internal);
        valueOf.visitInsn(Opcodes.ARETURN);
        valueOf.visitMaxs(0, 0);
        valueOf.visitEnd();
        w.visitEnd();
        return w.toByteArray();
    }

    private static byte[] environmentAnnotation(final String internal) {
        final ClassWriter w = new ClassWriter(ClassWriter.COMPUTE_MAXS);
        visitClass(w, Opcodes.ACC_PUBLIC | Opcodes.ACC_ABSTRACT | Opcodes.ACC_INTERFACE
                | Opcodes.ACC_ANNOTATION, internal, "java/lang/Object", null);
        w.visitMethod(Opcodes.ACC_PUBLIC | Opcodes.ACC_ABSTRACT, "value",
                "()Lnet/fabricmc/api/EnvType;", null, null).visitEnd();
        // @Retention(RUNTIME)
        final org.objectweb.asm.AnnotationVisitor ret = w.visitAnnotation(
                "Ljava/lang/annotation/Retention;", true);
        ret.visitEnum("value", "Ljava/lang/annotation/RetentionPolicy;", "RUNTIME");
        ret.visitEnd();
        // @Target({TYPE, METHOD, FIELD, CONSTRUCTOR})
        final org.objectweb.asm.AnnotationVisitor target = w.visitAnnotation(
                "Ljava/lang/annotation/Target;", true);
        final org.objectweb.asm.AnnotationVisitor arr = target.visitArray("value");
        arr.visitEnum(null, "Ljava/lang/annotation/ElementType;", "TYPE");
        arr.visitEnum(null, "Ljava/lang/annotation/ElementType;", "METHOD");
        arr.visitEnum(null, "Ljava/lang/annotation/ElementType;", "FIELD");
        arr.visitEnum(null, "Ljava/lang/annotation/ElementType;", "CONSTRUCTOR");
        arr.visitEnd();
        target.visitEnd();
        w.visitEnd();
        return w.toByteArray();
    }

    private static byte[] environmentInterface(final String internal) {
        final ClassWriter w = new ClassWriter(ClassWriter.COMPUTE_MAXS);
        visitClass(w, Opcodes.ACC_PUBLIC | Opcodes.ACC_ABSTRACT | Opcodes.ACC_INTERFACE
                | Opcodes.ACC_ANNOTATION, internal, "java/lang/Object", null);
        w.visitMethod(Opcodes.ACC_PUBLIC | Opcodes.ACC_ABSTRACT, "value",
                "()[Ljava/lang/String;", null, null).visitEnd();
        w.visitMethod(Opcodes.ACC_PUBLIC | Opcodes.ACC_ABSTRACT, "interfaceName",
                "()Ljava/lang/String;", null, null).visitEnd();
        w.visitMethod(Opcodes.ACC_PUBLIC | Opcodes.ACC_ABSTRACT, "environment",
                "()Lnet/fabricmc/api/EnvType;", null, null).visitEnd();
        w.visitEnd();
        return w.toByteArray();
    }

    /**
     * 真实 {@code net.fabricmc.loader.api.FabricLoader} 是<b>接口</b>（静态 {@code getInstance()} +
     * 实例抽象方法）；模组字节码用 {@code invokestatic InterfaceMethodref} 调 {@code getInstance}、
     * {@code invokeinterface} 调实例方法。生成类而不是接口会触发
     * {@code IncompatibleClassChangeError: ... must be Methodref constant}（cardinal-components 实测）。
     */
    private static byte[] fabricLoaderInterface(final String internal) {
        final ClassWriter w = new ClassWriter(ClassWriter.COMPUTE_MAXS);
        visitClass(w, Opcodes.ACC_PUBLIC | Opcodes.ACC_ABSTRACT | Opcodes.ACC_INTERFACE,
                internal, "java/lang/Object", null);
        // static FabricLoader getInstance() -> FabricLoaderImpl.INSTANCE
        final MethodVisitor get = w.visitMethod(Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC, "getInstance",
                "()Lnet/fabricmc/loader/api/FabricLoader;", null, null);
        get.visitCode();
        get.visitFieldInsn(Opcodes.GETSTATIC, "net/fabricmc/loader/impl/FabricLoaderImpl", "INSTANCE",
                "Lnet/fabricmc/loader/impl/FabricLoaderImpl;");
        get.visitInsn(Opcodes.ARETURN);
        get.visitMaxs(1, 0);
        get.visitEnd();
        for (String[] m : LOADER_METHODS) {
            w.visitMethod(Opcodes.ACC_PUBLIC | Opcodes.ACC_ABSTRACT, m[0], m[1], null, null).visitEnd();
        }
        w.visitEnd();
        return w.toByteArray();
    }

    /** 实例方法的统一清单：{名字, 描述符, bridge 方法名, bridge 描述符, checkcast 目标}。 */
    private static final String[][] LOADER_METHODS = {
        {"getEnvironmentType", "()Lnet/fabricmc/api/EnvType;"},
        {"isDevelopmentEnvironment", "()Z"},
        {"isModLoaded", "(Ljava/lang/String;)Z"},
        {"getModContainer", "(Ljava/lang/String;)Ljava/util/Optional;"},
        {"getAllMods", "()Ljava/util/Collection;"},
        {"getEntrypointContainers", "(Ljava/lang/String;Ljava/lang/Class;)Ljava/util/List;"},
        {"getEntrypoints", "(Ljava/lang/String;Ljava/lang/Class;)Ljava/util/List;"},
        {"getMappingResolver", "()Lnet/fabricmc/loader/api/MappingResolver;"},
        {"getGameDir", "()Ljava/nio/file/Path;"},
        {"getConfigDir", "()Ljava/nio/file/Path;"},
        {"getRawGameVersion", "()Ljava/lang/String;"},
    };

    private static byte[] fabricLoaderImpl(final String internal) {
        final ClassWriter w = new ClassWriter(ClassWriter.COMPUTE_MAXS);
        visitClass(w, Opcodes.ACC_PUBLIC | Opcodes.ACC_SUPER, internal, "java/lang/Object",
                new String[] {"net/fabricmc/loader/api/FabricLoader"});
        w.visitField(Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC | Opcodes.ACC_FINAL, "INSTANCE",
                "L" + internal + ";", null, null).visitEnd();
        final MethodVisitor ctor = w.visitMethod(Opcodes.ACC_PUBLIC, "<init>", "()V", null, null);
        ctor.visitCode();
        ctor.visitVarInsn(Opcodes.ALOAD, 0);
        ctor.visitMethodInsn(Opcodes.INVOKESPECIAL, "java/lang/Object", "<init>", "()V", false);
        ctor.visitInsn(Opcodes.RETURN);
        ctor.visitMaxs(1, 1);
        ctor.visitEnd();
        final MethodVisitor clinit = w.visitMethod(Opcodes.ACC_STATIC, "<clinit>", "()V", null, null);
        clinit.visitCode();
        clinit.visitTypeInsn(Opcodes.NEW, internal);
        clinit.visitInsn(Opcodes.DUP);
        clinit.visitMethodInsn(Opcodes.INVOKESPECIAL, internal, "<init>", "()V", false);
        clinit.visitFieldInsn(Opcodes.PUTSTATIC, internal, "INSTANCE", "L" + internal + ";");
        clinit.visitInsn(Opcodes.RETURN);
        clinit.visitMaxs(0, 0);
        clinit.visitEnd();
        // getEnvironmentType() -> EnvType.SERVER
        final MethodVisitor env = w.visitMethod(Opcodes.ACC_PUBLIC, "getEnvironmentType",
                "()Lnet/fabricmc/api/EnvType;", null, null);
        env.visitCode();
        env.visitFieldInsn(Opcodes.GETSTATIC, "net/fabricmc/api/EnvType", "SERVER",
                "Lnet/fabricmc/api/EnvType;");
        env.visitInsn(Opcodes.ARETURN);
        env.visitMaxs(1, 1);
        env.visitEnd();
        // isDevelopmentEnvironment() -> false
        final MethodVisitor dev = w.visitMethod(Opcodes.ACC_PUBLIC, "isDevelopmentEnvironment",
                "()Z", null, null);
        dev.visitCode();
        dev.visitInsn(Opcodes.ICONST_0);
        dev.visitInsn(Opcodes.IRETURN);
        dev.visitMaxs(1, 1);
        dev.visitEnd();
        emitBridgeMethod(w, "isModLoaded", "(Ljava/lang/String;)Z", "isModLoaded",
                "(Ljava/lang/String;)Z", null);
        emitBridgeMethod(w, "getModContainer", "(Ljava/lang/String;)Ljava/util/Optional;",
                "getModContainer", "(Ljava/lang/String;)Ljava/util/Optional;", null);
        emitBridgeMethod(w, "getAllMods", "()Ljava/util/Collection;", "getAllMods",
                "()Ljava/util/Collection;", null);
        emitBridgeMethod(w, "getEntrypointContainers",
                "(Ljava/lang/String;Ljava/lang/Class;)Ljava/util/List;", "getEntrypointContainers",
                "(Ljava/lang/String;Ljava/lang/Class;)Ljava/util/List;", null);
        emitBridgeMethod(w, "getEntrypoints", "(Ljava/lang/String;Ljava/lang/Class;)Ljava/util/List;",
                "getEntrypoints", "(Ljava/lang/String;Ljava/lang/Class;)Ljava/util/List;", null);
        emitBridgeMethod(w, "getMappingResolver", "()Lnet/fabricmc/loader/api/MappingResolver;",
                "getMappingResolver", "()Ljava/lang/Object;",
                "net/fabricmc/loader/api/MappingResolver");
        emitBridgeMethod(w, "getGameDir", "()Ljava/nio/file/Path;", "getGameDir",
                "()Ljava/nio/file/Path;", null);
        emitBridgeMethod(w, "getConfigDir", "()Ljava/nio/file/Path;", "getConfigDir",
                "()Ljava/nio/file/Path;", null);
        emitBridgeMethod(w, "getRawGameVersion", "()Ljava/lang/String;", "getRawGameVersion",
                "()Ljava/lang/String;", null);
        w.visitEnd();
        return w.toByteArray();
    }

    private static byte[] versionInterface(final String internal) {
        final ClassWriter w = new ClassWriter(ClassWriter.COMPUTE_MAXS);
        visitClass(w, Opcodes.ACC_PUBLIC | Opcodes.ACC_ABSTRACT | Opcodes.ACC_INTERFACE,
                internal, "java/lang/Object", new String[] {"java/lang/Comparable"});
        w.visitMethod(Opcodes.ACC_PUBLIC | Opcodes.ACC_ABSTRACT, "getFriendlyString",
                "()Ljava/lang/String;", null, null).visitEnd();
        w.visitMethod(Opcodes.ACC_PUBLIC | Opcodes.ACC_ABSTRACT, "compareTo",
                "(Ljava/lang/Object;)I", null, null).visitEnd();
        // static Version parse(String)
        final MethodVisitor parse = w.visitMethod(Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC, "parse",
                "(Ljava/lang/String;)Lnet/fabricmc/loader/api/Version;", null, null);
        parse.visitCode();
        parse.visitVarInsn(Opcodes.ALOAD, 0);
        parse.visitMethodInsn(Opcodes.INVOKESTATIC, BRIDGE, "parseVersion",
                "(Ljava/lang/String;)Ljava/lang/Object;", false);
        parse.visitTypeInsn(Opcodes.CHECKCAST, "net/fabricmc/loader/api/Version");
        parse.visitInsn(Opcodes.ARETURN);
        parse.visitMaxs(0, 1);
        parse.visitEnd();
        w.visitEnd();
        return w.toByteArray();
    }

    private static byte[] mappingResolverInterface(final String internal) {
        final ClassWriter w = new ClassWriter(ClassWriter.COMPUTE_MAXS);
        visitClass(w, Opcodes.ACC_PUBLIC | Opcodes.ACC_ABSTRACT | Opcodes.ACC_INTERFACE,
                internal, "java/lang/Object", null);
        w.visitMethod(Opcodes.ACC_PUBLIC | Opcodes.ACC_ABSTRACT, "getCurrentRuntimeNamespace",
                "()Ljava/lang/String;", null, null).visitEnd();
        w.visitMethod(Opcodes.ACC_PUBLIC | Opcodes.ACC_ABSTRACT, "mapClassName",
                "(Ljava/lang/String;Ljava/lang/String;)Ljava/lang/String;", null, null).visitEnd();
        w.visitMethod(Opcodes.ACC_PUBLIC | Opcodes.ACC_ABSTRACT, "unmapClassName",
                "(Ljava/lang/String;Ljava/lang/String;)Ljava/lang/String;", null, null).visitEnd();
        w.visitMethod(Opcodes.ACC_PUBLIC | Opcodes.ACC_ABSTRACT, "mapMethodName",
                "(Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;)Ljava/lang/String;",
                null, null).visitEnd();
        w.visitMethod(Opcodes.ACC_PUBLIC | Opcodes.ACC_ABSTRACT, "mapFieldName",
                "(Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;)Ljava/lang/String;",
                null, null).visitEnd();
        w.visitEnd();
        return w.toByteArray();
    }

    private static byte[] modContainerInterface(final String internal) {
        final ClassWriter w = new ClassWriter(ClassWriter.COMPUTE_MAXS);
        visitClass(w, Opcodes.ACC_PUBLIC | Opcodes.ACC_ABSTRACT | Opcodes.ACC_INTERFACE,
                internal, "java/lang/Object", null);
        w.visitMethod(Opcodes.ACC_PUBLIC | Opcodes.ACC_ABSTRACT, "getMetadata",
                "()Lnet/fabricmc/loader/api/metadata/ModMetadata;", null, null).visitEnd();
        w.visitMethod(Opcodes.ACC_PUBLIC | Opcodes.ACC_ABSTRACT, "getRootPath",
                "()Ljava/nio/file/Path;", null, null).visitEnd();
        w.visitMethod(Opcodes.ACC_PUBLIC | Opcodes.ACC_ABSTRACT, "getRootPaths",
                "()Ljava/util/List;", null, null).visitEnd();
        w.visitMethod(Opcodes.ACC_PUBLIC | Opcodes.ACC_ABSTRACT, "findPath",
                "(Ljava/lang/String;)Ljava/util/Optional;", null, null).visitEnd();
        w.visitMethod(Opcodes.ACC_PUBLIC | Opcodes.ACC_ABSTRACT, "getContainedMods",
                "()Ljava/util/Collection;", null, null).visitEnd();
        w.visitEnd();
        return w.toByteArray();
    }

    private static byte[] modMetadataInterface(final String internal) {
        final ClassWriter w = new ClassWriter(ClassWriter.COMPUTE_MAXS);
        visitClass(w, Opcodes.ACC_PUBLIC | Opcodes.ACC_ABSTRACT | Opcodes.ACC_INTERFACE,
                internal, "java/lang/Object", null);
        w.visitMethod(Opcodes.ACC_PUBLIC | Opcodes.ACC_ABSTRACT, "getId",
                "()Ljava/lang/String;", null, null).visitEnd();
        w.visitMethod(Opcodes.ACC_PUBLIC | Opcodes.ACC_ABSTRACT, "getName",
                "()Ljava/lang/String;", null, null).visitEnd();
        w.visitMethod(Opcodes.ACC_PUBLIC | Opcodes.ACC_ABSTRACT, "getVersion",
                "()Lnet/fabricmc/loader/api/Version;", null, null).visitEnd();
        w.visitMethod(Opcodes.ACC_PUBLIC | Opcodes.ACC_ABSTRACT, "getDescription",
                "()Ljava/lang/String;", null, null).visitEnd();
        w.visitMethod(Opcodes.ACC_PUBLIC | Opcodes.ACC_ABSTRACT, "getAuthors",
                "()Ljava/util/Collection;", null, null).visitEnd();
        w.visitMethod(Opcodes.ACC_PUBLIC | Opcodes.ACC_ABSTRACT, "getContributors",
                "()Ljava/util/Collection;", null, null).visitEnd();
        w.visitMethod(Opcodes.ACC_PUBLIC | Opcodes.ACC_ABSTRACT, "getLicense",
                "()Ljava/util/Collection;", null, null).visitEnd();
        w.visitMethod(Opcodes.ACC_PUBLIC | Opcodes.ACC_ABSTRACT, "getContact",
                "()Lnet/fabricmc/loader/api/metadata/ContactInformation;", null, null).visitEnd();
        w.visitMethod(Opcodes.ACC_PUBLIC | Opcodes.ACC_ABSTRACT, "getDependencies",
                "()Ljava/util/Collection;", null, null).visitEnd();
        w.visitMethod(Opcodes.ACC_PUBLIC | Opcodes.ACC_ABSTRACT, "getCustomValue",
                "(Ljava/lang/String;)Lnet/fabricmc/loader/api/metadata/CustomValue;", null, null).visitEnd();
        w.visitMethod(Opcodes.ACC_PUBLIC | Opcodes.ACC_ABSTRACT, "containsCustomValue",
                "(Ljava/lang/String;)Z", null, null).visitEnd();
        w.visitMethod(Opcodes.ACC_PUBLIC | Opcodes.ACC_ABSTRACT, "getIconPath",
                "(I)Ljava/util/Optional;", null, null).visitEnd();
        w.visitEnd();
        return w.toByteArray();
    }

    private static byte[] contactInterface(final String internal) {
        final ClassWriter w = new ClassWriter(ClassWriter.COMPUTE_MAXS);
        visitClass(w, Opcodes.ACC_PUBLIC | Opcodes.ACC_ABSTRACT | Opcodes.ACC_INTERFACE,
                internal, "java/lang/Object", null);
        w.visitMethod(Opcodes.ACC_PUBLIC | Opcodes.ACC_ABSTRACT, "get",
                "(Ljava/lang/String;)Ljava/util/Optional;", null, null).visitEnd();
        w.visitMethod(Opcodes.ACC_PUBLIC | Opcodes.ACC_ABSTRACT, "asMap",
                "()Ljava/util/Map;", null, null).visitEnd();
        w.visitEnd();
        return w.toByteArray();
    }

    private static byte[] modDependencyInterface(final String internal) {
        final ClassWriter w = new ClassWriter(ClassWriter.COMPUTE_MAXS);
        visitClass(w, Opcodes.ACC_PUBLIC | Opcodes.ACC_ABSTRACT | Opcodes.ACC_INTERFACE,
                internal, "java/lang/Object", null);
        w.visitMethod(Opcodes.ACC_PUBLIC | Opcodes.ACC_ABSTRACT, "getModId",
                "()Ljava/lang/String;", null, null).visitEnd();
        w.visitMethod(Opcodes.ACC_PUBLIC | Opcodes.ACC_ABSTRACT, "getKind",
                "()Lnet/fabricmc/loader/api/metadata/ModDependency$Kind;", null, null).visitEnd();
        w.visitEnd();
        return w.toByteArray();
    }

    private static byte[] dependencyKindEnum(final String internal) {
        final String[] names = {"DEPENDS", "RECOMMENDS", "SUGGESTS", "CONFLICTS", "BREAKS",
                "DISCOURAGES"};
        final ClassWriter w = new ClassWriter(ClassWriter.COMPUTE_MAXS);
        visitClass(w, Opcodes.ACC_PUBLIC | Opcodes.ACC_FINAL | Opcodes.ACC_SUPER | Opcodes.ACC_ENUM,
                internal, "java/lang/Enum", null);
        for (String name : names) {
            w.visitField(Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC | Opcodes.ACC_FINAL | Opcodes.ACC_ENUM,
                    name, "L" + internal + ";", null, null).visitEnd();
        }
        final MethodVisitor ctor = w.visitMethod(Opcodes.ACC_PRIVATE, "<init>",
                "(Ljava/lang/String;I)V", null, null);
        ctor.visitCode();
        ctor.visitVarInsn(Opcodes.ALOAD, 0);
        ctor.visitVarInsn(Opcodes.ALOAD, 1);
        ctor.visitVarInsn(Opcodes.ILOAD, 2);
        ctor.visitMethodInsn(Opcodes.INVOKESPECIAL, "java/lang/Enum", "<init>",
                "(Ljava/lang/String;I)V", false);
        ctor.visitInsn(Opcodes.RETURN);
        ctor.visitMaxs(0, 0);
        ctor.visitEnd();
        final MethodVisitor clinit = w.visitMethod(Opcodes.ACC_STATIC, "<clinit>", "()V", null, null);
        clinit.visitCode();
        for (int i = 0; i < names.length; i++) {
            clinit.visitTypeInsn(Opcodes.NEW, internal);
            clinit.visitInsn(Opcodes.DUP);
            clinit.visitLdcInsn(names[i]);
            clinit.visitIntInsn(Opcodes.BIPUSH, i);
            clinit.visitMethodInsn(Opcodes.INVOKESPECIAL, internal, "<init>",
                    "(Ljava/lang/String;I)V", false);
            clinit.visitFieldInsn(Opcodes.PUTSTATIC, internal, names[i], "L" + internal + ";");
        }
        clinit.visitInsn(Opcodes.RETURN);
        clinit.visitMaxs(0, 0);
        clinit.visitEnd();
        // isPositive(): DEPENDS/RECOMMENDS/SUGGESTS => ordinal < 3（无分支：(ordinal-3)>>31 & 1）
        final MethodVisitor pos = w.visitMethod(Opcodes.ACC_PUBLIC, "isPositive", "()Z", null, null);
        pos.visitCode();
        pos.visitVarInsn(Opcodes.ALOAD, 0);
        pos.visitMethodInsn(Opcodes.INVOKEVIRTUAL, internal, "ordinal", "()I", false);
        pos.visitInsn(Opcodes.ICONST_3);
        pos.visitInsn(Opcodes.ISUB);
        pos.visitIntInsn(Opcodes.BIPUSH, 31);
        pos.visitInsn(Opcodes.ISHR);
        pos.visitInsn(Opcodes.ICONST_1);
        pos.visitInsn(Opcodes.IAND);
        pos.visitInsn(Opcodes.IRETURN);
        pos.visitMaxs(0, 0);
        pos.visitEnd();
        w.visitEnd();
        return w.toByteArray();
    }

    private static byte[] customValueInterface(final String internal) {
        final ClassWriter w = new ClassWriter(ClassWriter.COMPUTE_MAXS);
        visitClass(w, Opcodes.ACC_PUBLIC | Opcodes.ACC_ABSTRACT | Opcodes.ACC_INTERFACE,
                internal, "java/lang/Object", null);
        w.visitMethod(Opcodes.ACC_PUBLIC | Opcodes.ACC_ABSTRACT, "getAsString",
                "()Ljava/lang/String;", null, null).visitEnd();
        w.visitMethod(Opcodes.ACC_PUBLIC | Opcodes.ACC_ABSTRACT, "getAsBoolean", "()Z",
                null, null).visitEnd();
        w.visitMethod(Opcodes.ACC_PUBLIC | Opcodes.ACC_ABSTRACT, "getAsArray",
                "()Lnet/fabricmc/loader/api/metadata/CustomValue$CvArray;", null, null).visitEnd();
        w.visitMethod(Opcodes.ACC_PUBLIC | Opcodes.ACC_ABSTRACT, "getAsObject",
                "()Lnet/fabricmc/loader/api/metadata/CustomValue$CvObject;", null, null).visitEnd();
        w.visitEnd();
        return w.toByteArray();
    }

    private static byte[] cvArrayInterface(final String internal) {
        final ClassWriter w = new ClassWriter(ClassWriter.COMPUTE_MAXS);
        visitClass(w, Opcodes.ACC_PUBLIC | Opcodes.ACC_ABSTRACT | Opcodes.ACC_INTERFACE,
                internal, "java/lang/Object", new String[] {"java/lang/Iterable"});
        w.visitMethod(Opcodes.ACC_PUBLIC | Opcodes.ACC_ABSTRACT, "iterator",
                "()Ljava/util/Iterator;", null, null).visitEnd();
        w.visitEnd();
        return w.toByteArray();
    }

    private static byte[] cvObjectInterface(final String internal) {
        final ClassWriter w = new ClassWriter(ClassWriter.COMPUTE_MAXS);
        visitClass(w, Opcodes.ACC_PUBLIC | Opcodes.ACC_ABSTRACT | Opcodes.ACC_INTERFACE,
                internal, "java/lang/Object", null);
        w.visitMethod(Opcodes.ACC_PUBLIC | Opcodes.ACC_ABSTRACT, "get",
                "(Ljava/lang/String;)Lnet/fabricmc/loader/api/metadata/CustomValue;", null, null).visitEnd();
        w.visitEnd();
        return w.toByteArray();
    }

    private static byte[] versionPredicateInterface(final String internal) {
        final ClassWriter w = new ClassWriter(ClassWriter.COMPUTE_MAXS);
        visitClass(w, Opcodes.ACC_PUBLIC | Opcodes.ACC_ABSTRACT | Opcodes.ACC_INTERFACE,
                internal, "java/lang/Object", null);
        w.visitMethod(Opcodes.ACC_PUBLIC | Opcodes.ACC_ABSTRACT, "test",
                "(Lnet/fabricmc/loader/api/Version;)Z", null, null).visitEnd();
        final MethodVisitor parse = w.visitMethod(Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC, "parse",
                "(Ljava/lang/String;)Lnet/fabricmc/loader/api/metadata/version/VersionPredicate;",
                null, null);
        parse.visitCode();
        parse.visitVarInsn(Opcodes.ALOAD, 0);
        parse.visitMethodInsn(Opcodes.INVOKESTATIC, BRIDGE, "parsePredicate",
                "(Ljava/lang/String;)Ljava/lang/Object;", false);
        parse.visitTypeInsn(Opcodes.CHECKCAST,
                "net/fabricmc/loader/api/metadata/version/VersionPredicate");
        parse.visitInsn(Opcodes.ARETURN);
        parse.visitMaxs(0, 1);
        parse.visitEnd();
        w.visitEnd();
        return w.toByteArray();
    }

    private static byte[] entrypointContainerInterface(final String internal) {
        final ClassWriter w = new ClassWriter(ClassWriter.COMPUTE_MAXS);
        visitClass(w, Opcodes.ACC_PUBLIC | Opcodes.ACC_ABSTRACT | Opcodes.ACC_INTERFACE,
                internal, "java/lang/Object", null);
        w.visitMethod(Opcodes.ACC_PUBLIC | Opcodes.ACC_ABSTRACT, "getEntrypoint",
                "()Ljava/lang/Object;", null, null).visitEnd();
        w.visitMethod(Opcodes.ACC_PUBLIC | Opcodes.ACC_ABSTRACT, "getProvider",
                "()Lnet/fabricmc/loader/api/ModContainer;", null, null).visitEnd();
        w.visitEnd();
        return w.toByteArray();
    }

    private static byte[] languageAdapterInterface(final String internal) {
        final ClassWriter w = new ClassWriter(ClassWriter.COMPUTE_MAXS);
        visitClass(w, Opcodes.ACC_PUBLIC | Opcodes.ACC_ABSTRACT | Opcodes.ACC_INTERFACE,
                internal, "java/lang/Object", null);
        w.visitMethod(Opcodes.ACC_PUBLIC | Opcodes.ACC_ABSTRACT, "create",
                "(Lnet/fabricmc/loader/api/ModContainer;Ljava/lang/String;Ljava/lang/Class;)Ljava/lang/Object;",
                null, null).visitEnd();
        w.visitEnd();
        return w.toByteArray();
    }

    private static byte[] defaultLanguageAdapter(final String internal) {
        final ClassWriter w = new ClassWriter(ClassWriter.COMPUTE_MAXS);
        visitClass(w, Opcodes.ACC_PUBLIC | Opcodes.ACC_SUPER, internal, "java/lang/Object",
                new String[] {"net/fabricmc/loader/api/LanguageAdapter"});
        w.visitField(Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC | Opcodes.ACC_FINAL,
                "INSTANCE", "L" + internal + ";", null, null).visitEnd();
        defaultCtor(w, "java/lang/Object");
        emitBridgeMethod(w, "create",
                "(Lnet/fabricmc/loader/api/ModContainer;Ljava/lang/String;Ljava/lang/Class;)Ljava/lang/Object;",
                "languageAdapterCreate",
                "(Lnet/fabricmc/loader/api/ModContainer;Ljava/lang/String;Ljava/lang/Class;)Ljava/lang/Object;",
                null);
        final MethodVisitor clinit = w.visitMethod(Opcodes.ACC_STATIC, "<clinit>", "()V", null, null);
        clinit.visitCode();
        clinit.visitTypeInsn(Opcodes.NEW, internal);
        clinit.visitInsn(Opcodes.DUP);
        clinit.visitMethodInsn(Opcodes.INVOKESPECIAL, internal, "<init>", "()V", false);
        clinit.visitFieldInsn(Opcodes.PUTSTATIC, internal, "INSTANCE", "L" + internal + ";");
        clinit.visitInsn(Opcodes.RETURN);
        clinit.visitMaxs(0, 0);
        clinit.visitEnd();
        w.visitEnd();
        return w.toByteArray();
    }

    private static byte[] modContainerImpl(final String internal) {
        final ClassWriter w = new ClassWriter(ClassWriter.COMPUTE_MAXS);
        visitClass(w, Opcodes.ACC_PUBLIC | Opcodes.ACC_SUPER, internal, "java/lang/Object",
                new String[] {"net/fabricmc/loader/api/ModContainer"});
        defaultCtor(w, "java/lang/Object");
        emitBridgeMethod(w, "getMetadata",
                "()Lnet/fabricmc/loader/api/metadata/ModMetadata;", "unsupportedMetadata",
                "()Ljava/lang/Object;", "net/fabricmc/loader/api/metadata/ModMetadata");
        emitBridgeMethod(w, "getRootPath", "()Ljava/nio/file/Path;", "unsupportedPath",
                "()Ljava/nio/file/Path;", null);
        emitBridgeMethod(w, "getRootPaths", "()Ljava/util/List;", "emptyList",
                "()Ljava/util/List;", null);
        emitBridgeMethod(w, "findPath", "(Ljava/lang/String;)Ljava/util/Optional;", "emptyOptional",
                "(Ljava/lang/String;)Ljava/util/Optional;", null);
        emitBridgeMethod(w, "getContainedMods", "()Ljava/util/Collection;", "emptyCollection",
                "()Ljava/util/Collection;", null);
        w.visitEnd();
        return w.toByteArray();
    }

    private static byte[] throwable(final String internal, final String superInternal) {
        final ClassWriter w = new ClassWriter(ClassWriter.COMPUTE_MAXS);
        visitClass(w, Opcodes.ACC_PUBLIC | Opcodes.ACC_SUPER, internal, superInternal, null);
        // ()V
        final MethodVisitor m0 = w.visitMethod(Opcodes.ACC_PUBLIC, "<init>", "()V", null, null);
        m0.visitCode();
        m0.visitVarInsn(Opcodes.ALOAD, 0);
        m0.visitMethodInsn(Opcodes.INVOKESPECIAL, superInternal, "<init>", "()V", false);
        m0.visitInsn(Opcodes.RETURN);
        m0.visitMaxs(1, 1);
        m0.visitEnd();
        // (String)
        final MethodVisitor m1 = w.visitMethod(Opcodes.ACC_PUBLIC, "<init>",
                "(Ljava/lang/String;)V", null, null);
        m1.visitCode();
        m1.visitVarInsn(Opcodes.ALOAD, 0);
        m1.visitVarInsn(Opcodes.ALOAD, 1);
        m1.visitMethodInsn(Opcodes.INVOKESPECIAL, superInternal, "<init>",
                "(Ljava/lang/String;)V", false);
        m1.visitInsn(Opcodes.RETURN);
        m1.visitMaxs(2, 2);
        m1.visitEnd();
        // (String, Throwable)
        final MethodVisitor m2 = w.visitMethod(Opcodes.ACC_PUBLIC, "<init>",
                "(Ljava/lang/String;Ljava/lang/Throwable;)V", null, null);
        m2.visitCode();
        m2.visitVarInsn(Opcodes.ALOAD, 0);
        m2.visitVarInsn(Opcodes.ALOAD, 1);
        m2.visitVarInsn(Opcodes.ALOAD, 2);
        m2.visitMethodInsn(Opcodes.INVOKESPECIAL, superInternal, "<init>",
                "(Ljava/lang/String;Ljava/lang/Throwable;)V", false);
        m2.visitInsn(Opcodes.RETURN);
        m2.visitMaxs(3, 3);
        m2.visitEnd();
        // (Throwable)
        final MethodVisitor m3 = w.visitMethod(Opcodes.ACC_PUBLIC, "<init>",
                "(Ljava/lang/Throwable;)V", null, null);
        m3.visitCode();
        m3.visitVarInsn(Opcodes.ALOAD, 0);
        m3.visitVarInsn(Opcodes.ALOAD, 1);
        m3.visitMethodInsn(Opcodes.INVOKESPECIAL, superInternal, "<init>",
                "(Ljava/lang/Throwable;)V", false);
        m3.visitInsn(Opcodes.RETURN);
        m3.visitMaxs(2, 2);
        m3.visitEnd();
        w.visitEnd();
        return w.toByteArray();
    }
}
