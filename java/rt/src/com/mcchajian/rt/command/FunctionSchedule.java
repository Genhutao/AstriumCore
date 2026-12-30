package com.mcchajian.rt.command;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileTime;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.NavigableSet;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.zip.CRC32;

/**
 * Per-world absolute game-time deadlines. The caller serializes access on CommandFunctions.
 * Ordered buckets preserve insertion order among equal deadlines. Pending ticks do not scan
 * every event. A second index allows replacing or clearing one name without a full scan.
 *
 * Journal operations are written before their in-memory effects. A malformed, truncated or
 * externally replaced journal disables scheduling until reload; it is never auto-repaired.
 */
final class FunctionSchedule {
    static final String FILE = "astrium_scheduled_functions.tsv";
    private static final String HEADER = "ASTRIUM-SCHEDULE\t1";
    private static final int MAX_PENDING = 65536;
    private static final int MAX_RECORDS = 131072;
    private static final int MAX_ROW = 300;
    private static final int MAX_FILE = 40 * 1024 * 1024;
    private static final int COMPACT_AT = 1024;

    private final TreeMap<Long, LinkedHashSet<String>> times = new TreeMap<>();
    private final TreeMap<String, NavigableSet<Long>> names = new TreeMap<>();
    private final Path file;
    private int pending;
    private int records;
    private Stamp stamp;
    private String failure;

    private record Stamp(long size, FileTime modified, Object key) {}

    FunctionSchedule(Path file) {
        this.file = file;
        if (file == null) return;
        try {
            if (!Files.notExists(file, LinkOption.NOFOLLOW_LINKS)) load();
        } catch (IOException | RuntimeException invalid) {
            times.clear();
            names.clear();
            pending = 0;
            disable("Cannot load", invalid);
        }
    }

    private void disable(String action, Exception ex) {
        failure = action + " schedule journal " + file.getFileName()
                + "; scheduling disabled, existing file retained";
        System.err.println("[command] " + failure + " (" + ex.getMessage() + ")");
    }

    private void requireUsable() {
        if (failure != null) throw new IllegalStateException(failure);
    }

    boolean hasPending() { return failure == null && pending != 0; }
    int size() { return pending; }
    List<String> pendingNames() { return names.keySet().stream().limit(100).toList(); }

    long schedule(String name, long at, boolean append) {
        requireUsable();
        if (at < 0 || !validName(name)) throw new IllegalArgumentException("Invalid scheduled function");
        NavigableSet<Long> prior = names.get(name);
        if (prior != null && prior.contains(at) && (append || prior.size() == 1)) return at;
        if (pending >= MAX_PENDING && (append || prior == null)) {
            throw new IllegalStateException("Scheduled function limit exceeded (" + MAX_PENDING + ")");
        }
        persist(append ? 'A' : 'R', at, name);
        if (!append) remove(name);
        add(name, at);
        return at;
    }

    int clear(String name) {
        requireUsable();
        if (!names.containsKey(name)) return 0;
        persist('C', 0, name);
        return remove(name);
    }

    List<String> due(long now) {
        if (!hasPending() || times.firstKey() > now) return List.of();
        // Consume once before callbacks. A callback may immediately reschedule its own name.
        persist('D', now, "-");
        return drain(now);
    }

    private void add(String name, long at) {
        if (pending == MAX_PENDING || !times.computeIfAbsent(at, k -> new LinkedHashSet<>()).add(name)) {
            throw new IllegalArgumentException("Duplicate schedule entry or too many entries");
        }
        names.computeIfAbsent(name, k -> new TreeSet<>()).add(at);
        ++pending;
    }

    private int remove(String name) {
        NavigableSet<Long> prior = names.remove(name);
        if (prior == null) return 0;
        for (long at : prior) {
            LinkedHashSet<String> bucket = times.get(at);
            bucket.remove(name);
            if (bucket.isEmpty()) times.remove(at);
        }
        pending -= prior.size();
        return prior.size();
    }

    private List<String> drain(long now) {
        List<String> due = new ArrayList<>();
        while (!times.isEmpty() && times.firstKey() <= now) {
            var bucket = times.pollFirstEntry();
            for (String name : bucket.getValue()) {
                NavigableSet<Long> indexed = names.get(name);
                indexed.remove(bucket.getKey());
                if (indexed.isEmpty()) names.remove(name);
                due.add(name);
            }
        }
        pending -= due.size();
        return due;
    }

    private static boolean validName(String name) {
        return name != null && name.length() <= 255 && name.equals(CommandFunctions.functionKey(name));
    }

    private static String row(char operation, long tick, String name) {
        String body = operation + "\t" + tick + "\t" + name;
        CRC32 checksum = new CRC32();
        checksum.update(body.getBytes(StandardCharsets.US_ASCII));
        return body + '\t' + Long.toHexString(checksum.getValue()) + '\n';
    }

    private Stamp currentStamp() throws IOException {
        var attr = Files.readAttributes(file, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        if (!attr.isRegularFile() || attr.size() > MAX_FILE) throw new IOException("Invalid file or size");
        return new Stamp(attr.size(), attr.lastModifiedTime(), attr.fileKey());
    }

    private void verifyStamp() throws IOException {
        if (stamp == null ? !Files.notExists(file, LinkOption.NOFOLLOW_LINKS) : !stamp.equals(currentStamp())) {
            throw new IOException("Schedule journal changed outside the running server");
        }
    }

    private static String readLine(BufferedReader reader) throws IOException {
        StringBuilder line = new StringBuilder();
        for (int c; (c = reader.read()) >= 0; ) {
            if (c == '\n') return line.toString();
            if (line.length() >= MAX_ROW || c == '\r') throw new IOException("Invalid journal row");
            line.append((char) c);
        }
        if (line.length() != 0) throw new IOException("Truncated journal");
        return null;
    }

    private void load() throws IOException {
        stamp = currentStamp();
        long bytes = HEADER.length() + 1L;
        try (BufferedReader reader = Files.newBufferedReader(file, StandardCharsets.US_ASCII)) {
            if (!HEADER.equals(readLine(reader))) throw new IOException("Invalid header");
            String line;
            while ((line = readLine(reader)) != null) {
                if (line.length() > MAX_ROW || ++records > MAX_RECORDS) throw new IOException("Invalid journal size");
                String[] parts = line.split("\t", -1);
                if (parts.length != 4 || parts[0].length() != 1) throw new IOException("Invalid record");
                char op = parts[0].charAt(0);
                long at = Long.parseLong(parts[1]);
                String name = parts[2];
                if (at < 0 || !row(op, at, name).equals(line + '\n')
                        || (op != 'D' && !validName(name))) throw new IOException("Invalid record or checksum");
                switch (op) {
                    case 'A' -> add(name, at);
                    case 'R' -> {
                        remove(name);
                        add(name, at);
                    }
                    case 'C' -> {
                        if (at != 0 || remove(name) == 0) throw new IOException("Invalid clear operation");
                    }
                    case 'D' -> {
                        if (!"-".equals(name) || drain(at).isEmpty()) throw new IOException("Invalid due operation");
                    }
                    default -> throw new IOException("Unknown schedule operation");
                }
                bytes += line.length() + 1L;
            }
        }
        if (bytes != stamp.size()) throw new IOException("Truncated journal or unexpected line endings");
        verifyStamp();
    }

    private void persist(char operation, long at, String name) {
        if (file == null) return;
        String line = row(operation, at, name);
        try {
            verifyStamp();
            if (stamp == null || records >= MAX_RECORDS || stamp.size() + line.length() > MAX_FILE
                    || (records >= COMPACT_AT && records > pending * 3L)) {
                rewrite(line);
            } else {
                try (FileChannel channel = FileChannel.open(file, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS)) {
                    if (channel.size() != stamp.size()) throw new IOException("Journal size changed");
                    channel.position(stamp.size());
                    ByteBuffer data = StandardCharsets.US_ASCII.encode(line);
                    while (data.hasRemaining()) channel.write(data);
                }
                ++records;
            }
            stamp = currentStamp();
        } catch (IOException | RuntimeException bad) {
            disable("Cannot update", bad);
            throw new IllegalStateException(failure, bad);
        }
    }

    private void rewrite(String line) throws IOException {
        Files.createDirectories(file.getParent());
        Path temp = Files.createTempFile(file.getParent(), "schedule-", ".tmp");
        try {
            try (BufferedWriter writer = Files.newBufferedWriter(temp, StandardCharsets.US_ASCII)) {
                writer.write(HEADER);
                writer.write('\n');
                for (Map.Entry<Long, LinkedHashSet<String>> entry : times.entrySet()) {
                    for (String name : entry.getValue()) writer.write(row('A', entry.getKey(), name));
                }
                writer.write(line);
            }
            verifyStamp();
            if (stamp == null) Files.move(temp, file);
            else Files.move(temp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            records = pending + 1;
        } finally {
            Files.deleteIfExists(temp);
        }
    }
}
