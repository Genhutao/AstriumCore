package astrium;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.util.HashMap;
import java.util.Map;
import java.util.jar.JarFile;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

/** Verifies and loads the pinned Minecraft class without running its static initializer. */
public final class LegacyArchive {
    public static void main(String[] args) throws Exception {
        check(ClientVersion.current() == ClientVersion.V1_12_2, "pinned legacy archive was not detected");
        byte[] original;
        try (JarFile jar = new JarFile(args[0]); InputStream in = jar.getInputStream(jar.getJarEntry("bib.class"))) {
            ByteArrayOutputStream contents = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            for (int n; (n = in.read(buf)) != -1;) {
                contents.write(buf, 0, n);
            }
            original = contents.toByteArray();
        }
        check(hooks(new ClassReader(original)).isEmpty(), "original archive already contains hooks");
        AstriumTransformer transformer = new AstriumTransformer();
        check(transformer.transform(null, "gfj", null, null, original) == null, "legacy selected modern targets");
        byte[] patched = transformer.transform(null, "bib", null, null, original);
        check(patched != null, "official class did not transform");
        Map<String, String> sites = hooks(new ClassReader(patched));
        check(sites.size() == 2 && "aq()V".equals(sites.get("onClientStart"))
                && "t()V".equals(sites.get("onClientTick")), "unexpected hook sites: " + sites);
        Class<?> live = Class.forName("bib", false, LegacyArchive.class.getClassLoader());
        check(live.getDeclaredMethod("aq").getReturnType() == void.class, "missing verified init method");
        check(live.getDeclaredMethod("t").getReturnType() == void.class, "missing verified tick method");
        System.out.println("PASS official 1.12.2 hook sites and JVM class verification");
    }

    private static Map<String, String> hooks(ClassReader reader) {
        Map<String, String> sites = new HashMap<>();
        reader.accept(new ClassVisitor(Opcodes.ASM9) {
            @Override
            public MethodVisitor visitMethod(int access, String name, String desc, String sig, String[] exceptions) {
                return new MethodVisitor(Opcodes.ASM9) {
                    private int instructions;
                    private boolean pendingReturn;

                    @Override
                    public void visitVarInsn(int opcode, int slot) {
                        instructions++;
                    }

                    @Override
                    public void visitMethodInsn(int opcode, String owner, String method, String descriptor,
                                                boolean isInterface) {
                        if (owner.equals("astrium/AstriumHook")) {
                            check(sites.put(method, name + desc) == null, "duplicate hook " + method);
                            if (method.equals("onClientStart")) {
                                pendingReturn = true;
                            } else if (method.equals("onClientTick")) {
                                check(instructions == 0, "tick hook must run at method entry");
                            }
                        }
                        instructions++;
                    }

                    @Override
                    public void visitInsn(int opcode) {
                        if (pendingReturn) {
                            check(opcode == Opcodes.RETURN, "startup hook must precede a normal return");
                            pendingReturn = false;
                        }
                        instructions++;
                    }

                    @Override
                    public void visitEnd() {
                        check(!pendingReturn, "startup hook did not reach a return");
                    }
                };
            }
        }, 0);
        return sites;
    }

    static void check(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
