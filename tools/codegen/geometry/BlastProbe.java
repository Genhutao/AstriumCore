package probe;

import java.io.BufferedOutputStream;
import java.io.DataOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;

/**
 * Run only against the unmodified 1.21.11 server and its own libraries.
 * Reflection allows the signed, obfuscated default-package classes to stay
 * untouched. These names are pinned to the release checked by blast_index.py.
 */
public final class BlastProbe {
    public static void main(String[] args) throws Exception {
        Class.forName("w").getMethod("a").invoke(null);   // SharedConstants.tryDetectVersion
        Class.forName("amv").getMethod("a").invoke(null); // Bootstrap.bootStrap
        var block = Class.forName("dzq");
        var state = Class.forName("eoh");
        var fluid = Class.forName("flb");
        var view = Class.forName("dvt");
        var pos = Class.forName("is");
        var level = Class.forName("dwf").getField("a").get(null); // EmptyBlockGetter.INSTANCE
        var zero = pos.getField("c").get(null);
        var registry = block.getField("k").get(null); // BLOCK_STATE_REGISTRY
        int count = (int) registry.getClass().getMethod("d").invoke(registry);
        if (count != 29671) throw new AssertionError("Unexpected registry size " + count);
        var stateById = block.getMethod("a", int.class);
        var stateId = block.getMethod("j", state);
        var getBlock = state.getMethod("b");
        var getFluid = state.getMethod("y");
        var getHardness = state.getMethod("e", view, pos);
        var getResistance = block.getMethod("e");
        var getFluidResistance = fluid.getMethod("i");
        var calculator = Class.forName("dwj").getConstructor().newInstance();
        var calculate = calculator.getClass().getMethod("a", Class.forName("dwi"), view, pos, state, fluid);
        try (var out = new DataOutputStream(new BufferedOutputStream(Files.newOutputStream(Path.of(args[0]))))) {
            out.writeInt(count);
            for (int id = 0; id < count; ++id) {
                var current = stateById.invoke(null, id);
                if ((int) stateId.invoke(null, current) != id) throw new AssertionError(current);
                var liquid = getFluid.invoke(current);
                float hardness = (float) getHardness.invoke(current, level, zero);
                float solid = (float) getResistance.invoke(getBlock.invoke(current));
                float fluidValue = (float) getFluidResistance.invoke(liquid);
                // The default calculator ignores its Explosion parameter.
                var result = (Optional<?>) calculate.invoke(calculator, null, level, zero, current, liquid);
                float reference = result.isPresent() ? (float) result.get() : 0f;
                if (reference != Math.max(solid, fluidValue)) throw new AssertionError(current);
                out.writeFloat(solid);
                out.writeFloat(fluidValue);
                out.writeFloat(hardness);
                out.writeBoolean(result.isPresent());
                out.writeFloat(reference);
            }
        }
        System.out.println("BlastProbe official 1.21.11 states=" + count);
    }
}
