package net.irisshaders.iris.vertices;

import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.MeshData;
import net.irisshaders.iris.mixin.texture.SpriteContentsAccessor;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.client.renderer.block.model.BakedQuad;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.client.renderer.texture.SpriteContents;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.joml.Vector3fc;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;

/**
 * Some annoying global state needed for rendering.
 */
public class ImmediateState {
	public static final ThreadLocal<Boolean> skipExtension = ThreadLocal.withInitial(() -> false);
	public static boolean isRenderingLevel = false;
	public static boolean usingTessellation = false;
	public static boolean renderWithExtendedVertexFormat = true;
	public static boolean bypass;
	public static boolean temporarilyIgnorePass;
	public static boolean safeToMultiply;
	public static boolean isRenderingBEs;

	// ====================================================================================
	// WYNNCRAFT TRANSLUCENT ENTITY DEFERRAL (per item layer)
	// ====================================================================================
	// Minecraft 1.21.11 draws translucent item layers before beginTranslucents(), so before the pack has finished
	// its sky and before the Wynncraft skybox is painted; the pack's unfinished sky then shows through them.
	// Layers that really are see-through (the Wynncraft translucency tint, G=254 B=0, or a see-through texture)
	// are held back and drawn after beginTranslucents(). Everything else draws immediately as normal.

	// True during the main pass of a shader pack: item layers are checked and held back.
	public static boolean captureItemEntityBatches;
	// The BufferSource being tracked (to avoid affecting other buffer sources).
	public static Object captureSource;
	// Builders whose current batch contains the Wynncraft translucency signal. Reset per flush.
	public static final Set<BufferBuilder> buildersWithWynnSignal = Collections.newSetFromMap(new IdentityHashMap<>());
	// BufferBuilder currently being flushed by BufferSource.endBatch.
	public static BufferBuilder flushingBuilder;
	// True only while replaying deferred Wynncraft VFX batches. Shader override code
	// can use this to select a dedicated forward fallback shader for specific packs.
	public static boolean drawingDeferredWynncraftVfx;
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
		return pipeline == RenderPipelines.ITEM_ENTITY_TRANSLUCENT_CULL;
	}

	// Wynncraft also draws effects (crate glows, auras) with a see-through texture and no translucency tint.
	// Whether a texture is see-through is worked out once per sprite.
	private static final Map<SpriteContents, Boolean> seeThroughSprites = new WeakHashMap<>();

	/**
	 * Whether an item layer is drawn mostly with see-through textures, so it has to be blended to look right.
	 * In Wynncraft's pack models are almost always all one or the other; a weapon skin with a couple of glowing
	 * faces stays solid.
	 */
	public static boolean isSeeThroughLayer(List<BakedQuad> quads) {
		// ponytail: the quads are only counted when the first one is see-through, so a solid model costs one
		// lookup. That misses a layer that starts solid but is mostly see-through (at most 6 of the 27,807 models
		// in Wynncraft's pack), which then draws solid as before. Count every layer if one of those matters.
		if (quads.isEmpty() || !isSeeThroughQuad(quads.getFirst())) {
			return false;
		}
		int seeThrough = 0;
		for (BakedQuad quad : quads) {
			if (isSeeThroughQuad(quad)) seeThrough++;
		}
		return seeThrough * 2 >= quads.size();
	}

	private static boolean isSeeThroughQuad(BakedQuad quad) {
		SpriteContents contents = quad.sprite() == null ? null : quad.sprite().contents();
		return contents != null && seeThroughSprites.computeIfAbsent(contents, ImmediateState::isSeeThroughSprite);
	}

	/**
	 * At least half of the texels Wynncraft's shader draws (it discards only alpha 0) are part-transparent. That
	 * includes textures drawn wholly at alpha 25 or less. Alpha 250 and up counts as opaque: Wynncraft uses
	 * 251-254 as markers (shadeless, interface, world, emissive).
	 */
	private static boolean isSeeThroughSprite(SpriteContents contents) {
		try {
			NativeImage image = ((SpriteContentsAccessor) contents).getOriginalImage();
			if (image == null) return false;
			int visible = 0, partial = 0;
			for (int y = 0; y < image.getHeight(); y++) {
				for (int x = 0; x < image.getWidth(); x++) {
					int alpha = image.getPixel(x, y) >>> 24;
					if (alpha >= 1) {
						visible++;
						if (alpha < 250) partial++;
					}
				}
			}
			return visible > 0 && partial * 2 >= visible;
		} catch (RuntimeException e) {
			return false;
		}
	}

	/** Debug log: the alpha range of the texels Wynncraft's shader draws, and how many are part-transparent. */
	public static String describeAlpha(SpriteContents contents) {
		try {
			NativeImage image = ((SpriteContentsAccessor) contents).getOriginalImage();
			if (image == null) return "alpha=?";
			int min = 255, max = 0, visible = 0, partial = 0;
			for (int y = 0; y < image.getHeight(); y++) {
				for (int x = 0; x < image.getWidth(); x++) {
					int alpha = image.getPixel(x, y) >>> 24;
					if (alpha >= 1) {
						visible++;
						min = Math.min(min, alpha);
						max = Math.max(max, alpha);
						if (alpha < 250) partial++;
					}
				}
			}
			return visible == 0 ? "alpha=none" : "alpha=" + min + ".." + max + " partTransparent=" + (100 * partial / visible) + "%";
		} catch (RuntimeException e) {
			return "alpha=?";
		}
	}

	// Queue of deferred mesh draws (signal-containing batches held until beginTranslucents).
	public record DeferredDraw(RenderType renderType, MeshData meshData) {}
	public static final List<DeferredDraw> deferredDraws = new ArrayList<>();

	// Flush all deferred draws (called at beginTranslucents).
	public static void flushDeferredDraws() {
		boolean previous = drawingDeferredWynncraftVfx;
		drawingDeferredWynncraftVfx = true;
		try {
			for (DeferredDraw draw : deferredDraws) {
				draw.renderType.draw(draw.meshData);
			}
		} finally {
			drawingDeferredWynncraftVfx = previous;
			deferredDraws.clear();
		}
	}

	// Close and discard any leftover deferred draws (cleanup/error path).
	public static void clearDeferredDraws() {
		for (DeferredDraw draw : deferredDraws) {
			draw.meshData.close();
		}
		deferredDraws.clear();
	}

	// Reset all capture state.
	public static void resetCapture() {
		captureItemEntityBatches = false;
		captureSource = null;
		buildersWithWynnSignal.clear();
		flushingBuilder = null;
		drawingDeferredWynncraftVfx = false;
		forcedWynncraftItemLayerPipeline = null;
		forcedWynncraftItemLayerSignal = false;
		forcedWynncraftItemLayerSignalDepth = 0;
	}

	// ====================================================================================
	// WYNNCRAFT SKYBOX CPU-SIDE DETECTION
	// ====================================================================================
	// ItemStackStateLayerMixin notes every skybox layer it submits (texture signal G=251, A=254, B=id);
	// IrisRenderingPipeline.finalizeLevelRendering() consumes the frame's result.
	//
	// Per skybox id (1-9): how visible the most visible mesh of that id is, taken from the fade level the server
	// puts in the tint (1 = opaque, 0 = faded out but still loaded), or -1 when none was seen.
	// Domes have the camera inside them, so they are the sky. Boxes are closed meshes seen from outside (a
	// cutscene backdrop), which can stand in as the sky when no dome is around the camera. Planes (rifts) are neither.
	public static final int SKYBOX_FLAT = 0, SKYBOX_BOX = 1, SKYBOX_DOME = 2;
	// At or below this the server has faded the skybox out (level 99+): it is invisible, not a skybox to show.
	public static final float SKYBOX_MIN_ALPHA = 0.01f;
	// Debug log only, from the last skyboxShape() call: camera xyz in model space, then the mesh's min and max xyz.
	public static final float[] skyboxShapeDebug = new float[9];
	private static final float[] skyboxDomeAlpha = new float[10];
	private static final float[] skyboxBoxAlpha = new float[10];
	private static final Matrix4f skyboxInverse = new Matrix4f();
	private static final Vector3f skyboxCamera = new Vector3f();

	static {
		Arrays.fill(skyboxDomeAlpha, -1.0f);
		Arrays.fill(skyboxBoxAlpha, -1.0f);
	}

	/**
	 * How the camera sits relative to a skybox mesh. {@code pose} is the mesh's model matrix relative to the
	 * camera, so the camera is its origin: bring that into model space and compare it with the mesh's bounds.
	 * A dome that just spawned at scale 0 has no inverse and counts as flat.
	 */
	public static int skyboxShape(Matrix4f pose, List<BakedQuad> quads) {
		float minX = Float.MAX_VALUE, minY = Float.MAX_VALUE, minZ = Float.MAX_VALUE;
		float maxX = -Float.MAX_VALUE, maxY = -Float.MAX_VALUE, maxZ = -Float.MAX_VALUE;
		for (BakedQuad quad : quads) {
			for (int i = 0; i < BakedQuad.VERTEX_COUNT; i++) {
				Vector3fc p = quad.position(i);
				minX = Math.min(minX, p.x());
				minY = Math.min(minY, p.y());
				minZ = Math.min(minZ, p.z());
				maxX = Math.max(maxX, p.x());
				maxY = Math.max(maxY, p.y());
				maxZ = Math.max(maxZ, p.z());
			}
		}
		Vector3f cam = pose.invert(skyboxInverse).getTranslation(skyboxCamera);
		float[] d = skyboxShapeDebug;
		d[0] = cam.x; d[1] = cam.y; d[2] = cam.z;
		d[3] = minX; d[4] = minY; d[5] = minZ;
		d[6] = maxX; d[7] = maxY; d[8] = maxZ;
		if (!cam.isFinite() || maxX - minX < 1.0e-4f || maxY - minY < 1.0e-4f || maxZ - minZ < 1.0e-4f) {
			return SKYBOX_FLAT;
		}
		boolean inside = cam.x >= minX && cam.x <= maxX && cam.y >= minY && cam.y <= maxY && cam.z >= minZ && cam.z <= maxZ;
		return inside ? SKYBOX_DOME : SKYBOX_BOX;
	}

	/** Visibility left by a Wynncraft translucency tint (G=254, B=0, R=level): 1 = opaque, 0 from level 100 up. */
	public static float wynncraftTintAlpha(int[] tints) {
		if (tints != null) {
			for (int tint : tints) {
				if (isWynncraftTranslucencySignalArgb(tint)) {
					return Math.max(0.0f, 1.0f - ((tint >>> 16) & 0xFF) / 100.0f);
				}
			}
		}
		return 1.0f;
	}

	public static void noteSkybox(int id, int shape, float alpha) {
		if (id < 1 || id > 9 || shape == SKYBOX_FLAT) return;
		float[] alphas = shape == SKYBOX_DOME ? skyboxDomeAlpha : skyboxBoxAlpha;
		alphas[id] = Math.max(alphas[id], alpha);
	}

	/** Copies this frame's detections out (index = skybox id, -1 = not seen) and starts the next frame. */
	public static void consumeSkyboxes(float[] domes, float[] boxes) {
		System.arraycopy(skyboxDomeAlpha, 0, domes, 0, skyboxDomeAlpha.length);
		System.arraycopy(skyboxBoxAlpha, 0, boxes, 0, skyboxBoxAlpha.length);
		Arrays.fill(skyboxDomeAlpha, -1.0f);
		Arrays.fill(skyboxBoxAlpha, -1.0f);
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
