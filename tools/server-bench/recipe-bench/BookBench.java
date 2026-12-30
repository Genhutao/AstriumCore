import com.mcchajian.rt.recipe.RecipeBook;
import com.mcchajian.rt.recipe.RecipeBookDisplays;
import java.lang.management.ManagementFactory;
import java.util.Arrays;

/** Run in a fresh JVM per fork. Consume the complete encoded packets in every iteration. */
public final class BookBench {
    private static volatile int bytes;
    private static volatile long hash;

    private static boolean send(byte[] packet) {
        bytes += packet.length;
        hash = hash * 31 + Arrays.hashCode(packet);
        return true;
    }

    public static void main(String[] args) {
        var ids = RecipeBookDisplays.allIds();
        var book = new RecipeBook();
        var bean = (com.sun.management.ThreadMXBean) ManagementFactory.getThreadMXBean();
        if (!bean.isThreadAllocatedMemorySupported()) throw new UnsupportedOperationException("No allocation counters");
        if (!bean.isThreadAllocatedMemoryEnabled()) bean.setThreadAllocatedMemoryEnabled(true);
        long tid = Thread.currentThread().threadId();
        long[] samples = new long[51], allocations = new long[51];
        for (int i = -20; i < samples.length; i++) {
            long base = bean.getThreadAllocatedBytes(tid);
            long start = System.nanoTime();
            int added = book.learn(ids, BookBench::send);
            int removed = book.forget(ids, BookBench::send);
            long elapsed = System.nanoTime() - start;
            long used = bean.getThreadAllocatedBytes(tid) - base;
            if (added != 1458 || removed != added || !book.knownIds().isEmpty()) throw new AssertionError();
            if (i >= 0) {
                samples[i] = elapsed;
                allocations[i] = used;
            }
        }
        Arrays.sort(samples);
        Arrays.sort(allocations);
        System.out.println("p50_ns=" + samples[25] + " p95_ns=" + samples[48]
                + " alloc=" + allocations[25] + " bytes=" + bytes + " hash=" + hash);
    }
}
