package com.mcchajian.rt.mixin;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.function.Function;

/** The ListenableRegistry part of Fabric's MappedRegistryMixin, for the intermediary loader.
 * Fabric owns the events (including phases, registration, invoker replacement and allEntries).
 * The host supplies the two array fan-outs and publishes completed writes, not remap requests.
 */
final class RegistryEventBridge {
    private static final String FABRIC = "net.fabricmc.fabric.";
    private static final String API = FABRIC + "api.event.";
    static final String LISTENABLE = FABRIC + "impl.registry.sync.ListenableRegistry";
    static final String EVENT = API + "Event";
    static final String ADD = "fabric_getAddObjectEvent";
    static final String REMAP = "fabric_getRemapEvent";

    final Class<?> listenable;
    final Class<?> event;
    private final Class<?> factory;
    private final Class<?> added;
    private final Class<?> remapped;

    RegistryEventBridge(ClassLoader mods) throws ClassNotFoundException {
        listenable = moduleClass(mods, LISTENABLE);
        event = moduleClass(mods, EVENT);
        factory = moduleClass(mods, API + "EventFactory");
        added = moduleClass(mods, API + "registry.RegistryEntryAddedCallback");
        remapped = moduleClass(mods, API + "registry.RegistryIdRemapCallback");
    }

    private static Class<?> moduleClass(ClassLoader mods, String name) throws ClassNotFoundException {
        Class<?> type = Class.forName(name, false, mods);
        if (type.getClassLoader() != mods) throw new MixinException("Expected Fabric module class: " + name);
        return type;
    }

    // Resolve callback signatures only after the parent has bound the module classes. Their
    // descriptors refer back to Minecraft classes which may themselves need transformation.
    final class Events {
        private final Method invoker;
        private final Method onEntryAdded;
        final Object add;
        final Object remap;

        Events() {
            try {
                ClassLoader mods = listenable.getClassLoader();
                Class<?> id = Class.forName("net.minecraft.class_2960", false, mods);
                Class<?> state = moduleClass(mods, remapped.getName() + "$RemapState");
                Method create = factory.getMethod("createArrayBacked", Class.class, Function.class);
                invoker = event.getMethod("invoker");
                onEntryAdded = added.getMethod("onEntryAdded", int.class, id, Object.class);
                add = createEvent(create, onEntryAdded);
                remap = createEvent(create, remapped.getMethod("onRemap", state));
            } catch (ReflectiveOperationException error) {
                throw new MixinException("Incompatible Fabric registry event API", error);
            }
        }

        void added(int rawId, Object id, Object value) {
            // Never cache the invoker: Fabric replaces it on registration or phase reordering.
            call(onEntryAdded, call(invoker, add), rawId, id, value);
        }
    }

    private static Object createEvent(Method create, Method callback) {
        Class<?> type = callback.getDeclaringClass();
        Function<Object[], Object> combine = listeners -> Proxy.newProxyInstance(type.getClassLoader(),
                new Class<?>[]{type}, (self, method, args) -> {
                    if (method.equals(callback)) {
                        for (Object listener : listeners) call(callback, listener, args);
                        return null;
                    }
                    return switch (method.getName()) {
                        case "toString" -> type.getName() + "[" + listeners.length + "]";
                        case "hashCode" -> System.identityHashCode(self);
                        case "equals" -> self == args[0];
                        default -> throw new UnsupportedOperationException(method.toString());
                    };
                });
        return call(create, null, type, combine);
    }

    private static Object call(Method method, Object target, Object... args) {
        try {
            return method.invoke(target, args);
        } catch (InvocationTargetException failure) {
            Throwable cause = failure.getCause();
            if (cause instanceof RuntimeException r) throw r;
            if (cause instanceof Error e) throw e;
            throw new MixinException("Fabric callback failed: " + method, cause);
        } catch (IllegalAccessException failure) {
            throw new MixinException("Cannot invoke " + method, failure);
        }
    }
}
