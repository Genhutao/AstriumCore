package astrium;

import java.util.function.BiConsumer;
import java.util.function.Consumer;

/** The addon that registers a callback owns it, even when its code lives in a dependency. */
final class CallbackScope {
    // Serialize registration and owner retirement, not callback execution.
    static final Object REGISTRATION_LOCK = new Object();

    static final class Owner {
        final ClassLoader loader;
        volatile boolean closed;

        Owner(ClassLoader loader) {
            this.loader = loader;
        }
    }

    static final class Registered<T> {
        private final Owner owner;
        private final T callback;

        Registered(Owner owner, T callback) {
            this.owner = owner;
            this.callback = callback;
        }

        Owner owner() { return owner; }
        T callback() { return callback; }
    }

    private static final class State {
        boolean scoped;
        Owner owner;
        ClassLoader hostLoader;
    }

    // Reuse the thread's state, clearing all loader references after the outer scope.
    private static final ThreadLocal<State> STATE = ThreadLocal.withInitial(State::new);
    private static final BiConsumer<Runnable, Void> RUN = (callback, ignored) -> callback.run();

    private CallbackScope() {}

    static Owner currentOwner() {
        State state = STATE.get();
        return state.scoped ? state.owner
                : ModLoader.callbackOwner(Thread.currentThread().getContextClassLoader());
    }

    @FunctionalInterface
    interface Initialization {
        void run() throws Exception;
    }

    static void initialize(Owner owner, Initialization initializer) throws Exception {
        scoped(owner, initializer, null, (callback, ignored) -> callback.run(), STATE.get());
    }

    static void run(Registered<Runnable> registration) {
        dispatch(registration, null, RUN);
    }

    static <T> void accept(Registered<Consumer<T>> registration, T value) {
        dispatch(registration, value, Consumer::accept);
    }

    private static <C, V> void dispatch(Registered<C> registration, V value, BiConsumer<C, V> call) {
        Owner owner = registration.owner();
        State state = STATE.get();
        if (owner == null && !state.scoped) {
            call.accept(registration.callback(), value);
        } else if (isActive(owner)) {
            scoped(owner, registration.callback(), value, call::accept, state);
        }
    }

    @FunctionalInterface
    private interface Invocation<C, V, E extends Exception> {
        void call(C callback, V value) throws E;
    }

    private static <C, V, E extends Exception> void scoped(Owner owner, C callback, V value,
            Invocation<C, V, E> call, State state) throws E {
        Thread thread = Thread.currentThread();
        ClassLoader previousLoader = thread.getContextClassLoader();
        boolean wasScoped = state.scoped;
        Owner previousOwner = state.owner;
        ClassLoader hostLoader = wasScoped ? state.hostLoader : previousLoader;
        ClassLoader target = owner == null ? hostLoader : owner.loader;
        if (target != previousLoader) {
            thread.setContextClassLoader(target);
        }
        state.scoped = true;
        state.owner = owner;
        state.hostLoader = hostLoader;
        try {
            call.call(callback, value);
        } finally {
            try {
                if (thread.getContextClassLoader() != previousLoader) {
                    thread.setContextClassLoader(previousLoader);
                }
            } finally {
                state.scoped = wasScoped;
                state.owner = previousOwner;
                if (!wasScoped) {
                    state.hostLoader = null;
                }
            }
        }
    }

    static void retire(Owner owner) {
        synchronized (REGISTRATION_LOCK) {
            owner.closed = true;
            Events.removeOwner(owner);
            Input.removeOwner(owner);
            Networking.removeOwner(owner);
        }
    }

    static boolean isActive(Owner owner) {
        return owner == null || !owner.closed;
    }
}
