package astrium;

import astrium.CallbackScope.Owner;
import astrium.CallbackScope.Registered;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

/**
 * AstriumClient API module 3/3: custom payload channels (vanilla 1.21.11 protocol 774).
 *
 * <p>Public surface:
 * <pre>
 *   Networking.registerReceiver("astrium:probe", bytes -&gt; ...);
 *   Networking.sendToServer("astrium:probe", new byte[]{...});
 * </pre>
 *
 * <p>How it works (all names verified against the 1.21.11 obf jar with javap -p -s):
 * <ul>
 *   <li>send: {@code ServerboundCustomPayloadPacket} (aby) built from a payload object
 *       implementing {@code CustomPacketPayload} (acd) and sent through
 *       {@code ClientCommonPacketListenerImpl#send(Packet)} (hia#b(Laay;)).</li>
 *   <li>receive: {@code ClientPacketListener#handleCustomPayload(CustomPacketPayload)}
 *       (hig#a(Lacd;)) is the injected entry point; AstriumHook dispatches the payload here.</li>
 *   <li>Wire format for an unrecognised channel is chosen by the vanilla client decoder
 *       (DiscardedPayload, which discards bytes). To carry arbitrary bytes we register our
 *       channel + a StreamCodec into the packet codec tables: the packet codec wrappers
 *       (aao$14) hold an inner acd$1 whose id-&gt;codec Map is immutable; we replace it with a
 *       mutable copy carrying our channel (verified standalone with Probe.java before wiring).</li>
 * </ul>
 *
 * <p>Send from any thread. Vanilla moves inbound Play payload handling to the client thread
 * before the receiver hook. {@link #selftest(String)} dispatches on the calling thread.
 * Each receiver gets its own byte array and may keep or modify it.
 */
public final class Networking {

    private static final ConcurrentHashMap<String, CopyOnWriteArrayList<Registered<Consumer<byte[]>>>> RECEIVERS =
            new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<String, Channel> CHANNELS = new ConcurrentHashMap<>();
    private static final AtomicLong SENT = new AtomicLong();
    private static final AtomicLong RECEIVED = new AtomicLong();
    private static final AtomicLong ISOLATED = new AtomicLong();
    private static final AtomicLong DISPATCHES = new AtomicLong();

    private static final Object LOCK = new Object();
    private static volatile boolean ready;
    private static volatile Throwable failure;
    private static final class Session {
        final Object connection;
        final Object playListener;
        final Thread clientThread;

        Session(Object connection, Object playListener, Thread clientThread) {
            this.connection = connection;
            this.playListener = playListener;
            this.clientThread = clientThread;
        }
    }
    // Written on the client thread. A volatile snapshot is also read by outbound callers.
    private static volatile Session session;

    // ---- reflected MC/protocol handles ----
    private static Class<?> cPayload;      // acd  CustomPacketPayload
    private static Class<?> cType;         // acd$b CustomPacketPayload$Type
    private static Class<?> cCodec;        // aao  StreamCodec
    private static Class<?> cBuf;          // wx   FriendlyByteBuf
    private static Class<?> cServerbound;  // aby  ServerboundCustomPayloadPacket
    private static Class<?> cClientbound;  // abi  ClientboundCustomPayloadPacket
    private static Class<?> cPacket;       // aay  net.minecraft.network.protocol.Packet
    private static Class<?> cListenerBase; // hia  ClientCommonPacketListenerImpl
    private static Constructor<?> ctorType;
    private static Constructor<?> ctorServerbound;
    private static Constructor<?> ctorClientbound;
    private static Constructor<?> ctorBuf;
    private static Method mIdentifierParse; // amo#a(String)
    private static Method mPayloadType;     // acd#a() -> acd$b
    private static Method mTypeId;          // acd$b#a() -> amo
    private static Method mPacketPayload;   // abi#b() -> acd
    private static Method mSend;            // hia#b(Laay;)
    private static Method mCodecEncode;     // aao#encode(Object,Object)
    private static Method mCodecDecode;     // aao#decode(Object)
    private static Method mWriteBytes;      // ByteBuf#writeBytes(byte[])
    private static Method mReadableBytes;   // ByteBuf#readableBytes()
    private static Method mReadBytes;       // ByteBuf#readBytes(byte[])
    private static Method mCopy;            // ByteBuf#copy()
    private static Method mBufferFactory;   // Unpooled#buffer()
    private static Object SERVERBOUND_CODEC;
    private static Object CLIENTBOUND_GAMEPLAY_CODEC;
    private static Object CLIENTBOUND_CONFIG_CODEC;

    private Networking() {
    }

    // =====================================================================================
    // Public API
    // =====================================================================================

    /** Register a payload receiver for a channel name such as "astrium:probe". */
    public static void registerReceiver(String channel, Consumer<byte[]> handler) {
        String name = normalize(channel);
        if (name == null || handler == null) {
            System.out.println("[astrium-net] registerReceiver ignored (channel=" + channel
                    + ", handler=" + handler + ")");
            return;
        }
        if (!ClientVersion.require(ClientVersion.Feature.CUSTOM_PAYLOAD)) {
            return;
        }
        CopyOnWriteArrayList<Registered<Consumer<byte[]>>> handlers;
        synchronized (CallbackScope.REGISTRATION_LOCK) {
            Owner owner = CallbackScope.currentOwner();
            if (!CallbackScope.isActive(owner)) {
                return;
            }
            handlers = RECEIVERS.computeIfAbsent(name, k -> new CopyOnWriteArrayList<>());
            handlers.add(new Registered<>(owner, handler));
        }
        if (ClientRuntime.gameReflectionReady()) {
            bindReceiver(name);
        }
        System.out.println("[astrium-net] registerReceiver channel=" + name
                + " (total=" + handlers.size() + ")");
    }

    static void bindPendingReceivers() {
        for (String name : RECEIVERS.keySet()) {
            bindReceiver(name);
        }
    }

    private static void bindReceiver(String name) {
        try {
            ensureChannel(name);
        } catch (Throwable t) {
            fail("registerReceiver(" + name + ")", t);
        }
    }

    static void removeOwner(Owner owner) {
        RECEIVERS.entrySet().removeIf(entry -> {
            CopyOnWriteArrayList<Registered<Consumer<byte[]>>> handlers = entry.getValue();
            handlers.removeIf(registration -> registration.owner() == owner);
            return handlers.isEmpty();
        });
    }

    /** Send a byte payload to the server on the given channel. Failures are logged, never thrown. */
    public static void sendToServer(String channel, byte[] data) {
        sendToServerChecked(channel, data);
    }

    /**
     * Same as {@link #sendToServer(String, byte[])} but reports success.
     * Returns false when not initialised / not connected, and the reason is logged.
     */
    public static boolean sendToServerChecked(String channel, byte[] data) {
        String name = normalize(channel);
        if (name == null || !ClientVersion.require(ClientVersion.Feature.CUSTOM_PAYLOAD)
                || !ClientRuntime.gameReflectionReady()) {
            return false;
        }
        byte[] bytes = data == null ? new byte[0] : data;
        try {
            ensureInit();
            if (!ready) {
                System.out.println("[astrium-net] sendToServer skipped: not initialised ("
                        + rootCause(failure) + ")");
                return false;
            }
            Session current = session;
            if (current == null || current.playListener == null) {
                System.out.println("[astrium-net] sendToServer skipped: no ClientPacketListener yet"
                        + " (call after Events.onJoin / in game)");
                return false;
            }
            Channel ch = ensureChannel(name);
            Object payload = newPayload(ch.type, bytes);
            Object packet = ctorServerbound.newInstance(payload);
            mSend.invoke(current.playListener, packet);
            long n = SENT.incrementAndGet();
            System.out.println("[astrium-net] sent channel=" + name + " bytes=" + bytes.length
                    + " via ClientCommonPacketListenerImpl#send() (send#" + n + ")");
            return true;
        } catch (Throwable t) {
            fail("sendToServer(" + name + ")", t);
            return false;
        }
    }

    /** Diagnostics for the example mod / evidence. */
    public static String status() {
        ClientVersion version = ClientVersion.current();
        if (!version.supports(ClientVersion.Feature.CUSTOM_PAYLOAD)) {
            return "ready=false unsupported=" + version.id();
        }
        if (!ClientRuntime.gameReflectionReady()) {
            return "ready=false waiting for Minecraft startup";
        }
        try {
            ensureInit();
        } catch (Throwable t) {
            fail("status", t);
        }
        return "ready=" + ready
                + " channels=" + CHANNELS.size()
                + " receivers=" + RECEIVERS.size()
                + " sent=" + SENT.get()
                + " received=" + RECEIVED.get()
                + " dispatches=" + DISPATCHES.get()
                + " isolated=" + ISOLATED.get()
                + (failure == null ? "" : " failure=" + rootCause(failure));
    }

    public static int isolatedExceptionCount() {
        return (int) ISOLATED.get();
    }

    // =====================================================================================
    // Internal entry points called from AstriumHook
    // =====================================================================================

    /** Bind the initialized Play listener before callbacks can send. */
    static boolean bindPlayListener(Object playListener, Object connection) {
        Session previous = session;
        session = new Session(connection, playListener, Thread.currentThread());
        return previous == null || previous.connection != connection;
    }

    static void suspendPlayListener(Object playListener) {
        Session current = session;
        if (current != null && current.playListener == playListener) {
            session = new Session(current.connection, null, current.clientThread);
        }
    }

    static Thread sessionThread(Object connection) {
        Session current = session;
        return current != null && current.connection == connection ? current.clientThread : null;
    }

    /** A delayed close must never clear a newer connection. */
    static boolean unbindConnection(Object connection) {
        if (sessionThread(connection) != Thread.currentThread()) {
            return false;
        }
        session = null;
        return true;
    }

    /** Dispatch an inbound CustomPacketPayload object (called at ClientPacketListener#handleCustomPayload entry). */
    static void dispatch(Object payload) {
        if (payload == null || !ready) {
            return;
        }
        String channel;
        try {
            Object type = mPayloadType.invoke(payload);
            channel = String.valueOf(mTypeId.invoke(type));
        } catch (Throwable t) {
            fail("dispatch(type)", t);
            return;
        }
        CopyOnWriteArrayList<Registered<Consumer<byte[]>>> handlers = RECEIVERS.get(channel);
        if (handlers == null) {
            return;
        }
        byte[] bytes = payloadBytes(payload);
        if (bytes == null) {
            bytes = extractStringBytes(payload);
        }
        if (bytes == null) {
            bytes = new byte[0];
        }
        long n = RECEIVED.incrementAndGet();
        DISPATCHES.incrementAndGet();
        System.out.println("[astrium-net] recv channel=" + channel + " bytes=" + bytes.length
                + " handlers=" + handlers.size() + " (recv#" + n + ")");
        for (Registered<Consumer<byte[]>> h : handlers) {
            try {
                CallbackScope.accept(h, bytes.clone());
            } catch (Throwable t) {
                isolate(channel, t);
            }
        }
    }

    /** In-process roundtrip through the real clientbound packet codec (proves codec + dispatch). */
    public static boolean selftest(String channel) {
        String name = normalize(channel);
        if (name == null || !ClientVersion.require(ClientVersion.Feature.CUSTOM_PAYLOAD)
                || !ClientRuntime.gameReflectionReady()) {
            return false;
        }
        try {
            ensureInit();
            if (!ready) {
                return false;
            }
            Channel ch = ensureChannel(name);
            byte[] data = new byte[] {0x41, 0x53, 0x54, 0x52, 0x49, 0x55, 0x4D, 0x2D, 0x53, 0x45, 0x4C, 0x46};
            long before = DISPATCHES.get();
            Object buf = newBuffer();
            Object fbuf = ctorBuf.newInstance(buf);
            Object packet = ctorClientbound.newInstance(newPayload(ch.type, data));
            mCodecEncode.invoke(CLIENTBOUND_GAMEPLAY_CODEC, fbuf, packet);
            Object copy = mCopy.invoke(buf);
            Object fbuf2 = ctorBuf.newInstance(copy);
            Object decodedPacket = mCodecDecode.invoke(CLIENTBOUND_GAMEPLAY_CODEC, fbuf2);
            Object payload = mPacketPayload.invoke(decodedPacket);
            dispatch(payload);
            System.out.println("[astrium-net] selftest channel=" + name
                    + " encoded=" + data.length + " bytes, decoded+dispatched="
                    + (DISPATCHES.get() > before) + " status: " + status());
            return DISPATCHES.get() > before;
        } catch (Throwable t) {
            fail("selftest(" + name + ")", t);
            return false;
        }
    }

    // =====================================================================================
    // Reflection setup
    // =====================================================================================

    private static void ensureInit() {
        if (ready) {
            return;
        }
        synchronized (LOCK) {
            if (ready) {
                return;
            }
            if (failure != null) {
                throw new IllegalStateException("Networking init previously failed: " + failure, failure);
            }
            try {
                doInit();
                ready = true;
            } catch (Throwable t) {
                failure = t;
                throw new IllegalStateException("Networking init failed: " + t, t);
            }
        }
    }

    private static void doInit() throws Exception {
        cPayload = ClientRuntime.gameClass("acd", "net.minecraft.class_8710",
                "net.minecraft.network.protocol.common.custom.CustomPacketPayload");
        cType = ClientRuntime.gameClass("acd$b", "net.minecraft.class_8710$class_9154",
                "net.minecraft.network.protocol.common.custom.CustomPacketPayload$Type");
        cCodec = ClientRuntime.gameClass("aao", "net.minecraft.class_9139", "net.minecraft.network.codec.StreamCodec");
        cBuf = ClientRuntime.gameClass("wx", "net.minecraft.class_2540", "net.minecraft.network.FriendlyByteBuf");
        cServerbound = ClientRuntime.gameClass("aby", "net.minecraft.class_2817",
                "net.minecraft.network.protocol.common.ServerboundCustomPayloadPacket");
        cClientbound = ClientRuntime.gameClass("abi", "net.minecraft.class_2658",
                "net.minecraft.network.protocol.common.ClientboundCustomPayloadPacket");
        cPacket = ClientRuntime.gameClass("aay", "net.minecraft.class_2596", "net.minecraft.network.protocol.Packet");
        cListenerBase = ClientRuntime.gameClass("hia", "net.minecraft.class_8673",
                "net.minecraft.client.multiplayer.ClientCommonPacketListenerImpl");
        Class<?> cIdentifier = ClientRuntime.gameClass("amo", "net.minecraft.class_2960", "net.minecraft.resources.Identifier");

        ctorType = cType.getConstructor(cIdentifier);
        ctorServerbound = cServerbound.getConstructor(cPayload);
        ctorClientbound = cClientbound.getConstructor(cPayload);
        ClassLoader networkLoader = cBuf.getClassLoader();
        Class<?> cByteBuf = Class.forName("io.netty.buffer.ByteBuf", true, networkLoader);
        ctorBuf = cBuf.getConstructor(cByteBuf);

        mIdentifierParse = cIdentifier.getMethod(ClientRuntime.mapped("a", "method_60654", "parse"), String.class);
        mPayloadType = cPayload.getMethod(ClientRuntime.mapped("a", "method_56479", "type"));
        mTypeId = cType.getMethod(ClientRuntime.mapped("a", "comp_2242", "id"));
        mPacketPayload = cClientbound.getMethod(ClientRuntime.mapped("b", "comp_1646", "payload"));
        mSend = cListenerBase.getMethod(ClientRuntime.mapped("b", "method_52787", "send"), cPacket);
        mCodecEncode = cCodec.getMethod("encode", Object.class, Object.class);
        mCodecDecode = cCodec.getMethod("decode", Object.class);
        mWriteBytes = cByteBuf.getMethod("writeBytes", byte[].class);
        mReadableBytes = cByteBuf.getMethod("readableBytes");
        mReadBytes = cByteBuf.getMethod("readBytes", byte[].class);
        mCopy = cByteBuf.getMethod("copy");
        mBufferFactory = Class.forName("io.netty.buffer.Unpooled", true, networkLoader).getMethod("buffer");

        SERVERBOUND_CODEC = cServerbound.getField(ClientRuntime.mapped("a", "field_48646", "STREAM_CODEC")).get(null);
        CLIENTBOUND_GAMEPLAY_CODEC = cClientbound.getField(
                ClientRuntime.mapped("a", "field_48620", "GAMEPLAY_STREAM_CODEC")).get(null);
        CLIENTBOUND_CONFIG_CODEC = cClientbound.getField(
                ClientRuntime.mapped("b", "field_48621", "CONFIG_STREAM_CODEC")).get(null);
        System.out.println("[astrium-net] reflective bindings OK (" + cPayload.getName() + " via "
                + cPayload.getClassLoader() + ")");
    }

    private static Channel ensureChannel(String channel) throws Exception {
        ensureInit();
        Channel cached = CHANNELS.get(channel);
        if (cached != null && cached.registered) {
            return cached;
        }
        synchronized (LOCK) {
            cached = CHANNELS.get(channel);
            if (cached != null && cached.registered) {
                return cached;
            }
            Object id = mIdentifierParse.invoke(null, channel);
            Object type = ctorType.newInstance(id);
            Object codec = newCodec(type);
            Channel ch = cached == null ? new Channel(channel, id, type, codec) : cached;
            ch.id = id;
            ch.type = type;
            ch.codec = codec;
            injectCodec(SERVERBOUND_CODEC, ch, "serverbound");
            injectCodec(CLIENTBOUND_GAMEPLAY_CODEC, ch, "clientbound/play");
            injectCodec(CLIENTBOUND_CONFIG_CODEC, ch, "clientbound/config");
            ch.registered = true;
            CHANNELS.put(channel, ch);
            System.out.println("[astrium-net] channel registered: " + channel);
            return ch;
        }
    }

    /**
     * Replace the (immutable) id-to-StreamCodec map inside the inner acd$1 codec with a mutable
     * copy carrying our channel. Verified in-Probe before wiring: the wrapper (aao$14) holds the
     * inner codec in a field; the inner's only Map field is the id table.
     */
    private static void injectCodec(Object outer, Channel ch, String side) throws Exception {
        String innerType = ClientRuntime.mapped("acd$1", "net.minecraft.class_8710$1",
                "net.minecraft.network.protocol.common.custom.CustomPacketPayload$1");
        Object inner = null;
        for (Field f : outer.getClass().getDeclaredFields()) {
            f.setAccessible(true);
            Object v = f.get(outer);
            if (v != null && v.getClass().getName().equals(innerType)) {
                inner = v;
                break;
            }
        }
        if (inner == null) {
            throw new IllegalStateException("no " + innerType + " field inside " + outer.getClass().getName());
        }
        Field mapField = null;
        for (Field f : inner.getClass().getDeclaredFields()) {
            if (Map.class.isAssignableFrom(f.getType())) {
                mapField = f;
                break;
            }
        }
        if (mapField == null) {
            throw new IllegalStateException("no Map field inside " + innerType);
        }
        mapField.setAccessible(true);
        @SuppressWarnings("unchecked")
        Map<Object, Object> old = (Map<Object, Object>) mapField.get(inner);
        Map<Object, Object> fresh = new HashMap<>(old);
        fresh.put(ch.id, ch.codec);
        mapField.set(inner, fresh);
    }

    private static Object newCodec(final Object type) {
        return Proxy.newProxyInstance(cCodec.getClassLoader(), new Class<?>[] {cCodec},
                new InvocationHandler() {
                    @Override
                    public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
                        String name = method.getName();
                        if ("encode".equals(name) && args != null && args.length == 2) {
                            byte[] data = payloadBytes(args[1]);
                            if (data == null) {
                                System.out.println("[astrium-net] codec.encode: payload not ours,"
                                        + " writing 0 bytes");
                                return null;
                            }
                            mWriteBytes.invoke(args[0], data);
                            return null;
                        }
                        if ("decode".equals(name) && args != null && args.length == 1) {
                            int n = (Integer) mReadableBytes.invoke(args[0]);
                            byte[] data = new byte[n];
                            if (n > 0) {
                                mReadBytes.invoke(args[0], data);
                            }
                            return newPayload(type, data);
                        }
                        if ("toString".equals(name)) {
                            return "AstriumStreamCodec";
                        }
                        if ("hashCode".equals(name)) {
                            return System.identityHashCode(proxy);
                        }
                        if ("equals".equals(name)) {
                            return proxy == (args == null ? null : args[0]);
                        }
                        return null;
                    }
                });
    }

    private static Object newPayload(Object type, byte[] data) {
        return Proxy.newProxyInstance(cPayload.getClassLoader(), new Class<?>[] {cPayload},
                new Payload(type, data));
    }

    private static byte[] payloadBytes(Object payload) {
        if (payload != null && Proxy.isProxyClass(payload.getClass())) {
            InvocationHandler handler = Proxy.getInvocationHandler(payload);
            if (handler instanceof Payload) {
                return ((Payload) handler).bytes;
            }
        }
        return null;
    }

    /** The packet owns the payload proxy, which owns its bytes for every encoding attempt. */
    private static final class Payload implements InvocationHandler {
        private final Object type;
        private final byte[] bytes;

        private Payload(Object type, byte[] bytes) {
            this.type = type;
            this.bytes = bytes.clone();
        }

        @Override
        public Object invoke(Object proxy, Method method, Object[] args) {
            if (method.equals(mPayloadType)) {
                return type;
            }
            switch (method.getName()) {
                case "toString": return "AstriumPayload[" + bytes.length + "B]";
                case "hashCode": return System.identityHashCode(proxy);
                case "equals": return proxy == args[0];
                default: throw new UnsupportedOperationException(method.toString());
            }
        }
    }

    private static Object newBuffer() throws Exception {
        return mBufferFactory.invoke(null);
    }

    // =====================================================================================
    // Helpers
    // =====================================================================================

    private static String normalize(String channel) {
        if (channel == null) {
            return null;
        }
        String name = channel.trim();
        if (name.isEmpty()) {
            return null;
        }
        if (name.indexOf(':') < 0) {
            name = "astrium:" + name;
        }
        return name;
    }

    private static byte[] extractStringBytes(Object payload) {
        try {
            for (Field f : payload.getClass().getDeclaredFields()) {
                if (f.getType() == String.class) {
                    f.setAccessible(true);
                    Object v = f.get(payload);
                    if (v instanceof String) {
                        return ((String) v).getBytes(StandardCharsets.UTF_8);
                    }
                }
            }
        } catch (Throwable ignored) {
            // best effort only
        }
        return null;
    }

    private static void isolate(String channel, Throwable t) {
        long n = ISOLATED.incrementAndGet();
        System.err.println("[astrium-net] ISOLATED exception in receiver for channel " + channel
                + " (caught, client continues) #" + n + ": " + t);
        if (n <= 4) {
            t.printStackTrace(System.err);
        }
    }

    private static void fail(String where, Throwable t) {
        System.err.println("[astrium-net] FAILURE in " + where + ": " + t);
        if (failure == null) {
            failure = t;
        }
        t.printStackTrace(System.err);
    }

    private static String rootCause(Throwable t) {
        if (t == null) {
            return "none";
        }
        Throwable cur = t;
        while (cur.getCause() != null && cur.getCause() != cur) {
            cur = cur.getCause();
        }
        return cur.getClass().getName() + ": " + cur.getMessage();
    }

    private static final class Channel {
        final String name;
        Object id;
        Object type;
        Object codec;
        boolean registered;

        Channel(String name, Object id, Object type, Object codec) {
            this.name = name;
            this.id = id;
            this.type = type;
            this.codec = codec;
        }
    }
}
