package coexistence.neoforge.fixture;

import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.common.Mod;
import net.neoforged.fml.event.lifecycle.FMLConstructModEvent;
import net.neoforged.fml.loading.FMLEnvironment;

/** Discovered from the isolated game's mods directory, not on the launcher classpath. */
@Mod(value = "astrium_neoforge_fixture", dist = Dist.CLIENT)
public final class NeoForgeFixture {
    private static final String[] GAME_CLASSES = {
            "net.minecraft.client.Minecraft", "net.minecraft.client.KeyboardHandler",
            "net.minecraft.client.gui.Gui", "net.minecraft.client.gui.screens.Screen",
            "net.minecraft.client.multiplayer.ClientPacketListener",
            "net.minecraft.client.multiplayer.ClientCommonPacketListenerImpl"
    };

    public NeoForgeFixture(IEventBus bus) {
        if (!FMLEnvironment.isProduction()) {
            throw new AssertionError("expected the actual NeoForge production client");
        }
        System.out.println("[neo-fixture] constructor production=true " + identity(getClass()));
        bus.addListener(this::constructed);
    }

    private void constructed(FMLConstructModEvent event) {
        System.out.println("[neo-fixture] FMLConstructModEvent " + identity(event.getClass()));
        try {
            ClassLoader fixture = getClass().getClassLoader();
            for (String name : GAME_CLASSES) {
                // Definition and verification only. Do not initialize/construct a client or call its methods.
                Class<?> gameClass = Class.forName(name, false, fixture);
                System.out.println("[neo-fixture] game " + name + " " + identity(gameClass));
                if (gameClass.getClassLoader() == ClassLoader.getSystemClassLoader()
                        || !gameClass.getClassLoader().getClass().getName().contains("TransformingClassLoader")) {
                    throw new AssertionError("target wasn't defined through the production transformer: " + gameClass);
                }
            }
            if (Boolean.getBoolean("astrium.neoforge.audit.agent")) {
                ClassLoader game = Class.forName(GAME_CLASSES[0], false, fixture).getClassLoader();
                for (String name : new String[]{"astrium.ClientMod", "astrium.Events", "astrium.AstriumHook"}) {
                    Class<?> system = Class.forName(name, false, ClassLoader.getSystemClassLoader());
                    try {
                        Class<?> seen = Class.forName(name, false, game);
                        System.out.println("[neo-fixture] Astrium identity " + name + " same=" + (seen == system)
                                + " readable=" + Class.forName(GAME_CLASSES[0], false, fixture).getModule().canRead(seen.getModule())
                                + " gameView=" + identity(seen) + " systemView=" + identity(system));
                    } catch (LinkageError | ClassNotFoundException failure) {
                        System.out.println("[neo-fixture] Astrium identity " + name + " failure=" + failure
                                + " systemView=" + identity(system));
                    }
                }
            }
            System.out.println("[neo-fixture] verified six production target classes without initialization");
        } catch (LinkageError | ReflectiveOperationException | AssertionError failure) {
            System.err.println("[neo-fixture] target verification failed: " + failure);
            failure.printStackTrace(System.err);
            throw new IllegalStateException("target verification failed", failure);
        }
    }

    private static String identity(Class<?> type) {
        return "loader=" + type.getClassLoader().getClass().getName() + " module=" + type.getModule().getName()
                + " origin=" + type.getProtectionDomain().getCodeSource().getLocation();
    }
}
