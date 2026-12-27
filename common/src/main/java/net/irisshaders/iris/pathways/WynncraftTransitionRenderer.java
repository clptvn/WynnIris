package net.irisshaders.iris.pathways;

import net.irisshaders.iris.ambience.AmbienceRenderTargetPool.Allocation;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import net.irisshaders.iris.gl.uniform.UniformUpdateFrequency;
import net.irisshaders.iris.samplers.PackSamplers;
import net.irisshaders.iris.uniforms.buffer.FrameUniforms;
import org.joml.Vector2f;
import org.joml.Vector3f;

import java.util.List;
import java.util.Map;

/**
 * Renders Wynncraft transition screen effects as a fullscreen overlay.
 */
public class WynncraftTransitionRenderer {
	private static final String FRAGMENT_SOURCE = """
		#version 330 core

		uniform sampler2D ColorTex;
		uniform float GameTime;
		uniform vec2 ScreenSize;
		uniform int TransType;
		uniform float TransProgress;
		uniform vec3 TransColor;

		in vec2 uv;
		out vec4 fragColor;

		const float PI = 3.14159265359;
		const float TAU = PI * 2.0;

		int irisW_hash(int x) { x += (x << 10); x ^= (x >> 6); x += (x << 3); x ^= (x >> 11); x += (x << 15); return x; }
		float irisW_noise2(vec2 p) { uvec2 x = uvec2(ivec2(p)); uvec2 q = 1103515245u * ((x >> 1u) ^ x.yx); return float(1103515245u * (q.x ^ (q.y >> 3u))) * (1.0 / 4294967295.0); } // integer lattice hash; the sin hash went blocky on NVIDIA Vulkan
		float irisW_noiseT(vec2 uv, float t1, float t2) { return fract(sin(uv.x * t1 + uv.y * t2) * 56789.0); }
		float irisW_smoothNoise(vec2 p) { vec2 i = floor(p); vec2 f = fract(p); float a = irisW_noise2(i); float b = irisW_noise2(i + vec2(1.0, 0.0)); float c = irisW_noise2(i + vec2(0.0, 1.0)); float d = irisW_noise2(i + vec2(1.0, 1.0)); vec2 u = f * f * (3.0 - 2.0 * f); return mix(a, b, u.x) + (c - a) * u.y * (1.0 - u.x) + (d - b) * u.x * u.y; }
		float irisW_fbm(vec2 p) { float v = 0.0; float a = 0.5; float freq = 1.0; for (int i = 0; i < 5; i++) { v += a * irisW_smoothNoise(p * freq); freq *= 2.0; a *= 0.5; } return v; }

		void main() {
		    if (TransType <= 0) { discard; return; }

		    vec2 ss = ScreenSize;
		    vec2 cuv = gl_FragCoord.xy / ss - 0.5;
		    float ar = ss.y / ss.x;
		    vec2 UV = cuv / vec2(ar, 1.0);
		    float prog = cos(TransProgress * PI / 2.0);
		    float gt = GameTime;
		    vec3 rgb = TransColor;
		    float rawA = TransProgress;
		    vec4 result = vec4(0.0);

		    switch (TransType) {
		        case 1: { result = vec4(rgb, (length((gl_FragCoord.xy / ss - 0.5) / vec2(ar, 1.0)) + 0.1 - prog * 1.5) * (1.0 - prog) * 100.0); break; }
		        case 2: { result = vec4(rgb, clamp(length(cuv * vec2(1.0, 2.0 / max(1.0 - rawA, 0.001))) - 1.0, 0.0, 1.0)); break; }
		        case 3: { result = vec4(0.0); float a3 = (atan(cuv.y, cuv.x) / PI / 2.0 + 0.5) * 30.0; float t3 = gt * 2000.0 + float(irisW_hash(int(a3)) % 100) * 64.2343; float s3 = (abs(fract(a3) - 0.5) * 20.0 / 30.0 - 0.2) * length(cuv) + 0.07 + (1.0 - rawA) * 0.05 + abs(fract(t3) - 0.5) * 0.25; if (s3 < 0.0) result = vec4(rgb, clamp(-s3 * 200.0, 0.0, 1.0)); break; }
		        case 4: { vec2 g4 = vec2(ivec2(gl_FragCoord.xy / 64.0) * 64); vec2 ig4 = gl_FragCoord.xy - g4 - 32.0; float sz4 = (g4.y / ss.y - rawA * 2.0 + 1.0) * 64.0; result = (abs(ig4.x) + abs(ig4.y) > sz4) ? vec4(rgb, 1.0) : vec4(0.0); break; }
		        case 5: { ivec2 g5 = ivec2(gl_FragCoord.xy / 64.0) * 64; result = abs(irisW_hash(g5.x ^ irisW_hash(g5.y)) % 256) < int(rawA * (length(vec2(g5) / ss - 0.5) * 2.0 + 1.0) * 256.0) ? vec4(rgb, 1.0) : vec4(0.0); break; }
		        case 6: { result = vec4(0.0); float r6 = length(UV); if (r6 >= 0.07 && r6 < 0.1 && rawA >= 0.99) { float a6 = fract(-atan(UV.y, UV.x) / TAU - gt * 1000.0); result = vec4(rgb, a6); } break; }
		        case 7: { vec2 c7 = cuv * (ss.x / ss.y); float d7 = length(c7) / length(vec2(1.0, ss.y / ss.x)); result = vec4(rgb, smoothstep(0.0, 1.0, d7 * 0.4)) * (1.0 - prog); break; }
		        case 8: { float s8 = 2.0 - abs((cuv.y - 0.5) / max(1.0 - prog, 0.001) - 1.0); result = vec4(rgb, step(0.0, s8)); break; }
		        case 9: { float s9 = 2.0 - abs((cuv.y + 0.5) / max(1.0 - prog, 0.001) - 1.0); result = vec4(rgb, step(0.0, s9)); break; }
		        case 10: { float s10 = 2.0 - abs((cuv.x - 0.5) / max(1.0 - prog, 0.001) - 1.0); result = vec4(rgb, step(0.0, s10)); break; }
		        case 11: { float s11 = 2.0 - abs((cuv.x + 0.5) / max(1.0 - prog, 0.001) - 1.0); result = vec4(rgb, step(0.0, s11)); break; }
		        case 12: { result = vec4(rgb, 1.0 - prog); break; }
		        case 13: { result = vec4(0.0); float top = 2.0 - abs((cuv.y - 0.5) / max(1.0 - prog, 0.001)); float bot = 2.0 - abs((cuv.y + 0.5) / max(1.0 - prog, 0.001)); if (UV.y > 0.4) result = vec4(rgb, step(0.0, top)); if (UV.y < -0.4) result = vec4(rgb, step(0.0, bot)); break; }
		        case 14: { float cp14 = atan(UV.y, UV.x) + prog * 2.0; result = vec4(rgb, step(sign(prog - mod(cp14, PI / 4.0)), 0.5)); break; }
		        case 15: { float os15 = PI / 2.0; float a15 = atan(UV.y, UV.x) + os15; float n15 = (a15 + PI) / TAU; n15 = n15 - floor(n15); result = vec4(rgb, step(n15, 1.0 - prog)); break; }
		        case 16: { float t16 = gt * 2000.0; result = vec4(rgb, irisW_noiseT(UV, t16 * 0.654321, t16 * (t16 * 0.654321 * 0.123456)) * (1.0 - prog)); break; }
		        case 17: { vec2 c17 = cuv * (ss.x / ss.y); float d17 = length(c17) / length(vec2(1.0, ss.y / ss.x)); float v17 = smoothstep(0.0, 1.0, d17 * 0.5) * irisW_fbm(c17 * 1.5 + vec2(gt * 4000.0 * 0.1, 0.0)); result = vec4(rgb, v17) * (1.0 - prog); break; }
		        case 18: { vec2 c18 = cuv * (ss.x / ss.y); float d18 = length(c18) / length(vec2(1.0, ss.y / ss.x)); float p18 = (ss.x / ss.y) + 0.1 * sin(gt * 3000.0); result = vec4(rgb, smoothstep(0.1, 1.0, d18 * 0.25 * p18)) * (1.0 - prog); break; }
		        case 19: { vec2 uv19 = (gl_FragCoord.xy / ss) * 2.0 - 1.0; uv19.x *= ss.x / ss.y; float p19 = rawA; float t19 = p19 * 8.5; float r19 = length(uv19); float th19 = atan(uv19.y, uv19.x); th19 += mix(0.0, 4.0, p19) * sin(r19 * 8.0 - t19 * 3.0) * (1.0 - p19); float mr19 = length(vec2(ss.x / ss.y, 1.0)); float a19 = smoothstep((1.0 - p19) * mr19 - 0.25, (1.0 - p19) * mr19, r19); float sc19 = sin(th19 * 6.0 + t19) * 0.5 + 0.5; vec3 pc19 = mix(vec3(0.741, 0.282, 0.910), vec3(0.545, 0.098, 0.749), sc19); result = mix(vec4(pc19, a19), vec4(0.667, 0.153, 0.812, 1.0), smoothstep(0.8, 1.0, p19)); break; }
		    }

		    // Read existing color, blend transition on top
		    vec4 existing = texture(ColorTex, uv);
		    fragColor = mix(existing, vec4(result.rgb, 1.0), result.a);
		}
		""";
	private final WynncraftPostPass pass;
	private final Vector2f screenSize = new Vector2f();
	private final Vector3f transColor = new Vector3f();
	private float gameTime;
	private int transType;
	private float transProgress;

	public WynncraftTransitionRenderer(PackSamplers samplers, FrameUniforms frameUniforms, Allocation allocation) {
		this.pass = new WynncraftPostPass(samplers, frameUniforms, allocation, "wynncraftTransition", FRAGMENT_SOURCE, List.of("ColorTex"), uniforms -> uniforms
			.uniform1f(UniformUpdateFrequency.CUSTOM, "GameTime", () -> this.gameTime)
			.uniform2f(UniformUpdateFrequency.CUSTOM, "ScreenSize", () -> this.screenSize)
			.uniform1i(UniformUpdateFrequency.CUSTOM, "TransType", () -> this.transType)
			.uniform1f(UniformUpdateFrequency.CUSTOM, "TransProgress", () -> this.transProgress)
			.uniform3f(UniformUpdateFrequency.CUSTOM, "TransColor", () -> this.transColor));
	}

	public void prepare(GpuTextureView target) {
		this.pass.prepare(target);
	}

	public void render(GpuTextureView colorTex, float gameTime, int type, float progress, int rgbColor) {
		if (type <= 0) return;

		this.gameTime = gameTime;
		this.transType = type;
		this.transProgress = progress;
		this.screenSize.set(colorTex.getWidth(0), colorTex.getHeight(0));
		this.transColor.set(((rgbColor >> 16) & 0xFF) / 255.0f, ((rgbColor >> 8) & 0xFF) / 255.0f, (rgbColor & 0xFF) / 255.0f);
		this.pass.render(colorTex, Map.of("ColorTex", colorTex));
	}

	public void destroy() {
		this.pass.destroy();
	}
}
