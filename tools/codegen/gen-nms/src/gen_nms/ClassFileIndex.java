package gen_nms;

import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Minimal, dependency-free class-file reader used to recover the facts that neither the
 * ProGuard nor the Tiny v2 mapping file contains:
 *
 * <ul>
 *   <li>class kind (interface / enum) and access flags</li>
 *   <li>superclass and implemented interfaces (Mixin inheritance fidelity)</li>
 *   <li>static / abstract / native flags for methods and fields</li>
 *   <li>{@code @Deprecated} (JVMS {@code Deprecated} attribute)</li>
 * </ul>
 *
 * <p>Works on the locally available Mojang-named server jar
 * ({@code _testserver/versions/1.21.11/paper-1.21.11.jar}).  No ASM / no external dependency,
 * only {@code java.util.zip} + a constant-pool skipper.</p>
 */
public final class ClassFileIndex {

    public static final int ACC_PUBLIC = 0x0001;
    public static final int ACC_PRIVATE = 0x0002;
    public static final int ACC_PROTECTED = 0x0004;
    public static final int ACC_STATIC = 0x0008;
    public static final int ACC_FINAL = 0x0010;
    public static final int ACC_INTERFACE = 0x0200;
    public static final int ACC_ABSTRACT = 0x0400;
    public static final int ACC_NATIVE = 0x0100;
    public static final int ACC_ENUM = 0x4000;
    public static final int ACC_SYNTHETIC = 0x1000;
    public static final int ACC_BRIDGE = 0x0040;

    public static final class Info {
        public int access;
        public String superName; // slash form, null for java/lang/Object
        public final List<String> interfaces = new ArrayList<String>();
        public final Map<String, Integer> methodFlags = new LinkedHashMap<String, Integer>();
        public final Map<String, Integer> fieldFlags = new LinkedHashMap<String, Integer>();
        /** field name -> JVM descriptor (exact type, recovered from the class file). */
        public final Map<String, String> fieldDescs = new LinkedHashMap<String, String>();
        public final Map<String, Integer> constructors = new LinkedHashMap<String, Integer>();
        /** Class-level generic type parameter names, in declaration order (e.g. [T] for Registry<T>). */
        public final List<String> typeParameters = new ArrayList<String>();
        public boolean deprecated;

        public boolean isInterface() {
            return (access & ACC_INTERFACE) != 0;
        }

        public boolean isEnum() {
            return (access & ACC_ENUM) != 0;
        }
    }

    private static final class Cp {
        String[] utf8;
        /** class_info entries: index -> constant pool index of the Utf8 class name. */
        int[] classRef;
    }

    private final Map<String, Info> byBinaryName = new HashMap<String, Info>();
    public final Map<String, Integer> methods = new HashMap<String, Integer>();
    public final Map<String, Integer> fields = new HashMap<String, Integer>();
    public final Map<String, String> fieldDescriptors = new HashMap<String, String>();
    public int parsedClasses;
    public int failedClasses;

    private ClassFileIndex() {
    }

    public static ClassFileIndex read(Path jar) throws IOException {
        ClassFileIndex index = new ClassFileIndex();
        ZipFile zip = new ZipFile(jar.toFile());
        try {
            Enumeration<? extends ZipEntry> en = zip.entries();
            while (en.hasMoreElements()) {
                ZipEntry e = en.nextElement();
                String name = e.getName();
                if (!name.endsWith(".class")) {
                    continue;
                }
                InputStream in = zip.getInputStream(e);
                try {
                    Info info = index.parseClass(in);
                    if (info != null) {
                        String binary = name.substring(0, name.length() - ".class".length()).replace('/', '.');
                        index.byBinaryName.put(binary, info);
                        index.parsedClasses++;
                        for (Map.Entry<String, Integer> m : info.methodFlags.entrySet()) {
                            index.methods.put(binary + "#" + m.getKey(), m.getValue());
                        }
                        for (Map.Entry<String, Integer> f : info.fieldFlags.entrySet()) {
                            index.fields.put(binary + "#" + f.getKey(), f.getValue());
                        }
                        for (Map.Entry<String, String> f : info.fieldDescs.entrySet()) {
                            index.fieldDescriptors.put(binary + "#" + f.getKey(), f.getValue());
                        }
                    }
                } catch (RuntimeException ex) {
                    index.failedClasses++;
                } finally {
                    in.close();
                }
            }
        } finally {
            zip.close();
        }
        return index;
    }

    public Info get(String binaryName) {
        return byBinaryName.get(binaryName);
    }

    public Integer methodFlags(String binaryName, String methodName, String descriptor) {
        return methods.get(binaryName + "#" + methodName + descriptor);
    }

    public Integer fieldFlags(String binaryName, String fieldName) {
        return fields.get(binaryName + "#" + fieldName);
    }

    /** Exact JVM descriptor of a field, or null when the class/field is unknown. */
    public String fieldDescriptor(String binaryName, String fieldName) {
        return fieldDescriptors.get(binaryName + "#" + fieldName);
    }

    private static int u1(DataInputStream in) throws IOException {
        return in.readUnsignedByte();
    }

    private static int u2(DataInputStream in) throws IOException {
        return in.readUnsignedShort();
    }

    private static int u4(DataInputStream in) throws IOException {
        return in.readInt();
    }

    private Info parseClass(InputStream raw) throws IOException {
        DataInputStream in = new DataInputStream(new ByteArrayInputStream(readAll(raw)));
        if (u4(in) != 0xCAFEBABE) {
            return null;
        }
        u2(in); // minor
        u2(in); // major
        int cpCount = u2(in);
        Cp cp = new Cp();
        cp.utf8 = new String[cpCount];
        cp.classRef = new int[cpCount];
        for (int i = 1; i < cpCount; i++) {
            int tag = u1(in);
            switch (tag) {
                case 1: {
                    int len = u2(in);
                    byte[] b = new byte[len];
                    in.readFully(b);
                    cp.utf8[i] = new String(b, java.nio.charset.StandardCharsets.UTF_8);
                    break;
                }
                case 3:
                case 4:
                    in.skipBytes(4);
                    break;
                case 5:
                case 6:
                    in.skipBytes(8);
                    i++;
                    break;
                case 7:
                    cp.classRef[i] = u2(in);
                    break;
                case 8:
                case 16:
                case 19:
                case 20:
                    in.skipBytes(2);
                    break;
                case 9:
                case 10:
                case 11:
                case 12:
                case 17:
                case 18:
                    in.skipBytes(4);
                    break;
                case 15:
                    in.skipBytes(3);
                    break;
                default:
                    throw new IOException("bad constant pool tag " + tag);
            }
        }
        Info info = new Info();
        info.access = u2(in);
        int thisClass = u2(in);
        int superClass = u2(in);
        if (superClass != 0) {
            info.superName = classNameAt(cp, superClass);
        }
        int interfaceCount = u2(in);
        for (int i = 0; i < interfaceCount; i++) {
            info.interfaces.add(classNameAt(cp, u2(in)));
        }
        int fieldCount = u2(in);
        for (int i = 0; i < fieldCount; i++) {
            int access = u2(in);
            String name = cp.utf8[u2(in)];
            String desc = cp.utf8[u2(in)];
            boolean dep = skipAttributes(in, cp);
            // keep synthetic fields too: a TSRG field line always names a field that really exists,
            // and we need its exact descriptor even when the compiler generated it
            info.fieldFlags.put(name, access);
            info.fieldDescs.put(name, desc);
            if (dep && info.fieldFlags.containsKey(name)) {
                // deprecated marker per field would need a richer map; class/method level is enough for M-A
            }
        }
        int methodCount = u2(in);
        for (int i = 0; i < methodCount; i++) {
            int access = u2(in);
            String name = cp.utf8[u2(in)];
            String desc = cp.utf8[u2(in)];
            boolean dep = skipAttributes(in, cp);
            if (name.equals("<init>") || name.equals("<clinit>")) {
                info.constructors.put(desc, access);
                continue;
            }
            // keep ALL methods (incl. synthetic/bridge): the generator uses these flags to
            // drop compiler-generated bridge entries that the TSRG/official mapping still lists
            info.methodFlags.put(name + desc, access);
        }
        boolean classDep = skipAttributes(in, cp, info.typeParameters);
        info.deprecated = classDep;
        return info;
    }

    /**
     * Extracts the top-level type parameter names from a class Signature attribute.
     *
     * <p>Grammar: {@code < TypeParameter+ > SuperclassSignature InterfaceSignature*}, where a type
     * parameter is {@code Identifier ClassBound InterfaceBound*} and each bound starts with ':'.
     * Colons only act as bound separators at the top level of the parameter list, so a single
     * depth-tracking pass suffices: whenever a ':' appears at depth 1, the identifier immediately
     * before it is a parameter name. Nested {@code <...>} (generic bounds) increases the depth and
     * is skipped.</p>
     */
    static List<String> parseTypeParameterNames(final String signature) {
        final List<String> names = new ArrayList<String>();
        if (signature == null || signature.isEmpty() || signature.charAt(0) != '<') {
            return names;
        }
        int depth = 0;
        int i = 0;
        final int n = signature.length();
        while (i < n) {
            final char ch = signature.charAt(i);
            if (ch == '<') {
                depth++;
            } else if (ch == '>') {
                depth--;
                if (depth == 0) {
                    break;
                }
            } else if (ch == ':' && depth == 1) {
                int start = i - 1;
                while (start >= 0 && Character.isJavaIdentifierPart(signature.charAt(start))) {
                    start--;
                }
                final String name = signature.substring(start + 1, i);
                if (!name.isEmpty() && !names.contains(name)) {
                    names.add(name);
                }
            }
            i++;
        }
        return names;
    }

    private static String classNameAt(Cp cp, int classIndex) {
        int utf8Index = cp.classRef[classIndex];
        return cp.utf8[utf8Index];
    }

    private static byte[] readAll(InputStream in) throws IOException {
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) {
            out.write(buf, 0, n);
        }
        return out.toByteArray();
    }

    /** Skip an attributes table, returning whether a {@code Deprecated} attribute was present. */
    private static boolean skipAttributes(DataInputStream in, Cp cp) throws IOException {
        return skipAttributes(in, cp, null);
    }

    /**
     * Skip an attributes table, returning whether a {@code Deprecated} attribute was present.
     * When {@code typeParametersOut} is non-null (class-level table), a {@code Signature}
     * attribute's type parameter names are appended to it.
     */
    private static boolean skipAttributes(DataInputStream in, Cp cp,
                                          List<String> typeParametersOut) throws IOException {
        boolean deprecated = false;
        int count = u2(in);
        for (int i = 0; i < count; i++) {
            String name = cp.utf8[u2(in)];
            int len = u4(in);
            if ("Deprecated".equals(name)) {
                deprecated = true;
            }
            if (typeParametersOut != null && "Signature".equals(name) && len == 2) {
                final int sigIndex = u2(in);
                typeParametersOut.addAll(parseTypeParameterNames(cp.utf8[sigIndex]));
                continue;
            }
            in.skipBytes(len);
        }
        return deprecated;
    }
}
