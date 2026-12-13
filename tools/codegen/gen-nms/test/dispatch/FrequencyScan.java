import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

/**
 * NMS method-usage frequency scanner for the shadow dispatch expansion (M-A, dispatch ABI v2).
 *
 * <p>Scans the constant pool + bytecode of every class in the given jars with ASM and counts
 * every invoke instruction ({@code INVOKEVIRTUAL/INVOKESTATIC/INVOKEINTERFACE/INVOKESPECIAL})
 * whose owner is under {@code net/minecraft/}.  The result is the real usage matrix of the
 * server jar itself (the API surface a mod calls), plus a separate "external caller" count for
 * classes outside {@code net/minecraft/} (plugin / library jars in the test server).</p>
 *
 * <p>Usage: {@code java -cp <asm.jar>:. FrequencyScan <out.tsv> <jar>...}</p>
 *
 * <p>Output TSV columns: {@code owner \t name \t desc \t calls \t callerClasses \t
 * externalCalls \t externalCallerClasses}.  Sorted by calls desc, then key asc.</p>
 */
public final class FrequencyScan {

    private static final class Counter {
        long calls;
        long externalCalls;
        final TreeSet<String> callers = new TreeSet<>();
        final TreeSet<String> externalCallers = new TreeSet<>();
    }

    private FrequencyScan() {
    }

    public static void main(String[] args) throws IOException {
        if (args.length < 2) {
            System.err.println("usage: FrequencyScan <out.tsv> <jar>...");
            System.exit(2);
        }
        final Path out = Paths.get(args[0]);
        final Map<String, Counter> counts = new TreeMap<>();
        final long[] totals = new long[3]; // classes, invoke-instructions, nms invokes
        for (int i = 1; i < args.length; i++) {
            final Path jar = Paths.get(args[i]);
            System.out.println("[scan] " + jar);
            try (ZipFile zip = new ZipFile(jar.toFile())) {
                final Enumeration<? extends ZipEntry> entries = zip.entries();
                while (entries.hasMoreElements()) {
                    final ZipEntry entry = entries.nextElement();
                    final String name = entry.getName();
                    if (!name.endsWith(".class") || name.endsWith("module-info.class")) {
                        continue;
                    }
                    final byte[] bytes;
                    try (InputStream in = zip.getInputStream(entry)) {
                        bytes = in.readAllBytes();
                    }
                    final String caller = name.substring(0, name.length() - ".class".length())
                            .replace('.', '/');
                    totals[0]++;
                    final ClassReader reader = new ClassReader(bytes);
                    reader.accept(new ClassVisitor(Opcodes.ASM9) {
                        @Override
                        public MethodVisitor visitMethod(int access, String methodName,
                                String descriptor, String signature, String[] exceptions) {
                            return new MethodVisitor(Opcodes.ASM9) {
                                @Override
                                public void visitMethodInsn(int opcode, String owner,
                                        String name2, String desc, boolean itf) {
                                    totals[1]++;
                                    if (!owner.startsWith("net/minecraft/")) {
                                        return;
                                    }
                                    totals[2]++;
                                    final String key = owner + '#' + name2 + ':' + desc;
                                    final Counter counter =
                                            counts.computeIfAbsent(key, k -> new Counter());
                                    counter.calls++;
                                    counter.callers.add(caller);
                                    if (!caller.startsWith("net/minecraft/")) {
                                        counter.externalCalls++;
                                        counter.externalCallers.add(caller);
                                    }
                                }
                            };
                        }
                    }, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
                }
            }
        }
        final List<Map.Entry<String, Counter>> rows = new ArrayList<>(counts.entrySet());
        rows.sort((a, b) -> {
            final int byCalls = Long.compare(b.getValue().calls, a.getValue().calls);
            return byCalls != 0 ? byCalls : a.getKey().compareTo(b.getKey());
        });
        Files.createDirectories(out.toAbsolutePath().getParent());
        try (PrintWriter writer = new PrintWriter(Files.newBufferedWriter(out,
                StandardCharsets.UTF_8))) {
            writer.println("# owner\tname\tdesc\tcalls\tcallerClasses\texternalCalls"
                    + "\texternalCallerClasses");
            for (Map.Entry<String, Counter> row : rows) {
                final int hash = row.getKey().indexOf('#');
                final int colon = row.getKey().indexOf(':', hash);
                final String owner = row.getKey().substring(0, hash);
                final String name = row.getKey().substring(hash + 1, colon);
                final String desc = row.getKey().substring(colon + 1);
                final Counter c = row.getValue();
                writer.println(owner + '\t' + name + '\t' + desc + '\t' + c.calls + '\t'
                        + c.callers.size() + '\t' + c.externalCalls + '\t'
                        + c.externalCallers.size());
            }
        }
        System.out.println("[scan] classes=" + totals[0] + " invoke-instructions=" + totals[1]
                + " nms-invokes=" + totals[2] + " distinct-nms-methods=" + rows.size());
        System.out.println("[scan] -> " + out.toAbsolutePath());
    }

    /** Reads the "# owner name desc ..." header line of a mapping-ish tsv (diagnostics). */
    static List<String> head(Path path, int n) throws IOException {
        final List<String> lines = new ArrayList<>();
        try (BufferedReader reader = Files.newBufferedReader(path, StandardCharsets.UTF_8)) {
            String line;
            while (lines.size() < n && (line = reader.readLine()) != null) {
                lines.add(line);
            }
        }
        return lines;
    }
}
