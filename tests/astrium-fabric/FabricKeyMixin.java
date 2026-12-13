package coexistence.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Checks that Knot applies a Fabric mod's intermediary-targeted mixin. */
@Mixin(targets = "net.minecraft.class_11908", remap = false)
public abstract class FabricKeyMixin {
    @Inject(method = "comp_4795()I", at = @At("HEAD"), remap = false)
    private void recordKeyLookup(CallbackInfoReturnable<Integer> result) {
        System.setProperty("coexistence.fabric.keyMixin", "true");
    }
}
