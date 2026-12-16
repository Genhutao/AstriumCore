package net.minecraft;

/** Bind real source/flowing singletons to their default states before the first
 * registry lookup. No properties are inferred for a mod-defined fluid. */
final class ShadowFluids {
    private ShadowFluids() {}
    static <T extends class_3611> T bind(T fluid) {
        var state = new class_3610();
        state.setField_24739(state.field_24739 = fluid);
        fluid.setField_15903(fluid.field_15903 = state);
        return fluid;
    }
}
