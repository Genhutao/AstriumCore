package org.spongepowered.asm.util;

import java.util.ArrayList;
import java.util.List;

import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AnnotationNode;
import org.objectweb.asm.tree.MethodNode;

/**
 * Minimal real implementation of Sponge Mixin's {@code Annotations} helper, for Fabric-ASM's
 * {@code EnumSubclasser} (it reads/writes its own {@code @CorrectedMethod}/{@code @CorrectedMethods}
 * annotations on generated enum-constant methods).
 *
 * <p>Only the static helpers Fabric-ASM calls are provided, with the same semantics as Sponge
 * Mixin: annotation values are flat key/value lists ({@code [key, value, key, value, ...]}) and
 * {@code getValue(node)} defaults to the {@code value} key. This runtime never applies Sponge
 * mixins, so this class is not used by the mixin engine itself.</p>
 */
public final class Annotations {
    private Annotations() {
    }

    /** First invisible annotation of {@code annotationClass} on the method, or null. */
    public static AnnotationNode getInvisible(final MethodNode method, final Class<?> annotationClass) {
        return find(method == null ? null : method.invisibleAnnotations, annotationClass);
    }

    /** First visible annotation of {@code annotationClass} on the method, or null. */
    public static AnnotationNode getVisible(final MethodNode method, final Class<?> annotationClass) {
        return find(method == null ? null : method.visibleAnnotations, annotationClass);
    }

    private static AnnotationNode find(final List<AnnotationNode> list, final Class<?> annotationClass) {
        if (list == null || annotationClass == null) {
            return null;
        }
        final String descriptor = Type.getDescriptor(annotationClass);
        for (AnnotationNode node : list) {
            if (descriptor.equals(node.desc)) {
                return node;
            }
        }
        return null;
    }

    /** Adds/updates an invisible annotation from key/value pairs. */
    public static void setInvisible(final MethodNode method, final Class<?> annotationClass,
                                    final Object... values) {
        set(method, annotationClass, false, values);
    }

    /** Adds/updates a visible annotation from key/value pairs. */
    public static void setVisible(final MethodNode method, final Class<?> annotationClass,
                                  final Object... values) {
        set(method, annotationClass, true, values);
    }

    private static void set(final MethodNode method, final Class<?> annotationClass,
                            final boolean visible, final Object... values) {
        final String descriptor = Type.getDescriptor(annotationClass);
        List<AnnotationNode> list = visible ? method.visibleAnnotations : method.invisibleAnnotations;
        AnnotationNode node = find(list, annotationClass);
        if (node == null) {
            node = new AnnotationNode(descriptor);
            if (list == null) {
                list = new ArrayList<AnnotationNode>();
                if (visible) {
                    method.visibleAnnotations = list;
                } else {
                    method.invisibleAnnotations = list;
                }
            }
            list.add(node);
        }
        if (values != null && values.length > 0) {
            if (node.values == null) {
                node.values = new ArrayList<Object>();
            }
            for (int i = 0; i + 1 < values.length; i += 2) {
                node.values.add(values[i]);
                node.values.add(values[i + 1]);
            }
        }
    }

    /** Value of the {@code value} key, or null. */
    public static Object getValue(final AnnotationNode node) {
        return getValue(node, "value");
    }

    /** Value of {@code key}, or null. */
    public static Object getValue(final AnnotationNode node, final String key) {
        if (node == null || node.values == null || key == null) {
            return null;
        }
        for (int i = 0; i + 1 < node.values.size(); i += 2) {
            if (key.equals(node.values.get(i))) {
                return node.values.get(i + 1);
            }
        }
        return null;
    }
}
