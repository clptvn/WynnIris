package net.irisshaders.iris.pathways;

import net.irisshaders.iris.ambience.AmbienceRenderTargetPool.Allocation;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import net.irisshaders.iris.gl.uniform.UniformUpdateFrequency;
import net.irisshaders.iris.samplers.PackSamplers;
import net.irisshaders.iris.uniforms.CapturedRenderingState;
import net.irisshaders.iris.uniforms.buffer.FrameUniforms;
import org.joml.Vector3d;
import org.joml.Vector3f;

import java.util.List;
import java.util.Map;

/**
 * Post-process depth fog for biomes with custom close fog (Wynncraft's Mist Woods).
 * <p>
 * Reads the depth buffer, reconstructs linear distance, and applies linear fog using the biome's
 * EnvironmentAttributes fog start/end values. Only active in mushroom_fields on Wynncraft.
 */
public class WynncraftBiomeFogRenderer {
	private static final String FRAGMENT_SOURCE = """
		#version 330 core

		uniform sampler2D DepthTex;
		uniform sampler2D DepthTexNoTranslucents;
		// 26.2+: raw Minecraft depth is reverse-Z; flip to conventional (sky = 1) to match InvProjMat
		// (the undoRevZ'd projection Iris captures) and the sky/linearization math below.
		#define irisW_depth(depthSampler, coord) (1.0 - texture(depthSampler, coord).r)
		uniform sampler2D ColorTex;
		uniform mat4 gbufferProjectionInverse;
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
		    vec4 viewPos = gbufferProjectionInverse * vec4(uv * 2.0 - 1.0, opaqueDepth * 2.0 - 1.0, 1.0);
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
	private final WynncraftPostPass pass;
	private final Vector3f fogColor = new Vector3f();
	private final Vector3f untintedFogColor = new Vector3f();
	private float fogStart;
	private float fogEnd;
	private float opacity;
	private float fogDensity;
	private float sunTintReductionStrength;

	public WynncraftBiomeFogRenderer(PackSamplers samplers, FrameUniforms frameUniforms, Allocation allocation) {
		this.pass = new WynncraftPostPass(samplers, frameUniforms, allocation, "wynncraftBiomeFog", FRAGMENT_SOURCE,
			List.of("DepthTex", "DepthTexNoTranslucents", "ColorTex"), uniforms -> uniforms
				.uniform1f(UniformUpdateFrequency.CUSTOM, "FogStart", () -> this.fogStart)
				.uniform1f(UniformUpdateFrequency.CUSTOM, "FogEnd", () -> this.fogEnd)
				.uniform3f(UniformUpdateFrequency.CUSTOM, "FogColor", () -> this.fogColor)
				.uniform3f(UniformUpdateFrequency.CUSTOM, "UntintedFogColor", () -> this.untintedFogColor)
				.uniform1f(UniformUpdateFrequency.CUSTOM, "Opacity", () -> this.opacity)
				.uniform1f(UniformUpdateFrequency.CUSTOM, "FogDensity", () -> this.fogDensity)
				.uniform1f(UniformUpdateFrequency.CUSTOM, "SunTintReductionStrength", () -> this.sunTintReductionStrength));
	}

	public void prepare(GpuTextureView target) {
		this.pass.prepare(target);
	}

	public void render(GpuTextureView depthTex, GpuTextureView depthTexNoTranslucents, GpuTextureView colorTex, float fogStart, float fogEnd,
					   float opacity, float fogDensity, float sunTintReductionStrength) {
		if (opacity <= 0.001f || fogDensity <= 0.001f) return;

		this.fogStart = fogStart;
		this.fogEnd = fogEnd;
		this.opacity = opacity;
		this.fogDensity = fogDensity;
		this.sunTintReductionStrength = sunTintReductionStrength;
		Vector3d fog = CapturedRenderingState.INSTANCE.getFogColor();
		this.fogColor.set((float) fog.x, (float) fog.y, (float) fog.z);
		Vector3d untinted = CapturedRenderingState.INSTANCE.getUntintedFogColor();
		this.untintedFogColor.set((float) untinted.x, (float) untinted.y, (float) untinted.z);

		this.pass.render(colorTex, Map.of("DepthTex", depthTex, "DepthTexNoTranslucents", depthTexNoTranslucents, "ColorTex", colorTex));
	}

	public void destroy() {
		this.pass.destroy();
	}
}
