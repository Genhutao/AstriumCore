package forgefixture;

import astrium.ClientMod;
import astrium.Events;
import astrium.Input;
import astrium.Networking;
import java.nio.charset.StandardCharsets;

/** Separate Astrium addon, never placed in Forge's mods directory. */
public final class AstriumFixture implements ClientMod {
    @Override
    public void onInitializeClient() {
        System.setProperty("forgeprobe.astrium.initialized", "true");
        System.out.println("ASTRIUM_FIXTURE initialized loader=" + getClass().getClassLoader());
        Events.onClientStart(() -> record("started"));
        Events.onClientTick(() -> record("ticked"));
        Input.registerKeyBinding("forge-probe-key", 75, () -> record("key"));
        if (Boolean.getBoolean("forgeprobe.drive")) {
            String status = Networking.status();
            if (!status.equals("ready=false waiting for Minecraft startup")) {
                throw new IllegalStateException("Expected named game reflection to be deferred: " + status);
            }
            Networking.registerReceiver("forgeprobe:loopback", bytes -> {
                if (!"ASTRIUM-SELF".equals(new String(bytes, StandardCharsets.US_ASCII))) {
                    throw new AssertionError("Unexpected local codec payload");
                }
                record("payload");
            });
        }
    }

    private static void record(String event) {
        if (Thread.currentThread().getContextClassLoader() != AstriumFixture.class.getClassLoader())
            throw new AssertionError("Astrium callback has wrong addon context loader");
        String key = "forgeprobe.astrium." + event;
        System.setProperty(key, Integer.toString(Integer.parseInt(System.getProperty(key, "0")) + 1));
        System.out.println("ASTRIUM_FIXTURE callback " + event);
    }
}
