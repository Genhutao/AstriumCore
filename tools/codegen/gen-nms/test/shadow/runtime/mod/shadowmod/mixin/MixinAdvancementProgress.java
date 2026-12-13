package shadowmod.mixin;

import com.mcchajian.rt.mixin.CallbackInfo;
import com.mcchajian.rt.mixin.annotation.At;
import com.mcchajian.rt.mixin.annotation.Inject;
import com.mcchajian.rt.mixin.annotation.Mixin;

import shadowrt.Counter;

/**
 * Test mod mixin for the "mod jar -> mixin -> shadow class -> real C++ data" chain.
 *
 * <p>The target is the generated shadow class
 * {@code net.minecraft.advancements.AdvancementProgress}; the injected method
 * {@code getPercent()F} is generated as a pure Unsafe read at the compile-time slot
 * constant, so after the handler runs the value returned to Java can only come from the
 * C++-owned shadow-object block.</p>
 */
@Mixin(targets = "net.minecraft.advancements.AdvancementProgress")
public class MixinAdvancementProgress {

    @Inject(method = "getPercent", desc = "()F", at = @At("HEAD"))
    public void onGetPercentHead(CallbackInfo ci) {
        Counter.mixinCalls++;
        Counter.lastTargetMethod = ci.getMethodName() + ci.getMethodDesc();
        System.out.println("[mod] MixinAdvancementProgress @Inject(HEAD) fired: "
                + Counter.lastTargetMethod);
    }
}
