package com.mcchajian.rt.mixin;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Deque;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.IincInsnNode;
import org.objectweb.asm.tree.InsnList;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.IntInsnNode;
import org.objectweb.asm.tree.InvokeDynamicInsnNode;
import org.objectweb.asm.tree.JumpInsnNode;
import org.objectweb.asm.tree.LabelNode;
import org.objectweb.asm.tree.LdcInsnNode;
import org.objectweb.asm.tree.LookupSwitchInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.MultiANewArrayInsnNode;
import org.objectweb.asm.tree.TableSwitchInsnNode;
import org.objectweb.asm.tree.TryCatchBlockNode;
import org.objectweb.asm.tree.TypeInsnNode;
import org.objectweb.asm.tree.VarInsnNode;

/**
 * Bytecode validator used after transformation, standing in for
 * {@code org.objectweb.asm.util.CheckClassAdapter.verify}.
 *
 * <p><b>Why not CheckClassAdapter?</b> The ASM build shipped locally consists of
 * {@code asm}, {@code asm-commons} and {@code asm-tree} 9.9.1 only; the {@code asm-util}
 * artifact (which contains {@code CheckClassAdapter}) and {@code asm-analysis} are not
 * present and dependency downloads are unavailable. This class therefore performs the
 * same kind of checks locally:</p>
 * <ol>
 *   <li>a {@link ClassReader} round-trip (constant pool + attribute structural validity),</li>
 *   <li>a category-aware data-flow simulation per method: stack underflow/overflow vs
 *       {@code maxStack}, local index bounds vs {@code maxLocals}, jump/switch/handler
 *       targets inside the method, consistent stack shapes at merge points, and correct
 *       operand stack height at every {@code xRETURN}/{@code ATHROW},</li>
 *   <li>in practice the strongest check is {@link ShadowClassLoader} handing the bytes to
 *       the JVM ({@code defineClass} + link + execute), which runs HotSpot's verifier.</li>
 * </ol>
 *
 * <p>The simulator skips a method (recording a note) if it meets an opcode it does not
 * model (e.g. legacy {@code JSR}/{@code RET}); it never reports a false pass for code it
 * actually simulated.</p>
 */
public final class MixinVerifier {

    private MixinVerifier() {
    }

    /** Summary of one verification run. */
    public static final class VerifyResult {

        private final String label;
        private final int methodsChecked;
        private final int methodsSkipped;
        private final List<String> notes;

        VerifyResult(String label, int methodsChecked, int methodsSkipped, List<String> notes) {
            this.label = label;
            this.methodsChecked = methodsChecked;
            this.methodsSkipped = methodsSkipped;
            this.notes = java.util.Collections.unmodifiableList(new ArrayList<String>(notes));
        }

        public String label() {
            return label;
        }

        public int methodsChecked() {
            return methodsChecked;
        }

        public int methodsSkipped() {
            return methodsSkipped;
        }

        public List<String> notes() {
            return notes;
        }

        public String summary() {
            return "verified " + label + ": " + methodsChecked + " method(s) checked, "
                    + methodsSkipped + " skipped" + (notes.isEmpty() ? "" : " " + notes);
        }
    }

    /** Verifies {@code classBytes}; throws {@link MixinException} on detected invalidity. */
    public static VerifyResult verify(byte[] classBytes, String label) {
        if (classBytes == null || classBytes.length < 10) {
            throw new MixinException("verifier: empty class bytes for " + label);
        }
        ClassNode classNode = new ClassNode();
        try {
            new ClassReader(classBytes).accept(classNode, 0);
        } catch (RuntimeException e) {
            throw new MixinException("verifier: " + label + " is not a structurally valid class: " + e, e);
        }
        if (classNode.name == null || classNode.name.isEmpty()) {
            throw new MixinException("verifier: " + label + " has no class name");
        }
        List<String> notes = new ArrayList<String>();
        int checked = 0;
        int skipped = 0;
        for (MethodNode method : classNode.methods) {
            if (method.instructions == null || method.instructions.size() == 0
                    || (method.access & (Opcodes.ACC_ABSTRACT | Opcodes.ACC_NATIVE)) != 0) {
                continue;
            }
            Simulator simulator = new Simulator(classNode, method);
            if (simulator.run()) {
                checked++;
            } else {
                skipped++;
                notes.add(method.name + method.desc + " skipped: " + simulator.skipReason());
            }
        }
        return new VerifyResult(label, checked, skipped, notes);
    }

    // ------------------------------------------------------------------ simulator

    private static final class Simulator {

        private static final char INT = 'I';
        private static final char LONG = 'J';
        private static final char FLOAT = 'F';
        private static final char DOUBLE = 'D';
        private static final char REF = 'A';

        private final ClassNode owner;
        private final MethodNode method;
        private final Map<AbstractInsnNode, char[]> states = new IdentityHashMap<AbstractInsnNode, char[]>();
        private final Deque<AbstractInsnNode> work = new ArrayDeque<AbstractInsnNode>();
        private final Set<LabelNode> labels = new LinkedHashSet<LabelNode>();
        private String skipReason = "";

        Simulator(ClassNode owner, MethodNode method) {
            this.owner = owner;
            this.method = method;
        }

        String skipReason() {
            return skipReason;
        }

        boolean run() {
            for (AbstractInsnNode insn = method.instructions.getFirst(); insn != null; insn = insn.getNext()) {
                if (insn instanceof LabelNode) {
                    labels.add((LabelNode) insn);
                }
            }
            if (method.tryCatchBlocks != null) {
                for (TryCatchBlockNode block : method.tryCatchBlocks) {
                    if (block.start != null) {
                        labels.add(block.start);
                    }
                    if (block.end != null) {
                        labels.add(block.end);
                    }
                    if (block.handler != null) {
                        labels.add(block.handler);
                    }
                }
            }

            AbstractInsnNode first = method.instructions.getFirst();
            if (first == null) {
                return true;
            }
            seed(first, new char[0]);
            if (method.tryCatchBlocks != null) {
                for (TryCatchBlockNode block : method.tryCatchBlocks) {
                    if (block.handler != null) {
                        enqueue(block.handler, new char[] {REF});
                    }
                }
            }

            while (!work.isEmpty()) {
                AbstractInsnNode insn = work.removeFirst();
                char[] stack = states.get(insn);
                char[] next;
                try {
                    next = execute(insn, stack);
                } catch (SkipMethodException e) {
                    skipReason = e.getMessage();
                    return false;
                } catch (MixinException e) {
                    throw new MixinException("verifier: " + owner.name + "#" + method.name + method.desc
                            + " at instruction " + insn.getOpcode() + ": " + e.getMessage(), e);
                }
                int opcode = insn.getOpcode();
                if (opcode == Opcodes.ATHROW) {
                    // 第 74 轮：javac 对 switch 表达式里的 throw 分支会在异常引用下方保留待用操作数
                    // （先压入接收者/实参，再求值 switch，default 分支 new+athrow，如 bigglobe
                    // StairsBlock_MirrorProperly 的原版 switch 体）。JVM athrow 丢弃整帧操作数栈，
                    // 只要求栈顶是 Throwable 引用；此处 execute 已弹出 REF 并校验非空，剩余值合法。
                    continue;
                }
                if (opcode >= Opcodes.IRETURN && opcode <= Opcodes.RETURN) {
                    if (next.length != 0) {
                        throw new MixinException("verifier: " + owner.name + "#" + method.name + method.desc
                                + ": return/athrow leaves " + next.length + " value(s) on the operand stack");
                    }
                    continue;
                }
                if (opcode == Opcodes.GOTO) {
                    enqueue(((JumpInsnNode) insn).label, next);
                    continue;
                }
                if (insn instanceof TableSwitchInsnNode) {
                    TableSwitchInsnNode node = (TableSwitchInsnNode) insn;
                    enqueue(node.dflt, next);
                    for (LabelNode label : node.labels) {
                        enqueue(label, next);
                    }
                    continue;
                }
                if (insn instanceof LookupSwitchInsnNode) {
                    LookupSwitchInsnNode node = (LookupSwitchInsnNode) insn;
                    enqueue(node.dflt, next);
                    for (LabelNode label : node.labels) {
                        enqueue(label, next);
                    }
                    continue;
                }
                if (insn instanceof JumpInsnNode) {
                    enqueue(((JumpInsnNode) insn).label, next);
                }
                AbstractInsnNode following = insn.getNext();
                if (following == null) {
                    throw new MixinException("verifier: " + owner.name + "#" + method.name + method.desc
                            + ": control flow runs off the end of the method");
                }
                enqueue(following, next);
            }
            return true;
        }

        private void seed(AbstractInsnNode insn, char[] stack) {
            if (insn == null) {
                return;
            }
            states.put(insn, stack);
            work.addFirst(insn);
        }

        private void enqueue(AbstractInsnNode insn, char[] stack) {
            if (insn == null) {
                throw new MixinException("verifier: jump target is null");
            }
            if (insn instanceof LabelNode && !labels.contains((LabelNode) insn)) {
                throw new MixinException("verifier: jump target label is not part of the method");
            }
            char[] existing = states.get(insn);
            if (existing == null) {
                states.put(insn, stack);
                work.addFirst(insn);
                return;
            }
            if (!Arrays.equals(existing, stack)) {
                throw new MixinException("verifier: inconsistent stack at merge point ("
                        + Arrays.toString(existing) + " vs " + Arrays.toString(stack) + ")");
            }
        }

        // -------------------------------------------------------------- opcode model

        private char[] execute(AbstractInsnNode insn, char[] stack) {
            int opcode = insn.getOpcode();
            StackOps ops = new StackOps(stack);
            if (opcode < 0) {
                // Pseudo instruction: LabelNode / LineNumberNode / FrameNode.
                return ops.snapshot();
            }
            switch (opcode) {
                case Opcodes.NOP:
                    break;
                case Opcodes.ACONST_NULL:
                    ops.push(REF);
                    break;
                case Opcodes.ICONST_M1:
                case Opcodes.ICONST_0:
                case Opcodes.ICONST_1:
                case Opcodes.ICONST_2:
                case Opcodes.ICONST_3:
                case Opcodes.ICONST_4:
                case Opcodes.ICONST_5:
                case Opcodes.BIPUSH:
                case Opcodes.SIPUSH:
                    ops.push(INT);
                    break;
                case Opcodes.LCONST_0:
                case Opcodes.LCONST_1:
                    ops.push(LONG);
                    break;
                case Opcodes.FCONST_0:
                case Opcodes.FCONST_1:
                case Opcodes.FCONST_2:
                    ops.push(FLOAT);
                    break;
                case Opcodes.DCONST_0:
                case Opcodes.DCONST_1:
                    ops.push(DOUBLE);
                    break;
                case Opcodes.LDC:
                    ops.push(constantKind(insn));
                    break;
                case Opcodes.ILOAD:
                    checkLocal((VarInsnNode) insn, 1);
                    ops.push(INT);
                    break;
                case Opcodes.LLOAD:
                    checkLocal((VarInsnNode) insn, 2);
                    ops.push(LONG);
                    break;
                case Opcodes.FLOAD:
                    checkLocal((VarInsnNode) insn, 1);
                    ops.push(FLOAT);
                    break;
                case Opcodes.DLOAD:
                    checkLocal((VarInsnNode) insn, 2);
                    ops.push(DOUBLE);
                    break;
                case Opcodes.ALOAD:
                    checkLocal((VarInsnNode) insn, 1);
                    ops.push(REF);
                    break;
                case Opcodes.ISTORE:
                    checkLocal((VarInsnNode) insn, 1);
                    ops.pop(INT);
                    break;
                case Opcodes.LSTORE:
                    checkLocal((VarInsnNode) insn, 2);
                    ops.pop(LONG);
                    break;
                case Opcodes.FSTORE:
                    checkLocal((VarInsnNode) insn, 1);
                    ops.pop(FLOAT);
                    break;
                case Opcodes.DSTORE:
                    checkLocal((VarInsnNode) insn, 2);
                    ops.pop(DOUBLE);
                    break;
                case Opcodes.ASTORE:
                    checkLocal((VarInsnNode) insn, 1);
                    ops.pop(REF);
                    break;
                case Opcodes.IALOAD:
                    ops.pop(INT);
                    ops.pop(REF);
                    ops.push(INT);
                    break;
                case Opcodes.LALOAD:
                    ops.pop(INT);
                    ops.pop(REF);
                    ops.push(LONG);
                    break;
                case Opcodes.FALOAD:
                    ops.pop(INT);
                    ops.pop(REF);
                    ops.push(FLOAT);
                    break;
                case Opcodes.DALOAD:
                    ops.pop(INT);
                    ops.pop(REF);
                    ops.push(DOUBLE);
                    break;
                case Opcodes.AALOAD:
                    ops.pop(INT);
                    ops.pop(REF);
                    ops.push(REF);
                    break;
                case Opcodes.BALOAD:
                case Opcodes.CALOAD:
                case Opcodes.SALOAD:
                    ops.pop(INT);
                    ops.pop(REF);
                    ops.push(INT);
                    break;
                case Opcodes.IASTORE:
                    ops.pop(INT);
                    ops.pop(INT);
                    ops.pop(REF);
                    break;
                case Opcodes.LASTORE:
                    ops.pop(LONG);
                    ops.pop(INT);
                    ops.pop(REF);
                    break;
                case Opcodes.FASTORE:
                    ops.pop(FLOAT);
                    ops.pop(INT);
                    ops.pop(REF);
                    break;
                case Opcodes.DASTORE:
                    ops.pop(DOUBLE);
                    ops.pop(INT);
                    ops.pop(REF);
                    break;
                case Opcodes.AASTORE:
                    ops.pop(REF);
                    ops.pop(INT);
                    ops.pop(REF);
                    break;
                case Opcodes.BASTORE:
                case Opcodes.CASTORE:
                case Opcodes.SASTORE:
                    ops.pop(INT);
                    ops.pop(INT);
                    ops.pop(REF);
                    break;
                case Opcodes.POP:
                    ops.popAny1();
                    break;
                case Opcodes.POP2:
                    ops.popAny2();
                    break;
                case Opcodes.DUP:
                    ops.dup();
                    break;
                case Opcodes.DUP_X1:
                    ops.dupX1();
                    break;
                case Opcodes.DUP_X2:
                    ops.dupX2();
                    break;
                case Opcodes.DUP2:
                    ops.dup2();
                    break;
                case Opcodes.DUP2_X1:
                    ops.dup2X1();
                    break;
                case Opcodes.DUP2_X2:
                    ops.dup2X2();
                    break;
                case Opcodes.SWAP:
                    ops.swap();
                    break;
                case Opcodes.IADD:
                case Opcodes.ISUB:
                case Opcodes.IMUL:
                case Opcodes.IDIV:
                case Opcodes.IREM:
                case Opcodes.ISHL:
                case Opcodes.ISHR:
                case Opcodes.IUSHR:
                case Opcodes.IAND:
                case Opcodes.IOR:
                case Opcodes.IXOR:
                    ops.pop(INT);
                    ops.pop(INT);
                    ops.push(INT);
                    break;
                case Opcodes.LADD:
                case Opcodes.LSUB:
                case Opcodes.LMUL:
                case Opcodes.LDIV:
                case Opcodes.LREM:
                case Opcodes.LAND:
                case Opcodes.LOR:
                case Opcodes.LXOR:
                    ops.pop(LONG);
                    ops.pop(LONG);
                    ops.push(LONG);
                    break;
                case Opcodes.LSHL:
                case Opcodes.LSHR:
                case Opcodes.LUSHR:
                    ops.pop(INT);
                    ops.pop(LONG);
                    ops.push(LONG);
                    break;
                case Opcodes.FADD:
                case Opcodes.FSUB:
                case Opcodes.FMUL:
                case Opcodes.FDIV:
                case Opcodes.FREM:
                    ops.pop(FLOAT);
                    ops.pop(FLOAT);
                    ops.push(FLOAT);
                    break;
                case Opcodes.DADD:
                case Opcodes.DSUB:
                case Opcodes.DMUL:
                case Opcodes.DDIV:
                case Opcodes.DREM:
                    ops.pop(DOUBLE);
                    ops.pop(DOUBLE);
                    ops.push(DOUBLE);
                    break;
                case Opcodes.INEG:
                    ops.pop(INT);
                    ops.push(INT);
                    break;
                case Opcodes.LNEG:
                    ops.pop(LONG);
                    ops.push(LONG);
                    break;
                case Opcodes.FNEG:
                    ops.pop(FLOAT);
                    ops.push(FLOAT);
                    break;
                case Opcodes.DNEG:
                    ops.pop(DOUBLE);
                    ops.push(DOUBLE);
                    break;
                case Opcodes.IINC:
                    checkLocal((IincInsnNode) insn, 1);
                    break;
                case Opcodes.I2L:
                    ops.pop(INT);
                    ops.push(LONG);
                    break;
                case Opcodes.I2F:
                    ops.pop(INT);
                    ops.push(FLOAT);
                    break;
                case Opcodes.I2D:
                    ops.pop(INT);
                    ops.push(DOUBLE);
                    break;
                case Opcodes.L2I:
                    ops.pop(LONG);
                    ops.push(INT);
                    break;
                case Opcodes.L2F:
                    ops.pop(LONG);
                    ops.push(FLOAT);
                    break;
                case Opcodes.L2D:
                    ops.pop(LONG);
                    ops.push(DOUBLE);
                    break;
                case Opcodes.F2I:
                    ops.pop(FLOAT);
                    ops.push(INT);
                    break;
                case Opcodes.F2L:
                    ops.pop(FLOAT);
                    ops.push(LONG);
                    break;
                case Opcodes.F2D:
                    ops.pop(FLOAT);
                    ops.push(DOUBLE);
                    break;
                case Opcodes.D2I:
                    ops.pop(DOUBLE);
                    ops.push(INT);
                    break;
                case Opcodes.D2L:
                    ops.pop(DOUBLE);
                    ops.push(LONG);
                    break;
                case Opcodes.D2F:
                    ops.pop(DOUBLE);
                    ops.push(FLOAT);
                    break;
                case Opcodes.I2B:
                case Opcodes.I2C:
                case Opcodes.I2S:
                    ops.pop(INT);
                    ops.push(INT);
                    break;
                case Opcodes.LCMP:
                    ops.pop(LONG);
                    ops.pop(LONG);
                    ops.push(INT);
                    break;
                case Opcodes.FCMPL:
                case Opcodes.FCMPG:
                    ops.pop(FLOAT);
                    ops.pop(FLOAT);
                    ops.push(INT);
                    break;
                case Opcodes.DCMPL:
                case Opcodes.DCMPG:
                    ops.pop(DOUBLE);
                    ops.pop(DOUBLE);
                    ops.push(INT);
                    break;
                case Opcodes.IFEQ:
                case Opcodes.IFNE:
                case Opcodes.IFLT:
                case Opcodes.IFGE:
                case Opcodes.IFGT:
                case Opcodes.IFLE:
                    ops.pop(INT);
                    break;
                case Opcodes.IF_ICMPEQ:
                case Opcodes.IF_ICMPNE:
                case Opcodes.IF_ICMPLT:
                case Opcodes.IF_ICMPGE:
                case Opcodes.IF_ICMPGT:
                case Opcodes.IF_ICMPLE:
                    ops.pop(INT);
                    ops.pop(INT);
                    break;
                case Opcodes.IF_ACMPEQ:
                case Opcodes.IF_ACMPNE:
                    ops.pop(REF);
                    ops.pop(REF);
                    break;
                case Opcodes.IFNULL:
                case Opcodes.IFNONNULL:
                    ops.pop(REF);
                    break;
                case Opcodes.GOTO:
                    break;
                case Opcodes.TABLESWITCH:
                case Opcodes.LOOKUPSWITCH:
                    ops.pop(INT);
                    break;
                case Opcodes.IRETURN:
                    ops.pop(INT);
                    break;
                case Opcodes.LRETURN:
                    ops.pop(LONG);
                    break;
                case Opcodes.FRETURN:
                    ops.pop(FLOAT);
                    break;
                case Opcodes.DRETURN:
                    ops.pop(DOUBLE);
                    break;
                case Opcodes.ARETURN:
                    ops.pop(REF);
                    break;
                case Opcodes.RETURN:
                    break;
                case Opcodes.GETSTATIC: {
                    FieldInsnNode field = (FieldInsnNode) insn;
                    ops.push(typeKind(Type.getType(field.desc)));
                    break;
                }
                case Opcodes.PUTSTATIC: {
                    FieldInsnNode field = (FieldInsnNode) insn;
                    ops.pop(typeKind(Type.getType(field.desc)));
                    break;
                }
                case Opcodes.GETFIELD: {
                    FieldInsnNode field = (FieldInsnNode) insn;
                    ops.pop(REF);
                    ops.push(typeKind(Type.getType(field.desc)));
                    break;
                }
                case Opcodes.PUTFIELD: {
                    FieldInsnNode field = (FieldInsnNode) insn;
                    ops.pop(typeKind(Type.getType(field.desc)));
                    ops.pop(REF);
                    break;
                }
                case Opcodes.INVOKEVIRTUAL:
                case Opcodes.INVOKESPECIAL:
                case Opcodes.INVOKEINTERFACE: {
                    MethodInsnNode call = (MethodInsnNode) insn;
                    pushCall(ops, call.desc, true);
                    break;
                }
                case Opcodes.INVOKESTATIC: {
                    MethodInsnNode call = (MethodInsnNode) insn;
                    pushCall(ops, call.desc, false);
                    break;
                }
                case Opcodes.INVOKEDYNAMIC: {
                    InvokeDynamicInsnNode call = (InvokeDynamicInsnNode) insn;
                    pushCall(ops, call.desc, false);
                    break;
                }
                case Opcodes.NEW:
                    ops.push(REF);
                    break;
                case Opcodes.NEWARRAY:
                    ops.pop(INT);
                    ops.push(REF);
                    break;
                case Opcodes.ANEWARRAY:
                    ops.pop(INT);
                    ops.push(REF);
                    break;
                case Opcodes.ARRAYLENGTH:
                    ops.pop(REF);
                    ops.push(INT);
                    break;
                case Opcodes.ATHROW:
                    ops.pop(REF);
                    break;
                case Opcodes.CHECKCAST:
                    ops.pop(REF);
                    ops.push(REF);
                    break;
                case Opcodes.INSTANCEOF:
                    ops.pop(REF);
                    ops.push(INT);
                    break;
                case Opcodes.MONITORENTER:
                case Opcodes.MONITOREXIT:
                    ops.pop(REF);
                    break;
                case Opcodes.MULTIANEWARRAY:
                    ops.popN(((MultiANewArrayInsnNode) insn).dims, INT);
                    ops.push(REF);
                    break;
                case Opcodes.JSR:
                case Opcodes.RET:
                    throw new SkipMethodException("legacy JSR/RET is not modelled");
                default:
                    throw new SkipMethodException("opcode " + opcode + " is not modelled");
            }
            if (ops.height() > method.maxStack) {
                throw new MixinException("stack height " + ops.height()
                        + " exceeds maxStack " + method.maxStack);
            }
            return ops.snapshot();
        }

        private char constantKind(AbstractInsnNode insn) {
            Object constant = ((LdcInsnNode) insn).cst;
            if (constant instanceof Integer) {
                return INT;
            }
            if (constant instanceof Long) {
                return LONG;
            }
            if (constant instanceof Float) {
                return FLOAT;
            }
            if (constant instanceof Double) {
                return DOUBLE;
            }
            if (constant instanceof String || constant instanceof Type
                    || constant instanceof org.objectweb.asm.Handle
                    || constant instanceof org.objectweb.asm.ConstantDynamic) {
                return REF;
            }
            throw new SkipMethodException("LDC constant class " + constant.getClass().getName()
                    + " is not modelled");
        }

        private char typeKind(Type type) {
            switch (type.getSort()) {
                case Type.BOOLEAN:
                case Type.CHAR:
                case Type.BYTE:
                case Type.SHORT:
                case Type.INT:
                    return INT;
                case Type.LONG:
                    return LONG;
                case Type.FLOAT:
                    return FLOAT;
                case Type.DOUBLE:
                    return DOUBLE;
                case Type.ARRAY:
                case Type.OBJECT:
                    return REF;
                case Type.VOID:
                    return 0;
                default:
                    throw new SkipMethodException("type " + type + " is not modelled");
            }
        }

        private void pushCall(StackOps ops, String descriptor, boolean withReceiver) {
            Type methodType = Type.getMethodType(descriptor);
            Type[] arguments = methodType.getArgumentTypes();
            for (int i = arguments.length - 1; i >= 0; i--) {
                ops.pop(typeKind(arguments[i]));
            }
            if (withReceiver) {
                ops.pop(REF);
            }
            char returnKind = typeKind(methodType.getReturnType());
            if (returnKind != 0) {
                ops.push(returnKind);
            }
        }

        private void checkLocal(VarInsnNode insn, int size) {
            if (insn.var < 0 || insn.var + size > method.maxLocals) {
                throw new MixinException("local variable index " + insn.var + " (size " + size
                        + ") out of bounds, maxLocals=" + method.maxLocals);
            }
        }

        private void checkLocal(IincInsnNode insn, int size) {
            if (insn.var < 0 || insn.var + size > method.maxLocals) {
                throw new MixinException("local variable index " + insn.var + " (size " + size
                        + ") out of bounds, maxLocals=" + method.maxLocals);
            }
        }

        private static final class SkipMethodException extends RuntimeException {
            private static final long serialVersionUID = 1L;

            SkipMethodException(String message) {
                super(message);
            }
        }
    }

    /** Small operand stack helper with category-aware operations. */
    private static final class StackOps {

        private final ArrayList<Character> stack;

        StackOps(char[] initial) {
            this.stack = new ArrayList<Character>(initial.length + 8);
            for (char c : initial) {
                this.stack.add(c);
            }
        }

        int height() {
            return stack.size();
        }

        char[] snapshot() {
            char[] out = new char[stack.size()];
            for (int i = 0; i < out.length; i++) {
                out[i] = stack.get(i);
            }
            return out;
        }

        void push(char kind) {
            stack.add(kind);
        }

        void pop(char expected) {
            if (stack.isEmpty()) {
                throw new MixinException("operand stack underflow (expected " + expected + ")");
            }
            char top = stack.remove(stack.size() - 1);
            if (top != expected) {
                throw new MixinException("operand stack type mismatch: expected " + expected
                        + " but top is " + top);
            }
        }

        void popN(int count, char expected) {
            for (int i = 0; i < count; i++) {
                pop(expected);
            }
        }

        boolean isCategory2(char kind) {
            return kind == 'J' || kind == 'D';
        }

        void popAny1() {
            if (stack.isEmpty()) {
                throw new MixinException("operand stack underflow (POP)");
            }
            char top = stack.get(stack.size() - 1);
            if (isCategory2(top)) {
                throw new MixinException("POP on category-2 value " + top);
            }
            stack.remove(stack.size() - 1);
        }

        void popAny2() {
            if (stack.isEmpty()) {
                throw new MixinException("operand stack underflow (POP2)");
            }
            char top = stack.get(stack.size() - 1);
            if (isCategory2(top)) {
                stack.remove(stack.size() - 1);
                return;
            }
            if (stack.size() < 2) {
                throw new MixinException("operand stack underflow (POP2)");
            }
            stack.remove(stack.size() - 1);
            stack.remove(stack.size() - 1);
        }

        void dup() {
            char top = peekTop("DUP");
            requireCategory1(top, "DUP");
            push(top);
        }

        void dupX1() {
            char value1 = pop();
            char value2 = pop();
            requireCategory1(value1, "DUP_X1");
            requireCategory1(value2, "DUP_X1");
            push(value1);
            push(value2);
            push(value1);
        }

        void dupX2() {
            char value1 = pop();
            requireCategory1(value1, "DUP_X2");
            if (isCategory2(peekTop("DUP_X2"))) {
                char value2 = pop();
                push(value1);
                push(value2);
                push(value1);
                return;
            }
            char value2 = pop();
            char value3 = pop();
            requireCategory1(value2, "DUP_X2");
            requireCategory1(value3, "DUP_X2");
            push(value1);
            push(value3);
            push(value2);
            push(value1);
        }

        void dup2() {
            char top1 = peekTop("DUP2");
            if (isCategory2(top1)) {
                pop();
                push(top1);
                push(top1);
                return;
            }
            char value1 = pop();
            char value2 = pop();
            requireCategory1(value1, "DUP2");
            requireCategory1(value2, "DUP2");
            push(value2);
            push(value1);
            push(value2);
            push(value1);
        }

        void dup2X1() {
            char top1 = peekTop("DUP2_X1");
            if (isCategory2(top1)) {
                char value1 = pop();
                char value2 = pop();
                requireCategory1(value2, "DUP2_X1");
                push(value1);
                push(value2);
                push(value1);
                return;
            }
            char value1 = pop();
            char value2 = pop();
            char value3 = pop();
            requireCategory1(value1, "DUP2_X1");
            requireCategory1(value2, "DUP2_X1");
            requireCategory1(value3, "DUP2_X1");
            push(value2);
            push(value1);
            push(value3);
            push(value2);
            push(value1);
        }

        void dup2X2() {
            char top1 = peekTop("DUP2_X2");
            if (isCategory2(top1)) {
                char value1 = pop();
                char below = peekTop("DUP2_X2");
                if (isCategory2(below)) {
                    char value2 = pop();
                    push(value1);
                    push(value2);
                    push(value1);
                    return;
                }
                char value3 = pop();
                char value2 = pop();
                requireCategory1(value3, "DUP2_X2");
                requireCategory1(value2, "DUP2_X2");
                push(value1);
                push(value3);
                push(value2);
                push(value1);
                return;
            }
            char value1 = pop();
            char value2 = pop();
            if (isCategory2(value2)) {
                char value3 = pop();
                requireCategory1(value1, "DUP2_X2");
                requireCategory1(value3, "DUP2_X2");
                push(value2);
                push(value1);
                push(value3);
                push(value2);
                push(value1);
                return;
            }
            char value3 = pop();
            char value4 = pop();
            requireCategory1(value1, "DUP2_X2");
            requireCategory1(value2, "DUP2_X2");
            requireCategory1(value3, "DUP2_X2");
            requireCategory1(value4, "DUP2_X2");
            push(value2);
            push(value1);
            push(value4);
            push(value3);
            push(value2);
            push(value1);
        }

        void swap() {
            char top1 = pop();
            char top2 = pop();
            requireCategory1(top1, "SWAP");
            requireCategory1(top2, "SWAP");
            push(top1);
            push(top2);
        }

        private char pop() {
            if (stack.isEmpty()) {
                throw new MixinException("operand stack underflow");
            }
            return stack.remove(stack.size() - 1);
        }

        private char peekTop(String opcode) {
            if (stack.isEmpty()) {
                throw new MixinException("operand stack underflow (" + opcode + ")");
            }
            return stack.get(stack.size() - 1);
        }

        private void requireCategory1(char kind, String opcode) {
            if (isCategory2(kind)) {
                throw new MixinException(opcode + " on category-2 value " + kind);
            }
        }
    }
}
