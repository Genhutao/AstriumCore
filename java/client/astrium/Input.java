package astrium;

import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicLong;

/**
 * AstriumClient API module 2/3: key bindings.
 *
 * <p>Injection point: {@code net.minecraft.client.KeyboardHandler#keyPress(long,int,KeyEvent)}
 * (obf {@code gfi#a(JILgzb;)V}, private, called for every raw GLFW key event). This is the
 * in-game key entry point; {@code Screen#keyPressed} only fires while a GUI screen is open and
 * {@code KeyMapping#isDown()} only fires for mappings vanilla already ticks, so neither can drive
 * a brand-new key binding. See evidence: keyed K toggles the HUD in a real 1.21.11 client.
 *
 * <p>API:
 * <pre>
 *   Input.registerKeyBinding("hud-toggle", 75 /&#42; GLFW KEY_K &#42;/, () -&gt; ...);
 * </pre>
 */
public final class Input {

    /** GLFW action code for a fresh key press (0 = release, 1 = press, 2 = repeat). */
    public static final int ACTION_PRESS = 1;

    private static final CopyOnWriteArrayList<Binding> BINDINGS = new CopyOnWriteArrayList<>();
    private static final AtomicLong PRESSES = new AtomicLong();
    private static final AtomicLong ISOLATED = new AtomicLong();

    private static volatile java.lang.reflect.Method keyMethod;
    private static volatile boolean keyBindingFailed;

    private Input() {
    }

    /** Register a key binding. {@code keyCode} is a GLFW key code (e.g. 75 = K). */
    public static void registerKeyBinding(String name, int keyCode, Runnable onPress) {
        if (onPress == null) {
            System.out.println("[astrium-api] Input.registerKeyBinding(" + name + ") ignored: null handler");
            return;
        }
        if (!ClientVersion.require(ClientVersion.Feature.KEY_INPUT)) {
            return;
        }
        synchronized (CallbackScope.REGISTRATION_LOCK) {
            CallbackScope.Owner owner = CallbackScope.currentOwner();
            if (!CallbackScope.isActive(owner)) {
                return;
            }
            BINDINGS.add(new Binding(name == null ? ("key-" + keyCode) : name, keyCode,
                    new CallbackScope.Registered<>(owner, onPress)));
        }
        System.out.println("[astrium-api] Input.registerKeyBinding name=" + name
                + " keyCode=" + keyCode + " (total=" + BINDINGS.size() + ")");
    }

    static void removeOwner(CallbackScope.Owner owner) {
        BINDINGS.removeIf(binding -> binding.onPress.owner() == owner);
    }

    public static int bindingCount() {
        return BINDINGS.size();
    }

    public static int isolatedExceptionCount() {
        return (int) ISOLATED.get();
    }

    // ---- dispatch entry point called from AstriumHook (internal) ----

    static void dispatch(int action, Object keyEvent) {
        if (BINDINGS.isEmpty()) {
            return;
        }
        int key = keyCodeOf(keyEvent);
        System.out.println("[astrium-api] Input dispatch action=" + action + " key=" + key
                + " bindings=" + BINDINGS.size());
        if (action != ACTION_PRESS) {
            return;
        }
        if (key < 0) {
            return;
        }
        for (Binding b : BINDINGS) {
            if (b.keyCode != key) {
                continue;
            }
            long n = PRESSES.incrementAndGet();
            System.out.println("[astrium-api] Input key press name=" + b.name
                + " keyCode=" + key + " press#" + n);
            try {
                CallbackScope.run(b.onPress);
            } catch (Throwable t) {
                isolate(b.name, t);
            }
        }
    }

    private static int keyCodeOf(Object keyEvent) {
        if (keyEvent == null) {
            return -1;
        }
        try {
            java.lang.reflect.Method m = keyMethod;
            if (m == null) {
                Class<?> keyEventClass = ClientRuntime.gameClass("gzb", "net.minecraft.class_11908",
                        "net.minecraft.client.input.KeyEvent");
                m = keyEventClass.getMethod(ClientRuntime.mapped("t", "comp_4795", "key"));
                m.setAccessible(true);
                keyMethod = m;
            }
            return (Integer) m.invoke(keyEvent);
        } catch (Throwable t) {
            if (!keyBindingFailed) {
                keyBindingFailed = true;
                System.err.println("[astrium-api] Input key reflection failed: " + t);
            }
            return -1;
        }
    }

    private static void isolate(String name, Throwable t) {
        long n = ISOLATED.incrementAndGet();
        System.err.println("[astrium-api] ISOLATED exception in Input binding \"" + name
                + "\" (caught, client continues) #" + n + ": " + t);
        if (n <= 4) {
            t.printStackTrace(System.err);
        }
    }

    private static final class Binding {
        final String name;
        final int keyCode;
        final CallbackScope.Registered<Runnable> onPress;

        Binding(String name, int keyCode, CallbackScope.Registered<Runnable> onPress) {
            this.name = name;
            this.keyCode = keyCode;
            this.onPress = onPress;
        }
    }
}
