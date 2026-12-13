package com.mcchajian.rt.mixin;

import java.io.Closeable;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Class loader for <b>generated shadow classes</b> that applies registered mixins at load
 * time.
 *
 * <p>Why a custom loader instead of {@code Instrumentation}/javaagent: the shadow classes
 * are produced by us ({@code tools/codegen/gen-nms}), so their bytes can be rewritten in
 * {@link #findClass(String)} right before {@code defineClass}. Real NMS is never loaded or
 * modified.</p>
 *
 * <p><b>Parent delegation is deliberately bypassed</b> for shadow classes: a class that
 * exists in the shadow source is always defined by this loader
 * ({@link #loadClass(String, boolean)}). Shadow class names ({@code net.minecraft.*}) do
 * not exist in the real JVM, and bypassing the parent prevents another loader (or real
 * NMS, if it ever appears on the classpath) from defining them first. Only non-shadow
 * classes are delegated to the parent.</p>
 *
 * <h2>Wiring API</h2>
 * <pre>
 *   MixinRegistry registry = new MixinRegistry();
 *   registry.registerJar(Path.of("mods/mymod.jar"));      // parse configs + scan mixins
 *   registry.validateTargets(source);                      // optional: config/shadow mismatch
 *   ShadowClassLoader loader = new ShadowClassLoader(       // shadow dir or jar
 *           Path.of("tools/codegen/gen-nms/build/tmp/compile-real"), registry, parent);
 *   Class&lt;?&gt; level = loader.loadShadowClass("net.minecraft.world.level.Level");
 *   loader.preloadAllTargets();                            // optional: apply everything now
 * </pre>
 * <p>Transformed classes are recorded in {@link #transformationLog()} and their bytes in
 * {@link #transformedBytes(String)} (both useful for gates/tests).</p>
 */
public final class ShadowClassLoader extends ClassLoader implements Closeable {

    private final ShadowSource source;
    private final MixinRegistry registry;
    private final boolean verify;
    private final Map<String, byte[]> transformedBytes = new LinkedHashMap<String, byte[]>();
    private final List<String> transformationLog = new ArrayList<String>();
    private final Set<String> inProgress = new LinkedHashSet<String>();

    /** Creates a loader that verifies transformed bytecode, with the runtime class loader as parent. */
    public ShadowClassLoader(Path shadowRoot, MixinRegistry registry) {
        this(ShadowSource.open(shadowRoot), registry, ShadowClassLoader.class.getClassLoader(), true);
    }

    /** Creates a loader that verifies transformed bytecode. */
    public ShadowClassLoader(Path shadowRoot, MixinRegistry registry, ClassLoader parent) {
        this(ShadowSource.open(shadowRoot), registry, parent, true);
    }

    /** Full constructor. */
    public ShadowClassLoader(ShadowSource source, MixinRegistry registry, ClassLoader parent, boolean verify) {
        super(parent);
        if (source == null) {
            throw new MixinException("shadow source is null");
        }
        if (registry == null) {
            throw new MixinException("mixin registry is null");
        }
        this.source = source;
        this.registry = registry;
        this.verify = verify;
    }

    /** The shadow source this loader reads from. */
    public ShadowSource shadowSource() {
        return source;
    }

    /** True if a class is part of the shadow tree. */
    public boolean isShadowClass(String className) {
        return source.has(className.replace('.', '/'));
    }

    /**
     * {@inheritDoc}
     *
     * <p>Shadow classes are always defined here; the parent is only consulted for
     * infrastructure classes (java.*, our runtime, mod classes).</p>
     */
    @Override
    protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
        String internalName = name.replace('.', '/');
        if (!source.has(internalName)) {
            return super.loadClass(name, resolve);
        }
        synchronized (getClassLoadingLock(name)) {
            Class<?> loaded = findLoadedClass(name);
            if (loaded == null) {
                loaded = findClass(name);
            }
            if (resolve) {
                resolveClass(loaded);
            }
            return loaded;
        }
    }

    @Override
    protected Class<?> findClass(String name) throws ClassNotFoundException {
        String internalName = name.replace('.', '/');
        byte[] bytes = source.readClass(internalName);
        if (bytes == null) {
            throw new ClassNotFoundException(name + " is not present in " + source.description());
        }
        List<MixinApplication> applications = registry.applicationsFor(internalName);
        if (!applications.isEmpty()) {
            if (!inProgress.add(internalName)) {
                throw new ClassNotFoundException("recursive shadow transformation of " + name
                        + " (cycle: " + inProgress + ")");
            }
            try {
                byte[] transformed = MixinTransformer.transform(bytes, applications, this);
                dumpForDebugging(name, transformed);
                if (verify) {
                    MixinVerifier.VerifyResult result = MixinVerifier.verify(transformed, name);
                    if (result.methodsSkipped() > 0) {
                        transformationLog.add("verify-note " + name + ": " + result.notes());
                    }
                }
                bytes = transformed;
                transformedBytes.put(internalName, transformed);
                transformationLog.add(registry.describeApplications(internalName, applications));
            } catch (MixinException e) {
                throw e;
            } catch (RuntimeException e) {
                throw new MixinException("failed to apply mixins to shadow class " + name + ": " + e, e);
            } finally {
                inProgress.remove(internalName);
            }
        }
        return defineClass(name, bytes, 0, bytes.length);
    }

    /** Loads a shadow class, transforming it if mixins target it. */
    public Class<?> loadShadowClass(String name) throws ClassNotFoundException {
        return loadClass(name);
    }

    /**
     * Loads every class targeted by registered mixins and returns them by dotted name.
     * Fails loudly when a target is missing from the shadow tree (config/shadow namespace
     * mismatch).
     */
    public Map<String, Class<?>> preloadAllTargets() throws ClassNotFoundException {
        Map<String, Class<?>> loaded = new LinkedHashMap<String, Class<?>>();
        for (String target : registry.targets()) {
            String name = target.replace('/', '.');
            if (!source.has(target)) {
                throw new MixinException("mixin target class " + name
                        + " is not present in the shadow tree " + source.description()
                        + " (registered targets: " + registry.targets()
                        + "); check the mixin config namespace against the generated shadow tree");
            }
            loaded.put(name, loadShadowClass(name));
        }
        return loaded;
    }

    /** Raw (untransformed) bytes of a shadow class, or null. */
    public byte[] readShadowBytes(String className) {
        return source.readClass(className.replace('.', '/'));
    }

    /** Transformed bytes of a class, or null if it was not transformed. */
    public byte[] transformedBytes(String className) {
        return transformedBytes.get(className.replace('.', '/'));
    }

    /** Human readable log of applied transformations, in load order. */
    public List<String> transformationLog() {
        return Collections.unmodifiableList(transformationLog);
    }

    /** Internal names of all classes that were transformed so far. */
    public Set<String> transformedClassNames() {
        return Collections.unmodifiableSet(transformedBytes.keySet());
    }

    @Override
    public void close() throws IOException {
        source.close();
    }

    /** Debug helper: when {@code -Dmixtest.dumpDir=...} is set, write transformed bytes. */
    private static void dumpForDebugging(String className, byte[] bytes) {
        String dumpDir = System.getProperty("mixtest.dumpDir");
        if (dumpDir == null || dumpDir.isEmpty()) {
            return;
        }
        try {
            java.nio.file.Path file = java.nio.file.Path.of(dumpDir)
                    .resolve(className.replace('.', '/') + ".class");
            java.nio.file.Files.createDirectories(file.getParent());
            java.nio.file.Files.write(file, bytes);
        } catch (IOException ignored) {
            // debug helper only
        }
    }
}
