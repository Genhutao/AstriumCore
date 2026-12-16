package com.mcchajian.rt.mixin;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.InsnList;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.VarInsnNode;

/** Lower the pinned Fabric object-builder's two static callbacks, without loading a second Fabric API. */
final class TrackedDataWeaver {
    static final String MIXIN = "net.fabricmc.fabric.mixin.object.builder.EntityDataSerializersMixin";
    static final String TARGET = "net/minecraft/class_2943";
    static final String IMPL = "net.fabricmc.fabric.impl.object.builder.FabricTrackedDataRegistryImpl";
    private static final String DIGEST = "beab431e1d42b31b4e8124d83a23aa24fec268f19538428ff65178e1d95e4f90";
    private static final String ARG = "Lnet/minecraft/class_2941;";
    private static final String CI = "Lorg/spongepowered/asm/mixin/injection/callback/CallbackInfo;";

    private TrackedDataWeaver() {}

    static boolean supports(byte[] bytes) {
        try {
            return bytes != null && DIGEST.equals(HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)));
        } catch (NoSuchAlgorithmException e) {
            throw new AssertionError(e);
        }
    }

    static void apply(ClassNode target, byte[] bytes) {
        if (!TARGET.equals(target.name) || !supports(bytes)) throw new MixinException("unverified tracked data mixin");
        ClassNode source = new ClassNode();
        new ClassReader(bytes).accept(source, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
        MethodNode clinit = method(target, "<clinit>", "()V");
        MethodNode register = method(target, "method_12720", "(" + ARG + ")V");
        AbstractInsnNode tail = clinit.instructions.getLast();
        while (tail != null && tail.getOpcode() != Opcodes.RETURN) tail = tail.getPrevious();
        if (tail == null) throw new MixinException("missing entity serializer <clinit> TAIL");
        // 原版表完成后才拍快照。两个回调都未读 CallbackInfo，HEAD 的第 0 槽正好是原参数。
        clinit.instructions.insertBefore(tail, body(method(source, "storeVanillaHandlers", "(" + CI + ")V"), 0));
        register.instructions.insert(body(method(source, "onHeadRegister", "(" + ARG + CI + ")V"), 1));
    }

    private static MethodNode method(ClassNode cls, String name, String desc) {
        for (MethodNode m : cls.methods) {
            if (m.name.equals(name) && m.desc.equals(desc) && (m.access & Opcodes.ACC_STATIC) != 0) return m;
        }
        throw new MixinException("missing static method " + cls.name + "." + name + desc);
    }

    private static InsnList body(MethodNode m, int args) {
        InsnList code = m.instructions;
        AbstractInsnNode last = code.getLast();
        if (last == null || last.getOpcode() != Opcodes.RETURN) throw new MixinException("missing return in " + m.name);
        code.remove(last);
        for (AbstractInsnNode op : code) {
            if (op.getOpcode() == Opcodes.RETURN || (op instanceof VarInsnNode v && v.var >= args)) {
                throw new MixinException("cannot inline " + m.name);
            }
        }
        return code;
    }
}
