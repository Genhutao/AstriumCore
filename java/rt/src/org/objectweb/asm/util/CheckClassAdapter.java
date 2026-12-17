package org.objectweb.asm.util;

import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.Opcodes;

/**
 * Minimal stand-in for asm-util's {@code CheckClassAdapter}.
 *
 * <p>bigglobe ships builderb0y's scripting library whose {@code ExpressionParser.testForASMErrors()}
 * constructs a CheckClassAdapter; AutoCodec's ReflectionManager resolves the declared methods of
 * that class during init, and the runtime only has asm / asm-tree / asm-commons (no asm-util), so
 * the class was a plain ClassNotFoundException that aborted bigglobe's entrypoint. Extending
 * {@link ClassVisitor} with the public constructor keeps both linkage and the debug call path
 * working (all visit calls are no-ops).</p>
 */
public class CheckClassAdapter extends ClassVisitor {
    public CheckClassAdapter(ClassVisitor classVisitor) {
        super(Opcodes.ASM9, classVisitor);
    }

    public CheckClassAdapter(ClassVisitor classVisitor, boolean checkDataFlow) {
        super(Opcodes.ASM9, classVisitor);
    }
}
