import com.sun.tools.attach.VirtualMachine;

import java.io.BufferedWriter;
import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import javax.management.MBeanServerConnection;
import javax.management.ObjectName;
import javax.management.remote.JMXConnector;
import javax.management.remote.JMXConnectorFactory;
import javax.management.remote.JMXServiceURL;

/** Captures the raw 1.21.11 tick ring from the requested local benchmark JVM. */
public final class MojangTickSampler {
    private static final int RING_LENGTH = 100;
    private static final long MAX_DURATION_MS = 3_600_000;
    private static final long MIN_POLL_MS = 50;
    private static final long MAX_POLL_MS = 60_000;
    private static final long MAX_SNAPSHOTS = 20_000;
    private static final long SETUP_AND_CLOSE_TIMEOUT_MS = 20_000;
    private static final String SERVER_MBEAN = "net.minecraft.server:type=Server";
    private static final String USAGE = """
            Usage: java --add-modules jdk.attach MojangTickSampler.java \\
              --pid PID --duration-ms N --poll-ms N --output PATH
            Duration: 1-3600000 ms. Poll: 50-60000 ms. At most 20000 snapshots.
            Output is a new JSONL file, created after the first successful tickTimes read.
            Each row preserves all 100 ring slots in physical order, including startup zeros.
            A snapshot records a polling timestamp, without tick IDs or inferred sample order.
            """;

    private MojangTickSampler() {}

    public static void main(String[] args) {
        if (args.length == 1 && args[0].equals("--help")) {
            System.out.print(USAGE);
            return;
        }
        try {
            Options options = Options.parse(args);
            FutureTask<Integer> task = new FutureTask<>(() -> collect(options));
            // A stuck attach or JMX read must not leave a benchmark sidecar running indefinitely.
            Thread worker = Thread.ofPlatform().daemon().name("mojang-tick-sampler").start(task);
            try {
                int snapshots = task.get(options.durationMs + SETUP_AND_CLOSE_TIMEOUT_MS,
                        TimeUnit.MILLISECONDS);
                System.out.printf("Recorded %d snapshots from PID %d%n", snapshots, options.pid);
            } catch (TimeoutException e) {
                worker.interrupt();
                throw new IOException("Local attach or JMX capture exceeded the time limit. "
                        + "Any output is partial.", e);
            } catch (ExecutionException e) {
                throw new IOException(e.getCause().toString(), e.getCause());
            }
        } catch (IllegalArgumentException e) {
            System.err.println(e.getMessage());
            System.err.print(USAGE);
            System.exit(2);
        } catch (Exception e) {
            System.err.println("Mojang tick capture failed: " + e.getMessage());
            System.exit(1);
        }
    }

    private static int collect(Options options) throws Exception {
        ProcessHandle target = ProcessHandle.of(options.pid)
                .orElseThrow(() -> new IOException("No local process with PID " + options.pid));
        if (Files.exists(options.output)) {
            throw new IOException("Output already exists: " + options.output);
        }
        String address;
        VirtualMachine vm = VirtualMachine.attach(Long.toString(options.pid));
        try {
            String localOnly = vm.getSystemProperties()
                    .getProperty("com.sun.management.jmxremote.local.only", "true");
            if (!Boolean.parseBoolean(localOnly)) {
                throw new IOException("The target JVM has disabled local-only JMX access");
            }
            address = vm.startLocalManagementAgent();
        } finally {
            vm.detach();
        }
        if (address == null || address.isBlank()) {
            throw new IOException("The target did not provide a local JMX connector address");
        }
        ObjectName serverName = new ObjectName(SERVER_MBEAN);
        try (JMXConnector connector = JMXConnectorFactory.connect(new JMXServiceURL(address))) {
            MBeanServerConnection connection = connector.getMBeanServerConnection();
            ObjectName runtimeName = new ObjectName(ManagementFactory.RUNTIME_MXBEAN_NAME);
            Object connectedPid = connection.getAttribute(runtimeName, "Pid");
            if (!(connectedPid instanceof Long pid) || pid != options.pid || !target.isAlive()) {
                throw new IOException("JMX connector did not identify the requested local PID");
            }
            if (!connection.isRegistered(serverName)) {
                throw new IOException(SERVER_MBEAN + " is absent. Start the benchmark server with "
                        + "enable-jmx-monitoring=true and wait for readiness.");
            }
            return capture(options, target, connection, serverName);
        }
    }

    private static int capture(Options options, ProcessHandle target,
                               MBeanServerConnection connection, ObjectName serverName) throws Exception {
        long durationNanos = TimeUnit.MILLISECONDS.toNanos(options.durationMs);
        long pollNanos = TimeUnit.MILLISECONDS.toNanos(options.pollMs);
        long origin = System.nanoTime();
        Snapshot snapshot = read(connection, serverName, origin);
        int count = 0;
        // CREATE_NEW protects previous evidence even if another process races the initial existence check.
        try (BufferedWriter output = Files.newBufferedWriter(options.output,
                StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) {
            for (long next = 0; ; ) {
                if (!target.isAlive()) {
                    throw new IOException("The benchmark JVM exited during capture");
                }
                writeSnapshot(output, options.pid, count++, snapshot);
                output.flush();

                long now = System.nanoTime() - origin;
                // Skip missed intervals to avoid burst polling after a stalled read.
                next += pollNanos;
                if (next < now) {
                    next += ((now - next + pollNanos - 1) / pollNanos) * pollNanos;
                }
                if (next >= durationNanos) {
                    break;
                }
                long delay = next - (System.nanoTime() - origin);
                if (delay > 0) {
                    Thread.sleep(Duration.ofNanos(delay));
                }
                if (System.nanoTime() - origin >= durationNanos) {
                    break;
                }
                snapshot = read(connection, serverName, origin);
            }
        }
        return count;
    }

    private static Snapshot read(MBeanServerConnection connection, ObjectName serverName,
                                 long origin) throws Exception {
        Instant readUtc = Instant.now();
        long readStarted = System.nanoTime();
        Object value = connection.getAttribute(serverName, "tickTimes");
        long readNanos = System.nanoTime() - readStarted;
        if (!(value instanceof long[] slots) || slots.length != RING_LENGTH) {
            throw new IOException("Expected tickTimes to be a long[" + RING_LENGTH + "]");
        }
        return new Snapshot(readUtc, readStarted - origin, readNanos, slots);
    }

    private static void writeSnapshot(BufferedWriter output, long pid, int index, Snapshot snapshot)
            throws IOException {
        StringBuilder line = new StringBuilder(1200);
        line.append("{\"pid\":").append(pid)
                .append(",\"snapshot\":").append(index)
                .append(",\"read_utc\":\"").append(snapshot.readUtc).append('"')
                .append(",\"elapsed_ns\":").append(snapshot.elapsedNanos)
                .append(",\"read_ns\":").append(snapshot.readNanos)
                .append(",\"tick_times_ns\":[");
        for (int slot = 0; slot < snapshot.slots.length; slot++) {
            if (slot > 0) {
                line.append(',');
            }
            line.append(snapshot.slots[slot]);
        }
        output.write(line.append("]}").toString());
        output.newLine();
    }

    private record Snapshot(Instant readUtc, long elapsedNanos, long readNanos, long[] slots) {}

    private record Options(long pid, long durationMs, long pollMs, Path output) {
        private static Options parse(String[] args) {
            if (args.length != 8) {
                throw new IllegalArgumentException("Specify all four options exactly once");
            }
            long pid = 0;
            long durationMs = 0;
            long pollMs = 0;
            Path output = null;
            for (int i = 0; i < args.length; i += 2) {
                String option = args[i];
                String value = args[i + 1];
                switch (option) {
                    case "--pid" -> pid = parseNumber(option, value, pid, 1, Integer.MAX_VALUE);
                    case "--duration-ms" -> durationMs = parseNumber(option, value, durationMs, 1, MAX_DURATION_MS);
                    case "--poll-ms" -> pollMs = parseNumber(option, value, pollMs, MIN_POLL_MS, MAX_POLL_MS);
                    case "--output" -> {
                        if (output != null || value.isBlank()) {
                            throw new IllegalArgumentException("Specify a single nonempty --output path");
                        }
                        output = Path.of(value);
                    }
                    default -> throw new IllegalArgumentException("Unknown option: " + option);
                }
            }
            if (pid == 0 || durationMs == 0 || pollMs == 0 || output == null) {
                throw new IllegalArgumentException("Specify all four options exactly once");
            }
            if ((durationMs + pollMs - 1) / pollMs > MAX_SNAPSHOTS) {
                throw new IllegalArgumentException("Increase --poll-ms or reduce --duration-ms "
                        + "to stay within the snapshot limit");
            }
            return new Options(pid, durationMs, pollMs, output);
        }

        private static long parseNumber(String option, String value, long previous, long min, long max) {
            if (previous != 0) {
                throw new IllegalArgumentException("Duplicate option: " + option);
            }
            try {
                long result = Long.parseLong(value);
                if (result >= min && result <= max) {
                    return result;
                }
            } catch (NumberFormatException e) {
                // Report a single range error for malformed and out-of-range values.
            }
            throw new IllegalArgumentException(option + " requires an integer from " + min + " to " + max);
        }
    }
}
