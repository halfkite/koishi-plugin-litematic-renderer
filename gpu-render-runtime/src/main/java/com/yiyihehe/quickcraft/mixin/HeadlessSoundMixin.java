package com.yiyihehe.quickcraft.mixin;

import net.minecraft.client.sounds.SoundEngine;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(SoundEngine.class)
public abstract class HeadlessSoundMixin {
    @Inject(method = "loadLibrary", at = @At("HEAD"), cancellable = true)
    private void gpuRuntime$skipAudioInit(CallbackInfo callback) {
        if (Boolean.getBoolean("gpu.render.agent")) {
            callback.cancel();
        }
    }
}
