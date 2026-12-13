package astrium.bench;

import java.lang.instrument.ClassFileTransformer;
import java.lang.instrument.Instrumentation;
import java.lang.reflect.Modifier;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.ProtectionDomain;
import java.util.HexFormat;

/** Only for the pinned Mojang 1.21.11 client used in the paired PLAY diagnostic. */
public final class ClientMouseIsolationAgent {
    private static final String TARGET = "gfk";
    private static final String ORIGINAL_SHA256 =
            "393fee555cfcdaed1791d8fb346a67fe620ea0c41ca96e56008af18fd83f8d39";
    private static final int ORIGINAL_SIZE = 14206;
    // MouseHandler.turnPlayer(double): at bytecode 292, invokevirtual hnh.b:(DD)V.
    private static final int INVOKE_OFFSET = 11113;
    private static final String APPLIED = "[play-mouse-isolation] applied Minecraft 1.21.11 gfk.a(D)V";
    private static final String REFUSED = "[play-mouse-isolation] refused: ";

    private ClientMouseIsolationAgent() {}

    public static void premain(String argument, Instrumentation instrumentation) throws Exception {
        if (argument == null || argument.isEmpty()) {
            throw new IllegalArgumentException("expected the pinned official client path as an agent argument");
        }
        Path clientJar = Path.of(argument).toRealPath();
        if (!Files.isRegularFile(clientJar)) {
            throw new IllegalArgumentException("expected an official client JAR file");
        }
        ClassLoader expectedLoader = ClassLoader.getSystemClassLoader();
        instrumentation.addTransformer(new ClassFileTransformer() {
            @Override
            public byte[] transform(ClassLoader loader, String name, Class<?> redefining,
                                    ProtectionDomain domain, byte[] original) {
                if (!TARGET.equals(name)) return null;
                try {
                    if (loader != expectedLoader || redefining != null || !sourcePath(domain).equals(clientJar)) {
                        throw new IllegalArgumentException("unexpected official client class loader or archive");
                    }
                    byte[] changed = isolate(original);
                    System.out.println(APPLIED);
                    return changed;
                } catch (Exception failure) {
                    // The harness requires APPLIED and rejects this marker before sending any input.
                    System.err.println(REFUSED + failure);
                    return null;
                }
            }
        });
    }

    private static Path sourcePath(ProtectionDomain domain) throws Exception {
        if (domain == null || domain.getCodeSource() == null || domain.getCodeSource().getLocation() == null) {
            throw new IllegalArgumentException("missing official client code source");
        }
        return Path.of(domain.getCodeSource().getLocation().toURI()).toRealPath();
    }

    private static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    static byte[] isolate(byte[] original) {
        if (original.length != ORIGINAL_SIZE || !ORIGINAL_SHA256.equals(sha256(original))
                || (original[INVOKE_OFFSET] & 0xff) != 0xb6
                || original[INVOKE_OFFSET + 1] != 0x02 || original[INVOKE_OFFSET + 2] != 0x22
                || (original[INVOKE_OFFSET + 3] & 0xff) != 0xb1) {
            throw new IllegalArgumentException("unrecognized 1.21.11 MouseHandler bytes");
        }
        byte[] changed = original.clone();
        // No call: pop both category-2 doubles, then pop the LocalPlayer receiver.
        // Length and net stack change match the original invocation; offsets and frames stay intact.
        changed[INVOKE_OFFSET] = 0x58;
        changed[INVOKE_OFFSET + 1] = 0x58;
        changed[INVOKE_OFFSET + 2] = 0x57;
        return changed;
    }

    /** Verifier entry point. It loads the real classes without initializing Minecraft or GLFW. */
    public static void main(String[] args) throws Exception {
        if (args.length != 1) throw new IllegalArgumentException("expected the pinned official client path");
        Path expected = Path.of(args[0]).toRealPath();
        byte[] original;
        try (var archive = new java.util.jar.JarFile(expected.toFile())) {
            try (var entry = archive.getInputStream(archive.getJarEntry(TARGET + ".class"))) {
                original = entry.readAllBytes();
            }
        }
        byte[] replacement = isolate(original);
        for (int i = 0; i < original.length; ++i) {
            if ((original[i] != replacement[i]) != (i >= INVOKE_OFFSET && i < INVOKE_OFFSET + 3)) {
                throw new AssertionError("unexpected patched byte at " + i);
            }
        }
        byte[] wrong = original.clone();
        wrong[wrong.length - 1] ^= 1;
        try {
            isolate(wrong);
            throw new AssertionError("accepted modified source class");
        } catch (IllegalArgumentException expectedRefusal) {
            // A different class digest cannot silently receive the patch.
        }
        ClassLoader loader = ClassLoader.getSystemClassLoader();
        Class<?> mouse = Class.forName(TARGET, false, loader);
        Class<?> player = Class.forName("hnh", false, loader);
        var mouseTurn = mouse.getDeclaredMethod("a", double.class);
        var scriptedTurn = player.getMethod("b", double.class, double.class);
        if (!sourcePath(mouse.getProtectionDomain()).equals(expected)
                || !sourcePath(player.getProtectionDomain()).equals(expected)
                || !Modifier.isPrivate(mouseTurn.getModifiers()) || mouseTurn.getReturnType() != void.class
                || scriptedTurn.getReturnType() != void.class
                || player.getMethod("v", float.class).getReturnType() != void.class
                || player.getMethod("w", float.class).getReturnType() != void.class) {
            throw new AssertionError("unexpected mouse or direct fixture control methods");
        }
        System.out.println("[play-mouse-isolation] verified original=" + sha256(original)
                + " patched=" + sha256(replacement) + " bytes=" + original.length);
    }
}
