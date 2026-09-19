package net.irisshaders.iris.pipeline.programs;

import com.mojang.renderpearl.api.pipeline.CompiledRenderPipeline;
import com.mojang.renderpearl.api.vertex.VertexFormat;
import com.mojang.renderpearl.backend.opengl.GlProgram;
import com.mojang.renderpearl.frontend.FrontendRenderPipeline;
import net.irisshaders.iris.Iris;
import net.irisshaders.iris.pipeline.IrisRenderingPipeline;
import net.irisshaders.iris.pipeline.WorldRenderingPhase;
import net.irisshaders.iris.pipeline.WorldRenderingPipeline;
import net.irisshaders.iris.shaderpack.loading.ProgramId;
import net.irisshaders.iris.shadows.ShadowRenderer;
import org.jetbrains.annotations.Nullable;
import java.util.Map;
import java.util.List;
import java.util.IdentityHashMap;

public class ShaderOverrides {
	/**
	 * 26.3: RenderSystem.getCompiledPipelineNullable overrides (see MixinShaderManager_Overrides) are cached per
	 * vanilla compiled pipeline and Iris GlProgram. Keyed by owning pipeline so ambience pack switches, which
	 * destroy and recreate pipelines, don't accumulate entries for dead programs.
	 */
	private static final Map<IrisRenderingPipeline, Map<CompiledRenderPipeline, Map<GlProgram, Map<List<VertexFormat>, FrontendRenderPipeline>>>> OVERRIDE_CACHE = new IdentityHashMap<>();

	public static Map<CompiledRenderPipeline, Map<GlProgram, Map<List<VertexFormat>, FrontendRenderPipeline>>> overridesFor(IrisRenderingPipeline pipeline) {
		return OVERRIDE_CACHE.computeIfAbsent(pipeline, p -> new IdentityHashMap<>());
	}

	/**
	 * Drops the cached overrides of a pipeline being destroyed and releases the vertex arrays that were
	 * created for the replacements. The GlRenderPipelines themselves are not closed: GlRenderPipeline.close()
	 * also closes the shared GlProgram, which the pipeline's shader map owns.
	 */
	public static void evictOverrides(IrisRenderingPipeline pipeline) {
		var cache = OVERRIDE_CACHE.remove(pipeline);
		if (cache == null) {
			return;
		}
		for (var byProgram : cache.values()) {
			for (var byFormats : byProgram.values()) {
				for (FrontendRenderPipeline replacement : byFormats.values()) {
					if (replacement.backendRenderPipeline() instanceof com.mojang.renderpearl.backend.opengl.GlRenderPipeline gl) {
						gl.vertexArray().close();
					}
				}
			}
		}
	}

	@Nullable
	public static ProgramId detectProgramId(IrisRenderingPipeline pipeline) {
		if (pipeline == null) return null;

		WorldRenderingPhase phase = pipeline.getPhase();
		return switch (phase) {
			case NONE -> null;
			case SKY, SUNSET, SUN, MOON, STARS, VOID, CUSTOM_SKY -> ProgramId.SkyBasic;
			case TERRAIN_SOLID, TERRAIN_CUTOUT, TERRAIN_CUTOUT_MIPPED -> ProgramId.Terrain;
			case TERRAIN_TRANSLUCENT, TRIPWIRE -> ProgramId.Water;
			case ENTITIES -> pipeline.isBeforeTranslucent ? ProgramId.Entities : ProgramId.EntitiesTrans;
			case BLOCK_ENTITIES -> pipeline.isBeforeTranslucent ? ProgramId.Block : ProgramId.BlockTrans;
			case PARTICLES -> pipeline.isBeforeTranslucent ? ProgramId.Particles : ProgramId.ParticlesTrans;
			case CLOUDS -> ProgramId.Clouds;
			case RAIN_SNOW -> ProgramId.Weather;
			case HAND_SOLID -> ProgramId.Hand;
			case HAND_TRANSLUCENT -> ProgramId.HandWater;
			case DESTROY -> ProgramId.DamagedBlock;
			case DEBUG, OUTLINE, WORLD_BORDER -> ProgramId.Basic;
		};
	}

	@Nullable
	public static ProgramId detectShadowProgramId(IrisRenderingPipeline pipeline) {
		if (pipeline == null) return null;

		WorldRenderingPhase phase = pipeline.getPhase();
		return switch (phase) {
			case NONE -> null;
			case TERRAIN_SOLID, TERRAIN_CUTOUT, TERRAIN_CUTOUT_MIPPED -> ProgramId.ShadowCutout;
			case TERRAIN_TRANSLUCENT, TRIPWIRE -> ProgramId.ShadowWater;
			case ENTITIES, HAND_SOLID, HAND_TRANSLUCENT -> ProgramId.ShadowEntities;
			case BLOCK_ENTITIES -> ProgramId.ShadowBlock;
			default -> ProgramId.Shadow;
		};
	}

	public static ShaderKey getSkyShader(IrisRenderingPipeline pipeline) {
		if (isSky(pipeline)) {
			return ShaderKey.SKY_BASIC;
		} else {
			return ShaderKey.BASIC;
		}
	}

	public static ShaderKey getSkyTexShader(IrisRenderingPipeline pipeline) {
		if (isSky(pipeline)) {
			return ShaderKey.SKY_TEXTURED;
		} else {
			return ShaderKey.TEXTURED;
		}
	}

	public static ShaderKey getSkyTexColorShader(IrisRenderingPipeline pipeline) {
		if (isSky(pipeline)) {
			return ShaderKey.SKY_TEXTURED_COLOR;
		} else {
			return ShaderKey.TEXTURED_COLOR;
		}
	}

	public static ShaderKey getSkyColorShader(IrisRenderingPipeline pipeline) {
		if (isSky(pipeline)) {
			return ShaderKey.SKY_BASIC_COLOR;
		} else {
			return ShaderKey.BASIC_COLOR;
		}
	}

	public static boolean isBlockEntities(IrisRenderingPipeline pipeline) {
		return pipeline != null && pipeline.getPhase() == WorldRenderingPhase.BLOCK_ENTITIES;
	}

	public static boolean isEntities(IrisRenderingPipeline pipeline) {
		return pipeline != null && pipeline.getPhase() == WorldRenderingPhase.ENTITIES;
	}

	public static boolean isSky(IrisRenderingPipeline pipeline) {
		if (pipeline != null) {
			return switch (pipeline.getPhase()) {
				case CUSTOM_SKY, SKY, SUNSET, SUN, STARS, VOID, MOON -> true;
				default -> false;
			};
		} else {
			return false;
		}
	}

	// ignored: getRendertypeEndGatewayShader (we replace the end portal rendering for shaders)
	// ignored: getRendertypeEndPortalShader (we replace the end portal rendering for shaders)

	public static boolean isPhase(IrisRenderingPipeline pipeline, WorldRenderingPhase phase) {
		if (pipeline != null) {
			return pipeline.getPhase() == phase;
		} else {
			return false;
		}
	}
}
