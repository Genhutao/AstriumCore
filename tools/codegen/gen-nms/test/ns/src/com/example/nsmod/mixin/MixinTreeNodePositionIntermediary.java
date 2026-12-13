package com.example.nsmod.mixin;

import com.mcchajian.rt.mixin.CallbackInfo;
import com.mcchajian.rt.mixin.annotation.At;
import com.mcchajian.rt.mixin.annotation.Inject;
import com.mcchajian.rt.mixin.annotation.Mixin;

/**
 * P2-03 端到端 fixture：mixin 目标是 <b>intermediary 名</b>
 * {@code net.minecraft.class_328}（= named 的
 * {@code net.minecraft.advancements.TreeNodePosition}）。
 *
 * <p>注入点 {@code getField_16561()I} 是生成的 A 类字段访问器（0 JNI 直读），因此变换后的调用
 * 既证明 mixin 真的应用到了 intermediary 树，也证明影子内存运行时与命名空间无关。</p>
 */
@Mixin(targets = "net.minecraft.class_328")
public final class MixinTreeNodePositionIntermediary {

    @Inject(method = "getField_16561", desc = "()I", at = @At("HEAD"))
    public void onGetXHead(final CallbackInfo ci) {
        System.out.println("[nsmod] MIXIN fired on intermediary tree: " + ci.getMethodName()
                + ci.getMethodDesc());
    }
}
