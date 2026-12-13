package astrium;

import java.io.IOException;
import java.lang.instrument.Instrumentation;
import java.nio.file.Path;
import java.nio.file.Paths;

/** Installs client hooks and starts the configured mods or the bundled example. */
public final class AstriumAgent {

    public static void premain(String args, Instrumentation inst) {
        ClientVersion version = ClientVersion.select(AstriumAgent.class.getClassLoader());
        ClientRuntime.prepare(version);
        System.out.println("[astrium-agent] premain called for Minecraft " + version.id()
                + ", installing AstriumTransformer (" + AstriumTransformer.targetCount() + " wired targets)");
        System.out.println("[astrium-agent] available features " + version.features());
        inst.addTransformer(new AstriumTransformer(), true);
        String modsDirectory = System.getProperty("astrium.mods.dir");
        if (modsDirectory != null && !modsDirectory.codePoints().allMatch(Character::isWhitespace)) {
            try {
                startMods(Paths.get(modsDirectory));
            } catch (IOException | RuntimeException e) {
                throw new IllegalStateException("[astrium-mod] startup failed: " + e.getMessage(), e);
            }
            return;
        }
        String mode = System.getProperty("astrium.example", "on");
        if ("off".equalsIgnoreCase(mode)) {
            System.out.println("[astrium-agent] example mod disabled (-Dastrium.example=off)");
            return;
        }
        try {
            astrium.example.ExampleMod.install();
            System.out.println("[astrium-agent] example mod installed for Minecraft " + version.id());
        } catch (Throwable t) {
            System.err.println("[astrium-agent] example mod install failed (isolated): " + t);
            t.printStackTrace();
        }
    }

    private static void startMods(Path directory) throws IOException {
        ModLoader loader = ModLoader.start(directory);
        try {
            Runtime.getRuntime().addShutdownHook(new Thread(() -> {
                try {
                    loader.close();
                } catch (IOException e) {
                    System.err.println("[astrium-mod] shutdown cleanup failed: " + e);
                    e.printStackTrace(System.err);
                }
            }, "astrium-mod-cleanup"));
        } catch (RuntimeException | Error failure) {
            try {
                loader.close();
            } catch (IOException cleanup) {
                failure.addSuppressed(cleanup);
            }
            throw failure;
        }
    }
}
