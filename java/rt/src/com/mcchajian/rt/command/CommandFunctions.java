package com.mcchajian.rt.command;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import com.mcchajian.rt.NativeBridge;
import com.mcchajian.rt.command.builtin.CommandSupport;
import com.mcchajian.rt.command.builtin.ExecuteCommand;
import com.mcchajian.rt.inventory.Nbt;
import com.mcchajian.rt.mod.ModLoader;
import com.mcchajian.rt.playerdata.NativePlayerData;

/**
 * 数据包函数引擎：{@code /function}、{@code /return}、{@code /schedule} 与
 * {@code #minecraft:load} / {@code #minecraft:tick} 函数标签的执行后端。
 *
 * <p><b>数据源（真实文件）</b>：
 * <ul>
 *   <li>世界数据包：{@code <serverRoot>/<levelName>/datapacks/<pack>/data/<ns>/function/<path>.mcfunction}
 *       与 {@code data/<ns>/tags/function/<tag>.json}；{@code <serverRoot>} 取
 *       {@link NativePlayerData#serverDir()}（空 = 当前工作目录），可用系统属性
 *       {@code mcchajian.datapacks.dir} 显式覆盖（自测用）。</li>
 *   <li>模组 jar：已加载模组 jar 内的 {@code data/<ns>/function/<path>.mcfunction} 与
 *       {@code data/<ns>/tags/function/<tag>.json}（按需打开 zip 查条目，不预扫全量）。</li>
 * </ul>
 *
 * <p><b>执行语义</b>：逐行经 {@link CommandRegistry#dispatch} 真实分发（因此
 * {@code execute run ...}、{@code function}、{@code return}、{@code schedule} 与普通命令同一路径）；
 * {@code #} 开头行为注释、空行跳过；支持 {@code /return <int>}、{@code /return fail}、
 * {@code /return run <command>}（终止当前最内层函数；{@code return run function ...} 透传子函数返回值）。
 * 递归深度上限 {@value #MAX_DEPTH}、单次顶层调用命令链上限 {@value #MAX_COMMANDS}（超出明确报错，
 * 不静默截断）。{@code #minecraft:load} 在首个 tick 执行一次，{@code #minecraft:tick} 每 tick 执行
 * （标签为空时零开销）；{@code /schedule} 到期函数以控制台（服务器）身份执行。
 *
 * <p>宏在分派首条指令前按复合 NBT 参数展开。标签支持嵌套、可选引用与 replace。
 * 自动函数在初次执行、数据包启停或重载后解析，普通 /function 仍按调用读取。
 * 世界数据包只读目录和模组 jar。
 */
public final class CommandFunctions {

    /** 函数嵌套调用深度上限（超过明确报错）。 */
    public static final int MAX_DEPTH = 100;
    /** 单次顶层函数调用的命令链上限（包含嵌套函数内的命令）。 */
    public static final int MAX_COMMANDS = 65536;

    private static final int MAX_FUNCTION_BYTES = 2 * 1024 * 1024;
    private static final Pattern ID_PATTERN = Pattern.compile("[a-z0-9_.-]+:[a-z0-9_./-]+");
    private static final String PROP_DATAPACKS_DIR = "mcchajian.datapacks.dir";

    /**
     * 一次函数调用的结果：{@code commands} = 该调用子树内真实分发的命令总数（含嵌套）；
     * {@code nested} = 该调用子树内嵌套 {@code function} 调用次数。
     */
    public record Result(String id, int commands, int nested, boolean returned, boolean failed,
                         Integer value) {
    }

    /** A nested function consumes the same sequence budget as its caller. */
    private static final class Chain {
        final int limit;
        final boolean automatic;
        int activeBytes;
        int dispatches;
        int nested;
        boolean exhausted;

        Chain(final int limit, final boolean automatic) {
            this.limit = limit;
            this.automatic = automatic;
        }

        void consume(final String id) {
            exhausted = dispatches >= limit;
            check(id);
            dispatches++;
        }

        void check(final String id) {
            if (exhausted) {
                throw new IllegalStateException("Command chain limit (" + limit
                        + ") exceeded in function " + id);
            }
        }
    }

    private static final class Frame {
        final Chain chain;
        boolean returned;
        boolean failed;
        Integer value;

        Frame(final Chain chain) {
            this.chain = chain;
        }
    }

    private static FunctionSchedule scheduled;

    private static final ThreadLocal<ArrayDeque<Frame>> FRAMES =
            ThreadLocal.withInitial(ArrayDeque::new);

    private static long lastTick;
    private static int lastScheduledRuns;
    private static int loadTagRunCount;
    private static int tickTagRunCount;
    private static boolean tagsInitialized;
    private static boolean loadTagsRun;
    private static final FunctionProgram.Cache AUTO_NESTED = new FunctionProgram.Cache();
    private static FunctionProgram loadTagFunctions = FunctionProgram.EMPTY;
    private static FunctionProgram tickTagFunctions = FunctionProgram.EMPTY;
    /** 运行期禁用的世界数据包目录名（/datapack disable；仅本进程，不写 level.dat）。 */
    private static final java.util.Set<String> DISABLED_PACKS =
            new java.util.LinkedHashSet<String>();
    /** 启用顺序（/datapack enable first/last/before/after）；未列出的启用包按目录名排序。 */
    private static final List<String> PACK_ORDER = new ArrayList<String>();
    private record PackSelection(List<String> order, java.util.Set<String> disabled) {}
    private static volatile PackSelection packSelection = new PackSelection(List.of(), java.util.Set.of());

    private CommandFunctions() {
    }

    // ==================================================================
    //  数据包 / 模组 jar 资源
    // ==================================================================

    /** 数据包根目录（{@code <world>/datapacks}；系统属性可覆盖）。 */
    public static Path datapacksRoot() {
        final String override = System.getProperty(PROP_DATAPACKS_DIR);
        if (override != null && !override.isEmpty()) {
            return Paths.get(override);
        }
        String root = "";
        try {
            root = NativePlayerData.serverDir();
        } catch (Throwable ignored) {
            root = "";
        }
        final Path base = (root == null || root.isEmpty()) ? Paths.get(".") : Paths.get(root);
        String level = "world";
        try {
            level = NativePlayerData.levelName();
        } catch (Throwable ignored) {
            level = "world";
        }
        return base.resolve(level).resolve("datapacks");
    }

    /** 归一化函数/标签 id：小写、裸路径补 {@code minecraft:}；非法返回 null。 */
    public static String normalizeId(final String raw) {
        if (raw == null) {
            return null;
        }
        String id = raw.trim().toLowerCase(Locale.ROOT);
        if (id.isEmpty()) {
            return null;
        }
        if (id.indexOf(':') < 0) {
            id = "minecraft:" + id;
        }
        if (!ID_PATTERN.matcher(id).matches() || id.contains("..") || id.contains(":/")
                || id.contains("//") || id.endsWith("/") || id.startsWith(".:")) {
            return null;
        }
        return id;
    }

    /** Canonical function or function-tag name used by commands and the schedule journal. */
    public static String functionKey(final String raw) {
        if (raw == null) return null;
        final boolean tag = raw.startsWith("#");
        final String name = normalizeId(tag ? raw.substring(1) : raw);
        return name == null ? null : tag ? "#" + name : name;
    }

    /** 数据包目录名（单个包 override 用目录名；否则子目录名）。 */
    private static String packName(final Path dir) {
        final Path fileName = dir.getFileName();
        return fileName == null ? dir.toString() : fileName.toString();
    }

    /** 世界数据包全部目录（含被禁用的），按目录名排序；不存在的根返回空。 */
    private static List<Path> allPackDirs() {
        final List<Path> out = new ArrayList<Path>();
        final Path root = datapacksRoot();
        if (root == null || !Files.isDirectory(root)) {
            return out;
        }
        // 允许 override 直接指向单个数据包（含 data/）或包含多个包目录的根。
        if (Files.isDirectory(root.resolve("data"))) {
            out.add(root);
            return out;
        }
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(root)) {
            for (final Path child : stream) {
                if (Files.isDirectory(child) && Files.isDirectory(child.resolve("data"))) {
                    out.add(child);
                }
            }
        } catch (IOException ignored) {
            // 目录不可读：按无数据包处理（/function 会报 Unknown function）。
        }
        out.sort(java.util.Comparator.comparing(CommandFunctions::packName));
        return out;
    }

    /**
     * 参与函数/标签查找的世界数据包目录：跳过 /datapack disable 的包，按 PACK_ORDER 优先、
     * 其余按目录名排序（同 id 资源先命中者生效）。
     */
    private static List<Path> datapackDirs() {
        // Block and entity drops may read on another thread while the main thread activates a pack.
        PackSelection selection = packSelection;
        List<Path> packs = allPackDirs();
        if (selection.order.isEmpty() && selection.disabled.isEmpty()) return packs;
        List<Path> out = new ArrayList<>(packs.size());
        for (String name : selection.order) {
            if (selection.disabled.contains(name)) continue;
            for (Path pack : packs) {
                if (packName(pack).equals(name)) {
                    out.add(pack);
                    break;
                }
            }
        }
        for (Path pack : packs) {
            String name = packName(pack);
            if (!selection.disabled.contains(name) && !selection.order.contains(name)) out.add(pack);
        }
        return out;
    }

    private static boolean lootResource(String path) {
        return path.startsWith("loot_table/") || path.startsWith("loot_tables/");
    }

    private static String readText(final InputStream in, final String relativePath) throws IOException {
        boolean loot = lootResource(relativePath);
        if (!loot && !relativePath.endsWith(".mcfunction")) return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        int max = loot ? LootDefinition.MAX_TEXT : MAX_FUNCTION_BYTES;
        final byte[] bytes = in.readNBytes(max + 1);
        if (bytes.length > max) throw new IllegalArgumentException(loot
                ? "Loot table input limit exceeded at " + relativePath : "Function size limit exceeded");
        return new String(bytes, StandardCharsets.UTF_8);
    }

    private static String readResource(final String ns, final String relativePath) {
        // 1) 世界数据包
        for (final Path pack : datapackDirs()) {
            final Path file = pack.resolve("data").resolve(ns).resolve(relativePath);
            if (Files.isRegularFile(file)) {
                try {
                    if (lootResource(relativePath)) return LootDefinition.readPack(pack, file, relativePath);
                    if (relativePath.endsWith(".mcfunction") && !file.toRealPath().startsWith(pack.toRealPath())) {
                        throw new IllegalArgumentException("Function escapes its data pack: " + relativePath);
                    }
                    try (InputStream in = Files.newInputStream(file)) {
                        return readText(in, relativePath);
                    }
                } catch (IOException failure) {
                    // Never cache a lower-priority table after an I/O error on the selected source.
                    if (lootResource(relativePath)) throw new IllegalArgumentException(
                            "Cannot read loot table " + relativePath, failure);
                    // 读失败继续找下一个来源；最终找不到会如实报 Unknown function。
                }
            }
        }
        // 2) 模组 jar（按需 zip 查条目）
        final String entryName = "data/" + ns + "/" + relativePath;
        for (final Path jar : ModLoader.loadedJarPaths()) {
            if (jar == null || !Files.isRegularFile(jar)) {
                continue;
            }
            boolean found = false;
            try (ZipFile zip = new ZipFile(jar.toFile())) {
                final ZipEntry entry = zip.getEntry(entryName);
                if (entry != null) {
                    found = true;
                    try (InputStream in = zip.getInputStream(entry)) {
                        return readText(in, relativePath);
                    }
                }
            } catch (IOException failure) {
                if (found && lootResource(relativePath)) throw new IllegalArgumentException(
                        "Cannot read loot table " + relativePath, failure);
                // 坏 jar 跳过；不影响其它来源。
            }
        }
        // 3) 内置原版数据包（第 48 轮）：java/rt/resources/vanilla-data.zip 随 --classes
        // 目录发布，含 data/minecraft/loot_table/**（1324 张原版表）。世界数据包与模组 jar
        // 优先；仅当前两者都没有时使用，保证原版方块/实体掉落真实求值（石头→圆石、
        // 钻石矿→钻石、僵尸→腐肉…），不再回退"方块自身物品"。
        return readBundledVanilla(ns, relativePath);
    }

    private static volatile ZipFile VANILLA_BUNDLE;
    private static volatile boolean VANILLA_BUNDLE_TRIED;

    private static String readBundledVanilla(final String ns, final String relativePath) {
        if (!VANILLA_BUNDLE_TRIED) {
            synchronized (CommandFunctions.class) {
                if (!VANILLA_BUNDLE_TRIED) {
                    try {
                        final java.net.URL url = CommandFunctions.class.getResource("/vanilla-data.zip");
                        if (url != null && "file".equals(url.getProtocol())) {
                            VANILLA_BUNDLE = new ZipFile(Paths.get(url.toURI()).toFile());
                        }
                    } catch (final Throwable ignored) {
                        // 无内置包（如隔离单测）：保持旧行为。
                    }
                    VANILLA_BUNDLE_TRIED = true;
                }
            }
        }
        // Read the published reference after the initialization barrier. A losing
        // first reader must not remember a transient null as a missing loot table.
        ZipFile z = VANILLA_BUNDLE;
        if (z == null) {
            return null;
        }
        final ZipEntry entry = z.getEntry("data/" + ns + "/" + relativePath);
        if (entry == null) {
            return null;
        }
        try (InputStream in = z.getInputStream(entry)) {
            return readText(in, relativePath);
        } catch (final IOException failure) {
            if (lootResource(relativePath)) throw new IllegalArgumentException(
                    "Cannot read bundled loot table " + relativePath, failure);
            return null;
        }
    }

    /** 读取启用数据包/模组 jar 中的资源文本（/datapack 启停真实生效）；不存在返回 null。 */
    public static String readResourceText(final String ns, final String relativePath) {
        return readResource(ns, relativePath);
    }

    /** 当前启用的世界数据包目录快照（/datapack 启停与顺序生效；副本）。 */
    public static List<Path> worldDatapackDirs() {
        return new ArrayList<Path>(datapackDirs());
    }

    /** 读取函数内容（{@code <ns>:<path>}）；不存在返回 null。 */
    static String readFunction(final String rawId) {
        final String id = normalizeId(rawId);
        if (id == null) {
            return null;
        }
        final int colon = id.indexOf(':');
        return readResource(id.substring(0, colon),
                "function/" + id.substring(colon + 1) + ".mcfunction");
    }

    /** 函数是否存在（世界数据包或已加载模组 jar）。 */
    public static boolean functionExists(final String rawId) {
        return readFunction(rawId) != null;
    }

    /** One pass, including line continuations. Do not allocate an array for a file full of newlines. */
    static List<String> parseLines(final String content) {
        final List<String> out = new ArrayList<>();
        if (content == null) return out;
        StringBuilder joined = null;
        int offset = content.startsWith("\uFEFF") ? 1 : 0;
        while (offset < content.length()) {
            final int next = content.indexOf('\n', offset);
            String line = content.substring(offset, next < 0 ? content.length() : next).trim();
            offset = next < 0 ? content.length() : next + 1;
            if (joined == null && (line.isEmpty() || line.startsWith("#"))) continue;
            if (line.endsWith("\\")) {
                if (joined == null) joined = new StringBuilder();
                joined.append(line, 0, line.length() - 1);
                continue;
            }
            if (joined != null) {
                line = joined.append(line).toString();
                joined = null;
            }
            if (line.startsWith("/")) line = line.substring(1);
            if (out.size() >= FunctionProgram.MAX_LINES) throw new IllegalArgumentException("Function line limit exceeded");
            out.add(line);
        }
        if (joined != null) throw new IllegalArgumentException("Unterminated function line continuation");
        return out;
    }

    // ==================================================================
    //  执行引擎
    // ==================================================================

    /** 当前线程是否位于函数调用栈内（嵌套 function 命令据此不发送“已执行”回复）。 */
    public static boolean inFunction() {
        return !FRAMES.get().isEmpty();
    }

    /** A tag shares one command budget. Each member has a separate return frame. */
    public static Result call(final org.bukkit.command.CommandSender sender, final String rawId) {
        return callFromCommand(sender, rawId, null);
    }

    public static Result callFromCommand(final org.bukkit.command.CommandSender sender,
                                         final String rawId) {
        return callFromCommand(sender, rawId, null);
    }

    public static synchronized Result callFromCommand(final org.bukkit.command.CommandSender sender,
                                                        final String rawId, final Nbt.CompoundTag arguments) {
        final String id = functionKey(rawId);
        if (id == null) throw new IllegalArgumentException("Invalid function id: " + rawId);
        if (FRAMES.get().size() >= MAX_DEPTH) {
            throw new IllegalStateException("Max function call depth (" + MAX_DEPTH
                    + ") exceeded while calling " + id);
        }
        final Frame parent = FRAMES.get().peek();
        final boolean automatic = parent != null && parent.chain.automatic;
        final FunctionProgram template = automatic ? AUTO_NESTED.get(id) : FunctionProgram.read(id, true);
        return execute(sender, id, template.bind(arguments), automatic);
    }

    private static Result execute(final org.bukkit.command.CommandSender sender, final String id,
                                  final FunctionProgram programs, final boolean automatic) {
        final ArrayDeque<Frame> stack = FRAMES.get();
        final Chain chain;
        if (stack.isEmpty()) {
            chain = new Chain(CommandSupport.commandLimit(sender, "max_command_sequence_length", MAX_COMMANDS), automatic);
        } else {
            chain = stack.peek().chain;
            chain.nested++;
        }
        // A recursive macro can expand to megabytes before dispatching a single command.
        if (programs.bytes() > 64 * 1024 * 1024 - chain.activeBytes) {
            throw new IllegalStateException("Active function size limit exceeded in " + id);
        }
        chain.activeBytes += programs.bytes();
        final int before = chain.dispatches;
        final int beforeNested = chain.nested;
        boolean returned = false;
        boolean succeeded = false;
        int sum = 0;
        try {
            for (final FunctionProgram.Member program : programs.members()) {
                final Frame frame = new Frame(chain);
                stack.push(frame);
                try {
                    for (final String line : program.lines()) {
                        if (frame.returned) break;
                        chain.consume(program.name());
                        ExecuteCommand.dispatchNested(sender, line);
                        // An inner command may have converted the exception to a chat error.
                        chain.check(program.name());
                    }
                    returned |= frame.returned;
                    succeeded |= frame.returned && !frame.failed;
                    if (frame.value != null) sum += frame.value;
                } finally {
                    stack.pop();
                }
            }
            return new Result(id, chain.dispatches - before, chain.nested - beforeNested,
                    returned, returned && !succeeded, succeeded ? sum : null);
        } finally {
            chain.activeBytes -= programs.bytes();
            if (stack.isEmpty()) FRAMES.remove();
        }
    }

    /** 由 {@code ReturnCommand} 调用：标记当前最内层函数返回；不在函数内返回 false。 */
    public static boolean returnFromFunction(final boolean failed, final Integer value) {
        final ArrayDeque<Frame> stack = FRAMES.get();
        if (stack.isEmpty()) {
            return false;
        }
        final Frame frame = stack.peek();
        frame.returned = true;
        frame.failed = failed;
        frame.value = failed ? null : value;
        return true;
    }

    // ==================================================================
    //  /schedule
    // ==================================================================

    private static FunctionSchedule timer() {
        if (scheduled == null) {
            // Pure JVM callers without a storage context use memory only. Hosts and isolated
            // integration tests use the same world-specific directory as command storage.
            final boolean persistent = !System.getProperty("mcchajian.storage.dir", "").isEmpty()
                    || System.getenv("MCCHAJIAN_LEVEL_DAT") != null;
            scheduled = new FunctionSchedule(persistent
                    ? CommandStorage.dataDir().resolve(FunctionSchedule.FILE) : null);
        }
        return scheduled;
    }

    private static long gameTime() {
        try {
            final long time = NativeBridge.worldtimeGameTime();
            if (time < 0) throw new IllegalStateException("World game time is unavailable");
            return time;
        } catch (final LinkageError standalone) {
            return lastTick;
        }
    }

    /** Validate before replacing any prior timer. Callers cannot accidentally remove valid work. */
    public static synchronized long schedule(final String rawId, final long delayTicks,
                                             final boolean append) {
        final String id = functionKey(rawId);
        if (id == null || id.length() > 255) throw new IllegalArgumentException("Invalid function id: " + rawId);
        if (delayTicks < 1 || delayTicks > Integer.MAX_VALUE) {
            throw new IllegalArgumentException("Schedule delay must be at least one tick");
        }
        final long now = gameTime();
        if (now < 0 || now > Long.MAX_VALUE - delayTicks) {
            throw new IllegalArgumentException("Scheduled game time is out of range");
        }
        FunctionProgram.read(id, true).bind(null);
        return timer().schedule(id, now + delayTicks, append);
    }

    public static synchronized int clearSchedule(final String rawId) {
        final String id = functionKey(rawId);
        if (id == null) throw new IllegalArgumentException("Invalid function id: " + rawId);
        return timer().clear(id);
    }

    public static synchronized List<String> scheduledNames() {
        return timer().pendingNames();
    }

    /** 当前待执行调度条数（诊断/自测用）。 */
    public static synchronized int pendingCount() {
        return timer().size();
    }

    /** 最近一次 {@link #onTick} 执行的调度条数（诊断/自测用）。 */
    public static synchronized int lastScheduledRuns() {
        return lastScheduledRuns;
    }

    // ==================================================================
    //  标签（#minecraft:load / #minecraft:tick）与 tick 钩子
    // ==================================================================

    /** Snapshot automatic functions at datapack load, not at every world tick. */
    private static FunctionProgram automaticTag(final String name) {
        try {
            return FunctionProgram.read(name, false).bind(null);
        } catch (final IllegalArgumentException invalid) {
            System.err.println("[command] Invalid function tag " + name + ": " + invalid.getMessage());
            return FunctionProgram.EMPTY;
        }
    }

    private static void ensureTags() {
        if (tagsInitialized) return;
        tagsInitialized = true;
        loadTagFunctions = automaticTag("#minecraft:load");
        tickTagFunctions = automaticTag("#minecraft:tick");
    }

    private static void runTag(final org.bukkit.command.CommandSender sender,
                               final String name, final FunctionProgram programs) {
        try {
            execute(sender, name, programs, true);
        } catch (final RuntimeException invalid) {
            System.err.println("[command] " + name + " failed: " + invalid.getMessage());
        }
    }

    /** 每个宿主 tick（{@code Bootstrap.onTick}）调用：load/tick 标签 + 到期 /schedule 函数。 */
    public static synchronized void onTick(final long tick) {
        // 冻结（/tick freeze）期间宿主仍会调用 JVM tick 以服务命令，但 tick 号不变：
        // 此时不重复执行 #minecraft:tick 标签与 /schedule 到期检查（只在真实世界 tick 推进时运行）。
        if (tagsInitialized && tick == lastTick) {
            return;
        }
        lastTick = tick;
        ensureTags();
        lastScheduledRuns = 0;
        final org.bukkit.command.CommandSender console = CommandRegistry.consoleSender();
        // #minecraft:load 只在首个 tick 执行一次；#minecraft:tick 每 tick 执行。
        if (!loadTagsRun && !loadTagFunctions.members().isEmpty()) {
            loadTagsRun = true;
            loadTagRunCount += loadTagFunctions.members().size();
            runTag(console, "#minecraft:load", loadTagFunctions);
            loadTagFunctions = FunctionProgram.EMPTY;
        }
        if (!tickTagFunctions.members().isEmpty()) {
            tickTagRunCount += tickTagFunctions.members().size();
            runTag(console, "#minecraft:tick", tickTagFunctions);
        }
        final FunctionSchedule queue = timer();
        if (queue.hasPending()) {
            try {
                for (final String name : queue.due(gameTime())) {
                    lastScheduledRuns++;
                    runQuietly(console, name, "scheduled function");
                }
            } catch (final IllegalStateException failure) {
                // Persist failures disable this queue. Independent tick labels continue to run.
                System.err.println("[command] Cannot drain scheduled functions: " + failure.getMessage());
            }
        }
    }

    private static void runQuietly(final org.bukkit.command.CommandSender sender,
                                   final String functionId, final String reason) {
        try {
            CommandRegistry.dispatch(sender, "function " + functionId);
        } catch (RuntimeException ex) {
            System.err.println("[command] " + reason + " " + functionId + " failed: " + ex);
        }
    }

    // ==================================================================
    //  数据包运行期管理（/datapack）：真实影响函数/标签查找
    // ==================================================================

    /** 一个世界数据包的运行期视图。 */
    public static final class DatapackEntry {
        /** 数据包目录名（/datapack enable|disable 使用的名字）。 */
        public final String name;
        /** 当前是否启用。 */
        public final boolean enabled;
        /** pack.mcmeta 的 description（字符串或 {"text":...}；缺失时如实标注）。 */
        public final String description;

        DatapackEntry(final String name, final boolean enabled, final String description) {
            this.name = name;
            this.enabled = enabled;
            this.description = description;
        }
    }

    private static String readPackDescription(final Path pack) {
        final Path meta = pack.resolve("pack.mcmeta");
        if (!Files.isRegularFile(meta)) {
            return "(no pack.mcmeta)";
        }
        try {
            final String raw = Files.readString(meta, StandardCharsets.UTF_8);
            final java.util.regex.Matcher matcher = java.util.regex.Pattern.compile(
                    "\"description\"\\s*:\\s*(?:\"((?:[^\"\\\\]|\\\\.)*)\""
                            + "|\\{[^}]*\"text\"\\s*:\\s*\"((?:[^\"\\\\]|\\\\.)*)\")")
                    .matcher(raw);
            if (matcher.find()) {
                final String text = matcher.group(1) != null ? matcher.group(1) : matcher.group(2);
                if (text != null && !text.isEmpty()) {
                    return text;
                }
            }
            return "(description is not a plain string)";
        } catch (IOException ignored) {
            return "(pack.mcmeta unreadable)";
        }
    }

    /** 所有世界数据包（含禁用的），按目录名排序。 */
    public static synchronized List<DatapackEntry> datapackEntries() {
        final List<DatapackEntry> out = new ArrayList<DatapackEntry>();
        for (final Path pack : allPackDirs()) {
            final String name = packName(pack);
            out.add(new DatapackEntry(name, !DISABLED_PACKS.contains(name),
                    readPackDescription(pack)));
        }
        return out;
    }

    private static String findDatapackName(final String raw) {
        if (raw == null) {
            return null;
        }
        final String want = raw.trim();
        if (want.isEmpty()) {
            return null;
        }
        for (final DatapackEntry entry : datapackEntries()) {
            if (entry.name.equals(want) || entry.name.equalsIgnoreCase(want)) {
                return entry.name;
            }
        }
        return null;
    }

    /** 把当前所有启用包按实际顺序固化进 PACK_ORDER（用于 before/after 定位与保序禁用）。 */
    private static void materializePackOrder() {
        for (final Path pack : allPackDirs()) {
            final String name = packName(pack);
            if (!DISABLED_PACKS.contains(name) && !PACK_ORDER.contains(name)) {
                PACK_ORDER.add(name);
            }
        }
    }

    private static volatile long automaticGeneration = 1;

    /** Manual forked commands can run /reload or change the pack order between sibling branches. */
    public static long resourceGeneration() {
        return automaticGeneration;
    }

    /** Zero outside load/tick functions. Resources compiled for one generation never cross a reload. */
    public static long automaticGeneration() {
        final Frame frame = FRAMES.get().peek();
        return frame != null && frame.chain.automatic ? automaticGeneration : 0;
    }

    /** Refresh automatic tag membership and contents on the next game tick. */
    public static synchronized void invalidateTagCache() {
        packSelection = new PackSelection(List.copyOf(PACK_ORDER), java.util.Set.copyOf(DISABLED_PACKS));
        tagsInitialized = false;
        loadTagsRun = false;
        loadTagFunctions = FunctionProgram.EMPTY;
        tickTagFunctions = FunctionProgram.EMPTY;
        AUTO_NESTED.clear();
        ++automaticGeneration;
    }

    /**
     * 启用世界数据包并刷新函数/标签查找。
     *
     * @param rawName  目录名（大小写不敏感匹配）
     * @param position 空 → last；first / last / before:&lt;name&gt; / after:&lt;name&gt;
     * @return ok / already_enabled / unknown / unknown_anchor / disabled_anchor / invalid_position
     */
    public static synchronized String enableDatapack(final String rawName, final String position) {
        final String name = findDatapackName(rawName);
        if (name == null) {
            return "unknown";
        }
        if (!DISABLED_PACKS.contains(name)) {
            return "already_enabled";
        }
        final String pos = (position == null || position.isEmpty()) ? "last" : position;
        String anchor = null;
        if (pos.startsWith("before:") || pos.startsWith("after:")) {
            final String rawAnchor = pos.substring(pos.indexOf(':') + 1);
            anchor = findDatapackName(rawAnchor);
            if (anchor == null) {
                return "unknown_anchor";
            }
            if (DISABLED_PACKS.contains(anchor)) {
                return "disabled_anchor";
            }
        } else if (!pos.equals("first") && !pos.equals("last")) {
            return "invalid_position";
        }
        materializePackOrder();
        DISABLED_PACKS.remove(name);
        PACK_ORDER.remove(name);
        if (pos.equals("first")) {
            PACK_ORDER.add(0, name);
        } else if (pos.equals("last")) {
            PACK_ORDER.add(name);
        } else {
            int index = PACK_ORDER.indexOf(anchor);
            if (index < 0) {
                index = PACK_ORDER.size();
            }
            PACK_ORDER.add(pos.startsWith("before:") ? index : index + 1, name);
        }
        invalidateTagCache();
        return "ok";
    }

    /**
     * 禁用一个世界数据包并刷新函数/标签查找。
     *
     * @return ok / already_disabled / unknown
     */
    public static synchronized String disableDatapack(final String rawName) {
        final String name = findDatapackName(rawName);
        if (name == null) {
            return "unknown";
        }
        if (DISABLED_PACKS.contains(name)) {
            return "already_disabled";
        }
        materializePackOrder();
        PACK_ORDER.remove(name);
        DISABLED_PACKS.add(name);
        invalidateTagCache();
        return "ok";
    }

    // ==================================================================
    //  Tab 补全
    // ==================================================================

    /** tab 补全：世界数据包里的函数 id（不扫模组 jar；按前缀过滤，最多 100 条）。 */
    public static List<String> listDatapackFunctions(final String prefix) {
        final String p = prefix == null ? "" : prefix.toLowerCase(Locale.ROOT);
        final boolean tags = p.startsWith("#");
        final String suffix = tags ? ".json" : ".mcfunction";
        final List<String> out = new ArrayList<String>();
        for (final Path pack : datapackDirs()) {
            final Path data = pack.resolve("data");
            try (DirectoryStream<Path> namespaces = Files.newDirectoryStream(data)) {
                for (final Path nsDir : namespaces) {
                    final Path functionDir = nsDir.resolve(tags ? "tags/function" : "function");
                    if (!Files.isDirectory(functionDir)) {
                        continue;
                    }
                    final String ns = nsDir.getFileName().toString();
                    try (java.util.stream.Stream<Path> walk = Files.walk(functionDir, 8)) {
                        for (final Path file : (Iterable<Path>) walk::iterator) {
                            if (!Files.isRegularFile(file)
                                    || !file.getFileName().toString().endsWith(suffix)) {
                                continue;
                            }
                            final String rel = functionDir.relativize(file).toString()
                                    .replace('\\', '/');
                            final String id = (tags ? "#" : "") + ns + ":" + rel.substring(0,
                                    rel.length() - suffix.length());
                            if (id.startsWith(p) && !out.contains(id)) {
                                out.add(id);
                            }
                            if (out.size() >= 100) {
                                out.sort(String::compareTo);
                                return out;
                            }
                        }
                    }
                }
            } catch (IOException ignored) {
                // 目录不可读：无补全候选。
            }
        }
        out.sort(String::compareTo);
        return out;
    }

    // ==================================================================
    //  诊断 / 自测
    // ==================================================================

    /** 当前 tick（最近一次 onTick 传入值；尚未 tick 为 0）。 */
    public static synchronized long currentTick() {
        return lastTick;
    }

    /** 已执行的 load 标签函数次数（自测/诊断）。 */
    public static synchronized int loadTagRunCount() {
        return loadTagRunCount;
    }

    /** 已执行的 tick 标签函数次数（自测/诊断）。 */
    public static synchronized int tickTagRunCount() {
        return tickTagRunCount;
    }

    /** 释放调度索引、标签缓存和计数，不修改磁盘调度或正在执行的调用栈。 */
    public static synchronized void resetForTest() {
        scheduled = null;
        loadTagRunCount = 0;
        tickTagRunCount = 0;
        lastScheduledRuns = 0;
        lastTick = 0L;
        DISABLED_PACKS.clear();
        PACK_ORDER.clear();
        invalidateTagCache();
    }

    /** 关闭释放内存索引。已写入世界目录的调度在下一次启动恢复。 */
    public static void shutdown() {
        resetForTest();
        FRAMES.remove();
    }
}
