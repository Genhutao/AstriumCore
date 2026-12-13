package fixture.echo;

import astrium.Networking;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicReference;

/** Deliberately opens no game window and runs without a server. */
public final class OfflineBindings {
    public static void main(String[] args) throws Exception {
        byte[] challenge = EchoBytes.challenge();
        byte[] registration = (EchoBytes.CHANNEL + "\0").getBytes(StandardCharsets.UTF_8);
        AtomicReference<byte[]> delivered = new AtomicReference<>();
        Networking.registerReceiver(EchoBytes.CHANNEL, delivered::set);
        check(Networking.status().startsWith("ready=true"), Networking.status());
        Class<?> payloadType = Class.forName("acd");
        Class<?> wrapper = Class.forName("wx");
        Class<?> bufferType = Class.forName("io.netty.buffer.ByteBuf");
        Class<?> codecType = Class.forName("aao");
        Class<?> serverbound = Class.forName("aby");
        Class<?> clientbound = Class.forName("abi");
        Class<?> hia = Class.forName("hia", false, OfflineBindings.class.getClassLoader());
        Class<?> hig = Class.forName("hig", false, OfflineBindings.class.getClassLoader());
        hia.getMethod("b", Class.forName("aay"));
        hia.getDeclaredMethod("a", clientbound);
        hig.getDeclaredMethod("a", payloadType);
        Class.forName("gfj", false, OfflineBindings.class.getClassLoader()).getDeclaredMethod("x");
        System.out.println("[offline-bindings] verified official send, custom-payload handler and tick signatures");

        Method ensure = declared(Networking.class, "ensureChannel", String.class);
        Method create = declared(Networking.class, "newPayload", Object.class, byte[].class);
        Method dispatch = declared(Networking.class, "dispatch", Object.class);
        Method encode = codecType.getMethod("encode", Object.class, Object.class);
        Method decode = codecType.getMethod("decode", Object.class);
        for (String channel : new String[] {EchoBytes.REGISTER, EchoBytes.CHANNEL}) {
            byte[] bytes = channel.equals(EchoBytes.REGISTER) ? registration : challenge;
            Object binding = ensure.invoke(null, channel);
            var type = binding.getClass().getDeclaredField("type");
            type.setAccessible(true);
            Object payload = create.invoke(null, type.get(binding), bytes);
            for (Class<?> packetType : new Class<?>[] {serverbound, clientbound}) {
                Object raw = Class.forName("io.netty.buffer.Unpooled").getMethod("buffer").invoke(null);
                try {
                    Object buf = wrapper.getConstructor(bufferType).newInstance(raw);
                    Object codec = packetType.getField("a").get(null);
                    Object packet = packetType.getConstructor(payloadType).newInstance(payload);
                    encode.invoke(codec, buf, packet);
                    byte[] channelBytes = channel.getBytes(StandardCharsets.UTF_8);
                    byte[] expected = new byte[1 + channelBytes.length + bytes.length];
                    expected[0] = (byte) channelBytes.length;
                    System.arraycopy(channelBytes, 0, expected, 1, channelBytes.length);
                    System.arraycopy(bytes, 0, expected, 1 + channelBytes.length, bytes.length);
                    byte[] encoded = new byte[(int) bufferType.getMethod("writerIndex").invoke(raw)];
                    bufferType.getMethod("getBytes", int.class, byte[].class).invoke(raw, 0, encoded);
                    check(Arrays.equals(encoded, expected), packetType + " " + channel + " encoded bytes differ");
                    if (channel.equals(EchoBytes.CHANNEL) && packetType == clientbound) {
                        Object decoded = decode.invoke(codec, buf);
                        dispatch.invoke(null, clientbound.getMethod("b").invoke(decoded));
                        check(Arrays.equals(delivered.get(), bytes), "clientbound decoder/dispatch changed bytes");
                    }
                    System.out.println("[offline-bindings] " + packetType.getName() + " " + channel + " "
                            + EchoBytes.describe(encoded));
                } finally {
                    bufferType.getMethod("release").invoke(raw);
                }
            }
        }
        System.out.println("[offline-bindings] PASS official packet codecs and local receiver dispatch");
    }

    private static Method declared(Class<?> owner, String name, Class<?>... types) throws Exception {
        Method method = owner.getDeclaredMethod(name, types);
        method.setAccessible(true);
        return method;
    }

    private static void check(boolean condition, String detail) {
        if (!condition) {
            throw new AssertionError(detail);
        }
    }
}
