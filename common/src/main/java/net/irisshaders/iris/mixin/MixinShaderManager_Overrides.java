package net.irisshaders.iris.mixin;

import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.pipeline.CompiledRenderPipeline;
import com.mojang.renderpearl.api.pipeline.RenderPassLayout;
import com.mojang.renderpearl.frontend.FrontendRenderPipeline;
import net.irisshaders.iris.Iris;
import net.irisshaders.iris.pipeline.IrisPipelines;
import net.irisshaders.iris.pipeline.IrisRenderingPipeline;
import net.irisshaders.iris.pipeline.programs.ShaderKey;
import net.irisshaders.iris.pipeline.programs.ShaderOverrides;
import net.irisshaders.iris.shaderpack.loading.ProgramId;
import net.irisshaders.iris.shadows.ShadowRenderingState;
import net.irisshaders.iris.vertices.ImmediateState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

@Mixin(RenderSystem.class)
public abstract class MixinShaderManager_Overrides {
	@Unique
	private static final Set<RenderPipeline> autoDetectedShaders = new HashSet<>();

	@Unique
	private static final Map<Map.Entry<RenderPipeline, ProgramId>, ShaderKey> autoDetectCache = new HashMap<>();

	@Inject(method = "getCompiledPipelineNullable", at = @At("RETURN"), cancellable = true)
	private static void iris$overridePipeline(RenderPipeline source, RenderPassLayout.Subpass subpass,
		CallbackInfoReturnable<CompiledRenderPipeline> cir) {
		if (!(cir.getReturnValue() instanceof FrontendRenderPipeline original) || !(Iris.getPipelineManager()
			.getPipelineNullable() instanceof IrisRenderingPipeline iris) || !iris.shouldOverrideShaders() || ImmediateState.bypass || ImmediateState.temporarilyIgnorePass) {
			return;
		}

		ShaderKey key;
		if (ImmediateState.drawingWynncraftVfx && iris.shouldUseWynncraftFallbackVfxTranslucency()
			&& ImmediateState.isWynncraftVfxCandidatePipeline(source)) {
			key = ShaderKey.WYNNCRAFT_VFX_TRANSLUCENT;
		} else {
			key = IrisPipelines.getPipeline(iris, source);
		}

		if (key == null) {
			key = iris$autoDetectAndCache(iris, source);
		}

		var shader = key == null ? null : iris.getShaderMap().getShader(key);

		if (shader != null) {
			cir.setReturnValue(shader.override(source, original));
		}
	}

	// Mod pipelines with no Iris mapping get the closest pack program for the current render phase.
	@Unique
	private static ShaderKey iris$autoDetectAndCache(IrisRenderingPipeline pipeline, RenderPipeline renderPipeline) {
		if (renderPipeline.getLocation().getNamespace().equals("minecraft")) {
			return null;
		}

		boolean isShadow = ShadowRenderingState.areShadowsCurrentlyBeingRendered();
		ProgramId programId = isShadow ? ShaderOverrides.detectShadowProgramId(pipeline) : ShaderOverrides.detectProgramId(pipeline);

		if (programId == null) {
			return null;
		}

		Map.Entry<RenderPipeline, ProgramId> cacheKey = Map.entry(renderPipeline, programId);
		ShaderKey cached = autoDetectCache.get(cacheKey);
		if (cached != null) {
			return cached;
		}

		ShaderKey match = ShaderKey.findBestMatch(renderPipeline, programId);
		if (match == null) {
			return null;
		}

		autoDetectCache.put(cacheKey, match);

		IrisPipelines.autoAssignPipeline(renderPipeline, p -> {
			ProgramId pid = ShaderOverrides.detectProgramId((IrisRenderingPipeline) p);
			return pid == null ? null : autoDetectCache.computeIfAbsent(Map.entry(renderPipeline, pid),
				k -> ShaderKey.findBestMatch(renderPipeline, pid));
		}, p -> {
			ProgramId pid = ShaderOverrides.detectShadowProgramId((IrisRenderingPipeline) p);
			return pid == null ? null : autoDetectCache.computeIfAbsent(Map.entry(renderPipeline, pid),
				k -> ShaderKey.findBestMatch(renderPipeline, pid));
		});

		if (autoDetectedShaders.add(renderPipeline)) {
			Iris.logger.info("Auto-detected shader for mod pipeline " + renderPipeline.getLocation());
		}

		return match;
	}
}
