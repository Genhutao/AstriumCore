package fixture;

import astrium.ClientMod;
import astrium.ClientVersion;
import astrium.Events;
import astrium.Input;
import astrium.Networking;
import java.util.EnumSet;

public final class LegacyAddon implements ClientMod {
    @Override
    public void onInitializeClient() {
        ClientVersion version = ClientVersion.current();
        if (!version.features().equals(EnumSet.of(ClientVersion.Feature.CLIENT_START, ClientVersion.Feature.CLIENT_TICK))) {
            throw new AssertionError("unexpected legacy capabilities: " + version.features());
        }
        Events.onJoin(LegacyAddon::unsupported);
        Events.onDisconnect(LegacyAddon::unsupported);
        Input.registerKeyBinding("unavailable", 75, LegacyAddon::unsupported);
        Networking.registerReceiver("astrium:probe", data -> unsupported());
        if (Input.bindingCount() != 0 || Networking.sendToServerChecked("astrium:probe", new byte[0])
                || Networking.selftest("astrium:probe") || !Networking.status().contains("unsupported=1.12.2")) {
            throw new AssertionError("legacy reported a modern capability as available");
        }
        ClassLoader addon = Thread.currentThread().getContextClassLoader();
        Events.onClientStart(() -> {
            if (Thread.currentThread().getContextClassLoader() != addon) {
                throw new AssertionError("startup lost addon context");
            }
            System.out.println("PASS legacy addon startup under its class loader");
        });
    }

    private static void unsupported() {
        throw new AssertionError("unsupported event dispatched");
    }
}
