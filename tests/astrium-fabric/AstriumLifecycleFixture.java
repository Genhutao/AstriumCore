package coexistence;

import astrium.ClientMod;
import astrium.Events;
import astrium.Input;
import astrium.Networking;

import java.nio.charset.StandardCharsets;

/** A local addon that records callbacks without touching game or display state. */
public final class AstriumLifecycleFixture implements ClientMod {
    @Override
    public void onInitializeClient() {
        System.out.println("[fixture] Astrium addon initialized by " + getClass().getClassLoader());
        Events.onClientStart(() -> record("start"));
        Events.onClientTick(() -> record("tick"));
        Events.onJoin(() -> record("join"));
        Events.onDisconnect(() -> record("disconnect"));
        Input.registerKeyBinding("coexistence-key", 75, () -> record("key"));
        if (!Networking.status().equals("ready=false waiting for Minecraft startup")) {
            throw new IllegalStateException("Premain must defer Fabric networking until Minecraft startup");
        }
        Networking.registerReceiver("coexistence:fixture", data -> {
            if (!new String(data, StandardCharsets.US_ASCII).equals("ASTRIUM-SELF")) {
                throw new IllegalArgumentException("Unexpected codec roundtrip payload");
            }
            record("payload");
        });
    }

    private static void record(String event) {
        if (Thread.currentThread().getContextClassLoader() != AstriumLifecycleFixture.class.getClassLoader()) {
            throw new IllegalStateException("Astrium callback did not restore the addon context loader");
        }
        System.setProperty("coexistence.astrium." + event, "true");
        System.out.println("[fixture] Astrium addon received " + event);
    }
}
