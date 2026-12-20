package com.mcchajian.rt.mixin.selftest;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.PrintStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import javax.tools.JavaCompiler;
import javax.tools.ToolProvider;

import com.mcchajian.rt.mixin.MixinConfig;
import com.mcchajian.rt.mixin.MixinConfigParser;
import com.mcchajian.rt.mixin.MixinDispatch;
import com.mcchajian.rt.mixin.MixinException;
import com.mcchajian.rt.mixin.MixinRegistry;
import com.mcchajian.rt.mixin.MixinSide;
import com.mcchajian.rt.mixin.MixinVerifier;
import com.mcchajian.rt.mixin.ShadowClassLoader;
import com.mcchajian.rt.mixin.ShadowSource;

/**
 * End-to-end self test for the hand-rolled minimal Mixin converter.
 *
 * <p>Builds a synthetic mod jar with {@code javac} (mixin class + our annotation classes),
 * loads a shadow class through {@link ShadowClassLoader}, calls the target methods and
 * asserts that the handlers ran, that {@code @Inject(at=RETURN)} fires, that
 * {@code cancellable} really skips the rest of the method, and that
 * {@code @ModifyVariable} rewrites the local. Unsupported mixin annotations and missing
 * targets are asserted to fail loudly. Every transformed class goes through
 * {@link MixinVerifier} and through the JVM ({@code defineClass} + execute).</p>
 *
 * <p>Run from the repository root:</p>
 * <pre>
 *   java -cp "java/rt/build/classes;$(cat tools/codegen/deps-cp.txt)" \
 *        com.mcchajian.rt.mixin.selftest.MixinSelfTest
 * </pre>
 * <p>Optional system properties: {@code -Dmixtest.work=...},
 * {@code -Dmixtest.shadowDir=...}, {@code -Dmixtest.rtClasses=...}.</p>
 */
public final class MixinSelfTest {

    private static final String PACKAGE = "test.mixin";

    private static int passed;
    private static int failed;
    private static PrintStream out = System.out;
    private static Path work;
    private static Path shadowClasses;
    private static Path mixinClasses;
    private static Path shadowDir;
    private static String rtClasses;

    private MixinSelfTest() {
    }

    public static void main(String[] args) {
        out = System.out;
        try {
            run();
        } catch (Throwable t) {
            out.println("RESULT: FAIL (harness error)");
            t.printStackTrace(out);
            System.exit(2);
        }
        out.println();
        if (failed == 0) {
            out.println("RESULT: PASS (" + passed + " checks)");
        } else {
            out.println("RESULT: FAIL (" + failed + " failed, " + passed + " passed)");
            System.exit(1);
        }
    }

    // ------------------------------------------------------------------ main flow

    private static void run() throws Exception {
        work = Path.of(System.getProperty("mixtest.work", "build/tmp/mixtest")).toAbsolutePath().normalize();
        shadowDir = Path.of(System.getProperty("mixtest.shadowDir",
                "tools/codegen/gen-nms/build/tmp/compile-real")).toAbsolutePath().normalize();
        rtClasses = locateRtClasses();

        printHeader();
        prepareWorkDirectory();
        writeShadowSources();
        compileHeadless(work.resolve("src/shadow"), shadowClasses, null);
        out.println("[shadow] synthetic shadow class net.minecraft.world.level.Level compiled by javac -> "
                + shadowClasses);

        writeMixinSources();
        compileHeadless(work.resolve("src/mixin"), mixinClasses,
                rtClasses + java.io.File.pathSeparator + shadowClasses);
        out.println("[mixin ] synthetic mixin classes compiled by javac against " + rtClasses);

        Path goodJar = makeModJar("testmod.jar",
                List.of("MixinLevel", "MixinLevelAbstract", "MixinModifyArg", "MixinRedirect",
                        "MixinNoCtor"));
        String refmapJson = "{\"mappings\":{\"test/mixin/MixinRefmap\":{"
                + "\"namedProbe\":\"Lnet/minecraft/world/level/Level;remappedProbe()I\","
                + "\"Lnet/minecraft/world/level/Level;namedHelper()V\":"
                + "\"Lnet/minecraft/world/level/Level;remappedHelper()V\"}}}";
        Path refmapJar = makeModJar("refmapmod.jar", List.of("MixinRefmap"), refmapJson);
        Path abstractThisJar = makeModJar("abstractthis.jar",
                List.of("MixinLevelAbstractThis", "MixinLevelDirectAll",
                        "MixinLevelDirectConcrete", "MixinLevelSugar", "MixinDirectCtor",
                        "MixinLevelField", "MixinLevelOwnField", "MixinLevelLambda",
                        "MixinLevelInherited", "MixinLevelStaticInit", "MixinLevelBaseAdded"));
        Path abstractBadJar = makeModJar("abstractbad.jar", List.of("MixinLevelAbstractBad"));
        Path realJar = makeModJar("realmod.jar", List.of("MixinAdvancementProgress"));
        Map<String, Path> badJars = new LinkedHashMap<String, Path>();
        for (String bad : new String[] {"MixinBadRedirect", "MixinOverwrite", "MixinBadAt",
                "MixinBadModifyAt", "MixinBadHandlerSig", "MixinBadMultiMethod",
                "MixinBadShadow", "MixinBadMethod", "MixinBadTarget", "MixinNoCtorThis",
                "MixinLevelAbstractBad"}) {
            badJars.put(bad, makeModJar(bad + ".jar", List.of(bad)));
        }
        out.println("[mod  ] synthetic mod jars: " + goodJar.getFileName() + ", "
                + realJar.getFileName() + ", " + badJars.size() + " negative jars (in "
                + goodJar.getParent() + ")");

        out.println();
        caseConfigParser();
        out.println();
        caseGoodEndToEnd(goodJar, refmapJar);
        out.println();
        // 第 77 轮：把不依赖原生 shadow 池的负例与 target-merged 直接派发用例排在真实
        // shadow 实例化（需要宿主 native 库）之前，保证 standalone 自测也能实际执行它们。
        caseAbstractMixinThisDirect(abstractThisJar);
        out.println();
        caseUnsupported(badJars);
        out.println();
        caseRealShadowClass(realJar);
        out.println();
        out.println("[summary] " + passed + " passed, " + failed + " failed");
    }

    private static void printHeader() {
        out.println("=== MixinSelfTest: hand-rolled minimal Mixin converter (ASM) ===");
        out.println("[java ] " + System.getProperty("java.vm.name") + " "
                + System.getProperty("java.runtime.version"));
        String asmVersion;
        try {
            Package pkg = org.objectweb.asm.ClassReader.class.getPackage();
            asmVersion = pkg.getImplementationVersion() != null ? pkg.getImplementationVersion()
                    : "unknown (jar without manifest version)";
        } catch (Throwable t) {
            asmVersion = "unavailable: " + t;
        }
        out.println("[asm  ] ClassReader from " + org.objectweb.asm.ClassReader.class.getProtectionDomain()
                .getCodeSource().getLocation() + " version=" + asmVersion);
        out.println("[work ] " + work);
        out.println("[shadow-tree] " + shadowDir);
    }

    // ------------------------------------------------------------------ case 1: config parser

    private static void caseConfigParser() {
        out.println("--- Case 1: mixin config parsing (Fabric format) ---");
        MixinConfig config = MixinConfigParser.parse(
                "{\"required\":true,\"package\":\"com.example.mixin\",\"compatibilityLevel\":\"JAVA_21\","
                        + "\"mixins\":[\"MixinFoo\"],\"client\":[\"MixinClient\"],"
                        + "\"server\":[\"MixinServer\"],\"injectors\":{\"defaultRequire\":2},"
                        + "\"refmap\":\"example-refmap.json\",\"minVersion\":\"0.8\"}",
                "example.mixins.json");
        out.println("[config] " + config);
        check("config package parsed", "com.example.mixin".equals(config.packageName()));
        check("config defaultRequire=2", config.defaultRequire() == 2);
        check("config SERVER classes", config.mixinFqns(MixinSide.SERVER).equals(
                List.of("com.example.mixin.MixinFoo", "com.example.mixin.MixinServer")));
        check("config CLIENT classes", config.mixinFqns(MixinSide.CLIENT).equals(
                List.of("com.example.mixin.MixinFoo", "com.example.mixin.MixinClient")));
        check("config refmap parsed", "example-refmap.json".equals(config.refmap()));
        check("unknown keys noted", config.unknownKeys().contains("minVersion"));
        expectThrow("missing 'package' rejected", "missing required string key 'package'",
                () -> MixinConfigParser.parse("{\"mixins\":[\"X\"]}", "broken.mixins.json"));
    }

    // ------------------------------------------------------------------ case 2: good end-to-end

    private static void caseGoodEndToEnd(Path goodJar, Path refmapJar) throws Exception {
        out.println("--- Case 2: synthetic mod jar -> shadow class load -> injections ---");
        MixinDispatch.clear();
        MixinRegistry registry = new MixinRegistry();
        registry.setRefmapRemap(true);
        registry.registerJar(goodJar);
        registry.registerJar(refmapJar);
        for (String note : registry.notes()) {
            out.println("[registry] " + note);
        }
        ShadowClassLoader loader = registry.newShadowClassLoader(shadowClasses);
        registry.validateTargets(loader.shadowSource());
        out.println("[registry] targets present in shadow tree: " + registry.targets());

        Map<String, Class<?>> preloaded = loader.preloadAllTargets();
        out.println("[loader] preloaded: " + preloaded.keySet());
        for (String log : loader.transformationLog()) {
            out.println("[loader] " + log);
        }
        byte[] raw = loader.readShadowBytes("net.minecraft.world.level.Level");
        byte[] transformed = loader.transformedBytes("net.minecraft.world.level.Level");
        check("shadow bytes changed by transform", transformed != null && raw.length != transformed.length);
        MixinVerifier.VerifyResult verifyResult = MixinVerifier.verify(transformed,
                "net.minecraft.world.level.Level");
        out.println("[verify] " + verifyResult.summary());
        check("transformed class verified by ASM dataflow checker", verifyResult.methodsChecked() >= 4);

        Class<?> levelClass = preloaded.get("net.minecraft.world.level.Level");
        Object level = levelClass.getDeclaredConstructor().newInstance();
        check("TAIL <clinit> handler fired during target class initialization",
                "fired".equals(System.getProperty("mcchajian.selftest.clinit.tail")));
        System.clearProperty("mcchajian.selftest.clinit.tail");
        Object athrowOk = levelClass.getMethod("athrowPendingProbe", int.class).invoke(level, 1);
        check("ATHROW with pending operands (switch expression throw) accepted by verifier",
                Integer.valueOf(10).equals(athrowOk));
        boolean athrowThrew = false;
        try {
            levelClass.getMethod("athrowPendingProbe", int.class).invoke(level, 2);
        } catch (java.lang.reflect.InvocationTargetException e) {
            athrowThrew = e.getCause() instanceof IllegalArgumentException;
        }
        check("pending-operand throw branch still throws IllegalArgumentException at runtime",
                athrowThrew);

        // ---- HEAD (non-cancellable)
        String tickOut = capture(() -> levelClass.getMethod("tick").invoke(level));
        printCaptured(tickOut);
        check("HEAD handler invoked", tickOut.contains("[mixin] HEAD tick handler called"));
        check("no-arg-ctor concrete mixin handler invoked via Unsafe holder",
                tickOut.contains("[mixin] NOCTOR HEAD tick handler called"));
        check("HEAD handler ran before shadow body",
                tickOut.indexOf("[mixin] HEAD") >= 0
                        && tickOut.indexOf("[mixin] HEAD") < tickOut.indexOf("[shadow] Level.tick body"));
        check("HEAD non-cancellable keeps body running", tickOut.contains("[shadow] Level.tick body"));

        // ---- abstract mixin with a this-free instance handler (round 61)
        String[] absHolder = new String[1];
        String absOut = capture(() -> {
            Object value = levelClass.getMethod("abstractProbe").invoke(level);
            absHolder[0] = String.valueOf(value);
        });
        printCaptured(absOut);
        check("abstract mixin instance handler invoked via generated holder",
                absOut.contains("[mixin] abstract HEAD probe target=true"));
        check("abstract mixin handler ran before body",
                absOut.indexOf("[mixin] abstract HEAD probe") < absOut.indexOf("[shadow] Level.abstractProbe body"));
        check("abstract mixin target value unchanged (77)", "77".equals(absHolder[0]));

        // ---- refmap remapping (round 62): named method + named @At(INVOKE) target
        String[] refHolder = new String[1];
        String refOut = capture(() -> {
            Object value = levelClass.getMethod("remappedProbe").invoke(level);
            refHolder[0] = String.valueOf(value);
        });
        printCaptured(refOut);
        check("refmap remapped @Inject method name matched target",
                refOut.contains("[mixin] REFMAP HEAD namedProbe remapped"));
        check("refmap remapped HEAD ran before body",
                refOut.indexOf("[mixin] REFMAP HEAD namedProbe") < refOut.indexOf("[shadow] Level.remappedProbe body"));
        check("refmap remapped @At(INVOKE) target matched call",
                refOut.contains("[mixin] REFMAP INVOKE namedHelper remapped"));
        check("refmap remapped INVOKE ran before helper",
                refOut.indexOf("[mixin] REFMAP INVOKE namedHelper") < refOut.indexOf("[shadow] Level.remappedHelper"));
        check("refmap remapped target value unchanged (55)", "55".equals(refHolder[0]));

        // ---- @ModifyArg (round 63): replace an argument of the matched call
        String[] modArgHolder = new String[1];
        String modArgOut = capture(() -> {
            Object value = levelClass.getMethod("modArgProbe", int.class).invoke(level, 3);
            modArgHolder[0] = String.valueOf(value);
        });
        printCaptured(modArgOut);
        check("ModifyArg handler invoked with original argument",
                modArgOut.contains("[mixin] ModifyArg add arg1 5 -> 15"));
        check("ModifyArg replaced call argument before call",
                modArgOut.contains("[shadow] Level.add a=3 b=15"));
        check("ModifyArg call result uses replaced arg (18)", "18".equals(modArgHolder[0]));
        String[] modArgStrHolder = new String[1];
        String modArgStrOut = capture(() -> {
            Object value = levelClass.getMethod("modArgStringProbe", String.class).invoke(level, "world");
            modArgStrHolder[0] = String.valueOf(value);
        });
        printCaptured(modArgStrOut);
        check("ModifyArg reference handler got arg + CallbackInfo",
                modArgStrOut.contains("[mixin] ModifyArg greet world ci=true"));
        check("ModifyArg reference call argument replaced",
                modArgStrOut.contains("[shadow] Level.greet who=world!"));
        check("ModifyArg leaves the caller local unchanged (world)",
                "world".equals(modArgStrHolder[0]));

        // ---- @Redirect (round 64): replace the matched call entirely
        String[] redirHolder = new String[1];
        String redirOut = capture(() -> {
            Object value = levelClass.getMethod("redirectProbe", int.class).invoke(level, 4);
            redirHolder[0] = String.valueOf(value);
        });
        printCaptured(redirOut);
        check("Redirect static handler invoked with invocation arg",
                redirOut.contains("[mixin] REDIRECT static originalStatic arg=4 -> 40"));
        check("Redirect static replaced call (original body skipped)",
                !redirOut.contains("[shadow] Level.originalStatic body"));
        check("Redirect static result used by caller (40)", "40".equals(redirHolder[0]));
        String[] redirInstHolder = new String[1];
        String redirInstOut = capture(() -> {
            Object value = levelClass.getMethod("redirectInstanceProbe", int.class).invoke(level, 5);
            redirInstHolder[0] = String.valueOf(value);
        });
        printCaptured(redirInstOut);
        check("Redirect instance handler got receiver + args",
                redirInstOut.contains("[mixin] REDIRECT instance self=true a=5 b=2"));
        check("Redirect instance replaced call (original body skipped)",
                !redirInstOut.contains("[shadow] Level.instanceMethod body"));
        check("Redirect instance result used by caller (8)", "8".equals(redirInstHolder[0]));

        // ---- RETURN (+ cancellable RETURN skips later RETURN hooks)
        String[] scoreHolder = new String[1];
        String returnOut = capture(() -> {
            Object value = levelClass.getMethod("getScore").invoke(level);
            scoreHolder[0] = String.valueOf(value);
        });
        printCaptured(returnOut);
        check("RETURN hook invoked", returnOut.contains("[mixin] RETURN-1 getScore handler called"));
        check("RETURN cancellation skipped the next RETURN hook",
                !returnOut.contains("[mixin] RETURN-2 should be skipped"));
        check("RETURN hook ran after body", returnOut.contains("[shadow] Level.getScore body")
                && returnOut.indexOf("[shadow] Level.getScore body")
                        < returnOut.indexOf("[mixin] RETURN-1"));
        check("RETURN method value unchanged (7)", "7".equals(scoreHolder[0]));

        // ---- TAIL (Mixin TAIL: only before the last RETURN; early return does not run it)
        String[] tailHolder = new String[1];
        String tailOut = capture(() -> {
            Object value = levelClass.getMethod("tailOnly", int.class).invoke(level, 3);
            tailHolder[0] = String.valueOf(value);
        });
        printCaptured(tailOut);
        check("TAIL hook invoked on normal return",
                tailOut.contains("[mixin] TAIL tailOnly handler called"));
        check("TAIL hook ran after body", tailOut.contains("[shadow] Level.tailOnly body")
                && tailOut.indexOf("[shadow] Level.tailOnly body")
                        < tailOut.indexOf("[mixin] TAIL tailOnly"));
        check("TAIL method value unchanged (6)", "6".equals(tailHolder[0]));
        String tailEarlyOut = capture(() -> levelClass.getMethod("tailOnly", int.class).invoke(level, -1));
        printCaptured(tailEarlyOut);
        check("TAIL hook skipped on early return (TAIL != RETURN)",
                tailEarlyOut.contains("[shadow] Level.tailOnly early return")
                && !tailEarlyOut.contains("[mixin] TAIL tailOnly"));

        // ---- CallbackInfoReturnable (round 58): HEAD override / HEAD pass-through / RETURN rewrite
        String[] computeHolder = new String[1];
        String computeOut = capture(() -> {
            Object value = levelClass.getMethod("compute", int.class).invoke(level, 5);
            computeHolder[0] = String.valueOf(value);
        });
        printCaptured(computeOut);
        check("CIR HEAD handler invoked", computeOut.contains("[mixin] CIR HEAD compute set 42"));
        check("CIR HEAD override returned 42", "42".equals(computeHolder[0]));
        check("CIR HEAD override skipped body", !computeOut.contains("[shadow] Level.compute body"));
        String[] passHolder = new String[1];
        String passOut = capture(() -> {
            Object value = levelClass.getMethod("passthrough", int.class).invoke(level, 5);
            passHolder[0] = String.valueOf(value);
        });
        printCaptured(passOut);
        check("CIR HEAD without setReturnValue still runs body",
                passOut.contains("[shadow] Level.passthrough body value=5")
                && "15".equals(passHolder[0]));
        String[] labelHolder = new String[1];
        String labelOut = capture(() -> {
            Object value = levelClass.getMethod("label", int.class).invoke(level, 3);
            labelHolder[0] = String.valueOf(value);
        });
        printCaptured(labelOut);
        check("CIR RETURN handler saw current returned value",
                labelOut.contains("[mixin] CIR RETURN label old=v3 value=3"));
        check("CIR RETURN rewrite applied to result", "v3!3".equals(labelHolder[0]));
        check("CIR RETURN ran after body", labelOut.indexOf("[shadow] Level.label body")
                < labelOut.indexOf("[mixin] CIR RETURN label"));

        // ---- @At(INVOKE) (round 60): hook before matching call; cancellable skips the call
        String[] invokeHolder = new String[1];
        String invokeOut = capture(() -> {
            Object value = levelClass.getMethod("invokeHelper", int.class).invoke(level, 4);
            invokeHolder[0] = String.valueOf(value);
        });
        printCaptured(invokeOut);
        check("INVOKE handler invoked with target arg",
                invokeOut.contains("[mixin] INVOKE helper value=4"));
        check("INVOKE handler ran before the matched call",
                invokeOut.indexOf("[mixin] INVOKE helper") < invokeOut.indexOf("[shadow] Level.helper"));
        check("INVOKE observation does not change result", "9".equals(invokeHolder[0]));
        // ---- parameterised handlers: target args prefix + CallbackInfo (any position)
        String[] addHolder = new String[1];
        String addOut = capture(() -> {
            Object value = levelClass.getMethod("addScore", int.class, String.class)
                    .invoke(level, 5, "abc");
            addHolder[0] = String.valueOf(value);
        });
        printCaptured(addOut);
        check("param HEAD handler invoked with target args",
                addOut.contains("[mixin] HEAD addScore a=5 tag=abc targetPresent=true"));
        check("param HEAD ran before body", addOut.contains("[shadow] Level.addScore body a=5 tag=abc")
                && addOut.indexOf("[mixin] HEAD addScore") < addOut.indexOf("[shadow] Level.addScore"));
        check("param RETURN handler (CallbackInfo first) invoked with target args",
                addOut.contains("[mixin] RETURN addScore a=5 tag=abc"));
        check("param RETURN ran after body", addOut.indexOf("[shadow] Level.addScore body")
                < addOut.indexOf("[mixin] RETURN addScore"));
        check("param method value unchanged (12)", "12".equals(addHolder[0]));

        // ---- cancellable HEAD on void method
        String explodeOut = capture(() -> levelClass.getMethod("explode").invoke(level));
        printCaptured(explodeOut);
        check("cancellable handler invoked", explodeOut.contains("[mixin] cancellable explode handler"));
        check("cancellable HEAD skipped the whole body",
                !explodeOut.contains("Level.explode body"));

        // ---- cancellable HEAD on value-returning static method -> JVM default value
        String[] staticHolder = new String[1];
        String staticOut = capture(() -> {
            Object value = levelClass.getMethod("staticName").invoke(null);
            staticHolder[0] = String.valueOf(value);
        });
        printCaptured(staticOut);
        check("cancellable static handler got null target",
                staticOut.contains("target=null"));
        check("cancellable HEAD non-void returned default value (null)", "null".equals(staticHolder[0]));
        check("cancellable HEAD non-void skipped body",
                !staticOut.contains("[shadow] Level.staticName body"));

        // ---- @ModifyVariable
        String[] damageHolder = new String[1];
        String damageOut = capture(() -> {
            Object value = levelClass.getMethod("damage", int.class).invoke(level, 5);
            damageHolder[0] = String.valueOf(value);
        });
        printCaptured(damageOut);
        check("ModifyVariable handler invoked", damageOut.contains("amount 5 -> 10"));
        check("ModifyVariable rewrote the local (target saw amount=10)",
                damageOut.contains("[shadow] Level.damage body amount=10"));
        check("ModifyVariable result propagated (-3)", "-3".equals(damageHolder[0]));

        // 第 65 轮：无 index 的 @ModifyVariable 按 handler 参数类型选参 + ordinal 选第 N 个同类型参数
        String[] autoVarHolder = new String[1];
        String autoVarOut = capture(() -> {
            Object value = levelClass.getMethod("autoVarProbe", int.class, String.class, double.class)
                    .invoke(level, 3, "x", 2.5);
            autoVarHolder[0] = String.valueOf(value);
        });
        printCaptured(autoVarOut);
        check("ModifyVariable auto-selection handler invoked with original double",
                autoVarOut.contains("[mixin] ModifyVariable auto scale 2.5 -> 5.0"));
        check("ModifyVariable auto-selection rewrote the double parameter",
                autoVarOut.contains("[shadow] Level.autoVarProbe a=3 tag=x scale=5.0"));
        check("ModifyVariable auto-selection result propagated (15.0)",
                "15.0".equals(autoVarHolder[0]));
        String[] ordinalVarHolder = new String[1];
        String ordinalVarOut = capture(() -> {
            Object value = levelClass.getMethod("ordinalVarProbe", int.class, int.class)
                    .invoke(level, 4, 5);
            ordinalVarHolder[0] = String.valueOf(value);
        });
        printCaptured(ordinalVarOut);
        check("ModifyVariable ordinal handler invoked with second int",
                ordinalVarOut.contains("[mixin] ModifyVariable ordinal second 5 -> 105"));
        check("ModifyVariable ordinal rewrote only the second parameter",
                ordinalVarOut.contains("[shadow] Level.ordinalVarProbe first=4 second=105"));
        check("ModifyVariable ordinal result propagated (109)", "109".equals(ordinalVarHolder[0]));

        // 第 66 轮：@ModifyConstant 常量替换 + 目标实参前缀捕获
        String[] constantHolder = new String[1];
        String constantOut = capture(() -> {
            Object value = levelClass.getMethod("constantProbe", int.class).invoke(level, 4);
            constantHolder[0] = String.valueOf(value);
        });
        printCaptured(constantOut);
        check("ModifyConstant int handler saw constant and target arg",
                constantOut.contains("[mixin] ModifyConstant int 3 a=4 -> 13"));
        check("ModifyConstant int replaced constant in body (a*13 = 52)",
                constantOut.contains("[shadow] Level.constantProbe a=4 v=52"));
        check("ModifyConstant int result propagated (52)", "52".equals(constantHolder[0]));
        String[] constantDoubleHolder = new String[1];
        String constantDoubleOut = capture(() -> {
            Object value = levelClass.getMethod("constantDoubleProbe", double.class)
                    .invoke(level, 2.0d);
            constantDoubleHolder[0] = String.valueOf(value);
        });
        printCaptured(constantDoubleOut);
        check("ModifyConstant double handler saw constant 1.5",
                constantDoubleOut.contains("[mixin] ModifyConstant double 1.5 -> 3.0"));
        check("ModifyConstant double replaced constant in body (d+3.0 = 5.0)",
                constantDoubleOut.contains("[shadow] Level.constantDoubleProbe d=2.0 v=5.0"));
        check("ModifyConstant double result propagated (5.0)",
                "5.0".equals(constantDoubleHolder[0]));

        // 第 68 轮：@At("RETURN", ordinal=N) 只命中第 N 个 return；前缀通配 method="wildProbe*"
        String[] ordRetEarlyHolder = new String[1];
        String ordRetEarlyOut = capture(() -> {
            Object value = levelClass.getMethod("ordinalReturnProbe", int.class).invoke(level, 5);
            ordRetEarlyHolder[0] = String.valueOf(value);
        });
        printCaptured(ordRetEarlyOut);
        check("RETURN ordinal=1 does not fire on the first return (early path)",
                !ordRetEarlyOut.contains("[mixin] RETURN ordinal=1"));
        check("RETURN ordinal=1 early return unchanged (5)", "5".equals(ordRetEarlyHolder[0]));
        String[] ordRetLateHolder = new String[1];
        String ordRetLateOut = capture(() -> {
            Object value = levelClass.getMethod("ordinalReturnProbe", int.class).invoke(level, 0);
            ordRetLateHolder[0] = String.valueOf(value);
        });
        printCaptured(ordRetLateOut);
        check("RETURN ordinal=1 fires on the second return with old value 1",
                ordRetLateOut.contains("[mixin] RETURN ordinal=1 old=1"));
        check("RETURN ordinal=1 rewritten return value propagated (99)",
                "99".equals(ordRetLateHolder[0]));
        String wildOut = capture(() -> {
            levelClass.getMethod("wildProbeA").invoke(level);
            levelClass.getMethod("wildProbeB").invoke(level);
        });
        printCaptured(wildOut);
        check("wildcard method prefix matched both target methods",
                wildOut.contains("[shadow] Level.wildProbeA body")
                        && wildOut.contains("[shadow] Level.wildProbeB body")
                        && wildOut.split("\\[mixin\\] wildcard HEAD fires", -1).length - 1 == 2);

        // 第 70 轮：MixinExtras @ModifyReturnValue（RETURN 全部返回点 + 目标实参前缀；TAIL 仅最后 return）
        String[] mrvHolder = new String[1];
        String mrvOut = capture(() -> {
            Object value = levelClass.getMethod("mrvProbe", int.class).invoke(level, 5);
            mrvHolder[0] = String.valueOf(value);
        });
        printCaptured(mrvOut);
        check("ModifyReturnValue handler saw original return value and target arg",
                mrvOut.contains("[mixin] ModifyReturnValue int value=15 a=5 -> 20"));
        check("ModifyReturnValue int rewritten result propagated (20)",
                "20".equals(mrvHolder[0]));
        String[] mrvTailHolder = new String[1];
        String mrvTailOut = capture(() -> {
            Object value = levelClass.getMethod("mrvTailProbe", String.class).invoke(level, "x");
            mrvTailHolder[0] = String.valueOf(value);
        });
        printCaptured(mrvTailOut);
        check("ModifyReturnValue TAIL handler saw the last return value (x!)",
                mrvTailOut.contains("[mixin] ModifyReturnValue tail value=x!"));
        check("ModifyReturnValue TAIL rewritten result propagated ([x!])",
                "[x!]".equals(mrvTailHolder[0]));
        String[] mrvNullHolder = new String[1];
        String mrvNullOut = capture(() -> {
            Object value = levelClass.getMethod("mrvTailProbe", String.class)
                    .invoke(level, (Object) null);
            mrvNullHolder[0] = String.valueOf(value);
        });
        printCaptured(mrvNullOut);
        check("ModifyReturnValue TAIL skips early return (null path unchanged)",
                !mrvNullOut.contains("[mixin] ModifyReturnValue tail")
                        && "null".equals(mrvNullHolder[0]));
        String[] mrvOrdEarlyHolder = new String[1];
        String mrvOrdEarlyOut = capture(() -> {
            Object value = levelClass.getMethod("mrvOrdinalProbe", int.class).invoke(level, 5);
            mrvOrdEarlyHolder[0] = String.valueOf(value);
        });
        printCaptured(mrvOrdEarlyOut);
        check("ModifyReturnValue RETURN ordinal=1 skips the first return",
                !mrvOrdEarlyOut.contains("[mixin] ModifyReturnValue ordinal=1")
                        && "5".equals(mrvOrdEarlyHolder[0]));
        String[] mrvOrdLateHolder = new String[1];
        String mrvOrdLateOut = capture(() -> {
            Object value = levelClass.getMethod("mrvOrdinalProbe", int.class).invoke(level, 0);
            mrvOrdLateHolder[0] = String.valueOf(value);
        });
        printCaptured(mrvOrdLateOut);
        check("ModifyReturnValue RETURN ordinal=1 rewrites the second return (7 -> 107)",
                mrvOrdLateOut.contains("[mixin] ModifyReturnValue ordinal=1 value=7")
                        && "107".equals(mrvOrdLateHolder[0]));

        loader.close();
        MixinDispatch.clear();
        registry.close();
    }

    // ------------------------------------------------------------------ case 3: real shadow class

    private static void caseRealShadowClass(Path realJar) throws Exception {
        out.println("--- Case 3: real generated shadow class (named namespace, 397 compiled classes) ---");
        MixinDispatch.clear();
        MixinRegistry registry = new MixinRegistry();
        registry.registerJar(realJar);
        for (String note : registry.notes()) {
            out.println("[registry] " + note);
        }
        ShadowSource source = ShadowSource.open(shadowDir);
        registry.validateTargets(source);
        ShadowClassLoader loader = new ShadowClassLoader(source, registry,
                MixinSelfTest.class.getClassLoader(), true);
        Class<?> targetClass = loader.loadShadowClass("net.minecraft.advancements.AdvancementProgress");
        byte[] transformed = loader.transformedBytes("net.minecraft.advancements.AdvancementProgress");
        check("real shadow class transformed", transformed != null);
        MixinVerifier.VerifyResult result = MixinVerifier.verify(transformed,
                "net.minecraft.advancements.AdvancementProgress");
        out.println("[verify] " + result.summary());
        check("real shadow class bytecode verified", result.methodsChecked() > 0);

        Object instance = targetClass.getDeclaredConstructor().newInstance();
        String[] failure = new String[1];
        java.lang.invoke.MethodHandle handle = java.lang.invoke.MethodHandles.lookup().findVirtual(
                targetClass, "countCompletedRequirements",
                java.lang.invoke.MethodType.methodType(int.class));
        String handlerOut = capture(() -> {
            try {
                Object value = handle.invoke(instance);
                failure[0] = "no exception (unexpected value " + value + ")";
            } catch (Throwable t) {
                failure[0] = String.valueOf(t);
            }
        });
        printCaptured(handlerOut);
        out.println("[jvm   ] target method threw after the handler: " + failure[0]);
        check("real shadow HEAD handler invoked", handlerOut.contains("[mixin] real shadow HEAD handler called"));
        // The injected handler must run first, then the real shadow body must still execute and
        // fail honestly (the shadow layer never invents a value).  Which explicit shadow-layer
        // message comes out depends on how the class was generated: an old stub ("not wired"), a
        // dispatched C method whose curated table/Java tree generations differ ("C++ dispatch ..."
        // fingerprint mismatch), an unimplemented entry ("not implemented in C++"), an
        // uncarryable signature ("cannot carry") or an unbound shadow object ("not bound").
        final boolean honestShadowFailure = failure[0].contains("shadow:")
                && (failure[0].contains("not wired")
                    || failure[0].contains("C++ dispatch")
                    || failure[0].contains("not implemented in C++")
                    || failure[0].contains("cannot carry")
                    || failure[0].contains("not bound"));
        check("real shadow body executed after handler", honestShadowFailure);
        out.println("[jvm   ] defineClass+link+execute accepted the transformed real shadow class");
        loader.close();
        MixinDispatch.clear();
        registry.close();
    }

    // ------------------------------------------------------------------ case 4: unsupported / errors

    private static void caseUnsupported(Map<String, Path> badJars) throws Exception {
        out.println("--- Case 4: unsupported mixins / missing injection points must fail loudly ---");

        expectThrow("@Redirect at non-INVOKE rejected at scan time",
                "only @At(\"INVOKE\") is implemented for @Redirect",
                () -> registerOnly(badJars.get("MixinBadRedirect")));
        expectThrow("@Overwrite + injector conflict rejected at scan time",
                "a method cannot be both @Overwrite and an injector",
                () -> registerOnly(badJars.get("MixinOverwrite")));
        expectThrow("@At(\"INVOKE\") rejected at scan time",
                "@At(\"INVOKE\")",
                () -> registerOnly(badJars.get("MixinBadAt")));
        expectThrow("@ModifyVariable at RETURN rejected at scan time",
                "only @At(\"HEAD\") is implemented for @ModifyVariable",
                () -> registerOnly(badJars.get("MixinBadModifyAt")));
        expectThrow("@Inject handler signature rejected at scan time",
                "@Inject handler signature",
                () -> registerOnly(badJars.get("MixinBadHandlerSig")));
        expectThrow("mismatched @Inject.method/@Inject.desc array lengths rejected at scan time",
                "does not match method array length",
                () -> registerOnly(badJars.get("MixinBadMultiMethod")));
        expectThrow("@Shadow missing on target rejected at load time",
                "@Shadow field not found",
                () -> loadWithMixin(badJars.get("MixinBadShadow"), shadowClasses,
                        "net.minecraft.world.level.Level"));
        expectThrow("missing injection point rejected (defaultRequire=1)",
                "injection point not found",
                () -> loadWithMixin(badJars.get("MixinBadMethod"), shadowClasses,
                        "net.minecraft.world.level.Level"));
        expectThrow("mixin target not in shadow tree rejected by validateTargets",
                "not present in",
                () -> {
                    MixinDispatch.clear();
                    MixinRegistry registry = new MixinRegistry();
                    registry.registerJar(badJars.get("MixinBadTarget"));
                    ShadowSource source = ShadowSource.open(shadowClasses);
                    try {
                        registry.validateTargets(source);
                    } finally {
                        registry.close();
                    }
                });
        expectThrow("mixin target not in shadow tree rejected by preloadAllTargets",
                "not present in the shadow tree",
                () -> {
                    MixinDispatch.clear();
                    MixinRegistry registry = new MixinRegistry();
                    registry.registerJar(badJars.get("MixinBadTarget"));
                    ShadowSource source = ShadowSource.open(shadowClasses);
                    try (ShadowClassLoader loader = new ShadowClassLoader(source, registry,
                            MixinSelfTest.class.getClassLoader(), true)) {
                        loader.preloadAllTargets();
                    }
                });
        expectThrow("no-arg-ctor mixin handler using this rejected (Unsafe holder not used)",
                "uses this", () -> registerOnly(badJars.get("MixinNoCtorThis")));
        expectThrow("direct-copy-ineligible abstract handler (inner class + shadow) rejected",
                "target state is not merged",
                () -> registerOnly(badJars.get("MixinLevelAbstractBad")));
    }

    private static void registerOnly(Path jar) {
        MixinDispatch.clear();
        MixinRegistry registry = new MixinRegistry();
        try {
            registry.registerJar(jar);
        } finally {
            registry.close();
        }
    }

    private static void caseAbstractMixinThisDirect(Path jar) throws Exception {
        out.println("--- Case 5: abstract mixin handler using this(target) -> target-merged direct copy ---");
        MixinDispatch.clear();
        MixinRegistry registry = new MixinRegistry();
        try {
            registry.registerJar(jar);
            ShadowSource source = ShadowSource.open(shadowClasses);
            try (ShadowClassLoader loader = new ShadowClassLoader(source, registry,
                    MixinSelfTest.class.getClassLoader(), true)) {
                // 父目标 LevelBase 先于 Level 变换（父目标混入织入的接口/default 方法在子目标
                // handler 解析时可见）。
                Map<String, Class<?>> preloaded = loader.preloadAllTargets();
                Class<?> levelClass = preloaded.get("net.minecraft.world.level.Level");
                Object level = levelClass.getDeclaredConstructor().newInstance();
                String[] holder = new String[1];
                String absOut = capture(() -> {
                    Object value = levelClass.getMethod("absThisProbe").invoke(level);
                    holder[0] = String.valueOf(value);
                });
                printCaptured(absOut);
                check("abstract THIS handler ran directly in target class",
                        absOut.contains("[mixin] DIRECT abstract THIS handler ran on target"));
                check("direct handler sees this == CallbackInfo.getTarget()",
                        "true".equals(System.getProperty(
                                "mcchajian.selftest.direct.this_is_target")));
                System.clearProperty("mcchajian.selftest.direct.this_is_target");
                check("direct handler ran before target body",
                        absOut.indexOf("[mixin] DIRECT abstract THIS") >= 0
                                && absOut.indexOf("[mixin] DIRECT abstract THIS")
                                < absOut.indexOf("[shadow] Level.absThisProbe body"));
                check("direct copied static helper called (11)",
                        "11".equals(System.getProperty(
                                "mcchajian.selftest.direct.helper_static")));
                check("direct copied instance helper called (22)",
                        "22".equals(System.getProperty(
                                "mcchajian.selftest.direct.helper_instance")));
                System.clearProperty("mcchajian.selftest.direct.helper_static");
                System.clearProperty("mcchajian.selftest.direct.helper_instance");
                check("direct target method result unchanged (88)", "88".equals(holder[0]));
                check("only the indirect static handlers are registered (direct-only none)",
                        MixinDispatch.registeredCount() == 5);
                check("direct @ModifyArg hook result (15+1=16)",
                        Integer.valueOf(16).equals(levelClass.getMethod("directArgProbe", int.class)
                                .invoke(level, Integer.valueOf(5))));
                check("direct @ModifyArg handler ran on target (this cast)",
                        "true".equals(System.getProperty("mcchajian.selftest.direct.arg_this")));
                check("direct @ModifyVariable hook result ((5+20)+5=30)",
                        Integer.valueOf(30).equals(levelClass.getMethod("directVarProbe", int.class)
                                .invoke(level, Integer.valueOf(5))));
                check("direct @ModifyVariable handler ran on target (this cast)",
                        "true".equals(System.getProperty("mcchajian.selftest.direct.var_this")));
                check("direct @ModifyConstant hook result (5+(7+100)=112)",
                        Integer.valueOf(112).equals(levelClass.getMethod("directConstProbe", int.class)
                                .invoke(level, Integer.valueOf(5))));
                check("direct @ModifyConstant handler ran on target (this cast)",
                        "true".equals(System.getProperty("mcchajian.selftest.direct.const_this")));
                check("direct @ModifyReturnValue hook result (3+7=10)",
                        Integer.valueOf(10).equals(levelClass.getMethod("directReturnProbe")
                                .invoke(level)));
                check("direct @ModifyReturnValue handler ran on target (this cast)",
                        "true".equals(System.getProperty("mcchajian.selftest.direct.return_this")));
                check("direct @Redirect hook result (redirected)",
                        "redirected".equals(levelClass.getMethod("directRedirectProbe").invoke(level)));
                check("direct @Redirect handler ran on target (this cast)",
                        "true".equals(System.getProperty("mcchajian.selftest.direct.redirect_this")));
                check("concrete no-arg mixin direct @Inject result unchanged (5)",
                        Integer.valueOf(5).equals(levelClass.getMethod("directConcreteProbe")
                                .invoke(level)));
                check("concrete no-arg mixin handler ran on target (this cast)",
                        "true".equals(System.getProperty(
                                "mcchajian.selftest.direct.concrete_this")));
                check("direct @ModifyArg @Local capture result ((5+3)+1=9)",
                        Integer.valueOf(9).equals(levelClass.getMethod("directSugarArgProbe",
                                String.class, int.class).invoke(level, "abc", Integer.valueOf(5))));
                check("direct @ModifyArg @Local capture handler ran on target",
                        "true".equals(System.getProperty(
                                "mcchajian.selftest.direct.argcap_this")));
                check("indirect @ModifyVariable implicit capture result ((5+4)+5=14)",
                        Integer.valueOf(14).equals(levelClass.getMethod("directSugarVarProbe",
                                int.class, String.class).invoke(level, Integer.valueOf(5), "abcd")));
                check("indirect @ModifyArg @Local capture result ((5+3)+1=9)",
                        Integer.valueOf(9).equals(levelClass.getMethod("directSugarArgProbe2",
                                String.class, int.class).invoke(level, "xyz", Integer.valueOf(5))));
                check("direct @ModifyVariable implicit capture result ((5+3)+5=13)",
                        Integer.valueOf(13).equals(levelClass.getMethod("directSugarVarProbe2",
                                int.class, String.class).invoke(level, Integer.valueOf(5), "abc")));
                check("direct @ModifyVariable implicit capture handler ran on target",
                        "true".equals(System.getProperty(
                                "mcchajian.selftest.direct.varcap_this")));
                Object ctor = levelClass.getDeclaredConstructor(String.class, int.class)
                        .newInstance("ctor", Integer.valueOf(7));
                check("ctor TAIL static handler ran with target args",
                        "ctor".equals(System.getProperty("mcchajian.selftest.ctor.arg.tag"))
                                && "7".equals(System.getProperty(
                                        "mcchajian.selftest.ctor.arg.value")));
                check("ctor TAIL direct this handler ran on target",
                        "true".equals(System.getProperty("mcchajian.selftest.ctor.this")));
                check("ctor TAIL hooks run after constructor body (value=8)",
                        Integer.valueOf(8).equals(levelClass.getField("ctorValue").get(ctor)));
                check("ctor body ran before TAIL hook (tag=ctor)",
                        "ctor".equals(levelClass.getField("ctorTag").get(ctor)));
                check("ctor RETURN direct handler ran on target",
                        "true".equals(System.getProperty("mcchajian.selftest.ctor.return")));
                check("ctor RETURN wildcard method=<init>* direct handler ran",
                        "true".equals(System.getProperty("mcchajian.selftest.ctor.any")));
                System.clearProperty("mcchajian.selftest.ctor.return");
                System.clearProperty("mcchajian.selftest.ctor.any");
                for (String prop : new String[] {"arg_this", "var_this", "const_this",
                        "return_this", "redirect_this", "concrete_this", "argcap_this",
                        "varcap_this"}) {
                    System.clearProperty("mcchajian.selftest.direct." + prop);
                }
                System.clearProperty("mcchajian.selftest.ctor.arg.tag");
                System.clearProperty("mcchajian.selftest.ctor.arg.value");
                System.clearProperty("mcchajian.selftest.ctor.this");
                Object fieldLevel = levelClass.getDeclaredConstructor().newInstance();
                check("FIELD write probe result unchanged (7+1=8)",
                        Integer.valueOf(8).equals(levelClass.getMethod("fieldWriteProbe", int.class)
                                .invoke(fieldLevel, Integer.valueOf(7))));
                check("FIELD shift=BEFORE sees old value 0",
                        "0".equals(System.getProperty("mcchajian.selftest.field.before")));
                check("FIELD shift=AFTER sees written value 7",
                        "7".equals(System.getProperty("mcchajian.selftest.field.after")));
                check("FIELD GETSTATIC opcode+ordinal+AFTER result preserved (5)",
                        Integer.valueOf(5).equals(levelClass.getMethod("staticReadProbe")
                                .invoke(fieldLevel)));
                check("FIELD GETSTATIC shift=AFTER handler saw value 5",
                        "5".equals(System.getProperty("mcchajian.selftest.field.static")));
                check("INVOKE shift=AFTER result preserved (10+1=11)",
                        Integer.valueOf(11).equals(levelClass.getMethod("invokeAfterProbe",
                                int.class).invoke(fieldLevel, Integer.valueOf(5))));
                check("INVOKE shift=AFTER handler ran on target",
                        "true".equals(System.getProperty("mcchajian.selftest.invoke.after")));
                check("Inject method array A result unchanged (21)",
                        Integer.valueOf(21).equals(levelClass.getMethod("multiProbeA")
                                .invoke(fieldLevel)));
                check("Inject method array B result unchanged (22)",
                        Integer.valueOf(22).equals(levelClass.getMethod("multiProbeB")
                                .invoke(fieldLevel)));
                check("Inject method array handler ran once per target method (2)",
                        "2".equals(System.getProperty("mcchajian.selftest.multi")));
                Object ownLevel = levelClass.getDeclaredConstructor().newInstance();
                check("abstract own-field target result unchanged (7)",
                        Integer.valueOf(7).equals(levelClass.getMethod("ownFieldProbe")
                                .invoke(ownLevel)));
                check("abstract own-field merged into target state (42)",
                        Integer.valueOf(42).equals(levelClass.getField("ownFieldSink")
                                .get(ownLevel)));
                check("abstract inherited target method call + StringConcat (own12)",
                        "own12".equals(System.getProperty(
                                "mcchajian.selftest.ownfield.tag")));
                Object lambdaLevel = levelClass.getDeclaredConstructor().newInstance();
                check("lambda target result unchanged (5)",
                        Integer.valueOf(5).equals(levelClass.getMethod("lambdaProbe")
                                .invoke(lambdaLevel)));
                check("lambda metafactory copy ran on target state (7)",
                        Integer.valueOf(7).equals(levelClass.getField("lambdaSink")
                                .get(lambdaLevel)));
                Object inheritedLevel = levelClass.getDeclaredConstructor().newInstance();
                check("inherited target method result unchanged (5)",
                        Integer.valueOf(5).equals(levelClass.getMethod("inheritedProbe")
                                .invoke(inheritedLevel)));
                check("inherited target field + method + parent-target mixin interface default (61)",
                        Integer.valueOf(61).equals(levelClass.getField("inheritedSink")
                                .get(inheritedLevel)));
                Object staticInitLevel = levelClass.getDeclaredConstructor().newInstance();
                check("static-init target method result unchanged (5)",
                        Integer.valueOf(5).equals(levelClass.getMethod("staticInitProbe")
                                .invoke(staticInitLevel)));
                check("mixin <clinit> static fields merged + handler ran (12+7=19)",
                        Integer.valueOf(19).equals(levelClass.getField("staticInitSink")
                                .get(null)));
                for (String prop : new String[] {"field.before", "field.after", "field.static",
                        "invoke.after", "multi", "ownfield.tag"}) {
                    System.clearProperty("mcchajian.selftest." + prop);
                }
            }
        } finally {
            MixinDispatch.clear();
            registry.close();
        }
    }

    private static void loadWithMixin(Path jar, Path shadowRoot, String targetClass) throws Exception {
        MixinDispatch.clear();
        MixinRegistry registry = new MixinRegistry();
        try {
            registry.registerJar(jar);
            ShadowSource source = ShadowSource.open(shadowRoot);
            try (ShadowClassLoader loader = new ShadowClassLoader(source, registry,
                    MixinSelfTest.class.getClassLoader(), true)) {
                loader.loadShadowClass(targetClass);
            }
        } finally {
            registry.close();
        }
    }

    // ------------------------------------------------------------------ workspace

    private static void prepareWorkDirectory() throws IOException {
        if (Files.exists(work)) {
            try (Stream<Path> stream = Files.walk(work)) {
                stream.sorted(Comparator.reverseOrder()).forEach(path -> {
                    try {
                        Files.deleteIfExists(path);
                    } catch (IOException e) {
                        throw new RuntimeException(e);
                    }
                });
            }
        }
        shadowClasses = work.resolve("shadow-classes");
        mixinClasses = work.resolve("mixin-classes");
        Files.createDirectories(work);
        Files.createDirectories(shadowClasses);
        Files.createDirectories(mixinClasses);
    }

    private static void writeShadowSources() throws IOException {
        Path root = work.resolve("src/shadow");
        writeSource(root, "net/minecraft/world/level/AddedApi.java", SHADOW_ADDED_API_SOURCE);
        writeSource(root, "net/minecraft/world/level/LevelBase.java", SHADOW_LEVEL_BASE_SOURCE);
        writeSource(root, "net/minecraft/world/level/Level.java", SHADOW_LEVEL_SOURCE);
    }

    private static void writeMixinSources() throws IOException {
        Path root = work.resolve("src/mixin");
        writeSource(root, "test/mixin/MixinLevel.java", MIXIN_LEVEL_SOURCE);
        writeSource(root, "test/mixin/MixinLevelAbstract.java", MIXIN_LEVEL_ABSTRACT_SOURCE);
        writeSource(root, "test/mixin/MixinLevelAbstractThis.java", MIXIN_LEVEL_ABSTRACT_THIS_SOURCE);
        writeSource(root, "test/mixin/MixinRefmap.java", MIXIN_REFMAP_SOURCE);
        writeSource(root, "test/mixin/MixinModifyArg.java", MIXIN_MODIFY_ARG_SOURCE);
        writeSource(root, "test/mixin/MixinRedirect.java", MIXIN_REDIRECT_SOURCE);
        writeSource(root, "test/mixin/MixinBadRedirect.java", MIXIN_BAD_REDIRECT_SOURCE);
        writeSource(root, "test/mixin/MixinAdvancementProgress.java", MIXIN_REAL_SOURCE);
        writeSource(root, "test/mixin/MixinOverwrite.java", MIXIN_OVERWRITE_SOURCE);
        writeSource(root, "test/mixin/MixinBadAt.java", MIXIN_BAD_AT_SOURCE);
        writeSource(root, "test/mixin/MixinBadModifyAt.java", MIXIN_BAD_MODIFY_AT_SOURCE);
        writeSource(root, "test/mixin/MixinBadHandlerSig.java", MIXIN_BAD_HANDLER_SIG_SOURCE);
        writeSource(root, "test/mixin/MixinBadMultiMethod.java", MIXIN_BAD_MULTI_METHOD_SOURCE);
        writeSource(root, "test/mixin/MixinBadShadow.java", MIXIN_BAD_SHADOW_SOURCE);
        writeSource(root, "test/mixin/MixinBadMethod.java", MIXIN_BAD_METHOD_SOURCE);
        writeSource(root, "test/mixin/MixinBadTarget.java", MIXIN_BAD_TARGET_SOURCE);
        writeSource(root, "test/mixin/MixinNoCtor.java", MIXIN_NO_CTOR_SOURCE);
        writeSource(root, "test/mixin/MixinNoCtorThis.java", MIXIN_NO_CTOR_THIS_SOURCE);
        writeSource(root, "test/mixin/MixinLevelAbstractBad.java", MIXIN_LEVEL_ABSTRACT_BAD_SOURCE);
        writeSource(root, "test/mixin/MixinLevelDirectAll.java", MIXIN_LEVEL_DIRECT_ALL_SOURCE);
        writeSource(root, "test/mixin/MixinLevelDirectConcrete.java",
                MIXIN_LEVEL_DIRECT_CONCRETE_SOURCE);
        writeSource(root, "test/mixin/MixinLevelSugar.java", MIXIN_LEVEL_SUGAR_SOURCE);
        writeSource(root, "test/mixin/MixinDirectCtor.java", MIXIN_DIRECT_CTOR_SOURCE);
        writeSource(root, "test/mixin/MixinLevelField.java", MIXIN_LEVEL_FIELD_SOURCE);
        writeSource(root, "test/mixin/MixinLevelOwnField.java", MIXIN_LEVEL_OWN_FIELD_SOURCE);
        writeSource(root, "test/mixin/MixinLevelLambda.java", MIXIN_LEVEL_LAMBDA_SOURCE);
        writeSource(root, "test/mixin/MixinLevelInherited.java", MIXIN_LEVEL_INHERITED_SOURCE);
        writeSource(root, "test/mixin/MixinLevelStaticInit.java", MIXIN_LEVEL_STATIC_INIT_SOURCE);
        writeSource(root, "test/mixin/MixinLevelBaseAdded.java", MIXIN_LEVEL_BASE_ADDED_SOURCE);
        writeSource(root, "com/llamalad7/mixinextras/sugar/Local.java", LOCAL_SUGAR_ANNOTATION_SOURCE);
    }

    private static void writeSource(Path root, String relative, String content) throws IOException {
        Path file = root.resolve(relative);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content, StandardCharsets.UTF_8);
    }

    private static void compileHeadless(Path sourceRoot, Path classesDir, String classpath) throws IOException {
        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        if (compiler == null) {
            throw new IllegalStateException("selftest needs a JDK (javac); run it with JDK 21, not a JRE");
        }
        List<String> sources = new ArrayList<String>();
        try (Stream<Path> stream = Files.walk(sourceRoot)) {
            stream.filter(path -> path.toString().endsWith(".java")).sorted()
                    .forEach(path -> sources.add(path.toString()));
        }
        List<String> args = new ArrayList<String>();
        args.add("-encoding");
        args.add("UTF-8");
        args.add("-proc:none");
        args.add("-nowarn");
        if (classpath != null && !classpath.isEmpty()) {
            args.add("-classpath");
            args.add(classpath);
        }
        args.add("-d");
        args.add(classesDir.toString());
        args.addAll(sources);
        ByteArrayOutputStream diagnostics = new ByteArrayOutputStream();
        int result = compiler.run(null, null,
                new PrintStream(diagnostics, true, StandardCharsets.UTF_8), args.toArray(new String[0]));
        if (result != 0) {
            throw new IllegalStateException("javac failed:\n" + diagnostics.toString(StandardCharsets.UTF_8));
        }
    }

    private static Path makeModJar(String jarName, List<String> simpleNames) throws IOException {
        return makeModJar(jarName, simpleNames, null);
    }

    private static Path makeModJar(String jarName, List<String> simpleNames,
                                   String refmapJson) throws IOException {
        Path jars = work.resolve("jars");
        Files.createDirectories(jars);
        Path jar = jars.resolve(jarName);
        String base = jarName.substring(0, jarName.length() - ".jar".length());
        String configName = base + ".mixins.json";
        String refmapName = base + ".refmap.json";
        String config = "{\"required\":true,\"package\":\"" + PACKAGE + "\","
                + "\"compatibilityLevel\":\"JAVA_21\","
                + (refmapJson != null ? "\"refmap\":\"" + refmapName + "\"," : "")
                + "\"mixins\":" + jsonArray(simpleNames) + ",\"client\":[],\"server\":[],"
                + "\"injectors\":{\"defaultRequire\":1}}";
        try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(jar))) {
            zip.putNextEntry(new ZipEntry(configName));
            zip.write(config.getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
            if (refmapJson != null) {
                zip.putNextEntry(new ZipEntry(refmapName));
                zip.write(refmapJson.getBytes(StandardCharsets.UTF_8));
                zip.closeEntry();
            }
            for (String simple : simpleNames) {
                String entryName = PACKAGE.replace('.', '/') + "/" + simple + ".class";
                Path classFile = mixinClasses.resolve(entryName);
                if (!Files.isRegularFile(classFile)) {
                    throw new IllegalStateException("compiled mixin class missing: " + classFile);
                }
                zip.putNextEntry(new ZipEntry(entryName));
                zip.write(Files.readAllBytes(classFile));
                zip.closeEntry();
            }
            if ("abstractthis.jar".equals(jarName)) {
                // MixinLevelInherited extends the target class; registration loads the mixin
                // class via the mod classloader, so ship the synthetic shadow target classes
                // in the test jar (direct handlers still transform the real shadow target).
                for (String shadowEntry : new String[] {
                        "net/minecraft/world/level/AddedApi.class",
                        "net/minecraft/world/level/LevelBase.class",
                        "net/minecraft/world/level/Level.class"}) {
                    final Path shadowClass = shadowClasses.resolve(shadowEntry);
                    if (!Files.isRegularFile(shadowClass)) {
                        throw new IllegalStateException("shadow class missing: " + shadowClass);
                    }
                    zip.putNextEntry(new ZipEntry(shadowEntry));
                    zip.write(Files.readAllBytes(shadowClass));
                    zip.closeEntry();
                }
            }
        }
        return jar;
    }

    private static String jsonArray(List<String> values) {
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < values.size(); i++) {
            if (i > 0) {
                sb.append(',');
            }
            sb.append('"').append(values.get(i)).append('"');
        }
        return sb.append(']').toString();
    }

    private static String locateRtClasses() {
        String override = System.getProperty("mixtest.rtClasses");
        if (override != null && !override.isEmpty()) {
            return Path.of(override).toAbsolutePath().toString();
        }
        try {
            URI uri = MixinSelfTest.class.getProtectionDomain().getCodeSource().getLocation().toURI();
            Path path = Path.of(uri);
            if (Files.isDirectory(path)) {
                return path.toAbsolutePath().toString();
            }
        } catch (Exception ignored) {
            // fall through
        }
        throw new IllegalStateException(
                "cannot locate the java/rt classes directory; run with -Dmixtest.rtClasses=java/rt/build/classes");
    }

    // ------------------------------------------------------------------ assertions

    private interface ThrowingRunnable {
        void run() throws Exception;
    }

    private interface Action {
        void run() throws Exception;
    }

    private static void check(String label, boolean condition) {
        if (condition) {
            passed++;
            out.println("PASS " + label);
        } else {
            failed++;
            out.println("FAIL " + label);
        }
    }

    private static void expectThrow(String label, String expectedFragment, ThrowingRunnable action) {
        try {
            action.run();
            check(label, false);
            out.println("     (no exception was thrown)");
        } catch (Throwable t) {
            String text = t.getClass().getName()
                    + (t.getMessage() == null ? "" : ": " + t.getMessage());
            out.println("[error] " + text);
            check(label, t instanceof MixinException
                    && t.getMessage() != null && t.getMessage().contains(expectedFragment));
        }
    }

    private static String capture(Action action) throws Exception {
        PrintStream original = System.out;
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        PrintStream tee = new PrintStream(new TeeOutputStream(original, buffer), true,
                StandardCharsets.UTF_8);
        System.setOut(tee);
        try {
            action.run();
        } finally {
            System.out.flush();
            System.setOut(original);
            tee.close();
        }
        return buffer.toString(StandardCharsets.UTF_8);
    }

    private static void printCaptured(String captured) {
        for (String line : captured.split("\\R")) {
            if (!line.isEmpty()) {
                out.println("[out  ] " + line);
            }
        }
    }

    private static final class TeeOutputStream extends OutputStream {

        private final OutputStream first;
        private final OutputStream second;

        TeeOutputStream(OutputStream first, OutputStream second) {
            this.first = first;
            this.second = second;
        }

        @Override
        public void write(int b) throws IOException {
            first.write(b);
            second.write(b);
        }

        @Override
        public void write(byte[] bytes, int offset, int length) throws IOException {
            first.write(bytes, offset, length);
            second.write(bytes, offset, length);
        }

        @Override
        public void flush() throws IOException {
            first.flush();
            second.flush();
        }
    }

    // ------------------------------------------------------------------ synthetic sources

    private static final String MIXIN_NO_CTOR_SOURCE = """
            package test.mixin;

            import com.mcchajian.rt.mixin.CallbackInfo;
            import com.mcchajian.rt.mixin.annotation.At;
            import com.mcchajian.rt.mixin.annotation.Inject;
            import com.mcchajian.rt.mixin.annotation.Mixin;

            @Mixin(targets = "net.minecraft.world.level.Level")
            public abstract class MixinNoCtor {
                private final int seed;

                public MixinNoCtor(int seed) {
                    this.seed = seed;
                }

                @Inject(method = "tick", at = @At("HEAD"))
                private void noCtorHead(CallbackInfo ci) {
                    System.out.println("[mixin] NOCTOR HEAD tick handler called");
                }
            }
            """;

    private static final String MIXIN_NO_CTOR_THIS_SOURCE = """
            package test.mixin;

            import com.mcchajian.rt.mixin.CallbackInfo;
            import com.mcchajian.rt.mixin.annotation.At;
            import com.mcchajian.rt.mixin.annotation.Inject;
            import com.mcchajian.rt.mixin.annotation.Mixin;

            @Mixin(targets = "net.minecraft.world.level.Level")
            public abstract class MixinNoCtorThis {
                private final int seed;

                public MixinNoCtorThis(int seed) {
                    this.seed = seed;
                }

                @Inject(method = "tick", at = @At("HEAD"))
                private void noCtorHead(CallbackInfo ci) {
                    System.out.println("[mixin] NOCTORTHIS should be skipped seed=" + seed);
                }
            }
            """;

    private static final String SHADOW_ADDED_API_SOURCE = """
            package net.minecraft.world.level;

            public interface AddedApi {
                default int addedValue() {
                    return 20;
                }
            }
            """;

    private static final String SHADOW_LEVEL_BASE_SOURCE = """
            package net.minecraft.world.level;

            public class LevelBase {
                public int baseField = 11;

                public int baseMethod() {
                    System.out.println("[shadow] LevelBase.baseMethod body");
                    return 30;
                }

                public int inheritedHelper() {
                    return 30;
                }
            }
            """;

    private static final String SHADOW_LEVEL_SOURCE = """
            package net.minecraft.world.level;

            public class Level extends LevelBase {
                static {
                    System.out.println("[shadow] Level.<clinit> body");
                }

                private int score = 7;
                public String ctorTag;
                public int ctorValue;
                public int fieldProbe;
                public int ownFieldSink;
                public int lambdaSink;
                public int inheritedSink;
                public static int staticFieldProbe;
                public static int staticInitSink;

                public Level() {
                }

                public Level(String ctorTag, int ctorValue) {
                    this.ctorTag = ctorTag;
                    this.ctorValue = ctorValue + 1;
                }

                public void tick() {
                    System.out.println("[shadow] Level.tick body (kept running: HEAD not cancellable)");
                }

                public int getScore() {
                    System.out.println("[shadow] Level.getScore body");
                    return score;
                }

                public int damage(int amount) {
                    System.out.println("[shadow] Level.damage body amount=" + amount);
                    return score - amount;
                }

                public double autoVarProbe(int a, String tag, double scale) {
                    System.out.println("[shadow] Level.autoVarProbe a=" + a + " tag=" + tag
                            + " scale=" + scale);
                    return a * scale;
                }

                public int ordinalVarProbe(int first, int second) {
                    System.out.println("[shadow] Level.ordinalVarProbe first=" + first
                            + " second=" + second);
                    return first + second;
                }

                public int constantProbe(int a) {
                    int v = a * 3;
                    System.out.println("[shadow] Level.constantProbe a=" + a + " v=" + v);
                    return v;
                }

                public double constantDoubleProbe(double d) {
                    double v = d + 1.5;
                    System.out.println("[shadow] Level.constantDoubleProbe d=" + d + " v=" + v);
                    return v;
                }

                public int ordinalReturnProbe(int n) {
                    if (n > 0) {
                        System.out.println("[shadow] Level.ordinalReturnProbe early n=" + n);
                        return n;
                    }
                    System.out.println("[shadow] Level.ordinalReturnProbe late n=" + n);
                    return n + 1;
                }

                public void wildProbeA() {
                    System.out.println("[shadow] Level.wildProbeA body");
                }

                public void wildProbeB() {
                    System.out.println("[shadow] Level.wildProbeB body");
                }

                private static int combineProbe(int a, int b) {
                    return a + b;
                }

                public int athrowPendingProbe(int x) {
                    return combineProbe(7, switch (x) {
                        case 1 -> 3;
                        default -> throw new IllegalArgumentException("bad " + x);
                    });
                }

                public int mrvProbe(int a) {
                    int r = a + 10;
                    System.out.println("[shadow] Level.mrvProbe a=" + a + " r=" + r);
                    return r;
                }

                public String mrvTailProbe(String s) {
                    if (s == null) {
                        return "null";
                    }
                    System.out.println("[shadow] Level.mrvTailProbe s=" + s);
                    return s + "!";
                }

                public int mrvOrdinalProbe(int n) {
                    if (n > 0) {
                        System.out.println("[shadow] Level.mrvOrdinalProbe early n=" + n);
                        return n;
                    }
                    System.out.println("[shadow] Level.mrvOrdinalProbe late n=" + n);
                    return n + 7;
                }

                public int compute(int value) {
                    System.out.println("[shadow] Level.compute body value=" + value);
                    return value + 1;
                }

                public int passthrough(int value) {
                    System.out.println("[shadow] Level.passthrough body value=" + value);
                    return value * 3;
                }

                public String label(int value) {
                    System.out.println("[shadow] Level.label body value=" + value);
                    return "v" + value;
                }

                public int invokeHelper(int value) {
                    int r = helper(value);
                    System.out.println("[shadow] Level.invokeHelper after helper r=" + r);
                    return r + 1;
                }

                public int invokeHelperSkip(int value) {
                    int r = helper(value);
                    System.out.println("[shadow] Level.invokeHelperSkip after helper r=" + r);
                    return r + 1;
                }

                private int helper(int value) {
                    System.out.println("[shadow] Level.helper value=" + value);
                    return value * 2;
                }

                public int addScore(int a, String tag) {
                    System.out.println("[shadow] Level.addScore body a=" + a + " tag=" + tag);
                    return score + a;
                }

                public int tailOnly(int value) {
                    if (value < 0) {
                        System.out.println("[shadow] Level.tailOnly early return");
                        return -1;
                    }
                    System.out.println("[shadow] Level.tailOnly body value=" + value);
                    return value * 2;
                }

                public int abstractProbe() {
                    System.out.println("[shadow] Level.abstractProbe body");
                    return 77;
                }

                public int absThisProbe() {
                    System.out.println("[shadow] Level.absThisProbe body");
                    return 88;
                }

                public int directArgProbe(int x) {
                    return directArgHelper(x);
                }

                private int directArgHelper(int x) {
                    return x + 1;
                }

                public int directVarProbe(int x) {
                    return x + 5;
                }

                public int directConstProbe(int x) {
                    return x + 7;
                }

                public int directReturnProbe() {
                    return 3;
                }

                public String directRedirectProbe() {
                    return String.valueOf(42);
                }

                public int directConcreteProbe() {
                    return 5;
                }

                public int directSugarArgProbe(String tag, int x) {
                    return directArgHelper(x);
                }

                public int directSugarVarProbe(int x, String tag) {
                    return x + 5;
                }

                public int directSugarArgProbe2(String tag, int x) {
                    return directArgHelper(x);
                }

                public int directSugarVarProbe2(int x, String tag) {
                    return x + 5;
                }

                public int fieldWriteProbe(int x) {
                    fieldProbe = x;
                    return fieldProbe + 1;
                }

                public int staticReadProbe() {
                    staticFieldProbe = 5;
                    return staticFieldProbe;
                }

                public int invokeAfterProbe(int x) {
                    int r = helper(x);
                    System.out.println("[shadow] Level.invokeAfterProbe after helper r=" + r);
                    return r + 1;
                }

                public int multiProbeA() {
                    return 21;
                }

                public int multiProbeB() {
                    return 22;
                }

                public int ownFieldProbe() {
                    return 7;
                }

                public int lambdaProbe() {
                    return 5;
                }

                public int inheritedProbe() {
                    return 5;
                }

                public int staticInitProbe() {
                    return 5;
                }

                public int remappedProbe() {
                    System.out.println("[shadow] Level.remappedProbe body before helper");
                    remappedHelper();
                    System.out.println("[shadow] Level.remappedProbe body after helper");
                    return 55;
                }

                private void remappedHelper() {
                    System.out.println("[shadow] Level.remappedHelper");
                }

                public int modArgProbe(int x) {
                    int r = add(x, 5);
                    System.out.println("[shadow] Level.modArgProbe result=" + r);
                    return r;
                }

                public int add(int a, int b) {
                    System.out.println("[shadow] Level.add a=" + a + " b=" + b);
                    return a + b;
                }

                public String modArgStringProbe(String s) {
                    greet(s);
                    return s;
                }

                public void greet(String who) {
                    System.out.println("[shadow] Level.greet who=" + who);
                }

                public int redirectProbe(int x) {
                    int r = originalStatic(x);
                    System.out.println("[shadow] Level.redirectProbe r=" + r);
                    return r;
                }

                public static int originalStatic(int x) {
                    System.out.println("[shadow] Level.originalStatic body x=" + x);
                    return x + 1;
                }

                public int redirectInstanceProbe(int x) {
                    int r = instanceMethod(x, 2);
                    System.out.println("[shadow] Level.redirectInstanceProbe r=" + r);
                    return r;
                }

                public int instanceMethod(int a, int b) {
                    System.out.println("[shadow] Level.instanceMethod body a=" + a + " b=" + b);
                    return a - b;
                }

                public void explode() {
                    System.out.println("[shadow] Level.explode body (must NOT run: cancelled at HEAD)");
                }

                public static String staticName() {
                    System.out.println("[shadow] Level.staticName body (must NOT run: cancelled at HEAD)");
                    return "static-body";
                }
            }
            """;

    private static final String MIXIN_LEVEL_SOURCE = """
            package test.mixin;

            import com.mcchajian.rt.mixin.CallbackInfo;
            import com.mcchajian.rt.mixin.annotation.At;
            import com.mcchajian.rt.mixin.annotation.Constant;
            import com.mcchajian.rt.mixin.annotation.Inject;
            import com.mcchajian.rt.mixin.annotation.Mixin;
            import com.mcchajian.rt.mixin.CallbackInfoReturnable;
            import com.mcchajian.rt.mixin.annotation.ModifyConstant;
            import com.mcchajian.rt.mixin.annotation.ModifyReturnValue;
            import com.mcchajian.rt.mixin.annotation.ModifyVariable;
            import com.mcchajian.rt.mixin.annotation.Shadow;

            @Mixin(targets = "net.minecraft.world.level.Level")
            public class MixinLevel {

                @Shadow
                private int score;

                @Shadow
                public void tick() {
                    throw new AssertionError("shadow body must not be called");
                }

                @Inject(method = "tick", at = @At("HEAD"))
                public void onTickHead(CallbackInfo ci) {
                    System.out.println("[mixin] HEAD tick handler called (target="
                            + ci.getTarget().getClass().getName() + ", method=" + ci.getMethodName() + ")");
                }

                @Inject(method = "getScore", desc = "()I", at = @At("RETURN"), cancellable = true)
                public void onGetScoreReturnCancellable(CallbackInfo ci) {
                    System.out.println("[mixin] RETURN-1 getScore handler called, cancelling remaining RETURN hooks");
                    ci.cancel();
                }

                @Inject(method = "getScore", desc = "()I", at = @At("RETURN"))
                public void onGetScoreReturnSecond(CallbackInfo ci) {
                    System.out.println("[mixin] RETURN-2 should be skipped (cancelled by RETURN-1)");
                }

                @Inject(method = "tailOnly", desc = "(I)I", at = @At("TAIL"))
                public void onTailOnly(CallbackInfo ci) {
                    System.out.println("[mixin] TAIL tailOnly handler called");
                }

                @Inject(method = "compute", desc = "(I)I", at = @At("HEAD"), cancellable = true)
                private static void onComputeHead(CallbackInfoReturnable cir) {
                    System.out.println("[mixin] CIR HEAD compute set 42");
                    cir.setReturnValue(42);
                }

                @Inject(method = "passthrough", desc = "(I)I", at = @At("HEAD"))
                private static void onPassthroughHead(CallbackInfoReturnable cir) {
                    System.out.println("[mixin] CIR HEAD passthrough no set");
                }

                @Inject(method = "label", desc = "(I)Ljava/lang/String;", at = @At("RETURN"))
                private static void onLabelReturn(CallbackInfoReturnable cir, int value) {
                    String old = String.valueOf(cir.getReturnValue());
                    cir.setReturnValue(old + "!" + value);
                    System.out.println("[mixin] CIR RETURN label old=" + old + " value=" + value);
                }

                @Inject(method = "invokeHelper", desc = "(I)I", at = @At(value = "INVOKE",
                        target = "Lnet/minecraft/world/level/Level;helper(I)I"))
                private static void onInvokeHelper(int value, CallbackInfo ci) {
                    System.out.println("[mixin] INVOKE helper value=" + value);
                }

                @Inject(method = "addScore", desc = "(ILjava/lang/String;)I", at = @At("HEAD"))
                private static void onAddScoreHead(int a, String tag, CallbackInfo ci) {
                    System.out.println("[mixin] HEAD addScore a=" + a + " tag=" + tag
                            + " targetPresent=" + (ci.getTarget() != null));
                }

                @Inject(method = "addScore", desc = "(ILjava/lang/String;)I", at = @At("RETURN"))
                private static void onAddScoreReturn(CallbackInfo ci, int a, String tag) {
                    System.out.println("[mixin] RETURN addScore a=" + a + " tag=" + tag);
                }

                @Inject(method = "explode", at = @At("HEAD"), cancellable = true)
                public void onExplode(CallbackInfo ci) {
                    System.out.println("[mixin] cancellable explode handler: cancelling (body must not run)");
                    ci.cancel();
                }

                @Inject(method = "staticName", at = @At("HEAD"), cancellable = true)
                public void onStaticName(CallbackInfo ci) {
                    System.out.println("[mixin] cancellable static handler: target="
                            + ci.getTarget() + ", returning default null");
                    ci.cancel();
                }

                @ModifyVariable(method = "damage", desc = "(I)I", at = @At("HEAD"), index = 1)
                public int doubleDamage(int amount) {
                    System.out.println("[mixin] ModifyVariable damage amount " + amount + " -> " + (amount * 2));
                    return amount * 2;
                }

                @ModifyVariable(method = "autoVarProbe", desc = "(ILjava/lang/String;D)D",
                        at = @At("HEAD"))
                private static double boostScale(double scale) {
                    System.out.println("[mixin] ModifyVariable auto scale " + scale + " -> "
                            + (scale * 2));
                    return scale * 2;
                }

                @ModifyVariable(method = "ordinalVarProbe", desc = "(II)I",
                        at = @At("HEAD"), ordinal = 1)
                private static int bumpSecondInt(int second) {
                    System.out.println("[mixin] ModifyVariable ordinal second " + second + " -> "
                            + (second + 100));
                    return second + 100;
                }

                @ModifyConstant(method = "constantProbe", desc = "(I)I",
                        constant = @Constant(intValue = 3))
                private static int bumpThree(int value, int a) {
                    System.out.println("[mixin] ModifyConstant int " + value + " a=" + a
                            + " -> " + (value + 10));
                    return value + 10;
                }

                @ModifyConstant(method = "constantDoubleProbe", desc = "(D)D",
                        constant = @Constant(doubleValue = 1.5))
                private static double boostHalf(double value) {
                    System.out.println("[mixin] ModifyConstant double " + value + " -> "
                            + (value * 2));
                    return value * 2;
                }

                @Inject(method = "ordinalReturnProbe", desc = "(I)I",
                        at = @At(value = "RETURN", ordinal = 1))
                private static void onSecondOrdinalReturn(CallbackInfoReturnable cir) {
                    System.out.println("[mixin] RETURN ordinal=1 old=" + cir.getReturnValue());
                    cir.setReturnValue(99);
                }

                @Inject(method = "wildProbe*", desc = "()V", at = @At("HEAD"))
                private static void onWildProbe(CallbackInfo ci) {
                    System.out.println("[mixin] wildcard HEAD fires");
                }

                @Inject(method = "<clinit>", at = @At("TAIL"))
                private static void onClinitTail(CallbackInfo ci) {
                    System.setProperty("mcchajian.selftest.clinit.tail", "fired");
                    System.out.println("[mixin] TAIL <clinit> handler fired");
                }

                @ModifyReturnValue(method = "mrvProbe", desc = "(I)I", at = @At("RETURN"))
                private static int boostReturn(int value, int a) {
                    System.out.println("[mixin] ModifyReturnValue int value=" + value + " a=" + a
                            + " -> " + (value + a));
                    return value + a;
                }

                @ModifyReturnValue(method = "mrvTailProbe",
                        desc = "(Ljava/lang/String;)Ljava/lang/String;",
                        at = @At("TAIL"))
                private static String tagTail(String value) {
                    System.out.println("[mixin] ModifyReturnValue tail value=" + value);
                    return "[" + value + "]";
                }

                @ModifyReturnValue(method = "mrvOrdinalProbe", desc = "(I)I",
                        at = @At(value = "RETURN", ordinal = 1))
                private static int bumpSecondReturn(int value) {
                    System.out.println("[mixin] ModifyReturnValue ordinal=1 value=" + value);
                    return value + 100;
                }
            }
            """;

    private static final String MIXIN_LEVEL_ABSTRACT_SOURCE = """
            package test.mixin;

            import com.mcchajian.rt.mixin.CallbackInfo;
            import com.mcchajian.rt.mixin.annotation.At;
            import com.mcchajian.rt.mixin.annotation.Inject;
            import com.mcchajian.rt.mixin.annotation.Mixin;

            @Mixin(targets = "net.minecraft.world.level.Level")
            public abstract class MixinLevelAbstract {

                @Inject(method = "abstractProbe", desc = "()I", at = @At("HEAD"))
                private void onAbstractProbeHead(CallbackInfo ci) {
                    System.out.println("[mixin] abstract HEAD probe target=" + (ci.getTarget() != null));
                }
            }
            """;

    private static final String MIXIN_LEVEL_ABSTRACT_THIS_SOURCE = """
            package test.mixin;

            import com.mcchajian.rt.mixin.CallbackInfo;
            import com.mcchajian.rt.mixin.annotation.At;
            import com.mcchajian.rt.mixin.annotation.Inject;
            import com.mcchajian.rt.mixin.annotation.Mixin;
            import net.minecraft.world.level.Level;

            @Mixin(targets = "net.minecraft.world.level.Level")
            public abstract class MixinLevelAbstractThis {

                private static int directHelperStatic(int x) {
                    return x + 10;
                }

                private int directHelperInstance(int x) {
                    return x + 20;
                }

                @Inject(method = "absThisProbe", desc = "()I", at = @At("HEAD"))
                private void onAbsThisProbeHead(CallbackInfo ci) {
                    Level self = (Level) (Object) this;
                    System.setProperty("mcchajian.selftest.direct.this_is_target",
                            String.valueOf(self == ci.getTarget()));
                    System.setProperty("mcchajian.selftest.direct.helper_static",
                            String.valueOf(directHelperStatic(1)));
                    System.setProperty("mcchajian.selftest.direct.helper_instance",
                            String.valueOf(directHelperInstance(2)));
                    System.out.println("[mixin] DIRECT abstract THIS handler ran on target");
                }
            }
            """;

    private static final String MIXIN_LEVEL_ABSTRACT_BAD_SOURCE = """
            package test.mixin;

            import com.mcchajian.rt.mixin.CallbackInfo;
            import com.mcchajian.rt.mixin.annotation.At;
            import com.mcchajian.rt.mixin.annotation.Inject;
            import com.mcchajian.rt.mixin.annotation.Mixin;
            import com.mcchajian.rt.mixin.annotation.Shadow;

            @Mixin(targets = "net.minecraft.world.level.Level")
            public abstract class MixinLevelAbstractBad {

                @Shadow
                private int score;

                @Inject(method = "absThisProbe", desc = "()I", at = @At("HEAD"))
                private void badDirect(CallbackInfo ci) {
                    System.out.println("[mixin] BAD never runs score=" + this.score);
                    Runnable r = new Runnable() {
                        @Override
                        public void run() {
                            System.out.println("[mixin] BAD inner");
                        }
                    };
                    r.run();
                }
            }
            """;

    private static final String MIXIN_LEVEL_DIRECT_ALL_SOURCE = """
            package test.mixin;

            import com.mcchajian.rt.mixin.annotation.At;
            import com.mcchajian.rt.mixin.annotation.Constant;
            import com.mcchajian.rt.mixin.annotation.Mixin;
            import com.mcchajian.rt.mixin.annotation.ModifyArg;
            import com.mcchajian.rt.mixin.annotation.ModifyConstant;
            import com.mcchajian.rt.mixin.annotation.ModifyReturnValue;
            import com.mcchajian.rt.mixin.annotation.ModifyVariable;
            import com.mcchajian.rt.mixin.annotation.Redirect;
            import net.minecraft.world.level.Level;

            @Mixin(targets = "net.minecraft.world.level.Level")
            public abstract class MixinLevelDirectAll {

                @ModifyArg(method = "directArgProbe",
                        at = @At(value = "INVOKE",
                                target = "Lnet/minecraft/world/level/Level;directArgHelper(I)I"),
                        index = 0)
                private int onArg(int value) {
                    Level self = (Level) (Object) this;
                    System.setProperty("mcchajian.selftest.direct.arg_this",
                            String.valueOf(self != null));
                    return value + 10;
                }

                @ModifyVariable(method = "directVarProbe", at = @At("HEAD"), argsOnly = true)
                private int onVar(int value) {
                    Level self = (Level) (Object) this;
                    System.setProperty("mcchajian.selftest.direct.var_this",
                            String.valueOf(self != null));
                    return value + 20;
                }

                @ModifyConstant(method = "directConstProbe", constant = @Constant(intValue = 7))
                private int onConst(int value) {
                    Level self = (Level) (Object) this;
                    System.setProperty("mcchajian.selftest.direct.const_this",
                            String.valueOf(self != null));
                    return value + 100;
                }

                @ModifyReturnValue(method = "directReturnProbe", at = @At("RETURN"))
                private int onReturn(int value) {
                    Level self = (Level) (Object) this;
                    System.setProperty("mcchajian.selftest.direct.return_this",
                            String.valueOf(self != null));
                    return value + 7;
                }

                @Redirect(method = "directRedirectProbe",
                        at = @At(value = "INVOKE",
                                target = "Ljava/lang/String;valueOf(I)Ljava/lang/String;"))
                private String onRedirect(int value) {
                    Level self = (Level) (Object) this;
                    System.setProperty("mcchajian.selftest.direct.redirect_this",
                            String.valueOf(self != null));
                    return "redirected";
                }

                @ModifyArg(method = "directSugarArgProbe",
                        at = @At(value = "INVOKE",
                                target = "Lnet/minecraft/world/level/Level;directArgHelper(I)I"),
                        index = 0)
                private int onArgCapture(int value,
                        @com.llamalad7.mixinextras.sugar.Local(argsOnly = true) String tag) {
                    Level self = (Level) (Object) this;
                    System.setProperty("mcchajian.selftest.direct.argcap_this",
                            String.valueOf(self != null));
                    return value + tag.length();
                }

                @ModifyVariable(method = "directSugarVarProbe2", at = @At("HEAD"), argsOnly = true)
                private int onVarCapture(int value, String tag) {
                    Level self = (Level) (Object) this;
                    System.setProperty("mcchajian.selftest.direct.varcap_this",
                            String.valueOf(self != null));
                    return value + tag.length();
                }
            }
            """;

    private static final String MIXIN_LEVEL_DIRECT_CONCRETE_SOURCE = """
            package test.mixin;

            import com.mcchajian.rt.mixin.CallbackInfo;
            import com.mcchajian.rt.mixin.annotation.At;
            import com.mcchajian.rt.mixin.annotation.Inject;
            import com.mcchajian.rt.mixin.annotation.Mixin;
            import net.minecraft.world.level.Level;

            @Mixin(targets = "net.minecraft.world.level.Level")
            public class MixinLevelDirectConcrete {

                @Inject(method = "directConcreteProbe", desc = "()I", at = @At("HEAD"))
                private void onConcreteHead(CallbackInfo ci) {
                    Level self = (Level) (Object) this;
                    System.setProperty("mcchajian.selftest.direct.concrete_this",
                            String.valueOf(self != null));
                }
            }
            """;

    private static final String MIXIN_LEVEL_FIELD_SOURCE = """
            package test.mixin;

            import com.mcchajian.rt.mixin.CallbackInfo;
            import com.mcchajian.rt.mixin.annotation.At;
            import com.mcchajian.rt.mixin.annotation.Inject;
            import com.mcchajian.rt.mixin.annotation.Mixin;
            import net.minecraft.world.level.Level;

            @Mixin(targets = "net.minecraft.world.level.Level")
            public class MixinLevelField {

                @com.mcchajian.rt.mixin.annotation.Dynamic("synthetic test marker")
                @Inject(method = "fieldWriteProbe", desc = "(I)I",
                        at = @At(value = "FIELD",
                                target = "Lnet/minecraft/world/level/Level;fieldProbe:I",
                                opcode = 181))
                private void beforeWrite(CallbackInfo ci) {
                    Level self = (Level) (Object) this;
                    System.setProperty("mcchajian.selftest.field.before",
                            String.valueOf(self.fieldProbe));
                }

                @Inject(method = "fieldWriteProbe", desc = "(I)I",
                        at = @At(value = "FIELD",
                                target = "Lnet/minecraft/world/level/Level;fieldProbe:I",
                                opcode = 181, shift = At.Shift.AFTER))
                private void afterWrite(CallbackInfo ci) {
                    Level self = (Level) (Object) this;
                    System.setProperty("mcchajian.selftest.field.after",
                            String.valueOf(self.fieldProbe));
                }

                @Inject(method = "staticReadProbe", desc = "()I",
                        at = @At(value = "FIELD",
                                target = "Lnet/minecraft/world/level/Level;staticFieldProbe:I",
                                opcode = 178, shift = At.Shift.AFTER, ordinal = 0))
                private void afterStaticRead(CallbackInfo ci) {
                    Level self = (Level) (Object) this;
                    System.setProperty("mcchajian.selftest.field.static",
                            String.valueOf(Level.staticFieldProbe));
                }

                @Inject(method = "invokeAfterProbe", desc = "(I)I",
                        at = @At(value = "INVOKE",
                                target = "Lnet/minecraft/world/level/Level;helper(I)I",
                                shift = At.Shift.AFTER))
                private void afterInvoke(CallbackInfo ci) {
                    Level self = (Level) (Object) this;
                    System.setProperty("mcchajian.selftest.invoke.after",
                            String.valueOf(self != null));
                }
            }
            """;

    private static final String MIXIN_LEVEL_OWN_FIELD_SOURCE = """
            package test.mixin;

            import com.mcchajian.rt.mixin.CallbackInfo;
            import com.mcchajian.rt.mixin.annotation.At;
            import com.mcchajian.rt.mixin.annotation.Inject;
            import com.mcchajian.rt.mixin.annotation.Mixin;
            import net.minecraft.world.level.Level;

            @Mixin(targets = "net.minecraft.world.level.Level")
            public abstract class MixinLevelOwnField {

                private int ownCounter;

                protected abstract int inheritedHelper();

                @Inject(method = "ownFieldProbe", desc = "()I", at = @At("RETURN"))
                private void onOwnFieldReturn(CallbackInfo ci) {
                    ownCounter = ownCounter + 12;
                    Level self = (Level) (Object) this;
                    self.ownFieldSink = ownCounter + inheritedHelper();
                    System.setProperty("mcchajian.selftest.ownfield.tag",
                            "own" + ownCounter);
                }
            }
            """;

    private static final String MIXIN_LEVEL_BASE_ADDED_SOURCE = """
            package test.mixin;

            import com.mcchajian.rt.mixin.annotation.Mixin;
            import net.minecraft.world.level.AddedApi;
            import net.minecraft.world.level.LevelBase;

            @Mixin(targets = "net.minecraft.world.level.LevelBase")
            public abstract class MixinLevelBaseAdded implements AddedApi {
            }
            """;

    private static final String MIXIN_LEVEL_INHERITED_SOURCE = """
            package test.mixin;

            import com.mcchajian.rt.mixin.CallbackInfo;
            import com.mcchajian.rt.mixin.annotation.At;
            import com.mcchajian.rt.mixin.annotation.Inject;
            import com.mcchajian.rt.mixin.annotation.Mixin;
            import net.minecraft.world.level.Level;

            @Mixin(targets = "net.minecraft.world.level.Level")
            public abstract class MixinLevelInherited extends Level {

                protected abstract int addedValue();

                @Inject(method = "inheritedProbe", desc = "()I", at = @At("RETURN"))
                private void onInheritedProbe(CallbackInfo ci) {
                    this.baseField = this.baseField + this.baseMethod() + this.addedValue();
                    Level self = (Level) (Object) this;
                    self.inheritedSink = this.baseField;
                }
            }
            """;

    private static final String MIXIN_LEVEL_STATIC_INIT_SOURCE = """
            package test.mixin;

            import com.mcchajian.rt.mixin.CallbackInfo;
            import com.mcchajian.rt.mixin.annotation.At;
            import com.mcchajian.rt.mixin.annotation.Inject;
            import com.mcchajian.rt.mixin.annotation.Mixin;
            import com.mcchajian.rt.mixin.annotation.Shadow;
            import java.util.function.IntSupplier;
            import net.minecraft.world.level.Level;

            @Mixin(targets = "net.minecraft.world.level.Level")
            public abstract class MixinLevelStaticInit {

                private static final IntSupplier STATIC_SUPPLIER = () -> 9;
                private static int staticCounter = STATIC_SUPPLIER.getAsInt() + 3;

                @Shadow
                private int score;

                @Inject(method = "staticInitProbe", desc = "()I", at = @At("RETURN"))
                private void onStaticInitProbe(CallbackInfo ci) {
                    staticCounter = staticCounter + this.score;
                    Level self = (Level) (Object) this;
                    self.staticInitSink = staticCounter;
                }
            }
            """;

    private static final String MIXIN_LEVEL_LAMBDA_SOURCE = """
            package test.mixin;

            import com.mcchajian.rt.mixin.CallbackInfo;
            import com.mcchajian.rt.mixin.annotation.At;
            import com.mcchajian.rt.mixin.annotation.Inject;
            import com.mcchajian.rt.mixin.annotation.Mixin;
            import java.util.function.IntSupplier;
            import net.minecraft.world.level.Level;

            @Mixin(targets = "net.minecraft.world.level.Level")
            public abstract class MixinLevelLambda {

                private int lambdaCounter;

                @Inject(method = "lambdaProbe", desc = "()I", at = @At("RETURN"))
                private void onLambdaReturn(CallbackInfo ci) {
                    IntSupplier supplier = () -> lambdaCounter + 7;
                    lambdaCounter = supplier.getAsInt();
                    Level self = (Level) (Object) this;
                    self.lambdaSink = lambdaCounter;
                }
            }
            """;

    private static final String MIXIN_DIRECT_CTOR_SOURCE = """
            package test.mixin;

            import com.mcchajian.rt.mixin.CallbackInfo;
            import com.mcchajian.rt.mixin.annotation.At;
            import com.mcchajian.rt.mixin.annotation.Inject;
            import com.mcchajian.rt.mixin.annotation.Mixin;
            import net.minecraft.world.level.Level;

            @Mixin(targets = "net.minecraft.world.level.Level")
            public class MixinDirectCtor {

                @Inject(method = "<init>", desc = "(Ljava/lang/String;I)V", at = @At("TAIL"))
                private static void onCtorTail(String tag, int value, CallbackInfo ci) {
                    System.setProperty("mcchajian.selftest.ctor.arg.tag", tag);
                    System.setProperty("mcchajian.selftest.ctor.arg.value",
                            String.valueOf(value));
                }

                @Inject(method = "<init>", desc = "(Ljava/lang/String;I)V", at = @At("TAIL"))
                private void onCtorTailThis(CallbackInfo ci) {
                    Level self = (Level) (Object) this;
                    System.setProperty("mcchajian.selftest.ctor.this",
                            String.valueOf(self != null));
                }

                @Inject(method = "<init>", desc = "(Ljava/lang/String;I)V", at = @At("RETURN"))
                private void onCtorReturn(CallbackInfo ci) {
                    Level self = (Level) (Object) this;
                    System.setProperty("mcchajian.selftest.ctor.return",
                            String.valueOf(self != null));
                }

                @Inject(method = "<init>*", at = @At("RETURN"))
                private void onAnyCtorReturn(CallbackInfo ci) {
                    Level self = (Level) (Object) this;
                    System.setProperty("mcchajian.selftest.ctor.any",
                            String.valueOf(self != null));
                }
            }
            """;

    private static final String LOCAL_SUGAR_ANNOTATION_SOURCE = """
            package com.llamalad7.mixinextras.sugar;

            import java.lang.annotation.ElementType;
            import java.lang.annotation.Retention;
            import java.lang.annotation.RetentionPolicy;
            import java.lang.annotation.Target;

            @Retention(RetentionPolicy.RUNTIME)
            @Target(ElementType.PARAMETER)
            public @interface Local {
                boolean argsOnly() default false;
                int index() default -1;
                int ordinal() default -1;
                String[] name() default {};
            }
            """;

    private static final String MIXIN_LEVEL_SUGAR_SOURCE = """
            package test.mixin;

            import com.mcchajian.rt.mixin.CallbackInfo;
            import com.mcchajian.rt.mixin.annotation.At;
            import com.mcchajian.rt.mixin.annotation.Inject;
            import com.mcchajian.rt.mixin.annotation.Mixin;
            import com.mcchajian.rt.mixin.annotation.ModifyArg;
            import com.mcchajian.rt.mixin.annotation.ModifyVariable;
            import net.minecraft.world.level.Level;

            @Mixin(targets = "net.minecraft.world.level.Level")
            public class MixinLevelSugar {

                @Inject(method = {"multiProbeA", "multiProbeB"}, at = @At("HEAD"))
                private static void onMultiHead(CallbackInfo ci) {
                    int n = Integer.parseInt(System.getProperty(
                            "mcchajian.selftest.multi", "0"));
                    System.setProperty("mcchajian.selftest.multi", String.valueOf(n + 1));
                }

                @ModifyVariable(method = "directSugarVarProbe", at = @At("HEAD"), argsOnly = true)
                private static int onSugarVar(int value, String tag) {
                    return value + tag.length();
                }

                @ModifyArg(method = "directSugarArgProbe2",
                        at = @At(value = "INVOKE",
                                target = "Lnet/minecraft/world/level/Level;directArgHelper(I)I"),
                        index = 0)
                private static int onSugarArg(int value,
                        @com.llamalad7.mixinextras.sugar.Local(argsOnly = true) String tag) {
                    return value + tag.length();
                }
            }
            """;

    private static final String MIXIN_REFMAP_SOURCE = """
            package test.mixin;

            import com.mcchajian.rt.mixin.CallbackInfo;
            import com.mcchajian.rt.mixin.annotation.At;
            import com.mcchajian.rt.mixin.annotation.Inject;
            import com.mcchajian.rt.mixin.annotation.Mixin;

            @Mixin(targets = "net.minecraft.world.level.Level")
            public class MixinRefmap {

                @Inject(method = "namedProbe", desc = "()I", at = @At("HEAD"))
                private static void onNamedProbe(CallbackInfo ci) {
                    System.out.println("[mixin] REFMAP HEAD namedProbe remapped");
                }

                @Inject(method = "remappedProbe", desc = "()I",
                        at = @At(value = "INVOKE",
                                target = "Lnet/minecraft/world/level/Level;namedHelper()V"))
                private static void onNamedHelper(CallbackInfo ci) {
                    System.out.println("[mixin] REFMAP INVOKE namedHelper remapped");
                }
            }
            """;

    private static final String MIXIN_MODIFY_ARG_SOURCE = """
            package test.mixin;

            import com.mcchajian.rt.mixin.CallbackInfo;
            import com.mcchajian.rt.mixin.annotation.At;
            import com.mcchajian.rt.mixin.annotation.Mixin;
            import com.mcchajian.rt.mixin.annotation.ModifyArg;

            @Mixin(targets = "net.minecraft.world.level.Level")
            public class MixinModifyArg {

                @ModifyArg(method = "modArgProbe", desc = "(I)I",
                        at = @At(value = "INVOKE",
                                target = "Lnet/minecraft/world/level/Level;add(II)I"),
                        index = 1)
                private static int bumpSecond(int b) {
                    System.out.println("[mixin] ModifyArg add arg1 " + b + " -> " + (b + 10));
                    return b + 10;
                }

                @ModifyArg(method = "modArgStringProbe",
                        desc = "(Ljava/lang/String;)Ljava/lang/String;",
                        at = @At(value = "INVOKE",
                                target = "Lnet/minecraft/world/level/Level;greet(Ljava/lang/String;)V"),
                        index = 0)
                private static String rewriteGreeting(String who, CallbackInfo ci) {
                    System.out.println("[mixin] ModifyArg greet " + who + " ci=" + (ci != null));
                    return who + "!";
                }
            }
            """;

    private static final String MIXIN_REDIRECT_SOURCE = """
            package test.mixin;

            import com.mcchajian.rt.mixin.annotation.At;
            import com.mcchajian.rt.mixin.annotation.Mixin;
            import com.mcchajian.rt.mixin.annotation.Redirect;

            @Mixin(targets = "net.minecraft.world.level.Level")
            public class MixinRedirect {

                @Redirect(method = "redirectProbe", desc = "(I)I",
                        at = @At(value = "INVOKE",
                                target = "Lnet/minecraft/world/level/Level;originalStatic(I)I"))
                private static int replaceStatic(int x) {
                    System.out.println("[mixin] REDIRECT static originalStatic arg=" + x
                            + " -> " + (x * 10));
                    return x * 10;
                }

                @Redirect(method = "redirectInstanceProbe", desc = "(I)I",
                        at = @At(value = "INVOKE",
                                target = "Lnet/minecraft/world/level/Level;instanceMethod(II)I"))
                private static int replaceInstance(Object self, int a, int b) {
                    System.out.println("[mixin] REDIRECT instance self=" + (self != null)
                            + " a=" + a + " b=" + b);
                    return a + b + 1;
                }
            }
            """;

    private static final String MIXIN_REAL_SOURCE = """
            package test.mixin;

            import com.mcchajian.rt.mixin.CallbackInfo;
            import com.mcchajian.rt.mixin.annotation.At;
            import com.mcchajian.rt.mixin.annotation.Inject;
            import com.mcchajian.rt.mixin.annotation.Mixin;

            @Mixin(targets = "net.minecraft.advancements.AdvancementProgress")
            public class MixinAdvancementProgress {

                @Inject(method = "countCompletedRequirements", at = @At("HEAD"))
                public void onCountCompletedRequirements(CallbackInfo ci) {
                    System.out.println("[mixin] real shadow HEAD handler called (method="
                            + ci.getMethodName() + ci.getMethodDesc() + ")");
                }
            }
            """;

    private static final String MIXIN_BAD_REDIRECT_SOURCE = """
            package test.mixin;

            import com.mcchajian.rt.mixin.annotation.At;
            import com.mcchajian.rt.mixin.annotation.Mixin;
            import com.mcchajian.rt.mixin.annotation.Redirect;

            @Mixin(targets = "net.minecraft.world.level.Level")
            public class MixinBadRedirect {

                @Redirect(method = "tick", at = @At("RETURN"))
                public void onTickRedirect() {
                    throw new AssertionError("must never be applied");
                }
            }
            """;

    private static final String MIXIN_OVERWRITE_SOURCE = """
            package test.mixin;

            import com.mcchajian.rt.mixin.CallbackInfo;
            import com.mcchajian.rt.mixin.annotation.At;
            import com.mcchajian.rt.mixin.annotation.Inject;
            import com.mcchajian.rt.mixin.annotation.Mixin;
            import com.mcchajian.rt.mixin.annotation.Overwrite;

            @Mixin(targets = "net.minecraft.world.level.Level")
            public class MixinOverwrite {

                @Overwrite
                @Inject(method = "tick", at = @At("HEAD"))
                public void tick(CallbackInfo ci) {
                    throw new AssertionError("must never be applied");
                }
            }
            """;

    private static final String MIXIN_BAD_AT_SOURCE = """
            package test.mixin;

            import com.mcchajian.rt.mixin.CallbackInfo;
            import com.mcchajian.rt.mixin.annotation.At;
            import com.mcchajian.rt.mixin.annotation.Inject;
            import com.mcchajian.rt.mixin.annotation.Mixin;

            @Mixin(targets = "net.minecraft.world.level.Level")
            public class MixinBadAt {

                @Inject(method = "tick", at = @At("INVOKE"))
                public void onTick(CallbackInfo ci) {
                    throw new AssertionError("must never be applied");
                }
            }
            """;

    private static final String MIXIN_BAD_MODIFY_AT_SOURCE = """
            package test.mixin;

            import com.mcchajian.rt.mixin.annotation.At;
            import com.mcchajian.rt.mixin.annotation.Mixin;
            import com.mcchajian.rt.mixin.annotation.ModifyVariable;

            @Mixin(targets = "net.minecraft.world.level.Level")
            public class MixinBadModifyAt {

                @ModifyVariable(method = "damage", at = @At("RETURN"), index = 1)
                public int onDamage(int amount) {
                    throw new AssertionError("must never be applied");
                }
            }
            """;

    private static final String MIXIN_BAD_HANDLER_SIG_SOURCE = """
            package test.mixin;

            import com.mcchajian.rt.mixin.annotation.At;
            import com.mcchajian.rt.mixin.annotation.Inject;
            import com.mcchajian.rt.mixin.annotation.Mixin;

            @Mixin(targets = "net.minecraft.world.level.Level")
            public class MixinBadHandlerSig {

                @Inject(method = "tick", at = @At("HEAD"))
                public void onTick(int wrongParameter) {
                    throw new AssertionError("must never be applied");
                }
            }
            """;

    private static final String MIXIN_BAD_MULTI_METHOD_SOURCE = """
            package test.mixin;

            import com.mcchajian.rt.mixin.CallbackInfo;
            import com.mcchajian.rt.mixin.annotation.At;
            import com.mcchajian.rt.mixin.annotation.Inject;
            import com.mcchajian.rt.mixin.annotation.Mixin;

            @Mixin(targets = "net.minecraft.world.level.Level")
            public class MixinBadMultiMethod {

                @Inject(method = {"tick", "explode", "foo"}, desc = {"()V", "()V"},
                        at = @At("HEAD"))
                public void onTick(CallbackInfo ci) {
                    throw new AssertionError("must never be applied");
                }
            }
            """;

    private static final String MIXIN_BAD_SHADOW_SOURCE = """
            package test.mixin;

            import com.mcchajian.rt.mixin.annotation.Mixin;
            import com.mcchajian.rt.mixin.annotation.Shadow;

            @Mixin(targets = "net.minecraft.world.level.Level")
            public class MixinBadShadow {

                @Shadow
                private int doesNotExistOnTarget;
            }
            """;

    private static final String MIXIN_BAD_METHOD_SOURCE = """
            package test.mixin;

            import com.mcchajian.rt.mixin.CallbackInfo;
            import com.mcchajian.rt.mixin.annotation.At;
            import com.mcchajian.rt.mixin.annotation.Inject;
            import com.mcchajian.rt.mixin.annotation.Mixin;

            @Mixin(targets = "net.minecraft.world.level.Level")
            public class MixinBadMethod {

                @Inject(method = "doesNotExist", at = @At("HEAD"))
                public void onMissing(CallbackInfo ci) {
                    throw new AssertionError("must never be applied");
                }
            }
            """;

    private static final String MIXIN_BAD_TARGET_SOURCE = """
            package test.mixin;

            import com.mcchajian.rt.mixin.CallbackInfo;
            import com.mcchajian.rt.mixin.annotation.At;
            import com.mcchajian.rt.mixin.annotation.Inject;
            import com.mcchajian.rt.mixin.annotation.Mixin;

            @Mixin(targets = "net.minecraft.world.level.NoSuchShadowClass")
            public class MixinBadTarget {

                @Inject(method = "tick", at = @At("HEAD"))
                public void onTick(CallbackInfo ci) {
                    throw new AssertionError("must never be applied");
                }
            }
            """;
}
