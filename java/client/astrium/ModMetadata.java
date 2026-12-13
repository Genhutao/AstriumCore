package astrium;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

final class ModMetadata {
    final String id;
    final String version;
    final String entrypoint;
    final Map<String, String> depends;
    final List<String> jars;

    private ModMetadata(String id, String version, String entrypoint,
                        Map<String, String> depends, LinkedHashSet<String> jars) {
        this.id = id;
        this.version = version;
        this.entrypoint = entrypoint;
        this.depends = Collections.unmodifiableMap(depends);
        this.jars = Collections.unmodifiableList(new ArrayList<>(jars));
    }

    static final String FILE = "astrium.mod.json";
    private static final int MAX_BYTES = 256 * 1024;
    private static final Pattern ID = Pattern.compile("[a-z][a-z0-9_-]{0,63}");
    private static final Pattern VERSION = Pattern.compile("[0-9A-Za-z][0-9A-Za-z.+_-]*");
    private static final Pattern ENTRYPOINT = Pattern.compile("[\\p{javaJavaIdentifierStart}][\\p{javaJavaIdentifierPart}]*"
            + "(?:\\.[\\p{javaJavaIdentifierStart}][\\p{javaJavaIdentifierPart}]*)*");

    static ModMetadata read(InputStream stream, String source) throws IOException {
        ByteArrayOutputStream contents = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        for (int count; (count = stream.read(buffer, 0, Math.min(buffer.length,
                MAX_BYTES + 1 - contents.size()))) != -1;) {
            contents.write(buffer, 0, count);
            if (contents.size() > MAX_BYTES) {
                throw new IOException(source + ": metadata exceeds " + MAX_BYTES + " bytes");
            }
        }
        byte[] bytes = contents.toByteArray();
        try {
            String text = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
            Map<?, ?> root = object(new Json(text).parse(), "metadata");
            String id = matching(root.get("id"), "id", ID);
            String version = matching(root.get("version"), "version", VERSION);
            String entrypoint = matching(root.get("entrypoint"), "entrypoint", ENTRYPOINT);
            Map<String, String> depends = new TreeMap<>();
            if (root.containsKey("depends")) {
                for (Map.Entry<?, ?> entry : object(root.get("depends"), "depends").entrySet()) {
                    String dependency = matching(entry.getKey(), "dependency ID", ID);
                    String constraint = "*".equals(entry.getValue()) ? "*"
                            : matching(entry.getValue(), "depends." + dependency, VERSION);
                    depends.put(dependency, constraint);
                }
            }
            LinkedHashSet<String> jars = new LinkedHashSet<>();
            if (root.containsKey("jars")) {
                Object entries = root.get("jars");
                if (!(entries instanceof List<?>)) {
                    throw new IllegalArgumentException("jars must be an array");
                }
                for (Object entry : (List<?>) entries) {
                    String name = entry instanceof String ? (String) entry : "";
                    if (!name.endsWith(".jar")
                            || name.contains("\\") || name.contains(":") || name.chars().anyMatch(c -> c < 32)) {
                        throw new IllegalArgumentException("jars must contain relative .jar entry names");
                    }
                    for (String segment : name.split("/", -1)) {
                        if (segment.isEmpty() || segment.equals(".") || segment.equals("..")) {
                            throw new IllegalArgumentException("invalid nested JAR path: " + name);
                        }
                    }
                    if (!jars.add(name)) {
                        throw new IllegalArgumentException("duplicate nested JAR path: " + name);
                    }
                }
            }
            return new ModMetadata(id, version, entrypoint, depends, jars);
        } catch (IllegalArgumentException | java.nio.charset.CharacterCodingException e) {
            throw new IOException(source + ": " + FILE + ": " + e.getMessage(), e);
        }
    }

    private static Map<?, ?> object(Object value, String field) {
        if (value instanceof Map<?, ?>) {
            return (Map<?, ?>) value;
        }
        throw new IllegalArgumentException(field + " must be an object");
    }

    private static String matching(Object value, String field, Pattern pattern) {
        if (value instanceof String && pattern.matcher((String) value).matches()) {
            return (String) value;
        }
        throw new IllegalArgumentException("invalid or missing " + field + ": " + value);
    }

    // The server parser is package-private and relies on server classes. Keep metadata parsing
    // JDK-only so the existing source-only agent build requires only ASM.
    private static final class Json {
        private static final Pattern TOKEN = Pattern.compile(
                "(\\{|\\}|\\[|\\]|:|,|true|false|null|"
                + "-?(?:0|[1-9][0-9]*)(?:\\.[0-9]+)?(?:[eE][+-]?[0-9]+)?|"
                + "\"(?:[^\"\\\\\\x00-\\x1f]|\\\\(?:[\"\\\\/bfnrt]|u[0-9a-fA-F]{4}))*+\")");
        private final String text;
        private final Matcher tokens;
        private int offset;
        private String token;

        Json(String text) {
            this.text = text;
            tokens = TOKEN.matcher(text);
        }

        Object parse() {
            next();
            Object value = value(0);
            if (token != null) {
                throw error("unexpected text after JSON value");
            }
            return value;
        }

        private Object value(int depth) {
            if (token == null || depth > 64) {
                throw error("incomplete or too deeply nested JSON value");
            }
            switch (token) {
                case "{": return readObject(depth);
                case "[": return readArray(depth);
                case "}":
                case "]":
                case ":":
                case ",": throw error("expected JSON value");
                default:
                    String scalar = token;
                    next();
                    return scalar.charAt(0) == '"' ? decode(scalar)
                            : scalar.equals("null") ? null : new Scalar(scalar);
            }
        }

        private static final class Scalar {
            private final String text;

            Scalar(String text) {
                this.text = text;
            }

            @Override
            public String toString() {
                return "Scalar[text=" + text + "]";
            }
        }

        private Map<String, Object> readObject(int depth) {
            next();
            Map<String, Object> result = new LinkedHashMap<>();
            if (!take("}")) {
                do {
                    if (token == null || token.charAt(0) != '"') {
                        throw error("expected object key");
                    }
                    String key = decode(token);
                    if (result.containsKey(key)) {
                        throw error("duplicate object key: " + key);
                    }
                    next();
                    expect(":");
                    result.put(key, value(depth + 1));
                } while (take(","));
                expect("}");
            }
            return result;
        }

        private List<Object> readArray(int depth) {
            next();
            List<Object> result = new ArrayList<>();
            if (!take("]")) {
                do {
                    result.add(value(depth + 1));
                } while (take(","));
                expect("]");
            }
            return result;
        }

        private void next() {
            while (offset < text.length() && " \t\r\n".indexOf(text.charAt(offset)) >= 0) {
                offset++;
            }
            if (offset == text.length()) {
                token = null;
            } else if (tokens.region(offset, text.length()).lookingAt()) {
                token = tokens.group(1);
                offset = tokens.end();
            } else {
                throw error("invalid JSON token");
            }
        }

        private boolean take(String expected) {
            if (!expected.equals(token)) {
                return false;
            }
            next();
            return true;
        }

        private void expect(String expected) {
            if (!take(expected)) {
                throw error("expected '" + expected + "'");
            }
        }

        private IllegalArgumentException error(String detail) {
            return new IllegalArgumentException(detail + " near character " + (offset + 1));
        }

        private static String decode(String quoted) {
            StringBuilder result = new StringBuilder(quoted.length() - 2);
            for (int i = 1; i < quoted.length() - 1; i++) {
                char c = quoted.charAt(i);
                if (c == '\\') {
                    c = quoted.charAt(++i);
                    switch (c) {
                        case 'b': c = '\b'; break;
                        case 'f': c = '\f'; break;
                        case 'n': c = '\n'; break;
                        case 'r': c = '\r'; break;
                        case 't': c = '\t'; break;
                        case 'u':
                            c = (char) Integer.parseInt(quoted.substring(i + 1, i + 5), 16);
                            i += 4;
                            break;
                        default: break; // Quote, slash or backslash.
                    }
                }
                result.append(c);
            }
            return result.toString();
        }
    }
}
