package astrium;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.jar.JarFile;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

/** Loads and verifies the official transformed class without initializing Minecraft. */
public final class OfficialClient {
    private static final String MINECRAFT = "net/minecraft/client/Minecraft";

    public static void main(String[] args) throws Exception {
        String version = args[0];
        check(ClientVersion.current().id().equals(version), "official client version not detected: " + version);
        check(ClientVersion.current().features().equals(EnumSet.of(ClientVersion.Feature.CLIENT_START,
                ClientVersion.Feature.CLIENT_TICK)), "unexpected " + version + " capability set");
        if (args.length == 3) {
            Class<?> minecraft = Class.forName(MINECRAFT.replace('/', '.'), false, OfficialClient.class.getClassLoader());
            check(minecraft.getDeclaredMethod("run").getReturnType() == void.class, "run signature changed");
            check(minecraft.getDeclaredMethod("tick").getReturnType() == void.class, "tick signature changed");
            check(AstriumTransformer.patchedCount() == 1, "JVM did not load the transformed client class");
            System.out.println("PASS official " + version + " JVM class verification");
        }

        byte[] original;
        try (JarFile jar = new JarFile(args[1])) {
            original = readClass(jar, MINECRAFT);
            List<String> mainCalls = minecraftCalls(readClass(jar, "net/minecraft/client/main/Main"), "main([Ljava/lang/String;)V");
            mainCalls.removeIf(call -> !call.startsWith("<init>(") && !call.equals("run()V"));
            check(mainCalls.equals(List.of("<init>(Lnet/minecraft/client/main/GameConfig;)V", "run()V")),
                    "launcher Minecraft construction and run order changed: " + mainCalls);
        }
        check(minecraftCalls(original, "run()V").contains("runTick(Z)V"), "run does not call runTick");
        check(minecraftCalls(original, "runTick(Z)V").contains("tick()V"), "runTick does not call tick");
        check(hooks(original).isEmpty(), "original class already contains hooks");
        AstriumTransformer transformer = new AstriumTransformer();
        check(transformer.transform(null, "bib", null, null, original) == null, "legacy targets enabled");
        check(transformer.transform(null, "gfj", null, null, original) == null, "1.21.11 targets enabled");
        byte[] patched = transformer.transform(null, MINECRAFT, null, null, original);
        check(patched != null && hooks(patched).equals(Map.of("run()V", "onClientStart", "tick()V", "onClientTick")),
                "unexpected lifecycle hooks in transformed class");
        System.out.println("PASS official " + version + " lifecycle call graph and injected hooks");
    }

    private static byte[] readClass(JarFile jar, String name) throws java.io.IOException {
        try (InputStream in = jar.getInputStream(jar.getJarEntry(name + ".class"))) {
            return in.readAllBytes();
        }
    }

    private static List<String> minecraftCalls(byte[] bytes, String caller) {
        List<String> calls = new ArrayList<>();
        new ClassReader(bytes).accept(new ClassVisitor(Opcodes.ASM9) {
            @Override
            public MethodVisitor visitMethod(int access, String name, String desc, String signature, String[] exceptions) {
                if (!(name + desc).equals(caller)) {
                    return null;
                }
                return new MethodVisitor(Opcodes.ASM9) {
                    @Override
                    public void visitMethodInsn(int opcode, String owner, String method, String descriptor,
                                                boolean isInterface) {
                        if (owner.equals(MINECRAFT) && opcode != Opcodes.INVOKESTATIC) {
                            calls.add(method + descriptor);
                        }
                    }
                };
            }
        }, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
        return calls;
    }

    private static Map<String, String> hooks(byte[] bytes) {
        Map<String, String> sites = new HashMap<>();
        new ClassReader(bytes).accept(new ClassVisitor(Opcodes.ASM9) {
            @Override
            public MethodVisitor visitMethod(int access, String name, String desc, String signature, String[] exceptions) {
                return new MethodVisitor(Opcodes.ASM9) {
                    private boolean receiverLoaded;

                    @Override
                    public void visitVarInsn(int opcode, int slot) {
                        if (opcode == Opcodes.ALOAD && slot == 0) {
                            receiverLoaded = true;
                        }
                    }

                    @Override
                    public void visitMethodInsn(int opcode, String owner, String method, String descriptor,
                                                boolean isInterface) {
                        if (owner.equals("astrium/AstriumHook")) {
                            check(!receiverLoaded && opcode == Opcodes.INVOKESTATIC && "()V".equals(descriptor),
                                    "lifecycle hook must precede the first receiver load");
                            check(sites.put(name + desc, method) == null, "duplicate hook in " + name);
                        }
                    }
                };
            }
        }, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
        return sites;
    }

    static void check(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
