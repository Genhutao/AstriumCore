package coexistence.neoforge.audit;

import java.lang.instrument.ClassFileTransformer;
import java.lang.instrument.Instrumentation;
import java.security.ProtectionDomain;
import java.util.Map;
import java.util.Set;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

/** Loaded after the candidate, so this sees the JVM class bytes Astrium actually returned. */
public final class HeadlessGuard implements ClassFileTransformer, Opcodes {
    private static final String MAIN = "net/minecraft/client/main/Main";
    private static final String RENDER = "com/mojang/blaze3d/systems/RenderSystem";
    private static final String HOOK = "astrium/AstriumHook";
    private static final Set<String> NATIVE_GUARDS = Set.of("org/lwjgl/glfw/GLFW",
            "org/lwjgl/util/tinyfd/TinyFileDialogs", "java/awt/Window");
    private static final Set<String> TRACKED = Set.of("net/neoforged/fml/startup/Client", MAIN,
            "net/minecraft/client/Minecraft", "net/minecraft/client/KeyboardHandler", "net/minecraft/client/gui/Gui",
            "net/minecraft/client/gui/screens/Screen", "net/minecraft/client/multiplayer/ClientPacketListener",
            "net/minecraft/client/multiplayer/ClientCommonPacketListenerImpl");
    private static final Map<String, Set<String>> ALLOWED_CUTOFFS = Map.of(RENDER,
            Set.of("initRenderThread", "initBackendSystem", "initRenderer"));

    public static void premain(String args, Instrumentation instrumentation) {
        instrumentation.addTransformer(new HeadlessGuard(), true);
        System.out.println("[neo-audit] fail-closed graphics guard installed");
    }

    @Override
    public byte[] transform(Module module, ClassLoader loader, String name, Class<?> previous,
                            ProtectionDomain domain, byte[] classfile) {
        if (name == null || !(TRACKED.contains(name) || NATIVE_GUARDS.contains(name) || RENDER.equals(name))) {
            return null;
        }
        try {
            var descriptor = loader == null ? "bootstrap" : loader.getClass().getName();
            if (TRACKED.contains(name)) {
                var origin = domain == null || domain.getCodeSource() == null ? "(none)"
                        : String.valueOf(domain.getCodeSource().getLocation());
                System.out.println("[neo-audit] define " + name + " loader=" + descriptor + " module="
                        + (module == null ? "(none)" : module.getName()) + " origin=" + origin);
            }
            var reader = new ClassReader(classfile);
            var writer = new ClassWriter(reader, ClassWriter.COMPUTE_MAXS);
            var changed = new boolean[1];
            var cutoffCount = new int[1];
            reader.accept(new ClassVisitor(ASM9, writer) {
                @Override
                public MethodVisitor visitMethod(int access, String method, String sig, String signature,
                                                 String[] exceptions) {
                    var delegate = super.visitMethod(access, method, sig, signature, exceptions);
                    return new MethodVisitor(ASM9, delegate) {
                        @Override
                        public void visitCode() {
                            super.visitCode();
                            if (ALLOWED_CUTOFFS.getOrDefault(name, Set.of()).contains(method)
                                    || (NATIVE_GUARDS.contains(name) && (method.equals("<clinit>")
                                    || (name.equals("java/awt/Window") && method.equals("<init>"))))) {
                                // No dependency on this Java agent from any isolated or JPMS game class.
                                emitStop(mv, "[neo-audit] BLOCKED unexpected graphics path " + name + "." + method, 74);
                                changed[0] = true;
                            }
                        }

                        @Override
                        public void visitMethodInsn(int opcode, String owner, String invoked, String target,
                                                    boolean itf) {
                            if (owner.equals(HOOK)) {
                                System.out.println("[neo-audit] hook " + name + "." + method + sig + " -> " + invoked);
                            }
                            if (name.equals(MAIN) && method.equals("main") && sig.equals("([Ljava/lang/String;)V")
                                    && opcode == INVOKESTATIC && owner.equals(RENDER)
                                    && invoked.equals("initRenderThread") && target.equals("()V")) {
                                if (Boolean.getBoolean("astrium.neoforge.audit.driven")) {
                                    emitDriven(mv);
                                }
                                emitStop(mv, "[neo-audit] CHECKPOINT official Main after ClientModLoader.begin and before RenderSystem.initRenderThread", 73);
                                changed[0] = true;
                                cutoffCount[0]++;
                            }
                            super.visitMethodInsn(opcode, owner, invoked, target, itf);
                        }
                    };
                }
            }, 0);
            if (name.equals(MAIN) && cutoffCount[0] != 1) {
                throw new IllegalStateException("expected one exact Main render-init callsite; got " + cutoffCount[0]);
            }
            return changed[0] ? writer.toByteArray() : null;
        } catch (Throwable failure) {
            failure.printStackTrace(System.err);
            System.err.flush();
            Runtime.getRuntime().halt(75); // a transformer exception alone would be ignored by the JVM
            return null;
        }
    }

    private static void emitDriven(MethodVisitor mv) {
        emitPrint(mv, "[neo-drive] synthetic start/tick/key/codec calls from Minecraft Main; not game-driven");
        mv.visitMethodInsn(INVOKESTATIC, HOOK, "onClientStart", "()V", false);
        mv.visitMethodInsn(INVOKESTATIC, HOOK, "onClientTick", "()V", false);
        String key = "net/minecraft/client/input/KeyEvent";
        mv.visitInsn(ICONST_1); // press, not release
        mv.visitTypeInsn(NEW, key);
        mv.visitInsn(DUP);
        mv.visitIntInsn(BIPUSH, 75);
        mv.visitInsn(ICONST_0);
        mv.visitInsn(ICONST_0);
        mv.visitMethodInsn(INVOKESPECIAL, key, "<init>", "(III)V", false);
        mv.visitMethodInsn(INVOKESTATIC, HOOK, "onKeyPress", "(ILjava/lang/Object;)V", false);
        mv.visitFieldInsn(GETSTATIC, "java/lang/System", "out", "Ljava/io/PrintStream;");
        mv.visitLdcInsn("[neo-drive] Networking.selftest=");
        mv.visitLdcInsn("neo_audit:fixture");
        mv.visitMethodInsn(INVOKESTATIC, "astrium/Networking", "selftest", "(Ljava/lang/String;)Z", false);
        mv.visitMethodInsn(INVOKESTATIC, "java/lang/Boolean", "toString", "(Z)Ljava/lang/String;", false);
        mv.visitMethodInsn(INVOKEVIRTUAL, "java/lang/String", "concat", "(Ljava/lang/String;)Ljava/lang/String;", false);
        mv.visitMethodInsn(INVOKEVIRTUAL, "java/io/PrintStream", "println", "(Ljava/lang/String;)V", false);
    }

    private static void emitPrint(MethodVisitor mv, String message) {
        mv.visitFieldInsn(GETSTATIC, "java/lang/System", "out", "Ljava/io/PrintStream;");
        mv.visitLdcInsn(message);
        mv.visitMethodInsn(INVOKEVIRTUAL, "java/io/PrintStream", "println", "(Ljava/lang/String;)V", false);
    }

    private static void emitStop(MethodVisitor mv, String message, int exit) {
        emitPrint(mv, message);
        mv.visitFieldInsn(GETSTATIC, "java/lang/System", "out", "Ljava/io/PrintStream;");
        mv.visitMethodInsn(INVOKEVIRTUAL, "java/io/PrintStream", "flush", "()V", false);
        if (exit == 73) {
            mv.visitIntInsn(BIPUSH, exit);
            mv.visitMethodInsn(INVOKESTATIC, "java/lang/System", "exit", "(I)V", false);
        }
        mv.visitMethodInsn(INVOKESTATIC, "java/lang/Runtime", "getRuntime", "()Ljava/lang/Runtime;", false);
        mv.visitIntInsn(BIPUSH, exit);
        mv.visitMethodInsn(INVOKEVIRTUAL, "java/lang/Runtime", "halt", "(I)V", false);
    }
}
