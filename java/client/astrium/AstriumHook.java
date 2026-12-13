package astrium;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicLong;
import java.util.Locale;

/**
 * Hook entry points called from bytecode injected by {@link AstriumTransformer}.
 *
 * <p>Kept intentionally boring so a hook itself can never crash the client: every entry point
 * wraps its work (and all API dispatch) in try/catch. Reflection is used for all obfuscated
 * client classes (giq/gfj/gir/gio/... live in the DEFAULT package of the signed jar, and a named
 * package cannot reference the unnamed package at source level).
 *
 * <p>The startup hook runs at the end of initialization on releases through 1.14.4 and at
 * game-loop entry on later releases. The tick hook runs at client tick entry on all supported releases.
 *
 * <p>1.21.11 injection points (verified with javap -p -s):
 * <ul>
 *   <li>giq#a(Lgir;Lgez;)V  Gui#render            -&gt; onGuiRender   (HUD + frame timing)</li>
 *   <li>gfj#d(Z)V            Minecraft#runTick     -&gt; onRunTick (legacy counter)</li>
 *   <li>gsb#bg_()V           Screen#init           -&gt; onScreenInit (legacy counter)</li>
 *   <li>gfj#x()V             Minecraft#tick        -&gt; onClientTick (Events.onClientTick)</li>
 *   <li>hig#a(Laew;)V        ClientPacketListener#handleLogin       -&gt; onLogin (Events.onJoin)</li>
 *   <li>hia#a(Lww;)V / hig#j()V -&gt; onDisconnect after vanilla closes the session</li>
 *   <li>hig#a(Lahi;)V        ClientPacketListener#handleConfigurationStart -&gt; onReconfiguration</li>
 *   <li>hig#a(Lacd;)V        ClientPacketListener#handleCustomPayload -&gt; onCustomPayload</li>
 *   <li>gfi#a(JILgzb;)V      KeyboardHandler#keyPress     -&gt; onKeyPress (Input)</li>
 * </ul>
 */
public final class AstriumHook {

    // ---------- HUD (phase 0/1 behaviour kept, now controlled by the example mod) ----------
    private static final String TEXT = "ASTRIUM CLIENT OK";
    private static final int X = 4;
    private static final int Y = 4;
    private static final int LINE_H = 10;
    // ARGB (alpha FF!) - 1.21.11 text rendering treats alpha 0 as transparent.
    private static final int COLOR = 0xFFFFFF55;
    private static final int COLOR_SUB = 0xFF55FFFF;
    private static final boolean SHADOW = true;

    private static volatile boolean hudVisible = true;
    private static volatile String hudLine = "K=toggle HUD (Input module)";
    private static final boolean HUD_ALLOWED = !"off".equalsIgnoreCase(
            System.getProperty("astrium.hud", "on"));

    private static boolean ready = false;
    private static boolean failed = false;
    private static java.lang.reflect.Method getInstance; // gfj.V()Lgfj;
    private static java.lang.reflect.Field fontField;     // gfj.g:Lgio;
    private static java.lang.reflect.Method drawString;   // gir.a(Lgio;Ljava/lang/String;IIIZ)V

    // ---------- perf measurement (hard requirement: callbacks must not hurt FPS) ----------
    private static long windowStartNanos = System.nanoTime();
    private static long windowFrames = 0;
    private static long windowHookNanos = 0;
    private static long totalFrames = 0;
    private static long lastPerfLogFrames = 0;

    // ---------- legacy target counters (phase 0/1 compatibility) ----------
    private static final AtomicLong RUN_TICK_CALLS = new AtomicLong();
    private static final Set<String> SEEN_SCREEN_CLASSES = ConcurrentHashMap.newKeySet();
    private static final AtomicLong SCREEN_INIT_CALLS = new AtomicLong();

    // ---------- API hook counters / first-hit logs ----------
    private static final AtomicLong TICK_HOOK_CALLS = new AtomicLong();
    private static final AtomicLong LOGIN_HOOK_CALLS = new AtomicLong();
    private static final AtomicLong DISCONNECT_HOOK_CALLS = new AtomicLong();
    private static final AtomicLong PAYLOAD_HOOK_CALLS = new AtomicLong();
    private static final AtomicLong KEY_HOOK_CALLS = new AtomicLong();

    private static boolean init() {
        try {
            Class<?> minecraft = ClientRuntime.gameClass("gfj", "net.minecraft.class_310", "net.minecraft.client.Minecraft");
            getInstance = minecraft.getMethod(ClientRuntime.mapped("V", "method_1551", "getInstance"));
            fontField = minecraft.getField(ClientRuntime.mapped("g", "field_1772", "font"));
            Class<?> guiGraphics = ClientRuntime.gameClass("gir", "net.minecraft.class_332", "net.minecraft.client.gui.GuiGraphics");
            Class<?> font = ClientRuntime.gameClass("gio", "net.minecraft.class_327", "net.minecraft.client.gui.Font");
            drawString = guiGraphics.getMethod(ClientRuntime.mapped("a", "method_51433", "drawString"),
                    font, String.class, int.class, int.class, int.class, boolean.class);
            ready = true;
            System.out.println("[astrium-hook] reflective binding OK: " + getInstance + ", " + fontField + ", " + drawString);
        } catch (Throwable t) {
            failed = true;
            System.err.println("[astrium-hook] reflective binding FAILED: " + t);
            t.printStackTrace();
        }
        return ready;
    }

    // =====================================================================================
    // Public knobs used by the example mod
 // =====================================================================================

    public static void setHudVisible(boolean visible) {
        hudVisible = visible;
    }

    public static boolean toggleHud() {
        hudVisible = !hudVisible;
        return hudVisible;
    }

    public static boolean isHudVisible() {
        return hudVisible;
    }

    public static void setHudLine(String text) {
        if (text != null) {
            hudLine = text;
        }
    }

    public static String hudLine() {
        return hudLine;
    }

    // =====================================================================================
    // Hook 1: Gui#render(GuiGraphics, DeltaTracker) entry - HUD draw + frame timing
 // =====================================================================================

    public static void onGuiRender(Object guiGraphics) {
        long hookStart = System.nanoTime();
        windowFrames++;
        totalFrames++;
        try {
            if (HUD_ALLOWED && hudVisible) {
                drawHud(guiGraphics);
            }
        } catch (Throwable t) {
            // never crash the client from the HUD hook
            System.err.println("[astrium-hook] HUD draw failed (isolated): " + t);
        }
        windowHookNanos += System.nanoTime() - hookStart;
        maybeLogPerf();
    }

    private static void drawHud(Object guiGraphics) throws Throwable {
        if (guiGraphics == null) {
            return;
        }
        if (!ready) {
            if (failed || !init()) {
                return;
            }
        }
        Object mc = getInstance.invoke(null);
        if (mc == null) {
            return;
        }
        Object font = fontField.get(mc);
        if (font == null) {
            return;
        }
        drawString.invoke(guiGraphics, font, TEXT, X, Y, COLOR, SHADOW);
        String sub = hudLine;
        if (sub != null && !sub.isEmpty()) {
            drawString.invoke(guiGraphics, font, sub, X, Y + LINE_H, COLOR_SUB, SHADOW);
        }
    }

    private static void maybeLogPerf() {
        if (windowFrames < 300) {
            return;
        }
        long now = System.nanoTime();
        long elapsed = now - windowStartNanos;
        double sec = elapsed / 1e9;
        double fps = windowFrames / sec;
        double hookUs = (windowHookNanos / 1e3) / windowFrames;
        System.out.println(String.format(Locale.ROOT,
                "[astrium-perf] frames=%d elapsed_s=%.3f fps=%.2f hook_us_per_frame=%.2f hud=%s",
                windowFrames, sec, fps, hookUs, (HUD_ALLOWED && hudVisible) ? "on" : "off"));
        lastPerfLogFrames = totalFrames;
        windowStartNanos = now;
        windowFrames = 0;
        windowHookNanos = 0;
    }

    // =====================================================================================
    // Hook 2: Minecraft#runTick(boolean) entry (legacy counter, phase 0/1)
 // =====================================================================================

    public static void onRunTick() {
        long n = RUN_TICK_CALLS.incrementAndGet();
        if (n % 1000 == 0) {
            System.out.println("[astrium-hook] runTick calls=" + n);
        }
    }

    // =====================================================================================
    // Hook 3: Screen#init() entry (legacy counter, phase 0/1)
 // =====================================================================================

    public static void onScreenInit(Object screen) {
        long n = SCREEN_INIT_CALLS.incrementAndGet();
        String cls = screen == null ? "null" : screen.getClass().getName();
        boolean first = SEEN_SCREEN_CLASSES.add(cls);
        if (first && SEEN_SCREEN_CLASSES.size() <= 12) {
            System.out.println("[astrium-hook] Screen#init class=" + cls + " (call #" + n + ")");
        }
    }

    // =====================================================================================
    // Hook 4: Minecraft#tick() entry -> Events.onClientTick (20 Hz)
 // =====================================================================================

    public static void onClientStart() {
        if (ClientRuntime.onGameStart()) {
            Networking.bindPendingReceivers();
        }
        try {
            Events.dispatchClientStart();
        } catch (Throwable t) {
            System.err.println("[astrium-hook] Events.onClientStart dispatch failed (isolated): " + t);
        }
    }

    public static void onClientTick() {
        long n = TICK_HOOK_CALLS.incrementAndGet();
        if (n == 1) {
            ClientVersion version = ClientVersion.current();
            String official = version == ClientVersion.UNKNOWN ? "unselected" : version.gameClass + "#" + version.tickMethod;
            String method = ClientRuntime.mapped(official, "net/minecraft/class_310#method_1574",
                    "net/minecraft/client/Minecraft#tick");
            System.out.println("[astrium-hook] HIT Minecraft#tick (" + method + ") -> Events.onClientTick");
        }
        try {
            Events.dispatchClientTick();
        } catch (Throwable t) {
            System.err.println("[astrium-hook] Events dispatch failed (isolated): " + t);
        }
    }

    // =====================================================================================
    // Hook 5: successful Play Login return, reached on the client thread after vanilla setup
    // =====================================================================================

    public static void onLogin(Object clientPacketListener, Object connection) {
        try {
            if (!Networking.bindPlayListener(clientPacketListener, connection)) {
                return;
            }
            if (LOGIN_HOOK_CALLS.incrementAndGet() == 1) {
                System.out.println("[astrium-hook] HIT ClientPacketListener#handleLogin return -> Events.onJoin");
            }
            Events.dispatchJoin();
        } catch (Throwable t) {
            System.err.println("[astrium-hook] Events.onJoin dispatch failed (isolated): " + t);
        }
    }

    public static void onReconfiguration(Object playListener) {
        Networking.suspendPlayListener(playListener);
    }

    // =====================================================================================
    // Hook 6: disconnect/close return. Both paths can run for the same connection.
    // =====================================================================================

    public static void onDisconnect(Object connection, Object client) {
        try {
            Thread clientThread = Networking.sessionThread(connection);
            if (clientThread == null) {
                return;
            }
            if (Thread.currentThread() == clientThread) {
                dispatchDisconnect(connection);
            } else {
                ((Executor) client).execute(() -> dispatchDisconnect(connection));
            }
        } catch (Throwable t) {
            System.err.println("[astrium-hook] Events.onDisconnect scheduling failed (isolated): " + t);
        }
    }

    private static void dispatchDisconnect(Object connection) {
        try {
            if (!Networking.unbindConnection(connection)) {
                return;
            }
            if (DISCONNECT_HOOK_CALLS.incrementAndGet() == 1) {
                System.out.println("[astrium-hook] HIT disconnect return -> Events.onDisconnect");
            }
            Events.dispatchDisconnect();
        } catch (Throwable t) {
            System.err.println("[astrium-hook] Events.onDisconnect dispatch failed (isolated): " + t);
        }
    }

    // =====================================================================================
    // Hook 7: ClientPacketListener#handleCustomPayload entry -> Networking receivers
 // =====================================================================================

    public static void onCustomPayload(Object payload) {
        long n = PAYLOAD_HOOK_CALLS.incrementAndGet();
        if (n == 1) {
            System.out.println("[astrium-hook] HIT ClientPacketListener#handleCustomPayload"
                    + " (hig#a(Lacd;)) -> Networking.dispatch, payload="
                    + (payload == null ? "null" : payload.getClass().getName()));
        }
        try {
            Networking.dispatch(payload);
        } catch (Throwable t) {
            System.err.println("[astrium-hook] Networking dispatch failed (isolated): " + t);
        }
    }

    // =====================================================================================
    // Hook 8: KeyboardHandler#keyPress(long,int,KeyEvent) entry -> Input bindings
 // =====================================================================================

    public static void onKeyPress(int action, Object keyEvent) {
        long n = KEY_HOOK_CALLS.incrementAndGet();
        if (n <= 8) {
            System.out.println("[astrium-hook] HIT KeyboardHandler#keyPress action=" + action
                    + " event=" + (keyEvent == null ? "null" : keyEvent.getClass().getName())
                    + " (call #" + n + ")");
        }
        try {
            Input.dispatch(action, keyEvent);
        } catch (Throwable t) {
            System.err.println("[astrium-hook] Input dispatch failed (isolated): " + t);
        }
    }

    // =====================================================================================
    // Diagnostics
 // =====================================================================================

    public static String counters() {
        return "runTick=" + RUN_TICK_CALLS.get()
                + " screenInit=" + SCREEN_INIT_CALLS.get()
                + " tick=" + TICK_HOOK_CALLS.get()
                + " login=" + LOGIN_HOOK_CALLS.get()
                + " disconnect=" + DISCONNECT_HOOK_CALLS.get()
                + " payload=" + PAYLOAD_HOOK_CALLS.get()
                + " key=" + KEY_HOOK_CALLS.get()
                + " frames=" + totalFrames
                + " hudVisible=" + hudVisible;
    }
}
