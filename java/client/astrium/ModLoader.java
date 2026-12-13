package astrium;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.reflect.Constructor;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Modifier;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.Set;
import java.util.TreeMap;
import java.util.jar.Attributes;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.jar.Manifest;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/** Discovers and starts one client mod set, and owns its loaders and temporary JARs. */
final class ModLoader implements AutoCloseable {
    private static final String LOG = "[astrium-mod] ";
    private static final int MAX_NESTING = 16;
    private static final long MAX_NESTED_BYTES = 64L * 1024 * 1024;
    private static final long MAX_EXTRACTED_BYTES = 256L * 1024 * 1024;
    private static final int MAX_NESTED_JARS = 1024;

    private static final class Mod {
        final ModMetadata metadata;
        final Path jar;
        final String source;
        final List<Path> libraries;

        Mod(ModMetadata metadata, Path jar, String source, List<Path> libraries) {
            this.metadata = metadata;
            this.jar = jar;
            this.source = source;
            this.libraries = libraries;
        }
    }

    private static final class Entrypoint {
        final Mod mod;
        final ModClassLoader loader;
        final Constructor<? extends ClientMod> constructor;

        Entrypoint(Mod mod, ModClassLoader loader, Constructor<? extends ClientMod> constructor) {
            this.mod = mod;
            this.loader = loader;
            this.constructor = constructor;
        }
    }

    private final List<ModClassLoader> loaders = new ArrayList<>();
    private final List<Path> extracted = new ArrayList<>();
    private Path tempDirectory;
    private long extractedBytes;
    private boolean closed;

    static ModLoader start(Path directory) throws IOException {
        ModLoader loader = new ModLoader();
        try {
            Map<String, Mod> mods = loader.discover(directory.toAbsolutePath().normalize());
            List<Entrypoint> entrypoints = loader.prepare(mods, resolve(mods));
            for (Entrypoint entrypoint : entrypoints) {
                initialize(entrypoint);
            }
            System.out.println(LOG + "loaded " + entrypoints.size() + " mod(s)");
            return loader;
        } catch (IOException | RuntimeException | Error failure) {
            try {
                loader.close();
            } catch (IOException cleanup) {
                failure.addSuppressed(cleanup);
            }
            throw failure;
        }
    }

    private Map<String, Mod> discover(Path directory) throws IOException {
        if (!Files.isDirectory(directory)) {
            throw new IOException("mod directory does not exist or is not a directory: " + directory);
        }
        List<Path> jars;
        try (Stream<Path> entries = Files.list(directory)) {
            jars = entries.filter(path -> path.getFileName().toString().endsWith(".jar"))
                    .filter(Files::isRegularFile)
                    .sorted(Comparator.comparing(path -> path.getFileName().toString())).collect(Collectors.toList());
        }
        Map<String, Mod> mods = new TreeMap<>();
        for (Path jar : jars) {
            scan(jar, jar.toString(), 0, mods);
        }
        return mods;
    }

    /** Returns false for a metadata-free nested library. Top-level JARs must be mods. */
    private boolean scan(Path path, String source, int depth, Map<String, Mod> mods) throws IOException {
        try (JarFile jar = new JarFile(path.toFile())) {
            Manifest manifest = jar.getManifest();
            if ((manifest != null && manifest.getMainAttributes().getValue(Attributes.Name.CLASS_PATH) != null)
                    || jar.getJarEntry("META-INF/INDEX.LIST") != null) {
                throw new IOException("manifest Class-Path and JAR index are unsupported; use depends or jars");
            }
            JarEntry descriptor = jar.getJarEntry(ModMetadata.FILE);
            if (descriptor == null) {
                if (depth > 0) {
                    return false;
                }
                throw new IOException("missing " + ModMetadata.FILE);
            }
            ModMetadata metadata;
            try (InputStream stream = jar.getInputStream(descriptor)) {
                metadata = ModMetadata.read(stream, source);
            }
            List<Path> libraries = new ArrayList<>();
            Mod previous = mods.putIfAbsent(metadata.id, new Mod(metadata, path, source, libraries));
            if (previous != null) {
                throw new IOException("duplicate mod id '" + metadata.id + "' (also in " + previous.source + ")");
            }
            for (String name : metadata.jars) {
                String nestedSource = source + "!/" + name;
                if (depth >= MAX_NESTING) {
                    throw new IOException("nested JAR depth exceeds " + MAX_NESTING + ": " + nestedSource);
                }
                JarEntry entry = jar.getJarEntry(name);
                if (entry == null || entry.isDirectory()) {
                    throw new IOException("missing nested JAR " + nestedSource);
                }
                Path nested = extract(jar, entry, nestedSource);
                if (!scan(nested, nestedSource, depth + 1, mods)) {
                    libraries.add(nested);
                }
            }
            return true;
        } catch (IOException | SecurityException e) {
            throw new IOException("cannot read JAR " + source + ": " + e.getMessage(), e);
        }
    }

    private Path extract(JarFile jar, JarEntry entry, String source) throws IOException {
        long limit = Math.min(MAX_NESTED_BYTES, MAX_EXTRACTED_BYTES - extractedBytes);
        if (extracted.size() >= MAX_NESTED_JARS || entry.getSize() > limit) {
            throw new IOException("nested JAR extraction limit exceeded: " + source);
        }
        if (tempDirectory == null) {
            tempDirectory = Files.createTempDirectory("astrium-mods-");
        }
        // Never use the archive entry name as a filesystem path.
        Path file = Files.createTempFile(tempDirectory, "nested-", ".jar");
        extracted.add(file);
        try (InputStream in = jar.getInputStream(entry); OutputStream out = Files.newOutputStream(file)) {
            byte[] buffer = new byte[8192];
            long copied = 0;
            for (int read; (read = in.read(buffer)) != -1;) {
                copied += read;
                if (copied > limit) {
                    throw new IOException("nested JAR extraction limit exceeded: " + source);
                }
                out.write(buffer, 0, read);
            }
            extractedBytes += copied;
        }
        return file;
    }

    private static List<String> resolve(Map<String, Mod> mods) throws IOException {
        Map<String, Integer> pending = new HashMap<>();
        Map<String, List<String>> dependents = new HashMap<>();
        PriorityQueue<String> ready = new PriorityQueue<>();
        for (Mod mod : mods.values()) {
            String id = mod.metadata.id;
            Map<String, String> requirements = mod.metadata.depends;
            pending.put(id, requirements.size());
            if (requirements.isEmpty()) {
                ready.add(id);
            }
            for (Map.Entry<String, String> requirement : requirements.entrySet()) {
                String depId = requirement.getKey();
                String required = requirement.getValue();
                Mod dependency = mods.get(depId);
                if (dependency == null) {
                    throw new IOException(id + " (" + mod.source + "): missing dependency '" + depId + "'");
                }
                String actual = dependency.metadata.version;
                if (!"*".equals(required) && !required.equals(actual)) {
                    throw new IOException(id + " (" + mod.source + "): dependency '" + depId + "' requires "
                            + required + ", found " + actual);
                }
                dependents.computeIfAbsent(depId, ignored -> new ArrayList<>()).add(id);
            }
        }
        List<String> order = new ArrayList<>();
        while (!ready.isEmpty()) {
            String id = ready.remove();
            order.add(id);
            for (String dependent : dependents.getOrDefault(id, Collections.emptyList())) {
                if (pending.merge(dependent, -1, Integer::sum) == 0) {
                    ready.add(dependent);
                }
            }
        }
        if (order.size() != mods.size()) {
            String id = mods.keySet().stream().filter(mod -> pending.get(mod) > 0).findFirst().get();
            Map<String, Integer> seen = new LinkedHashMap<>();
            while (!seen.containsKey(id)) {
                seen.put(id, seen.size());
                id = mods.get(id).metadata.depends.keySet().stream()
                        .filter(dep -> pending.get(dep) > 0).findFirst().get();
            }
            List<String> path = new ArrayList<>(seen.keySet());
            path.add(id);
            throw new IOException("dependency cycle: " + String.join(" -> ", path.subList(seen.get(id), path.size())));
        }
        return order;
    }

    private List<Entrypoint> prepare(Map<String, Mod> mods, List<String> order) throws IOException {
        Map<String, ModClassLoader> byId = new HashMap<>();
        List<Entrypoint> entrypoints = new ArrayList<>();
        for (String id : order) {
            Mod mod = mods.get(id);
            URL root = mod.jar.toUri().toURL();
            List<URL> urls = new ArrayList<>();
            urls.add(root);
            for (Path library : mod.libraries) {
                urls.add(library.toUri().toURL());
            }
            List<ModClassLoader> dependencies = mod.metadata.depends.keySet().stream()
                    .map(byId::get).collect(Collectors.toList());
            ModClassLoader loader = new ModClassLoader(id, urls.toArray(new URL[0]), dependencies);
            loaders.add(loader);
            byId.put(id, loader);
            String entrypoint = mod.metadata.entrypoint;
            try {
                Class<?> type = Class.forName(entrypoint, false, loader);
                if (type.getClassLoader() != loader || !root.equals(type.getProtectionDomain().getCodeSource().getLocation())
                        || !Modifier.isPublic(type.getModifiers()) || Modifier.isAbstract(type.getModifiers())) {
                    throw new IllegalArgumentException("entrypoint must be a public concrete class in the mod's own JAR");
                }
                entrypoints.add(new Entrypoint(mod, loader, type.asSubclass(ClientMod.class).getConstructor()));
            } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
                throw entrypointFailure(mod, "invalid entrypoint", e);
            }
        }
        return entrypoints;
    }

    private static void initialize(Entrypoint entrypoint) throws IOException {
        Mod mod = entrypoint.mod;
        CallbackScope.Owner owner = entrypoint.loader.callbackOwner;
        try {
            CallbackScope.initialize(owner, () -> entrypoint.constructor.newInstance().onInitializeClient());
            System.out.println(LOG + "initialized " + mod.metadata.id + "@" + mod.metadata.version);
        } catch (InvocationTargetException e) {
            throw entrypointFailure(mod, "entrypoint failed", e.getCause());
        } catch (Exception | LinkageError | AssertionError e) {
            throw entrypointFailure(mod, "entrypoint failed", e);
        }
    }

    private static IOException entrypointFailure(Mod mod, String reason, Throwable failure) {
        return new IOException(mod.metadata.id + " (" + mod.source + "): " + reason + " '"
                + mod.metadata.entrypoint + "': " + failure, failure);
    }

    @Override
    public synchronized void close() throws IOException {
        if (closed) {
            return;
        }
        closed = true;
        IOException failure = null;
        for (ModClassLoader loader : loaders) {
            CallbackScope.retire(loader.callbackOwner);
        }
        for (int i = loaders.size() - 1; i >= 0; i--) {
            try {
                loaders.get(i).close();
            } catch (IOException e) {
                failure = accumulate(failure, e);
            }
        }
        loaders.clear();
        for (int i = extracted.size() - 1; i >= 0; i--) {
            try {
                Files.deleteIfExists(extracted.get(i));
            } catch (IOException e) {
                failure = accumulate(failure, e);
            }
        }
        extracted.clear();
        if (tempDirectory != null) {
            try {
                Files.deleteIfExists(tempDirectory);
            } catch (IOException e) {
                failure = accumulate(failure, e);
            }
        }
        if (failure != null) {
            throw failure;
        }
    }

    private static IOException accumulate(IOException prior, IOException extra) {
        if (prior == null) {
            return extra;
        }
        prior.addSuppressed(extra);
        return prior;
    }

    static CallbackScope.Owner callbackOwner(ClassLoader loader) {
        return loader instanceof ModClassLoader ? ((ModClassLoader) loader).callbackOwner : null;
    }

    /** Parent first for the client and Astrium API, then the mod and its declared dependencies. */
    private static final class ModClassLoader extends URLClassLoader {
        private final String name;
        private final List<ModClassLoader> dependencies;
        private final CallbackScope.Owner callbackOwner = new CallbackScope.Owner(this);

        ModClassLoader(String id, URL[] urls, List<ModClassLoader> dependencies) {
            super(urls, AstriumAgent.class.getClassLoader());
            this.name = "astrium-mod:" + id;
            this.dependencies = dependencies;
        }

        // Overrides ClassLoader#getName on Java 9+ and remains an ordinary method on Java 8.
        public String getName() {
            return name;
        }

        @Override
        protected Class<?> findClass(String name) throws ClassNotFoundException {
            try {
                return super.findClass(name);
            } catch (ClassNotFoundException missing) {
                for (ModClassLoader dependency : dependencies) {
                    try {
                        return dependency.loadClass(name);
                    } catch (ClassNotFoundException ignored) {
                        // Try the next declared dependency.
                    }
                }
                throw missing;
            }
        }

        @Override
        public URL findResource(String name) {
            Set<ModClassLoader> visited = new HashSet<>();
            return findResource(name, visited);
        }

        private URL findResource(String name, Set<ModClassLoader> visited) {
            if (!visited.add(this)) {
                return null;
            }
            URL own = super.findResource(name);
            if (own != null) {
                return own;
            }
            for (ModClassLoader dependency : dependencies) {
                URL found = dependency.findResource(name, visited);
                if (found != null) {
                    return found;
                }
            }
            return null;
        }

        @Override
        public Enumeration<URL> findResources(String name) throws IOException {
            Set<URL> resources = new LinkedHashSet<>();
            collectResources(name, resources, new HashSet<>());
            return Collections.enumeration(resources);
        }

        private void collectResources(String name, Set<URL> resources, Set<ModClassLoader> visited) throws IOException {
            if (visited.add(this)) {
                Enumeration<URL> own = super.findResources(name);
                while (own.hasMoreElements()) {
                    resources.add(own.nextElement());
                }
                for (ModClassLoader dependency : dependencies) {
                    dependency.collectResources(name, resources, visited);
                }
            }
        }
    }
}
