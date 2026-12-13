package coexistence.neoforge.astrium;

import astrium.ClientMod;
import astrium.Events;
import astrium.Input;
import astrium.Networking;
import java.nio.charset.StandardCharsets;

/** An independent addon loaded only via Astrium's descriptor and loader. */
public final class AstriumFixture implements ClientMod {
    @Override
    public void onInitializeClient() {
        ClassLoader own = getClass().getClassLoader();
        if (ClientMod.class.getClassLoader() != ClassLoader.getSystemClassLoader()
                || Events.class.getClassLoader() != ClientMod.class.getClassLoader()
                || own == ClientMod.class.getClassLoader()) {
            throw new AssertionError("Astrium addon/API class identity did not match");
        }
        System.out.println("[astrium-fixture] initialized loader=" + own.getClass().getName()
                + " apiLoader=" + ClientMod.class.getClassLoader().getClass().getName());
        Events.onClientStart(() -> record("onClientStart"));
        Events.onClientTick(() -> record("onClientTick"));
        if (Boolean.getBoolean("astrium.neoforge.audit.driven")) {
            Input.registerKeyBinding("neo-audit", 75, () -> record("key"));
            Networking.registerReceiver("neo_audit:fixture", data -> {
                if (!"ASTRIUM-SELF".equals(new String(data, StandardCharsets.US_ASCII))) {
                    throw new AssertionError("unexpected decoded payload");
                }
                record("payload");
            });
        }
    }

    private static void record(String event) {
        if (Thread.currentThread().getContextClassLoader() != AstriumFixture.class.getClassLoader()) {
            throw new AssertionError("callback did not use Astrium addon context loader");
        }
        System.out.println("[astrium-fixture] " + event);
    }
}
