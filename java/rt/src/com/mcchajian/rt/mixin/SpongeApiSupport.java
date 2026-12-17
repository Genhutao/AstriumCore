package com.mcchajian.rt.mixin;

/**
 * Public bridge to {@link SpongeApiClassLoader}'s generated Sponge API types.
 *
 * <p>Used by the mod class loader as a last-resort fallback: Fabric-ASM's
 * {@code EnumSubclasser$StructClassVisitor.<clinit>} calls
 * {@code Type.getDescriptor(Mixin.class)}, which needs
 * {@code org.spongepowered.asm.mixin.Mixin} to be loadable even though our runtime has no Sponge
 * Mixin. The annotation stubs here are only type identities (retention RUNTIME); they are never
 * applied as mixins.</p>
 */
public final class SpongeApiSupport {
    private SpongeApiSupport() {
    }

    /** Bytecode for a generated Sponge API type ({@code internalName} slashed), or null. */
    public static byte[] bytesFor(final String internalName) {
        if (internalName == null || !internalName.startsWith("org/spongepowered/asm/")) {
            return null;
        }
        return SpongeApiClassLoader.bytes(internalName);
    }
}
