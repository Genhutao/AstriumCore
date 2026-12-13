package astrium;

import java.io.InputStream;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.jar.JarFile;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

/** Verifies each pinned class using audit metadata and without initializing Minecraft. */
public final class ArchiveHooks {
    public static void main(String[] args) throws Exception {
        Path references = Paths.get(args[0]);
        List<String> audit = Files.readAllLines(Paths.get(args[1]));
        Set<ClientVersion> verified = new HashSet<>();
        for (String line : audit) {
            String[] row = line.split("\t");
            String versionId = row[0];
            Path client = references.resolve(versionId).resolve("client.jar");
            try (URLClassLoader loader = new URLClassLoader(new URL[] {client.toUri().toURL()}, null);
                 JarFile archive = new JarFile(client.toFile());
                 InputStream bytes = archive.getInputStream(archive.getJarEntry(row[1] + ".class"))) {
                ClientVersion version = ClientVersion.select(loader);
                check(version.id().equals(versionId) && verified.add(version), "wrong or repeated selection: " + line);
                boolean full = version == ClientVersion.V1_21_11;
                Set<ClientVersion.Feature> features = full ? EnumSet.allOf(ClientVersion.Feature.class)
                        : EnumSet.of(ClientVersion.Feature.CLIENT_START, ClientVersion.Feature.CLIENT_TICK);
                check(version.features().equals(features), versionId + " capability regression");
                check(AstriumTransformer.targetCount() == (full ? 11 : 2), versionId + " wrong number of hooks");
                byte[] original = bytes.readAllBytes();
                HookSites originalSites = new HookSites(original, row);
                check(originalSites.startCalls.isEmpty() && originalSites.tickCalls.isEmpty(), versionId + " prepatched input");
                byte[] patched = new AstriumTransformer().transform(loader, row[1], null, null, original);
                check(patched != null, versionId + " was not transformed");
                HookSites newSites = new HookSites(patched, row);
                check(newSites.tickCalls.equals(List.of(0)), versionId + " tick hook not at method entry");
                if (row[4].equals("ENTRY")) {
                    check(newSites.startCalls.equals(List.of(0)), versionId + " startup hook not at method entry");
                } else {
                    check(row[4].equals("NORMAL_RETURN"), versionId + " unsupported audit placement");
                    List<Integer> returnsAfterHooks = newSites.startCalls.stream().map(offset -> offset + 3).toList();
                    check(!returnsAfterHooks.isEmpty() && newSites.returns.equals(returnsAfterHooks)
                            && newSites.returns.size() == originalSites.returns.size(),
                            versionId + " startup hooks must precede every normal return");
                }
                System.out.println("PASS " + versionId + " " + row[1] + "." + row[2] + " " + row[4]
                        + ", " + row[3] + " ENTRY");
            }
        }
        check(verified.size() == ClientVersion.values().length - 1, "audit does not cover the supported profiles");
        System.out.println("PASS " + verified.size() + " pinned official releases");
    }

    private static final class HookSites {
        final List<Integer> startCalls = new ArrayList<>();
        final List<Integer> tickCalls = new ArrayList<>();
        final List<Integer> returns = new ArrayList<>();
        int offset;

        HookSites(byte[] bytes, String[] row) {
            new ClassReader(bytes) {
                @Override
                protected void readBytecodeInstructionOffset(int bytecodeOffset) {
                    offset = bytecodeOffset;
                }
            }.accept(new ClassVisitor(Opcodes.ASM9) {
                @Override
                public MethodVisitor visitMethod(int access, String name, String desc, String signature, String[] exceptions) {
                    boolean start = name.equals(row[2]) && desc.equals("()V");
                    boolean tick = name.equals(row[3]) && desc.equals("()V");
                    return new MethodVisitor(Opcodes.ASM9) {
                        @Override
                        public void visitInsn(int opcode) {
                            if (start && opcode == Opcodes.RETURN) {
                                returns.add(offset);
                            }
                        }

                        @Override
                        public void visitMethodInsn(int opcode, String owner, String method, String descriptor,
                                                    boolean isInterface) {
                            if (!owner.equals("astrium/AstriumHook")) {
                                return;
                            }
                            if (method.equals("onClientStart")) {
                                check(start && opcode == Opcodes.INVOKESTATIC && descriptor.equals("()V"),
                                        row[0] + " startup hook in wrong method");
                                startCalls.add(offset);
                            } else if (method.equals("onClientTick")) {
                                check(tick && opcode == Opcodes.INVOKESTATIC && descriptor.equals("()V"),
                                        row[0] + " tick hook in wrong method");
                                tickCalls.add(offset);
                            }
                        }
                    };
                }
            }, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
        }
    }

    private static void check(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
