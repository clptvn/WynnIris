package net.irisshaders.iris.pathways;

import com.google.common.collect.ImmutableSet;
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.backend.opengl.GlStateManager;
import com.mojang.renderpearl.backend.opengl.GlTexture;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.vertex.VertexFormat;
import net.irisshaders.iris.gl.IrisRenderSystem;
import net.irisshaders.iris.gl.framebuffer.GlFramebuffer;
import net.irisshaders.iris.gl.program.Program;
import net.irisshaders.iris.gl.program.ProgramBuilder;
import net.irisshaders.iris.gl.sampler.GlSampler;
import net.irisshaders.iris.gl.uniform.UniformUpdateFrequency;
import net.irisshaders.iris.mixinterface.CustomPass;
import net.irisshaders.iris.uniforms.CapturedRenderingState;
import net.minecraft.client.Minecraft;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.joml.Vector3d;
import org.lwjgl.opengl.GL11C;
import org.lwjgl.opengl.GL30C;

import java.util.Optional;
import java.util.OptionalInt;

import static net.irisshaders.iris.pipeline.CompositeRenderer.COMPOSITE_PIPELINE;

/**
 * Post-process depth fog for biomes with custom close fog (e.g. Wynncraft Mist Woods).
 * <p>
 * Reads the depth buffer, reconstructs linear distance, and applies linear fog
 * using the biome's EnvironmentAttributes fog start/end values. Only active when
 * the player is in a biome with close fog (mushroom_fields on Wynncraft).
 * <p>
 * Follows the same swap-texture + framebuffer + copy-back pattern as
 * {@link WynncraftSkyboxRenderer}.
 */
public class WynncraftBiomeFogRenderer {
	private static final CustomPass EMPTY_PASS = () -> {};

	private static final String VERTEX_SOURCE = """
		#version 330 core
		in vec3 iris_Position;
		in vec2 iris_UV0;
		uniform mat4 projection;
		out vec2 uv;
		void main() {
		    gl_Position = projection * vec4(iris_Position, 1.0);
		    uv = iris_UV0;
		}
		""";

	private static final String FRAGMENT_SOURCE = """
		#version 330 core

		uniform sampler2D DepthTex;
		uniform sampler2D DepthTexNoTranslucents;
		// 26.2+: raw Minecraft depth is reverse-Z; flip to conventional (sky = 1) to match InvProjMat
		// (the undoRevZ'd projection Iris captures) and the sky/linearization math below.
		float irisW_depth(sampler2D depthSampler, vec2 coord) { return 1.0 - texture(depthSampler, coord).r; }
		uniform sampler2D ColorTex;
		uniform mat4 InvProjMat;
		uniform float FogStart;
		uniform float FogEnd;
		uniform vec3 FogColor;
		uniform vec3 UntintedFogColor;
		uniform float Opacity;
		uniform float FogDensity;
		uniform float SunTintReductionStrength;

		in vec2 uv;
		out vec4 fragColor;

		void main() {
		    float depth = irisW_depth(DepthTex, uv);
		    vec4 existing = texture(ColorTex, uv);

		    // Sun tint reduction: blend from the tinted fog color toward a
		    // chroma-preserved target. UntintedFogColor is computed Java-side as
		    // the biome's raw FOG_COLOR attribute, scaled to match vanilla's
		    // fog luminance, then low-pass filtered over time so view-direction
		    // color churn is damped. Vanilla fog path keeps its weather/darkness
		    // responsiveness; only the sun-direction hue is pulled back toward
		    // the natural biome color.
		    vec3 pickedFog = FogColor;
		    if (SunTintReductionStrength > 0.001) {
		        float strength = clamp(SunTintReductionStrength, 0.0, 1.0);
		        pickedFog = mix(FogColor, UntintedFogColor, strength);
		    }

		    // Fog color with minimum brightness floor.
		    // Dense fog scatters ambient light, so even at night it should feel
		    // misty/atmospheric rather than pitch black. Preserves the fog's hue
		    // but lifts it to a minimum luminance.
		    float fogLuma = dot(pickedFog, vec3(0.2126, 0.7152, 0.0722));
		    float minLuma = 0.12;
		    vec3 fog = pickedFog;
		    if (fogLuma < minLuma && fogLuma > 0.001) {
		        fog = pickedFog * (minLuma / fogLuma);
		    } else if (fogLuma <= 0.001) {
		        fog = vec3(0.08, 0.10, 0.08);
		    }

		    // Sky pixels (depth >= 1.0) get full fog color.
		    if (depth > 0.999999) {
		        fragColor = vec4(mix(existing.rgb, fog, FogDensity * Opacity), existing.a);
		        return;
		    }

		    // Use the pre-translucent depth (opaque-only) for fog distance.
		    // This ensures fog renders correctly behind glass/water: the fog
		    // samples the terrain depth behind the translucent surface, not
		    // the glass surface depth itself.
		    float opaqueDepth = irisW_depth(DepthTexNoTranslucents, uv);

		    // If the opaque depth is sky (nothing behind the glass), use full fog.
		    if (opaqueDepth > 0.999999) {
		        fragColor = vec4(mix(existing.rgb, fog, FogDensity * Opacity), existing.a);
		        return;
		    }

		    // Reconstruct linear view-space distance from opaque depth
		    vec4 viewPos = InvProjMat * vec4(uv * 2.0 - 1.0, opaqueDepth * 2.0 - 1.0, 1.0);
		    float linearDist = (abs(viewPos.w) > 1e-6) ? -viewPos.z / viewPos.w : 0.0;
		    linearDist = max(linearDist, 0.0);

		    // Linear fog: same math as vanilla custom_fog.glsl total_fog_value.
		    // Guard against degenerate fog (FogEnd == FogStart): fall back to full fog
		    // everywhere past FogStart rather than producing NaN from divide-by-zero.
		    float thickness = FogEnd - FogStart;
		    float fogFactor = thickness > 0.001
		        ? clamp((linearDist - FogStart) / thickness, 0.0, 1.0)
		        : (linearDist > FogStart ? 1.0 : 0.0);

		    // Apply user density, then biome transition opacity
		    fogFactor *= FogDensity * Opacity;

		    fragColor = vec4(mix(existing.rgb, fog, fogFactor), existing.a);
		}
		""";

	private int width;
	private int height;
	private Program program;
	private GlFramebuffer framebuffer;
	private int swapTexture;

	// Mutable state set before each render
	private int depthTexId;
	private int depthTexNoTranslucentsId;
	private int colorTexId;
	private float fogStart;
	private float fogEnd;
	private float opacity;
	private float fogDensity;
	private float sunTintReductionStrength;

	public WynncraftBiomeFogRenderer(int width, int height) {
		rebuild(width, height);
	}

	public void rebuild(int width, int height) {
		if (program != null) {
			program.destroy();
			program = null;
			framebuffer.destroy();
			framebuffer = null;
			GlStateManager._deleteTexture(swapTexture);
			swapTexture = 0;
		}

		this.width = width;
		this.height = height;

		ProgramBuilder builder = ProgramBuilder.begin("wynncraftBiomeFog",
			VERTEX_SOURCE, null, FRAGMENT_SOURCE, ImmutableSet.of());

		builder.uniformMatrix(UniformUpdateFrequency.ONCE, "projection",
			() -> new Matrix4f(2, 0, 0, 0, 0, 2, 0, 0, 0, 0, 0, 0, -1, -1, 0, 1));

		builder.uniformMatrix(UniformUpdateFrequency.PER_FRAME, "InvProjMat", () -> {
			Matrix4fc p = CapturedRenderingState.INSTANCE.getGbufferProjection();
			return p != null ? new Matrix4f(p).invert() : new Matrix4f();
		});

		builder.uniform1f(UniformUpdateFrequency.PER_FRAME, "FogStart", () -> fogStart);
		builder.uniform1f(UniformUpdateFrequency.PER_FRAME, "FogEnd", () -> fogEnd);
		builder.uniform3f(UniformUpdateFrequency.PER_FRAME, "FogColor", () -> {
			Vector3d c = CapturedRenderingState.INSTANCE.getFogColor();
			return new org.joml.Vector3f((float) c.x, (float) c.y, (float) c.z);
		});
		builder.uniform3f(UniformUpdateFrequency.PER_FRAME, "UntintedFogColor", () -> {
			Vector3d c = CapturedRenderingState.INSTANCE.getUntintedFogColor();
			return new org.joml.Vector3f((float) c.x, (float) c.y, (float) c.z);
		});
		builder.uniform1f(UniformUpdateFrequency.PER_FRAME, "Opacity", () -> opacity);
		builder.uniform1f(UniformUpdateFrequency.PER_FRAME, "FogDensity", () -> fogDensity);
		builder.uniform1f(UniformUpdateFrequency.PER_FRAME, "SunTintReductionStrength", () -> sunTintReductionStrength);

		builder.addDynamicSampler(() -> depthTexId, GlSampler.NEAREST, "DepthTex");
		builder.addDynamicSampler(() -> depthTexNoTranslucentsId, GlSampler.NEAREST, "DepthTexNoTranslucents");
		builder.addDynamicSampler(() -> colorTexId, GlSampler.NEAREST, "ColorTex");

		swapTexture = GlStateManager._genTexture();
		IrisRenderSystem.texImage2D(swapTexture, GL30C.GL_TEXTURE_2D, 0, GL30C.GL_RGBA8,
			width, height, 0, GL30C.GL_RGBA, GL30C.GL_UNSIGNED_BYTE, null);

		this.framebuffer = new GlFramebuffer();
		framebuffer.addColorAttachment(0, swapTexture);
		this.program = builder.build();
	}

	public void render(int depthTexId, int depthTexNoTranslucentsId, GlTexture colorTex, float fogStart, float fogEnd, float opacity, float fogDensity, float sunTintReductionStrength) {
		if (opacity <= 0.001f || fogDensity <= 0.001f) return;

		this.depthTexId = depthTexId;
		this.depthTexNoTranslucentsId = depthTexNoTranslucentsId;
		this.colorTexId = colorTex.iris$getGlId();
		this.fogStart = fogStart;
		this.fogEnd = fogEnd;
		this.opacity = opacity;
		this.fogDensity = fogDensity;
		this.sunTintReductionStrength = sunTintReductionStrength;

		GpuBuffer indices = RenderSystem.getSequentialBuffer(PrimitiveTopology.QUADS).getBuffer(6);
		var type = RenderSystem.getSequentialBuffer(PrimitiveTopology.QUADS).type();

		try (RenderPass pass = RenderSystem.getDevice().createCommandEncoder().createRenderPass(
			() -> "Wynncraft Biome Fog",
			Minecraft.getInstance().gameRenderer.mainRenderTarget().getColorTextureView(),
			Optional.empty())) {

			pass.setPipeline(RenderSystem.getCompiledPipeline(COMPOSITE_PIPELINE));
			pass.iris$setCustomPass(EMPTY_PASS);

			program.use();
			framebuffer.bind();

			pass.setIndexBuffer(indices, type);
			pass.setVertexBuffer(0, FullScreenQuadRenderer.INSTANCE.getQuad().slice());

			pass.drawIndexed(6, 1, 0, 0, 0);
		}
		Program.unbind();

		framebuffer.bindAsReadBuffer();
		IrisRenderSystem.copyTexSubImage2D(colorTex.glId(), GL11C.GL_TEXTURE_2D,
			0, 0, 0, 0, 0, width, height);
	}

	public void destroy() {
		if (program != null) {
			program.destroy();
			program = null;
		}
		if (framebuffer != null) {
			framebuffer.destroy();
			framebuffer = null;
		}
		if (swapTexture != 0) {
			GlStateManager._deleteTexture(swapTexture);
			swapTexture = 0;
		}
	}
}
