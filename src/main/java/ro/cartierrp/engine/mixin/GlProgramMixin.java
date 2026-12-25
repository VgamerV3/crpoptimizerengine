package ro.cartierrp.engine.mixin;

import com.mojang.renderpearl.backend.opengl.GlProgram;
import com.mojang.renderpearl.backend.opengl.GlShaderModule;
import com.mojang.renderpearl.backend.opengl.GlStateManager;
import java.util.List;
import org.lwjgl.opengl.GL20C;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.gen.Invoker;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import ro.cartierrp.engine.shader.AdaptiveShaderCompiler;

@Mixin(GlProgram.class)
public abstract class GlProgramMixin {
    @Invoker("<init>")
    private static GlProgram crpengine$create(int programId, String debugLabel) {
        throw new AssertionError();
    }

    @Inject(method = "link", at = @At("HEAD"), cancellable = true)
    private static void crpengine$tryLoadCachedOrPace(
            List<GlShaderModule> shaders, String debugLabel, CallbackInfoReturnable<GlProgram> cir) {
        AdaptiveShaderCompiler.paceFrameBudget();
        if (!AdaptiveShaderCompiler.isProgramBinaryCacheEnabled()) {
            return;
        }
        String sig = crpengine$shaderSignature(shaders);
        int progId = GlStateManager.glCreateProgram();
        if (progId > 0) {
            if (AdaptiveShaderCompiler.tryLoadGlProgramBinary(progId, debugLabel, sig)) {
                cir.setReturnValue(crpengine$create(progId, debugLabel));
                return;
            }
            GL20C.glDeleteProgram(progId);
        }
    }

    @Inject(method = "link", at = @At("RETURN"))
    private static void crpengine$saveBinaryOnLink(
            List<GlShaderModule> shaders, String debugLabel, CallbackInfoReturnable<GlProgram> cir) {
        if (!AdaptiveShaderCompiler.isProgramBinaryCacheEnabled()) {
            return;
        }
        GlProgram linked = cir.getReturnValue();
        if (linked != null) {
            String sig = crpengine$shaderSignature(shaders);
            AdaptiveShaderCompiler.saveGlProgramBinary(linked.getProgramId(), debugLabel, sig);
        }
    }

    @Unique
    private static String crpengine$shaderSignature(List<GlShaderModule> shaders) {
        if (shaders == null || shaders.isEmpty()) {
            return "empty";
        }
        StringBuilder sb = new StringBuilder(1024);
        for (GlShaderModule m : shaders) {
            if (m == null || m.getShaderId() <= 0) {
                continue;
            }
            sb.append(m.getType()).append(':').append(m.getLabel()).append(':');
            try {
                sb.append(GL20C.glGetShaderSource(m.getShaderId()));
            } catch (Throwable ignored) {
                sb.append(m.getShaderId());
            }
            sb.append('\n');
        }
        return sb.toString();
    }
}
