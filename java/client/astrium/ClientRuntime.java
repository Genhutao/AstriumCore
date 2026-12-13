package astrium;

import java.io.File;
import java.net.URISyntaxException;
import java.net.URL;
import java.nio.file.Paths;

/** Keeps Minecraft reflection on the loader that actually defines the game. */
final class ClientRuntime {
    private static final String KNOT = "net.fabricmc.loader.impl.launch.knot.";
    private static final String SYSTEM_LIBRARIES = "fabric.systemLibraries";
    private static final ClassLoader HOST = AstriumAgent.class.getClassLoader();

    enum Names { OBFUSCATED, INTERMEDIARY, MOJANG }
    private enum Launch { VANILLA, FABRIC, FORGE, NEOFORGE }

    private static volatile Launch launch = Launch.VANILLA;
    private static volatile Binding game;
    private static volatile boolean started;

    private static final class Binding {
        final ClassLoader loader;
        final Names names;

        Binding(ClassLoader loader, Names names) {
            this.loader = loader;
            this.names = names;
        }
    }

    private ClientRuntime() {
    }

    static void prepare(ClientVersion version) {
        if (version != ClientVersion.V1_21_11) {
            return;
        }
        if (HOST.getResource(KNOT.replace('.', '/') + "KnotClient.class") != null
                && HOST.getResource("mappings/mappings.tiny") != null) {
            launch = Launch.FABRIC;
            exposeToKnot();
        } else if (HOST.getResource("net/minecraftforge/bootstrap/ForgeBootstrap.class") != null) {
            launch = Launch.FORGE;
        } else if (HOST.getResource("net/neoforged/fml/startup/Client.class") != null) {
            launch = Launch.NEOFORGE;
        }
    }

    private static void exposeToKnot() {
        // Let Knot delegate to premain's copy of the hooks and addon registries.
        URL codeSource = AstriumAgent.class.getProtectionDomain().getCodeSource().getLocation();
        try {
            String path = Paths.get(codeSource.toURI()).toString();
            if (path.contains(File.pathSeparator)) {
                throw new IllegalStateException("Astrium agent path contains a Fabric library separator: " + path);
            }
            String configured = System.getProperty(SYSTEM_LIBRARIES, "");
            for (String entry : configured.split(File.pathSeparator)) {
                if (entry.equals(path)) {
                    return;
                }
            }
            System.setProperty(SYSTEM_LIBRARIES, configured.isEmpty() ? path : configured + File.pathSeparator + path);
        } catch (URISyntaxException e) {
            throw new IllegalStateException("Cannot expose Astrium agent to Fabric Loader", e);
        }
    }

    static boolean usesManagedLoader() {
        return launch != Launch.VANILLA;
    }

    static Names namesFor(ClassLoader loader, boolean intermediaryTarget) {
        if (launch == Launch.VANILLA) {
            return Names.OBFUSCATED;
        }
        if (loader == null) {
            return null;
        }
        String type = loader.getClass().getName();
        switch (launch) {
            case FABRIC:
                if (type.equals(KNOT + "KnotClassLoader") || type.equals(KNOT + "KnotCompatibilityClassLoader")) {
                    return intermediaryTarget ? Names.INTERMEDIARY : Names.OBFUSCATED;
                }
                break;
            case FORGE:
                if (type.equals("cpw.mods.modlauncher.TransformingClassLoader")) {
                    return Names.MOJANG;
                }
                break;
            case NEOFORGE:
                if (type.equals("net.neoforged.fml.classloading.transformation.TransformingClassLoader")) {
                    return Names.MOJANG;
                }
                break;
            default:
                break;
        }
        return null;
    }

    static synchronized boolean bindGame(ClassLoader loader, Names names) {
        if (game == null) {
            game = new Binding(loader, names);
        }
        return game.loader == loader && game.names == names;
    }

    static synchronized boolean onGameStart() {
        if (game == null || started) {
            return false;
        }
        started = true;
        return true;
    }

    static boolean gameReflectionReady() {
        return !usesManagedLoader() || started;
    }

    private static String mapped(Names names, String obfuscated, String intermediary, String mojang) {
        switch (names) {
            case INTERMEDIARY: return intermediary;
            case MOJANG: return mojang;
            default: return obfuscated;
        }
    }

    static String mapped(String obfuscated, String intermediary, String mojang) {
        Binding binding = game;
        return mapped(binding == null ? Names.OBFUSCATED : binding.names, obfuscated, intermediary, mojang);
    }

    static Class<?> gameClass(String obfuscated, String intermediary, String mojang) throws ClassNotFoundException {
        Binding binding = game;
        if (binding != null) {
            return Class.forName(mapped(binding.names, obfuscated, intermediary, mojang), true, binding.loader);
        }
        if (usesManagedLoader()) {
            throw new IllegalStateException(launch + " game classes are unavailable before its transforming loader runs");
        }
        return Class.forName(obfuscated, true, HOST);
    }
}
