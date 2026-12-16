package net.minecraft;

import io.netty.buffer.ByteBuf;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.function.Function;

/** Serializer identity is stable across a Fabric reorder. Stream methods operate on the caller's buffer. */
public class ShadowEntityDataSerializer implements class_2941.class_7394 {
    public final class_9139 streamCodec;

    public ShadowEntityDataSerializer(class_9139 streamCodec) { this.streamCodec = streamCodec; }
    @Override public class_9139 codec() { return streamCodec; }
    @Override public Object method_12714(Object value) { return value; }

    static class_2941 builtin(String name) {
        var codec = new Wire(name);
        if (name.equals("ITEM_STACK")) {
            return new class_2941() {
                @Override public class_9139 codec() { return codec; }
                @Override public Object method_12714(Object value) { return ((class_1799)value).method_7972(); }
            };
        }
        return class_2941.method_56031(codec);
    }

    static class_9139 of(class_9142 writer, class_9141 reader) {
        return new class_9139() {
            @Override public void encode(Object buf, Object value) { writer.encode(buf, value); }
            @Override public Object decode(Object buf) { return reader.decode(buf); }
        };
    }

    static class_9139 ofMember(class_9143 writer, class_9141 reader) {
        return new class_9139() {
            @Override public void encode(Object buf, Object value) { writer.encode(value, buf); }
            @Override public Object decode(Object buf) { return reader.decode(buf); }
        };
    }

    @SuppressWarnings("unchecked")
    static class_9139 mapped(class_9139 codec, Function read, Function write) {
        return new class_9139() {
            @Override public void encode(Object buf, Object value) { codec.encode(buf, write.apply(value)); }
            @Override public Object decode(Object buf) { return read.apply(codec.decode(buf)); }
        };
    }

    static class_9139 unit(Object constant) {
        return new class_9139() {
            @Override public void encode(Object buf, Object value) {
                if (!java.util.Objects.equals(value, constant)) throw new IllegalStateException("Expected " + constant + " but got " + value);
            }
            @Override public Object decode(Object buf) { return constant; }
        };
    }

    private record Wire(String name) implements class_9139 {
        // Class_2540 is replaced with the real ByteBuf facade *after* javac. Use ByteBuf
        // directly here, including for heap/direct buffers supplied without the facade.
        private static void pos(ByteBuf buf, class_2338 p) {
            buf.writeLong(((p.method_10263() & 0x3ffffffL) << 38) | ((p.method_10260() & 0x3ffffffL) << 12)
                    | (p.method_10264() & 4095L));
        }

        private static class_2338 pos(ByteBuf buf) {
            long n = buf.readLong();
            return new class_2338((int)(n >> 38), (int)(n << 52 >> 52), (int)(n << 26 >> 38));
        }

        private UnsupportedOperationException missing() {
            return new UnsupportedOperationException("Missing entity data wire codec: " + name);
        }

        @Override public void encode(Object buffer, Object value) {
            ByteBuf b = (ByteBuf)buffer;
            switch (name) {
                case "BYTE" -> b.writeByte((Byte)value);
                case "INT" -> class_8703.method_53017(b, (Integer)value);
                case "LONG" -> class_8704.method_53021(b, (Long)value);
                case "FLOAT" -> b.writeFloat((Float)value);
                case "BOOLEAN" -> b.writeBoolean((Boolean)value);
                case "STRING" -> {
                    String s = (String)value;
                    if (s.length() > 32767) throw new io.netty.handler.codec.EncoderException("Entity string too long");
                    class_8703.method_53017(b, io.netty.buffer.ByteBufUtil.utf8Bytes(s));
                    io.netty.buffer.ByteBufUtil.writeUtf8(b, s);
                }
                case "BLOCK_POS" -> pos(b, (class_2338)value);
                case "OPTIONAL_BLOCK_POS" -> {
                    Optional<?> opt = (Optional<?>)value;
                    b.writeBoolean(opt.isPresent());
                    if (opt.isPresent()) pos(b, (class_2338)opt.get());
                }
                case "OPTIONAL_UNSIGNED_INT" -> class_8703.method_53017(b, ((OptionalInt)value).orElse(-1) + 1);
                case "DIRECTION" -> class_8703.method_53017(b, ((class_2350)value).ordinal());
                case "POSE" -> class_8703.method_53017(b, ((class_4050)value).ordinal());
                case "HUMANOID_ARM" -> class_8703.method_53017(b, ((class_1306)value).ordinal());
                case "ROTATIONS" -> {
                    var r = (class_2379)value;
                    b.writeFloat(r.comp_3776).writeFloat(r.comp_3777).writeFloat(r.comp_3778);
                }
                case "VECTOR3" -> {
                    var v = (org.joml.Vector3fc)value;
                    b.writeFloat(v.x()).writeFloat(v.y()).writeFloat(v.z());
                }
                case "QUATERNION" -> {
                    var q = (org.joml.Quaternionfc)value;
                    b.writeFloat(q.x()).writeFloat(q.y()).writeFloat(q.z()).writeFloat(q.w());
                }
                default -> throw missing();
            }
        }

        @Override public Object decode(Object buffer) {
            ByteBuf b = (ByteBuf)buffer;
            return switch (name) {
                case "BYTE" -> b.readByte();
                case "INT" -> class_8703.method_53016(b);
                case "LONG" -> class_8704.method_53020(b);
                case "FLOAT" -> b.readFloat();
                case "BOOLEAN" -> b.readBoolean();
                case "STRING" -> {
                    int n = class_8703.method_53016(b);
                    if (n < 0 || n > 32767 * 3 || n > b.readableBytes())
                        throw new io.netty.handler.codec.DecoderException("Invalid entity string length: " + n);
                    String s = b.toString(b.readerIndex(), n, java.nio.charset.StandardCharsets.UTF_8);
                    b.skipBytes(n);
                    if (s.length() > 32767) throw new io.netty.handler.codec.DecoderException("Entity string too long");
                    yield s;
                }
                case "BLOCK_POS" -> pos(b);
                case "OPTIONAL_BLOCK_POS" -> b.readBoolean() ? Optional.of(pos(b)) : Optional.empty();
                case "OPTIONAL_UNSIGNED_INT" -> {
                    int id = class_8703.method_53016(b);
                    yield id == 0 ? OptionalInt.empty() : OptionalInt.of(id - 1);
                }
                case "DIRECTION" -> class_2350.shadowFromOrdinal(Math.floorMod(class_8703.method_53016(b), 6));
                case "POSE" -> {
                    int id = class_8703.method_53016(b);
                    yield class_4050.shadowFromOrdinal(id >= 0 && id < 18 ? id : 0);
                }
                case "HUMANOID_ARM" -> class_1306.shadowFromOrdinal(class_8703.method_53016(b) == 1 ? 1 : 0);
                case "ROTATIONS" -> new class_2379(b.readFloat(), b.readFloat(), b.readFloat());
                case "VECTOR3" -> new org.joml.Vector3f(b.readFloat(), b.readFloat(), b.readFloat());
                case "QUATERNION" -> new org.joml.Quaternionf(b.readFloat(), b.readFloat(), b.readFloat(), b.readFloat());
                default -> throw missing();
            };
        }
    }
}
