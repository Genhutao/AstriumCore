package com.mcchajian.rt.mixin;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.*;

/** Append literal MobCategory declarations before javac publishes $VALUES and the name codec.
 * Never execute a mixin initializer in the target or modify the running VM's enum cache. */
final class SpawnGroupWeaver implements Opcodes {
    private static final String TARGET = "net/minecraft/class_1311";
    private static final String TYPE = "L" + TARGET + ";";
    private static final String CTOR = "(Ljava/lang/String;ILjava/lang/String;IZZI)V";

    private SpawnGroupWeaver() {}

    static boolean candidate(MixinInfo info, byte[] source) {
        return info.tolerant() && info.targets().equals(List.of(TARGET)) && info.shadows().size() == 1
                && info.shadows().get(0).name().equals("<init>") && info.shadows().get(0).desc().equals(CTOR)
                && info.injects().isEmpty() && info.modifyVariables().isEmpty() && info.accessors().isEmpty()
                && (new ClassReader(source).getAccess() & ACC_ENUM) != 0;
    }

    private record Entry(String field, String name, int cap, int friendly, int persistent, int distance) {}

    private static MixinException unsupported(String part) {
        return new MixinException("unsupported MobCategory enum extension: " + part);
    }

    private static int literal(AbstractInsnNode op) {
        if (op.getOpcode() >= ICONST_M1 && op.getOpcode() <= ICONST_5) return op.getOpcode() - ICONST_0;
        if (op instanceof IntInsnNode n && (n.getOpcode() == BIPUSH || n.getOpcode() == SIPUSH)) return n.operand;
        if (op instanceof LdcInsnNode c && c.cst instanceof Integer i) return i;
        throw unsupported("non-literal argument");
    }

    private static MethodNode method(ClassNode c, String name, String desc) {
        for (var m : c.methods) if (m.name.equals(name) && m.desc.equals(desc)) return m;
        throw unsupported("missing " + name + desc);
    }

    private static List<Entry> read(ClassNode source) {
        var fields = source.fields.stream().filter(f -> (f.access & ACC_ENUM) != 0).toList();
        String type = "L" + source.name + ";";
        method(source, "<init>", CTOR);
        var init = method(source, "<clinit>", "()V");
        var ops = new ArrayList<AbstractInsnNode>();
        for (var insn : init.instructions) if (insn.getOpcode() >= 0) ops.add(insn);
        // javac: NEW DUP name ordinal key cap friendly persistent distance <init> PUTSTATIC.
        // Do not silently discard extra calls, branches, computed caps or anonymous classes.
        int tail = fields.size() * 11;
        if (fields.isEmpty() || !init.tryCatchBlocks.isEmpty() || ops.size() != tail + 3
                || !(ops.get(tail) instanceof MethodInsnNode values) || values.getOpcode() != INVOKESTATIC
                || !values.owner.equals(source.name) || !values.name.equals("$values") || !values.desc.equals("()[" + type)
                || !(ops.get(tail + 1) instanceof FieldInsnNode array) || array.getOpcode() != PUTSTATIC
                || !array.owner.equals(source.name) || !array.name.equals("$VALUES") || !array.desc.equals("[" + type)
                || ops.get(tail + 2).getOpcode() != RETURN) throw unsupported("non-literal initializer");
        var entries = new ArrayList<Entry>();
        for (var f : fields) {
            int i = entries.size() * 11;
            if (!f.desc.equals(type) || !(ops.get(i) instanceof TypeInsnNode start) || start.getOpcode() != NEW
                    || !start.desc.equals(source.name) || ops.get(i + 1).getOpcode() != DUP
                    || !(ops.get(i + 2) instanceof LdcInsnNode field) || !f.name.equals(field.cst)
                    || literal(ops.get(i + 3)) != entries.size() || !(ops.get(i + 4) instanceof LdcInsnNode key)
                    || !(key.cst instanceof String name) || !(ops.get(i + 9) instanceof MethodInsnNode ctor)
                    || ctor.getOpcode() != INVOKESPECIAL || !ctor.owner.equals(source.name)
                    || !ctor.name.equals("<init>") || !ctor.desc.equals(CTOR)
                    || !(ops.get(i + 10) instanceof FieldInsnNode put) || put.getOpcode() != PUTSTATIC
                    || !put.owner.equals(source.name) || !put.desc.equals(type) || !put.name.equals(f.name)) {
                throw unsupported("unexpected declaration " + f.name);
            }
            int friendly = literal(ops.get(i + 6)), persistent = literal(ops.get(i + 7));
            if (((friendly | persistent) & ~1) != 0) throw unsupported("invalid flags");
            entries.add(new Entry(f.name, name, literal(ops.get(i + 5)), friendly, persistent, literal(ops.get(i + 8))));
        }
        return entries;
    }

    static void apply(ClassNode target, byte[] bytes) {
        if (!TARGET.equals(target.name) || (target.access & ACC_ENUM) == 0) throw unsupported("not a spawn group");
        ClassNode source = new ClassNode();
        new ClassReader(bytes).accept(source, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
        var entries = read(source);
        method(target, "<init>", CTOR);
        var clinit = method(target, "<clinit>", "()V");
        AbstractInsnNode publish = null;
        for (var op : clinit.instructions) {
            if (op instanceof FieldInsnNode f && f.getOpcode() == PUTSTATIC && TARGET.equals(f.owner)
                    && f.name.equals("$VALUES") && f.desc.equals("[" + TYPE)) {
                if (publish != null) throw unsupported("ambiguous values array");
                publish = op;
            }
        }
        if (publish == null) throw unsupported("missing values array");
        var fields = new HashSet<String>();
        int ordinal = 0;
        for (var f : target.fields) {
            fields.add(f.name);
            if ((f.access & ACC_ENUM) != 0) ++ordinal;
        }
        // The vanilla array is on the stack. Grow it once, without touching earlier ordinal values.
        var code = new InsnList();
        code.add(new LdcInsnNode(ordinal + entries.size()));
        code.add(new MethodInsnNode(INVOKESTATIC, "java/util/Arrays", "copyOf", "([Ljava/lang/Object;I)[Ljava/lang/Object;", false));
        code.add(new TypeInsnNode(CHECKCAST, "[" + TYPE));
        for (Entry entry : entries) {
            if (!fields.add(entry.field())) throw unsupported("duplicate enum name " + entry.field());
            code.add(new InsnNode(DUP));
            code.add(new LdcInsnNode(ordinal));
            code.add(new TypeInsnNode(NEW, TARGET));
            code.add(new InsnNode(DUP));
            code.add(new LdcInsnNode(entry.field()));
            code.add(new LdcInsnNode(ordinal++));
            code.add(new LdcInsnNode(entry.name()));
            code.add(new LdcInsnNode(entry.cap()));
            code.add(new LdcInsnNode(entry.friendly()));
            code.add(new LdcInsnNode(entry.persistent()));
            code.add(new LdcInsnNode(entry.distance()));
            code.add(new MethodInsnNode(INVOKESPECIAL, TARGET, "<init>", CTOR, false));
            code.add(new InsnNode(DUP));
            code.add(new FieldInsnNode(PUTSTATIC, TARGET, entry.field(), TYPE));
            code.add(new InsnNode(AASTORE));
        }
        // Only mutate the target after all unsupported cases have been rejected.
        for (Entry entry : entries) {
            target.fields.add(new FieldNode(ACC_PUBLIC | ACC_STATIC | ACC_FINAL | ACC_ENUM, entry.field(), TYPE, null, null));
        }
        clinit.instructions.insertBefore(publish, code);
    }
}
