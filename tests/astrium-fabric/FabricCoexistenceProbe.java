import java.net.URL;
import java.nio.file.Path;
import java.util.Collections;

import net.fabricmc.api.EnvType;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.loader.impl.launch.knot.Knot;

/** Runs Fabric initialization and defines game classes without invoking the Minecraft main method. */
public final class FabricCoexistenceProbe {
    public static void main(String[] args) throws Exception {
        ClassLoader system = ClassLoader.getSystemClassLoader();
        var asm = Collections.list(system.getResources("org/objectweb/asm/ClassReader.class"));
        require(asm.size() == 1 && asm.getFirst().toString().contains("asm-9.9.jar!/"),
                "Fabric must own the only ASM on the public classpath: " + asm);
        Class<?> hook = Class.forName("astrium.AstriumHook", false, system);
        String librarySetting = System.getProperty("fabric.systemLibraries");
        String agentPath = Path.of(source(hook).toURI()).toString();
        require(librarySetting.contains("asm-9.9.jar;") && librarySetting.endsWith(";" + agentPath),
                "Astrium must preserve Fabric's preconfigured system libraries: " + librarySetting);
        System.out.println("[coexistence] public ASM=" + asm.getFirst());

        Knot knot = new Knot(EnvType.CLIENT);
        ClassLoader game = knot.init(args);
        FabricLoader fabric = FabricLoader.getInstance();
        require("intermediary".equals(fabric.getMappingResolver().getCurrentRuntimeNamespace()), "expected intermediary");
        require(fabric.isModLoaded("coexistence_prelaunch") && Boolean.getBoolean("coexistence.fabric.prelaunch"),
                "Fabric fixture did not run preLaunch");
        for (String className : new String[]{knot.getEntrypoint(), "net.minecraft.class_310", "net.minecraft.class_329",
                "net.minecraft.class_437", "net.minecraft.class_634", "net.minecraft.class_8673", "net.minecraft.class_309"}) {
            Class<?> type = Class.forName(className, false, game);
            require(type.getClassLoader() == game, "expected Knot-defined class: " + className);
        }
        require(hook == game.loadClass("astrium.AstriumHook")
                && system.loadClass("astrium.Events") == game.loadClass("astrium.Events"),
                "Knot and premain must share AstriumHook and Events");

        // Call the same hooks as the modified methods without running a client loop or server.
        hook.getMethod("onClientStart").invoke(null);
        hook.getMethod("onClientTick").invoke(null);
        Object connection = new Object();
        hook.getMethod("onLogin", Object.class, Object.class).invoke(null, new Object(), connection);
        hook.getMethod("onDisconnect", Object.class, Object.class).invoke(null, connection, null);

        Class<?> keyType = Class.forName("net.minecraft.class_11908", false, game);
        var constructor = keyType.getDeclaredConstructor(int.class, int.class, int.class);
        constructor.setAccessible(true);
        hook.getMethod("onKeyPress", int.class, Object.class).invoke(null, 1, constructor.newInstance(75, 0, 0));
        require(Boolean.getBoolean("coexistence.fabric.keyMixin"), "Fabric mixin did not run on the Knot key event");
        Class<?> networking = game.loadClass("astrium.Networking");
        require(Boolean.TRUE.equals(networking.getMethod("selftest", String.class).invoke(null, "coexistence:fixture")),
                "Astrium codec roundtrip did not dispatch");
        for (String event : new String[]{"start", "tick", "join", "disconnect", "key", "payload"}) {
            require(Boolean.getBoolean("coexistence.astrium." + event), "Astrium fixture missed " + event);
        }
        System.out.println("[coexistence] Fabric preLaunch and Mixin ran, Astrium callbacks and packet codec passed");
    }

    private static URL source(Class<?> type) {
        return type.getProtectionDomain().getCodeSource().getLocation();
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
