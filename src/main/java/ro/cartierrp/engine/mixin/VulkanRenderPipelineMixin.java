package ro.cartierrp.engine.mixin;

import com.mojang.renderpearl.backend.api.BackendRenderPipeline;
import com.mojang.renderpearl.backend.vulkan.VulkanDevice;
import com.mojang.renderpearl.backend.vulkan.VulkanRenderPipeline;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import ro.cartierrp.engine.shader.AdaptiveShaderCompiler;

@Mixin(VulkanRenderPipeline.class)
public abstract class VulkanRenderPipelineMixin {
    @Inject(method = "compile", at = @At("HEAD"))
    private static void crpengine$paceVulkanCompile(
            VulkanDevice device,
            BackendRenderPipeline.CreateInfo info,
            CallbackInfoReturnable<VulkanRenderPipeline> cir) {
        AdaptiveShaderCompiler.paceFrameBudget();
    }
}
