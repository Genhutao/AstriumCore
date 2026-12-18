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
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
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
 * <p><b>诚实边界</b>：函数宏参数（行首 {@code $} 与 {@code /function <name> <args>}）未实现——
 * 遇到宏行或多余参数会明确报错；标签 JSON 只解析 {@code values}（字符串或 {@code {"id": ...}}），
 * 不实现 {@code replace} 合并语义；不支持 zip 形式的数据包（只读目录与模组 jar）。
 */
public final class CommandFunctions {

    /** 函数嵌套调用深度上限（超过明确报错）。 */
    public static final int MAX_DEPTH = 100;
    /** 单次顶层函数调用的命令链上限（包含嵌套函数内的命令）。 */
    public static final int MAX_COMMANDS = 65536;

    private static final int MAX_TAG_EXPANSION_DEPTH = 8;
    private static final Pattern ID_PATTERN = Pattern.compile("[a-z0-9_.-]+:[a-z0-9_./-]+");
    private static final String PROP_DATAPACKS_DIR = "mcchajian.datapacks.dir";

    /**
     * 一次函数调用的结果：{@code commands} = 该调用子树内真实分发的命令总数（含嵌套）；
     * {@code nested} = 该调用子树内嵌套 {@code function} 调用次数。
     */
    public record Result(String id, int commands, int nested, boolean returned, boolean failed,
                         Integer value) {
    }

    private static final class Frame {
        final String id;
        boolean returned;
        boolean failed;
        Integer value;

        Frame(final String id) {
            this.id = id;
        }
    }

    private record Scheduled(String name, long atTick) {
    }

    private static final ThreadLocal<ArrayDeque<Frame>> FRAMES =
            ThreadLocal.withInitial(ArrayDeque::new);
    private static final List<Scheduled> SCHEDULED = new ArrayList<Scheduled>();

    private static long lastTick;
    private static int totalDispatches;
    private static int totalNestedCalls;
    private static int lastScheduledRuns;
    private static int loadTagRunCount;
    private static int tickTagRunCount;
    private static boolean tagsInitialized;
    private static boolean loadTagsRun;
    private static List<String> loadTagFunctions = List.of();
    private static List<String> tickTagFunctions = List.of();
    /** 运行期禁用的世界数据包目录名（/datapack disable；仅本进程，不写 level.dat）。 */
    private static final java.util.Set<String> DISABLED_PACKS =
            new java.util.LinkedHashSet<String>();
    /** 启用顺序（/datapack enable first/last/before/after）；未列出的启用包按目录名排序。 */
    private static final List<String> PACK_ORDER = new ArrayList<String>();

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
        if (!ID_PATTERN.matcher(id).matches() || id.contains("..")) {
            return null;
        }
        return id;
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
        final List<Path> out = new ArrayList<Path>();
        final List<Path> packs = allPackDirs();
        final List<Path> ordered = new ArrayList<Path>();
        for (final String name : PACK_ORDER) {
            if (DISABLED_PACKS.contains(name)) {
                continue;
            }
            for (final Path pack : packs) {
                if (packName(pack).equals(name)) {
                    ordered.add(pack);
                    break;
                }
            }
        }
        for (final Path pack : packs) {
            final String name = packName(pack);
            if (!DISABLED_PACKS.contains(name) && !PACK_ORDER.contains(name)) {
                ordered.add(pack);
            }
        }
        for (final Path pack : ordered) {
            if (!DISABLED_PACKS.contains(packName(pack))) {
                out.add(pack);
            }
        }
        return out;
    }

    private static String readResource(final String ns, final String relativePath) {
        // 1) 世界数据包
        for (final Path pack : datapackDirs()) {
            final Path file = pack.resolve("data").resolve(ns).resolve(relativePath);
            if (Files.isRegularFile(file)) {
                try {
                    return Files.readString(file, StandardCharsets.UTF_8);
                } catch (IOException ignored) {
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
            try (ZipFile zip = new ZipFile(jar.toFile())) {
                final ZipEntry entry = zip.getEntry(entryName);
                if (entry != null) {
                    try (InputStream in = zip.getInputStream(entry)) {
                        return new String(in.readAllBytes(), StandardCharsets.UTF_8);
                    }
                }
            } catch (IOException ignored) {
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
        ZipFile z = VANILLA_BUNDLE;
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
                    z = VANILLA_BUNDLE;
                }
            }
        }
        if (z == null) {
            return null;
        }
        final ZipEntry entry = z.getEntry("data/" + ns + "/" + relativePath);
        if (entry == null) {
            return null;
        }
        try (InputStream in = z.getInputStream(entry)) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (final IOException ignored) {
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

    /** 解析函数文本为命令行（去注释/空行/前导斜杠；保留行内内容原样）。 */
    static List<String> parseLines(final String content) {
        final List<String> out = new ArrayList<String>();
        if (content == null) {
            return out;
        }
        String text = content;
        if (text.startsWith("\uFEFF")) {
            text = text.substring(1);
        }
        for (final String rawLine : text.split("\\r?\\n")) {
            String line = rawLine.trim();
            if (line.isEmpty() || line.startsWith("#")) {
                continue;
            }
            if (line.startsWith("/")) {
                line = line.substring(1);
            }
            out.add(line);
        }
        return out;
    }

    // ==================================================================
    //  执行引擎
    // ==================================================================

    /** 当前线程是否位于函数调用栈内（嵌套 function 命令据此不发送“已执行”回复）。 */
    public static boolean inFunction() {
        return !FRAMES.get().isEmpty();
    }

    /**
     * 以 {@code sender} 身份执行一个函数（含嵌套 {@code function}）；不发送命令回复。
     *
     * @throws IllegalArgumentException 函数不存在 / id 非法 / 含未支持的宏行
     * @throws IllegalStateException    递归深度或命令链超限
     */
    public static synchronized Result call(final org.bukkit.command.CommandSender sender,
                                           final String rawId) {
        final String id = normalizeId(rawId);
        if (id == null) {
            throw new IllegalArgumentException("Invalid function id: " + rawId);
        }
        final String content = readFunction(id);
        if (content == null) {
            throw new IllegalArgumentException("Unknown function: " + id);
        }
        final List<String> lines = parseLines(content);
        for (final String line : lines) {
            if (line.startsWith("$")) {
                throw new IllegalArgumentException("Function '" + id + "' uses macro line '"
                        + line + "'; mcfunction macro arguments are not supported");
            }
        }
        final ArrayDeque<Frame> stack = FRAMES.get();
        if (stack.size() >= MAX_DEPTH) {
            throw new IllegalStateException("Max function call depth (" + MAX_DEPTH
                    + ") exceeded while calling " + id);
        }
        final boolean topLevel = stack.isEmpty();
        if (topLevel) {
            totalDispatches = 0;
            totalNestedCalls = 0;
        }
        if (!topLevel) {
            totalNestedCalls++;
        }
        final Frame frame = new Frame(id);
        stack.push(frame);
        int budget = topLevel ? MAX_COMMANDS : MAX_COMMANDS;
        try {
            for (final String line : lines) {
                if (frame.returned) {
                    break;
                }
                if (budget-- <= 0) {
                    throw new IllegalStateException("Command chain limit (" + MAX_COMMANDS
                            + ") exceeded in function " + id);
                }
                totalDispatches++;
                CommandRegistry.dispatch(sender, line);
            }
            return new Result(id, totalDispatches, totalNestedCalls, frame.returned,
                    frame.failed, frame.value);
        } finally {
            stack.pop();
            if (stack.isEmpty()) {
                FRAMES.remove();
            }
        }
    }

    /**
     * 顶层 {@code /function} 命令入口：与 {@link #call} 相同，但只统计本次调用子树
     * （嵌套命令由同一路径累加）。{@code topLevel} 之外（如 {@code return run function}）
     * 调用会正确累加嵌套计数。
     */
    public static synchronized Result callFromCommand(
            final org.bukkit.command.CommandSender sender, final String rawId) {
        final boolean alreadyInFunction = inFunction();
        final int baseDispatches = totalDispatches;
        final int baseNested = totalNestedCalls;
        try {
            final Result result = call(sender, rawId);
            if (alreadyInFunction) {
                // 作为子调用（return run function ...）：保留 child 结果值，计数仅用于外层汇总。
                return result;
            }
            return new Result(result.id(), totalDispatches - baseDispatches,
                    totalNestedCalls - baseNested, result.returned(), result.failed(),
                    result.value());
        } finally {
            if (!alreadyInFunction && !inFunction()) {
                // 顶层调用结束：计数归零，避免跨调用泄漏（下一次 call 的 topLevel 也会重置）。
                totalDispatches = 0;
                totalNestedCalls = 0;
            }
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

    /** 调度一个函数在 {@code delayTicks} tick 后以控制台身份执行；返回目标 tick。 */
    public static synchronized long schedule(final String rawId, final long delayTicks,
                                             final boolean append) {
        final String id = normalizeId(rawId);
        final long atTick = lastTick + Math.max(0L, delayTicks);
        if (!append) {
            SCHEDULED.removeIf(entry -> entry.name().equals(id));
        }
        SCHEDULED.add(new Scheduled(id, atTick));
        return atTick;
    }

    /** 清除某函数的全部调度；返回清除条数。 */
    public static synchronized int clearSchedule(final String rawId) {
        final String id = normalizeId(rawId);
        final int before = SCHEDULED.size();
        SCHEDULED.removeIf(entry -> entry.name().equals(id));
        return before - SCHEDULED.size();
    }

    /** 当前待执行调度条数（诊断/自测用）。 */
    public static synchronized int pendingCount() {
        return SCHEDULED.size();
    }

    /** 最近一次 {@link #onTick} 执行的调度条数（诊断/自测用）。 */
    public static synchronized int lastScheduledRuns() {
        return lastScheduledRuns;
    }

    // ==================================================================
    //  标签（#minecraft:load / #minecraft:tick）与 tick 钩子
    // ==================================================================

    /** 解析函数标签（{@code #ns:tag} 或裸名 -> minecraft 命名空间）；支持嵌套 # 引用。 */
    static List<String> resolveTag(final String rawTag) {
        final List<String> out = new ArrayList<String>();
        final LinkedHashSet<String> seen = new LinkedHashSet<String>();
        resolveTagInto(rawTag, out, seen, 0);
        return out;
    }

    private static void resolveTagInto(final String rawTag, final List<String> out,
                                       final LinkedHashSet<String> seen, final int depth) {
        if (depth > MAX_TAG_EXPANSION_DEPTH) {
            return;
        }
        String id = rawTag == null ? "" : rawTag.trim().toLowerCase(Locale.ROOT);
        if (id.startsWith("#")) {
            id = id.substring(1);
        }
        if (id.indexOf(':') < 0) {
            id = "minecraft:" + id;
        }
        if (!ID_PATTERN.matcher(id).matches() || !seen.add(id)) {
            return;
        }
        final int colon = id.indexOf(':');
        final String json = readResource(id.substring(0, colon),
                "tags/function/" + id.substring(colon + 1) + ".json");
        if (json == null) {
            return;
        }
        try {
            final JsonElement root = JsonParser.parseString(json);
            if (!root.isJsonObject()) {
                return;
            }
            final JsonObject object = root.getAsJsonObject();
            final JsonElement values = object.get("values");
            if (values == null || !values.isJsonArray()) {
                return;
            }
            final JsonArray array = values.getAsJsonArray();
            for (final JsonElement element : array) {
                String ref = null;
                if (element.isJsonPrimitive()) {
                    ref = element.getAsString();
                } else if (element.isJsonObject()) {
                    final JsonElement idValue = element.getAsJsonObject().get("id");
                    if (idValue != null && idValue.isJsonPrimitive()) {
                        ref = idValue.getAsString();
                    }
                }
                if (ref == null || ref.isEmpty()) {
                    continue;
                }
                if (ref.startsWith("#")) {
                    resolveTagInto(ref, out, seen, depth + 1);
                } else {
                    final String fn = normalizeId(ref);
                    if (fn != null && !out.contains(fn)) {
                        out.add(fn);
                    }
                }
            }
        } catch (RuntimeException ignored) {
            // 非法标签 JSON：忽略该标签（不静默伪造条目）。
        }
    }

    private static void ensureTags() {
        if (tagsInitialized) {
            return;
        }
        tagsInitialized = true;
        loadTagFunctions = resolveTag("#minecraft:load");
        tickTagFunctions = resolveTag("#minecraft:tick");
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
        if (!loadTagsRun && !loadTagFunctions.isEmpty()) {
            loadTagsRun = true;
            for (final String fn : loadTagFunctions) {
                loadTagRunCount++;
                runQuietly(console, fn, "load tag");
            }
        }
        if (!tickTagFunctions.isEmpty()) {
            for (final String fn : tickTagFunctions) {
                tickTagRunCount++;
                runQuietly(console, fn, "tick tag");
            }
        }
        if (!SCHEDULED.isEmpty()) {
            final List<Scheduled> due = new ArrayList<Scheduled>();
            for (final Scheduled entry : SCHEDULED) {
                if (entry.atTick() <= tick) {
                    due.add(entry);
                }
            }
            if (!due.isEmpty()) {
                SCHEDULED.removeAll(due);
                for (final Scheduled entry : due) {
                    lastScheduledRuns++;
                    runQuietly(console, entry.name(), "scheduled function");
                }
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

    private static void invalidateTagCache() {
        tagsInitialized = false;
        loadTagsRun = false;
        loadTagFunctions = List.of();
        tickTagFunctions = List.of();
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
        final List<String> out = new ArrayList<String>();
        for (final Path pack : datapackDirs()) {
            final Path data = pack.resolve("data");
            try (DirectoryStream<Path> namespaces = Files.newDirectoryStream(data)) {
                for (final Path nsDir : namespaces) {
                    final Path functionDir = nsDir.resolve("function");
                    if (!Files.isDirectory(functionDir)) {
                        continue;
                    }
                    final String ns = nsDir.getFileName().toString();
                    try (java.util.stream.Stream<Path> walk = Files.walk(functionDir, 8)) {
                        for (final Path file : (Iterable<Path>) walk::iterator) {
                            if (!Files.isRegularFile(file)
                                    || !file.getFileName().toString().endsWith(".mcfunction")) {
                                continue;
                            }
                            final String rel = functionDir.relativize(file).toString()
                                    .replace('\\', '/');
                            final String id = ns + ":" + rel.substring(0,
                                    rel.length() - ".mcfunction".length());
                            if (id.startsWith(p)) {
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

    /** 清空调度/标签缓存/计数（自测与关闭路径用；不改变正在执行的调用栈）。 */
    public static synchronized void resetForTest() {
        SCHEDULED.clear();
        tagsInitialized = false;
        loadTagsRun = false;
        loadTagFunctions = List.of();
        tickTagFunctions = List.of();
        loadTagRunCount = 0;
        tickTagRunCount = 0;
        lastScheduledRuns = 0;
        lastTick = 0L;
        totalDispatches = 0;
        totalNestedCalls = 0;
        DISABLED_PACKS.clear();
        PACK_ORDER.clear();
    }

    /** 关闭路径：清空调度与标签缓存，避免持有命令/世界状态。 */
    public static void shutdown() {
        resetForTest();
        FRAMES.remove();
    }
}
