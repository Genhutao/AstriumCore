package com.mcchajian.rt.mixin;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldNode;
import org.objectweb.asm.tree.MethodNode;

/**
 * 真实 Fabric <b>Access Widener</b> / <b>Class Tweaker</b> 支持。
 *
 * <p>真实 Fabric 模组在 {@code fabric.mod.json} 的 {@code accessWidener} 里声明一个
 * {@code .accesswidener} / {@code .ct} 文件（格式 {@code accessWidener v1|v2 <ns>} 或
 * {@code classTweaker v1|v2 <ns>}）。本运行时是影子类树，没有 JVM Instrumentation；访问放宽可以
 * 在 {@link ShadowClassLoader#findClass} 定义类之前重写类/字段/方法的 access 标志实现：</p>
 * <ul>
 *   <li>{@code accessible class} → 类设为 public；{@code extendable class} → 去掉 final；</li>
 *   <li>{@code accessible field/method} → 设为 public；{@code mutable field} → 去掉 final；</li>
 *   <li>{@code extendable method} → 去掉 final。</li>
 * </ul>
 *
 * <p>命名空间：影子树是 {@code named} / {@code intermediary} / {@code srg} 之一；只有与当前树同
 * 命名空间的 AW 才会应用（真实模组多为 intermediary，与本树匹配）。不匹配时明确记录未应用，
 * 不静默忽略。transitive 前缀（{@code transitive-accessible} 等）按同义规则处理；
 * {@code transitive-inject-interface} 超出当前能力，逐条计数并记录。</p>
 *
 * <p>校验：注册时用 {@link ShadowSource} 校验目标类/成员是否存在于影子树（缺类/缺成员计数，
 * 逐条写进日志，不伪造"已应用"）。</p>
 */
public final class AccessWidener {

    private static final class ClassRule {
        boolean accessible;
        boolean extendable;
        final Set<String> injectInterfaces = new LinkedHashSet<String>();
    }

    private static final class MemberRule {
        final String kind; // "field" | "method"
        final String name;
        final String desc;
        boolean accessible;
        boolean mutable;
        boolean extendable;

        MemberRule(String kind, String name, String desc) {
            this.kind = kind;
            this.name = name;
            this.desc = desc;
        }
    }

    private final String source;
    private final String format;
    private final String version;
    private final String namespace;
    private final Map<String, ClassRule> classRules = new LinkedHashMap<String, ClassRule>();
    private final Map<String, List<MemberRule>> memberRules =
            new LinkedHashMap<String, List<MemberRule>>();
    private final List<String> skippedEntries = new ArrayList<String>();
    private int entryCount;

    private AccessWidener(String source, String format, String version, String namespace) {
        this.source = source;
        this.format = format;
        this.version = version;
        this.namespace = namespace;
    }

    /** 同命名空间多个模组 AW 合并到同一个影子 loader（保留全部规则）。 */
    public void merge(final AccessWidener other) {
        if (other == null) {
            return;
        }
        if (!namespace.equals(other.namespace)) {
            throw new MixinException("cannot merge access wideners with different namespaces: "
                    + namespace + " vs " + other.namespace);
        }
        for (Map.Entry<String, ClassRule> e : other.classRules.entrySet()) {
            ClassRule target = classRule(e.getKey());
            target.accessible |= e.getValue().accessible;
            target.extendable |= e.getValue().extendable;
            target.injectInterfaces.addAll(e.getValue().injectInterfaces);
        }
        for (Map.Entry<String, List<MemberRule>> e : other.memberRules.entrySet()) {
            for (MemberRule rule : e.getValue()) {
                MemberRule target = memberRule(e.getKey(), rule.kind, rule.name, rule.desc);
                target.accessible |= rule.accessible;
                target.mutable |= rule.mutable;
                target.extendable |= rule.extendable;
            }
        }
        entryCount += other.entryCount;
        skippedEntries.addAll(other.skippedEntries);
    }

    // ------------------------------------------------------------------ parsing

    /** 从 mod jar 读取并解析一个 AW 文件。 */
    public static AccessWidener parseJar(final Path jar, final String entry, final String source) {
        try (ZipFile zip = new ZipFile(jar.toFile(), StandardCharsets.UTF_8)) {
            ZipEntry zipEntry = zip.getEntry(entry);
            if (zipEntry == null) {
                throw new MixinException("access widener '" + entry + "' not found in " + jar.getFileName());
            }
            byte[] bytes;
            try (InputStream in = zip.getInputStream(zipEntry)) {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                byte[] buf = new byte[4096];
                int n;
                while ((n = in.read(buf)) >= 0) {
                    out.write(buf, 0, n);
                }
                bytes = out.toByteArray();
            }
            return parse(new String(bytes, StandardCharsets.UTF_8), source);
        } catch (IOException e) {
            throw new MixinException("cannot read access widener " + entry + " from "
                    + jar.getFileName() + ": " + e, e);
        }
    }

    /** 解析 AW 文本。 */
    public static AccessWidener parse(final String text, final String source) {
        String[] lines = text.split("\r\n|\r|\n");
        int index = 0;
        while (index < lines.length && lines[index].trim().isEmpty()) {
            index++;
        }
        if (index >= lines.length) {
            throw new MixinException("access widener " + source + " is empty");
        }
        String[] header = stripComment(lines[index]).trim().split("\\s+");
        if (header.length < 3) {
            throw new MixinException("access widener " + source + ": invalid header '"
                    + lines[index].trim() + "' (expected 'accessWidener v2 <namespace>')");
        }
        String format = header[0];
        if (!format.equals("accessWidener") && !format.equals("classTweaker")) {
            throw new MixinException("access widener " + source + ": unsupported format '" + format
                    + "' (expected accessWidener/classTweaker)");
        }
        String version = header[1];
        if (!version.matches("v[123]")) {
            throw new MixinException("access widener " + source + ": unsupported version '" + version
                    + "' (expected v1/v2/v3)");
        }
        String namespace = header[2];
        AccessWidener aw = new AccessWidener(source, format, version, namespace);
        for (int i = index + 1; i < lines.length; i++) {
            String line = stripComment(lines[i]).trim();
            if (line.isEmpty()) {
                continue;
            }
            String[] t = line.split("\\s+");
            String action = t[0];
            boolean transitive = false;
            if (action.startsWith("transitive-")) {
                transitive = true;
                action = action.substring("transitive-".length());
            }
            try {
                if (action.equals("inject-interface")) {
                    // transitive-inject-interface <target> <interface>
                    if (t.length < 3) {
                        throw new MixinException("missing target/interface");
                    }
                    aw.classRule(t[1]).injectInterfaces.add(t[2]);
                    aw.entryCount++;
                    aw.skippedEntries.add(line + "（interface injection 未实现）");
                    continue;
                }
                if (action.equals("extend-enum")) {
                    // transitive-extend-enum <enum> <constant>：向枚举追加常量（改 <clinit>/values，
                    // 超出当前影子类重写能力）→ 记录未实现，不抛错。
                    if (t.length < 3) {
                        throw new MixinException("missing enum/constant");
                    }
                    aw.entryCount++;
                    aw.skippedEntries.add(line + "（enum 扩展未实现）");
                    continue;
                }
                if (t.length < 3) {
                    throw new MixinException("too few columns");
                }
                String kind = t[1];
                if (kind.equals("class")) {
                    ClassRule rule = aw.classRule(t[2]);
                    if (action.equals("accessible")) {
                        rule.accessible = true;
                    } else if (action.equals("extendable")) {
                        rule.extendable = true;
                    } else {
                        throw new MixinException("unsupported class action '" + action + "'");
                    }
                    aw.entryCount++;
                    continue;
                }
                if (!kind.equals("field") && !kind.equals("method")) {
                    throw new MixinException("unsupported target kind '" + kind + "'");
                }
                if (t.length < 5) {
                    throw new MixinException("too few columns for " + kind);
                }
                MemberRule member = aw.memberRule(t[2], kind, t[3], t[4]);
                if (action.equals("accessible")) {
                    member.accessible = true;
                } else if (action.equals("mutable")) {
                    if (!kind.equals("field")) {
                        throw new MixinException("mutable only applies to fields");
                    }
                    member.mutable = true;
                } else if (action.equals("extendable")) {
                    if (!kind.equals("method")) {
                        throw new MixinException("extendable only applies to classes/methods");
                    }
                    member.extendable = true;
                } else {
                    throw new MixinException("unsupported action '" + action + "'");
                }
                aw.entryCount++;
            } catch (MixinException e) {
                throw new MixinException("access widener " + source + " line " + (i + 1)
                        + " ('" + line + "'): " + e.getMessage(), e);
            }
        }
        return aw;
    }

    private static String stripComment(final String line) {
        int hash = line.indexOf('#');
        return hash < 0 ? line : line.substring(0, hash);
    }

    private ClassRule classRule(final String internal) {
        ClassRule rule = classRules.get(internal);
        if (rule == null) {
            rule = new ClassRule();
            classRules.put(internal, rule);
        }
        return rule;
    }

    private MemberRule memberRule(final String owner, final String kind, final String name,
                                  final String desc) {
        List<MemberRule> rules = memberRules.get(owner);
        if (rules == null) {
            rules = new ArrayList<MemberRule>();
            memberRules.put(owner, rules);
        }
        for (MemberRule rule : rules) {
            if (rule.kind.equals(kind) && rule.name.equals(name) && rule.desc.equals(desc)) {
                return rule;
            }
        }
        MemberRule rule = new MemberRule(kind, name, desc);
        rules.add(rule);
        return rule;
    }

    // ------------------------------------------------------------------ queries / validation

    public String source() {
        return source;
    }

    public String namespace() {
        return namespace;
    }

    public int entryCount() {
        return entryCount;
    }

    public Set<String> classNames() {
        return classRules.keySet();
    }

    public List<String> skippedEntries() {
        return skippedEntries;
    }

    public boolean hasRulesFor(final String internal) {
        return classRules.containsKey(internal) || memberRules.containsKey(internal);
    }

    /** 校验结果（注册时对影子树做真实存在性检查）。 */
    public static final class Validation {
        public int classesChecked;
        public int membersChecked;
        public final List<String> missingClasses = new ArrayList<String>();
        public final List<String> missingMembers = new ArrayList<String>();
    }

    /**
     * 用影子树校验每条规则：类是否存在、字段/方法是否存在。缺失不算致命（影子树是部分生成，
     * 由调用方记录并继续），但绝不假装已应用。
     */
    public Validation validate(final ShadowSource source) {
        Validation result = new Validation();
        Set<String> allOwners = new LinkedHashSet<String>();
        allOwners.addAll(classRules.keySet());
        allOwners.addAll(memberRules.keySet());
        for (String owner : allOwners) {
            byte[] bytes = source.readClass(owner);
            if (bytes == null) {
                result.missingClasses.add(owner.replace('/', '.'));
                continue;
            }
            result.classesChecked++;
            List<MemberRule> rules = memberRules.get(owner);
            if (rules == null || rules.isEmpty()) {
                continue;
            }
            ClassNode node = new ClassNode();
            new ClassReader(bytes).accept(node, ClassReader.SKIP_CODE | ClassReader.SKIP_DEBUG
                    | ClassReader.SKIP_FRAMES);
            for (MemberRule rule : rules) {
                result.membersChecked++;
                boolean found = false;
                if (rule.kind.equals("field")) {
                    for (FieldNode field : node.fields) {
                        if (field.name.equals(rule.name) && field.desc.equals(rule.desc)) {
                            found = true;
                            break;
                        }
                    }
                } else {
                    for (MethodNode method : node.methods) {
                        if (method.name.equals(rule.name) && method.desc.equals(rule.desc)) {
                            found = true;
                            break;
                        }
                    }
                }
                if (!found) {
                    result.missingMembers.add(owner.replace('/', '.') + "#" + rule.name + rule.desc);
                }
            }
        }
        return result;
    }

    // ------------------------------------------------------------------ application

    /**
     * 对即将定义的影子类字节应用访问放宽；无规则时原样返回。
     */
    public byte[] widen(final String internal, final byte[] bytes) {
        final ClassRule classRule = classRules.get(internal);
        final List<MemberRule> members = memberRules.get(internal);
        if ((classRule == null || (!classRule.accessible && !classRule.extendable))
                && (members == null || members.isEmpty())) {
            return bytes;
        }
        ClassNode node = new ClassNode();
        new ClassReader(bytes).accept(node, 0);
        boolean changed = false;
        if (classRule != null) {
            if (classRule.accessible) {
                int access = node.access & ~(Opcodes.ACC_PRIVATE | Opcodes.ACC_PROTECTED);
                access |= Opcodes.ACC_PUBLIC;
                changed |= access != node.access;
                node.access = access;
            }
            if (classRule.extendable) {
                changed |= (node.access & Opcodes.ACC_FINAL) != 0;
                node.access &= ~Opcodes.ACC_FINAL;
            }
        }
        if (members != null) {
            for (MemberRule rule : members) {
                if (rule.kind.equals("field")) {
                    for (FieldNode field : node.fields) {
                        if (!field.name.equals(rule.name) || !field.desc.equals(rule.desc)) {
                            continue;
                        }
                        if (rule.accessible) {
                            int access = field.access & ~(Opcodes.ACC_PRIVATE | Opcodes.ACC_PROTECTED);
                            access |= Opcodes.ACC_PUBLIC;
                            changed |= access != field.access;
                            field.access = access;
                        }
                        if (rule.mutable) {
                            changed |= (field.access & Opcodes.ACC_FINAL) != 0;
                            field.access &= ~Opcodes.ACC_FINAL;
                        }
                    }
                } else {
                    for (MethodNode method : node.methods) {
                        if (!method.name.equals(rule.name) || !method.desc.equals(rule.desc)) {
                            continue;
                        }
                        if (rule.accessible) {
                            int access = method.access & ~(Opcodes.ACC_PRIVATE | Opcodes.ACC_PROTECTED);
                            access |= Opcodes.ACC_PUBLIC;
                            changed |= access != method.access;
                            method.access = access;
                        }
                        if (rule.extendable) {
                            changed |= (method.access & Opcodes.ACC_FINAL) != 0;
                            method.access &= ~Opcodes.ACC_FINAL;
                        }
                    }
                }
            }
        }
        if (!changed) {
            return bytes;
        }
        ClassWriter writer = new ClassWriter(0);
        node.accept(writer);
        return writer.toByteArray();
    }

    @Override
    public String toString() {
        return "AccessWidener[" + source + ", " + format + " " + version + " " + namespace
                + ", entries=" + entryCount + ", classes=" + classRules.size()
                + ", memberOwners=" + memberRules.size() + "]";
    }
}
