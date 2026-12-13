package com.mcchajian.rt.mod;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Label;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

/**
 * <b>真实 Fabric API 最小面</b>（P2-02）的签名模型 + 按需合成。
 *
 * <p>签名数据来自<b>本地真实的 Fabric API 发行 jar</b>（{@code fabric-api-*.jar} 里
 * {@code META-INF/jars/} 的模块 jar），由 {@code tools/fabric-api-surface.py} 机械提取进
 * {@link FabricApiSurfaceData}。所以这里的类名、super、字段描述符、方法描述符与真实 API
 * <b>逐字节一致</b>——模组按真实签名编译出来的调用点（invokevirtual/invokestatic 的名字+描述符）
 * 在运行期都能解析到，不会出现 {@code NoSuchMethodError}。</p>
 *
 * <h2>两类成员</h2>
 * <ul>
 *   <li><b>事件（Event）</b>：{@code ServerLifecycleEvents.*}、{@code ServerTickEvents.*}、
 *       {@code CommandRegistrationCallback.EVENT} 等静态字段由 {@link FabricApiEvents} 生成可注册、
 *       可派发的真实 Event 对象；handler 接口收到调用后按真实语义逐个回调监听器。</li>
 *   <li><b>其余成员</b>：合成"签名正确、语义明确拒绝"的桩（{@code UnsupportedOperationException}
 *       带上 class#member 与原因），绝不返回默认值伪装成功。</li>
 * </ul>
 *
 * <p>类只在第一次被引用时由 {@link FabricApiClassLoader#findClass} 合成（懒加载）；默认启动没有
 * 模组时一个字节都不会生成。</p>
 */
final class FabricApiSurface {

    /** 类版本：与宿主 JDK 21 一致。 */
    static final int CLASS_VERSION = Opcodes.V21;
    /** 合成 invoker 的包（模组永远不会引用，隔离在运行时内部命名空间）。 */
    static final String INVOKER_PKG = "com.mcchajian.rt.mod.gen";
    /** Event 接口的句点名。 */
    static final String EVENT_IFACE = "net.fabricmc.fabric.api.event.Event";

    private FabricApiSurface() {
    }

    /** 一个类的合成计划。 */
    static final class ClassPlan {
        final String dotted;
        final String internal;
        final String superInternal;
        final String[] interfaces;
        final boolean isInterface;
        final List<String[]> fields = new ArrayList<String[]>();
        final List<String[]> methods = new ArrayList<String[]>();

        ClassPlan(final String dotted, final String superInternal, final String[] interfaces,
                final boolean isInterface) {
            this.dotted = dotted;
            this.internal = dotted.replace('.', '/');
            this.superInternal = superInternal;
            this.interfaces = interfaces;
            this.isInterface = isInterface;
        }
    }

    private static final Map<String, ClassPlan> PLANS = new LinkedHashMap<String, ClassPlan>();
    private static final Map<String, String> HANDLERS = new LinkedHashMap<String, String>();
    private static final Map<String, String> HANDLER_INVOKERS = new LinkedHashMap<String, String>();
    private static final Map<String, List<String[]>> EVENTS = new LinkedHashMap<String, List<String[]>>();
    private static final Map<String, String> ENTRYPOINTS = new LinkedHashMap<String, String>();
    private static boolean initialized;

    static synchronized void init() {
        if (initialized) {
            return;
        }
        initialized = true;
        for (String[] row : FabricApiSurfaceData.CLASSES) {
            final List<String> ifaces = new ArrayList<String>();
            if (row[2] != null && !row[2].isEmpty()) {
                for (String s : row[2].split(",")) {
                    ifaces.add(s.replace('.', '/'));
                }
            }
            final ClassPlan plan = new ClassPlan(row[0], row[1].replace('.', '/'),
                    ifaces.toArray(new String[0]), "1".equals(row[3]));
            PLANS.put(row[0], plan);
        }
        for (Object[] row : FabricApiSurfaceData.MEMBERS) {
            final ClassPlan plan = PLANS.get(row[0]);
            if (plan == null) {
                continue;
            }
            final String[] member = {(String) row[1], (String) row[2], (String) row[3],
                    Integer.toString((Integer) row[4])};
            if ("f".equals(member[0])) {
                plan.fields.add(member);
            } else {
                plan.methods.add(member);
            }
        }
        int handlerIndex = 0;
        for (String[] row : FabricApiSurfaceData.EVENTS) {
            final List<String[]> list = EVENTS.get(row[0]);
            final List<String[]> events = list == null ? new ArrayList<String[]>() : list;
            events.add(new String[] {row[1], row[2]});
            EVENTS.put(row[0], events);
            if (!HANDLERS.containsKey(row[2])) {
                HANDLERS.put(row[2], row[2]);
                HANDLER_INVOKERS.put(row[2], INVOKER_PKG + ".FabricInvoker" + handlerIndex++);
            }
        }
        // 手写的 handler 接口（CommandRegistrationCallback 自己就是 handler）：把事件里出现的所有
        // handler 都登记进 invoker 表（上面已经在登记）。
        for (String[] row : FabricApiSurfaceData.ENTRYPOINTS) {
            ENTRYPOINTS.put(row[0], row[1]);
        }
        // C-4：登记本最小面<b>真的引用到</b>的 Minecraft 类型。影子树缺这些类型时，
        // NmsStubs 只合成白名单里的类（不碰其它 net.minecraft.*，保持命名空间隔离）。
        final Set<String> nmsRefs = new LinkedHashSet<String>();
        for (ClassPlan plan : PLANS.values()) {
            collectNmsTypes(plan.superInternal, nmsRefs);
            for (String iface : plan.interfaces) {
                collectNmsTypes(iface, nmsRefs);
            }
            for (String[] f : plan.fields) {
                collectNmsDescriptor(f[2], nmsRefs);
            }
            for (String[] m : plan.methods) {
                collectNmsDescriptor(m[2], nmsRefs);
            }
        }
        NmsStubs.allowAll(nmsRefs);
    }

    /** 把一个内部名（{@code net/minecraft/...}）收进 NMS 白名单。 */
    private static void collectNmsTypes(final String internal, final Set<String> out) {
        if (internal == null) {
            return;
        }
        String name = internal;
        while (name.startsWith("[")) {
            name = name.substring(1);
        }
        if (name.startsWith("L") && name.endsWith(";")) {
            name = name.substring(1, name.length() - 1);
        }
        if (name.startsWith("net/minecraft/")) {
            out.add(name.replace('/', '.'));
        }
    }

    /** 递归解析一个字段/方法描述符里引用的全部类型。 */
    private static void collectNmsDescriptor(final String desc, final Set<String> out) {
        if (desc == null || desc.isEmpty()) {
            return;
        }
        try {
            if (desc.startsWith("(")) {
                for (org.objectweb.asm.Type t : org.objectweb.asm.Type.getArgumentTypes(desc)) {
                    collectNmsType(t, out);
                }
                collectNmsType(org.objectweb.asm.Type.getReturnType(desc), out);
            } else {
                collectNmsType(org.objectweb.asm.Type.getType(desc), out);
            }
        } catch (RuntimeException ignored) {
            // 非法描述符不该出现在机械提取的数据里；单个失败不影响整体白名单。
        }
    }

    private static void collectNmsType(final org.objectweb.asm.Type t, final Set<String> out) {
        if (t == null) {
            return;
        }
        if (t.getSort() == org.objectweb.asm.Type.ARRAY) {
            collectNmsType(t.getElementType(), out);
            return;
        }
        if (t.getSort() == org.objectweb.asm.Type.OBJECT) {
            collectNmsTypes(t.getInternalName(), out);
        }
    }

    /** 该句点名是否由本最小面提供（类 / 入口点接口 / invoker）。 */
    static boolean supports(final String dotted) {
        init();
        return PLANS.containsKey(dotted) || ENTRYPOINTS.containsKey(dotted)
                || invokerHandlerOf(dotted) != null;
    }

    /** 本最小面提供的类数（含入口点接口）。 */
    static int classCount() {
        init();
        return PLANS.size() + ENTRYPOINTS.size();
    }

    /** 全部可合成的句点名（编译期向 javac 提供同一份签名的 dump 工具用）。 */
    static String[] allClassNames() {
        init();
        final java.util.List<String> names = new java.util.ArrayList<String>(ENTRYPOINTS.keySet());
        names.addAll(PLANS.keySet());
        names.addAll(HANDLER_INVOKERS.values());
        names.add(FabricApiEvents.EVENT_IMPL);
        return names.toArray(new String[0]);
    }

    /** 事件字段数。 */
    static int eventCount() {
        init();
        int n = 0;
        for (List<String[]> events : EVENTS.values()) {
            n += events.size();
        }
        return n;
    }

    /** handler 接口 -> invoker 句点名（不是 handler 返回 null）。 */
    static String invokerNameOf(final String handlerDotted) {
        init();
        return HANDLER_INVOKERS.get(handlerDotted);
    }

    /** 合成 invoker 类名 -> 对应 handler 句点名（不是 invoker 返回 null）。 */
    static String invokerHandlerOf(final String dotted) {
        init();
        for (Map.Entry<String, String> e : HANDLER_INVOKERS.entrySet()) {
            if (e.getValue().equals(dotted)) {
                return e.getKey();
            }
        }
        return null;
    }

    /**
     * 合成一个类的字节码；不是本最小面的类返回 null。
     *
     * @param dotted 句点名
     */
    static byte[] classBytes(final String dotted) {
        init();
        if (dotted.equals(FabricApiEvents.EVENT_IMPL)) {
            return eventImplBytes();
        }
        final String invokerHandler = invokerHandlerOf(dotted);
        if (invokerHandler != null) {
            return invokerBytes(dotted, invokerHandler);
        }
        final String entrypointMethod = ENTRYPOINTS.get(dotted);
        if (entrypointMethod != null) {
            return entrypointBytes(dotted, entrypointMethod);
        }
        final ClassPlan plan = PLANS.get(dotted);
        if (plan == null) {
            return null;
        }
        if (dotted.equals(FabricApiEvents.EVENT_CLASS)) {
            return eventClassBytes(plan);
        }
        return plan.isInterface ? interfaceBytes(plan) : classBytes(plan);
    }

    // ------------------------------------------------------------------ generation

    private static byte[] entrypointBytes(final String dotted, final String method) {
        final ClassWriter w = new ClassWriter(0);
        w.visit(CLASS_VERSION, Opcodes.ACC_PUBLIC | Opcodes.ACC_ABSTRACT | Opcodes.ACC_INTERFACE,
                dotted.replace('.', '/'), null, "java/lang/Object", null);
        w.visitMethod(Opcodes.ACC_PUBLIC | Opcodes.ACC_ABSTRACT, method, "()V", null, null).visitEnd();
        w.visitEnd();
        return w.toByteArray();
    }

    private static byte[] interfaceBytes(final ClassPlan plan) {
        final ClassWriter w = new ClassWriter(0);
        w.visit(CLASS_VERSION, Opcodes.ACC_PUBLIC | Opcodes.ACC_ABSTRACT | Opcodes.ACC_INTERFACE,
                plan.internal, null, plan.superInternal, plan.interfaces);
        emitNesting(w, plan, Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC | Opcodes.ACC_INTERFACE
                | Opcodes.ACC_ABSTRACT);
        for (String[] f : plan.fields) {
            w.visitField(Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC | Opcodes.ACC_FINAL,
                    f[1], f[2], null, null).visitEnd();
        }
        for (String[] m : plan.methods) {
            final int acc = access(m[3]);
            if ((acc & Opcodes.ACC_STATIC) != 0) {
                emitUnsupported(w, plan, m[1], m[2], acc, null);
            } else {
                w.visitMethod((acc & (Opcodes.ACC_PUBLIC | Opcodes.ACC_PROTECTED | Opcodes.ACC_PRIVATE))
                        | Opcodes.ACC_ABSTRACT, m[1], m[2], null, null).visitEnd();
            }
        }
        // C-5 修复：interface 分支同样要生成静态事件字段的 `<clinit>`。
        // CommandRegistrationCallback 是 interface，它的 EVENT 字段此前声明了却从不初始化
        // （实测 field=EVENT NULL）。JVM 允许接口有 <clinit> 并对自己的 static final 字段
        // PUTSTATIC，因此与 classBytes() 走同一个 emitEventClinit。
        emitEventClinit(w, plan);
        w.visitEnd();
        return w.toByteArray();
    }

    private static byte[] classBytes(final ClassPlan plan) {
        final ClassWriter w = new ClassWriter(0);
        w.visit(CLASS_VERSION, Opcodes.ACC_PUBLIC | Opcodes.ACC_SUPER, plan.internal, null,
                plan.superInternal, plan.interfaces);
        emitNesting(w, plan, Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC);
        for (String[] f : plan.fields) {
            w.visitField(Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC | Opcodes.ACC_FINAL,
                    f[1], f[2], null, null).visitEnd();
        }
        // 默认构造器：调用 super()，然后明确拒绝（不伪造可用实例）。
        final MethodVisitor ctor = w.visitMethod(Opcodes.ACC_PUBLIC, "<init>", "()V", null, null);
        ctor.visitCode();
        ctor.visitVarInsn(Opcodes.ALOAD, 0);
        ctor.visitMethodInsn(Opcodes.INVOKESPECIAL, plan.superInternal, "<init>", "()V", false);
        ctor.visitTypeInsn(Opcodes.NEW, "java/lang/UnsupportedOperationException");
        ctor.visitInsn(Opcodes.DUP);
        ctor.visitLdcInsn("fabric-api: " + plan.dotted
                + " 是 Fabric API 最小面里未实现的类型：本运行时没有该 API 的语义实现");
        ctor.visitMethodInsn(Opcodes.INVOKESPECIAL, "java/lang/UnsupportedOperationException",
                "<init>", "(Ljava/lang/String;)V", false);
        ctor.visitInsn(Opcodes.ATHROW);
        ctor.visitMaxs(3, 1);
        ctor.visitEnd();
        for (String[] m : plan.methods) {
            final int acc = access(m[3]);
            if (m[1].equals("<init>")) {
                continue; // 默认构造器已生成（带参构造器不伪造）
            }
            if (emitFunctional(w, plan, m[1], m[2], acc)) {
                continue;
            }
            emitUnsupported(w, plan, m[1], m[2], acc, null);
        }
        emitEventClinit(w, plan);
        w.visitEnd();
        return w.toByteArray();
    }

    /**
     * 少数有真实语义的静态工具方法（{@code EventFactory}）：按真实签名生成可用实现。
     *
     * @return true = 已生成，跳过通用桩
     */
    private static boolean emitFunctional(final ClassWriter w, final ClassPlan plan,
            final String name, final String desc, final int acc) {
        if (!plan.dotted.equals("net.fabricmc.fabric.api.event.EventFactory")) {
            return false;
        }
        switch (name) {
            case "createArrayBacked": {
                // (Class, Function) 或 (Class, Object, Function)：第一个 Class、最后一个 Function。
                final org.objectweb.asm.Type[] params = org.objectweb.asm.Type.getArgumentTypes(desc);
                final MethodVisitor mv = w.visitMethod(acc, name, desc, null, null);
                mv.visitCode();
                mv.visitVarInsn(Opcodes.ALOAD, 0);
                mv.visitVarInsn(Opcodes.ALOAD, params.length - 1);
                mv.visitMethodInsn(Opcodes.INVOKESTATIC, "com/mcchajian/rt/mod/FabricApiEvents",
                        "createArrayBacked", "(Ljava/lang/Class;Ljava/lang/Object;)Ljava/lang/Object;",
                        false);
                mv.visitTypeInsn(Opcodes.CHECKCAST, "net/fabricmc/fabric/api/event/Event");
                mv.visitInsn(Opcodes.ARETURN);
                mv.visitMaxs(3, params.length + 1);
                mv.visitEnd();
                return true;
            }
            case "createWithPhases": {
                final MethodVisitor mv = w.visitMethod(acc, name, desc, null, null);
                mv.visitCode();
                mv.visitVarInsn(Opcodes.ALOAD, 0);
                mv.visitVarInsn(Opcodes.ALOAD, 1);
                mv.visitMethodInsn(Opcodes.INVOKESTATIC, "com/mcchajian/rt/mod/FabricApiEvents",
                        "createArrayBacked", "(Ljava/lang/Class;Ljava/lang/Object;)Ljava/lang/Object;",
                        false);
                mv.visitTypeInsn(Opcodes.CHECKCAST, "net/fabricmc/fabric/api/event/Event");
                mv.visitInsn(Opcodes.ARETURN);
                mv.visitMaxs(2, 3);
                mv.visitEnd();
                return true;
            }
            case "getHandlerName": {
                final MethodVisitor mv = w.visitMethod(acc, name, desc, null, null);
                mv.visitCode();
                mv.visitVarInsn(Opcodes.ALOAD, 0);
                mv.visitMethodInsn(Opcodes.INVOKEVIRTUAL, "java/lang/Object", "getClass",
                        "()Ljava/lang/Class;", false);
                mv.visitMethodInsn(Opcodes.INVOKEVIRTUAL, "java/lang/Class", "getName",
                        "()Ljava/lang/String;", false);
                mv.visitInsn(Opcodes.ARETURN);
                mv.visitMaxs(2, 2);
                mv.visitEnd();
                return true;
            }
            case "isProfilingEnabled": {
                final MethodVisitor mv = w.visitMethod(acc, name, desc, null, null);
                mv.visitCode();
                mv.visitInsn(Opcodes.ICONST_0);
                mv.visitInsn(Opcodes.IRETURN);
                mv.visitMaxs(1, 1);
                mv.visitEnd();
                return true;
            }
            case "invalidate": {
                final MethodVisitor mv = w.visitMethod(acc, name, desc, null, null);
                mv.visitCode();
                mv.visitInsn(Opcodes.RETURN);
                mv.visitMaxs(0, 1);
                mv.visitEnd();
                return true;
            }
            default:
                return false;
        }
    }

    /**
     * {@code net.fabricmc.fabric.api.event.Event} 的真实形状是 <b>abstract class</b>
     * （{@code protected volatile T invoker} 字段 + {@code final T invoker()} +
     * {@code abstract void register(T)}），不是接口，所以按真实成员逐个生成。
     */
    private static byte[] eventClassBytes(final ClassPlan plan) {
        final ClassWriter w = new ClassWriter(0);
        w.visit(CLASS_VERSION, Opcodes.ACC_PUBLIC | Opcodes.ACC_SUPER | Opcodes.ACC_ABSTRACT,
                plan.internal, null, plan.superInternal, plan.interfaces);
        emitNesting(w, plan, Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC);
        // protected volatile Object invoker;  public static final Identifier DEFAULT_PHASE;
        w.visitField(Opcodes.ACC_PROTECTED | Opcodes.ACC_VOLATILE, "invoker",
                "Ljava/lang/Object;", null, null).visitEnd();
        // 1.21.5 发行 jar 里的 DEFAULT_PHASE / register(Identifier,..) / addPhaseOrdering 引用的
        // Identifier 在 1.21.11 的本地映射里是另一个 id（版本差异，见交付记录）——不生成这几个
        // 成员，保证 Event 本身能在当前树加载；依赖它们的调用会得到明确的 NoSuchMethodError。
        // 标准事件用 register(T) 一个入口就够了。
        MethodVisitor mv = w.visitMethod(Opcodes.ACC_PUBLIC, "<init>", "()V", null, null);
        mv.visitCode();
        mv.visitVarInsn(Opcodes.ALOAD, 0);
        mv.visitMethodInsn(Opcodes.INVOKESPECIAL, plan.superInternal, "<init>", "()V", false);
        mv.visitInsn(Opcodes.RETURN);
        mv.visitMaxs(1, 1);
        mv.visitEnd();
        // final Object invoker() -> getfield invoker
        mv = w.visitMethod(Opcodes.ACC_PUBLIC | Opcodes.ACC_FINAL, "invoker",
                "()Ljava/lang/Object;", null, null);
        mv.visitCode();
        mv.visitVarInsn(Opcodes.ALOAD, 0);
        mv.visitFieldInsn(Opcodes.GETFIELD, plan.internal, "invoker", "Ljava/lang/Object;");
        mv.visitInsn(Opcodes.ARETURN);
        mv.visitMaxs(1, 1);
        mv.visitEnd();
        // abstract void register(Object)
        w.visitMethod(Opcodes.ACC_PUBLIC | Opcodes.ACC_ABSTRACT, "register",
                "(Ljava/lang/Object;)V", null, null).visitEnd();
        w.visitEnd();
        return w.toByteArray();
    }

    /** 生成 {@code FabricEvent}：Event 的具体实现（监听器表 + register 重建 invoker）。 */
    private static byte[] eventImplBytes() {
        final String eventInternal = FabricApiEvents.EVENT_CLASS.replace('.', '/');
        final String self = FabricApiEvents.EVENT_IMPL.replace('.', '/');
        final ClassWriter w = new ClassWriter(ClassWriter.COMPUTE_MAXS);
        w.visit(CLASS_VERSION, Opcodes.ACC_PUBLIC | Opcodes.ACC_SUPER | Opcodes.ACC_FINAL,
                self, null, eventInternal, null);
        w.visitField(Opcodes.ACC_PRIVATE | Opcodes.ACC_FINAL, "handlerType",
                "Ljava/lang/Class;", null, null).visitEnd();
        w.visitField(Opcodes.ACC_PRIVATE | Opcodes.ACC_FINAL, "invokerFactory",
                "Ljava/lang/Object;", null, null).visitEnd();
        w.visitField(Opcodes.ACC_PRIVATE, "listeners",
                "[Ljava/lang/Object;", null, null).visitEnd();
        MethodVisitor mv = w.visitMethod(Opcodes.ACC_PUBLIC, "<init>",
                "(Ljava/lang/Class;Ljava/lang/Object;)V", null, null);
        mv.visitCode();
        mv.visitVarInsn(Opcodes.ALOAD, 0);
        mv.visitMethodInsn(Opcodes.INVOKESPECIAL, eventInternal, "<init>", "()V", false);
        mv.visitVarInsn(Opcodes.ALOAD, 0);
        mv.visitVarInsn(Opcodes.ALOAD, 1);
        mv.visitFieldInsn(Opcodes.PUTFIELD, self, "handlerType", "Ljava/lang/Class;");
        mv.visitVarInsn(Opcodes.ALOAD, 0);
        mv.visitVarInsn(Opcodes.ALOAD, 2);
        mv.visitFieldInsn(Opcodes.PUTFIELD, self, "invokerFactory", "Ljava/lang/Object;");
        mv.visitVarInsn(Opcodes.ALOAD, 0);
        mv.visitInsn(Opcodes.ICONST_0);
        mv.visitTypeInsn(Opcodes.ANEWARRAY, "java/lang/Object");
        mv.visitFieldInsn(Opcodes.PUTFIELD, self, "listeners", "[Ljava/lang/Object;");
        // 空监听器时 invoker 立即可用（真实 Fabric 的 invoker 也总是非 null）。
        mv.visitVarInsn(Opcodes.ALOAD, 0);
        mv.visitVarInsn(Opcodes.ALOAD, 0);
        mv.visitFieldInsn(Opcodes.GETFIELD, self, "handlerType", "Ljava/lang/Class;");
        mv.visitVarInsn(Opcodes.ALOAD, 0);
        mv.visitFieldInsn(Opcodes.GETFIELD, self, "invokerFactory", "Ljava/lang/Object;");
        mv.visitInsn(Opcodes.ICONST_0);
        mv.visitTypeInsn(Opcodes.ANEWARRAY, "java/lang/Object");
        mv.visitMethodInsn(Opcodes.INVOKESTATIC, "com/mcchajian/rt/mod/FabricApiEvents",
                "buildInvoker",
                "(Ljava/lang/Class;Ljava/lang/Object;[Ljava/lang/Object;)Ljava/lang/Object;", false);
        mv.visitFieldInsn(Opcodes.PUTFIELD, eventInternal, "invoker", "Ljava/lang/Object;");
        mv.visitInsn(Opcodes.RETURN);
        mv.visitMaxs(0, 0);
        mv.visitEnd();
        // public void register(Object listener)
        mv = w.visitMethod(Opcodes.ACC_PUBLIC, "register", "(Ljava/lang/Object;)V", null, null);
        mv.visitCode();
        mv.visitVarInsn(Opcodes.ALOAD, 0);
        mv.visitVarInsn(Opcodes.ALOAD, 0);
        mv.visitFieldInsn(Opcodes.GETFIELD, self, "listeners", "[Ljava/lang/Object;");
        mv.visitVarInsn(Opcodes.ALOAD, 1);
        mv.visitMethodInsn(Opcodes.INVOKESTATIC, "com/mcchajian/rt/mod/FabricApiEvents",
                "appendListeners",
                "([Ljava/lang/Object;Ljava/lang/Object;)[Ljava/lang/Object;", false);
        mv.visitFieldInsn(Opcodes.PUTFIELD, self, "listeners", "[Ljava/lang/Object;");
        mv.visitVarInsn(Opcodes.ALOAD, 0);
        mv.visitVarInsn(Opcodes.ALOAD, 0);
        mv.visitFieldInsn(Opcodes.GETFIELD, self, "handlerType", "Ljava/lang/Class;");
        mv.visitVarInsn(Opcodes.ALOAD, 0);
        mv.visitFieldInsn(Opcodes.GETFIELD, self, "invokerFactory", "Ljava/lang/Object;");
        mv.visitVarInsn(Opcodes.ALOAD, 0);
        mv.visitFieldInsn(Opcodes.GETFIELD, self, "listeners", "[Ljava/lang/Object;");
        mv.visitMethodInsn(Opcodes.INVOKESTATIC, "com/mcchajian/rt/mod/FabricApiEvents",
                "buildInvoker",
                "(Ljava/lang/Class;Ljava/lang/Object;[Ljava/lang/Object;)Ljava/lang/Object;", false);
        mv.visitFieldInsn(Opcodes.PUTFIELD, eventInternal, "invoker", "Ljava/lang/Object;");
        mv.visitInsn(Opcodes.RETURN);
        mv.visitMaxs(0, 0);
        mv.visitEnd();
        // public int listenerCount()（运行时派发统计用，不属于真实 API 面）
        mv = w.visitMethod(Opcodes.ACC_PUBLIC, "listenerCount", "()I", null, null);
        mv.visitCode();
        mv.visitVarInsn(Opcodes.ALOAD, 0);
        mv.visitFieldInsn(Opcodes.GETFIELD, self, "listeners", "[Ljava/lang/Object;");
        mv.visitInsn(Opcodes.ARRAYLENGTH);
        mv.visitInsn(Opcodes.IRETURN);
        mv.visitMaxs(0, 0);
        mv.visitEnd();
        w.visitEnd();
        return w.toByteArray();
    }

    /**
     * 发 {@code InnerClasses} 属性：合成出来的类要能被 javac 当作真正的嵌套类型
     * （{@code ServerTickEvents.StartTick} 这种引用在真实模组里到处都是）。
     */
    private static void emitNesting(final ClassWriter w, final ClassPlan plan, final int ownFlags) {
        final int dollar = plan.dotted.lastIndexOf('$');
        if (dollar > 0) {
            final String outerDotted = plan.dotted.substring(0, dollar);
            final ClassPlan outer = PLANS.get(outerDotted);
            if (outer != null) {
                w.visitInnerClass(plan.internal, outer.internal,
                        plan.dotted.substring(dollar + 1), ownFlags);
            }
        }
        for (ClassPlan nested : PLANS.values()) {
            final int d = nested.dotted.lastIndexOf('$');
            if (d > 0 && nested.dotted.substring(0, d).equals(plan.dotted)) {
                final int flags = Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC
                        | (nested.isInterface ? Opcodes.ACC_INTERFACE | Opcodes.ACC_ABSTRACT : 0);
                w.visitInnerClass(nested.internal, plan.internal,
                        nested.dotted.substring(d + 1), flags);
            }
        }
    }

    /** 静态事件字段的 {@code <clinit>}：真实 Event 对象由 {@link FabricApiEvents} 生成。 */
    private static void emitEventClinit(final ClassWriter w, final ClassPlan plan) {
        final List<String[]> events = EVENTS.get(plan.dotted);
        if (events == null || events.isEmpty()) {
            return;
        }
        final MethodVisitor clinit = w.visitMethod(Opcodes.ACC_STATIC, "<clinit>", "()V", null, null);
        clinit.visitCode();
        for (String[] e : events) {
            clinit.visitLdcInsn(org.objectweb.asm.Type.getObjectType(e[1].replace('.', '/')));
            clinit.visitMethodInsn(Opcodes.INVOKESTATIC,
                    "com/mcchajian/rt/mod/FabricApiEvents", "createEvent",
                    "(Ljava/lang/Class;)Ljava/lang/Object;", false);
            clinit.visitTypeInsn(Opcodes.CHECKCAST, "net/fabricmc/fabric/api/event/Event");
            clinit.visitFieldInsn(Opcodes.PUTSTATIC, plan.internal, e[0],
                    "Lnet/fabricmc/fabric/api/event/Event;");
        }
        clinit.visitInsn(Opcodes.RETURN);
        clinit.visitMaxs(2, 0);
        clinit.visitEnd();
    }

    private static void emitUnsupported(final ClassWriter w, final ClassPlan plan,
            final String name, final String desc, final int acc, final String extra) {
        final String message = "fabric-api: " + plan.dotted + "#" + name + "(" + desc
                + ") 未实现：本运行时的 Fabric API 最小面只提供签名/事件注册"
                + (extra == null ? "" : "（" + extra + "）");
        final MethodVisitor mv = w.visitMethod(acc, name, desc, null, null);
        mv.visitCode();
        mv.visitTypeInsn(Opcodes.NEW, "java/lang/UnsupportedOperationException");
        mv.visitInsn(Opcodes.DUP);
        mv.visitLdcInsn(message);
        mv.visitMethodInsn(Opcodes.INVOKESPECIAL, "java/lang/UnsupportedOperationException",
                "<init>", "(Ljava/lang/String;)V", false);
        mv.visitInsn(Opcodes.ATHROW);
        mv.visitMaxs(3, args(desc) + 1);
        mv.visitEnd();
    }

    /** 合成 invoker：{@code implements Handler}，持有监听器数组，逐个直接调用（0 反射）。 */
    private static byte[] invokerBytes(final String dotted, final String handlerDotted) {
        final ClassPlan handler = PLANS.get(handlerDotted);
        final ClassWriter w = new ClassWriter(ClassWriter.COMPUTE_MAXS);
        final String internal = dotted.replace('.', '/');
        final String handlerInternal = handlerDotted.replace('.', '/');
        w.visit(CLASS_VERSION, Opcodes.ACC_PUBLIC | Opcodes.ACC_SUPER | Opcodes.ACC_FINAL,
                internal, null, "java/lang/Object", new String[] {handlerInternal});
        w.visitField(Opcodes.ACC_PRIVATE | Opcodes.ACC_FINAL, "listeners",
                "[Ljava/lang/Object;", null, null).visitEnd();
        MethodVisitor mv = w.visitMethod(Opcodes.ACC_PUBLIC, "<init>", "([Ljava/lang/Object;)V",
                null, null);
        mv.visitCode();
        mv.visitVarInsn(Opcodes.ALOAD, 0);
        mv.visitMethodInsn(Opcodes.INVOKESPECIAL, "java/lang/Object", "<init>", "()V", false);
        mv.visitVarInsn(Opcodes.ALOAD, 0);
        mv.visitVarInsn(Opcodes.ALOAD, 1);
        mv.visitFieldInsn(Opcodes.PUTFIELD, internal, "listeners", "[Ljava/lang/Object;");
        mv.visitInsn(Opcodes.RETURN);
        mv.visitMaxs(0, 0);
        mv.visitEnd();
        if (handler != null) {
            for (String[] m : handler.methods) {
                if ((access(m[3]) & Opcodes.ACC_ABSTRACT) == 0) {
                    continue; // default/static 方法不需要覆盖
                }
                emitInvokerDispatch(w, internal, handlerInternal, m[1], m[2]);
            }
        }
        w.visitEnd();
        return w.toByteArray();
    }

    private static void emitInvokerDispatch(final ClassWriter w, final String selfInternal,
            final String handlerInternal, final String name, final String desc) {
        final MethodVisitor mv = w.visitMethod(Opcodes.ACC_PUBLIC, name, desc, null, null);
        mv.visitCode();
        final org.objectweb.asm.Type[] params = org.objectweb.asm.Type.getArgumentTypes(desc);
        final org.objectweb.asm.Type ret = org.objectweb.asm.Type.getReturnType(desc);
        // 局部变量布局：0 = this，1..paramEnd = 方法参数，loop = paramEnd（不能覆盖参数槽）。
        int paramSlots = 1;
        for (org.objectweb.asm.Type p : params) {
            paramSlots += p.getSize();
        }
        final int loopSlot = paramSlots;
        // boolean 返回（Fabric 的 "allow" 事件，例如 ALLOW_CHAT_MESSAGE / ALLOW_DAMAGE /
        // PlayerBlockBreakEvents.BEFORE）：真实语义是"所有监听器都返回 true 才允许"，
        // 0 监听器 = 允许。因此额外需要 ok / tmp 两个 int 槽做 `ok &= listener(...)` 聚合。
        final boolean aggregateBoolean = ret.getSort() == org.objectweb.asm.Type.BOOLEAN;
        final int okSlot = paramSlots + 1;
        final int tmpSlot = paramSlots + 2;
        final int extraSlots = aggregateBoolean ? 3 : 1;
        final Object[] frameLocals = new Object[paramSlots + extraSlots];
        frameLocals[0] = selfInternal;
        for (int fi = 0; fi < params.length; fi++) {
            frameLocals[1 + fi] = frameType(params[fi]);
        }
        for (int s = 0; s < extraSlots; s++) {
            frameLocals[paramSlots + s] = Opcodes.INTEGER;
        }

        // int i = 0; while (i < listeners.length) { ((Handler) listeners[i]).name(args...); i++; }
        if (aggregateBoolean) {
            mv.visitInsn(Opcodes.ICONST_1);
            mv.visitVarInsn(Opcodes.ISTORE, okSlot);
            // tmp 槽在循环体里才写入；必须先定义，否则 StackMapTable 的 locals[tmp] 是 TOP
            // 与 emit 的 INTEGER 帧冲突（实测 VerifyError: Instruction type does not match stack map）。
            mv.visitInsn(Opcodes.ICONST_0);
            mv.visitVarInsn(Opcodes.ISTORE, tmpSlot);
        }
        mv.visitInsn(Opcodes.ICONST_0);
        mv.visitVarInsn(Opcodes.ISTORE, loopSlot);
        final Label head = new Label();
        final Label end = new Label();
        mv.visitLabel(head);
        // class 版本 65 需要 StackMapTable；invoker 的循环有两个分支目标，手工发帧。
        mv.visitFrame(Opcodes.F_NEW, frameLocals.length, frameLocals, 0, new Object[0]);
        mv.visitVarInsn(Opcodes.ILOAD, loopSlot);
        mv.visitVarInsn(Opcodes.ALOAD, 0);
        mv.visitFieldInsn(Opcodes.GETFIELD, selfInternal, "listeners", "[Ljava/lang/Object;");
        mv.visitInsn(Opcodes.ARRAYLENGTH);
        mv.visitJumpInsn(Opcodes.IF_ICMPGE, end);
        mv.visitVarInsn(Opcodes.ALOAD, 0);
        mv.visitFieldInsn(Opcodes.GETFIELD, selfInternal, "listeners", "[Ljava/lang/Object;");
        mv.visitVarInsn(Opcodes.ILOAD, loopSlot);
        mv.visitInsn(Opcodes.AALOAD);
        mv.visitTypeInsn(Opcodes.CHECKCAST, handlerInternal);
        int slot = 1;
        for (org.objectweb.asm.Type p : params) {
            mv.visitVarInsn(p.getOpcode(Opcodes.ILOAD), slot);
            slot += p.getSize();
        }
        mv.visitMethodInsn(Opcodes.INVOKEINTERFACE, handlerInternal, name, desc, true);
        if (aggregateBoolean) {
            // ok &= ret（无分支：istore tmp; iload ok; iload tmp; iand; istore ok）
            mv.visitVarInsn(Opcodes.ISTORE, tmpSlot);
            mv.visitVarInsn(Opcodes.ILOAD, okSlot);
            mv.visitVarInsn(Opcodes.ILOAD, tmpSlot);
            mv.visitInsn(Opcodes.IAND);
            mv.visitVarInsn(Opcodes.ISTORE, okSlot);
        } else if (ret.getSort() != org.objectweb.asm.Type.VOID) {
            if (ret.getSize() == 2) {
                mv.visitInsn(Opcodes.POP2);
            } else {
                mv.visitInsn(Opcodes.POP);
            }
        }
        mv.visitIincInsn(loopSlot, 1);
        mv.visitJumpInsn(Opcodes.GOTO, head);
        mv.visitLabel(end);
        mv.visitFrame(Opcodes.F_NEW, frameLocals.length, frameLocals, 0, new Object[0]);
        if (aggregateBoolean) {
            mv.visitVarInsn(Opcodes.ILOAD, okSlot);
            mv.visitInsn(Opcodes.IRETURN);
        } else if (ret.getSort() == org.objectweb.asm.Type.VOID) {
            mv.visitInsn(Opcodes.RETURN);
        } else {
            switch (ret.getSort()) {
                case org.objectweb.asm.Type.BOOLEAN:
                case org.objectweb.asm.Type.BYTE:
                case org.objectweb.asm.Type.SHORT:
                case org.objectweb.asm.Type.CHAR:
                case org.objectweb.asm.Type.INT:
                    mv.visitInsn(Opcodes.ICONST_0);
                    mv.visitInsn(Opcodes.IRETURN);
                    break;
                case org.objectweb.asm.Type.LONG:
                    mv.visitInsn(Opcodes.LCONST_0);
                    mv.visitInsn(Opcodes.LRETURN);
                    break;
                case org.objectweb.asm.Type.FLOAT:
                    mv.visitInsn(Opcodes.FCONST_0);
                    mv.visitInsn(Opcodes.FRETURN);
                    break;
                case org.objectweb.asm.Type.DOUBLE:
                    mv.visitInsn(Opcodes.DCONST_0);
                    mv.visitInsn(Opcodes.DRETURN);
                    break;
                default:
                    mv.visitInsn(Opcodes.ACONST_NULL);
                    mv.visitInsn(Opcodes.ARETURN);
                    break;
            }
        }
        mv.visitMaxs(0, 0);
        mv.visitEnd();
    }

    /** StackMapTable 的局部变量类型编码（对象用内部名，数组用描述符，基本类型用 INTEGER 等）。 */
    private static Object frameType(final org.objectweb.asm.Type t) {
        switch (t.getSort()) {
            case org.objectweb.asm.Type.BOOLEAN:
            case org.objectweb.asm.Type.BYTE:
            case org.objectweb.asm.Type.CHAR:
            case org.objectweb.asm.Type.SHORT:
            case org.objectweb.asm.Type.INT:
                return Opcodes.INTEGER;
            case org.objectweb.asm.Type.LONG:
                return Opcodes.LONG;
            case org.objectweb.asm.Type.FLOAT:
                return Opcodes.FLOAT;
            case org.objectweb.asm.Type.DOUBLE:
                return Opcodes.DOUBLE;
            case org.objectweb.asm.Type.OBJECT:
                return t.getInternalName();
            default:
                return t.getDescriptor();
        }
    }

    private static int access(final String raw) {
        return Integer.parseInt(raw);
    }

    private static int strip(final int access, final int mask) {
        return access & ~mask;
    }

    private static int args(final String desc) {
        int n = 0;
        for (org.objectweb.asm.Type t : org.objectweb.asm.Type.getArgumentTypes(desc)) {
            n += t.getSize();
        }
        return n;
    }
}
