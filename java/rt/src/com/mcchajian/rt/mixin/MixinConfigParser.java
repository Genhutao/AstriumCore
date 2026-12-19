package com.mcchajian.rt.mixin;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Reads Fabric/Quilt style mixin configs out of a mod jar.
 *
 * <p>Recognised entry names: {@code <modid>.mixins.json} (Fabric convention) and the
 * generic {@code mixins.json}. A jar without any such entry yields an empty list — that
 * is a mod without mixins, not an error.</p>
 *
 * <p>The JSON parser is self-contained (no Gson/Jackson dependency): the converter ships
 * inside the java/rt runtime where the server's JSON libraries are not guaranteed to be
 * on the classpath.</p>
 */
public final class MixinConfigParser {

    private MixinConfigParser() {
    }

    /** Reads all mixin configs from a mod jar (never {@code null}). */
    public static List<MixinConfig> parseJar(Path jar) {
        return parseJar(jar, null);
    }

    /**
     * Reads mixin configs from a mod jar.
     *
     * <p>{@code declaredEntries} 非空时只解析 {@code fabric.mod.json}/{@code mods.toml} 里显式声明的
     * 配置（真实模组不遵循 {@code *.mixins.json} 命名，例如 prefab 的
     * {@code prefab.mixins.fabric.json}；同一个 jar 里还可能有未声明的客户端/遗留配置，不应在服务端
     * 注册）。声明了但 jar 内不存在 → 明确报错。{@code null}/空集合回退到按文件名模式扫描。</p>
     */
    public static List<MixinConfig> parseJar(Path jar, java.util.Collection<String> declaredEntries) {
        List<MixinConfig> configs = new ArrayList<MixinConfig>();
        try (ZipFile zip = new ZipFile(jar.toFile())) {
            if (declaredEntries != null && !declaredEntries.isEmpty()) {
                for (String name : declaredEntries) {
                    ZipEntry entry = zip.getEntry(name);
                    if (entry == null || entry.isDirectory()) {
                        throw new MixinException("mixin config '" + name
                                + "' declared in metadata not found in jar " + jar.getFileName());
                    }
                    configs.add(parse(readEntry(zip, entry), name));
                }
                return configs;
            }
            java.util.Enumeration<? extends ZipEntry> entries = zip.entries();
            while (entries.hasMoreElements()) {
                ZipEntry entry = entries.nextElement();
                if (entry.isDirectory() || !isMixinConfigName(entry.getName())) {
                    continue;
                }
                String text = readEntry(zip, entry);
                configs.add(parse(text, entry.getName()));
            }
        } catch (IOException e) {
            throw new MixinException("cannot read mod jar " + jar + ": " + e, e);
        }
        return configs;
    }

    /** True for {@code *.mixins.json} / {@code mixins.json} entries. */
    public static boolean isMixinConfigName(String entryName) {
        if (entryName == null) {
            return false;
        }
        String name = entryName;
        int slash = name.lastIndexOf('/');
        if (slash >= 0) {
            name = name.substring(slash + 1);
        }
        return name.equals("mixins.json") || name.endsWith(".mixins.json");
    }

    /** 第 62 轮：供 {@link Refmap} 复用同一 JSON 解析器。 */
    static Object parseJson(String json) {
        return JsonReader.parse(json);
    }

    /** Parses one config document. {@code sourceEntry} is only used in error messages. */
    public static MixinConfig parse(String json, String sourceEntry) {
        String text = json;
        if (!text.isEmpty() && text.charAt(0) == '\uFEFF') {
            text = text.substring(1);
        }
        Object root = JsonReader.parse(text);
        if (!(root instanceof Map)) {
            throw new MixinException("mixin config " + sourceEntry + ": root must be a JSON object");
        }
        @SuppressWarnings("unchecked")
        Map<String, Object> map = (Map<String, Object>) root;

        List<String> unknownKeys = new ArrayList<String>();
        for (String key : map.keySet()) {
            switch (key) {
                case "required":
                case "package":
                case "compatibilityLevel":
                case "refmap":
                case "mixins":
                case "client":
                case "server":
                case "injectors":
                    break;
                default:
                    unknownKeys.add(key);
                    break;
            }
        }

        boolean required = map.containsKey("required") ? asBool(map.get("required"), "required", sourceEntry) : true;
        String packageName = map.containsKey("package") ? asString(map.get("package"), "package", sourceEntry) : "";
        if (packageName.isEmpty()) {
            throw new MixinException("mixin config " + sourceEntry + ": missing required string key 'package'");
        }
        String compatibilityLevel = null;
        if (map.containsKey("compatibilityLevel")) {
            compatibilityLevel = asString(map.get("compatibilityLevel"), "compatibilityLevel", sourceEntry);
            if (!compatibilityLevel.matches("JAVA_\\d+")) {
                throw new MixinException("mixin config " + sourceEntry
                        + ": unsupported compatibilityLevel '" + compatibilityLevel + "' (expected JAVA_<n>)");
            }
        }
        String refmap = null;
        if (map.containsKey("refmap")) {
            refmap = asString(map.get("refmap"), "refmap", sourceEntry);
            if (refmap.isEmpty()) {
                refmap = null;
            }
        }
        List<String> mixins = map.containsKey("mixins")
                ? asStringList(map.get("mixins"), "mixins", sourceEntry) : Collections.<String>emptyList();
        List<String> client = map.containsKey("client")
                ? asStringList(map.get("client"), "client", sourceEntry) : Collections.<String>emptyList();
        List<String> server = map.containsKey("server")
                ? asStringList(map.get("server"), "server", sourceEntry) : Collections.<String>emptyList();

        int defaultRequire = 1;
        if (map.containsKey("injectors")) {
            Object inj = map.get("injectors");
            if (!(inj instanceof Map)) {
                throw new MixinException("mixin config " + sourceEntry + ": 'injectors' must be an object");
            }
            @SuppressWarnings("unchecked")
            Map<String, Object> injectors = (Map<String, Object>) inj;
            if (injectors.containsKey("defaultRequire")) {
                defaultRequire = asInt(injectors.get("defaultRequire"), "injectors.defaultRequire", sourceEntry);
                if (defaultRequire < 0) {
                    throw new MixinException("mixin config " + sourceEntry
                            + ": injectors.defaultRequire must be >= 0, got " + defaultRequire);
                }
            }
        }

        // 空列表是合法的：真实模组常见 "mixins": [] / "client": [] 的占位配置（如 biomesoplenty、
        // roguelike、decocraft 的 client 配置）。服务端按 0 个 mixin class 处理并记录，不报错。
        return new MixinConfig(sourceEntry, required, packageName, compatibilityLevel, refmap,
                mixins, client, server, defaultRequire, unknownKeys);
    }

    // ------------------------------------------------------------------ helpers

    private static String readEntry(ZipFile zip, ZipEntry entry) throws IOException {
        try (InputStream in = zip.getInputStream(entry)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream(Math.max(64, (int) entry.getSize()));
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) >= 0) {
                out.write(buf, 0, n);
            }
            return new String(out.toByteArray(), StandardCharsets.UTF_8);
        }
    }

    private static String asString(Object value, String what, String entry) {
        if (value instanceof String) {
            return (String) value;
        }
        throw new MixinException("mixin config " + entry + ": '" + what + "' must be a string");
    }

    private static boolean asBool(Object value, String what, String entry) {
        if (value instanceof Boolean) {
            return ((Boolean) value).booleanValue();
        }
        throw new MixinException("mixin config " + entry + ": '" + what + "' must be a boolean");
    }

    private static int asInt(Object value, String what, String entry) {
        if (value instanceof Number) {
            return ((Number) value).intValue();
        }
        throw new MixinException("mixin config " + entry + ": '" + what + "' must be a number");
    }

    private static List<String> asStringList(Object value, String what, String entry) {
        if (!(value instanceof List)) {
            throw new MixinException("mixin config " + entry + ": '" + what + "' must be an array of strings");
        }
        List<String> out = new ArrayList<String>();
        for (Object item : (List<?>) value) {
            if (!(item instanceof String)) {
                throw new MixinException("mixin config " + entry + ": '" + what + "' must contain only strings");
            }
            out.add((String) item);
        }
        return out;
    }

    // ------------------------------------------------------------------ minimal JSON

    /** Minimal recursive-descent JSON reader (objects, arrays, strings, numbers, literals). */
    private static final class JsonReader {

        private final String text;
        private int pos;

        private JsonReader(String text) {
            this.text = text;
        }

        static Object parse(String text) {
            JsonReader reader = new JsonReader(text);
            reader.skipWs();
            Object value = reader.readValue();
            reader.skipWs();
            if (reader.pos < text.length()) {
                throw reader.error("trailing characters");
            }
            return value;
        }

        private MixinException error(String message) {
            return new MixinException("mixin config json: " + message + " at offset " + pos);
        }

        private void skipWs() {
            while (pos < text.length()) {
                char c = text.charAt(pos);
                if (c == ' ' || c == '\t' || c == '\r' || c == '\n') {
                    pos++;
                } else {
                    break;
                }
            }
        }

        private Object readValue() {
            skipWs();
            if (pos >= text.length()) {
                throw error("unexpected end of input");
            }
            char c = text.charAt(pos);
            if (c == '{') {
                return readObject();
            }
            if (c == '[') {
                return readArray();
            }
            if (c == '"') {
                return readString();
            }
            if (c == '-' || (c >= '0' && c <= '9')) {
                return readNumber();
            }
            if (text.startsWith("true", pos)) {
                pos += 4;
                return Boolean.TRUE;
            }
            if (text.startsWith("false", pos)) {
                pos += 5;
                return Boolean.FALSE;
            }
            if (text.startsWith("null", pos)) {
                pos += 4;
                return null;
            }
            throw error("unexpected character '" + c + "'");
        }

        private Map<String, Object> readObject() {
            Map<String, Object> map = new LinkedHashMap<String, Object>();
            pos++;
            skipWs();
            if (pos < text.length() && text.charAt(pos) == '}') {
                pos++;
                return map;
            }
            while (true) {
                skipWs();
                if (pos >= text.length() || text.charAt(pos) != '"') {
                    throw error("expected object key string");
                }
                String key = readString();
                skipWs();
                if (pos >= text.length() || text.charAt(pos) != ':') {
                    throw error("expected ':' after object key");
                }
                pos++;
                map.put(key, readValue());
                skipWs();
                if (pos >= text.length()) {
                    throw error("unterminated object");
                }
                char c = text.charAt(pos);
                if (c == ',') {
                    pos++;
                } else if (c == '}') {
                    pos++;
                    return map;
                } else {
                    throw error("expected ',' or '}'");
                }
            }
        }

        private List<Object> readArray() {
            List<Object> list = new ArrayList<Object>();
            pos++;
            skipWs();
            if (pos < text.length() && text.charAt(pos) == ']') {
                pos++;
                return list;
            }
            while (true) {
                list.add(readValue());
                skipWs();
                if (pos >= text.length()) {
                    throw error("unterminated array");
                }
                char c = text.charAt(pos);
                if (c == ',') {
                    pos++;
                } else if (c == ']') {
                    pos++;
                    return list;
                } else {
                    throw error("expected ',' or ']'");
                }
            }
        }

        private String readString() {
            StringBuilder sb = new StringBuilder();
            pos++;
            while (true) {
                if (pos >= text.length()) {
                    throw error("unterminated string");
                }
                char c = text.charAt(pos++);
                if (c == '"') {
                    return sb.toString();
                }
                if (c != '\\') {
                    sb.append(c);
                    continue;
                }
                if (pos >= text.length()) {
                    throw error("unterminated escape");
                }
                char e = text.charAt(pos++);
                switch (e) {
                    case '"':
                        sb.append('"');
                        break;
                    case '\\':
                        sb.append('\\');
                        break;
                    case '/':
                        sb.append('/');
                        break;
                    case 'b':
                        sb.append('\b');
                        break;
                    case 'f':
                        sb.append('\f');
                        break;
                    case 'n':
                        sb.append('\n');
                        break;
                    case 'r':
                        sb.append('\r');
                        break;
                    case 't':
                        sb.append('\t');
                        break;
                    case 'u':
                        if (pos + 4 > text.length()) {
                            throw error("truncated unicode escape");
                        }
                        sb.append((char) Integer.parseInt(text.substring(pos, pos + 4), 16));
                        pos += 4;
                        break;
                    default:
                        throw error("bad escape '\\" + e + "'");
                }
            }
        }

        private Object readNumber() {
            int start = pos;
            if (pos < text.length() && text.charAt(pos) == '-') {
                pos++;
            }
            while (pos < text.length() && Character.isDigit(text.charAt(pos))) {
                pos++;
            }
            boolean fractional = false;
            if (pos < text.length() && text.charAt(pos) == '.') {
                fractional = true;
                pos++;
                while (pos < text.length() && Character.isDigit(text.charAt(pos))) {
                    pos++;
                }
            }
            if (pos < text.length() && (text.charAt(pos) == 'e' || text.charAt(pos) == 'E')) {
                fractional = true;
                pos++;
                if (pos < text.length() && (text.charAt(pos) == '+' || text.charAt(pos) == '-')) {
                    pos++;
                }
                while (pos < text.length() && Character.isDigit(text.charAt(pos))) {
                    pos++;
                }
            }
            String token = text.substring(start, pos);
            try {
                if (fractional) {
                    return Double.valueOf(token);
                }
                return Long.valueOf(token);
            } catch (NumberFormatException e) {
                throw error("bad number '" + token + "'");
            }
        }
    }
}
