package net.irisshaders.iris.vertices;

import com.mojang.blaze3d.pipeline.RenderPipeline;
import net.minecraft.client.renderer.pipeline.RenderPipelines;
import net.minecraft.client.renderer.pipeline.variant.ItemRenderPipelineVariant;
import net.minecraft.client.renderer.rendertype.RenderType;

import java.util.Set;

/**
 * Some annoying global state needed for rendering.
 */
public class ImmediateState {
	public static final ThreadLocal<Boolean> skipExtension = ThreadLocal.withInitial(() -> false);
	public static final ThreadLocal<Boolean> entityCutoutZOffset = ThreadLocal.withInitial(() -> false);
	public static boolean isRenderingLevel = false;
	public static boolean usingTessellation = false;
	public static boolean renderWithExtendedVertexFormat = true;
	public static boolean bypass;
	public static boolean temporarilyIgnorePass;
	public static boolean safeToMultiply;
	public static boolean isRenderingBEs;

	// ====================================================================================
	// WYNNCRAFT TRANSLUCENT ENTITY DEFERRAL (per-mesh, signal-gated)
	// ====================================================================================
	// Wynncraft translucency-signal VFX: item quads whose tint carries the signal
	// (vertex color G=254, B=0) are batched under an isolated render type so the
	// Photon fallback path can shade them separately. (26.2: translucent item quads
	// already render after beginTranslucents, so the old mesh deferral is gone.)

	// When true, translucent entity draw calls are checked for the signal.
	public static boolean captureItemEntityBatches;
	// Photon disables its entities_translucent pass for this MC version. Only that fallback
	// mode uses the item-tint bridge below.
	public static boolean capturePhotonTranslucentVfxPipelines;
	// True only while a Wynncraft VFX batch (OuterWrappedRenderType "iris:wynncraft_vfx") is being
	// drawn; set by WynncraftVfxRenderStateShard. Shader override code uses this to select a
	// dedicated forward fallback shader for specific packs.
	public static boolean drawingWynncraftVfx;
	// Set only around ItemRenderer.renderItem when its tint array contains the Wynncraft
	// translucency signal. This covers item display VFX paths where the final builder
	// hook does not observe the color bytes before Photon fallback routing is needed.
	public static RenderPipeline forcedWynncraftItemLayerPipeline;
	public static boolean forcedWynncraftItemLayerSignal;
	public static int forcedWynncraftItemLayerSignalDepth;

	public static boolean isWynncraftTranslucencySignal(int r, int g, int b) {
		return g == 254 && b == 0 && r >= 1 && r <= 254;
	}

	public static boolean isWynncraftTranslucencySignalArgb(int color) {
		int r = (color >>> 16) & 0xFF;
		int g = (color >>> 8) & 0xFF;
		int b = color & 0xFF;
		return isWynncraftTranslucencySignal(r, g, b);
	}

	public static void beginForcedWynncraftItemLayerSignal(RenderPipeline pipeline) {
		forcedWynncraftItemLayerPipeline = pipeline;
		forcedWynncraftItemLayerSignal = true;
		forcedWynncraftItemLayerSignalDepth++;
	}

	public static void endForcedWynncraftItemLayerSignal() {
		if (forcedWynncraftItemLayerSignalDepth > 0) {
			forcedWynncraftItemLayerSignalDepth--;
		}
		if (forcedWynncraftItemLayerSignalDepth == 0) {
			forcedWynncraftItemLayerPipeline = null;
			forcedWynncraftItemLayerSignal = false;
		}
	}

	public static boolean shouldForceCurrentItemLayerWynnSignal(RenderPipeline pipeline) {
		return forcedWynncraftItemLayerSignalDepth > 0
			&& forcedWynncraftItemLayerSignal
			&& forcedWynncraftItemLayerPipeline == pipeline;
	}

	public static boolean isWynncraftVfxCandidatePipeline(RenderPipeline pipeline) {
		// 26.1: translucent item quads render through RenderTypes.itemTranslucent (ITEM_TRANSLUCENT);
		// ITEM_ENTITY_TRANSLUCENT_CULL no longer exists.
		// 26.3 draws the enchantment glint inline, so an enchanted VFX item goes through ITEM_TRANSLUCENT_GLINT
		// (same vertex format as ITEM_TRANSLUCENT). ITEM_TRANSLUCENT_GLINT_SPECIAL (first-person special foil,
		// wider ENTITY_GLINT_SPECIAL stride) is deliberately left out: the VFX program is compiled for ENTITY.
		// 26.4 builds item pipelines per parameters and caches them, so these match by identity like IrisPipelines does.
		return pipeline == RenderPipelines.item(new RenderPipelines.ItemParameters(ItemRenderPipelineVariant.TRANSLUCENT, null))
			|| pipeline == RenderPipelines.item(new RenderPipelines.ItemParameters(ItemRenderPipelineVariant.TRANSLUCENT_GLINT, null));
	}

	// Reset all capture state.
	public static void resetCapture() {
		captureItemEntityBatches = false;
		capturePhotonTranslucentVfxPipelines = false;
		drawingWynncraftVfx = false;
		forcedWynncraftItemLayerPipeline = null;
		forcedWynncraftItemLayerSignal = false;
		forcedWynncraftItemLayerSignalDepth = 0;
	}

	// ====================================================================================
	// WYNNCRAFT SKYBOX CPU-SIDE DETECTION
	// ====================================================================================
	// Detects skybox variant ID from item display entity textures on the CPU.
	// Works on ALL platforms including Mac (no GL 4.2 required).
	// Set from ItemStackStateLayerMixin when a skybox texture signal is found.
	// Read from IrisRenderingPipeline.finalizeLevelRendering().

	// The skybox ID detected this frame (1-8), or 0 if none detected.
	// Reset to 0 at frame start. When multiple skybox entities are detected,
	// the one with delta_y closest to -601.6 wins (the "correct" beacon height).
	private static final float SKYBOX_TARGET_DELTA_Y = -601.6f;
	public static volatile int cpuDetectedSkyboxId = 0;
	public static volatile float cpuDetectedSkyboxBestDeltaY = Float.MAX_VALUE;

	public static void noteSkyboxDetection(int id) {
		noteSkyboxDetection(id, Float.MAX_VALUE);
	}

	// Fallback: any skybox entity, used when no entity is in the preferred delta_y range.
	// Prevents detection from dropping to 0 when entities are rendered but outside range.
	public static volatile int cpuDetectedSkyboxFallbackId = 0;

	public static void noteSkyboxDetection(int id, float deltaY) {
		if (id >= 1 && id <= 8) {
			// Always track as fallback (any skybox entity is better than none)
			cpuDetectedSkyboxFallbackId = id;

			// Preferred: entities in the expected primary skybox delta_y range
			if (deltaY >= -700f && deltaY <= -550f) {
				float deviation = Math.abs(deltaY - SKYBOX_TARGET_DELTA_Y);
				float currentDeviation = Math.abs(cpuDetectedSkyboxBestDeltaY - SKYBOX_TARGET_DELTA_Y);
				if (cpuDetectedSkyboxId == 0 || deviation < currentDeviation) {
					cpuDetectedSkyboxId = id;
					cpuDetectedSkyboxBestDeltaY = deltaY;
				}
			}
		}
	}

	/** Returns the preferred (delta_y range) detection, or 0 if none in range. */
	public static int consumeSkyboxPreferred() {
		int id = cpuDetectedSkyboxId;
		cpuDetectedSkyboxId = 0;
		cpuDetectedSkyboxBestDeltaY = Float.MAX_VALUE;
		return id;
	}

	/** Returns any skybox detection (fallback), or 0 if no skybox entities rendered. */
	public static int consumeSkyboxFallback() {
		int id = cpuDetectedSkyboxFallbackId;
		cpuDetectedSkyboxFallbackId = 0;
		return id;
	}

	// ====================================================================================
	// WYNNCRAFT TRANSITION CPU-SIDE DETECTION
	// ====================================================================================
	// Detects transition screen effects from text display entities on the CPU.
	// The transition signal is a Unicode character U+E000-U+E012 rendered with
	// font "minecraft:screen/transition". When detected, the text entity is
	// suppressed and a fullscreen post-process transition is rendered instead.

	/** Atomic transition detection payload — avoids split reads across separate fields. */
	public record TransitionDetection(int type, int opacity, int color) {
		public static final TransitionDetection NONE = new TransitionDetection(0, 0, 0);
	}

	private static volatile TransitionDetection cpuDetectedTransition = TransitionDetection.NONE;

	public static void noteTransitionDetection(int type, int opacity, int color) {
		if (type >= 1 && type <= 19) {
			cpuDetectedTransition = new TransitionDetection(type, opacity, color);
		}
	}

	/** Returns and resets the detected transition as a single atomic snapshot. */
	public static TransitionDetection consumeTransitionDetection() {
		TransitionDetection d = cpuDetectedTransition;
		cpuDetectedTransition = TransitionDetection.NONE;
		return d;
	}
}
