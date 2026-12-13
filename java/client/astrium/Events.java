package astrium;

import astrium.CallbackScope.Owner;
import astrium.CallbackScope.Registered;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicLong;

/**
 * AstriumClient API module 1/3: lifecycle events.
 *
 * <p>Public surface (the only thing a mod should call):
 * <pre>
 *   Events.onClientStart(Runnable); // once before the first tick on supported versions
 *   Events.onClientTick(Runnable);  // 20 Hz client tick
 *   Events.onJoin(Runnable);        // server join (ClientPacketListener#handleLogin, hig#a(Laew;))
 *   Events.onDisconnect(Runnable);  // connection closed (ClientCommonPacketListenerImpl#onDisconnect, hia#a(Lww;))
 * </pre>
 *
 * <p>Callbacks run on the client thread. Callbacks are stored in {@link CopyOnWriteArrayList}
 * so registration/removal is safe from any thread. Every callback is dispatched under a per-callback try/catch: a throwing mod callback
 * is logged and skipped, it can never take the client down (exception isolation requirement).
 */
public final class Events {

    private static final CopyOnWriteArrayList<Registered<Runnable>> CLIENT_START = new CopyOnWriteArrayList<>();
    private static final CopyOnWriteArrayList<Registered<Runnable>> CLIENT_TICK = new CopyOnWriteArrayList<>();
    private static final CopyOnWriteArrayList<Registered<Runnable>> JOIN = new CopyOnWriteArrayList<>();
    private static final CopyOnWriteArrayList<Registered<Runnable>> DISCONNECT = new CopyOnWriteArrayList<>();

    private static final AtomicLong TICK_CALLS = new AtomicLong();
    private static final AtomicLong JOIN_CALLS = new AtomicLong();
    private static final AtomicLong DISCONNECT_CALLS = new AtomicLong();
    private static final AtomicLong ISOLATED = new AtomicLong();
    private static boolean clientStarted; // guarded by REGISTRATION_LOCK

    private Events() {
    }

    /** Register during addon initialization for entry into the client loop, before the first tick. */
    public static void onClientStart(Runnable cb) {
        if (ClientVersion.require(ClientVersion.Feature.CLIENT_START)) {
            add(CLIENT_START, cb, "onClientStart");
        }
    }

    /** Register a callback fired once per client tick (20 Hz while in game). */
    public static void onClientTick(Runnable cb) {
        add(CLIENT_TICK, cb, "onClientTick");
    }

    /** Register a callback fired when the client finishes logging into a server. */
    public static void onJoin(Runnable cb) {
        if (ClientVersion.require(ClientVersion.Feature.CONNECTION_EVENTS)) {
            add(JOIN, cb, "onJoin");
        }
    }

    /** Register a callback fired when the connection to a server goes away. */
    public static void onDisconnect(Runnable cb) {
        if (ClientVersion.require(ClientVersion.Feature.CONNECTION_EVENTS)) {
            add(DISCONNECT, cb, "onDisconnect");
        }
    }

    /** Remove the first equal registration from each event, preserving any in-flight snapshot. */
    public static boolean remove(Runnable cb) {
        return cb != null && (removeFirst(CLIENT_START, cb) | removeFirst(CLIENT_TICK, cb)
                | removeFirst(JOIN, cb) | removeFirst(DISCONNECT, cb));
    }

    private static boolean removeFirst(CopyOnWriteArrayList<Registered<Runnable>> list, Runnable cb) {
        for (Registered<Runnable> registration : list) {
            if (cb.equals(registration.callback()) && list.remove(registration)) {
                return true;
            }
        }
        return false;
    }

    static void removeOwner(Owner owner) {
        CLIENT_START.removeIf(registration -> registration.owner() == owner);
        CLIENT_TICK.removeIf(registration -> registration.owner() == owner);
        JOIN.removeIf(registration -> registration.owner() == owner);
        DISCONNECT.removeIf(registration -> registration.owner() == owner);
    }

    public static int isolatedExceptionCount() {
        return (int) ISOLATED.get();
    }

    // ---- dispatch entry points called from AstriumHook (internal) ----

    static void dispatchClientStart() {
        List<Registered<Runnable>> callbacks;
        synchronized (CallbackScope.REGISTRATION_LOCK) {
            if (clientStarted) {
                return;
            }
            clientStarted = true;
            callbacks = new ArrayList<>(CLIENT_START);
            CLIENT_START.clear();
        }
        for (Registered<Runnable> cb : callbacks) {
            try {
                CallbackScope.run(cb);
            } catch (Throwable t) {
                isolate("Events#onClientStart", t);
            }
        }
    }

    static void dispatchClientTick() {
        if (CLIENT_TICK.isEmpty()) {
            return;
        }
        TICK_CALLS.incrementAndGet();
        for (Registered<Runnable> cb : CLIENT_TICK) {
            try {
                CallbackScope.run(cb);
            } catch (Throwable t) {
                isolate("Events#onClientTick", t);
            }
        }
    }

    static void dispatchJoin() {
        if (JOIN.isEmpty()) {
            return;
        }
        JOIN_CALLS.incrementAndGet();
        for (Registered<Runnable> cb : JOIN) {
            try {
                CallbackScope.run(cb);
            } catch (Throwable t) {
                isolate("Events#onJoin", t);
            }
        }
    }

    static void dispatchDisconnect() {
        if (DISCONNECT.isEmpty()) {
            return;
        }
        DISCONNECT_CALLS.incrementAndGet();
        for (Registered<Runnable> cb : DISCONNECT) {
            try {
                CallbackScope.run(cb);
            } catch (Throwable t) {
                isolate("Events#onDisconnect", t);
            }
        }
    }

    private static void add(CopyOnWriteArrayList<Registered<Runnable>> list, Runnable cb, String kind) {
        if (cb == null) {
            System.out.println("[astrium-api] Events." + kind + "(null) ignored");
            return;
        }
        synchronized (CallbackScope.REGISTRATION_LOCK) {
            if (list == CLIENT_START && clientStarted) {
                return;
            }
            Owner owner = CallbackScope.currentOwner();
            if (!CallbackScope.isActive(owner)) {
                return;
            }
            list.add(new Registered<>(owner, cb));
        }
        System.out.println("[astrium-api] Events." + kind + " registered (total=" + list.size() + ")");
    }

    /** Isolate one throwing callback; the client keeps running. */
    private static void isolate(String kind, Throwable t) {
        long n = ISOLATED.incrementAndGet();
        System.err.println("[astrium-api] ISOLATED exception in " + kind
                + " callback (caught, client continues) #" + n + ": " + t);
        if (n <= 4) {
            t.printStackTrace(System.err);
        }
    }
}
