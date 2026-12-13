#!/usr/bin/env python3
"""Build and exercise the Astrium agent and separate client mod JARs in a temporary workspace."""

import argparse
import json
import os
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
import zipfile


ROOT = Path(__file__).resolve().parents[1]
FIXTURES = ROOT / "tests" / "astrium-mods"
BUILDER = ROOT / "java" / "client" / "build-agent.py"
PROVIDER = dict(id="z_provider", version="1.2.3", entrypoint="fixtures.provider.Provider",
                jars=["META-INF/jars/library.jar"])
CONSUMER = dict(id="a_consumer", version="1.0.0", entrypoint="fixtures.consumer.Consumer",
                depends={"z_provider": "1.2.3"})


def compile_java(work, javac, fixture, dependencies):
    classes = work / (fixture + "-classes")
    classes.mkdir()
    command = [javac, "--release", "21", "-encoding", "UTF-8", "-d", str(classes)]
    if dependencies:
        command.extend(["-cp", os.pathsep.join(map(str, dependencies))])
    command.extend(map(str, sorted((FIXTURES / fixture).glob("*.java"))))
    subprocess.run(command, cwd=work, check=True)
    return classes


def make_jar(path, classes, manifest=None, entries=None):
    with zipfile.ZipFile(path, "w", zipfile.ZIP_DEFLATED) as jar:
        for file in sorted(classes.rglob("*.class")):
            jar.write(file, file.relative_to(classes).as_posix())
        if manifest is not None:
            jar.writestr("astrium.mod.json", json.dumps(manifest, ensure_ascii=True))
        for name, contents in (entries or {}).items():
            jar.writestr(name, contents)
    return path


def require(condition, detail, output):
    if not condition:
        raise AssertionError(f"{detail}\n--- JVM output ---\n{output}")


def launch(work, args, agent, main, case, mods=None, options=(), failure=None, expected=(), absent=()):
    temp = work / f"temp-{case}"
    temp.mkdir()
    config = [] if mods is None else [f"-Dastrium.mods.dir={mods}"]
    command = [args.java, f"-Djava.io.tmpdir={temp}", f"-XX:ErrorFile={work / 'hs_err_pid%p.log'}",
               "-XX:-CreateCoredumpOnCrash", "-Dastrium.minecraft.version=1.21.11",
               *config, *options, f"-javaagent:{agent}",
               "-cp", str(main), "SmokeMain"]
    result = subprocess.run(command, cwd=work, stdout=subprocess.PIPE, stderr=subprocess.STDOUT,
                            encoding="utf-8", errors="replace", timeout=30)
    output = result.stdout
    if failure is None:
        require(result.returncode == 0, f"{case}: expected success, got {result.returncode}", output)
    else:
        require(result.returncode != 0, f"{case}: expected a nonzero exit", output)
        require("[astrium-mod] startup failed" in output and failure in output,
                f"{case}: missing the expected startup failure", output)
        absent = (*absent, "smoke:main", "example mod installed")
    if expected:
        cursor = 0
        for text in expected:
            index = output.find(text, cursor)
            require(index >= 0, f"{case}: expected '{text}' in sequence", output)
            cursor = index + len(text)
    for text in absent:
        require(text not in output, f"{case}: unexpected '{text}'", output)
    require(not list(temp.iterdir()), f"{case}: extracted JARs were left in {temp}", output)
    print(f"PASS {case}")
    return output


def compile_sources(work, javac, name, sources, dependencies):
    source_dir = work / (name + "-src")
    classes = work / (name + "-classes")
    source_dir.mkdir()
    classes.mkdir()
    for filename, text in sources.items():
        (source_dir / filename).write_text(text, encoding="utf-8")
    command = [javac, "--release", "21", "-encoding", "UTF-8", "-d", str(classes)]
    command.extend(["-cp", os.pathsep.join(map(str, dependencies))])
    command.extend(map(str, sorted(source_dir.glob("*.java"))))
    subprocess.run(command, cwd=work, check=True)
    return classes


def callback_scopes(work, args, agent):
    mods = work / "scoped-addons"
    mods.mkdir()
    service = "META-INF/services/java.util.function.Supplier"
    for addon, word in (("First", "first"), ("Second", "second")):
        code = r'''
package scoped;
import astrium.*;
import java.util.ServiceLoader;
import java.util.function.Supplier;
public final class ADDON implements ClientMod {
    public static final class Provider implements Supplier<String> {
        public String get() { return "WORD"; }
    }
    public static void expect(String phase, String word) {
        String actual = ServiceLoader.load(Supplier.class).findFirst()
                .map(it -> it.get().toString()).orElse("missing");
        if (!word.equals(actual)) throw new AssertionError(phase + ": " + actual);
        System.out.println(phase + ":" + actual);
    }
    public static Runnable shared() { return () -> expect("dependency-callback", "second"); }
    public void onInitializeClient() {
        expect("init", "WORD");
        Input.registerKeyBinding("WORD", 75, () -> expect("key", "WORD"));
        Networking.registerReceiver("astrium:fixture", data -> {
            if (data.length != 1 || data[0] != 'A') throw new AssertionError("unexpected fixture payload");
            data[0] = 0;  // Must not change the sibling's bytes.
            expect("receiver", "WORD");
        });
        Events.onJoin(() -> expect("join", "WORD"));
        Events.onDisconnect(() -> expect("disconnect", "WORD"));
        FIRST_OR_SECOND
    }
}
'''
        if addon == "First":
            extra = r'''
        var count = new int[1];
        class Same implements Runnable {
            public boolean equals(Object other) { return other instanceof Same; }
            public int hashCode() { return 0; }
            public void run() { expect("snapshot", "first"); }
        }
        Events.onClientTick(() -> {
            expect("tick", "first");
            if (++count[0] == 1) {
                Events.onClientTick(() -> expect("nested", "first"));
                if (!Events.remove(new Same())) throw new AssertionError("equality removal failed");
                Thread.currentThread().setContextClassLoader(ClassLoader.getSystemClassLoader());
                throw new IllegalStateException("expected scope test");
            }
        });
        Events.onClientTick(new Same());
'''
        else:
            extra = r'''
        Events.onClientTick(() -> expect("tick", "second"));
        Events.onClientTick(First.shared());
'''
        source = code.replace("ADDON", addon).replace("WORD", word).replace("FIRST_OR_SECOND", extra)
        dependencies = [agent, mods / "first.jar"] if addon == "Second" else [agent]
        classes = compile_sources(work, args.javac, addon, {addon + ".java": source}, dependencies)
        manifest = dict(id=word, version="1.0.0", entrypoint="scoped." + addon)
        if addon == "Second":
            manifest["depends"] = {"first": "*"}
        make_jar(mods / (word + ".jar"), classes, manifest,
                 {service: ("scoped." + addon + "$Provider\n").encode()})

    # The tiny obfuscated classes below exercise the real transformer entry points without
    # Minecraft. Networking uses a dispatch-only fixture: this is not a packet codec test.
    launcher = compile_sources(work, args.javac, "scoped-launch", {
        "SmokeMain.java": r'''
import astrium.*;
import java.lang.reflect.Method;
import java.nio.file.Path;
import java.util.ServiceLoader;
import java.util.function.Supplier;
public final class SmokeMain {
    private static void host(String phase, ClassLoader expected) {
        if (Thread.currentThread().getContextClassLoader() != expected
                || ServiceLoader.load(Supplier.class).findFirst().isPresent()) {
            throw new AssertionError("addon scope leaked into host " + phase);
        }
        System.out.println("host:" + phase);
    }
    public static void main(String[] args) throws Exception {
        var thread = Thread.currentThread();
        var base = new ClassLoader(thread.getContextClassLoader()) {};
        thread.setContextClassLoader(base);
        // Seed only the reflection handles used by the dispatch fixture, not the wire codecs.
        var network = Networking.class;
        var channelClass = Class.forName("astrium.Networking$Channel");
        var ctor = channelClass.getDeclaredConstructor(String.class, Object.class, Object.class, Object.class);
        ctor.setAccessible(true);
        var channel = ctor.newInstance("astrium:fixture", null, null, null);
        var registered = channelClass.getDeclaredField("registered");
        registered.setAccessible(true);
        registered.setBoolean(channel, true);
        var channels = network.getDeclaredField("CHANNELS");
        channels.setAccessible(true);
        @SuppressWarnings("unchecked")
        var map = (java.util.Map<String, Object>) channels.get(null);
        map.put("astrium:fixture", channel);
        for (Object[] field : new Object[][] {{"ready", true},
                {"mPayloadType", acd.class.getMethod("a")}, {"mTypeId", acd.Type.class.getMethod("a")}}) {
            var target = network.getDeclaredField((String) field[0]);
            target.setAccessible(true);
            target.set(null, field[1]);
        }
        // Validate retirement in the same process, after an explicit loader close.
        var start = Class.forName("astrium.ModLoader").getDeclaredMethod("start", Path.class);
        start.setAccessible(true);
        try (var mods = (AutoCloseable) start.invoke(null, Path.of("scoped-addons"))) {
            host("after-init", base);
            Events.onClientTick(() -> host("tick", base));
            var connection = new Object();
            AstriumHook.onLogin(new Object(), connection);
            new gfj().x();
            host("after-tick-1", base);
            new gfj().x();
            host("after-tick-2", base);
            var input = new gfi();
            input.press(0); input.press(2); input.press(1);
            new hig().a(new acd());
            AstriumHook.onDisconnect(connection, null);
            host("after-input-net", base);
            if (Events.isolatedExceptionCount() != 1 || Input.isolatedExceptionCount() != 0
                    || Networking.isolatedExceptionCount() != 0 || Input.bindingCount() != 2) {
                throw new AssertionError("unexpected isolation or binding counts");
            }
        }
        System.out.println("retired");
        if (Input.bindingCount() != 0 || !Networking.status().contains(" receivers=0 ")) {
            throw new AssertionError("addon registrations survived retirement");
        }
        new gfj().x();
        host("after-retired-tick", base);
        new gfi().press(1);
        new hig().a(new acd());
        host("finished", base);
    }
}
''',
        "gfj.java": (FIXTURES / "launch/gfj.java").read_text(encoding="utf-8"),
        "gfi.java": "final class gfi { private void a(long window, int action, gzb e) {} "
                    "void press(int action) { a(0, action, new gzb()); } }",
        "gzb.java": "public final class gzb { public int t() { return 75; } }",
        "hig.java": "final class hig { public void a(acd payload) {} }",
        "acd.java": 'public final class acd { private final String bytes = "A"; public Type a() { return new Type(); } '
                    'public static final class Type { public String a() { return "astrium:fixture"; } } }',
    }, [agent])
    result = launch(work, args, agent, launcher, "callback-scopes", options=("-Dastrium.example=off",),
                    expected=("init:first", "init:second", "host:after-init", "join:first", "join:second",
                              "transformed gfj", "tick:first", "expected scope test", "snapshot:first",
                              "tick:second", "dependency-callback:second", "host:tick", "host:after-tick-1",
                              "tick:first", "tick:second", "dependency-callback:second", "host:tick",
                              "nested:first", "host:after-tick-2", "transformed gfi", "key:first", "key:second",
                              "transformed hig", "receiver:first", "receiver:second", "disconnect:first",
                              "disconnect:second", "host:after-input-net", "retired", "host:tick",
                              "host:after-retired-tick", "host:finished"))
    for line, count in (("snapshot:first", 1), ("tick:first", 2), ("tick:second", 2),
                        ("key:first", 1), ("key:second", 1), ("receiver:first", 1), ("receiver:second", 1)):
        require(result.splitlines().count(line) == count, f"{line}: expected exactly {count}", result)


def run(work, args):
    agent = work / "agent.jar"
    subprocess.run([sys.executable, str(BUILDER), "--asm", str(args.asm.resolve()),
                    "--output", str(agent), "--javac", args.javac], cwd=work, check=True)
    callback_scopes(work, args, agent)
    library = compile_java(work, args.javac, "library", [])
    provider = compile_java(work, args.javac, "provider", [agent, library])
    consumer = compile_java(work, args.javac, "consumer", [agent, provider])
    launcher = compile_java(work, args.javac, "launch", [])
    library_jar = make_jar(work / "library.jar", library,
                           entries={"astrium-fixture.txt": b"from-nested-library"})
    provider_entries = {PROVIDER["jars"][0]: library_jar.read_bytes()}

    def modset(name, provider_manifest=PROVIDER, consumer_manifest=CONSUMER, contained=False):
        mods = work / name
        mods.mkdir()
        if provider_manifest is not None:
            provider_jar = make_jar((work if contained else mods) / "zz-provider.jar", provider,
                                   provider_manifest, provider_entries)
        if consumer_manifest is not None:
            entries = None
            if contained:
                contained_path = "META-INF/jars/provider.jar"
                consumer_manifest = dict(consumer_manifest, jars=[contained_path])
                entries = {contained_path: provider_jar.read_bytes()}
            make_jar(mods / "aa-consumer.jar", consumer, consumer_manifest, entries)
        return mods

    starts = ("provider:class-init", "provider:initialize", "consumer:class-init", "consumer:initialize",
              "[astrium-mod] loaded 2 mod(s)", "smoke:main", "transformed gfj",
              "provider:tick=from-nested-library", "consumer:tick=from-nested-library", "smoke:tick-body")
    good = modset("top-level")
    launch(work, args, agent, launcher, "two-real-jars", good, expected=starts,
           absent=("example mod installed", "ISOLATED"))
    launch(work, args, agent, launcher, "nested-real-mod-and-library", modset("nested", contained=True),
           expected=starts, absent=("example mod installed", "ISOLATED"))
    independent = modset("independent", consumer_manifest=None)
    make_jar(independent / "zzz-first.jar", provider, dict(PROVIDER, id="a_provider"), provider_entries)
    launch(work, args, agent, launcher, "ready-mods-ordered-by-id", independent,
           expected=("initialized a_provider@1.2.3", "initialized z_provider@1.2.3", "loaded 2 mod(s)"),
           absent=("example mod installed", "ISOLATED"))
    launch(work, args, agent, launcher, "missing-dependency", modset("missing", provider_manifest=None),
           failure="missing dependency 'z_provider'", absent=("consumer:class-init",))
    launch(work, args, agent, launcher, "version-mismatch", modset("version", dict(PROVIDER, version="9.0")),
           failure="requires 1.2.3, found 9.0", absent=("provider:class-init", "consumer:class-init"))
    launch(work, args, agent, launcher, "cycle", modset("cyclic", dict(PROVIDER, depends={"a_consumer": "*"})),
           failure="dependency cycle: a_consumer -> z_provider -> a_consumer",
           absent=("provider:class-init", "consumer:class-init"))
    launch(work, args, agent, launcher, "entrypoint-failure", good, options=("-Dfixture.fail.provider=true",),
           failure="fixture provider failed", expected=("provider:initialize",), absent=("consumer:class-init",))
    launch(work, args, agent, launcher, "invalid-entrypoint", modset("invalid", consumer_manifest=
           dict(CONSUMER, entrypoint="fixtures.provider.Provider")),
           failure="entrypoint must be a public concrete class in the mod's own JAR",
           absent=("provider:class-init", "consumer:class-init"))
    duplicate = modset("duplicate")
    shutil.copy(duplicate / "zz-provider.jar", duplicate / "zz-provider-copy.jar")
    launch(work, args, agent, launcher, "duplicate-id", duplicate, failure="duplicate mod id 'z_provider'",
           absent=("provider:class-init", "consumer:class-init"))
    bad_archive = modset("bad-archive", provider_manifest=None, consumer_manifest=None)
    make_jar(bad_archive / "broken.jar", provider, PROVIDER, {PROVIDER["jars"][0]: b"not a JAR"})
    launch(work, args, agent, launcher, "invalid-nested-jar", bad_archive,
           failure="!/META-INF/jars/library.jar", absent=("provider:class-init",))
    launch(work, args, agent, launcher, "no-external-config", expected=("example mod installed", "smoke:main"))
    launch(work, args, agent, launcher, "example-explicitly-disabled", options=("-Dastrium.example=off",),
           expected=("example mod disabled", "smoke:main"), absent=("example mod installed",))
    launch(work, args, agent, launcher, "explicit-empty-directory", modset("empty", None, None),
           expected=("loaded 0 mod(s)", "smoke:main"), absent=("example mod installed",))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--asm", type=Path, required=True)
    parser.add_argument("--java", default="java")
    parser.add_argument("--javac", default="javac")
    args = parser.parse_args()
    with tempfile.TemporaryDirectory(prefix="astrium-mod-tests-") as directory:
        run(Path(directory), args)


if __name__ == "__main__":
    main()
