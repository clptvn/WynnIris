package net.irisshaders.iris.mixin.entity_render_context;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Share;
import com.llamalad7.mixinextras.sugar.ref.LocalIntRef;
import com.llamalad7.mixinextras.sugar.ref.LocalRef;
import com.mojang.blaze3d.vertex.PoseStack;
import net.irisshaders.iris.mixin.texture.SpriteContentsAccessor;
import net.irisshaders.iris.mixinterface.ItemContextState;
import net.irisshaders.iris.pathways.WynncraftMountArmorOverlay;
import net.irisshaders.iris.shaderpack.materialmap.NamespacedId;
import net.irisshaders.iris.shaderpack.materialmap.WorldRenderingSettings;
import net.irisshaders.iris.uniforms.CapturedRenderingState;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.item.ItemStackRenderState;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.SolidBucketItem;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ItemStackRenderState.LayerRenderState.class)
public class ItemStackStateLayerMixin {
	@Unique
	private ItemStackRenderState parentState;

	@Shadow
	private net.minecraft.client.resources.model.geometry.ItemQuads quads;

	// Set by iris$detectSkyboxSignal at the head of submit(): this layer carries Wynncraft's skybox signal (0 = not).
	@Unique
	private int iris$skyboxId;
	// Debug log only: the sprite the signal was read from, and its centre pixel (ARGB).
	@Unique
	private net.minecraft.client.renderer.texture.SpriteContents iris$skyboxSprite;
	@Unique
	private int iris$skyboxPixel;

	@WrapOperation(method = "submit", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/SubmitNodeCollector;submitItem(Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/world/item/ItemDisplayContext;III[ILnet/minecraft/client/resources/model/geometry/ItemQuads;Lnet/minecraft/client/renderer/item/ItemStackRenderState$FoilType;)V"))
	private void iris$submitSkyboxLayer(SubmitNodeCollector collector, PoseStack poseStack, ItemDisplayContext context,
		int light, int overlay, int outline, int[] tints, net.minecraft.client.resources.model.geometry.ItemQuads layerQuads,
		ItemStackRenderState.FoilType foil, Operation<Void> original) {
		if (iris$skyboxId > 0 && iris$noteSkyboxLayer(poseStack.last().pose(), tints, layerQuads.all())) {
			return;
		}
		original.call(collector, poseStack, context, light, overlay, outline, tints, layerQuads, foil);
	}

	/**
	 * Reports a skybox layer to the pipeline and returns whether it must not be drawn. Runs where the layer is
	 * submitted, so the pose is the mesh's final model matrix and the tints carry the server's fade level.
	 */
	@Unique
	private boolean iris$noteSkyboxLayer(org.joml.Matrix4f pose, int[] tints, java.util.List<net.minecraft.client.resources.model.geometry.BakedQuad> layerQuads) {
		int shape = net.irisshaders.iris.vertices.ImmediateState.skyboxShape(pose, layerQuads);
		float alpha = net.irisshaders.iris.vertices.ImmediateState.wynncraftTintAlpha(tints);
		net.irisshaders.iris.vertices.ImmediateState.noteSkybox(iris$skyboxId, shape, alpha);

		// Under a shader pack two kinds never reach it: a layer the server has faded out (invisible in vanilla, and
		// Photon's VFX fallback would draw its raw texture), and a dome around the camera, which is the sky that
		// WynncraftSkyboxRenderer paints. Without a pack Wynncraft's own shaders draw the skybox on this mesh.
		// Flashback's green screen covering Wynncraft skies hides them all, so their pixels stay sky and get filled.
		boolean hidden = net.irisshaders.iris.compat.FlashbackSkyOverride.coversWynncraftSkies()
			|| (net.irisshaders.iris.Iris.isPackInUseQuick()
				&& (shape == net.irisshaders.iris.vertices.ImmediateState.SKYBOX_DOME
					|| alpha <= net.irisshaders.iris.vertices.ImmediateState.SKYBOX_MIN_ALPHA));

		if (net.irisshaders.iris.gui.option.WynncraftDebugLog.enabled()) {
			// The pose already includes the item's centering; undo it to get the display entity's own offset.
			org.joml.Vector3f delta = pose.transformPosition(0.5f, 0.5f, 0.5f, new org.joml.Vector3f());
			String logKey = "skybox-detect-" + iris$skyboxId + "@" + Math.round(delta.y());
			if (net.irisshaders.iris.gui.option.WynncraftDebugLog.shouldLog(logKey)) {
				var camPos = net.minecraft.client.Minecraft.getInstance().gameRenderer.mainCamera().position();
				StringBuilder tintText = new StringBuilder();
				for (int i = 0; tints != null && i < tints.length; i++) {
					tintText.append(i == 0 ? "" : ",").append(String.format("%08X", tints[i]));
				}
				float[] d = net.irisshaders.iris.vertices.ImmediateState.skyboxShapeDebug;
				net.irisshaders.iris.gui.option.WynncraftDebugLog.info(logKey,
					"[WynnIris Skybox] CPU detected skybox ID={} {} alpha={} {} world=({},{},{}) delta=({},{},{}) scale={} quads={} tints=[{}] context={}"
						+ " camera=({},{},{}) in ({},{},{})..({},{},{}) sprite={} (argb={},{},{},{})",
					iris$skyboxId, shape == net.irisshaders.iris.vertices.ImmediateState.SKYBOX_DOME ? "dome"
						: shape == net.irisshaders.iris.vertices.ImmediateState.SKYBOX_BOX ? "box" : "flat",
					String.format("%.2f", alpha), hidden ? "hidden" : "drawn",
					String.format("%.1f", camPos.x() + delta.x()), String.format("%.1f", camPos.y() + delta.y()), String.format("%.1f", camPos.z() + delta.z()),
					String.format("%.1f", delta.x()), String.format("%.1f", delta.y()), String.format("%.1f", delta.z()),
					String.format("%.1f", pose.getScale(new org.joml.Vector3f()).x()), layerQuads.size(), tintText,
					((ItemContextState) parentState).getDisplayContext(),
					String.format("%.3f", d[0]), String.format("%.3f", d[1]), String.format("%.3f", d[2]),
					String.format("%.3f", d[3]), String.format("%.3f", d[4]), String.format("%.3f", d[5]),
					String.format("%.3f", d[6]), String.format("%.3f", d[7]), String.format("%.3f", d[8]),
					iris$skyboxSprite == null ? null : iris$skyboxSprite.name(),
					(iris$skyboxPixel >> 24) & 0xFF, (iris$skyboxPixel >> 16) & 0xFF, (iris$skyboxPixel >> 8) & 0xFF, iris$skyboxPixel & 0xFF);
			}
		}
		return hidden;
	}

	@Inject(method = "<init>", at = @At("TAIL"))
	private void iris$catchParent(ItemStackRenderState itemStackRenderState, CallbackInfo ci) {
		this.parentState = itemStackRenderState;
	}

	/**
	 * CPU-side skybox detection (center pixel of each quad sprite).
	 * Runs as @ModifyVariable on the first int param (packedLight) of submit()
	 * purely for injection convenience — packedLight is returned UNCHANGED.
	 * <p>
	 * Emissivity is deliberately NOT handled here: packedLight is per-draw, so
	 * any boost applied at this level lights the WHOLE model (the "entire wolf
	 * glows" bug) instead of just the alpha-254 texels. Per-pixel emissive is
	 * handled in the patched gbuffer programs (EntityPatcher), matching the
	 * vanilla RP behavior where only the signal texels ignore scene lighting.
	 * <p>
	 * Only finds the signal. What the layer means for the sky is decided where it is submitted
	 * (iris$submitSkyboxLayer), once its final pose and tints are known.
	 */
	@ModifyVariable(
		method = "submit(Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/SubmitNodeCollector;III)V",
		at = @At("HEAD"),
		ordinal = 0,
		argsOnly = true
	)
	private int iris$detectSkyboxSignal(int packedLight) {
		iris$skyboxId = 0;
		if (quads == null || quads.isEmpty()) return packedLight;

		try {
			TextureAtlasSprite previous = null;
			for (var quad : quads.all()) {
				var sprite = quad.materialInfo().sprite();
				if (sprite == null || sprite == previous) continue;
				var contents = sprite.contents();
				if (contents == null) continue;
				var image = ((SpriteContentsAccessor) contents).getOriginalImage();
				if (image == null) continue;
				int w = contents.width();
				int h = contents.height();
				if (w < 1 || h < 1) continue;

				// NativeImage.getPixel returns ARGB format
				int pixel = image.getPixel(w / 2, h / 2);
				previous = sprite;
				int a = (pixel >> 24) & 0xFF;
				int g = (pixel >> 8) & 0xFF;
				int b = (pixel >> 0) & 0xFF;

				if (g == 251 && a == 254 && b >= 1 && b <= 9) {
					// Skybox signal — first valid wins
					iris$skyboxId = b;
					iris$skyboxSprite = contents;
					iris$skyboxPixel = pixel;
					break;
				}
			}
		} catch (Exception e) {
			net.irisshaders.iris.gui.option.WynncraftDebugLog.info("signal-error",
				"[WynnIris] Signal detection error: {}", e.toString());
		}

		return packedLight;
	}

	@Unique
	private boolean iris$isHandDisplayContext() {
		ItemDisplayContext displayContext = ((ItemContextState) parentState).getDisplayContext();
		return displayContext == ItemDisplayContext.FIRST_PERSON_LEFT_HAND
			|| displayContext == ItemDisplayContext.FIRST_PERSON_RIGHT_HAND
			|| displayContext == ItemDisplayContext.THIRD_PERSON_LEFT_HAND
			|| displayContext == ItemDisplayContext.THIRD_PERSON_RIGHT_HAND;
	}

	@Inject(method = "submit", at = @At("HEAD"))
	private void onRender(PoseStack poseStack, SubmitNodeCollector submitNodeCollector, int i, int j, int k, CallbackInfo ci, @Share("lastBState") LocalIntRef ref, @Share("wynnLayerCtx") LocalRef<ItemDisplayContext> ctxRef) {
		ref.set(CapturedRenderingState.INSTANCE.getCurrentRenderedBlockEntity());
		ctxRef.set(WynncraftMountArmorOverlay.currentLayerDisplayContext());
		WynncraftMountArmorOverlay.setCurrentLayerDisplayContext(((ItemContextState) parentState).getDisplayContext());
		CapturedRenderingState.INSTANCE.setCurrentRenderedItemInHand(iris$isHandDisplayContext());
		CapturedRenderingState.INSTANCE.setCurrentRenderedItemSkipsItemTint(false);
		iris$setupId(((ItemContextState) parentState).getDisplayItem(), ((ItemContextState) parentState).getDisplayItemModel());
	}

	@Inject(method = "submit", at = @At(value = "INVOKE", target = "Lcom/mojang/blaze3d/vertex/PoseStack;popPose()V"))
	private void iris$submitWynncraftMountArmorOverlays(PoseStack poseStack, SubmitNodeCollector submitNodeCollector, int packedLight, int packedOverlay, int color, CallbackInfo ci) {
		ItemContextState itemContext = (ItemContextState) parentState;
		WynncraftMountArmorOverlay.submitItemLayerOverlays(
			poseStack,
			submitNodeCollector,
			packedLight,
			packedOverlay,
			quads.all(),
			itemContext.getDisplayContext(),
			itemContext.getDisplayItemModel()
		);
	}

	@Inject(method = "submit", at = @At("TAIL"))
	private void onRenderEnd(PoseStack poseStack, SubmitNodeCollector submitNodeCollector, int i, int j, int k, CallbackInfo ci, @Share("lastBState") LocalIntRef ref, @Share("wynnLayerCtx") LocalRef<ItemDisplayContext> ctxRef) {
		CapturedRenderingState.INSTANCE.setCurrentBlockEntity(ref.get());
		WynncraftMountArmorOverlay.setCurrentLayerDisplayContext(ctxRef.get());
		CapturedRenderingState.INSTANCE.setCurrentRenderedItem(0);
		CapturedRenderingState.INSTANCE.setCurrentRenderedItemInHand(false);
		CapturedRenderingState.INSTANCE.setCurrentRenderedItemSkipsItemTint(false);
	}

	@Unique
	private void iris$setupId(Item item, Identifier modelId) {
		if (WorldRenderingSettings.INSTANCE.getItemIds() == null)
			return;

		if (item instanceof BlockItem blockItem && !(item instanceof SolidBucketItem)) {
			if (WorldRenderingSettings.INSTANCE.getBlockStateIds() == null)
				return;

			CapturedRenderingState.INSTANCE.setCurrentBlockEntity(1);
			CapturedRenderingState.INSTANCE.setCurrentRenderedItemSkipsItemTint(blockItem.getBlock().defaultBlockState().getLightEmission() > 0);

			CapturedRenderingState.INSTANCE.setCurrentRenderedItem(WorldRenderingSettings.INSTANCE.getBlockStateIds().getOrDefault(blockItem.getBlock().defaultBlockState(), 0));
		} else {
			Identifier location = modelId != null ? modelId : BuiltInRegistries.ITEM.getKey(item);

			CapturedRenderingState.INSTANCE.setCurrentRenderedItem(
				WorldRenderingSettings.INSTANCE.getItemIds().applyAsInt(new NamespacedId(location.getNamespace(), location.getPath())));
		}
	}
}
