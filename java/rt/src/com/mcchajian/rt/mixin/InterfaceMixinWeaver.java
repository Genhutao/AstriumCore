package com.mcchajian.rt.mixin;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.FieldNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;

/**
 * Adds the interfaces a mixin declares to its target, together with exactly the mixin members
 * those interfaces need.
 *
 * <p>Real Mixin adds every interface a mixin class implements to the target, so
 * {@code target instanceof ThatInterface} holds. Two earlier attempts here failed and are
 * documented in docs/audits/2026-12-17-shadow-mod-type-visibility.md:
 *
 * <ul>
 *   <li>adding only the interface edge turned ClassCastException into AbstractMethodError -
 *       the interface has abstract methods the target does not implement;</li>
 *   <li>copying the whole mixin (every field, every method) regressed the pack from
 *       initialized=87 to 74, because @Inject handlers and @Unique helpers brought their own
 *       mod-private state machine into a vanilla class.</li>
 * </ul>
 *
 * <p>The difference here is scope. Only methods that actually implement an interface method are
 * transplanted, and only the fields and helper methods they transitively reference. A mixin's
 * @Inject/@ModifyVariable handlers, @Unique helpers and anything else the interfaces do not need
 * stay out of the target. This is what makes the transplant link-closed without dragging a
 * private state machine along.
 *
 * <p>Everything is refused rather than half-applied: if any interface method cannot be resolved
 * or its dependency set cannot be satisfied, the caller records an explicit skip and the target
 * is left byte-identical.
 */
final class InterfaceMixinWeaver implements Opcodes {

    /** Result of one attempt, so the caller can log a precise reason instead of guessing. */
    static final class Outcome {
        final List<String> addedInterfaces = new ArrayList<String>();
        final List<String> addedMethods = new ArrayList<String>();
        final List<String> addedFields = new ArrayList<String>();
        final List<String> refused = new ArrayList<String>();

        boolean changed() {
            return !addedInterfaces.isEmpty();
        }

        String summary() {
            return "interfaces=" + addedInterfaces.size()
                    + " methods=" + addedMethods.size()
                    + " fields=" + addedFields.size();
        }
    }

    private InterfaceMixinWeaver() {}

    /**
     * Weaves {@code mixinBytes} (the mixin class file) into {@code target}.
     *
     * @param resolver loader used to read interface method lists; must see the mod classes
     */
    static Outcome apply(ClassNode target, byte[] mixinBytes, MixinInfo info, ClassLoader resolver) {
        Outcome outcome = new Outcome();
        List<String> declared = info.interfaces();
        if (declared.isEmpty() || mixinBytes == null) {
            return outcome;
        }
        ClassNode mixin = new ClassNode();
        new ClassReader(mixinBytes).accept(mixin, ClassReader.SKIP_FRAMES);

        // 1. Which interface methods does the target not already implement?
        Set<String> wanted = new LinkedHashSet<String>();
        for (String iface : declared) {
            for (String sig : interfaceMethods(iface, resolver)) {
                if (!implementsMethod(target, sig)) {
                    wanted.add(sig);
                }
            }
        }
        if (wanted.isEmpty()) {
            // The target already satisfies every interface method; only the edges are needed.
            for (String iface : declared) {
                addInterface(target, iface, outcome);
            }
            return outcome;
        }

        // 2. Find the mixin methods that implement them, plus the helpers/fields they use.
        Map<String, MethodNode> transplants = new LinkedHashMap<String, MethodNode>();
        Set<String> fields = new LinkedHashSet<String>();
        Set<String> visited = new LinkedHashSet<String>();
        Deque<String> pending = new ArrayDeque<String>(wanted);
        while (!pending.isEmpty()) {
            String sig = pending.removeFirst();
            if (!visited.add(sig)) {
                continue;
            }
            MethodNode impl = findMethod(mixin, sig);
            if (impl == null) {
                outcome.refused.add("interface method " + sig + " is not implemented by the mixin");
                return outcome;
            }
            transplants.put(sig, impl);
            for (String ref : references(impl, mixin.name)) {
                if (ref.startsWith("M:")) {
                    String callee = ref.substring(2);
                    if (visited.add(callee)) {
                        MethodNode helper = findMethod(mixin, callee);
                        if (helper == null) {
                            outcome.refused.add("helper " + callee + " is missing from the mixin");
                            return outcome;
                        }
                        transplants.put(callee, helper);
                        pending.add(callee);
                    }
                } else {
                    fields.add(ref.substring(2));
                }
            }
        }

        // 3. Fields must not collide with the target; refuse rather than overwrite vanilla state.
        for (String fieldSig : fields) {
            String name = fieldSig.substring(0, fieldSig.indexOf(':'));
            for (FieldNode existing : target.fields) {
                if (existing.name.equals(name)) {
                    outcome.refused.add("field " + name + " already exists on the target");
                    return outcome;
                }
            }
        }

        // 4. Commit: edges, fields, then methods (with owners retargeted to the target class).
        for (String iface : declared) {
            addInterface(target, iface, outcome);
        }
        for (String fieldSig : fields) {
            FieldNode field = findField(mixin, fieldSig);
            if (field == null) {
                outcome.refused.add("field " + fieldSig + " is missing from the mixin");
                return outcome;
            }
            target.fields.add(field);
            outcome.addedFields.add(field.name);
        }
        for (Map.Entry<String, MethodNode> entry : transplants.entrySet()) {
            MethodNode method = entry.getValue();
            retarget(method, mixin.name, target.name);
            target.methods.add(method);
            outcome.addedMethods.add(entry.getKey());
        }
        return outcome;
    }

    private static void addInterface(ClassNode target, String iface, Outcome outcome) {
        if (!target.interfaces.contains(iface)) {
            target.interfaces.add(iface);
            outcome.addedInterfaces.add(iface);
        }
    }

    /** Abstract method signatures ({@code name+descriptor}) declared by an interface and its parents. */
    private static List<String> interfaceMethods(String iface, ClassLoader resolver) {
        List<String> result = new ArrayList<String>();
        Deque<String> queue = new ArrayDeque<String>();
        Set<String> seen = new LinkedHashSet<String>();
        queue.add(iface);
        while (!queue.isEmpty()) {
            String current = queue.removeFirst();
            if (!seen.add(current)) {
                continue;
            }
            Class<?> type;
            try {
                type = Class.forName(current.replace('/', '.'), false, resolver);
            } catch (ClassNotFoundException | LinkageError e) {
                throw new MixinException("interface " + current + " cannot be resolved by the "
                        + "mixin class loader (" + e + ")");
            }
            if (!type.isInterface()) {
                throw new MixinException(current + " is declared as an interface edge but is not an interface");
            }
            for (java.lang.reflect.Method method : type.getDeclaredMethods()) {
                if (java.lang.reflect.Modifier.isAbstract(method.getModifiers())) {
                    result.add(method.getName() + org.objectweb.asm.Type.getMethodDescriptor(method));
                }
            }
            for (Class<?> parent : type.getInterfaces()) {
                queue.add(parent.getName().replace('.', '/'));
            }
        }
        return result;
    }

    private static boolean implementsMethod(ClassNode target, String sig) {
        int colon = sig.indexOf('(');
        String name = sig.substring(0, colon);
        String desc = sig.substring(colon);
        for (MethodNode method : target.methods) {
            if (method.name.equals(name) && method.desc.equals(desc)
                    && (method.access & ACC_ABSTRACT) == 0) {
                return true;
            }
        }
        return false;
    }

    private static MethodNode findMethod(ClassNode node, String sig) {
        int colon = sig.indexOf('(');
        String name = sig.substring(0, colon);
        String desc = sig.substring(colon);
        for (MethodNode method : node.methods) {
            if (method.name.equals(name) && method.desc.equals(desc)) {
                return method;
            }
        }
        return null;
    }

    private static FieldNode findField(ClassNode node, String sig) {
        int colon = sig.indexOf(':');
        String name = sig.substring(0, colon);
        String desc = sig.substring(colon + 1);
        for (FieldNode field : node.fields) {
            if (field.name.equals(name) && field.desc.equals(desc)) {
                return field;
            }
        }
        return null;
    }

    /**
     * Members a method touches on its own class, as {@code M:name+desc} or {@code F:name:desc}.
     * References to other classes are not followed: those resolve through the class loader.
     */
    private static List<String> references(MethodNode method, String owner) {
        List<String> result = new ArrayList<String>();
        for (AbstractInsnNode insn : method.instructions) {
            if (insn instanceof MethodInsnNode call) {
                if (call.owner.equals(owner) && call.getOpcode() != INVOKESPECIAL) {
                    result.add("M:" + call.name + call.desc);
                }
            } else if (insn instanceof FieldInsnNode field) {
                if (field.owner.equals(owner)) {
                    result.add("F:" + field.name + ":" + field.desc);
                }
            }
        }
        return result;
    }

    /** Point the copied members' own-class references at the target class. */
    private static void retarget(MethodNode method, String from, String to) {
        for (AbstractInsnNode insn : method.instructions) {
            if (insn instanceof MethodInsnNode call) {
                if (call.owner.equals(from)) {
                    call.owner = to;
                }
            } else if (insn instanceof FieldInsnNode field) {
                if (field.owner.equals(from)) {
                    field.owner = to;
                }
            }
        }
    }
}
