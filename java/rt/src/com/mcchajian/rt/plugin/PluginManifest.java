package com.mcchajian.rt.plugin;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * task-123：C++ 侧 manifest 文本的读取/解析模型（**0 JNI、0 文件依赖**）。
 *
 * <p>文本由 {@code mc_plugin_build_manifest}（native/src/plugin/discovery.h）生成，
 * 宿主经环境变量 {@code MCCHAJIAN_PLUGIN_MANIFEST} 传给 JVM（另可用
 * {@code -Dmcchajian.plugin.manifest} 直接给文本、{@code -Dmcchajian.plugin.manifest.file}
 * 给文件路径，便于单测/调试）。格式（UTF-8）：
 * <pre>
 * # astrium-plugin-manifest v1
 * # source=plugins
 * # entries=1 failed=0
 * name|version|main|api|jar_path|depend1,depend2
 * !|jar_path|error
 * </pre>
 * 解析规则：忽略空行与 {@code #} 注释行；成功行恰好 6 个字段（第 6 字段空=无 depend）；
 * 失败行首字段为 {@code !}、恰好 3 个字段。**格式非法/字段缺失 → 抛 {@link IOException}
 * 并带行号与原文**（不静默跳过一个坏行）。
 */
public final class PluginManifest {

    /** 一个解析成功的插件条目。 */
    public static final class Entry {
        private final String name;
        private final String version;
        private final String main;
        private final String apiVersion;
        private final String jarPath;
        private final List<String> depends;

        Entry(final String name, final String version, final String main, final String apiVersion,
              final String jarPath, final List<String> depends) {
            this.name = name;
            this.version = version;
            this.main = main;
            this.apiVersion = apiVersion;
            this.jarPath = jarPath;
            this.depends = depends;
        }

        public String name() {
            return name;
        }

        public String version() {
            return version;
        }

        public String main() {
            return main;
        }

        public String apiVersion() {
            return apiVersion;
        }

        public String jarPath() {
            return jarPath;
        }

        public List<String> depends() {
            return depends;
        }

        @Override
        public String toString() {
            return name + " " + version + " main=" + main + " jar=" + jarPath + " depend=" + depends;
        }
    }

    /** 一个扫描/解析失败的 jar（C++ 侧解析失败：坏 jar、plugin.yml 缺字段等）。 */
    public static final class Failure {
        private final String jarPath;
        private final String error;

        Failure(final String jarPath, final String error) {
            this.jarPath = jarPath;
            this.error = error;
        }

        public String jarPath() {
            return jarPath;
        }

        public String error() {
            return error;
        }

        @Override
        public String toString() {
            return jarPath + ": " + error;
        }
    }

    private final List<Entry> entries;
    private final List<Failure> failures;
    private final String source;
    /** manifest v2 扩展行（c| 命令 / p| 权限）行数；旧格式 manifest 为 0。 */
    private final int metadataRows;

    private PluginManifest(final List<Entry> entries, final List<Failure> failures,
                           final String source, final int metadataRows) {
        this.entries = Collections.unmodifiableList(entries);
        this.failures = Collections.unmodifiableList(failures);
        this.source = source;
        this.metadataRows = metadataRows;
    }

    /** manifest v2 扩展行（c| 命令 / p| 权限）行数；旧格式 manifest 为 0。 */
    public int metadataRowCount() {
        return metadataRows;
    }

    public List<Entry> entries() {
        return entries;
    }

    public List<Failure> failures() {
        return failures;
    }

    /** manifest 头里的 {@code # source=...}（插件目录）；缺失时为空串。 */
    public String source() {
        return source;
    }

    /** 从文件读取并解析（仅单测/调试路径用；生产走环境变量文本）。 */
    public static PluginManifest readFile(final Path path) throws IOException {
        return parse(Files.readString(path, StandardCharsets.UTF_8));
    }

    /**
     * 解析 manifest 文本。
     *
     * @param text manifest 全文
     * @return 解析结果（成功条目按文本顺序；失败条目按文本顺序）
     * @throws IOException 任一非注释行格式非法（带行号与原文）
     */
    public static PluginManifest parse(final String text) throws IOException {
        if (text == null) {
            throw new IOException("manifest 文本为 null（宿主未提供 MCCHAJIAN_PLUGIN_MANIFEST）");
        }
        final List<Entry> entries = new ArrayList<>();
        int metadataRows = 0;
        final List<Failure> failures = new ArrayList<>();
        String source = "";
        final String[] lines = text.split("\n", -1);
        for (int i = 0; i < lines.length; i++) {
            final String rawLine = lines[i].endsWith("\r")
                    ? lines[i].substring(0, lines[i].length() - 1) : lines[i];
            final String line = rawLine.trim();
            if (line.isEmpty()) {
                continue;
            }
            if (line.charAt(0) == '#') {
                if (line.startsWith("# source=")) {
                    source = line.substring("# source=".length()).trim();
                }
                continue;
            }
            final int lineNo = i + 1;
            if (line.startsWith("c|") || line.startsWith("p|")) {
                // manifest v2 扩展行：命令/权限元数据。PluginManifest 不建模型（由
                // com.mcchajian.rt.command.PluginYmlManifest 消费原始文本），这里只跳过并计数。
                metadataRows++;
                continue;
            }
            if (line.startsWith("!|")) {
                final String[] parts = line.split("\\|", -1);
                if (parts.length != 3) {
                    throw new IOException("manifest 第 " + lineNo + " 行格式非法（失败行需 3 字段）: "
                            + rawLine);
                }
                failures.add(new Failure(parts[1].trim(), parts[2].trim()));
                continue;
            }
            final String[] parts = line.split("\\|", -1);
            if (parts.length != 6) {
                throw new IOException("manifest 第 " + lineNo + " 行格式非法（成功行需 6 字段）: "
                        + rawLine);
            }
            final String name = parts[0].trim();
            final String version = parts[1].trim();
            final String main = parts[2].trim();
            final String apiVersion = parts[3].trim();
            final String jarPath = parts[4].trim();
            if (name.isEmpty() || version.isEmpty() || main.isEmpty() || jarPath.isEmpty()) {
                throw new IOException("manifest 第 " + lineNo + " 行字段为空（name/version/main/jar_path 必填）: "
                        + rawLine);
            }
            final List<String> depends = new ArrayList<>();
            final String depsField = parts[5].trim();
            if (!depsField.isEmpty()) {
                for (final String dep : depsField.split(",")) {
                    final String d = dep.trim();
                    if (!d.isEmpty()) {
                        depends.add(d);
                    }
                }
            }
            entries.add(new Entry(name, version, main, apiVersion, jarPath,
                    Collections.unmodifiableList(depends)));
        }
        return new PluginManifest(entries, failures, source, metadataRows);
    }

    @Override
    public String toString() {
        return "PluginManifest{source=" + source + ", entries=" + entries.size()
                + ", failed=" + failures.size() + "}";
    }
}
