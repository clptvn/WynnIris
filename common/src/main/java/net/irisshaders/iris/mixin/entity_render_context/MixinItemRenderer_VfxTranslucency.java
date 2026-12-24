package net.irisshaders.iris.mixin.entity_render_context;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.irisshaders.iris.Iris;
import net.irisshaders.iris.gui.option.WynncraftDebugLog;
import net.irisshaders.iris.layer.OuterWrappedRenderType;
import net.irisshaders.iris.layer.WynncraftVfxRenderStateShard;
import net.irisshaders.iris.shadows.ShadowRenderingState;
import net.irisshaders.iris.vertices.ImmediateState;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.block.model.BakedQuad;
import net.minecraft.client.renderer.entity.ItemRenderer;
import net.minecraft.client.renderer.item.ItemStackRenderState;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.client.renderer.texture.SpriteContents;
import net.minecraft.world.item.ItemDisplayContext;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.List;

@Mixin(ItemRenderer.class)
public class MixinItemRenderer_VfxTranslucency {
	@Inject(method = "renderItem", at = @At("HEAD"))
	private static void iris$beginWynncraftVfxTintLayer(ItemDisplayContext displayContext, PoseStack poseStack,
													   MultiBufferSource bufferSource, int packedLight, int packedOverlay,
													   int[] tintLayers, List<BakedQuad> quads, RenderType renderType,
													   ItemStackRenderState.FoilType foilType, CallbackInfo ci) {
		boolean heldBack = ImmediateState.captureItemEntityBatches
			&& renderType != null
			&& ImmediateState.isWynncraftVfxCandidatePipeline(renderType.pipeline())
			&& (iris$hasTranslucencyTint(tintLayers) || ImmediateState.isSeeThroughLayer(quads));

		if (WynncraftDebugLog.enabled() && ImmediateState.isRenderingLevel && !ShadowRenderingState.areShadowsCurrentlyBeingRendered()) {
			iris$logLayer(displayContext, tintLayers, quads, renderType, heldBack);
		}

		if (heldBack) {
			ImmediateState.beginForcedWynncraftItemLayerSignal(renderType.pipeline());
		}
	}

	// Debug log, for effects that do not show: one line when an item layer's texture turns up in the world.
	@Unique
	private static void iris$logLayer(ItemDisplayContext context, int[] tintLayers, List<BakedQuad> quads, RenderType renderType, boolean heldBack) {
		if (quads.isEmpty() || quads.getFirst().sprite() == null) {
			return;
		}
		SpriteContents sprite = quads.getFirst().sprite().contents();
		String pipeline = renderType == null ? "none" : renderType.pipeline().getLocation().getPath();
		StringBuilder tints = new StringBuilder();
		int fadeLevel = 0;
		for (int tint : tintLayers == null ? new int[0] : tintLayers) {
			tints.append(tints.isEmpty() ? "" : " ").append(String.format("%06X", tint & 0xFFFFFF));
			if (ImmediateState.isWynncraftTranslucencySignalArgb(tint)) fadeLevel = (tint >>> 16) & 0xFF;
		}
		// A fade gets a line every 25 levels, not one a frame.
		if (!WynncraftDebugLog.appeared("fx-item:" + sprite.name() + pipeline + heldBack + (fadeLevel / 25))) {
			return;
		}
		Iris.logger.info("[WynnIris FX] item layer texture={} {} quads={} tints=[{}] fadeLevel={} context={} pipeline={} heldBack={}",
			sprite.name(), ImmediateState.describeAlpha(sprite), quads.size(), tints, fadeLevel, context, pipeline, heldBack);
	}

	@Inject(method = "renderItem", at = @At("RETURN"))
	private static void iris$endWynncraftVfxTintLayer(ItemDisplayContext displayContext, PoseStack poseStack,
													 MultiBufferSource bufferSource, int packedLight, int packedOverlay,
													 int[] tintLayers, List<BakedQuad> quads, RenderType renderType,
													 ItemStackRenderState.FoilType foilType, CallbackInfo ci) {
		if (ImmediateState.shouldForceCurrentItemLayerWynnSignal(renderType == null ? null : renderType.pipeline())) {
			ImmediateState.endForcedWynncraftItemLayerSignal();
		}
	}

	@WrapOperation(method = {"getFoilBuffer", "getSpecialFoilBuffer"},
		at = @At(value = "INVOKE",
			target = "Lnet/minecraft/client/renderer/MultiBufferSource;getBuffer(Lnet/minecraft/client/renderer/rendertype/RenderType;)Lcom/mojang/blaze3d/vertex/VertexConsumer;"))
	private static VertexConsumer iris$useIsolatedWynncraftVfxBuffer(MultiBufferSource bufferSource, RenderType renderType,
																	 Operation<VertexConsumer> original) {
		if (ImmediateState.captureItemEntityBatches
			&& renderType != null
			&& ImmediateState.isWynncraftVfxCandidatePipeline(renderType.pipeline())
			&& ImmediateState.shouldForceCurrentItemLayerWynnSignal(renderType.pipeline())) {
			renderType = OuterWrappedRenderType.wrapExactlyOnce("iris:wynncraft_vfx", renderType, WynncraftVfxRenderStateShard.INSTANCE);
		}

		return original.call(bufferSource, renderType);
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
