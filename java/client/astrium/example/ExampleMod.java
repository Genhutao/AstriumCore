package astrium.example;

import astrium.AstriumHook;
import astrium.ClientVersion;
import astrium.Events;
import astrium.Input;
import astrium.Networking;

/**
 * Example mod shipped inside the agent jar: proves the public API on a real client.
 *
 * <p>Uses two required modules:
 * <ul>
 *   <li>{@link Events}: onJoin (log + HUD state), onClientTick (HUD tick counter + delayed
 *       networking probe), onDisconnect (log).</li>
 *   <li>{@link Input}: K (GLFW 75) toggles the HUD text drawn by the agent hook.</li>
 * </ul>
 * and one bonus module ({@link Networking}) to exercise custom payload send + receive.
 *
 * <p>Exception isolation is demonstrated on purpose: one onJoin callback and one K callback
 * always throw; the API catches+logs them and the client must keep rendering.
 *
 * <p>Disable with {@code -Dastrium.example=off}.
 */
public final class ExampleMod {

    /** GLFW key code for K. */
    private static final int KEY_K = 75;
    private static final String CH_PROBE = "astrium:probe";
    private static final String CH_SELFTEST = "astrium:selftest";

    private static volatile int ticks;
    private static volatile int ticksSinceJoin = -1;
    private static volatile int toggles;
    private static volatile boolean networkingProbeDone;

    private ExampleMod() {
    }

    /** Called by AstriumAgent.premain (agent jar, not a mod loader). */
    public static void install() {
        ClientVersion version = ClientVersion.current();
        if (!version.supports(ClientVersion.Feature.CONNECTION_EVENTS)) {
            System.out.println("[astrium-example] installing lifecycle example for Minecraft " + version.id());
            if (version.supports(ClientVersion.Feature.CLIENT_START)) {
                Events.onClientStart(() -> System.out.println("[astrium-example] client initialized"));
            }
            Events.onClientTick(() -> ticks++);
            return;
        }
        System.out.println("[astrium-example] installing example mod (Events + Input + Networking)");

        // ---- Events module: join ----
        Events.onJoin(() -> {
            System.out.println("[astrium-example] JOIN: Events.onJoin fired -> logged in to server");
            AstriumHook.setHudLine("joined OK  K=toggle  t=0");
            ticksSinceJoin = 0;
        });
        // ---- exception isolation: a throwing join callback must not crash the client ----
        Events.onJoin(() -> {
            throw new RuntimeException(
                    "INTENTIONAL join-callback failure (exception isolation test)");
        });

        // ---- Events module: client tick (20 Hz) ----
        Events.onClientTick(() -> {
            ticks++;
            int sj = ticksSinceJoin;
            if (sj >= 0 && sj < 1000) {
                ticksSinceJoin = sj + 1;
            }
            if (ticks % 100 == 0) {
                long iso = Events.isolatedExceptionCount()
                        + Input.isolatedExceptionCount()
                        + Networking.isolatedExceptionCount();
                AstriumHook.setHudLine("t=" + ticks + " K=" + toggles + " iso=" + iso);
            }
            if (ticksSinceJoin == 30 && !networkingProbeDone) {
                networkingProbeDone = true;
                runNetworkingDemo();
            }
        });

        // ---- Events module: disconnect ----
        Events.onDisconnect(() -> System.out.println(
                "[astrium-example] DISCONNECT: Events.onDisconnect fired -> connection closed"));

        // ---- Input module: K toggles the HUD ----
        Input.registerKeyBinding("hud-toggle", KEY_K, () -> {
            toggles++;
            boolean visible = AstriumHook.toggleHud();
            System.out.println("[astrium-example] K pressed -> HUD visible=" + visible
                    + " toggles=" + toggles);
        });
        // ---- exception isolation: a throwing input callback must not crash the client ----
        Input.registerKeyBinding("hud-toggle-throwing", KEY_K, () -> {
            throw new RuntimeException(
                    "INTENTIONAL input-callback failure (exception isolation test)");
        });

        // ---- Networking module: receiver for our self-test channel ----
        Networking.registerReceiver(CH_SELFTEST, data -> System.out.println(
                "[astrium-example] Networking receiver fired channel=" + CH_SELFTEST
                        + " bytes=" + data.length + " hex=" + hex(data)));
    }

    private static void runNetworkingDemo() {
        System.out.println("[astrium-example] Networking demo: status " + Networking.status());
        Networking.registerReceiver(CH_PROBE, data -> System.out.println(
                "[astrium-example] Networking receiver fired channel=" + CH_PROBE
                        + " bytes=" + data.length + " hex=" + hex(data)));
        // outbound: must show up on the C++ server as serverbound 0x15 (custom_payload)
        Networking.sendToServer(CH_PROBE, new byte[] {
                0x41, 0x53, 0x54, 0x52, 0x49, 0x55, 0x4D, 0x2D, 0x50, 0x52, 0x4F, 0x42, 0x45,
                0x2D, 0x31, 0x32, 0x33, 0x34, 0x35, 0x36, 0x37,
        });
        // in-process receive-path proof: encode+decode through the real clientbound codec
        Networking.selftest(CH_SELFTEST);
        System.out.println("[astrium-example] Networking demo done: status " + Networking.status());
    }

    static String hex(byte[] data) {
        StringBuilder sb = new StringBuilder(data.length * 2);
        for (byte b : data) {
            sb.append(String.format("%02x", b));
        }
        return sb.toString();
    }

    public static String stats() {
        return "ticks=" + ticks + " ticksSinceJoin=" + ticksSinceJoin
                + " toggles=" + toggles;
    }
}
