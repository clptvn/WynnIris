package net.irisshaders.iris.pipeline;

import com.google.common.collect.ImmutableList;
import com.google.common.collect.ImmutableSet;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.textures.GpuSampler;
import com.mojang.renderpearl.api.textures.GpuTexture;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import com.mojang.blaze3d.vertex.VertexFormat;
import it.unimi.dsi.fastutil.objects.Object2ObjectMap;
import it.unimi.dsi.fastutil.objects.Object2ObjectMaps;
import net.irisshaders.iris.Iris;
import net.irisshaders.iris.ambience.AmbienceRenderTargetPool;
import net.irisshaders.iris.ambience.AmbienceSwitchTiming;
import net.irisshaders.iris.compat.dh.DHCompat;
import net.irisshaders.iris.features.FeatureFlags;
import net.irisshaders.iris.gl.GLDebug;
import net.irisshaders.iris.gl.IrisRenderSystem;
import net.irisshaders.iris.gl.blending.AlphaTest;
import net.irisshaders.iris.gl.blending.BlendMode;
import net.irisshaders.iris.gl.blending.BlendModeFunction;
import net.irisshaders.iris.gl.blending.BlendModeOverride;
import net.irisshaders.iris.gui.option.WynncraftDebugLog;
import net.irisshaders.iris.pathways.WynncraftBiomeFogRenderer;
import net.irisshaders.iris.pathways.WynncraftSkyboxRenderer;
import net.irisshaders.iris.pathways.WynncraftTransitionRenderer;
import net.irisshaders.iris.uniforms.CameraUniforms;
import net.irisshaders.iris.uniforms.MatrixUniforms;
import net.irisshaders.iris.vertices.ImmediateState;
import net.irisshaders.iris.gl.buffer.ShaderStorageBufferHolder;
import net.irisshaders.iris.gl.image.ImageHolder;
import net.irisshaders.iris.gl.sampler.GlSampler;
import net.irisshaders.iris.gl.sampler.SamplerHolder;
import net.irisshaders.iris.gl.shader.ShaderCompileException;
import net.irisshaders.iris.gl.state.FogMode;
import net.irisshaders.iris.gl.state.ShaderAttributeInputs;
import net.irisshaders.iris.gl.texture.DepthBufferFormat;
import net.irisshaders.iris.gl.texture.TextureType;
import net.irisshaders.iris.gui.option.IrisVideoSettings;
import net.irisshaders.iris.helpers.FakeChainedJsonException;
import net.irisshaders.iris.helpers.OptionalBoolean;
import net.irisshaders.iris.helpers.Tri;
import net.irisshaders.iris.layer.GbufferPrograms;
import net.irisshaders.iris.mixin.LevelRendererAccessor;
import net.irisshaders.iris.pathways.CenterDepthSampler;
import net.irisshaders.iris.pathways.HorizonRenderer;
import net.irisshaders.iris.pathways.colorspace.ColorSpace;
import net.irisshaders.iris.pathways.colorspace.ColorSpaceConverter;
import net.irisshaders.iris.pathways.colorspace.ColorSpaceFragmentConverter;
import net.irisshaders.iris.pbr.TextureTracker;
import net.irisshaders.iris.pbr.format.TextureFormat;
import net.irisshaders.iris.pbr.format.TextureFormatLoader;
import net.irisshaders.iris.pbr.texture.PBRTextureHolder;
import net.irisshaders.iris.pbr.texture.PBRTextureManager;
import net.irisshaders.iris.pbr.texture.PBRType;
import net.irisshaders.iris.pipeline.programs.ComputeProgram;
import net.irisshaders.iris.pipeline.programs.ExtendedShader;
import net.irisshaders.iris.pipeline.programs.ShaderCreator;
import net.irisshaders.iris.pipeline.programs.ShaderKey;
import net.irisshaders.iris.pipeline.programs.ShaderLoadingMap;
import net.irisshaders.iris.pipeline.programs.ShaderMap;
import net.irisshaders.iris.pipeline.programs.ShaderSupplier;
import net.irisshaders.iris.pipeline.transform.Patch;
import net.irisshaders.iris.pipeline.transform.ShaderPrinter;
import net.irisshaders.iris.pipeline.transform.TransformPatcher;
import net.irisshaders.iris.samplers.CustomTextureSamplerInterceptor;
import net.irisshaders.iris.samplers.IrisImages;
import net.irisshaders.iris.samplers.IrisSamplers;
import net.irisshaders.iris.samplers.PackSamplers;
import net.irisshaders.iris.samplers.ProgramSamplers;
import net.irisshaders.iris.shaderpack.FilledIndirectPointer;
import net.irisshaders.iris.shaderpack.ImageInformation;
import net.irisshaders.iris.shaderpack.ShaderPack;
import net.irisshaders.iris.shaderpack.loading.ProgramArrayId;
import net.irisshaders.iris.shaderpack.loading.ProgramId;
import net.irisshaders.iris.shaderpack.materialmap.BlockMaterialMapping;
import net.irisshaders.iris.shaderpack.materialmap.WorldRenderingSettings;
import net.irisshaders.iris.shaderpack.programs.ComputeSource;
import net.irisshaders.iris.shaderpack.programs.ProgramFallbackResolver;
import net.irisshaders.iris.shaderpack.programs.ProgramSet;
import net.irisshaders.iris.shaderpack.programs.ProgramSource;
import net.irisshaders.iris.shaderpack.properties.CloudSetting;
import net.irisshaders.iris.shaderpack.properties.PackDirectives;
import net.irisshaders.iris.shaderpack.properties.PackShadowDirectives;
import net.irisshaders.iris.shaderpack.properties.ParticleRenderingSettings;
import net.irisshaders.iris.shaderpack.texture.TextureStage;
import net.irisshaders.iris.shadows.ShadowCompositeRenderer;
import net.irisshaders.iris.shadows.ShadowRenderTargets;
import net.irisshaders.iris.shadows.ShadowRenderer;
import net.irisshaders.iris.shadows.ShadowRenderingState;
import net.irisshaders.iris.targets.Blaze3dRenderTargetExt;
import net.irisshaders.iris.targets.BufferFlipper;
import net.irisshaders.iris.targets.ClearPass;
import net.irisshaders.iris.targets.ClearPassCreator;
import net.irisshaders.iris.targets.CustomImage;
import net.irisshaders.iris.targets.RenderFramebuffer;
import net.irisshaders.iris.targets.RenderTargetMipmapState;
import net.irisshaders.iris.targets.RenderTargets;
import net.irisshaders.iris.targets.WorldRenderTargets;
import net.irisshaders.iris.targets.backed.NativeImageBackedSingleColorTexture;
import net.irisshaders.iris.uniforms.CapturedRenderingState;
import net.irisshaders.iris.uniforms.CommonUniforms;
import net.irisshaders.iris.uniforms.FrameUpdateNotifier;
import net.irisshaders.iris.uniforms.VanillaUniforms;
import net.irisshaders.iris.uniforms.buffer.FrameUniforms;
import net.irisshaders.iris.uniforms.builtin.BuiltinReplacementUniforms;
import net.irisshaders.iris.uniforms.custom.CustomUniforms;
import net.irisshaders.iris.vertices.sodium.terrain.FormatAnalyzer;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.TextureFilteringMethod;
import net.minecraft.client.gui.components.debug.DebugScreenDisplayer;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.client.renderer.texture.TextureHandle;
import net.minecraft.world.level.dimension.DimensionType;
import org.apache.commons.lang3.StringUtils;
import org.jetbrains.annotations.Nullable;
import org.joml.Vector3d;
import org.joml.Vector4f;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;
import java.util.function.Supplier;

public class IrisRenderingPipeline implements WorldRenderingPipeline, ShaderRenderingPipeline {
	// Photon has no gbuffers_entities_translucent, so Wynncraft translucency-signal items fall back to a
	// synthesized program that writes premultiplied color into Photon's translucent overlay (colortex13).
	private static final int WYNNCRAFT_PHOTON_VFX_TRANSLUCENT_BUFFER = 13;
	private static final int PHOTON_CLOUD_HISTORY_TARGET = 11;
	private static final int PHOTON_CLOUD_DATA_TARGET = 12;
	private static final Vector4f PHOTON_CLOUD_HISTORY_NO_OCCLUSION_CLEAR = new Vector4f(0.0F, 0.0F, 0.0F, 1.0F);
	private static final Vector4f PHOTON_CLOUD_DATA_FAR_CLEAR = new Vector4f(65504.0F, 0.0F, 0.0F, 0.0F);
	private static final int[] MAIN_COLOR_DRAW_BUFFER = new int[]{0};
	private static final int[] WYNNCRAFT_PHOTON_VFX_DRAW_BUFFER = new int[]{WYNNCRAFT_PHOTON_VFX_TRANSLUCENT_BUFFER};
	private static final BlendModeOverride WYNNCRAFT_PHOTON_VFX_BLEND = new BlendModeOverride(new BlendMode(
		BlendModeFunction.ONE.getGlId(),
		BlendModeFunction.ONE_MINUS_SRC_ALPHA.getGlId(),
		BlendModeFunction.ONE.getGlId(),
		BlendModeFunction.ONE_MINUS_SRC_ALPHA.getGlId()));

	private static final float[][] SKYBOX_FOG_COLORS = {
		null,                          // 0: unused
		null,                          // 1: Memory Mist (light, no darkening)
		null,                          // 2: Memory Fog (light, no darkening)
		{0.05f, 0.05f, 0.05f},        // 3: Stormy (near-black)
		{0.10f, 0.02f, 0.02f},        // 4: War Surface (dark red)
		{0.05f, 0.05f, 0.05f},        // 5: War Heights (near-black)
		null,                          // 6: Light (bright, no darkening)
		{0.08f, 0.02f, 0.02f},        // 7: Red Lightning (dark red)
		{0.0f, 0.0f, 0.0f},           // 8: Solid Black
		{0.055f, 0.04f, 0.125f},      // 9: Void (dark violet)
	};
	// How closely the opacity follows the server's fade level: the level arrives in 20 Hz steps, this smooths them.
	private static final float SKYBOX_FOLLOW_TAU = 0.15f;
	// A skybox that vanished while still visible (lag, culling, or one the server never fades) is held this long
	// in case it comes back, then faded with this time constant. Tune these two if dropouts still show.
	private static final long SKYBOX_DROP_HOLD_MS = 1500;
	private static final float SKYBOX_DROP_FADE_TAU = 0.4f;
	// A new skybox id must be detected this many frames in a row before the display switches.
	private static final int SKYBOX_SWITCH_FRAMES = 3;

	// Skybox state, read by CommonUniforms (iris_wynncraftPrimarySkyboxId and friends) and MixinFogRenderer.
	public static int displayedSkyboxId = 0;
	// The shown skybox's visibility (its server fade level, 1 = opaque) when its mesh was last seen, and when.
	private static float skyboxSeenAlpha = 0.0f;
	private static long skyboxSeenMs = 0;
	// The shown skybox vanished while still visible and is being held.
	private static boolean skyboxLost = false;
	// Debug log only: the visibility last written to the log, so a fade logs each 10% step.
	private static float skyboxLoggedAlpha = 0.0f;
	// Debug log: the far terrain line as last printed, and when it was last worked out.
	private static String skyboxLoggedFarTerrain = "";
	private static long skyboxFarTerrainCheckedMs = 0;
	// This frame's detections per skybox id, see ImmediateState.consumeSkyboxes.
	private static final float[] skyboxDomes = new float[10];
	private static final float[] skyboxBoxes = new float[10];
	public static float skyboxFadeOpacity = 0.0f;
	// Fog color override for dark skyboxes, blended into vanilla fog by MixinFogRenderer.
	public static float[] skyboxFogColor = null;
	public static float skyboxFogBlendFactor = 0.0f;
	// Mist Woods close fog, set by MixinFogRenderer while the camera is in mushroom_fields.
	public static volatile boolean biomeFogActive = false;
	public static volatile float biomeFogStart = 0.0f;
	public static volatile float biomeFogEnd = 0.0f;

	// Ambience switches show the previous frame for a frame while the new profile's history settles.
	private static int ambiencePresentationMaskFrames;
	@Nullable
	private static GpuTexture ambiencePreviousFrame;
	private static boolean ambiencePreviousFrameReady;

	@Nullable
	private final AmbienceRenderTargetPool ambiencePool;
	@Nullable
	private final AmbienceRenderTargetPool.Allocation ambiencePoolAllocation;
	private final List<AmbienceRenderTargetPool.ResourceRef> ambienceCustomImageRefs = new ArrayList<>();
	private final boolean wynncraftPhotonShaderPack;
	private final boolean wynncraftFallbackVfxTranslucency;
	private final boolean wynncraftSolidEntityTranslucents;
	// What the skybox paint raises its colours to for this pack: see PaintExponent in WynncraftSkyboxRenderer.
	private final float wynncraftSkyPaintExponent;
	private final WynncraftBiomeFogRenderer wynncraftBiomeFogRenderer;
	private final WynncraftSkyboxRenderer wynncraftSkyboxRenderer;
	private final WynncraftTransitionRenderer wynncraftTransitionRenderer;
	private boolean runSetupComputesOnNextFrame;
	private int ambiencePhotonCloudHistoryReseedFrames;
	private long lastSkyboxFrameMs = 0;
	private int candidateSkyboxId = 0;
	private int candidateFrameCount = 0;
	private float biomeFogOpacity = 0.0f;
	// Mist Woods fog depth: opaque terrain plus translucent entities, without translucent terrain. 26.4 draws
	// translucent entities after the opaque-depth copy (depthtex1), so fogging by that copy alone treated the
	// mounted player's limbs, armor overlay and other translucent mobs as the ground behind them.
	private AmbienceRenderTargetPool.PostTexture biomeFogDepth;
	private GpuTextureView biomeFogDepthView;
	private boolean biomeFogDepthReady;
	private final RenderTargets renderTargets;
	private final PackSamplers packSamplers;
	private final ShaderMap shaderMap;
	private int pipelineVersion = -1;
	private final WorldRenderTargets worldTargets;
	private final CustomUniforms customUniforms;
	private final FrameUniforms frameUniforms;
	private final ShadowCompositeRenderer shadowCompositeRenderer;
	private final Object2ObjectMap<Tri<String, TextureType, TextureStage>, String> customTextureMap;
	private final ComputeProgram[] setup;
	private final boolean separateHardwareSamplers;
	private final ProgramFallbackResolver resolver;
	private final Supplier<ShadowRenderTargets> shadowTargetsSupplier;
	private final Set<ExtendedShader> loadedShaders;
	private final CompositeRenderer beginRenderer;
	private final CompositeRenderer prepareRenderer;
	private final CompositeRenderer deferredRenderer;
	private final CompositeRenderer compositeRenderer;
	private final FinalPassRenderer finalPassRenderer;
	private final CustomTextureManager customTextureManager;
	private final NativeImageBackedSingleColorTexture whitePixel;
	private final NativeImageBackedSingleColorTexture biggerWhitePixel;
	private final FrameUpdateNotifier updateNotifier;
	private final CenterDepthSampler centerDepthSampler;
	private final ColorSpaceConverter colorSpaceConverter;
	private final RenderTargetMipmapState mipmapsBeforeShadow;
	private final RenderTargetMipmapState mipmapsAfterPrepare;
	private final RenderTargetMipmapState mipmapsAfterTranslucent;
	private final ImmutableSet<Integer> flippedBeforeShadow;
	private final ImmutableSet<Integer> flippedAfterPrepare;
	private final ImmutableSet<Integer> flippedAfterTranslucent;
	private final HorizonRenderer horizonRenderer = new HorizonRenderer();
	@Nullable
	private final ComputeProgram[] shadowComputes;
	private final float sunPathRotation;
	private final boolean shouldRenderUnderwaterOverlay;
	private final boolean shouldRenderVignette;
	private final boolean shouldWriteRainAndSnowToDepthBuffer;
	private final boolean oldLighting;
	private final OptionalInt forcedShadowRenderDistanceChunks;
	private final boolean frustumCulling;
	private final boolean occlusionCulling;
	private final CloudSetting cloudSetting;
	private final boolean shouldRenderSun;
	private final boolean shouldRenderWeather;
	private final boolean shouldRenderWeatherParticles;
	private final boolean shouldRenderMoon;
	private final boolean shouldRenderStars;
	private final boolean shouldRenderSkyDisc;
	private final boolean allowConcurrentCompute;
	@Nullable
	private final ShadowRenderer shadowRenderer;
	private final int shadowMapResolution;
	private final ParticleRenderingSettings particleRenderingSettings;
	private final PackDirectives packDirectives;
	private final Set<CustomImage> customImages;
	private final ImmutableList<CustomImage> clearImages;
	private final ShaderPack pack;
	private final PackShadowDirectives shadowDirectives;
	private final DHCompat dhCompat;
	private final int stackSize = 0;
	private final boolean skipAllRendering;
	private final CloudSetting dhCloudSetting;
	private final boolean supportsEndFlash;
	public boolean isBeforeTranslucent;
	private boolean initializedBlockIds;
	private ShaderStorageBufferHolder shaderStorageBufferHolder;
	private ShadowRenderTargets shadowRenderTargets;
	private WorldRenderingPhase overridePhase = null;
	private WorldRenderingPhase phase = WorldRenderingPhase.NONE;
	private ImmutableList<ClearPass> clearPassesFull;
	private ImmutableList<ClearPass> clearPasses;
	private ImmutableList<ClearPass> shadowClearPasses;
	private ImmutableList<ClearPass> shadowClearPassesFull;
	private boolean destroyed = false;
	private boolean isRenderingWorld;
	private boolean isMainBound;
	private boolean shouldBindPBR;
	private TextureHandle currentNormalTexture;
	private GpuSampler normalNativeSampler, specularNativeSampler;
	private TextureHandle currentSpecularTexture;
	private ColorSpace currentColorSpace;
	private GlSampler normalSampler = GlSampler.MIPPED_NEAREST, specularSampler = GlSampler.MIPPED_NEAREST;
	private int albedoTex;
	private boolean shouldRemovePhase = false;

	public IrisRenderingPipeline(ProgramSet programSet) {
		long constructorStartNanos = System.nanoTime();
		this.ambiencePool = Iris.getAmbienceRenderTargetPoolForPipelineBuild();
		this.ambiencePoolAllocation = this.ambiencePool == null ? null
			: this.ambiencePool.createAllocation(Iris.getAmbienceRenderTargetPoolProfileKeyForPipelineBuild());
		var cleanup = new ArrayList<Runnable>();
		if (this.ambiencePoolAllocation != null) {
			// Runs last on failure, after the render targets have released their pooled resources.
			cleanup.add(this.ambiencePoolAllocation::close);
		}
		cleanup.add(this.horizonRenderer::destroy);

		try {
			ShaderPrinter.resetPrintState();

			this.shouldRenderUnderwaterOverlay = programSet.getPackDirectives().underwaterOverlay();
			this.supportsEndFlash = programSet.getPackDirectives().supportsEndFlash();
			this.shouldRenderVignette = programSet.getPackDirectives().vignette();
			this.shouldWriteRainAndSnowToDepthBuffer = programSet.getPackDirectives().rainDepth();
			this.oldLighting = programSet.getPackDirectives().isOldLighting();
			this.updateNotifier = new FrameUpdateNotifier();
			this.packDirectives = programSet.getPackDirectives();
			this.customTextureMap = programSet.getPackDirectives().getTextureMap();
			this.separateHardwareSamplers = programSet.getPack().hasFeature(FeatureFlags.SEPARATE_HARDWARE_SAMPLERS);
			this.shadowDirectives = this.packDirectives.getShadowDirectives();
			this.cloudSetting = programSet.getPackDirectives().getCloudSetting();
			this.dhCloudSetting = programSet.getPackDirectives().getDHCloudSetting();
			this.shouldRenderSun = programSet.getPackDirectives().shouldRenderSun();
			this.shouldRenderWeather = programSet.getPackDirectives().shouldRenderWeather();
			this.shouldRenderWeatherParticles = programSet.getPackDirectives().shouldRenderWeatherParticles();
			this.shouldRenderMoon = programSet.getPackDirectives().shouldRenderMoon();
			this.shouldRenderStars = programSet.getPackDirectives().shouldRenderStars();
			this.shouldRenderSkyDisc = programSet.getPackDirectives().shouldRenderSkyDisc();
			this.allowConcurrentCompute = programSet.getPackDirectives().getConcurrentCompute();
			this.skipAllRendering = programSet.getPackDirectives().skipAllRendering();
			this.frustumCulling = programSet.getPackDirectives().shouldUseFrustumCulling();
			this.occlusionCulling = programSet.getPackDirectives().shouldUseOcclusionCulling();
			this.resolver = new ProgramFallbackResolver(programSet);
			String packName = Iris.getCurrentPackName();
			// By the pack's files as well as its name: a Photon build under another file name (MAIN_FINAL.zip) is
			// still Photon.
			this.wynncraftPhotonShaderPack = programSet.getPack().isPhotonBased()
				|| (packName != null && packName.toLowerCase(Locale.ROOT).contains("photon"));
			this.wynncraftFallbackVfxTranslucency = this.wynncraftPhotonShaderPack && programSet.get(ProgramId.EntitiesTrans).isEmpty();
			// A pack that turns blending off on the program that draws see-through entity layers, with no blend
			// set for single buffers either (Photon before Minecraft 26.1): a layer drawn over another replaces it
			// instead of blending with it.
			this.wynncraftSolidEntityTranslucents = this.resolver.resolve(ProgramId.EntitiesTrans)
				.map(source -> source.getDirectives())
				.filter(directives -> directives.getBufferBlendOverrides().isEmpty()
					&& directives.getBlendModeOverride().filter(override -> override == BlendModeOverride.OFF).isPresent())
				.isPresent();
			// Measured on 1.21.11 with a colour chart painted as the sky (2026-12): Photon and Mellow work in linear
			// light, and these exponents make them show a dark sky colour as it is; Complementary and BSL show it
			// about right (plus their haze) at 1. ponytail: a pack list; an unlisted linear-light pack keeps light
			// pixels in thin far geometry against a skybox. Measuring the pack's response at run time was tried:
			// haze over the sky reads as "too bright" and pushed Complementary and BSL wrong.
			boolean mellow = packName != null && packName.toLowerCase(Locale.ROOT).contains("mellow");
			this.wynncraftSkyPaintExponent = this.wynncraftPhotonShaderPack ? 1.7f : mellow ? 2.1f : 1.0f;
			this.pack = programSet.getPack();
			WorldRenderingSettings.INSTANCE.setVertexFormat(FormatAnalyzer.createFormat(true, true, true, true));

			RenderTarget main = Minecraft.getInstance().gameRenderer.mainRenderTarget();
			GpuTexture depthTexture = main.getDepthTexture();
			DepthBufferFormat depthBufferFormat = DepthBufferFormat.fromMojang(depthTexture.getFormat());

			if (!this.pack.getBufferObjects().isEmpty()) {
				if (IrisRenderSystem.supportsSSBO()) {
					this.shaderStorageBufferHolder = new ShaderStorageBufferHolder(this.pack.getBufferObjects(), main.width, main.height);

					cleanup.add(this.shaderStorageBufferHolder::close);
				} else {
					throw new IllegalStateException("shader storage buffers are not supported");
				}
			}

			this.customImages = new LinkedHashSet<>();
			cleanup.add(() -> {
				this.customImages.forEach(CustomImage::destroy);
				this.releaseAmbienceCustomImageRefs();
			});

			for (ImageInformation information : programSet.getPack().getIrisCustomImages()) {
				if (this.ambiencePool != null && !information.isRelative() && information.clear()) {
					AmbienceRenderTargetPool.AcquiredImage acquired = this.ambiencePool.acquireCustomImage(this.ambiencePoolAllocation, information);
					this.customImages.add(acquired.image());
					this.ambienceCustomImageRefs.add(acquired.ref());
				} else if (information.isRelative()) {
					this.customImages.add(new CustomImage.Relative(information.name(), information.samplerName(), information.format(),
						information.internalTextureFormat(), information.type(), information.clear(), information.relativeWidth(),
						information.relativeHeight(), main.width, main.height));
				} else {
					this.customImages.add(
						new CustomImage(information.name(), information.samplerName(), information.target(), information.format(),
							information.internalTextureFormat(), information.type(), information.clear(), information.width(),
							information.height(), information.depth()));
				}
			}

			this.clearImages = this.customImages.stream().filter(CustomImage::shouldClear).collect(ImmutableList.toImmutableList());

			if (programSet.getPackDirectives().getParticleRenderingSettings() != ParticleRenderingSettings.UNSET) {
				this.particleRenderingSettings = programSet.getPackDirectives().getParticleRenderingSettings();
			} else if (programSet.getComposite(ProgramArrayId.Deferred).length > 0 && !programSet.getPackDirectives()
				.shouldUseSeparateEntityDraws()) {
				this.particleRenderingSettings = ParticleRenderingSettings.AFTER;
			} else {
				this.particleRenderingSettings = ParticleRenderingSettings.MIXED;
			}

			this.renderTargets = new RenderTargets(main.width, main.height, depthTexture,
				((Blaze3dRenderTargetExt) main).iris$getDepthBufferVersion(), depthBufferFormat,
				programSet.getPackDirectives().getRenderTargetDirectives().getRenderTargetSettings(), programSet.getPackDirectives(),
				this.ambiencePool, this.ambiencePoolAllocation);
			cleanup.add(this.renderTargets::destroy);
			this.packSamplers = new PackSamplers(this.shaderStorageBufferHolder);
			cleanup.add(this.packSamplers::close);
			this.sunPathRotation = programSet.getPackDirectives().getSunPathRotation();

			PackShadowDirectives shadowDirectives = programSet.getPackDirectives().getShadowDirectives();

			if (shadowDirectives.isDistanceRenderMulExplicit()) {
				if (shadowDirectives.getDistanceRenderMul() >= 0.0) {

					this.forcedShadowRenderDistanceChunks = OptionalInt.of(
						((int) (shadowDirectives.getDistance() * shadowDirectives.getDistanceRenderMul()) + 15) / 16);
				} else {
					this.forcedShadowRenderDistanceChunks = OptionalInt.of(-1);
				}
			} else {
				this.forcedShadowRenderDistanceChunks = OptionalInt.empty();
			}

			this.customUniforms = programSet.getPack().customUniforms.build(holder -> {
				CommonUniforms.addNonDynamicUniforms(holder, programSet.getPack().getIdMap(), programSet.getPackDirectives(),
					this.updateNotifier);
				BuiltinReplacementUniforms.addBuiltinReplacementUniforms(holder);
				VanillaUniforms.addVanillaUniforms(holder);
				programSet.getPack().getShaderPackOptions().getRealtimeSettings().registerUniforms(holder);
			});

			this.frameUniforms = new FrameUniforms(this.customUniforms);
			cleanup.add(this.frameUniforms::close);

			this.customTextureManager = new CustomTextureManager(programSet.getPackDirectives(),
				programSet.getPack().getCustomTextureDataMap(), programSet.getPack().getIrisCustomTextureDataMap(),
				programSet.getPack().getCustomNoiseTexture(), ambiencePoolAllocation);
			cleanup.add(this.customTextureManager::destroy);
			this.whitePixel = new NativeImageBackedSingleColorTexture(255, 255, 255, 255);
			cleanup.add(this.whitePixel::close);
			this.biggerWhitePixel = new NativeImageBackedSingleColorTexture(32, 32, 255, 255, 255, 255);
			cleanup.add(this.biggerWhitePixel::close);

			BufferFlipper flipper = new BufferFlipper();
			this.centerDepthSampler = new CenterDepthSampler(this.packSamplers, this.renderTargets::getDepthTexture,
				programSet.getPackDirectives().getCenterDepthHalfLife());
			cleanup.add(this.centerDepthSampler::destroy);

			this.shadowMapResolution = programSet.getPackDirectives().getShadowDirectives().getResolution();

			this.shadowTargetsSupplier = () -> {
				if (this.shadowRenderTargets == null) {

					this.shadowRenderTargets = new ShadowRenderTargets(this, this.shadowMapResolution, shadowDirectives, this.ambiencePool,
						this.ambiencePoolAllocation);
					cleanup.add(this.shadowRenderTargets::destroy);
				}

				return this.shadowRenderTargets;
			};

			if (shadowDirectives.isShadowEnabled() == OptionalBoolean.TRUE) {
				this.shadowTargetsSupplier.get();
			}

			this.beginRenderer = new CompositeRenderer(this, CompositePass.BEGIN, programSet.getPackDirectives(),
				programSet.getComposite(ProgramArrayId.Begin), programSet.getCompute(ProgramArrayId.Begin), this.renderTargets,
				this.shaderStorageBufferHolder, this.customTextureManager.getNoiseTexture(), this.updateNotifier, this.centerDepthSampler,
				flipper, this.shadowTargetsSupplier, TextureStage.BEGIN,
				this.customTextureManager.getCustomTextureIdMap().getOrDefault(TextureStage.BEGIN, Object2ObjectMaps.emptyMap()),
				this.customTextureManager.getIrisCustomTextures(), this.customImages,
				programSet.getPackDirectives().getExplicitFlips("begin_pre"), this.customUniforms);
			cleanup.add(this.beginRenderer::destroy);

			this.flippedBeforeShadow = flipper.snapshot();
			this.mipmapsBeforeShadow = this.renderTargets.plannedMipmaps();
			this.shadowComputes = this.createShadowComputes(programSet.getShadowCompute(), programSet);
			cleanup.add(() -> destroyComputes(this.shadowComputes));

			this.prepareRenderer = new CompositeRenderer(this, CompositePass.PREPARE, programSet.getPackDirectives(),
				programSet.getComposite(ProgramArrayId.Prepare), programSet.getCompute(ProgramArrayId.Prepare), this.renderTargets,
				this.shaderStorageBufferHolder, this.customTextureManager.getNoiseTexture(), this.updateNotifier, this.centerDepthSampler,
				flipper, this.shadowTargetsSupplier, TextureStage.PREPARE,
				this.customTextureManager.getCustomTextureIdMap().getOrDefault(TextureStage.PREPARE, Object2ObjectMaps.emptyMap()),
				this.customTextureManager.getIrisCustomTextures(), this.customImages,
				programSet.getPackDirectives().getExplicitFlips("prepare_pre"), this.customUniforms);
			cleanup.add(this.prepareRenderer::destroy);

			this.flippedAfterPrepare = flipper.snapshot();
			this.mipmapsAfterPrepare = this.renderTargets.plannedMipmaps();

			this.deferredRenderer = new CompositeRenderer(this, CompositePass.DEFERRED, programSet.getPackDirectives(),
				programSet.getComposite(ProgramArrayId.Deferred), programSet.getCompute(ProgramArrayId.Deferred), this.renderTargets,
				this.shaderStorageBufferHolder, this.customTextureManager.getNoiseTexture(), this.updateNotifier, this.centerDepthSampler,
				flipper, this.shadowTargetsSupplier, TextureStage.DEFERRED,
				this.customTextureManager.getCustomTextureIdMap().getOrDefault(TextureStage.DEFERRED, Object2ObjectMaps.emptyMap()),
				this.customTextureManager.getIrisCustomTextures(), this.customImages,
				programSet.getPackDirectives().getExplicitFlips("deferred_pre"), this.customUniforms);
			cleanup.add(this.deferredRenderer::destroy);

			this.flippedAfterTranslucent = flipper.snapshot();
			this.mipmapsAfterTranslucent = this.renderTargets.plannedMipmaps();

			this.compositeRenderer = new CompositeRenderer(this, CompositePass.COMPOSITE, programSet.getPackDirectives(),
				programSet.getComposite(ProgramArrayId.Composite), programSet.getCompute(ProgramArrayId.Composite), this.renderTargets,
				this.shaderStorageBufferHolder, this.customTextureManager.getNoiseTexture(), this.updateNotifier, this.centerDepthSampler,
				flipper, this.shadowTargetsSupplier, TextureStage.COMPOSITE_AND_FINAL, this.customTextureManager.getCustomTextureIdMap()
				.getOrDefault(TextureStage.COMPOSITE_AND_FINAL, Object2ObjectMaps.emptyMap()),
				this.customTextureManager.getIrisCustomTextures(), this.customImages,
				programSet.getPackDirectives().getExplicitFlips("composite_pre"), this.customUniforms);
			cleanup.add(this.compositeRenderer::destroy);
			this.finalPassRenderer = new FinalPassRenderer(this, programSet, this.renderTargets,
				this.customTextureManager.getNoiseTexture(), this.shaderStorageBufferHolder, this.updateNotifier, flipper.snapshot(),
				this.centerDepthSampler, this.shadowTargetsSupplier, this.customTextureManager.getCustomTextureIdMap()
				.getOrDefault(TextureStage.COMPOSITE_AND_FINAL, Object2ObjectMaps.emptyMap()),
				this.customTextureManager.getIrisCustomTextures(), this.customImages, this.compositeRenderer.getFlippedAtLeastOnceFinal(),
				this.customUniforms);
			cleanup.add(this.finalPassRenderer::destroy);

			this.dhCompat = new DHCompat(this, shadowDirectives.isDhShadowEnabled().orElse(false));
			cleanup.add(this.dhCompat::clearPipeline);

			this.loadedShaders = new HashSet<>();
			cleanup.add(this::destroyShaders);
			this.worldTargets = new WorldRenderTargets(this.renderTargets, this.shadowTargetsSupplier, this.flippedAfterPrepare,
				this.flippedAfterTranslucent);

			ShaderLoadingMap loadingMap = new ShaderLoadingMap((key, patchType) -> {
				try {
					if (key.isShadow()) {
						return this.createShadowShader(key.getName(), this.resolver.resolve(key.getProgram()), key, patchType);
					} else if (key == ShaderKey.WYNNCRAFT_VFX_TRANSLUCENT) {
						// Always synthesized: the pack's own entity programs don't know the translucency signal.
						return this.createShader(key.getName(), Optional.empty(), key, patchType);
					} else {
						return this.createShader(key.getName(), this.resolver.resolve(key.getProgram()), key, patchType);
					}
				} catch (FakeChainedJsonException e) {
					this.destroyShaders();

					throw e.getTrueException();
				} catch (IOException e) {
					this.destroyShaders();

					throw new RuntimeException(e);
				} catch (RuntimeException e) {
					this.destroyShaders();

					throw e;
				}
			});
			this.shaderMap = new ShaderMap(loadingMap, (shader) -> {
				if (shader.key().isShadow()) {
					return this.shadowRenderTargets == null;
				} else {
					return false;
				}
			}, this.loadedShaders::add);

			this.initializedBlockIds = false;

			WorldRenderingSettings.INSTANCE.setEntityIds(programSet.getPack().getIdMap().getEntityIdMap());
			WorldRenderingSettings.INSTANCE.setParticleIds(programSet.getPack().getIdMap().getParticleIdMap());
			WorldRenderingSettings.INSTANCE.setItemIds(programSet.getPack().getIdMap().getItemIdMap());
			WorldRenderingSettings.INSTANCE.setAmbientOcclusionLevel(programSet.getPackDirectives().getAmbientOcclusionLevel());
			WorldRenderingSettings.INSTANCE.setDisableDirectionalShading(this.shouldDisableDirectionalShading());
			WorldRenderingSettings.INSTANCE.setUseSeparateAo(programSet.getPackDirectives().shouldUseSeparateAo());
			WorldRenderingSettings.INSTANCE.setBreaksAnisotropy(programSet.getPackDirectives().breaksAnisotropy());
			WorldRenderingSettings.INSTANCE.setVoxelizeLightBlocks(programSet.getPackDirectives().shouldVoxelizeLightBlocks());
			WorldRenderingSettings.INSTANCE.setSeparateEntityDraws(programSet.getPackDirectives().shouldUseSeparateEntityDraws());

			if (this.shadowRenderTargets != null) {
				boolean shadowUsesImages = false;
				this.shadowClearPasses = ClearPassCreator.createShadowClearPasses(this.shadowRenderTargets, false, shadowDirectives);
				this.shadowClearPassesFull = ClearPassCreator.createShadowClearPasses(this.shadowRenderTargets, true, shadowDirectives);
				this.shadowCompositeRenderer = new ShadowCompositeRenderer(this, programSet.getPackDirectives(),
					programSet.getComposite(ProgramArrayId.ShadowComposite), programSet.getCompute(ProgramArrayId.ShadowComposite),
					this.shadowRenderTargets, this.shaderStorageBufferHolder, this.customTextureManager.getNoiseTexture(),
					this.updateNotifier, this.customTextureManager.getCustomTextureIdMap(TextureStage.SHADOWCOMP), this.customImages,
					programSet.getPackDirectives().getExplicitFlips("shadowcomp_pre"), this.customTextureManager.getIrisCustomTextures(),
					this.customUniforms);

				if (programSet.getPackDirectives().getShadowDirectives().isShadowEnabled().orElse(true)) {
					this.shadowRenderer = new ShadowRenderer(this, this.resolver.resolveNullable(ProgramId.ShadowSolid),
						programSet.getPackDirectives(), this.shadowRenderTargets, this.shadowCompositeRenderer, this.customUniforms,
						programSet.getPack().hasFeature(FeatureFlags.SEPARATE_HARDWARE_SAMPLERS));
				} else {
					this.shadowRenderer = null;
				}

			} else {
				this.shadowClearPasses = ImmutableList.of();
				this.shadowClearPassesFull = ImmutableList.of();
				this.shadowCompositeRenderer = null;
				this.shadowRenderer = null;
			}

			this.setup = this.createSetupComputes(programSet.getSetup(), programSet, TextureStage.SETUP);
			cleanup.add(() -> destroyComputes(this.setup));

			this.customUniforms.optimise();

			boolean hasRun = false;
			this.clearPassesFull = ClearPassCreator.createClearPasses(this.renderTargets, true,
				programSet.getPackDirectives().getRenderTargetDirectives());
			this.clearPasses = ClearPassCreator.createClearPasses(this.renderTargets, false,
				programSet.getPackDirectives().getRenderTargetDirectives());

			if (programSet.getPackDirectives().supportsColorCorrection()) {
				this.colorSpaceConverter = new ColorSpaceConverter() {
					@Override
					public void rebuildProgram(int width, int height, ColorSpace colorSpace) {
					}

					@Override
					public void process(GpuTextureView target) {
					}
				};
			} else {

				this.colorSpaceConverter = new ColorSpaceFragmentConverter(this.packSamplers, main.width, main.height, IrisVideoSettings.colorSpace);
			}

			cleanup.add(this.colorSpaceConverter::close);
			this.currentColorSpace = IrisVideoSettings.colorSpace;

			// Built before the pack sampler layout is frozen below (Vulkan allocates it once).
			this.wynncraftBiomeFogRenderer = new WynncraftBiomeFogRenderer(this.packSamplers, this.frameUniforms, this.ambiencePoolAllocation);
			cleanup.add(this.wynncraftBiomeFogRenderer::destroy);
			this.wynncraftSkyboxRenderer = new WynncraftSkyboxRenderer(this.packSamplers, this.frameUniforms, this.ambiencePoolAllocation);
			cleanup.add(this.wynncraftSkyboxRenderer::destroy);
			this.wynncraftTransitionRenderer = new WynncraftTransitionRenderer(this.packSamplers, this.frameUniforms, this.ambiencePoolAllocation);
			cleanup.add(this.wynncraftTransitionRenderer::destroy);

			this.packSamplers.beginFrame(this.frameUniforms.snapshot());

			for (ComputeProgram program : this.setup) {
				if (program != null) {
					program.prepare();
				}
			}

			for (ComputeProgram program : this.setup) {
				if (program != null) {
					if (!hasRun) {
						hasRun = true;
						this.renderTargets.onFullClear();

						Vector3d fogColor3 = CapturedRenderingState.INSTANCE.getFogColor();

						Vector4f fogColor = new Vector4f((float) fogColor3.x, (float) fogColor3.y, (float) fogColor3.z, 1.0F);
						ClearPass.executeAll(this.clearPassesFull, fogColor);
					}

					program.dispatch(1, 1);
				}
			}

			{
				for (ComputeProgram program : this.shadowComputes) {
					if (program != null) {
						program.prepare();
					}
				}
				boolean compositeFirst = this.ambiencePool != null && GraphicsBackend.isVulkan();
				if (!compositeFirst) this.prepareWorldPrograms();
				this.beginRenderer.prepare();
				this.prepareRenderer.prepare();
				this.deferredRenderer.prepare();
				this.compositeRenderer.prepare();
				if (this.shadowCompositeRenderer != null) {
					this.shadowCompositeRenderer.prepare();
				}
				this.finalPassRenderer.prepare();
				this.colorSpaceConverter.prepare(main.getColorTextureView());
				this.wynncraftBiomeFogRenderer.prepare(main.getColorTextureView());
				this.wynncraftSkyboxRenderer.prepare(this.getWynncraftSceneColor(), main.getColorTextureView());
				this.wynncraftTransitionRenderer.prepare(main.getColorTextureView());
				this.dhCompat.prepare();
				if (compositeFirst) this.prepareWorldPrograms();
				this.preparePipelines();
				Iris.getRenderBackend().finishCompilation();
			}

			if (this.ambiencePool != null) {
				AmbienceRenderTargetPool.ProfilePressure pressure = this.getAmbienceProfilePressure();
				WynncraftDebugLog.info("ambience-pipeline-build",
					"Ambience pipeline build: total={}ms poolResources={} poolBytes={} poolBreakdown={} poolHits={} poolMisses={} profileResources={} profileSharedBytes={} profileExclusiveBytes={}",
					(System.nanoTime() - constructorStartNanos) / 1_000_000L, this.ambiencePool.getResourceCount(),
					this.ambiencePool.getEstimatedBytes(), this.ambiencePool.getBreakdown().compact(), this.ambiencePool.getHits(),
					this.ambiencePool.getMisses(), pressure == null ? 0 : pressure.resources(), pressure == null ? 0L : pressure.sharedBytes(),
					pressure == null ? 0L : pressure.exclusiveBytes());
			}

			cleanup.clear();
		} catch (RuntimeException | Error failure) {
			try {
				Iris.getRenderBackend().finishCompilation();
			} catch (RuntimeException | Error suppressed) {
				if (suppressed != failure) {
					failure.addSuppressed(suppressed);
				}
			}

			for (var close : cleanup.reversed()) {
				try {
					close.run();
				} catch (RuntimeException | Error suppressed) {
					failure.addSuppressed(suppressed);
				}
			}

			throw failure;
		}
	}

	private static void destroyComputes(ComputeProgram[] programs) {
		for (var program : programs) {
			if (program != null) {
				program.close();
			}
		}
	}

	public GpuSampler normalNativeSampler() {
		return this.normalNativeSampler;
	}

	public GpuSampler specularNativeSampler() {
		return this.specularNativeSampler;
	}

	/** Re-applies this pipeline's world rendering settings, for a cached ambience profile being reactivated. */
	public void applyWorldRenderingSettings() {
		WorldRenderingSettings.INSTANCE.setEntityIds(pack.getIdMap().getEntityIdMap());
		WorldRenderingSettings.INSTANCE.setItemIds(pack.getIdMap().getItemIdMap());
		WorldRenderingSettings.INSTANCE.setAmbientOcclusionLevel(packDirectives.getAmbientOcclusionLevel());
		WorldRenderingSettings.INSTANCE.setDisableDirectionalShading(shouldDisableDirectionalShading());
		WorldRenderingSettings.INSTANCE.setUseSeparateAo(packDirectives.shouldUseSeparateAo());
		WorldRenderingSettings.INSTANCE.setBreaksAnisotropy(packDirectives.breaksAnisotropy());
		WorldRenderingSettings.INSTANCE.setVoxelizeLightBlocks(packDirectives.shouldVoxelizeLightBlocks());
		WorldRenderingSettings.INSTANCE.setSeparateEntityDraws(packDirectives.shouldUseSeparateEntityDraws());
		WorldRenderingSettings.INSTANCE.setBlockStateIds(
			BlockMaterialMapping.createBlockStateIdMap(pack.getIdMap().getBlockProperties(), pack.getIdMap().getTagEntries()));
		WorldRenderingSettings.INSTANCE.setBlockTypeIds(BlockMaterialMapping.createBlockTypeMap(pack.getIdMap().getBlockRenderTypeMap()));
		initializedBlockIds = true;
		WorldRenderingSettings.INSTANCE.setVertexFormat(FormatAnalyzer.createFormat(true, true, true, true));
	}

	public void onAmbienceProfileActivated() {
		onAmbienceProfileActivated(null);
	}

	/**
	 * Called when this pipeline becomes the active ambience profile. Its pooled targets were last written by
	 * another profile, so they are cleared and every history-dependent state (setup computes, previous-frame
	 * matrices, SSBOs, Photon's cloud history) starts over.
	 */
	public void onAmbienceProfileActivated(@Nullable AmbienceSwitchTiming timing) {
		if (ambiencePool == null) {
			return;
		}

		runSetupComputesOnNextFrame = true;
		renderTargets.resyncPooledTargetSizes();
		dhCompat.resetAmbienceDepth();
		CameraUniforms.resetPreviousCameraPositions();
		MatrixUniforms.resetPreviousMatrices();
		ShaderStorageBufferHolder.ResetStats ssboResetStats = shaderStorageBufferHolder == null
			? new ShaderStorageBufferHolder.ResetStats(0, 0) : shaderStorageBufferHolder.resetBuffers();
		ambiencePresentationMaskFrames = Math.max(ambiencePresentationMaskFrames, 1);
		if (wynncraftPhotonShaderPack) {
			ambiencePhotonCloudHistoryReseedFrames = Math.max(ambiencePhotonCloudHistoryReseedFrames, 1);
		}
		String mainTargetsBeforeClear = renderTargets.describeCreatedTargets();
		String cloudTargetsBeforeClear = renderTargets.describeTargetPresence(8, 9, 10, 11, 12);

		long phaseStartNanos = System.nanoTime();
		renderTargets.forceFullClear();
		if (timing != null) {
			timing.addForceMainClearNanos(System.nanoTime() - phaseStartNanos);
		}

		phaseStartNanos = System.nanoTime();
		rebuildMainClearPasses();
		if (timing != null) {
			timing.addRebuildMainClearPassesNanos(System.nanoTime() - phaseStartNanos);
		}

		if (shadowRenderTargets != null) {
			phaseStartNanos = System.nanoTime();
			shadowRenderTargets.forceFullClear();
			if (timing != null) {
				timing.addForceShadowClearNanos(System.nanoTime() - phaseStartNanos);
			}
		}

		phaseStartNanos = System.nanoTime();
		CustomImageReseedStats customImageReseedStats = clearCustomImagesForAmbienceReseed();
		if (timing != null) {
			timing.addCustomImageClearNanos(System.nanoTime() - phaseStartNanos);
		}

		WynncraftDebugLog.info("ambience-profile-activate-pool",
			"Activated ambience pooled pipeline: poolResources={} poolBytes={} poolHits={} poolMisses={} sameShaderPack={} presentationMaskFrames={} photonCloudHistoryReseedFrames={} pack={} activeKey={} mainTargetsBeforeClear={} cloudTargetsBeforeClear={} customImagesCleared={} customImagesSkipped={} ssboResetCount={} ssboResetBytes={} profilePressure={}",
			ambiencePool.getResourceCount(), ambiencePool.getEstimatedBytes(), ambiencePool.getHits(), ambiencePool.getMisses(),
			timing != null && timing.sameShaderPackAsPrevious(), ambiencePresentationMaskFrames, ambiencePhotonCloudHistoryReseedFrames,
			Iris.getCurrentPackName(), Iris.getActiveTransientShaderPackContextKey(), mainTargetsBeforeClear, cloudTargetsBeforeClear,
			customImageReseedStats.cleared(), customImageReseedStats.skipped(), ssboResetStats.count(), ssboResetStats.bytes(),
			getAmbienceProfilePressure());
	}

	private CustomImageReseedStats clearCustomImagesForAmbienceReseed() {
		int cleared = 0;
		int skipped = 0;
		for (CustomImage image : customImages) {
			if (image.isPooledView()) {
				image.clear();
				cleared++;
			} else {
				skipped++;
			}
		}
		return new CustomImageReseedStats(cleared, skipped);
	}

	private void reseedPhotonCloudHistoryAfterAmbienceClear() {
		if (ambiencePhotonCloudHistoryReseedFrames <= 0) {
			return;
		}

		ambiencePhotonCloudHistoryReseedFrames--;
		int clearedTextures = renderTargets.clearTargetPairIfPresent(PHOTON_CLOUD_HISTORY_TARGET, PHOTON_CLOUD_HISTORY_NO_OCCLUSION_CLEAR)
			+ renderTargets.clearTargetPairIfPresent(PHOTON_CLOUD_DATA_TARGET, PHOTON_CLOUD_DATA_FAR_CLEAR);

		WynncraftDebugLog.info("ambience-photon-cloud-history-reseed",
			"Reseeded Photon ambience cloud history: clearedTextures={} remainingFrames={} cloudTargets={} pack={} activeKey={}",
			clearedTextures, ambiencePhotonCloudHistoryReseedFrames, renderTargets.describeTargetPresence(11, 12),
			Iris.getCurrentPackName(), Iris.getActiveTransientShaderPackContextKey());
	}

	private record CustomImageReseedStats(int cleared, int skipped) {
	}

	@Nullable
	public AmbienceRenderTargetPool.Allocation getAmbiencePoolAllocation() {
		return ambiencePoolAllocation;
	}

	@Nullable
	public AmbienceRenderTargetPool.ProfilePressure getAmbienceProfilePressure() {
		return ambiencePoolAllocation == null ? null : ambiencePoolAllocation.pressure();
	}

	private void rebuildMainClearPasses() {
		this.clearPassesFull.forEach(clearPass -> renderTargets.destroyFramebuffer(clearPass.getFramebuffer()));
		this.clearPasses.forEach(clearPass -> renderTargets.destroyFramebuffer(clearPass.getFramebuffer()));
		this.clearPassesFull = ClearPassCreator.createClearPasses(renderTargets, true, packDirectives.getRenderTargetDirectives());
		this.clearPasses = ClearPassCreator.createClearPasses(renderTargets, false, packDirectives.getRenderTargetDirectives());
	}

	private void runSetupComputes(String reason) {
		boolean hasRun = false;
		long setupStartNanos = System.nanoTime();

		for (ComputeProgram program : setup) {
			if (program != null) {
				hasRun = true;
				program.dispatch(1, 1);
			}
		}

		if (hasRun && WynncraftDebugLog.shouldLog("ambience-setup-computes")) {
			WynncraftDebugLog.info("ambience-setup-computes", "Ran setup computes for {} in {}us", reason,
				(System.nanoTime() - setupStartNanos) / 1_000L);
		}
	}

	public boolean shouldUseWynncraftFallbackVfxTranslucency() {
		return wynncraftFallbackVfxTranslucency;
	}

	/**
	 * Item layers too faint for the pack's own see-through program (Photon discards under alpha 0.1, and
	 * Wynncraft draws some effects wholly at alpha 25) are drawn by the synthesized VFX program instead.
	 */
	public boolean shouldUseWynncraftFallbackForFaintVfx() {
		return wynncraftPhotonShaderPack;
	}

	public boolean drawsSeeThroughEntitiesSolid() {
		return wynncraftSolidEntityTranslucents;
	}

	/**
	 * The synthesized VFX program's key while one of its batches is being drawn (see WynncraftVfxRenderStateShard),
	 * else null. Both places that pick a program for a draw must ask: the world render pass picks again by the
	 * vanilla pipeline alone, which is the same one as for ordinary see-through item layers.
	 */
	public ShaderKey getWynncraftVfxKey(RenderPipeline source) {
		return ImmediateState.drawingWynncraftVfx && wynncraftPhotonShaderPack && ImmediateState.isWynncraftVfxCandidatePipeline(source)
			? ShaderKey.WYNNCRAFT_VFX_TRANSLUCENT : null;
	}

	private ComputeProgram[] createShadowComputes(ComputeSource[] compute, ProgramSet programSet) {
		ComputeProgram[] programs = new ComputeProgram[compute.length];
		for (int i = 0; i < programs.length; i++) {
			ComputeSource source = compute[i];
			if (source == null || source.getSource().isEmpty()) {
			} else {
				String realtime = pack.getShaderPackOptions().getRealtimeSettings().declarationsFor(source.getSource().get());

				if (!realtime.isEmpty()) {
					Iris.logger.error(source.getName() + ".csh can not use realtime settings, remove these from it or from realtime.properties:");
					realtime.lines().forEach(line -> Iris.logger.error("Setting: " + line.split("settingsUniform_")[1].replace(";", "")));
				}

				ProgramSamplers builder;
				ComputeProgram program;

				try {
					String transformed = TransformPatcher.patchCompute(source.getName(), source.getSource().orElse(null),
						TextureStage.GBUFFERS_AND_SHADOW, customTextureMap, getTextureOverrides(TextureStage.GBUFFERS_AND_SHADOW));

					program = new ComputeProgram(this.packSamplers, source.getName(), transformed);
					builder = program.getSamplers();
				} catch (ShaderCompileException e) {
					throw e;
				} catch (RuntimeException e) {

					throw new RuntimeException("Shader compilation failed for compute " + source.getName() + "!", e);
				}

				program.getUniforms().useFrameUniforms(this.frameUniforms);
				CommonUniforms.addPassUniforms(program.getUniforms());

				Supplier<ImmutableSet<Integer>> flipped;

				flipped = () -> flippedBeforeShadow;

				TextureStage textureStage = TextureStage.GBUFFERS_AND_SHADOW;

				CustomTextureSamplerInterceptor customTextureSamplerInterceptor = new CustomTextureSamplerInterceptor(builder,
					customTextureManager.getCustomTextureIdMap(textureStage));

				IrisSamplers.addRenderTargetSamplers(customTextureSamplerInterceptor, flipped, renderTargets, false, this);
				IrisSamplers.addCustomTextures(builder, customTextureManager.getIrisCustomTextures());
				IrisSamplers.addCustomImages(customTextureSamplerInterceptor, customImages);
				IrisImages.addRenderTargetImages(builder, flipped, renderTargets);
				IrisImages.addCustomImages(builder, customImages);

				IrisSamplers.addLevelSamplers(customTextureSamplerInterceptor, this, whitePixel, true, true, false);

				IrisSamplers.addNoiseSampler(customTextureSamplerInterceptor, customTextureManager.getNoiseTexture());

				if (IrisSamplers.hasShadowSamplers(customTextureSamplerInterceptor)) {
					if (shadowRenderTargets != null) {
						IrisSamplers.addShadowSamplers(customTextureSamplerInterceptor, shadowRenderTargets, null,
							separateHardwareSamplers);
						IrisImages.addShadowColorImages(builder, shadowRenderTargets, null);
					}
				}

				builder.finish();
				programs[i] = program;

				programs[i].setWorkGroupInfo(source.getWorkGroupRelative(), source.getWorkGroups(),
					FilledIndirectPointer.basedOff(shaderStorageBufferHolder, source.getIndirectPointer()));
			}
		}

		return programs;
	}

	private ComputeProgram[] createSetupComputes(ComputeSource[] compute, ProgramSet programSet, TextureStage stage) {
		ComputeProgram[] programs = new ComputeProgram[compute.length];
		for (int i = 0; i < programs.length; i++) {
			ComputeSource source = compute[i];
			if (source == null || source.getSource().isEmpty()) {
			} else {
				ProgramSamplers builder;
				ComputeProgram program;

				try {
					String transformed = TransformPatcher.patchCompute(source.getName(), source.getSource().orElse(null), stage,
						customTextureMap, getTextureOverrides(stage));

					program = new ComputeProgram(this.packSamplers, source.getName(), transformed);
					builder = program.getSamplers();
				} catch (RuntimeException e) {

					throw new RuntimeException("Shader compilation failed for setup compute " + source.getName() + "!", e);
				}

				program.getUniforms().useFrameUniforms(this.frameUniforms);
				CommonUniforms.addPassUniforms(program.getUniforms());

				ImmutableSet<Integer> empty = ImmutableSet.of();
				Supplier<ImmutableSet<Integer>> flipped;

				flipped = () -> empty;

				TextureStage textureStage = TextureStage.SETUP;

				CustomTextureSamplerInterceptor customTextureSamplerInterceptor = new CustomTextureSamplerInterceptor(builder,
					customTextureManager.getCustomTextureIdMap(textureStage));

				IrisSamplers.addRenderTargetSamplers(customTextureSamplerInterceptor, flipped, renderTargets, true, this, RenderTargetMipmapState.BASE);
				IrisSamplers.addCustomTextures(builder, customTextureManager.getIrisCustomTextures());
				IrisSamplers.addCompositeSamplers(builder, renderTargets);
				IrisSamplers.addCustomImages(customTextureSamplerInterceptor, customImages);
				IrisImages.addRenderTargetImages(builder, flipped, renderTargets);
				IrisImages.addCustomImages(builder, customImages);

				IrisSamplers.addNoiseSampler(customTextureSamplerInterceptor, customTextureManager.getNoiseTexture());

				if (IrisSamplers.hasShadowSamplers(customTextureSamplerInterceptor)) {
					if (shadowRenderTargets != null) {
						IrisSamplers.addShadowSamplers(customTextureSamplerInterceptor, shadowRenderTargets, null,
							separateHardwareSamplers);
						IrisImages.addShadowColorImages(builder, shadowRenderTargets, null);
					}
				}

				builder.finish();
				programs[i] = program;

				programs[i].setWorkGroupInfo(source.getWorkGroupRelative(), source.getWorkGroups(),
					FilledIndirectPointer.basedOff(shaderStorageBufferHolder, source.getIndirectPointer()));
			}
		}

		return programs;
	}

	private ShaderSupplier createShader(String name, Optional<ProgramSource> source, ShaderKey key, Patch patch) throws IOException {
		if (source.isEmpty()) {
			return createFallbackShader(name, key);
		}

		return createShader(name, key, source.get(), key.getProgram(), key.getAlphaTest(), key.getVertexFormat(), key.getFogMode(),
			key.isIntensity(), key.shouldIgnoreLightmap(), key.isGlint(), key.isText(), false, patch);
	}

	@Override
	public Set<String> getTextureOverrides(TextureStage stage) {
		return customTextureManager.getCustomTextureIdMap(stage).keySet();
	}

	@Override
	public Object2ObjectMap<Tri<String, TextureType, TextureStage>, String> getTextureMap() {
		return customTextureMap;
	}

	private ShaderSupplier createShader(String name, ShaderKey key, ProgramSource source, ProgramId programId, AlphaTest fallbackAlpha,
		VertexFormat vertexFormat, FogMode fogMode, boolean isIntensity, boolean isFullbright, boolean isGlint, boolean isText,
		boolean isIE, Patch patch) throws IOException {
		boolean isLines = programId == ProgramId.Line && resolver.has(ProgramId.Line);

		ShaderAttributeInputs inputs = new ShaderAttributeInputs(vertexFormat, isFullbright, isLines, isGlint, isText, isIE);

		Supplier<ImmutableSet<Integer>> flipped = () -> isBeforeTranslucent ? flippedAfterPrepare : flippedAfterTranslucent;

		ShaderSupplier extendedShader = ShaderCreator.create(this, name, key, source, programId, fallbackAlpha, vertexFormat, inputs,
			this.updateNotifier, this, flipped, fogMode, isIntensity, isFullbright, false, isLines, this.customUniforms, patch);

		return extendedShader;
	}

	private ShaderSupplier createFallbackShader(String name, ShaderKey key) throws IOException {
		boolean photonVfxLayer = key == ShaderKey.WYNNCRAFT_VFX_TRANSLUCENT && this.wynncraftPhotonShaderPack
			&& this.renderTargets.getRenderTargetCount() > WYNNCRAFT_PHOTON_VFX_TRANSLUCENT_BUFFER;
		int[] drawBuffers = photonVfxLayer ? WYNNCRAFT_PHOTON_VFX_DRAW_BUFFER : MAIN_COLOR_DRAW_BUFFER;
		BlendModeOverride blendModeOverride = photonVfxLayer ? WYNNCRAFT_PHOTON_VFX_BLEND : null;

		return ShaderCreator.createFallback(name, key, key.getAlphaTest(), key.getVertexFormat(), blendModeOverride, this,
			key.getFogMode(), key.hasDiffuseLighting(), key.isGlint(), key.isText(), key.isIntensity(),
			key.shouldIgnoreLightmap(), photonVfxLayer, drawBuffers);
	}

	private ShaderSupplier createShadowShader(String name, Optional<ProgramSource> source, ShaderKey key,
		Patch patchType) throws IOException {
		if (source.isEmpty()) {
			return createFallbackShadowShader(name, key);
		}

		return createShadowShader(name, key, source.get(), key.getProgram(), key.getAlphaTest(), key.getVertexFormat(), key.isIntensity(),
			key.shouldIgnoreLightmap(), key.isText(), false, patchType);
	}

	private ShaderSupplier createFallbackShadowShader(String name, ShaderKey key) throws IOException {
		ShaderSupplier shader = ShaderCreator.createFallbackShadow(name, key, shadowTargetsSupplier, key.getAlphaTest(),
			key.getVertexFormat(), BlendModeOverride.OFF, this, key.getFogMode(), key.hasDiffuseLighting(), key.isGlint(),
			key.isText(), key.isIntensity(), key.shouldIgnoreLightmap());

		return shader;
	}

	private ShaderSupplier createShadowShader(String name, ShaderKey key, ProgramSource source, ProgramId programId,
		AlphaTest fallbackAlpha, VertexFormat vertexFormat, boolean isIntensity, boolean isFullbright, boolean isText, boolean isIE,
		Patch patchType) throws IOException {
		boolean isLines = programId == ProgramId.Line && resolver.has(ProgramId.Line);

		ShaderAttributeInputs inputs = new ShaderAttributeInputs(vertexFormat, isFullbright, isLines, false, isText, isIE);

		Supplier<ImmutableSet<Integer>> flipped = () -> flippedBeforeShadow;

		ShaderSupplier extendedShader = ShaderCreator.createShadow(this, name, key, source, programId, shadowTargetsSupplier, fallbackAlpha,
			vertexFormat, inputs, updateNotifier, this, flipped, FogMode.PER_VERTEX, isIntensity, isFullbright, true, isLines,
			customUniforms, patchType);

		return extendedShader;
	}

	public void addGbufferOrShadowSamplers(SamplerHolder samplers, ImageHolder images, Supplier<ImmutableSet<Integer>> flipped,
		boolean isShadowPass, boolean hasTexture, boolean hasLightmap, boolean hasOverlay, WorldRenderTargets.Phase phase) {
		TextureStage textureStage = TextureStage.GBUFFERS_AND_SHADOW;

		CustomTextureSamplerInterceptor samplerHolder = new CustomTextureSamplerInterceptor(samplers,
			customTextureManager.getCustomTextureIdMap().getOrDefault(textureStage, Object2ObjectMaps.emptyMap()));

		IrisSamplers.addRenderTargetSamplers(samplerHolder, flipped, renderTargets, false, this, switch (phase) {
			case SHADOW -> this.mipmapsBeforeShadow;
			case OPAQUE -> this.mipmapsAfterPrepare;
			case TRANSLUCENT -> this.mipmapsAfterTranslucent;
		});
		IrisSamplers.addCustomTextures(samplerHolder, customTextureManager.getIrisCustomTextures());
		IrisImages.addRenderTargetImages(images, flipped, renderTargets);
		IrisImages.addCustomImages(images, customImages);

		if (!shouldBindPBR) {
			shouldBindPBR = IrisSamplers.hasPBRSamplers(samplerHolder);
		}

		IrisSamplers.addLevelSamplers(samplerHolder, this, this.whitePixel, hasTexture, hasLightmap, hasOverlay);
		IrisSamplers.addWorldDepthSamplers(samplerHolder, this.renderTargets);
		IrisSamplers.addNoiseSampler(samplerHolder, this.customTextureManager.getNoiseTexture());
		IrisSamplers.addCustomImages(samplerHolder, customImages);

		if (IrisSamplers.hasShadowSamplers(samplerHolder)) {
			IrisSamplers.addShadowSamplers(samplerHolder, shadowTargetsSupplier.get(), null, separateHardwareSamplers);
		}

		if (isShadowPass || IrisImages.hasShadowImages(images)) {
			IrisImages.addShadowColorImages(images, shadowTargetsSupplier.get(), null);
		}
	}

	@Override
	public WorldRenderingPhase getPhase() {
		if (shouldRemovePhase) {
			phase = WorldRenderingPhase.NONE;
			shouldRemovePhase = false;
			GLDebug.popGroup();
		}

		if (overridePhase != null) {
			return overridePhase;
		}

		return phase;
	}

	@Override
	public void setPhase(WorldRenderingPhase phase) {
		if (phase == WorldRenderingPhase.NONE) {
			if (this.shouldRemovePhase) {
				GLDebug.popGroup();
			}

			shouldRemovePhase = true;
			return;
		} else {
			shouldRemovePhase = false;
			if (phase == this.phase) {
				return;
			}
		}

		GLDebug.popGroup();
		if (phase != WorldRenderingPhase.NONE && phase != WorldRenderingPhase.TERRAIN_CUTOUT && phase != WorldRenderingPhase.TERRAIN_CUTOUT_MIPPED && phase != WorldRenderingPhase.TRIPWIRE) {
			if (ShadowRenderingState.areShadowsCurrentlyBeingRendered()) {
				GLDebug.pushGroup(phase.ordinal(),
					"Shadow " + StringUtils.capitalize(phase.name().toLowerCase(Locale.ROOT).replace("_", " ")));
			} else {
				GLDebug.pushGroup(phase.ordinal(), StringUtils.capitalize(phase.name().toLowerCase(Locale.ROOT).replace("_", " ")));
			}
		}
		this.phase = phase;
		GbufferPrograms.runPhaseChangeNotifier();
	}

	public void removePhaseIfNeeded() {
		if (shouldRemovePhase) {
			phase = WorldRenderingPhase.NONE;
			shouldRemovePhase = false;
			GLDebug.popGroup();
		}
	}

	@Override
	public void setOverridePhase(WorldRenderingPhase phase) {
		this.overridePhase = phase;
		GbufferPrograms.runPhaseChangeNotifier();
	}

	@Override
	public int getCurrentNormalTexture() {
		return this.currentNormalTexture == null ? 0 : TextureTracker.INSTANCE.identity(this.currentNormalTexture.textureView().texture());
	}

	public GlSampler getNormalSampler() {
		return normalSampler;
	}

	public GlSampler getSpecularSampler() {
		return specularSampler;
	}

	@Override
	public int getCurrentSpecularTexture() {
		return this.currentSpecularTexture == null ? 0 : TextureTracker.INSTANCE.identity(this.currentSpecularTexture.textureView().texture());
	}

	@Override
	public void onSetAlbedoTex(GpuTextureView id) {
		if (id != null) {
			TextureTracker.INSTANCE.bindTexture(id.texture());
			this.albedoTex = TextureTracker.INSTANCE.identity(id.texture());
			int maxAnisotropy = Minecraft.getInstance().options.textureFiltering()
				.get() == TextureFilteringMethod.ANISOTROPIC ? Minecraft.getInstance().options.maxAnisotropyValue() : 1;
			if (shouldBindPBR && isRenderingWorld) {
				PBRTextureHolder pbrHolder = PBRTextureManager.INSTANCE.getOrLoadHolder(id.texture());
				currentNormalTexture = pbrHolder.normalTexture();
				currentSpecularTexture = pbrHolder.specularTexture();

				TextureFormat textureFormat = TextureFormatLoader.getFormat();
				this.normalSampler = this.specularSampler = GlSampler.MIPPED_NEAREST_NEAREST;
				this.normalNativeSampler = textureFormat == null || textureFormat.canInterpolateValues(
					PBRType.NORMAL) ? IrisSamplers.getTerrainCache(maxAnisotropy) : null;
				this.specularNativeSampler = textureFormat == null || textureFormat.canInterpolateValues(
					PBRType.SPECULAR) ? IrisSamplers.getTerrainCache(maxAnisotropy) : null;

				PBRTextureManager.notifyPBRTexturesChanged();
			}
		}
	}

	private void prepareWorldPrograms() {
		this.loadedShaders.forEach(ExtendedShader::prepare);
		IrisPipelines.preparePrograms(this, this.shaderMap);
	}

	private void preparePipelines() {
		if (GraphicsBackend.isVulkan() && this.pipelineVersion != IrisPipelines.getVersion()) {
			this.pipelineVersion = IrisPipelines.getVersion();
			IrisPipelines.preparePipelines(this, this.shaderMap);
		}
	}

	@Override
	public void beginLevelRendering() {
		this.preparePipelines();

		isRenderingWorld = true;

		// Debug log, for effects that do not show: how this pack draws see-through item layers, and when the player attacks.
		if (WynncraftDebugLog.enabled()) {
			if (WynncraftDebugLog.appeared("fx-pack")) {
				Iris.logger.info("[WynnIris FX] pack={} photon={} fallbackShader={} faintFallbackShader={}", Iris.getCurrentPackName(),
					wynncraftPhotonShaderPack, wynncraftFallbackVfxTranslucency, shouldUseWynncraftFallbackForFaintVfx());
			}
			if (Minecraft.getInstance().player != null && Minecraft.getInstance().player.isSwinging()) {
				WynncraftDebugLog.info("fx-swing", "[WynnIris FX] ---- attack swing ----");
			}
		}

		if (!initializedBlockIds) {
			WorldRenderingSettings.INSTANCE.setBlockStateIds(
				BlockMaterialMapping.createBlockStateIdMap(pack.getIdMap().getBlockProperties(), pack.getIdMap().getTagEntries()));
			WorldRenderingSettings.INSTANCE.setBlockTypeIds(
				BlockMaterialMapping.createBlockTypeMap(pack.getIdMap().getBlockRenderTypeMap()));
			Minecraft.getInstance().levelExtractor.allChanged();
			initializedBlockIds = true;
		}

		this.currentNormalTexture = null;
		this.currentSpecularTexture = null;
		PBRTextureManager.INSTANCE.onNewFrame();

		this.updateNotifier.onNewFrame();

		this.customUniforms.update();
		this.packSamplers.beginFrame(this.frameUniforms.beginFrame());
		Vector4f emptyClearColor = new Vector4f(1.0F);

		GLDebug.pushGroup(100, "Clear textures");

		this.clearImages.forEach(CustomImage::clear);

		if (shadowRenderTargets != null) {
			if (packDirectives.getShadowDirectives().isShadowEnabled() == OptionalBoolean.FALSE) {
				if (shadowRenderTargets.isFullClearRequired()) {
					this.shadowClearPasses = ClearPassCreator.createShadowClearPasses(shadowRenderTargets, false, shadowDirectives);
					this.shadowClearPassesFull = ClearPassCreator.createShadowClearPasses(shadowRenderTargets, true, shadowDirectives);
					shadowRenderTargets.onFullClear();
					ClearPass.executeAll(shadowClearPassesFull, emptyClearColor);
				}
			} else {

				RenderSystem.getDevice().createCommandEncoder().clearDepthTexture(this.shadowRenderTargets.getDepthTexture(), 1.0f);

				ImmutableList<ClearPass> passes;

				for (ComputeProgram computeProgram : shadowComputes) {
					if (computeProgram != null) {
						computeProgram.dispatch(shadowMapResolution, shadowMapResolution);
					}
				}

				if (shadowRenderTargets.isFullClearRequired()) {
					this.shadowClearPasses = ClearPassCreator.createShadowClearPasses(shadowRenderTargets, false, shadowDirectives);
					this.shadowClearPassesFull = ClearPassCreator.createShadowClearPasses(shadowRenderTargets, true, shadowDirectives);
					passes = shadowClearPassesFull;
					shadowRenderTargets.onFullClear();
				} else {
					passes = shadowClearPasses;
				}

				ClearPass.executeAll(passes, emptyClearColor);
			}
		}

		RenderTarget main = Minecraft.getInstance().gameRenderer.mainRenderTarget();

		GpuTexture depthTexture = main.getDepthTexture();
		DepthBufferFormat depthBufferFormat = DepthBufferFormat.fromMojang(depthTexture.getFormat());

		boolean changed = renderTargets.resizeIfNeeded(((Blaze3dRenderTargetExt) main).iris$getDepthBufferVersion(), depthTexture,
			main.width, main.height, depthBufferFormat, packDirectives);

		if (changed) {
			if (ambiencePool != null) {
				// A resize reallocates the pooled targets, including Photon's clear=false cloud history (colortex
				// 11/12, white sky until reseeded), and invalidates the reprojection history (terrain smears).
				// An ambience switch already runs this cleanup; a plain resize must too.
				if (wynncraftPhotonShaderPack) {
					ambiencePhotonCloudHistoryReseedFrames = Math.max(ambiencePhotonCloudHistoryReseedFrames, 1);
				}
				CameraUniforms.resetPreviousCameraPositions();
				MatrixUniforms.resetPreviousMatrices();
			}
			beginRenderer.recalculateSizes();
			prepareRenderer.recalculateSizes();
			deferredRenderer.recalculateSizes();
			compositeRenderer.recalculateSizes();
			finalPassRenderer.recalculateSwapPassSize();
			if (shaderStorageBufferHolder != null) {
				shaderStorageBufferHolder.hasResizedScreen(main.width, main.height);
			}

			customImages.forEach(image -> image.updateNewSize(main.width, main.height));

			this.clearPassesFull.forEach(clearPass -> renderTargets.destroyFramebuffer(clearPass.getFramebuffer()));
			this.clearPasses.forEach(clearPass -> renderTargets.destroyFramebuffer(clearPass.getFramebuffer()));

			this.clearPassesFull = ClearPassCreator.createClearPasses(renderTargets, true, packDirectives.getRenderTargetDirectives());
			this.clearPasses = ClearPassCreator.createClearPasses(renderTargets, false, packDirectives.getRenderTargetDirectives());
		}

		if (changed || IrisVideoSettings.colorSpace != currentColorSpace) {
			currentColorSpace = IrisVideoSettings.colorSpace;
			colorSpaceConverter.rebuildProgram(main.width, main.height, currentColorSpace);
		}

		final ImmutableList<ClearPass> passes;

		if (renderTargets.isFullClearRequired()) {
			renderTargets.onFullClear();
			passes = clearPassesFull;
		} else {
			passes = clearPasses;
		}

		Vector3d fogColor3 = CapturedRenderingState.INSTANCE.getFogColor();

		Vector4f fogColor = new Vector4f((float) fogColor3.x, (float) fogColor3.y, (float) fogColor3.z, 1.0F);

		ClearPass.executeAll(passes, fogColor);

		reseedPhotonCloudHistoryAfterAmbienceClear();

		GLDebug.popGroup();

		isMainBound = true;

		if (changed || runSetupComputesOnNextFrame) {
			String setupReason = changed ? (runSetupComputesOnNextFrame ? "resize+ambience-activation" : "resize") : "ambience-activation";
			runSetupComputesOnNextFrame = false;
			runSetupComputes(setupReason);
		}

		beginRenderer.renderAll();

		isBeforeTranslucent = true;
	}

	@Override
	public void renderShadows(LevelRendererAccessor worldRenderer, Camera playerCamera, CameraRenderState renderState) {
		if (shadowRenderer != null) {
			this.shadowRenderer.renderShadows(worldRenderer, playerCamera, renderState);
		}

		prepareRenderer.renderAll();
	}

	@Override
	public void addDebugText(DebugScreenDisplayer messages) {
		if (this.shadowRenderer != null) {
			shadowRenderer.addDebugText(messages);
		} else {
			messages.addToGroup(ShadowRenderer.DEBUG_GROUP, "[Iris] Shadow Maps: not used by shader pack");
		}
	}

	@Override
	public OptionalInt getForcedShadowRenderDistanceChunksForDisplay() {
		return forcedShadowRenderDistanceChunks;
	}

	@Override
	public void beginHand() {
		centerDepthSampler.sampleCenterDepth();

		if (renderTargets.usesHandDepth()) renderTargets.copyPreHandDepth();
	}

	@Override
	public void beginTranslucents() {
		if (destroyed) {
			throw new IllegalStateException("Tried to use a destroyed world rendering pipeline");
		}

		removePhaseIfNeeded();

		isBeforeTranslucent = false;

		renderTargets.copyPreTranslucentDepth();

		deferredRenderer.renderAll();

		// Paint the Wynncraft procedural skybox BEFORE translucents, so translucent VFX display entities (rifts,
		// memory-mist volumes) blend over it like in the Wynncraft resource pack, where the skybox entity is itself
		// a translucent draw. Painting later wiped large VFX out: translucents don't write depth, so their pixels
		// still read as sky.
		if (displayedSkyboxId > 0 && skyboxFadeOpacity > 0.001f) {
			RenderTarget main = Minecraft.getInstance().gameRenderer.mainRenderTarget();
			wynncraftSkyboxRenderer.renderSkyPaint(main.getDepthTextureView(), getWynncraftSceneColor(), computeWynncraftGameTime(),
				skyboxFadeOpacity, displayedSkyboxId, dhCompat.getLodDepthTextureOrNull(), wynncraftSkyPaintExponent);
		}

		DHCompat.renderLodPass(true);
	}

	@Override
	public void finalizeLevelRendering() {
		isRenderingWorld = false;
		removePhaseIfNeeded();

		this.wynncraftSkyboxRenderer.captureAfterTranslucents(getWynncraftSceneColor());
		this.compositeRenderer.renderAll();
		this.finalPassRenderer.renderFinalPass();
		WynncraftDebugLog.glErrors("after the shader pack's composite and final passes");

		this.updateWynncraftSkyboxState();
		this.renderWynncraftPostEffects();
	}

	/**
	 * Wynncraft skybox: which one is shown, and how opaque.
	 * <p>
	 * The server fades a skybox in and out itself, by animating the translucency level in the dome's tint, and
	 * leaves the dome loaded but invisible for a few seconds before removing it. So the opacity follows that level
	 * instead of a timer of ours, and an invisible dome is simply not a skybox: nothing has to be locked out
	 * afterwards. Only a dome that vanishes while still visible gets a hold and a fade of our own, because the
	 * server did not fade it: that is a dropout (lag, culling), or a skybox the server never fades (cutscenes).
	 */
	private void updateWynncraftSkyboxState() {
		ImmediateState.consumeSkyboxes(skyboxDomes, skyboxBoxes);
		long now = System.currentTimeMillis();
		int shownBefore = displayedSkyboxId;
		// For the debug log: what happened this frame, when it is more than the steady state.
		String event = null;

		// A dome around the camera is the sky. A closed box seen from outside (a cutscene's close memory-mist
		// box) can only start a skybox when none shows, and then keeps it while it is still seen.
		int domeId = pickSkybox(skyboxDomes, displayedSkyboxId);
		int boxId = pickSkybox(skyboxBoxes, displayedSkyboxId);
		int detectedId = domeId > 0 ? domeId
			: boxId > 0 && (displayedSkyboxId == 0 || boxId == displayedSkyboxId) ? boxId : 0;

		float dt = Math.max(0.001f, Math.min(0.25f, (now - lastSkyboxFrameMs) / 1000.0f));
		lastSkyboxFrameMs = now;

		if (detectedId > 0 && detectedId != displayedSkyboxId) {
			// Debounce, so passing through a wrong region's dome while teleporting doesn't switch skyboxes.
			if (detectedId == candidateSkyboxId) {
				candidateFrameCount++;
			} else {
				candidateSkyboxId = detectedId;
				candidateFrameCount = 1;
			}
			if (displayedSkyboxId == 0 || candidateFrameCount >= SKYBOX_SWITCH_FRAMES) {
				displayedSkyboxId = detectedId;
				candidateSkyboxId = 0;
				candidateFrameCount = 0;
			}
		} else {
			candidateSkyboxId = 0;
			candidateFrameCount = 0;
		}

		if (displayedSkyboxId > 0) {
			float seen = Math.max(skyboxDomes[displayedSkyboxId], skyboxBoxes[displayedSkyboxId]);
			if (seen >= 0.0f) {
				// Still loaded: follow the server's fade level, down to nothing once it has faded out.
				float target = seen > ImmediateState.SKYBOX_MIN_ALPHA ? seen : 0.0f;
				skyboxFadeOpacity += (target - skyboxFadeOpacity) * (1.0f - (float) Math.exp(-dt / SKYBOX_FOLLOW_TAU));
				if (skyboxLost) {
					event = "back after " + (now - skyboxSeenMs) + " ms:";
				} else if (Math.abs(seen - skyboxLoggedAlpha) >= 0.1f) {
					event = "level:";
				}
				skyboxSeenAlpha = seen;
				skyboxSeenMs = now;
				skyboxLost = false;
				if (target == 0.0f && skyboxFadeOpacity < 0.005f) {
					clearSkybox();
				}
			} else if (skyboxSeenAlpha <= ImmediateState.SKYBOX_MIN_ALPHA) {
				// Removed after the server faded it out: nothing is left to show.
				clearSkybox();
			} else {
				// Gone while still visible. Hold it in case it comes back, then fade it ourselves.
				if (!skyboxLost) {
					event = "lost while visible:";
				}
				skyboxLost = true;
				if (now - skyboxSeenMs > SKYBOX_DROP_HOLD_MS) {
					skyboxFadeOpacity *= (float) Math.exp(-dt / SKYBOX_DROP_FADE_TAU);
					if (skyboxFadeOpacity < 0.005f) {
						clearSkybox();
					}
				}
			}
		}

		// Fog darkening only for dark skyboxes (3, 4, 5, 7), not while raining, scaled by daylight because the
		// scene is already dark at night.
		boolean isDarkSkybox = displayedSkyboxId == 3 || displayedSkyboxId == 4 || displayedSkyboxId == 5 || displayedSkyboxId == 7 || displayedSkyboxId == 8 || displayedSkyboxId == 9;
		var level = Minecraft.getInstance().level;
		boolean raining = level != null && level.getRainLevel(CapturedRenderingState.INSTANCE.getTickDelta()) > 0.2f;

		if (isDarkSkybox && !raining && skyboxFadeOpacity > 0.001f) {
			float daylightFactor = 0.0f;
			if (level != null) {
				long dayTime = level.getDefaultClockTime() % 24000L;
				daylightFactor = dayTime < 12000 ? (float) Math.sin(dayTime * Math.PI / 12000.0)
					: Math.max(0.0f, -(float) Math.sin((dayTime - 12000) * Math.PI / 12000.0));
			}
			float sceneDarken = IrisVideoSettings.wynncraftSceneDarkening / 100.0f;
			skyboxFogColor = displayedSkyboxId < SKYBOX_FOG_COLORS.length ? SKYBOX_FOG_COLORS[displayedSkyboxId] : null;
			skyboxFogBlendFactor = skyboxFadeOpacity * sceneDarken * daylightFactor;
		} else {
			skyboxFogColor = null;
			skyboxFogBlendFactor = 0.0f;
		}

		if (net.irisshaders.iris.gui.option.WynncraftDebugLog.enabled()) {
			if (displayedSkyboxId != shownBefore) {
				event = "changed " + shownBefore + " -> " + displayedSkyboxId + ":";
			}
			// Far terrain mods decide which pixels the sky paint and the scene effects touch. Printed when it changes.
			// Same line as on 1.21.11; Voxy has no build for this Minecraft version.
			if (displayedSkyboxId != 0 && now - skyboxFarTerrainCheckedMs >= 1000) {
				skyboxFarTerrainCheckedMs = now;
				String farTerrain = "pack=" + Iris.getCurrentPackName()
					+ " dh=[depthTex=" + (dhCompat.getLodDepthTextureOrNull() != null) + " farPlane=" + (int) DHCompat.getFarPlane() + "]"
					+ " voxy=[none]"
					+ " renderDistance=" + Minecraft.getInstance().options.getEffectiveRenderDistance()
					+ " loadedChunksEnd=" + (int) CameraUniforms.getLoadedChunksEnd();
				if (!farTerrain.equals(skyboxLoggedFarTerrain)) {
					skyboxLoggedFarTerrain = farTerrain;
					Iris.logger.info("[WynnIris Skybox] far terrain: {}", farTerrain);
				}
			}
			// Events always log; the steady state at most once a second, and only while a skybox is around.
			if (event != null || net.irisshaders.iris.gui.option.WynncraftDebugLog.shouldLog("skybox-state")) {
				String domes = describeSkyboxes(skyboxDomes);
				String boxes = describeSkyboxes(skyboxBoxes);
				if (event != null || !domes.isEmpty() || !boxes.isEmpty() || displayedSkyboxId != 0) {
					String message = "[WynnIris Skybox] {} domes=[{}] boxes=[{}] detected={} shown={} opacity={} seenAlpha={} unseenMs={} candidate={}x{} fogBlend={} rain={}";
					Object[] args = {event != null ? event : "state:", domes, boxes, detectedId, displayedSkyboxId,
						String.format("%.3f", skyboxFadeOpacity), String.format("%.2f", skyboxSeenAlpha),
						displayedSkyboxId != 0 ? now - skyboxSeenMs : 0, candidateSkyboxId, candidateFrameCount,
						String.format("%.3f", skyboxFogBlendFactor), raining};
					if (event != null) {
						skyboxLoggedAlpha = skyboxSeenAlpha;
						Iris.logger.info(message, args);
					} else {
						net.irisshaders.iris.gui.option.WynncraftDebugLog.info("skybox-state", message, args);
					}
				}
			}
		}
	}

	/** The most visible skybox in {@code alphas} (index = id), keeping {@code current} on a tie; 0 if none shows. */
	private static int pickSkybox(float[] alphas, int current) {
		int best = 0;
		for (int id = 1; id < alphas.length; id++) {
			if (alphas[id] > ImmediateState.SKYBOX_MIN_ALPHA
				&& (best == 0 || alphas[id] > alphas[best] || (id == current && alphas[id] == alphas[best]))) {
				best = id;
			}
		}
		return best;
	}

	private static void clearSkybox() {
		displayedSkyboxId = 0;
		skyboxFadeOpacity = 0.0f;
		skyboxSeenAlpha = 0.0f;
		skyboxLost = false;
	}

	/** Debug log: every skybox id seen this frame with its visibility, like {@code 7@1.00 4@0.35}. */
	private static String describeSkyboxes(float[] alphas) {
		StringBuilder text = new StringBuilder();
		for (int id = 1; id < alphas.length; id++) {
			if (alphas[id] >= 0.0f) {
				text.append(text.isEmpty() ? "" : " ").append(id).append('@').append(String.format("%.2f", alphas[id]));
			}
		}
		return text.toString();
	}

	/** The Mist Woods fog is showing, so MixinLevelRenderer should snapshot depth after translucent entities. */
	public boolean wantsTranslucentEntityDepth() {
		return biomeFogActive || biomeFogOpacity > 0.001f;
	}

	/** Copies the main depth right after translucent entities, before translucent terrain. */
	public void copyTranslucentEntityDepth() {
		GpuTexture depth = Minecraft.getInstance().gameRenderer.mainRenderTarget().getDepthTexture();
		if (biomeFogDepth == null || !matches(biomeFogDepth.texture(), depth)) {
			destroyBiomeFogDepth();
			biomeFogDepth = AmbienceRenderTargetPool.PostTexture.acquire(ambiencePoolAllocation, "WynnIris biome fog depth",
				depth.getWidth(0), depth.getHeight(0), depth.getFormat(), GpuTexture.USAGE_COPY_DST | GpuTexture.USAGE_TEXTURE_BINDING);
			biomeFogDepthView = RenderSystem.getDevice().createTextureView(biomeFogDepth.texture());
		}
		RenderSystem.getDevice().createCommandEncoder()
			.copyTextureToTexture(depth, biomeFogDepth.texture(), 0, 0, 0, 0, 0, depth.getWidth(0), depth.getHeight(0));
		biomeFogDepthReady = true;
	}

	private void destroyBiomeFogDepth() {
		if (biomeFogDepthView != null) {
			biomeFogDepthView.close();
			biomeFogDepthView = null;
		}
		if (biomeFogDepth != null) {
			biomeFogDepth.close();
			biomeFogDepth = null;
		}
		biomeFogDepthReady = false;
	}

	private void renderWynncraftPostEffects() {
		RenderTarget main = Minecraft.getInstance().gameRenderer.mainRenderTarget();

		// Exact skybox back on sky the pack hazed after the paint, before Mist Woods fog fogs the sky on purpose.
		if (displayedSkyboxId > 0 && skyboxFadeOpacity > 0.001f) {
			wynncraftSkyboxRenderer.renderSkyRestore(main.getDepthTextureView(), main.getColorTextureView(), computeWynncraftGameTime(),
				skyboxFadeOpacity, displayedSkyboxId, dhCompat.getLodDepthTextureOrNull());
		}

		// Mist Woods close fog, before the skybox scene effects so those land on fogged terrain.
		boolean entityDepthThisFrame = biomeFogDepthReady;
		biomeFogDepthReady = false;
		float targetOpacity = biomeFogActive ? 1.0f : 0.0f;
		biomeFogOpacity += (targetOpacity - biomeFogOpacity) * 0.05f; // about 1 s at 60 fps
		if (Math.abs(biomeFogOpacity - targetOpacity) < 0.005f) {
			biomeFogOpacity = targetOpacity;
		}

		if (biomeFogOpacity > 0.001f) {
			// A minimum fog distance pushes the fog out while keeping its thickness (clamped positive, so
			// inverted biome attributes don't reach the shader).
			float fogStart = biomeFogStart;
			float fogEnd = biomeFogEnd;
			int minDistance = IrisVideoSettings.wynncraftMistWoodsFogMinDistance;
			if (minDistance > 0 && minDistance > fogEnd) {
				float thickness = Math.max(1.0f, fogEnd - fogStart);
				fogEnd = minDistance;
				fogStart = fogEnd - thickness;
			}

			// Inverse power curve: 0% and 100% unchanged, mid values pulled toward 1, because small fog
			// reductions below saturation look much larger than they are.
			float fogDensitySlider = IrisVideoSettings.wynncraftMistWoodsFogDensity / 100.0f;
			float fogDensity = 1.0f - (float) Math.pow(1.0f - fogDensitySlider, 1.5);
			float warmthReductionStrength = IrisVideoSettings.wynncraftMistWoodsFogSunTintReduction
				? IrisVideoSettings.wynncraftMistWoodsFogSunTintAmount / 100.0f : 0.0f;
			GpuTextureView fogDepth = entityDepthThisFrame ? biomeFogDepthView : renderTargets.getDepthTextureView(1);
			wynncraftBiomeFogRenderer.render(main.getDepthTextureView(), fogDepth, main.getColorTextureView(),
				fogStart, fogEnd, biomeFogOpacity, fogDensity, warmthReductionStrength);
			WynncraftDebugLog.glErrors("after Wynncraft Biome Fog");
		}

		// Atmospheric tint, darkening and directional fog on terrain and entities. Sky pixels were painted in
		// beginTranslucents, so VFX that blended over the skybox are preserved.
		if (displayedSkyboxId > 0 && skyboxFadeOpacity > 0.001f) {
			wynncraftSkyboxRenderer.renderSceneEffects(main.getDepthTextureView(), main.getColorTextureView(), computeWynncraftGameTime(),
				skyboxFadeOpacity, displayedSkyboxId, dhCompat.getLodDepthTextureOrNull());
		}

		// Flashback "Render Sky" off: replace the pack's sky with Flashback's flat colour so the green
		// screen works with shaders. After the final pass and our effects so the colour stays exact.
		float[] flashbackSky = net.irisshaders.iris.compat.FlashbackSkyOverride.getSkyColour();
		if (flashbackSky != null) {
			// Keeping Wynncraft skies: let the painted skybox show through by its fade opacity.
			boolean keepWynnSky = !IrisVideoSettings.wynncraftFlashbackCoversSkyboxes && displayedSkyboxId > 0;
			wynncraftSkyboxRenderer.renderSolidSky(main.getDepthTextureView(), main.getColorTextureView(), dhCompat.getLodDepthTextureOrNull(),
				flashbackSky, keepWynnSky ? 1.0f - skyboxFadeOpacity : 1.0f);
		}

		// Transitions detected on text display entities (or the debug keys), independent of the skybox.
		ImmediateState.TransitionDetection transition = ImmediateState.consumeTransitionDetection();
		float transProgress = transition.opacity() / 255.0f;
		if (transition.type() > 0 && transProgress > 0.001f) {
			wynncraftTransitionRenderer.render(main.getColorTextureView(), computeWynncraftGameTime(), transition.type(), transProgress,
				transition.color());
			WynncraftDebugLog.glErrors("after Wynncraft Transition");
		}
	}

	/**
	 * The pack's scene color as the translucent phase sees it (colortex0, on whichever side it is flipped to).
	 * Mid-frame draws must go here: 26.4 routes world rendering into the pack's targets and the final pass
	 * rewrites Minecraft's main color, so anything painted there before the final pass is lost.
	 */
	private GpuTextureView getWynncraftSceneColor() {
		return renderTargets.getOrCreate(0).getTextureView(flippedAfterTranslucent.contains(0), false);
	}

	private float computeWynncraftGameTime() {
		Minecraft mc = Minecraft.getInstance();
		if (mc.level != null) {
			// Modular time: Wynncraft's game time is hundreds of millions of ticks, and GameTime * 12000 in the
			// shader would lose all float precision. Cycles every 24000 ticks, like vanilla GameTime.
			long ticks = mc.level.getGameTime() % 24000L;
			float partial = mc.getDeltaTracker().getGameTimeDeltaPartialTick(true);
			return (float) ((ticks + partial) / 24000.0);
		}
		return 0.0f;
	}

	@Override
	public void finalizeGameRendering() {
		RenderTarget main = Minecraft.getInstance().gameRenderer.mainRenderTarget();
		this.colorSpaceConverter.process(main.getColorTextureView());

		boolean restoredPreviousFrame = false;
		if (ambiencePresentationMaskFrames > 0) {
			restoredPreviousFrame = restoreAmbiencePreviousFrame(main);
			ambiencePresentationMaskFrames--;
			if (WynncraftDebugLog.shouldLog("ambience-presentation-mask")) {
				WynncraftDebugLog.info("ambience-presentation-mask",
					"Ambience presentation mask: restoredPreviousFrame={} remainingFrames={} ready={} size={}x{} pack={} activeKey={}",
					restoredPreviousFrame, ambiencePresentationMaskFrames, ambiencePreviousFrameReady, main.width, main.height,
					Iris.getCurrentPackName(), Iris.getActiveTransientShaderPackContextKey());
			}
		}

		if (!restoredPreviousFrame || ambiencePreviousFrameReady) {
			captureAmbiencePreviousFrame(main);
		}
	}

	private static boolean restoreAmbiencePreviousFrame(RenderTarget main) {
		GpuTexture color = main.getColorTexture();
		if (!ambiencePreviousFrameReady || ambiencePreviousFrame == null || !matches(ambiencePreviousFrame, color)) {
			return false;
		}

		RenderSystem.getDevice().createCommandEncoder().copyTextureToTexture(ambiencePreviousFrame, color, 0, 0, 0, 0, 0, main.width,
			main.height);
		return true;
	}

	private static void captureAmbiencePreviousFrame(RenderTarget main) {
		GpuTexture color = main.getColorTexture();
		if (main.width <= 0 || main.height <= 0) {
			return;
		}

		if (ambiencePreviousFrame == null || !matches(ambiencePreviousFrame, color)) {
			destroyAmbiencePreviousFrameResources();
			ambiencePreviousFrame = RenderSystem.getDevice().createTexture("WynnIris ambience previous frame",
				GpuTexture.USAGE_COPY_SRC | GpuTexture.USAGE_COPY_DST, color.getFormat(), main.width, main.height, 1, 1);
		}

		RenderSystem.getDevice().createCommandEncoder().copyTextureToTexture(color, ambiencePreviousFrame, 0, 0, 0, 0, 0, main.width,
			main.height);
		ambiencePreviousFrameReady = true;
	}

	private static boolean matches(GpuTexture a, GpuTexture b) {
		return a.getWidth(0) == b.getWidth(0) && a.getHeight(0) == b.getHeight(0) && a.getFormat() == b.getFormat();
	}

	private static void destroyAmbiencePreviousFrameResources() {
		ambiencePreviousFrameReady = false;
		if (ambiencePreviousFrame != null) {
			ambiencePreviousFrame.close();
			ambiencePreviousFrame = null;
		}
	}

	@Override
	public boolean shouldDisableVanillaEntityShadows() {

		return shadowRenderer != null;
	}

	@Override
	public boolean shouldRenderUnderwaterOverlay() {
		return shouldRenderUnderwaterOverlay;
	}

	@Override
	public boolean shouldRenderVignette() {
		return shouldRenderVignette;
	}

	@Override
	public boolean shouldRenderSun() {
		return shouldRenderSun;
	}

	@Override
	public boolean shouldRenderWeather() {
		return shouldRenderWeather;
	}

	@Override
	public boolean shouldRenderWeatherParticles() {
		return shouldRenderWeatherParticles;
	}

	@Override
	public boolean shouldRenderMoon() {
		return shouldRenderMoon;
	}

	@Override
	public boolean shouldRenderStars() {
		return shouldRenderStars;
	}

	@Override
	public boolean shouldRenderSkyDisc() {
		return shouldRenderSkyDisc;
	}

	@Override
	public boolean shouldWriteRainAndSnowToDepthBuffer() {
		return shouldWriteRainAndSnowToDepthBuffer;
	}

	@Override
	public ParticleRenderingSettings getParticleRenderingSettings() {
		return particleRenderingSettings;
	}

	@Override
	public boolean allowConcurrentCompute() {
		return allowConcurrentCompute;
	}

	@Override
	public boolean hasFeature(FeatureFlags flag) {
		return pack.hasFeature(flag);
	}

	@Override
	public boolean shouldDisableDirectionalShading() {
		return !oldLighting;
	}

	@Override
	public boolean shouldDisableFrustumCulling() {
		return !frustumCulling;
	}

	@Override
	public boolean shouldDisableOcclusionCulling() {
		return !occlusionCulling;
	}

	@Override
	public CloudSetting getCloudSetting() {
		return cloudSetting;
	}

	public WorldRenderTargets getWorldTargets() {
		return this.worldTargets;
	}

	public ShaderStorageBufferHolder getStorageBuffers() {
		return this.shaderStorageBufferHolder;
	}

	public PackSamplers getPackSamplers() {
		return this.packSamplers;
	}

	public FrameUniforms getFrameUniforms() {
		return this.frameUniforms;
	}

	public WorldRenderTargets.Phase getWorldTargetPhase() {
		return ShadowRenderingState.areShadowsCurrentlyBeingRendered() ? WorldRenderTargets.Phase.SHADOW : this.isBeforeTranslucent ? WorldRenderTargets.Phase.OPAQUE : WorldRenderTargets.Phase.TRANSLUCENT;
	}

	public GpuTextureView normalTextureView() {
		return (this.currentNormalTexture == null ? PBRTextureManager.INSTANCE.getDefaultHolder()
			.normalTexture() : this.currentNormalTexture).textureView();
	}

	public GpuTextureView specularTextureView() {
		return (this.currentSpecularTexture == null ? PBRTextureManager.INSTANCE.getDefaultHolder()
			.specularTexture() : this.currentSpecularTexture).textureView();
	}

	public ShaderMap getShaderMap() {
		return shaderMap;
	}

	private void destroyShaders() {

		loadedShaders.forEach(shader -> {
			shader.close();
		});
	}

	@Override
	public void destroy() {
		destroyed = true;
		destroyComputes(this.setup);
		destroyComputes(this.shadowComputes);

		destroyShaders();
		this.colorSpaceConverter.close();

		if (shadowCompositeRenderer != null) {
			shadowCompositeRenderer.destroy();
		}

		this.beginRenderer.destroy();
		prepareRenderer.destroy();
		compositeRenderer.destroy();
		deferredRenderer.destroy();
		finalPassRenderer.destroy();
		centerDepthSampler.destroy();
		customTextureManager.destroy();
		whitePixel.close();
		biggerWhitePixel.close();

		horizonRenderer.destroy();
		wynncraftBiomeFogRenderer.destroy();
		wynncraftSkyboxRenderer.destroy();
		wynncraftTransitionRenderer.destroy();
		destroyAmbiencePreviousFrameResources();
		destroyBiomeFogDepth();

		// The skybox and fog overrides are process-wide, so only the active pipeline resets them: destroying a
		// cached, inactive ambience profile must not blank the skybox the active pipeline is showing.
		if (Iris.getPipelineManager().getPipelineNullable() == this) {
			skyboxFogColor = null;
			skyboxFogBlendFactor = 0.0f;
			clearSkybox();
		}

		this.frameUniforms.close();
		this.packSamplers.close();

		renderTargets.destroy();
		dhCompat.clearPipeline();

		this.customImages.forEach(CustomImage::destroy);
		releaseAmbienceCustomImageRefs();

		if (shadowRenderTargets != null) {
			shadowRenderTargets.destroy();
		}

		if (shadowRenderer != null) {
			shadowRenderer.destroy();
		}

		if (shaderStorageBufferHolder != null) {
			shaderStorageBufferHolder.destroyBuffers();
		}

		if (ambiencePoolAllocation != null) {
			ambiencePoolAllocation.close();
		}
	}

	private void releaseAmbienceCustomImageRefs() {
		for (AmbienceRenderTargetPool.ResourceRef ref : ambienceCustomImageRefs) {
			ref.close();
		}
		ambienceCustomImageRefs.clear();
	}

	@Override
	public boolean shouldOverrideShaders() {
		return isRenderingWorld && isMainBound;
	}

	@Override
	public FrameUpdateNotifier getFrameUpdateNotifier() {
		return updateNotifier;
	}

	@Override
	public float getSunPathRotation() {
		return sunPathRotation;
	}

	@Override
	public DHCompat getDHCompat() {
		return dhCompat;
	}

	public NativeImageBackedSingleColorTexture getWhitePixel() {
		return whitePixel;
	}

	public NativeImageBackedSingleColorTexture getBiggerWhitePixel() {
		return biggerWhitePixel;
	}

	@Override
	public void setIsMainBound(boolean bound) {
		isMainBound = bound;
	}

	@Override
	public void onBeginClear() {
		setPhase(WorldRenderingPhase.SKY);

		DimensionType.Skybox skyType = Minecraft.getInstance().level.dimensionType().skybox();

		if (shouldRenderSkyDisc && (skyType == DimensionType.Skybox.OVERWORLD || Minecraft.getInstance().level.dimensionType()
			.hasSkyLight())) {
			Vector3d fogColor3 = CapturedRenderingState.INSTANCE.getFogColor();

			Vector4f fogColor = new Vector4f((float) fogColor3.x, (float) fogColor3.y, (float) fogColor3.z, 1.0F);

			// Blend the horizon toward the Wynncraft skybox mood, which also changes pack reflections.
			if (skyboxFogColor != null && skyboxFogBlendFactor > 0.001f) {
				float b = skyboxFogBlendFactor;
				fogColor.x = fogColor.x * (1 - b) + skyboxFogColor[0] * b;
				fogColor.y = fogColor.y * (1 - b) + skyboxFogColor[1] * b;
				fogColor.z = fogColor.z * (1 - b) + skyboxFogColor[2] * b;
			}

			horizonRenderer.renderHorizon(CapturedRenderingState.INSTANCE.getGbufferModelView(),
				CapturedRenderingState.INSTANCE.getGbufferProjection(), fogColor);
		}
	}

	@Override
	public boolean supportsEndFlash() {
		return supportsEndFlash;
	}

	@Override
	public int getAlbedoTex() {
		return albedoTex;
	}

	public Optional<ProgramSource> getDHTerrainShader() {
		return resolver.resolve(ProgramId.DhTerrain);
	}

	public Optional<ProgramSource> getDHGenericShader() {
		return resolver.resolve(ProgramId.DhGeneric);
	}

	public Optional<ProgramSource> getDHWaterShader() {
		return resolver.resolve(ProgramId.DhWater);
	}

	public Optional<ProgramSource> getDHShadowShader() {
		return resolver.resolve(ProgramId.DhShadow);
	}

	public CustomUniforms getCustomUniforms() {
		return customUniforms;
	}

	public RenderFramebuffer createDHFramebuffer(ProgramSource sources, boolean trans) {
		if (sources.getDirectives().getDrawBuffers().length == 0) {
			var framebuffer = new RenderFramebuffer();
			framebuffer.disableDrawBuffers();
			return framebuffer;
		}
		return renderTargets.createDHFramebuffer(trans ? flippedAfterTranslucent : flippedAfterPrepare,
			java.util.Arrays.stream(sources.getDirectives().getDrawBuffers()).sorted().toArray());
	}

	public ImmutableSet<Integer> getFlippedBeforeShadow() {
		return flippedBeforeShadow;
	}

	public ImmutableSet<Integer> getFlippedAfterPrepare() {
		return flippedAfterPrepare;
	}

	public ImmutableSet<Integer> getFlippedAfterTranslucent() {
		return flippedAfterTranslucent;
	}

	public RenderFramebuffer createDHFramebufferShadow(ProgramSource sources) {

		var targets = this.shadowTargetsSupplier.get();
		RenderFramebuffer framebuffer;
		if (sources.getDirectives().getDrawBuffers().length == 0) {
			framebuffer = new RenderFramebuffer();
			framebuffer.disableDrawBuffers();
		} else {
			framebuffer = targets.createDHFramebuffer(ImmutableSet.of(),
				java.util.Arrays.stream(sources.getDirectives().getDrawBuffers()).sorted().toArray());
		}
		if (!framebuffer.hasDepthAttachment()) {
			framebuffer.addDepthAttachment(this.shadowRenderTargets.getDepthTexture());
		}
		return framebuffer;
	}

	public boolean hasShadowRenderTargets() {
		return shadowRenderTargets != null;
	}

	public boolean skipAllRendering() {
		return skipAllRendering;
	}

	public CloudSetting getDHCloudSetting() {
		return dhCloudSetting;
	}
}
