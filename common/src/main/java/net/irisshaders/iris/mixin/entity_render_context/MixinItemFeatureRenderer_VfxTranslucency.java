package net.irisshaders.iris.mixin.entity_render_context;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.irisshaders.iris.Iris;
import net.irisshaders.iris.gui.option.WynncraftDebugLog;
import net.irisshaders.iris.layer.OuterWrappedRenderType;
import net.irisshaders.iris.mixinterface.RenderTypeInterface;
import net.irisshaders.iris.layer.WynncraftVfxRenderStateShard;
import net.irisshaders.iris.shadows.ShadowRenderingState;
import net.irisshaders.iris.vertices.ImmediateState;
import net.minecraft.client.renderer.Sheets;
import net.minecraft.client.renderer.feature.ItemFeatureRenderer;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.client.renderer.texture.SpriteContents;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Routes Wynncraft VFX (translucency-signal tinted item quads, and item layers too faint for the pack's own
 * program) to an isolated render type so the Photon fallback translucency path can shade them separately.
 * <p>
 * 26.2+: item quads are built by {@code ItemFeatureRenderer.prepareSubmit(Submit)} (26.3 dropped the foil flag); the
 * render type is per quad ({@code BakedQuad.MaterialInfo.itemRenderType()}) and every quad fetches
 * its builder through {@code getVertexBuilder(RenderType)}, which is wrapped below.
 */
@Mixin(ItemFeatureRenderer.class)
public class MixinItemFeatureRenderer_VfxTranslucency {
	/**
	 * True while the quads of a submit whose tint carries the translucency signal are being built: their cutout
	 * item sheet is swapped for the translucent one in {@link #iris$useIsolatedWynncraftVfxBuffer} so the alpha
	 * EntityPatcher derives from the signal actually blends (26.1+ only blends translucent materials).
	 */
	@Unique
	private static boolean iris$translucencySignalSubmit;

	@Inject(method = "prepareSubmit", at = @At("HEAD"))
	private void iris$beginWynncraftVfxTintLayer(ItemFeatureRenderer.Submit submit, CallbackInfo ci) {
		boolean mainPass = ImmediateState.captureItemEntityBatches && !ShadowRenderingState.areShadowsCurrentlyBeingRendered();
		boolean tinted = mainPass && iris$hasTranslucencyTint(submit.tintLayers());
		iris$translucencySignalSubmit = tinted;
		// To the synthesized VFX program: every tinted layer when Photon has no see-through entity program, and
		// with any Photon the layers too faint for its program (it discards under alpha 0.1). Not the item in the
		// player's own hand: that is drawn with the pack's hand programs.
		boolean fallback = (tinted && ImmediateState.capturePhotonTranslucentVfxPipelines)
			|| (mainPass && ImmediateState.captureFaintVfxLayers && !submit.displayContext().firstPerson()
				&& ImmediateState.isFaintLayer(submit.quads()));
		RenderPipeline pipeline = fallback ? iris$findVfxCandidatePipeline(submit) : null;
		if (pipeline != null) {
			ImmediateState.beginForcedWynncraftItemLayerSignal(pipeline);
		}

		if (mainPass && WynncraftDebugLog.enabled()) {
			iris$logLayer(submit, pipeline != null);
		}
	}

	// Debug log, for effects that do not show: one line when an item layer's texture turns up in the world.
	@Unique
	private static void iris$logLayer(ItemFeatureRenderer.Submit submit, boolean fallback) {
		if (submit.quads().isEmpty() || submit.quads().getFirst().materialInfo().sprite() == null) {
			return;
		}
		BakedQuad first = submit.quads().getFirst();
		SpriteContents sprite = first.materialInfo().sprite().contents();
		RenderType renderType = first.materialInfo().itemRenderType();
		String pipeline = renderType == null ? "none" : ((RenderTypeInterface) renderType).iris$getPipeline().getLocation().getPath();
		StringBuilder tints = new StringBuilder();
		int fadeLevel = 0;
		for (int tint : submit.tintLayers() == null ? new int[0] : submit.tintLayers()) {
			tints.append(tints.isEmpty() ? "" : " ").append(String.format("%06X", tint & 0xFFFFFF));
			if (ImmediateState.isWynncraftTranslucencySignalArgb(tint)) fadeLevel = (tint >>> 16) & 0xFF;
		}
		// A fade gets a line every 25 levels, not one a frame.
		if (!WynncraftDebugLog.appeared("fx-item:" + sprite.name() + pipeline + fallback + (fadeLevel / 25))) {
			return;
		}
		Iris.logger.info("[WynnIris FX] item layer texture={} {} quads={} tints=[{}] fadeLevel={} context={} pipeline={} fallbackShader={}",
			sprite.name(), ImmediateState.describeAlpha(sprite), submit.quads().size(), tints, fadeLevel, submit.displayContext(), pipeline, fallback);
	}

	@Inject(method = "prepareSubmit", at = @At("RETURN"))
	private void iris$endWynncraftVfxTintLayer(ItemFeatureRenderer.Submit submit, CallbackInfo ci) {
		iris$translucencySignalSubmit = false;
		if (ImmediateState.shouldForceCurrentItemLayerWynnSignal(iris$findVfxCandidatePipeline(submit))) {
			ImmediateState.endForcedWynncraftItemLayerSignal();
		}
	}

	@WrapOperation(method = {"prepareMainSubmit", "prepareOutlineSubmit"},
		at = @At(value = "INVOKE",
			target = "Lnet/minecraft/client/renderer/feature/ItemFeatureRenderer;getVertexBuilder(Lnet/minecraft/client/renderer/rendertype/RenderType;)Lcom/mojang/blaze3d/vertex/VertexConsumer;"))
	private VertexConsumer iris$useIsolatedWynncraftVfxBuffer(ItemFeatureRenderer instance, RenderType renderType,
															 Operation<VertexConsumer> original) {
		if (iris$translucencySignalSubmit && renderType != null) {
			renderType = iris$blendedItemSheet(renderType);
		}
		if (ImmediateState.captureItemEntityBatches
			&& !ShadowRenderingState.areShadowsCurrentlyBeingRendered()
			&& renderType != null
			&& ImmediateState.isWynncraftVfxCandidatePipeline(((RenderTypeInterface) renderType).iris$getPipeline())
			&& ImmediateState.shouldForceCurrentItemLayerWynnSignal(((RenderTypeInterface) renderType).iris$getPipeline())) {
			// One wrapper per render type: the prepared groups consolidate builders by identity, so a fresh
			// wrapper per quad would turn every VFX quad into its own draw.
			renderType = iris$vfxWrappers.computeIfAbsent(renderType,
				rt -> OuterWrappedRenderType.wrapExactlyOnce("iris:wynncraft_vfx", rt, WynncraftVfxRenderStateShard.INSTANCE));
		}

		return original.call(instance, renderType);
	}

	/**
	 * First quad render pipeline that is a Wynncraft VFX candidate, or null. Deterministic so the
	 * HEAD/RETURN pair above agrees on which pipeline was forced.
	 */
	@Unique
	private static final java.util.Map<RenderType, RenderType> iris$vfxWrappers = new java.util.IdentityHashMap<>();

	@Unique
	private static RenderPipeline iris$findVfxCandidatePipeline(ItemFeatureRenderer.Submit submit) {
		for (BakedQuad quad : submit.quads()) {
			// 26.3 picks the quad's render type from the submit's foil type (prepareMainSubmit); mirror it so
			// enchanted VFX items are detected on their glint render type instead of being skipped.
			RenderType renderType = switch (submit.foilType()) {
				case STANDARD -> quad.materialInfo().itemGlintRenderType();
				case SPECIAL -> quad.materialInfo().itemGlintSpecialRenderType();
				default -> quad.materialInfo().itemRenderType();
			};
			if (renderType != null && ImmediateState.isWynncraftVfxCandidatePipeline(((RenderTypeInterface) renderType).iris$getPipeline())) {
				return ((RenderTypeInterface) renderType).iris$getPipeline();
			}
		}
		return null;
	}

	/** Cutout item sheets -> their translucent counterparts (same atlas, blended); anything else unchanged. */
	@Unique
	private static RenderType iris$blendedItemSheet(RenderType renderType) {
		if (renderType == Sheets.cutoutItemSheet()) return Sheets.translucentItemSheet();
		if (renderType == Sheets.cutoutItemGlintSheet()) return Sheets.translucentItemGlintSheet();
		if (renderType == Sheets.cutoutItemGlintSpecialSheet()) return Sheets.translucentItemGlintSpecialSheet();
		if (renderType == Sheets.cutoutBlockItemSheet()) return Sheets.translucentBlockItemSheet();
		if (renderType == Sheets.cutoutBlockItemGlintSheet()) return Sheets.translucentBlockItemGlintSheet();
		if (renderType == Sheets.cutoutBlockItemGlintSpecialSheet()) return Sheets.translucentBlockItemGlintSpecialSheet();
		return renderType;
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
