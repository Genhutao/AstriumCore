package io.papermc.paper.event.executor;

public final class EventExecutorFactory {
    private static final byte[] TEMPLATE_CLASS_BYTES = null;
    public EventExecutorFactory() throws java.lang.Throwable { throw new UnsupportedOperationException("stub"); }
    public static org.bukkit.plugin.EventExecutor create(java.lang.reflect.Method p0, java.lang.Class<? extends org.bukkit.event.Event> p1) { throw new UnsupportedOperationException("stub"); }
    static io.papermc.paper.event.executor.EventExecutorFactory.ClassData classData(java.lang.invoke.MethodHandles.Lookup p0) { throw new UnsupportedOperationException("stub"); }
    public static record ClassData(java.lang.reflect.Method method, java.lang.invoke.MethodHandle methodHandle, java.lang.Class<? extends org.bukkit.event.Event> eventClass) {
        public final java.lang.String toString() { throw new UnsupportedOperationException("stub"); }
        public final int hashCode() { throw new UnsupportedOperationException("stub"); }
        public final boolean equals(java.lang.Object p0) { throw new UnsupportedOperationException("stub"); }
    }
}
