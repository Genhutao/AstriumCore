package nettyprobe;

import com.mojang.serialization.Codec;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufUtil;
import io.netty.buffer.Unpooled;
import io.netty.handler.codec.DecoderException;
import io.netty.handler.codec.EncoderException;
import io.netty.util.IllegalReferenceCountException;
import io.netty.util.ReferenceCounted;
import java.nio.ByteBuffer;
import java.nio.ReadOnlyBufferException;
import java.time.Instant;
import java.util.Arrays;
import java.util.BitSet;
import java.util.List;
import java.util.UUID;
import net.minecraft.class_2540;
import net.minecraft.class_2960;
import net.minecraft.class_5455;
import net.minecraft.class_9129;
import net.minecraft.class_9141;
import net.minecraft.class_9142;

/** Both a standalone verifier (-Xverify:all) and a strict Fabric mod entrypoint. */
public final class ShadowNettyProbe {
    private static int checks;

    private static void require(boolean valid, String label) {
        if (!valid) throw new AssertionError(label);
        checks++;
    }

    private static void rejects(Class<? extends RuntimeException> type, Runnable task) {
        try {
            task.run();
        } catch (RuntimeException error) {
            require(type == error.getClass(), "expected " + type + ", got " + error);
            return;
        }
        throw new AssertionError("expected " + type);
    }

    private static void delegate(ByteBuf source) {
        var buf = new class_2540(source);
        ByteBuf netty = buf;
        ReferenceCounted refs = buf;
        try {
            require(buf.unwrap() == source && source.refCnt() == 1, "borrow, not copy or retain");
            require(buf.isDirect() == source.isDirect() && buf.alloc() == source.alloc(), "storage");
            require(buf.method_52992(32).method_53002(0x12345678) == buf, "mapped fluent API");
            require(netty.writeShortLE(0x3456).writeBoolean(true) == buf, "ByteBuf bridges");
            require(source.writerIndex() == 7 && source.getInt(0) == 0x12345678, "visible to source");
            require(netty.markReaderIndex() == buf && source.readInt() == 0x12345678, "shared read");
            require(buf.readerIndex() == 4 && buf.readUnsignedShortLE() == 0x3456 && buf.readBoolean(), "LE");
            require(buf.method_52933() == buf && source.readerIndex() == 0, "shared mark/reset");
            ByteBuf view = buf.readSlice(4);
            require(view.refCnt() == 1 && source.readerIndex() == 4, "slice borrows, advances source");
            view.setInt(0, 17);
            require(source.getInt(0) == 17 && buf.nioBuffer(0, 4).getInt() == 17, "slice shares storage");
            ByteBuf duplicate = buf.duplicate();
            duplicate.readByte();
            require(duplicate.readerIndex() == 5 && buf.readerIndex() == 4, "independent duplicate cursor");
            ByteBuf copy = buf.copy(0, 4);
            try {
                source.setInt(0, 18);
                require(copy.readInt() == 17 && view.getInt(0) == 18, "copy independent of slice");
            } finally { copy.release(); }
            require(buf.method_52931() == buf && source.writerIndex() == 0, "clear shared indices");
            netty.writeBytes(ByteBuffer.wrap(new byte[]{4, 5, 6}));
            require(Arrays.equals(ByteBufUtil.getBytes(buf), new byte[]{4, 5, 6}), "Architectury saveExtra");
            require(refs.retain(2).touch("probe") == buf && source.refCnt() == 3, "ReferenceCounted bridges");
            require(!buf.release(2) && source.refCnt() == 1, "counted release");
            require(buf.method_52938().method_52939() == buf && !source.release(), "mapped retain/touch");
            ByteBuf kept = buf.readRetainedSlice(2);
            try {
                require(source.refCnt() == 2 && !buf.release(), "retained slice owns reference");
                require(kept.readUnsignedShort() == 0x0405, "retained slice outlives wrapper release");
            } finally { kept.release(); }
            require(source.refCnt() == 0 && buf.refCnt() == 0, "last owner releases storage");
            rejects(IllegalReferenceCountException.class, () -> buf.getByte(0));
            rejects(IllegalReferenceCountException.class, buf::release);
        } finally {
            if (source.refCnt() > 0) source.release(source.refCnt());
        }
    }

    private static void wire(class_2540 b) {
        b.method_10804(300).method_10804(-1).method_10788("中", 1);
        require(ByteBufUtil.hexDump(b).equals("ac02ffffffff0f03e4b8ad"), "independent wire vector");
        require(b.method_10816() == 300 && b.method_10816() == -1 && b.method_10800(1).equals("中"), "decoded wire vector");
        for (int n : new int[]{0, 127, 128, 16383, 16384, Integer.MAX_VALUE, Integer.MIN_VALUE}) {
            require(b.method_10804(n).method_10816() == n, "VarInt boundary " + n);
        }
        for (long n : new long[]{0, 128, 1L << 49, Long.MAX_VALUE, Long.MIN_VALUE, -1}) {
            require(b.method_10791(n).method_10792() == n, "VarLong boundary " + n);
        }
        UUID uuid = UUID.fromString("12345678-9abc-def0-0123-456789abcdef");
        Instant time = Instant.ofEpochMilli(-42);
        byte[] bytes = {0, -1, 17};
        int[] ints = {3, 150, -1};
        long[] longs = {1L << 50, -1L};
        b.method_10814("α🌲").method_10797(uuid).method_10813(bytes).method_10806(ints).method_10789(longs);
        b.method_44115(time);
        require(b.method_19772().equals("α🌲") && b.method_10790().equals(uuid), "UTF-8 and UUID");
        require(Arrays.equals(b.method_10795(), bytes) && Arrays.equals(b.method_10787(), ints)
                && Arrays.equals(b.method_33134(), longs) && b.method_44118().equals(time), "arrays and instant");
        var bits = BitSet.valueOf(new long[]{257});
        b.method_46252(bits, 10);
        require(b.readableBytes() == 2 && bits.equals(b.method_46254(10)), "fixed bit set");
        b.method_49395(Codec.INT, 145);
        require(b.method_49394(Codec.INT) == 145, "DFU JSON codec");
        var values = List.of(3, 130, -91);
        b.method_34062(values, new class_9142() {
            @Override public void encode(Object buf, Object value) { ((class_2540) buf).method_10804((int) value); }
        });
        require(values.equals(b.method_34066(new class_9141() {
            @Override public Object decode(Object buf) { return ((class_2540) buf).method_10816(); }
        })) && !b.isReadable(), "collection/stream codecs");
    }

    private static void registry(boolean hosted) {
        var access = new class_5455() {};
        var source = Unpooled.buffer();
        try {
            var parent = new class_2540(source);
            var buf = new class_9129(parent, access);
            require(buf.method_56349() == access && buf.unwrap() == parent, "AttachmentChange constructor");
            var decorated = class_9129.method_56350(access).apply(source);
            require(decorated.method_56349() == access && decorated.unwrap() == source, "decorator captures registry");
            require(buf.method_52964(true) == buf && decorated.readBoolean(), "nested shared bytes");
            require(source.refCnt() == 1, "no implicit registry retain");
            wire(buf);
            if (hosted) {
                var id = class_2960.method_60654("nettyprobe:payload");
                require(buf.method_10812(id).method_10810().equals(id), "host Identifier roundtrip");
            }
            require(buf.release() && decorated.refCnt() == 0, "nested release");
        } finally {
            if (source.refCnt() > 0) source.release(source.refCnt());
        }
    }

    private static void errors() {
        var b = new class_2540(Unpooled.buffer());
        try {
            b.method_52997(128);
            rejects(IndexOutOfBoundsException.class, b::method_10816);
            b.method_52983(new byte[]{-1, -1, -1, -1, -1, 0, 42});
            rejects(RuntimeException.class, b::method_10816);
            require(b.readUnsignedByte() == 42, "VarInt error boundary");
            b.method_10804(-1);
            rejects(DecoderException.class, b::method_19772);
            b.method_10804(9);
            rejects(DecoderException.class, b::method_19772);
            rejects(EncoderException.class, () -> b.method_10788("too long", 2));
            b.method_10804(4);
            rejects(DecoderException.class, () -> b.method_10803(3));
            b.method_10813(new byte[]{42});
            rejects(DecoderException.class, b::method_44119);
            rejects(IndexOutOfBoundsException.class, () -> b.readRetainedSlice(1));
            rejects(ReadOnlyBufferException.class, () -> new class_2540(b.asReadOnly()).method_52997(0));
            require(!b.isReadable() && b.refCnt() == 1, "error paths preserve ownership");
        } finally { b.release(); }
    }

    private static void run(boolean hosted) {
        delegate(Unpooled.buffer(1));
        delegate(Unpooled.directBuffer(1));
        registry(hosted);
        errors();
        System.out.println("[shadow-netty] PASS checks=" + checks + " hosted=" + hosted);
    }

    public static void main(String[] args) { run(false); }
    public static void check() { run(true); }
}
