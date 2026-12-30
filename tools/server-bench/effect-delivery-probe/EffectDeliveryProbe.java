package org.astrium.probe;

import com.mcchajian.rt.NativeBridge;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.plugin.java.JavaPlugin;

/** Timing covers the synchronous JNI and enqueue boundary, excluding network reads. */
public final class EffectDeliveryProbe extends JavaPlugin {
    private static final int STOP = 0x75;
    private static final byte[] SINGLE = sound("probe:single");
    private static final byte[] SHARED = sound("probe:shared");
    private static final byte[] MARKER = sound("probe:marker");

    private static byte[] sound(String name) {
        byte[] key = name.getBytes(StandardCharsets.UTF_8);
        byte[] packet = new byte[key.length + 2];
        packet[0] = 2;
        packet[1] = (byte) key.length;
        System.arraycopy(key, 0, packet, 2, key.length);
        return packet;
    }

    private static int batch(int[] ids, int count, int dim, byte[] payload) {
        return NativeBridge.sendPlayPacketInDimensionBatch(ids, count, dim, STOP, payload);
    }

    private static void verify(int expected, int value) {
        if (expected != value) throw new IllegalStateException("expected " + expected + ", got " + value);
    }

    private static void validate(int[] ids) {
        int limit = NativeBridge.PLAY_DIMENSION_BATCH_LIMIT;
        verify(0, batch(ids, 0, 0, SHARED));
        verify(-1, batch(null, 0, 0, SHARED));
        verify(-1, batch(ids, -1, 0, SHARED));
        verify(-1, batch(ids, ids.length + 1, 0, SHARED));
        verify(-1, batch(new int[limit + 1], limit + 1, 0, SHARED));
        verify(-1, batch(ids, ids.length, -1, SHARED));
        verify(-1, batch(ids, ids.length, 3, SHARED));
        verify(-1, batch(ids, ids.length, 0, null));
        verify(-1, batch(new int[] {ids[0], 0}, 2, 0, SHARED));
        verify(-1, NativeBridge.sendPlayPacketInDimensionBatch(ids, ids.length, 0, -1, SHARED));
        verify(0, batch(ids, ids.length, 1, SHARED));
        verify(0, batch(ids, ids.length, 2, SHARED));
        verify(1, batch(new int[] {Integer.MAX_VALUE, ids[0], ids[0]}, 3, 0, SHARED));
        int[] repeated = new int[limit];
        for (int i = 0; i < limit; i++) repeated[i] = ids[i % ids.length];
        verify(ids.length, batch(repeated, limit, 0, SHARED));
        verify(2, batch(ids, 2, 0, SHARED));
    }

    private static long run(int[] ids, int count, int events, boolean grouped) {
        int total = 0;
        long start = System.nanoTime();
        if (grouped) {
            for (int i = 0; i < events; ++i) total += batch(ids, count, 0, SHARED);
        } else {
            for (int i = 0; i < events; ++i) {
                for (int n = 0; n < count; ++n) {
                    total += NativeBridge.sendPlayPacketInDimension(ids[n], 0, STOP, SINGLE);
                }
            }
        }
        long elapsed = System.nanoTime() - start;
        verify(count * events, total);
        return elapsed;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        try {
            int[] ids = new int[4];
            for (int i = 0; i < ids.length; ++i) {
                ids[i] = getServer().getPlayerExact("Probe" + (char) ('A' + i)).getEntityId();
            }
            if (args.length == 1 && "check".equals(args[0])) {
                verify(4, (int) Arrays.stream(ids).distinct().count());
                validate(ids);
                verify(4, batch(ids, 4, 0, MARKER));
                sender.sendMessage("EFFECTBENCH checked");
            } else {
                int n = Integer.parseInt(args[0]), events = Integer.parseInt(args[1]);
                if (n < 2 || n > 4 || events < 1 || events > 128) throw new IllegalArgumentException("range");
                boolean grouped = "batch".equals(args[2]);
                if (!grouped && !"single".equals(args[2])) throw new IllegalArgumentException("mode");
                long elapsed = run(ids, n, events, grouped);
                verify(4, batch(ids, 4, 0, MARKER));
                sender.sendMessage("EFFECTBENCH " + args[2] + "=" + elapsed);
            }
        } catch (RuntimeException | LinkageError e) {
            sender.sendMessage("EFFECTBENCH failed " + e);
        }
        return true;
    }
}
