package fixture;

import java.io.IOException;
import java.io.OutputStream;
import java.lang.instrument.ClassFileTransformer;
import java.lang.instrument.Instrumentation;
import java.lang.reflect.Modifier;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.ProtectionDomain;
import java.util.HexFormat;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.jar.JarFile;

/** Test-only mouse look isolation for the pinned official 26.4 native roaming fixture. */
public final class NativeRoamMouseAgent implements ClassFileTransformer {
    private static final String TARGET = "net/minecraft/client/MouseHandler";
    private static final String CLIENT_SHA256 =
            "14299f656b8cd21c26192296a43617c345479f7223e7e58b5383c90e3c459bb3";
    private static final String ORIGINAL_SHA256 =
            "a00adf9fd54dc9f1427596cb53b42f23e7228f062c5427df5cbb22ff740d257f";
    private static final String PATCHED_SHA256 =
            "159b1c49067f38e95c7b87a4b075907a1b9c80f04f131db97ce0ee2d89eaf9d4";
    private static final int ORIGINAL_SIZE = 19236;
    // MouseHandler.turnPlayer(D)V, bytecode 292: invokevirtual #563 LocalPlayer.turn(DD)V.
    private static final int INVOKE_OFFSET = 17047;
    private static final String APPLIED = "[native-778-input] mouse isolation applied (26.4 MouseHandler.turnPlayer)";
    private static final String REFUSED = "[native-778-input] mouse isolation refused: ";

    private final Path expectedArchive;
    private final AtomicBoolean applied = new AtomicBoolean();

    private NativeRoamMouseAgent(Path expectedArchive) {
        this.expectedArchive = expectedArchive;
    }

    public static void premain(String argument, Instrumentation instrumentation) {
        try {
            instrumentation.addTransformer(new NativeRoamMouseAgent(archivePath(argument)));
        } catch (Exception failure) {
            reportRefusal(failure);
        }
    }

    @Override
    public byte[] transform(Module module, ClassLoader loader, String name, Class<?> redefining,
                            ProtectionDomain domain, byte[] original) {
        if (!TARGET.equals(name)) return null;
        try {
            if (loader != ClassLoader.getSystemClassLoader() || redefining != null
                    || !sourcePath(domain).equals(expectedArchive)) {
                throw new IllegalArgumentException("unexpected 26.4 client class loader or archive");
            }
            verifyArchive(expectedArchive);
            byte[] patched = isolate(original);
            if (!applied.compareAndSet(false, true)) {
                throw new IllegalStateException("26.4 MouseHandler isolation was already applied");
            }
            System.out.println(APPLIED);
            return patched;
        } catch (Exception failure) {
            // The test harness requires APPLIED and rejects any refusal before driving the client.
            reportRefusal(failure);
            return null;
        }
    }

    private static void reportRefusal(Exception failure) {
        System.out.println(REFUSED + failure.toString().replace('\r', ' ').replace('\n', ' '));
    }

    private static Path archivePath(String argument) throws IOException {
        if (argument == null || argument.isEmpty()) {
            throw new IllegalArgumentException("expected the pinned 26.4 client JAR path");
        }
        Path archive = Path.of(argument).toRealPath();
        if (!Files.isRegularFile(archive)) throw new IllegalArgumentException("expected a regular client JAR file");
        return archive;
    }

    private static Path sourcePath(ProtectionDomain domain) throws Exception {
        var source = domain == null ? null : domain.getCodeSource();
        if (source == null || source.getLocation() == null) {
            throw new IllegalArgumentException("missing 26.4 client code source");
        }
        return Path.of(source.getLocation().toURI()).toRealPath();
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private static String sha256(byte[] bytes) {
        return HexFormat.of().formatHex(sha256().digest(bytes));
    }

    private static void verifyArchive(Path archive) throws IOException {
        var digest = sha256();
        try (var input = new DigestInputStream(Files.newInputStream(archive), digest)) {
            input.transferTo(OutputStream.nullOutputStream());
        }
        if (!CLIENT_SHA256.equals(HexFormat.of().formatHex(digest.digest()))) {
            throw new IllegalArgumentException("unrecognized 26.4 client JAR SHA-256");
        }
    }

    private static byte[] isolate(byte[] original) {
        if (original.length != ORIGINAL_SIZE || !ORIGINAL_SHA256.equals(sha256(original))
                || (original[INVOKE_OFFSET] & 0xff) != 0xb6
                || original[INVOKE_OFFSET + 1] != 0x02 || original[INVOKE_OFFSET + 2] != 0x33
                || (original[INVOKE_OFFSET + 3] & 0xff) != 0xb1) {
            throw new IllegalArgumentException("unrecognized 26.4 MouseHandler bytes");
        }
        byte[] changed = original.clone();
        // Drop each double (pop2) and the receiver (pop). Stack effect and offsets stay the same.
        changed[INVOKE_OFFSET] = 0x58;
        changed[INVOKE_OFFSET + 1] = 0x58;
        changed[INVOKE_OFFSET + 2] = 0x57;
        return changed;
    }

    private static Class<?> loadFrom(ClassLoader loader, String name, Path archive) throws Exception {
        Class<?> type = Class.forName(name, false, loader);
        if (type.getClassLoader() != loader || !sourcePath(type.getProtectionDomain()).equals(archive)) {
            throw new IllegalArgumentException("unexpected 26.4 client code source for " + name);
        }
        return type;
    }

    /** Run this verifier with -Xverify:all and the official classpath; it never initializes the GUI. */
    public static void main(String[] args) throws Exception {
        if (args.length != 1) throw new IllegalArgumentException("expected the pinned 26.4 client JAR path");
        Path archive = archivePath(args[0]);
        verifyArchive(archive);
        byte[] original;
        try (var jar = new JarFile(archive.toFile())) {
            var entry = jar.getJarEntry(TARGET + ".class");
            if (entry == null) throw new IllegalArgumentException("missing 26.4 MouseHandler class entry");
            try (var input = jar.getInputStream(entry)) {
                original = input.readAllBytes();
            }
        }
        byte[] changed = isolate(original);
        for (int i = 0; i < original.length; i++) {
            if ((original[i] != changed[i]) != (i >= INVOKE_OFFSET && i < INVOKE_OFFSET + 3)) {
                throw new AssertionError("unexpected patched byte at " + i);
            }
        }
        String patchedHash = sha256(changed);
        if (!PATCHED_SHA256.equals(patchedHash)) throw new AssertionError("unexpected patched SHA-256");
        byte[] wrong = original.clone();
        wrong[wrong.length - 1] ^= 1;
        try {
            isolate(wrong);
            throw new AssertionError("accepted a modified 26.4 MouseHandler class");
        } catch (IllegalArgumentException expectedRefusal) {
            // Rejected despite an unchanged size and instruction at the target offset.
        }

        ClassLoader loader = ClassLoader.getSystemClassLoader();
        var mouse = loadFrom(loader, TARGET.replace('/', '.'), archive);
        var player = loadFrom(loader, "net.minecraft.client.player.LocalPlayer", archive);
        var key = loadFrom(loader, "net.minecraft.client.KeyMapping", archive);
        var mouseTurn = mouse.getDeclaredMethod("turnPlayer", double.class);
        if (!Modifier.isPrivate(mouseTurn.getModifiers()) || mouseTurn.getReturnType() != void.class
                || player.getMethod("turn", double.class, double.class).getReturnType() != void.class
                || key.getMethod("setDown", boolean.class).getReturnType() != void.class
                || key.getMethod("isDown").getReturnType() != boolean.class) {
            throw new AssertionError("unexpected 26.4 mouse or movement input signatures");
        }
        System.out.println("[native-778-input] verified original=" + sha256(original)
                + " patched=" + patchedHash + " bytes=" + original.length);
    }
}
