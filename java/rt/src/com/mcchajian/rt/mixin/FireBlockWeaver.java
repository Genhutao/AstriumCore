package com.mcchajian.rt.mixin;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Label;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldNode;
import org.objectweb.asm.tree.InsnList;
import org.objectweb.asm.tree.MethodNode;

/** Inline lowering of fabric-content-registries-v0 10.2.15+4fc5413f3e's FireBlockMixin.
 * Only the verified class file is supported. Neither the registry nor its callers are patched. */
final class FireBlockWeaver implements Opcodes {
    static final String MIXIN = "net.fabricmc.fabric.mixin.content.registry.FireBlockMixin";
    static final String TARGET = "net/minecraft/class_2358";
    static final String BLOCK = "net/minecraft/class_2248";
    static final String HOOKS = "net/fabricmc/fabric/impl/content/registry/FireBlockHooks";
    static final String REGISTRY = "net/fabricmc/fabric/impl/content/registry/FlammableBlockRegistryImpl";
    static final String ENTRY = "net/fabricmc/fabric/api/registry/FlammableBlockRegistry$Entry";
    private static final String STATE = "net/minecraft/class_2680";
    private static final String CHANCE = "(L" + STATE + ";)I";
    private static final String VANILLA = "fabric_getVanillaEntry";
    private static final String FIELD = "astrium$fireRegistry";
    private static final String ODDS = Type.getInternalName(FireBlockOdds.class);
    private static final String DIGEST = "60d1a6ee464495dc96cccfe7127de6d1f48108231bf4aeb147f86f705c5b0fff";

    private FireBlockWeaver() {}

    static boolean supports(byte[] bytes) {
        try {
            return DIGEST.equals(HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        }
    }

    private static MethodNode require(ClassNode node, String name, String desc) {
        for (MethodNode method : node.methods) {
            if (method.name.equals(name) && method.desc.equals(desc)
                    && (method.access & (ACC_STATIC | ACC_ABSTRACT | ACC_NATIVE)) == 0) return method;
        }
        throw new MixinException("FireBlockMixin: missing instance method " + node.name + '.' + name + desc);
    }

    // JNI returns a fresh wrapper from Block.defaultBlockState(). Retain its actual receiver
    // in StateHolder.owner, especially for mod blocks without vanilla blockIndex assignments.
    static byte[] retainStateOwner(byte[] bytes) {
        ClassNode node = new ClassNode();
        new ClassReader(bytes).accept(node, 0);
        MethodNode get = require(node, "method_9564", "()L" + STATE + ";");
        int wrappers = 0;
        for (var insn : get.instructions.toArray()) {
            if (insn instanceof org.objectweb.asm.tree.MethodInsnNode call && call.owner.equals(STATE)
                    && call.name.equals("shadowOf") && call.desc.equals("(J)L" + STATE + ";")) {
                MethodNode bind = new MethodNode();
                bind.visitInsn(DUP);
                bind.visitVarInsn(ALOAD, 0);
                bind.visitFieldInsn(PUTFIELD, STATE, "field_24739", "Ljava/lang/Object;");
                get.instructions.insert(insn, bind.instructions);
                wrappers++;
            }
        }
        if (wrappers == 0) {
            // 第 133 轮：defaultBlockState 改走 java_native ShadowBlockItems.defaultState
            // （内部 definition/initialize 已写 owner、values 与真实 stateId），不再经过
            // C++ shadowOf(J) 包装；该形态无需 retainStateOwner 注入，直接放行。
            boolean replaced = false;
            for (var insn : get.instructions.toArray()) {
                if (insn instanceof org.objectweb.asm.tree.MethodInsnNode call
                        && "net/minecraft/ShadowBlockItems".equals(call.owner)
                        && "defaultState".equals(call.name)) {
                    replaced = true;
                }
            }
            if (replaced) {
                return bytes;
            }
        }
        if (wrappers != 1) throw new MixinException("unexpected Block.defaultBlockState shadow body");
        ClassWriter out = new ClassWriter(ClassWriter.COMPUTE_MAXS);
        node.accept(out);
        return out.toByteArray();
    }

    static void apply(ClassNode fire) {
        if (!TARGET.equals(fire.name) || !"net/minecraft/class_4770".equals(fire.superName)
                || fire.interfaces.contains(HOOKS) || fire.fields.stream().anyMatch(f -> FIELD.equals(f.name))
                || fire.methods.stream().anyMatch(m -> VANILLA.equals(m.name))) {
            throw new MixinException("FireBlockMixin: unexpected or already woven target " + fire.name);
        }
        fire.interfaces.add(HOOKS);
        fire.fields.add(new FieldNode(ACC_PRIVATE | ACC_FINAL, FIELD, "L" + REGISTRY + ";", null, null));
        require(fire, "<init>", "(Lnet/minecraft/class_4970$class_2251;)V");
        require(fire, "<init>", "()V"); // used to seed Blocks.FIRE
        for (MethodNode method : fire.methods) {
            if (method.name.equals("<init>")) afterConstruct(method);
        }
        chance(require(fire, "method_10191", CHANCE), true);
        chance(require(fire, "method_10190", CHANCE), false);
        MethodVisitor hook = fire.visitMethod(ACC_PUBLIC, VANILLA, "(L" + STATE + ";)L" + ENTRY + ";", null, null);
        hook.visitTypeInsn(NEW, ENTRY);
        hook.visitInsn(DUP);
        for (String name : new String[]{"method_10191", "method_10190"}) {
            hook.visitVarInsn(ALOAD, 0);
            hook.visitVarInsn(ALOAD, 1);
            hook.visitMethodInsn(INVOKEVIRTUAL, TARGET, name, CHANCE, false);
        }
        hook.visitMethodInsn(INVOKESPECIAL, ENTRY, "<init>", "(II)V", false);
        hook.visitInsn(ARETURN);
        hook.visitEnd();
    }

    private static void afterConstruct(MethodNode ctor) {
        boolean found = false;
        for (var ret : ctor.instructions.toArray()) {
            if (ret.getOpcode() != RETURN) continue;
            MethodNode hook = new MethodNode();
            hook.visitVarInsn(ALOAD, 0);
            hook.visitVarInsn(ALOAD, 0);
            hook.visitMethodInsn(INVOKESTATIC, REGISTRY, "getInstance", "(L" + BLOCK + ";)L" + REGISTRY + ";", false);
            hook.visitFieldInsn(PUTFIELD, TARGET, FIELD, "L" + REGISTRY + ";");
            ctor.instructions.insertBefore(ret, hook.instructions);
            found = true;
        }
        if (!found) throw new MixinException("FireBlockMixin: constructor has no RETURN " + ctor.desc);
    }

    // Both the vanilla body and the cancellable HEAD check WATERLOGGED. getFabric, not
    // get(), is essential: get() calls back through fabric_getVanillaEntry on a miss.
    private static void chance(MethodNode m, boolean burn) {
        m.instructions = new InsnList();
        m.tryCatchBlocks.clear();
        m.localVariables = null;
        m.visitVarInsn(ALOAD, 1);
        m.visitMethodInsn(INVOKEVIRTUAL, STATE, "shadowStateId", "()I", false);
        m.visitVarInsn(ISTORE, 2);
        m.visitVarInsn(ALOAD, 0);
        m.visitVarInsn(ALOAD, 1);
        m.visitFieldInsn(GETFIELD, STATE, "field_24739", "Ljava/lang/Object;");
        m.visitVarInsn(ILOAD, 2);
        m.visitMethodInsn(INVOKESTATIC, ODDS, "block", "(Ljava/lang/Object;Ljava/lang/Object;I)Ljava/lang/Object;", false);
        m.visitTypeInsn(CHECKCAST, BLOCK);
        m.visitVarInsn(ASTORE, 3);
        m.visitVarInsn(ALOAD, 0);
        m.visitFieldInsn(GETFIELD, TARGET, FIELD, "L" + REGISTRY + ";");
        m.visitVarInsn(ALOAD, 3);
        m.visitMethodInsn(INVOKEVIRTUAL, REGISTRY, "getFabric", "(L" + BLOCK + ";)L" + ENTRY + ";", false);
        m.visitVarInsn(ASTORE, 4);
        m.visitVarInsn(ALOAD, 0);
        m.visitVarInsn(ALOAD, 3);
        m.visitVarInsn(ILOAD, 2);
        m.visitMethodInsn(INVOKESTATIC, ODDS, "waterlogged", "(Ljava/lang/Object;Ljava/lang/Object;I)Z", false);
        Label dry = new Label(), miss = new Label();
        m.visitJumpInsn(IFEQ, dry);
        m.visitInsn(ICONST_0);
        m.visitInsn(IRETURN);
        m.visitLabel(dry);
        m.visitVarInsn(ALOAD, 4);
        m.visitJumpInsn(IFNULL, miss);
        m.visitVarInsn(ALOAD, 4);
        m.visitMethodInsn(INVOKEVIRTUAL, ENTRY, burn ? "getBurnChance" : "getSpreadChance", "()I", false);
        m.visitInsn(IRETURN);
        m.visitLabel(miss);
        m.visitVarInsn(ALOAD, 0);
        m.visitVarInsn(ALOAD, 3);
        m.visitVarInsn(ILOAD, 2);
        m.visitInsn(burn ? ICONST_1 : ICONST_0);
        m.visitMethodInsn(INVOKESTATIC, ODDS, "vanilla", "(Ljava/lang/Object;Ljava/lang/Object;IZ)I", false);
        m.visitInsn(IRETURN);
    }
}
