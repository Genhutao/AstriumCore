package com.mcchajian.rt.mixin;

import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Read-only source of generated shadow classes, either a directory tree or a jar.
 *
 * <p>Shadow classes are produced by {@code tools/codegen/gen-nms} (e.g.
 * {@code tools/codegen/gen-nms/build/tmp/compile-real} or the jars built from it). The
 * converter never touches real NMS — only bytes from this source are transformed.</p>
 */
public abstract class ShadowSource implements Closeable {

    /** Reads the class bytes for an internal name ({@code net/minecraft/...}), or null. */
    public abstract byte[] readClass(String internalName);

    /** True if the source contains the class. */
    public abstract boolean has(String internalName);

    /** All class internal names in the source (sorted, best effort). */
    public abstract List<String> classNames();

    /** Human readable root description, used in errors/logs. */
    public abstract String description();

    /** Absolute root directory for directory sources; null when backed by a jar. */
    public java.nio.file.Path rootPath() {
        return null;
    }

    @Override
    public void close() throws IOException {
        // nothing by default
    }

    /** Opens a directory tree or jar as a shadow source. */
    public static ShadowSource open(Path root) {
        if (Files.isDirectory(root)) {
            return new DirectoryShadowSource(root);
        }
        if (Files.isRegularFile(root)) {
            return new JarShadowSource(root);
        }
        throw new MixinException("shadow source does not exist: " + root);
    }

    static String requireInternalName(String internalName) {
        if (internalName == null || internalName.isEmpty()
                || internalName.startsWith("/") || internalName.contains("..")
                || internalName.indexOf('\\') >= 0) {
            throw new MixinException("invalid shadow class internal name: " + internalName);
        }
        return internalName;
    }

    // ------------------------------------------------------------------ directory

    private static final class DirectoryShadowSource extends ShadowSource {

        private final Path root;

        DirectoryShadowSource(Path root) {
            this.root = root.toAbsolutePath().normalize();
        }

        @Override
        public byte[] readClass(String internalName) {
            requireInternalName(internalName);
            Path file = root.resolve(internalName + ".class");
            if (!Files.isRegularFile(file)) {
                return null;
            }
            try {
                return Files.readAllBytes(file);
            } catch (IOException e) {
                throw new MixinException("cannot read shadow class " + internalName + " from " + root + ": " + e, e);
            }
        }

        @Override
        public boolean has(String internalName) {
            requireInternalName(internalName);
            return Files.isRegularFile(root.resolve(internalName + ".class"));
        }

        @Override
        public List<String> classNames() {
            List<String> names = new ArrayList<String>();
            try (java.util.stream.Stream<Path> stream = Files.walk(root)) {
                stream.filter(Files::isRegularFile)
                        .map(path -> root.relativize(path).toString())
                        .filter(relative -> relative.endsWith(".class"))
                        .forEach(relative -> names.add(relative.substring(0, relative.length() - 6)
                                .replace('\\', '/')));
            } catch (IOException e) {
                throw new MixinException("cannot list shadow classes under " + root + ": " + e, e);
            }
            Collections.sort(names);
            return names;
        }

        @Override
        public String description() {
            return "directory " + root;
        }

        @Override
        public java.nio.file.Path rootPath() {
            return root;
        }
    }

    // ------------------------------------------------------------------ jar

    private static final class JarShadowSource extends ShadowSource {

        private final Path jarPath;
        private final ZipFile zip;
        private final Map<String, ZipEntry> classes = new LinkedHashMap<String, ZipEntry>();

        JarShadowSource(Path jarPath) {
            this.jarPath = jarPath.toAbsolutePath().normalize();
            try {
                this.zip = new ZipFile(this.jarPath.toFile());
            } catch (IOException e) {
                throw new MixinException("cannot open shadow jar " + this.jarPath + ": " + e, e);
            }
            java.util.Enumeration<? extends ZipEntry> entries = zip.entries();
            while (entries.hasMoreElements()) {
                ZipEntry entry = entries.nextElement();
                if (!entry.isDirectory() && entry.getName().endsWith(".class")) {
                    classes.put(entry.getName().substring(0, entry.getName().length() - 6),
                            entry);
                }
            }
        }

        @Override
        public byte[] readClass(String internalName) {
            requireInternalName(internalName);
            ZipEntry entry = classes.get(internalName);
            if (entry == null) {
                return null;
            }
            try (InputStream in = zip.getInputStream(entry)) {
                ByteArrayOutputStream out = new ByteArrayOutputStream(Math.max(64, (int) entry.getSize()));
                byte[] buffer = new byte[8192];
                int read;
                while ((read = in.read(buffer)) >= 0) {
                    out.write(buffer, 0, read);
                }
                return out.toByteArray();
            } catch (IOException e) {
                throw new MixinException("cannot read shadow class " + internalName + " from " + jarPath + ": " + e, e);
            }
        }

        @Override
        public boolean has(String internalName) {
            requireInternalName(internalName);
            return classes.containsKey(internalName);
        }

        @Override
        public List<String> classNames() {
            List<String> names = new ArrayList<String>(classes.keySet());
            Collections.sort(names);
            return names;
        }

        @Override
        public String description() {
            return "jar " + jarPath;
        }

        @Override
        public void close() throws IOException {
            zip.close();
        }
    }
}
