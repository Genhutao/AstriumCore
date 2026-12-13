package forgeprobe;

import java.lang.instrument.ClassFileTransformer;
import java.lang.instrument.Instrumentation;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Modifier;
import java.security.ProtectionDomain;
import java.util.Map;
import java.util.List;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.VarInsnNode;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.function.Consumer;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

/** Test-only stop at the actual Forge game's constructor, before any constructor body code runs. */
public final class HeadlessProbe {
    private static final String GAME = "net/minecraft/client/Minecraft";
    private static final String CONSTRUCTOR = "(Lnet/minecraft/client/main/GameConfig;)V";
    private static final String CALLBACK = "forgeprobe.checkpoint";
    private static final String KEYBOARD = "net/minecraft/client/KeyboardHandler";
    private static final String KEY_EVENT = "net.minecraft.client.input.KeyEvent";
    private static final boolean DRIVE = Boolean.getBoolean("forgeprobe.drive");
    private static final Set<String> TARGETS = Set.of(GAME, "net/minecraft/client/gui/Gui",
        "net/minecraft/client/gui/screens/Screen", KEYBOARD,
        "net/minecraft/client/multiplayer/ClientPacketListener", "net/minecraft/client/multiplayer/ClientCommonPacketListenerImpl");
    private static final Set<String> HEADLESS_GUARDS = Set.of("org/lwjgl/glfw/GLFW", "org/lwjgl/util/tinyfd/TinyFileDialogs",
        "com/mojang/blaze3d/platform/Window");
    private static final Map<String, Set<String>> OBSERVED = new ConcurrentHashMap<>();
    private static final Map<String, ClassLoader> DEFINERS = new ConcurrentHashMap<>();
    private static final String HOOK = "astrium/AstriumHook";
    private static final int GATE_EXIT = 42;
    private static final int FAIL_EXIT = 43;
    private static final int GUARD_EXIT = 44;

    private HeadlessProbe() {}

    public static void premain(String args, Instrumentation instrumentation) {
        // Via a JDK interface so the test-only callback cannot accidentally change module readability.
        System.getProperties().put(CALLBACK, (Consumer<Object>) HeadlessProbe::checkpoint);
        instrumentation.addTransformer(new ClassFileTransformer() {
            @Override
            public byte[] transform(Module module, ClassLoader loader, String name, Class<?> oldClass,
                                    ProtectionDomain domain, byte[] bytes) {
                if (name == null) return null;
                try {
                    if (TARGETS.contains(name)) {
                        observe(name, loader, module, bytes);
                        if (DRIVE && (name.equals(GAME) || name.equals(KEYBOARD))) bytes = keepOnlyHookPrefixes(name, bytes);
                        if (name.equals(GAME)) return guardConstructor(bytes);
                        if (DRIVE && name.equals(KEYBOARD)) return bytes;
                    }
                    if (HEADLESS_GUARDS.contains(name)) return guardWindow(name, bytes);
                } catch (Throwable failure) {
                    fail(failure);
                }
                return null;
            }
        }, true);
        System.out.println("FORGE_PROBE guards armed; appLoader=" + describe(HeadlessProbe.class.getClassLoader()));
    }

    private static void observe(String name, ClassLoader loader, Module module, byte[] bytes) {
        Set<String> hooks = new TreeSet<>();
        new ClassReader(bytes).accept(new ClassVisitor(Opcodes.ASM9) {
            @Override
            public MethodVisitor visitMethod(int access, String method, String descriptor, String signature, String[] exceptions) {
                return new MethodVisitor(Opcodes.ASM9) {
                    @Override
                    public void visitMethodInsn(int opcode, String owner, String target, String desc, boolean isInterface) {
                        if (owner.equals(HOOK)) hooks.add(method + descriptor + "->" + target);
                    }
                };
            }
        }, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
        DEFINERS.put(name, loader);
        OBSERVED.put(name, hooks);
        System.out.println("FORGE_PROBE define " + name + " loader=" + describe(loader) + " module=" + module.getName()
            + " Astrium hook sites=" + hooks);
    }

    // Preserve the exact injected entry instructions, not a separate call to the hook.
    // Remove only the method body/metadata following them and use a test-only early RETURN.
    private static byte[] keepOnlyHookPrefixes(String name, byte[] bytes) {
        Map<String, String> expected = name.equals(GAME)
            ? Map.of("run()V", "onClientStart", "tick()V", "onClientTick")
            : Map.of("keyPress(JILnet/minecraft/client/input/KeyEvent;)V", "onKeyPress");
        ClassNode type = new ClassNode(Opcodes.ASM9);
        new ClassReader(bytes).accept(type, 0);
        int kept = 0;
        for (var method : type.methods) {
            String target = expected.get(method.name + method.desc);
            if (target == null) continue;
            List<AbstractInsnNode> prefix = new java.util.ArrayList<>();
            MethodInsnNode hook = null;
            for (AbstractInsnNode node : method.instructions) {
                if (node instanceof MethodInsnNode call && call.getOpcode() == Opcodes.INVOKESTATIC
                    && call.owner.equals(HOOK) && call.name.equals(target)) {
                    hook = call;
                    break;
                }
                if (node.getOpcode() >= 0) prefix.add(node);
            }
            boolean key = target.equals("onKeyPress");
            if (hook == null || !hook.desc.equals(key ? "(ILjava/lang/Object;)V" : "()V")
                || !(key ? prefix.size() == 2 && exactLoad(prefix.get(0), Opcodes.ILOAD, 3)
                                         && exactLoad(prefix.get(1), Opcodes.ALOAD, 4) : prefix.isEmpty()))
                throw new AssertionError("Unexpected injected prefix: " + name + "." + method.name + " -> " + target);
            method.instructions.clear();
            for (AbstractInsnNode load : prefix) method.instructions.add(load.clone(Map.of()));
            method.instructions.add(hook.clone(Map.of()));
            method.instructions.add(new InsnNode(Opcodes.RETURN));
            method.tryCatchBlocks.clear();
            method.localVariables = null;
            method.visibleLocalVariableAnnotations = null;
            method.invisibleLocalVariableAnnotations = null;
            kept++;
        }
        if (kept != expected.size()) throw new AssertionError("Could not keep all driven prefixes in " + name);
        ClassWriter writer = new ClassWriter(ClassWriter.COMPUTE_MAXS);
        type.accept(writer);
        return writer.toByteArray();
    }

    private static boolean exactLoad(AbstractInsnNode node, int opcode, int slot) {
        return node instanceof VarInsnNode load && load.getOpcode() == opcode && load.var == slot;
    }

    private static byte[] guardConstructor(byte[] bytes) {
        ClassReader reader = new ClassReader(bytes);
        ClassWriter writer = new ClassWriter(reader, ClassWriter.COMPUTE_MAXS);
        boolean[] installed = {false};
        reader.accept(new ClassVisitor(Opcodes.ASM9, writer) {
            @Override
            public MethodVisitor visitMethod(int access, String method, String descriptor, String signature, String[] exceptions) {
                MethodVisitor delegate = super.visitMethod(access, method, descriptor, signature, exceptions);
                if (!method.equals("<init>") || !descriptor.equals(CONSTRUCTOR)) return delegate;
                return new MethodVisitor(Opcodes.ASM9, delegate) {
                    @Override
                    public void visitMethodInsn(int opcode, String owner, String name, String desc, boolean iface) {
                        super.visitMethodInsn(opcode, owner, name, desc, iface);
                        if (!installed[0] && opcode == Opcodes.INVOKESPECIAL && owner.equals(reader.getSuperName()) && name.equals("<init>")) {
                            installed[0] = true;
                            callback(this, CALLBACK);
                            halt(this, GUARD_EXIT);
                        }
                    }
                };
            }
        }, 0);
        if (!installed[0]) throw new AssertionError("Forge probe constructor anchor not found");
        return writer.toByteArray();
    }

    private static void callback(MethodVisitor mv, String key) {
        mv.visitMethodInsn(Opcodes.INVOKESTATIC, "java/lang/System", "getProperties", "()Ljava/util/Properties;", false);
        mv.visitLdcInsn(key);
        mv.visitMethodInsn(Opcodes.INVOKEVIRTUAL, "java/util/Properties", "get", "(Ljava/lang/Object;)Ljava/lang/Object;", false);
        mv.visitTypeInsn(Opcodes.CHECKCAST, "java/util/function/Consumer");
        mv.visitVarInsn(Opcodes.ALOAD, 0);
        mv.visitMethodInsn(Opcodes.INVOKEINTERFACE, "java/util/function/Consumer", "accept", "(Ljava/lang/Object;)V", true);
    }

    private static void halt(MethodVisitor mv, int code) {
        mv.visitMethodInsn(Opcodes.INVOKESTATIC, "java/lang/Runtime", "getRuntime", "()Ljava/lang/Runtime;", false);
        mv.visitIntInsn(Opcodes.BIPUSH, code);
        mv.visitMethodInsn(Opcodes.INVOKEVIRTUAL, "java/lang/Runtime", "halt", "(I)V", false);
    }

    private static byte[] guardWindow(String name, byte[] bytes) {
        ClassReader reader = new ClassReader(bytes);
        ClassWriter writer = new ClassWriter(reader, ClassWriter.COMPUTE_MAXS);
        reader.accept(new ClassVisitor(Opcodes.ASM9, writer) {
            @Override
            public MethodVisitor visitMethod(int access, String method, String descriptor, String signature, String[] exceptions) {
                MethodVisitor delegate = super.visitMethod(access, method, descriptor, signature, exceptions);
                if (!method.equals("<clinit>") && !((access & (Opcodes.ACC_ABSTRACT | Opcodes.ACC_NATIVE)) == 0
                    && ((name.equals("org/lwjgl/glfw/GLFW") && (method.equals("glfwInit") || method.equals("glfwCreateWindow")))
                    || (name.equals("com/mojang/blaze3d/platform/Window") && method.equals("<init>"))))) return delegate;
                return new MethodVisitor(Opcodes.ASM9, delegate) {
                    @Override
                    public void visitCode() {
                        super.visitCode();
                        visitFieldInsn(Opcodes.GETSTATIC, "java/lang/System", "err", "Ljava/io/PrintStream;");
                        visitLdcInsn("FORGE_PROBE graphics guard fired: " + name + "." + method);
                        visitMethodInsn(Opcodes.INVOKEVIRTUAL, "java/io/PrintStream", "println", "(Ljava/lang/String;)V", false);
                        halt(this, GUARD_EXIT);
                    }
                };
            }
        }, 0);
        return writer.toByteArray();
    }

    private static String describe(ClassLoader loader) {
        return loader == null ? "bootstrap" : loader.getClass().getName() + ":" + loader.getName();
    }

    private static void inspectNamespaces(Class<?> game) throws Exception {
        ClassLoader loader = game.getClassLoader();
        Module module = game.getModule();
        for (String method : new String[]{"run", "tick", "runTick"}) {
            game.getDeclaredMethod(method, method.equals("runTick") ? new Class<?>[]{boolean.class} : new Class<?>[0]);
        }
        for (String unexpected : new String[]{"gfj", "net.minecraft.class_310"}) {
            try {
                Class<?> other = Class.forName(unexpected, false, loader);
                throw new AssertionError("Unexpected game-loader class " + other);
            } catch (ClassNotFoundException expected) {
                System.out.println("FORGE_PROBE absent under game loader: " + unexpected);
            }
        }
        for (String target : new TreeSet<>(TARGETS)) {
            Class<?> type = Class.forName(target.replace('/', '.'), false, loader);
            if (type.getClassLoader() != loader || DEFINERS.get(target) != loader || type.getModule() != module)
                throw new AssertionError("Target outside actual game loader/module: " + target);
        }
        ClassLoader system = ClassLoader.getSystemClassLoader();
        System.out.println("FORGE_PROBE game=" + game + " source=" + game.getProtectionDomain().getCodeSource().getLocation()
            + " loader=" + describe(loader) + " parent=" + describe(loader.getParent()) + " module=" + module.getName());
        Field field = game.getDeclaredField("resourcePackDirectory");
        if (!Modifier.isPrivate(field.getModifiers()) || !Modifier.isFinal(field.getModifiers()))
            throw new AssertionError("Representative field is not private final");
        System.out.println("FORGE_PROBE app=" + HeadlessProbe.class.getModule() + " canAccessPrivateFinal=" + field.trySetAccessible()
            + " opensToApp=" + module.isOpen(game.getPackageName(), HeadlessProbe.class.getModule()));
        for (String api : new String[]{"astrium.AstriumHook", "astrium.Events", "astrium.ClientMod"}) {
            Class<?> app;
            try {
                app = Class.forName(api, false, system);
            } catch (ClassNotFoundException e) {
                System.out.println("FORGE_PROBE system missing " + api);
                continue;
            }
            for (ClassLoader boundary : new ClassLoader[]{loader.getParent(), loader}) {
                try {
                    Class<?> linked = Class.forName(api, false, boundary);
                    System.out.println("FORGE_PROBE visibility " + api + " from=" + describe(boundary)
                        + " definedBy=" + describe(linked.getClassLoader()) + " sameClass=" + (app == linked)
                        + " moduleCanRead=" + module.canRead(app.getModule()));
                } catch (ClassNotFoundException e) {
                    System.out.println("FORGE_PROBE visibility " + api + " from=" + describe(boundary)
                        + " not-found; moduleCanRead=" + module.canRead(app.getModule()));
                }
            }
        }
    }

    private static void constructForgeMod(ClassLoader gameLoader) throws ReflectiveOperationException {
        ClassLoader launch = Thread.currentThread().getContextClassLoader();
        Class<?> modLoader = Class.forName("net.minecraftforge.fml.ModLoader", true, launch);
        Class<?> work = Class.forName("net.minecraftforge.fml.ModWorkManager", true, launch);
        Class<?> driven = Class.forName("net.minecraftforge.fml.ModWorkManager$DrivenExecutor", false, launch);
        Object fml = modLoader.getMethod("get").invoke(null);
        Object sync = work.getMethod("syncExecutor").invoke(null);
        // Real mod list/container construction, started early by the probe (the ordinary client calls it later).
        modLoader.getMethod("gatherAndInitializeMods", driven, Executor.class, Runnable.class)
            .invoke(fml, sync, (Executor) Runnable::run, (Runnable) () -> {});
        Class<?> modList = Class.forName("net.minecraftforge.fml.ModList", true, launch);
        Object list = modList.getMethod("get").invoke(null);
        for (String id : new String[]{"minecraft", "forge", "astrium_forge_probe"}) {
            if (!(boolean) modList.getMethod("isLoaded", String.class).invoke(list, id)) throw new AssertionError("Not loaded: " + id);
        }
        Class<?> fixture = Class.forName("forgefixture.ForgeFixture", false, gameLoader);
        if (fixture.getClassLoader() != gameLoader || !"true".equals(System.getProperty("forgeprobe.forge.constructed")))
            throw new AssertionError("Forge fixture was not constructed in the game loader");
        System.out.println("FORGE_PROBE FML initialized ids=minecraft,forge,astrium_forge_probe; fml loader="
            + describe(modLoader.getClassLoader()) + " module=" + modLoader.getModule().getName());
    }

    private static void driveHeadless(Object minecraft) throws ReflectiveOperationException {
        for (String event : List.of("started", "ticked", "key", "payload")) requireCount(event, 0);
        Class<?> game = minecraft.getClass();
        ClassLoader loader = game.getClassLoader();
        game.getMethod("run").invoke(minecraft);
        requireCount("started", 1);
        game.getMethod("tick").invoke(minecraft);
        requireCount("ticked", 1);
        Class<?> eventType = Class.forName(KEY_EVENT, true, loader);
        Class<?> keyboardType = Class.forName(KEYBOARD.replace('/', '.'), true, loader);
        if (eventType.getClassLoader() != loader || eventType.getModule() != game.getModule())
            throw new AssertionError("KeyEvent did not come from the real game module");
        Object event = eventType.getConstructor(int.class, int.class, int.class).newInstance(75, 0, 0);
        Object keyboard = keyboardType.getConstructor(game).newInstance(minecraft);
        var keyPress = keyboardType.getDeclaredMethod("keyPress", long.class, int.class, eventType);
        keyPress.setAccessible(true);
        keyPress.invoke(keyboard, 0L, 0, event);
        requireCount("key", 0);
        keyPress.invoke(keyboard, 0L, 1, event);
        requireCount("key", 1);
        keyPress.invoke(keyboard, 0L, 2, event);
        requireCount("key", 1);
        Class<?> networking = Class.forName("astrium.Networking", false, loader);
        if (networking != Class.forName("astrium.Networking", false, ClassLoader.getSystemClassLoader()))
            throw new AssertionError("Networking API class identity differed");
        if (!Boolean.TRUE.equals(networking.getMethod("selftest", String.class).invoke(null, "forgeprobe:loopback")))
            throw new AssertionError("Real clientbound custom-payload codec self-test failed: "
                + networking.getMethod("status").invoke(null));
        requireCount("payload", 1);
        System.out.println("FORGE_PROBE DRIVEN_HEADLESS_OK run/start=1 tick=1 key=1 payload=1");
    }

    private static void requireCount(String event, int expected) {
        int actual = Integer.parseInt(System.getProperty("forgeprobe.astrium." + event, "0"));
        if (actual != expected) throw new AssertionError(event + " callbacks: expected " + expected + ", got " + actual);
    }

    private static void checkpoint(Object minecraft) {
        try {
            Class<?> game = minecraft.getClass();
            inspectNamespaces(game);
            constructForgeMod(game.getClassLoader());
            if (DRIVE) driveHeadless(minecraft);
            else requireCount("started", 0);
            int count = OBSERVED.values().stream().mapToInt(Set::size).sum();
            if (count != Integer.getInteger("forgeprobe.expect-hooks", 0))
                throw new AssertionError("unexpected number of scoped hooks: " + count);
            System.out.println("FORGE_PROBE startup callback counter=" + System.getProperty("forgeprobe.astrium.started", "0")
                + " scoped hook site count=" + count);
            System.out.println("FORGE_PROBE PRE_WINDOW_STOP");
            System.out.flush();
            System.exit(GATE_EXIT);
        } catch (Throwable failure) {
            fail(failure);
        }
    }

    private static void fail(Throwable failure) {
        System.err.println("FORGE_PROBE FAILURE");
        if (failure instanceof InvocationTargetException e && e.getCause() != null) failure = e.getCause();
        failure.printStackTrace(System.err);
        System.err.flush();
        Runtime.getRuntime().halt(FAIL_EXIT);
    }
}
