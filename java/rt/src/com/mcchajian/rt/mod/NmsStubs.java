package com.mcchajian.rt.mod;

import java.util.LinkedHashMap;
import java.util.Map;

import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;

/**
 * 最小 NMS 影子类桩的<b>按需合成</b>（C-4 修复）。
 *
 * <h2>为什么需要</h2>
 * Fabric API 最小面的事件 handler 描述符引用 Minecraft 类型（intermediary 的
 * {@code class_3244}、{@code class_3218}，以及 {@code net/minecraft/server/MinecraftServer}）。
 * 真实 Fabric 模组用 lambda / 匿名类注册监听器时，JVM 要解析这些<b>参数类型</b>：
 * <ul>
 *   <li>lambda：{@code LambdaMetafactory} 需要 SAM 的 {@code MethodType} → 解析参数类；</li>
 *   <li>反射 {@code Proxy}：{@code Proxy} 生成类时逐个 {@code Method#getParameterTypes()} → 解析参数类；</li>
 * </ul>
 * 影子树（{@code tools/codegen/gen-nms/classes-real-*}）只覆盖被生成/被 classfile index
 * 命中的类：{@code class_3244}/{@code class_3218}/{@code class_7471}/… 都不在其中（
 * 实测 {@code NoClassDefFoundError}）。缺一个类，整条事件注册链就崩。
 *
 * <h2>为什么按需合成而不是手写 .class</h2>
 * 影子树的生成物由 {@code tools/codegen/gen-nms} 的生成器产出（不手写）；而这里补的是
 * <b>handler 签名需要的类型身份</b>，不是影子内存语义：一个只有名字、{@code extends Object}
 * 的空壳类即可让 JVM 解析描述符。它由运行时 ASM 合成（与 {@link FabricApiStubs} 对
 * {@code net.fabricmc.api.*} 的兜底、{@link FabricApiSurface} 对 API 面的合成同一机制），
 * 懒加载：默认启动（无模组）一个字节都不会生成。
 *
 * <h2>语义边界（诚实）</h2>
 * 桩类<b>只有类型身份</b>，没有任何字段/方法。模组对事件参数调用成员会得到明确的
 * {@code NoSuchMethodError}（而不是伪装成可用对象）；本运行时的派发对 NMS 参数一律传
 * {@code null}（无真实 MinecraftServer/服务器玩家对象，见交付记录）。
 */
final class NmsStubs {

    private static final int CLASS_VERSION = Opcodes.V21;

    /** 已合成数（诊断/证据用）。 */
    private static final class Counter {
        static int value;
    }

    /**
     * 允许合成的 NMS 类型白名单（由 {@link FabricApiSurface} 登记）：<b>只有 Fabric API
     * 最小面 handler 描述符里真的引用到的 Minecraft 类型</b>才合成。
     *
     * <p>为什么必须白名单：命名空间隔离是 P2-03 的硬不变量（{@code run-ns-e2e.sh} 断言
     * intermediary 模组看不到 SRG 树）。若对任意 {@code net.minecraft.*} 都合成，
     * 模组探测 SRG 名 {@code net.minecraft.src.C_328_} 时本兜底会给出一个桩 → 被误判为
     * "SRG 树泄漏"（实测 FAIL）。白名单让"缺失即缺失"的语义保持原样。</p>
     */
    private static final java.util.Set<String> ALLOWED = new java.util.HashSet<String>();
    private static boolean allowedReady;

    static synchronized void allow(final String dotted) {
        ALLOWED.add(dotted);
    }

    static synchronized void allowAll(final java.util.Collection<String> dotted) {
        ALLOWED.addAll(dotted);
        allowedReady = true;
    }

    /** 必须合成时才生成：{@code net.minecraft.*} 下、且在 API 最小面里真的被引用到。 */
    static boolean handles(final String dotted) {
        return dotted != null && ALLOWED.contains(dotted);
    }

    /** 合成最小类（{@code public class X extends Object { public X() {} }}）；非 NMS 名返回 null。 */
    static byte[] stubFor(final String dotted) {
        if (!handles(dotted)) {
            return null;
        }
        final String internal = dotted.replace('.', '/');
        // 包 must be valid java identifier? JVM 只要求名字合法；net.minecraft 下都是合法名。
        final ClassWriter w = new ClassWriter(ClassWriter.COMPUTE_MAXS);
        w.visit(CLASS_VERSION, Opcodes.ACC_PUBLIC | Opcodes.ACC_SUPER, internal, null,
                "java/lang/Object", null);
        // 嵌套类型（class_2556$class_7602 等）只靠二进制名里的 '$' 表达嵌套关系。
        // 不能发 InnerClasses 属性：外层类通常是<b>另一个</b>桩（没有对应条目），
        // JVM 会报 `IncompatibleClassChangeError: ... disagree on InnerClasses attribute`
        // （实测：getSimpleName 直接崩）。不发属性 = 合法的普通类名，名字仍是正确二进制名。
        // 默认构造器：调用 Object.<init>()。空壳对象可被 handler 接收（我们派发时传 null，
        // 但真实模组自己 new 出来传给我们之外的地方不会崩）。
        final org.objectweb.asm.MethodVisitor ctor = w.visitMethod(Opcodes.ACC_PUBLIC, "<init>",
                "()V", null, null);
        ctor.visitCode();
        ctor.visitVarInsn(Opcodes.ALOAD, 0);
        ctor.visitMethodInsn(Opcodes.INVOKESPECIAL, "java/lang/Object", "<init>", "()V", false);
        ctor.visitInsn(Opcodes.RETURN);
        ctor.visitMaxs(0, 0);
        ctor.visitEnd();
        w.visitEnd();
        Counter.value++;
        return w.toByteArray();
    }

    /** 已合成的最小 NMS 类数（诊断/证据用）。 */
    static int synthesizedCount() {
        return Counter.value;
    }

    /** 已合成类名（诊断用；只保留最近的，避免无界增长）。 */
    private static final Map<String, Boolean> SYNTHESIZED = new LinkedHashMap<String, Boolean>();

    static void record(final String dotted) {
        if (SYNTHESIZED.size() < 256) {
            SYNTHESIZED.put(dotted, Boolean.TRUE);
        }
    }

    static String describe() {
        return "nms-stubs=" + Counter.value;
    }

    private NmsStubs() {
    }
}
