package net.irisshaders.iris.mixin.entity_render_context;

import com.llamalad7.mixinextras.sugar.Local;
import net.irisshaders.iris.shadows.ShadowRenderingState;
import net.irisshaders.iris.vertices.ImmediateState;
import net.minecraft.client.renderer.SubmitNodeCollection;
import net.minecraft.client.resources.model.geometry.ItemQuads;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

import java.util.List;

/**
 * Wynncraft translucency signal (vertex color G=254, B=0) on ITEMS.
 * <p>
 * On 1.21.11 every item quad went through the blended {@code ITEM_ENTITY_TRANSLUCENT_CULL} render type, so the
 * alpha that EntityPatcher derives from the signal simply blended. Since 26.1 only quads whose material is
 * translucent get a blended render type and the translucent phase; a signal-tinted leather piece has a cutout
 * material, so its reduced alpha would land in a non-blending pass and render opaque. Move such submits into the
 * translucent item phase here; {@link MixinItemFeatureRenderer_VfxTranslucency} swaps the cutout sheet for the
 * translucent one when the quads are built.
 */
@Mixin(SubmitNodeCollection.class)
public class MixinSubmitNodeCollection_WynncraftTranslucency {
	@ModifyVariable(method = "submitItem", at = @At("HEAD"), argsOnly = true)
	private ItemQuads iris$routeTranslucencySignalItems(ItemQuads quads, @Local(argsOnly = true) int[] tintLayers) {
		if (!ImmediateState.captureItemEntityBatches
			|| ShadowRenderingState.areShadowsCurrentlyBeingRendered()
			|| quads == null
			|| quads.solid().isEmpty()
			|| !iris$hasTranslucencyTint(tintLayers)) {
			return quads;
		}
		return new ItemQuads(quads.all(), List.of(), quads.all());
	}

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
