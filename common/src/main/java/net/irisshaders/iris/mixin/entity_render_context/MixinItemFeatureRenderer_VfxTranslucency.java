package net.irisshaders.iris.mixin.entity_render_context;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.irisshaders.iris.layer.OuterWrappedRenderType;
import net.irisshaders.iris.layer.WynncraftVfxRenderStateShard;
import net.irisshaders.iris.vertices.ImmediateState;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.OutlineBufferSource;
import net.minecraft.client.renderer.SubmitNodeStorage;
import net.minecraft.client.renderer.feature.ItemFeatureRenderer;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Isolates Wynncraft VFX (translucency-signal tinted item quads) into their own render type so
 * the Photon fallback translucency path can treat them separately.
 * <p>
 * 26.1: item quads are drawn by {@code ItemFeatureRenderer.renderItem(ItemSubmit)}. The render
 * type is carried per quad ({@code BakedQuad.MaterialInfo.itemRenderType()}) instead of per call,
 * and non-foil quads fetch their buffer straight from the {@code BufferSource} while foil quads go
 * through {@code getFoilBuffer}; both lookups are wrapped below.
 */
@Mixin(ItemFeatureRenderer.class)
public class MixinItemFeatureRenderer_VfxTranslucency {
	@Inject(method = "renderItem", at = @At("HEAD"))
	private void iris$beginWynncraftVfxTintLayer(MultiBufferSource.BufferSource bufferSource, OutlineBufferSource outlineBufferSource,
												 SubmitNodeStorage.ItemSubmit submit, CallbackInfo ci) {
		if (!ImmediateState.captureItemEntityBatches
			|| !ImmediateState.capturePhotonTranslucentVfxPipelines
			|| !iris$hasTranslucencyTint(submit.tintLayers())) {
			return;
		}

		RenderPipeline pipeline = iris$findVfxCandidatePipeline(submit);
		if (pipeline != null) {
			ImmediateState.beginForcedWynncraftItemLayerSignal(pipeline);
		}
	}

	@Inject(method = "renderItem", at = @At("RETURN"))
	private void iris$endWynncraftVfxTintLayer(MultiBufferSource.BufferSource bufferSource, OutlineBufferSource outlineBufferSource,
											   SubmitNodeStorage.ItemSubmit submit, CallbackInfo ci) {
		if (ImmediateState.shouldForceCurrentItemLayerWynnSignal(iris$findVfxCandidatePipeline(submit))) {
			ImmediateState.endForcedWynncraftItemLayerSignal();
		}
	}

	@WrapOperation(method = "renderItem",
		at = @At(value = "INVOKE",
			target = "Lnet/minecraft/client/renderer/MultiBufferSource$BufferSource;getBuffer(Lnet/minecraft/client/renderer/rendertype/RenderType;)Lcom/mojang/blaze3d/vertex/VertexConsumer;"))
	private VertexConsumer iris$useIsolatedWynncraftVfxBuffer(MultiBufferSource.BufferSource bufferSource, RenderType renderType,
															 Operation<VertexConsumer> original) {
		return original.call(bufferSource, iris$wrapVfxRenderType(renderType));
	}

	@WrapOperation(method = "getFoilBuffer",
		at = @At(value = "INVOKE",
			target = "Lnet/minecraft/client/renderer/MultiBufferSource;getBuffer(Lnet/minecraft/client/renderer/rendertype/RenderType;)Lcom/mojang/blaze3d/vertex/VertexConsumer;"))
	private static VertexConsumer iris$useIsolatedWynncraftVfxFoilBuffer(MultiBufferSource bufferSource, RenderType renderType,
																		Operation<VertexConsumer> original) {
		return original.call(bufferSource, iris$wrapVfxRenderType(renderType));
	}

	@Unique
	private static RenderType iris$wrapVfxRenderType(RenderType renderType) {
		if (ImmediateState.captureItemEntityBatches
			&& ImmediateState.capturePhotonTranslucentVfxPipelines
			&& renderType != null
			&& ImmediateState.isWynncraftVfxCandidatePipeline(renderType.pipeline())
			&& ImmediateState.shouldForceCurrentItemLayerWynnSignal(renderType.pipeline())) {
			return OuterWrappedRenderType.wrapExactlyOnce("iris:wynncraft_vfx", renderType, WynncraftVfxRenderStateShard.INSTANCE);
		}
		return renderType;
	}

	/**
	 * First quad render pipeline that is a Wynncraft VFX candidate, or null. Deterministic so the
	 * HEAD/RETURN pair above agrees on which pipeline was forced.
	 */
	@Unique
	private static RenderPipeline iris$findVfxCandidatePipeline(SubmitNodeStorage.ItemSubmit submit) {
		for (BakedQuad quad : submit.quads()) {
			RenderType renderType = quad.materialInfo().itemRenderType();
			if (renderType != null && ImmediateState.isWynncraftVfxCandidatePipeline(renderType.pipeline())) {
				return renderType.pipeline();
			}
		}
		return null;
	}

	@Unique
	private static boolean iris$hasTranslucencyTint(int[] tintLayers) {
		if (tintLayers == null) {
			return false;
		}
		for (int tint : tintLayers) {
			if (ImmediateState.isWynncraftTranslucencySignalArgb(tint)) {
				return true;
			}
		}
		return false;
	}
}
