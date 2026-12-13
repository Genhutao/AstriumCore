package astrium;

import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Paths;

/** Invalid version settings fail before any transformer is installed. */
public final class VersionSelection {
    public static void main(String[] args) throws Exception {
        String property = "astrium.minecraft.version";
        URL client = Paths.get(args[0]).toUri().toURL();
        try (URLClassLoader empty = new URLClassLoader(new URL[0], null);
             URLClassLoader vanilla = new URLClassLoader(new URL[] {client}, null)) {
            reject(empty, "Could not identify");
            System.setProperty(property, "1.12.1");
            reject(vanilla, "Unsupported Minecraft client version '1.12.1'");
            System.setProperty(property, "1.21.11");
            reject(vanilla, "Minecraft client JAR is 1.12.2");
        }
        System.out.println("PASS unknown and conflicting Minecraft client versions rejected");
    }

    private static void reject(ClassLoader loader, String reason) {
        try {
            ClientVersion.select(loader);
            throw new AssertionError("expected version rejection: " + reason);
        } catch (IllegalArgumentException expected) {
            if (!expected.getMessage().contains(reason)) {
                throw expected;
            }
        }
    }
}
