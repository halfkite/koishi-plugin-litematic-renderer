package com.yiyihehe.quickcraft.mixin;

import com.mojang.realmsclient.client.RealmsClient;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.Set;

@Mixin(RealmsClient.class)
public abstract class HeadlessRealmsMixin {
    @Inject(method = "fetchFeatureFlags", at = @At("HEAD"), cancellable = true)
    private void gpuRuntime$skipRealmsFeatureFlags(CallbackInfoReturnable<Set<String>> callback) {
        if (Boolean.getBoolean("gpu.render.agent")) {
            callback.setReturnValue(Set.of());
        }
    }

    @Inject(method = "clientCompatible", at = @At("HEAD"), cancellable = true)
    private void gpuRuntime$skipRealmsCompatibleCheck(
            CallbackInfoReturnable<RealmsClient.CompatibleVersionResponse> callback) {
        if (Boolean.getBoolean("gpu.render.agent")) {
            callback.setReturnValue(RealmsClient.CompatibleVersionResponse.COMPATIBLE);
        }
    }
}
