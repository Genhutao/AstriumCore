package coexistence.vanilla;

import astrium.AstriumAgent;
import astrium.AstriumHook;
import astrium.ClientVersion;
import astrium.Events;
import astrium.Input;
import astrium.Networking;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicInteger;

/** Defines the six original 1.21.11 targets, then drives the public hooks without starting Minecraft. */
public final class VanillaCoexistenceProbe {
    public static void main(String[] args) throws Exception {
        require(ClientVersion.current() == ClientVersion.V1_21_11
                && System.getProperty("astrium.minecraft.version") == null, "expected automatic version detection");
        ClassLoader game = ClassLoader.getSystemClassLoader();
        require(AstriumAgent.class.getClassLoader() == game, "expected one system-defined Astrium API");
        for (String name : new String[]{"gfj", "giq", "gsb", "hig", "hia", "gfi"}) {
            require(Class.forName(name, false, game).getClassLoader() == game, "wrong game class loader: " + name);
        }
        AtomicInteger start = new AtomicInteger(), tick = new AtomicInteger(), key = new AtomicInteger();
        AtomicInteger join = new AtomicInteger(), disconnect = new AtomicInteger(), payload = new AtomicInteger();
        Events.onClientStart(start::incrementAndGet);
        Events.onClientTick(tick::incrementAndGet);
        Events.onJoin(join::incrementAndGet);
        Events.onDisconnect(disconnect::incrementAndGet);
        Input.registerKeyBinding("vanilla-candidate-probe", 75, key::incrementAndGet);
        Networking.registerReceiver("astrium:vanilla_candidate", bytes -> {
            require(Arrays.equals(bytes, "ASTRIUM-SELF".getBytes(StandardCharsets.US_ASCII)), "unexpected codec bytes");
            payload.incrementAndGet();
        });
        require(Networking.status().startsWith("ready=true"), "vanilla networking must be ready without deferral");
        AstriumHook.onClientStart();
        AstriumHook.onClientTick();
        Object identity = new Object();
        AstriumHook.onLogin(new Object(), identity);
        AstriumHook.onDisconnect(identity, null);
        Object event = Class.forName("gzb", false, game).getDeclaredConstructor(int.class, int.class, int.class)
                .newInstance(75, 0, 0);
        AstriumHook.onKeyPress(0, event);
        AstriumHook.onKeyPress(1, event);
        AstriumHook.onKeyPress(2, event);
        require(Networking.selftest("astrium:vanilla_candidate"), "local vanilla codec roundtrip failed");
        require(start.get() == 1 && tick.get() == 1 && join.get() == 1 && disconnect.get() == 1
                && key.get() == 1 && payload.get() == 1, "expected one dispatch from each hook");
        System.out.println("PASS original 1.21.11: direct start/tick/join/disconnect/key and 12-byte codec");
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
