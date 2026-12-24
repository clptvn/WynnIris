package net.irisshaders.iris.pathways;

import com.google.common.collect.ImmutableSet;
import com.mojang.blaze3d.buffers.GpuBuffer;
import com.mojang.blaze3d.opengl.GlStateManager;
import com.mojang.blaze3d.opengl.GlTexture;
import com.mojang.blaze3d.systems.RenderPass;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.VertexFormat;
import net.irisshaders.iris.gl.IrisRenderSystem;
import net.irisshaders.iris.gl.framebuffer.GlFramebuffer;
import net.irisshaders.iris.gl.program.Program;
import net.irisshaders.iris.gl.program.ProgramBuilder;
import net.irisshaders.iris.gl.sampler.GlSampler;
import net.irisshaders.iris.gl.texture.InternalTextureFormat;
import net.irisshaders.iris.gl.uniform.UniformUpdateFrequency;
import net.irisshaders.iris.mixinterface.CustomPass;
import net.irisshaders.iris.uniforms.CapturedRenderingState;
import net.minecraft.client.Minecraft;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.joml.Vector3f;
import org.lwjgl.opengl.GL11C;
import org.lwjgl.opengl.GL30C;

import java.util.OptionalInt;

import static net.irisshaders.iris.pipeline.CompositeRenderer.COMPOSITE_PIPELINE;

/**
 * Renders Wynncraft custom skybox effects as post-process passes.
 * <p>
 * The skybox variant ID is detected CPU-side by reading item texture pixels in
 * ItemStackStateLayerMixin (no GL version requirement). Runs as three passes at
 * different pipeline stages:
 * <ol>
 *   <li><b>Sky Paint</b> (pre-translucent, {@link #renderSkyPaint}) — paints the
 *       procedural skybox at sky-depth pixels of the pack's scene color (colortex0)
 *       BEFORE translucent rendering, so glass, water and Wynncraft VFX display
 *       entities (rifts, fog, etc.) blend over the skybox. Mirrors Wynncraft RP's
 *       architecture where skybox entities render in the translucent pass.</li>
 *   <li><b>Sky Restore</b> (after the pack's final pass, {@link #renderSkyRestore}) —
 *       the pack lights, fogs and tonemaps the painted sky, so sky nothing drew over
 *       gets the exact skybox back.</li>
 *   <li><b>Scene Effects</b> (end of frame, {@link #renderSceneEffects}) — applies
 *       atmospheric tint, distance fog, and darkening to terrain/entities. Leaves
 *       sky pixels untouched.</li>
 * </ol>
 * <p>
 * The passes share one program; the {@code Mode} uniform selects the branch.
 * Follows the {@link net.irisshaders.iris.pathways.colorspace.ColorSpaceFragmentConverter}
 * pattern: swap texture + framebuffer → draw fullscreen quad → copy back.
 */
public class WynncraftSkyboxRenderer {
	private static final CustomPass EMPTY_PASS = () -> {};

	// Skybox 9 (Void) helpers, ported from Wynncraft RP skybox.glsl. Shared with the dome fallback in EntityPatcher,
	// which needs one function per string. The caller blends fbm noise for the background, then adds
	// irisW_voidStars and irisW_voidCubes on top.
	public static final String[] VOID_HELPERS = {
		"""
		float irisW_voidHash(vec2 point) {
		    vec3 p = fract(vec3(point.xyx) * 0.1031);
		    p += dot(p, p.yzx + 33.33);
		    return fract((p.x + p.y) * p.z);
		}""",
		"""
		float irisW_voidLine(float pixels, float width) {
		    return 1.0 - smoothstep(width * 0.5 - 0.5, width * 0.5 + 0.5, pixels);
		}""",
		"""
		float irisW_voidTwinkle(float cycle, float cycles, float phase) {
		    return 0.5 + 0.5 * sin(6.28318530718 * fract(cycle * cycles + phase));
		}""",
		// Cube face of the direction in x, then its position in pixels with y pointing down the sky
		"""
		vec3 irisW_voidFace(vec3 direction, float facePixels) {
		    vec3 a = abs(direction);
		    vec2 uv;
		    float face;
		    if (a.x >= a.y && a.x >= a.z) {
		        uv = vec2(-direction.z * sign(direction.x), -direction.y) / a.x;
		        face = direction.x > 0.0 ? 0.0 : 1.0;
		    } else if (a.z >= a.y) {
		        uv = vec2(direction.x * sign(direction.z), -direction.y) / a.z;
		        face = direction.z > 0.0 ? 2.0 : 3.0;
		    } else {
		        uv = vec2(direction.x, direction.z * sign(direction.y)) / a.y;
		        face = direction.y > 0.0 ? 4.0 : 5.0;
		    }
		    return vec3(face, (atan(uv) * (2.0 / 3.14159265359) + 0.5) * facePixels);
		}""",
		// Pixels from a point on a face to the direction, on the plane touching the sky there, so sprites stay square
		"""
		vec2 irisW_voidTangent(vec3 direction, float face, vec2 center, float facePixels) {
		    float s = mod(face, 2.0) == 0.0 ? 1.0 : -1.0;
		    vec3 normal = face < 2.0 ? vec3(s, 0.0, 0.0) : face < 4.0 ? vec3(0.0, 0.0, s) : vec3(0.0, s, 0.0);
		    vec3 axisU = face < 2.0 ? vec3(0.0, 0.0, -s) : face < 4.0 ? vec3(s, 0.0, 0.0) : vec3(1.0, 0.0, 0.0);
		    vec3 axisV = face < 4.0 ? vec3(0.0, -1.0, 0.0) : vec3(0.0, 0.0, s);
		    vec2 uv = tan((center / facePixels - 0.5) * (3.14159265359 / 2.0));
		    vec3 c = normalize(normal + uv.x * axisU + uv.y * axisV);
		    vec3 tangentU = normalize(axisU - dot(axisU, c) * c);
		    vec3 tangentV = cross(c, tangentU);
		    tangentV *= sign(dot(tangentV, axisV));
		    return vec2(dot(direction, tangentU), dot(direction, tangentV)) / dot(direction, c) * (2.0 * facePixels / 3.14159265359);
		}""",
		"""
		float irisW_voidSparkle(vec2 p) {
		    float star = sqrt(abs(p.x)) + sqrt(abs(p.y));
		    float sharp = 1.0 - smoothstep(7.25, 8.75, star * star);
		    float glow = 0.35 * (1.0 - smoothstep(0.0, 5.6, length(p)));
		    return max(sharp, glow);
		}""",
		// Density is the chance a dust cell keeps its star, so the dust clusters where it is high
		"""
		vec3 irisW_voidStars(vec3 color, vec2 pixel, float face, float cycle, float facePixels, float density) {
		    vec3 dustColor = vec3(0.859, 0.843, 0.918);
		    vec3 sparkleColor = vec3(0.953, 0.851, 0.569);
		    float cells = 64.0;
		    vec2 twinkleCycles = vec2(191.0, 382.0);
		    vec2 sparkleCycles = vec2(40.0, 40.0);
		    float spacing = facePixels / cells;
		    vec2 cell = floor(pixel / spacing);
		    vec2 key = cell + vec2(face * 97.0, 0.0);
		    float kind = irisW_voidHash(key + 41.0);
		    if (kind < 0.35) return color;
		    vec2 jitter = vec2(irisW_voidHash(key), irisW_voidHash(key + 17.0));
		    // Same test as the pack: kind is below 1, so sparkles never show there either
		    if (kind > 2.0) {
		        float twinkle = irisW_voidTwinkle(cycle, floor(sparkleCycles.x + sparkleCycles.y * jitter.y), jitter.x);
		        float sparkle = irisW_voidSparkle(pixel - (cell + 0.5) * spacing) * smoothstep(0.1, 0.5, twinkle);
		        return mix(color, sparkleColor, sparkle);
		    }
		    if (irisW_voidHash(key + 5.0) >= density) return color;
		    vec2 center = (cell + 0.2 + 0.6 * jitter) * spacing;
		    float size = mix(0.5, 1.5, jitter.y * jitter.y);
		    float fromCenter = length(pixel - center);
		    if (fromCenter >= size + 0.5) return color;
		    float twinkle = irisW_voidTwinkle(cycle, floor(twinkleCycles.x + twinkleCycles.y * kind), jitter.x);
		    float dust = 1.0 - smoothstep(size - 0.5, size + 0.5, fromCenter);
		    return mix(color, dustColor, dust * (0.55 + 0.45 * twinkle));
		}""",
		"""
		float irisW_voidCubeSides(vec2 point, vec2 axis, vec2 first, vec2 second) {
		    vec2 normal = normalize(vec2(-axis.y, axis.x));
		    return abs(dot(normal, point)) - abs(dot(normal, first)) - abs(dot(normal, second));
		}""",
		// A turned, tipped and rolled cube, shading the face the view ray enters last
		"""
		vec3 irisW_voidCube(vec3 color, vec2 offset, float extent, vec2 outline, vec3 angles, vec2 key) {
		    vec3 darkColor = vec3(0.082, 0.071, 0.102);
		    vec3 stoneColor = vec3(0.129, 0.114, 0.165);
		    vec3 lightColor = vec3(0.184, 0.157, 0.227);
		    vec3 shineColor = vec3(0.247, 0.216, 0.302);
		    vec3 outlineColor = vec3(0.482, 0.271, 0.467);
		    float texels = 6.0;
		    vec2 roll = vec2(cos(angles.z), sin(angles.z));
		    vec2 point = vec2(dot(offset, roll), dot(offset, vec2(-roll.y, roll.x))) / extent;
		    vec2 yaw = vec2(cos(angles.x), sin(angles.x));
		    vec2 tilt = vec2(cos(angles.y), sin(angles.y));
		    vec3 axisX = vec3(yaw.x, yaw.y * tilt.y, -yaw.y * tilt.x);
		    vec3 axisY = vec3(0.0, tilt.x, tilt.y);
		    vec3 axisZ = vec3(yaw.y, -yaw.x * tilt.y, yaw.x * tilt.x);
		    float side = extent * max(irisW_voidCubeSides(point, axisX.xy, axisY.xy, axisZ.xy),
		        max(irisW_voidCubeSides(point, axisY.xy, axisX.xy, axisZ.xy), irisW_voidCubeSides(point, axisZ.xy, axisX.xy, axisY.xy)));
		    vec3 across = vec3(dot(axisX.xy, point), dot(axisY.xy, point), dot(axisZ.xy, point));
		    vec3 depth = vec3(axisX.z, axisY.z, axisZ.z);
		    vec3 entry = -(1.0 + sign(depth) * across) / max(abs(depth), 1e-4);
		    float enter = max(entry.x, max(entry.y, entry.z));
		    vec3 hit = across + depth * enter;
		    vec3 face = entry.y == enter ? vec3(hit.xz, 1.0) : entry.z == enter ? vec3(hit.xy, 0.75) : vec3(hit.yz, 0.55);
		    vec2 texel = clamp(floor((face.xy * 0.5 + 0.5) * texels), 0.0, texels - 1.0);
		    float grain = 0.65 * irisW_voidHash(key + floor(texel * 0.5) * 3.1 + face.z * 29.0)
		        + 0.35 * irisW_voidHash(key + texel * 5.3 + face.z * 31.0);
		    vec3 stone = mix(darkColor, stoneColor, step(0.3, grain));
		    stone = mix(stone, lightColor, step(0.65, grain));
		    stone = mix(stone, shineColor, step(0.88, grain));
		    color = mix(color, stone * face.z, 1.0 - smoothstep(-0.5, 0.5, side));
		    return mix(color, outlineColor, irisW_voidLine(abs(side - outline.x - outline.y * 0.5), outline.y));
		}""",
		// Cubes rise through the face and wrap, fading out before its top or bottom edge so seams never cut them
		"""
		vec3 irisW_voidCubes(vec3 color, vec3 direction, vec2 pixel, float face, float cycle, float facePixels) {
		    float cells = 8.0;
		    float chance = 0.3;
		    float riseCycles = 2.0;
		    vec2 spinCycles = vec2(20.0, 40.0);
		    vec2 bobCycles = vec2(40.0, 40.0);
		    float spacing = facePixels / cells;
		    float rise = fract(cycle * riseCycles) * facePixels;
		    vec2 p = pixel + vec2(0.0, rise);
		    vec2 cell = floor(p / spacing);
		    vec2 key = vec2(cell.x + face * cells, mod(cell.y, cells)) + 300.0;
		    if (irisW_voidHash(key) > chance) return color;
		    vec3 shape = vec3(irisW_voidHash(key + 11.0), irisW_voidHash(key + 23.0), irisW_voidHash(key + 37.0));
		    float extent = mix(5.5, 11.0, shape.x * shape.x);
		    vec2 outline = vec2(0.3 * extent + 1.5, max(0.3 * extent, 2.5));
		    float bob = 5.0;
		    float reach = 1.74 * extent + 1.5 * (outline.x + outline.y + 0.5);
		    // Face pixels stretch up to 1.7x near the corners, so leave that much room to the cell edge
		    vec2 center = (cell + 0.5) * spacing + (shape.yz * 2.0 - 1.0) * max(spacing * 0.5 - 1.7 * (reach + bob), 0.0);
		    vec2 still = p - center;
		    if (dot(still, still) > 2.9 * (reach + bob + 1.0) * (reach + bob + 1.0)) return color;
		    still = irisW_voidTangent(direction, face, center - vec2(0.0, rise), facePixels);
		    float bobPhase = irisW_voidHash(key + 53.0);
		    float sway = sin(6.28318530718 * fract(cycle * floor(bobCycles.x + bobCycles.y * bobPhase) + bobPhase));
		    vec2 offset = still - vec2(0.0, bob * sway);
		    if (dot(offset, offset) > reach * reach) return color;
		    vec2 motion = vec2(irisW_voidHash(key + 67.0), irisW_voidHash(key + 79.0));
		    float spin = floor(spinCycles.x + spinCycles.y * fract(motion.x * 2.0)) * sign(motion.x - 0.5);
		    vec3 angles = vec3(6.28318530718 * fract(cycle * spin + shape.x), mix(0.35, 0.8, motion.y) + 0.2 * sway,
		        6.28318530718 * fract(motion.y * 5.0) + 0.25 * sway);
		    float height = center.y - rise;
		    float edge = min(height, facePixels - height);
		    float fade = smoothstep(reach + bob, reach + bob + spacing * 0.5, edge);
		    return mix(color, irisW_voidCube(color, offset, extent, outline, angles, key), fade);
		}"""
	};

	// Vertex shader: same as colorSpace.vsh — transforms quad position and passes UV.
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

	// Fragment shader: reads detection texture, depth buffer, reconstructs world direction,
	// computes procedural skybox, blends with existing color.
	private static final String FRAGMENT_SOURCE = """
		#version 330 core

		uniform sampler2D DepthTex;
		uniform sampler2D ColorTex;
		uniform sampler2D DhDepthTex;
		uniform sampler2D VoxyDepthTex;
		// Sky restore: the scene as the sky paint left it, and as it was once translucents had drawn.
		uniform sampler2D PaintTex;
		uniform sampler2D AfterTex;
		uniform mat4 InvProjMat;
		uniform mat4 InvViewMat;
		uniform float GameTime;
		uniform float Opacity;
		uniform float SceneDarkening;
		uniform float LodFarPlane;
		uniform float VoxyLodNear;
		uniform int SkyboxId;
		uniform bool HasDH;
		uniform bool HasVoxy;
		// Mode: 0 = sky paint (pre-translucent), 1 = scene effects (end of frame), 2 = sky restore (after the final pass),
		// 4 = late sky paint (after the final pass, when there was no paint)
		uniform int Mode;
		// The sky paint writes colour ^ PaintExponent. The pack tonemaps whatever is painted into its scene colour,
		// and packs that work in linear light (Photon, Mellow) show a colour written as it is several times too
		// bright. Sky nothing drew over gets the exact colour back afterwards (Mode 2), but the pack's
		// anti-aliasing has already mixed the bright sky into every block edge: light pixels all through thin
		// far geometry (Voxy's far leaves keep their holes). 1 for packs that show a painted colour about right.
		uniform float PaintExponent;
		// Flashback green screen fill: flat SolidColor over sky pixels.
		uniform int SolidFill;
		uniform vec3 SolidColor;
		uniform float SolidOpacity;

		in vec2 uv;
		out vec4 fragColor;

		// === Constants ===
		#define PI 3.14159265359
		#define TAU (PI * 2.0)

		// === Noise utilities (ported from Wynncraft util.glsl) ===

		float wRandom(float seed) {
		    return fract(57128.836 * sin(dot(vec2(seed), vec2(12.77251, 72.37871))));
		}

		float wNoise(vec2 p) {
		    return fract(sin(dot(p, vec2(12.9898, 78.233))) * 43758.5453);
		}

		float wSmoothNoise(vec2 p) {
		    vec2 i = floor(p); vec2 f = fract(p);
		    float a = wNoise(i); float b = wNoise(i + vec2(1.0, 0.0));
		    float c = wNoise(i + vec2(0.0, 1.0)); float d = wNoise(i + vec2(1.0, 1.0));
		    vec2 u = f * f * (3.0 - 2.0 * f);
		    return mix(a, b, u.x) + (c - a) * u.y * (1.0 - u.x) + (d - b) * u.x * u.y;
		}

		float wFbm2(vec2 p) {
		    float v = 0.0, a = 0.5, freq = 1.0;
		    for (int i = 0; i < 5; i++) {
		        v += a * wSmoothNoise(p * freq);
		        freq *= 2.0; a *= 0.5;
		    }
		    return v;
		}

		float wFbm3(vec3 p) {
		    return wFbm2(p.xy) + wFbm2(p.yz) + wFbm2(p.zx);
		}

		vec3 wHsvToRgb(vec3 c) {
		    vec4 K = vec4(1.0, 2.0/3.0, 1.0/3.0, 3.0);
		    vec3 p = abs(fract(c.xxx + K.xyz) * 6.0 - K.www);
		    return c.z * mix(K.xxx, clamp(p - K.xxx, 0.0, 1.0), c.y);
		}

		vec3 wRotateAxis(vec3 v, vec3 ax, float angle) {
		    return mix(dot(v, ax) * ax, v, cos(angle)) + cross(ax, v) * sin(angle);
		}

		float wCrystalNoise(vec3 position, float time) {
		    int iterations = 8;
		    float start = 2.20, expand = 1.20;
		    float edgeThickness = 0.25;
		    vec3 axis1 = vec3(0.8506, 0.5257, 0.0000);
		    vec3 axis2 = vec3(0.0000, 0.5257, 0.8506);
		    float angle1 = PI / 7.0, angle2 = PI / 27.0;
		    float expand1 = 1.00, expand2 = 1.25;
		    float centralise = 0.5, dampen = 1.8;

		    float noise = 0.0;
		    float scale = start;
		    vec3 travel1 = position;
		    vec3 travel2 = abs(fract(position) - 0.5) * 0.15;

		    for (int iteration = 0; iteration < iterations; iteration++) {
		        travel1 = wRotateAxis(travel1, axis1, angle1);
		        travel1 *= expand1;
		        vec3 point = cos(travel1 * scale + travel2 + time);
		        noise += sin(TAU * dot(point, vec3(0.3))) * 0.5 + 0.5;
		        scale *= expand;
		        travel2 += cos(smoothstep(0.0, edgeThickness, point));
		        travel2 = wRotateAxis(travel2, axis2, angle2);
		        travel2 *= expand2;
		    }

		    noise = noise / float(iterations);
		    noise = noise * 2.0 - 1.0;
		    noise = pow(abs(noise), centralise) * sign(noise);
		    noise = noise * 0.5 + 0.5;
		    noise = pow(noise, dampen);
		    return noise;
		}

		// === Lightning system (ported from Wynncraft skybox.glsl) ===

		float wLightningBolt(vec2 uv2, vec2 start, vec2 end, float seed, float width) {
		    vec2 dir = end - start;
		    float len = length(dir);
		    vec2 norm = dir / len;
		    vec2 perp = vec2(-norm.y, norm.x);
		    vec2 toPoint = uv2 - start;
		    float t = clamp(dot(toPoint, norm) / len, 0.0, 1.0);
		    float across = dot(toPoint, perp);

		    float disp = 0.0;
		    disp += 0.06 * sin(t * 8.0 + seed * 3.7) * smoothstep(0.0, 0.3, t) * smoothstep(1.0, 0.7, t);
		    disp += 0.03 * sin(t * 17.0 + seed * 7.1);
		    disp += 0.015 * sin(t * 31.0 + seed * 11.3);
		    disp += 0.008 * sin(t * 61.0 + seed * 19.7);

		    float dist = abs(across - disp);
		    float core = smoothstep(width * 0.5, 0.0, dist);
		    float glow1 = smoothstep(width * 3.0, 0.0, dist) * 0.6;
		    float glow2 = smoothstep(width * 8.0, 0.0, dist) * 0.2;
		    float bolt = (core + glow1 + glow2) * step(0.0, t) * step(t, 1.0);

		    float branch = 0.0;
		    // Branch 1
		    float bt1 = 0.4 + 0.2 * fract(seed * 1.618);
		    vec2 branchPt1 = start + dir * bt1 + perp * disp;
		    vec2 branchEnd1 = branchPt1 + vec2(0.08, -0.12) + vec2(fract(seed * 2.71) * 0.1 - 0.05, 0.0);
		    {
		        vec2 bd = branchEnd1 - branchPt1; float bl = length(bd);
		        vec2 bn = bd / bl; vec2 bp = vec2(-bn.y, bn.x);
		        vec2 tp = uv2 - branchPt1;
		        float bt = clamp(dot(tp, bn) / bl, 0.0, 1.0);
		        float ba = dot(tp, bp);
		        float bd2 = 0.04 * sin(bt * 12.0 + seed * 5.3);
		        float bd3 = abs(ba - bd2);
		        branch += smoothstep(width * 0.3, 0.0, bd3) * step(0.0, bt) * step(bt, 1.0);
		        branch += smoothstep(width * 2.0, 0.0, bd3) * 0.4 * step(0.0, bt) * step(bt, 1.0);
		    }
		    // Branch 2
		    float bt2 = 0.65 + 0.15 * fract(seed * 2.414);
		    vec2 branchPt2 = start + dir * bt2 + perp * disp;
		    vec2 branchEnd2 = branchPt2 + vec2(-0.10, -0.09) + vec2(fract(seed * 1.41) * 0.08 - 0.04, 0.0);
		    {
		        vec2 bd = branchEnd2 - branchPt2; float bl = length(bd);
		        vec2 bn = bd / bl; vec2 bp = vec2(-bn.y, bn.x);
		        vec2 tp = uv2 - branchPt2;
		        float bt = clamp(dot(tp, bn) / bl, 0.0, 1.0);
		        float ba = dot(tp, bp);
		        float bd2 = 0.03 * sin(bt * 15.0 + seed * 8.1);
		        float bd3 = abs(ba - bd2);
		        branch += smoothstep(width * 0.25, 0.0, bd3) * step(0.0, bt) * step(bt, 1.0);
		        branch += smoothstep(width * 2.0, 0.0, bd3) * 0.35 * step(0.0, bt) * step(bt, 1.0);
		    }
		    return clamp(bolt + branch * 0.7, 0.0, 1.0);
		}

		float wLightningFlash(float time, float seed) {
		    float period = 35.0 + 25.0 * wRandom(seed);
		    float phase = fract((time + seed * 37.3) / period);
		    float numFlashes = floor(wRandom(seed + floor((time + seed * 37.3) / period) * 7.91) * 3.0) + 1.0;
		    float spacing = 0.012 + 0.018 * wRandom(seed + 44.1);
		    float duration = 0.025 + 0.015 * wRandom(seed + 88.3);
		    float result = 0.0;
		    for (int f = 0; f < 3; f++) {
		        if (float(f) >= numFlashes) break;
		        float offset = float(f) * spacing;
		        float brightness = pow(0.55, float(f));
		        result += brightness * smoothstep(0.0, 0.003, phase - offset)
		            * smoothstep(duration + offset, duration + offset - 0.008, phase);
		    }
		    return clamp(result, 0.0, 1.0);
		}

		float wDistantCloudFlash(float time, float seed) {
		    float period = 40.0 + 80.0 * wRandom(seed + 100.0);
		    float phase = fract((time + seed * 53.7) / period);
		    float duration = 0.08 + 0.06 * wRandom(seed + 200.0);
		    float envelope = smoothstep(0.0, duration * 0.4, phase) * smoothstep(duration, duration * 0.6, phase);
		    return envelope * 0.18;
		}

		// === Skybox effects (ported from Wynncraft skybox.glsl) ===

		// Set while a sky colour is wanted as fog over terrain: thin sky objects (the void's stars and cubes,
		// lightning bolts) are left out, or they would be drawn across the terrain.
		bool irisW_fogOnly = false;

		// Case 0 (rainbow — experimental)
		vec4 skyboxRainbow(float time, vec3 dir) {
		    float speed = 0.02;
		    vec3 col = wHsvToRgb(vec3(dir.x - time * speed, 1.0, 1.0));
		    return vec4(col, 1.0);
		}

		// Case 1: Memory Mist
		vec4 skyboxMemoryMist(float time, vec3 dir) {
		    vec3 mistColor = vec3(0.89, 0.91, 0.95);
		    float shiftS = 0.025 * time;
		    float mystifyA = wFbm3(dir + vec3(0.0, sin(shiftS), 0.0));
		    vec2 reMiss = vec2(0.8 * wFbm3(vec3(dir.xy + vec2(mystifyA, 0.1), 0.0)),
		                       wFbm3(vec3(dir.yz - mystifyA, 0.0)));
		    float mystifyB = wFbm3(0.25 * (dir + vec3(0.0, atan(reMiss.x, reMiss.y) / PI, 0.0)));
		    vec3 col = mix(vec3(-0.15), mistColor + vec3(0.25), mystifyB);
		    return vec4(col, 1.0);
		}

		// Case 2: Memory Fog
		vec4 skyboxMemoryFog(float time, vec3 dir) {
		    vec3 fogColor = vec3(0.55, 0.5, 0.6);
		    float shiftS = -0.05 * time;
		    vec3 pos = dir + 0.25 * vec3(sin(shiftS), shiftS, cos(shiftS));
		    float noises = wFbm3(pos + vec3(0.2, 0.3, 0.2)) * 0.3;
		    float redir = dir.y + noises;
		    float q = (1.0 - redir * redir * 1.4) * 0.9;
		    float fogAlpha = 1.0 - smoothstep(0.0, 0.6, redir);
		    return vec4(mix(vec3(-0.2), fogColor + vec3(0.2), q), 0.85 * fogAlpha);
		}

		// Shared base: Red Cloudy (used by stormy, war, red lightning)
		vec3 skyboxRedCloudyColor(float time, vec3 dir) {
		    float speed = 0.01;
		    float intensity = 2.5, scale = 1.2;
		    vec3 c1 = vec3(0.600, 0.000, 0.000), c2 = vec3(1.000, 0.200, 0.000);
		    vec3 c3 = vec3(0.000, 0.200, 0.000), c4 = vec3(1.000, 0.600, 0.600);
		    vec3 c5 = vec3(0.300, 0.300, 0.300), c6 = vec3(1.200, 1.200, 1.200);

		    float shift = time * speed;
		    vec3 p1 = dir * intensity + vec3(0.0, shift, shift);
		    float n1 = wFbm3(scale * p1);
		    vec2 p2 = vec2(wFbm3(vec3(p1.xy + n1, 0.0)), wFbm3(vec3(p1.yz - n1, 0.0)));
		    float n2 = wFbm3(scale * (p1 + vec3(p2, 0.0)));

		    vec3 color = mix(c1, c2, n2);
		    color += mix(c3, c4, p2.x);
		    color -= mix(c5, c6, p2.y);
		    return clamp(color, 0.0, 1.0);
		}

		// Case 3: Stormy
		vec4 skyboxStormy(float time, vec3 dir) {
		    vec3 valuationUpper = vec3(0.106, 0.358, 0.036);
		    vec3 colorHorizon = vec3(0.05, 0.05, 0.05);
		    float heightHorizon = 0.15, widthHorizon = 0.30, mixHorizon = 0.10;

		    vec3 base = skyboxRedCloudyColor(time, dir);
		    vec3 colorUpperSky = vec3(dot(base, valuationUpper));
		    float influenceUpper = smoothstep(heightHorizon - widthHorizon, heightHorizon, dir.y);
		    vec3 colorSky = mix(vec3(0.0), colorUpperSky, influenceUpper);
		    float influenceSky = mix(mixHorizon, 1.0, smoothstep(0.0, widthHorizon, abs(dir.y - heightHorizon)));
		    return vec4(mix(colorHorizon, colorSky, influenceSky), 1.0);
		}

		// Case 4: War Surface
		vec4 skyboxWarSurface(float time, vec3 dir) {
		    vec3 colorHorizon = vec3(0.0);
		    float heightHorizon = 0.5;
		    vec3 base = skyboxRedCloudyColor(time, dir);
		    float influenceSky = smoothstep(0.0, heightHorizon, dir.y);
		    return vec4(mix(colorHorizon, base, influenceSky), 1.0);
		}

		// Case 5: War Heights
		vec4 skyboxWarHeights(float time, vec3 dir) {
		    vec3 valuationUpper = vec3(0.106, 0.358, 0.036);
		    vec3 colorHorizon = vec3(0.05, 0.05, 0.05);
		    float heightHorizon = 0.15, widthHorizon = 0.30, mixHorizon = 0.10;

		    vec3 base = skyboxRedCloudyColor(time, dir);
		    vec3 colorLowerSky = base;
		    vec3 colorUpperSky = vec3(dot(colorLowerSky, valuationUpper));
		    float influenceUpper = smoothstep(heightHorizon - widthHorizon, heightHorizon, dir.y);
		    vec3 colorSky = mix(colorLowerSky, colorUpperSky, influenceUpper);
		    float influenceSky = mix(mixHorizon, 1.0, smoothstep(0.0, widthHorizon, abs(dir.y - heightHorizon)));
		    return vec4(mix(colorHorizon, colorSky, influenceSky), 1.0);
		}

		// Case 6: Light
		vec4 skyboxLight(float time, vec3 dir) {
		    vec3 c1 = vec3(0.850, 0.850, 1.000);
		    vec3 c2 = vec3(0.750, 0.400, 0.000);
		    float noise = wCrystalNoise(dir * 3.0, time * 0.01);
		    vec3 color = mix(c1, c2, noise);
		    return vec4(mix(vec3(1.0, 0.9, 0.8), color, smoothstep(0.1, 0.5, dir.y)), 1.0);
		}

		// Case 7: Red Lightning
		vec4 skyboxRedLightning(float time, vec3 dir) {
		    vec3 valuationUpper = vec3(0.106, 0.358, 0.036);
		    vec3 colorUpper = vec3(1.0);
		    vec3 colorHorizon = vec3(0.05, 0.05, 0.05);
		    float heightHorizon = 0.15, widthHorizon = 0.30, mixHorizon = 0.10;

		    vec3 base = skyboxRedCloudyColor(time, dir);
		    vec3 colorUpperSky = vec3(dot(base, valuationUpper) * colorUpper);
		    float influenceUpper = smoothstep(heightHorizon - widthHorizon, heightHorizon, dir.y);
		    vec3 colorSky = mix(vec3(0.0), colorUpperSky, influenceUpper);
		    float influenceSky = mix(mixHorizon, 1.0, smoothstep(0.0, widthHorizon, abs(dir.y - heightHorizon)));
		    vec3 result = mix(colorHorizon, colorSky, influenceSky);

		    // Distant cloud flashes
		    float cloudGlow = 0.0;
		    for (int i = 0; i < 3; i++) {
		        float seed = float(i) * 17.13 + 3.7;
		        float glow = wDistantCloudFlash(time, seed);
		        float cycle = floor((time + seed * 53.7) / (20.0 + 40.0 * wRandom(seed + 100.0)));
		        float az = fract(seed * 0.137 + cycle * 0.318) * 6.28318;
		        vec3 flashDir = vec3(cos(az), 0.0, sin(az));
		        float azimuthalFocus = dot(normalize(dir.xz), flashDir.xz);
		        float azimuthalMask = smoothstep(0.55, 0.90, azimuthalFocus);
		        float flashEl = 0.25 + fract(seed * 0.331 + cycle * 0.271) * 0.30;
		        float elevationMask = smoothstep(0.18, 0.0, abs(dir.y - flashEl));
		        cloudGlow += glow * azimuthalMask * elevationMask;
		    }
		    result += vec3(1.0, 0.10, 0.05) * clamp(cloudGlow, 0.0, 0.35);

		    // Lightning bolts
		    float totalLightning = 0.0, totalScreenFlash = 0.0;
		    for (int i = 0; i < 4; i++) {
		        float seed = float(i) * 31.41592 + 7.3;
		        float strikeIntensity = wLightningFlash(time, seed);
		        if (strikeIntensity > 0.0) {
		            float cycle = floor((time + seed * 37.3) / (35.0 + 25.0 * wRandom(seed)));
		            float az = fract(seed * 0.137 + cycle * 0.419) * 6.28318;
		            float el = 0.3 + fract(seed * 0.271 + cycle * 0.347) * 0.35;
		            vec3 boltCenter = normalize(vec3(cos(az) * sqrt(1.0 - el*el), el, sin(az) * sqrt(1.0 - el*el)));
		            vec3 up = vec3(0.0, 1.0, 0.0);
		            vec3 tangentX = normalize(cross(up, boltCenter));
		            vec3 tangentY = normalize(cross(boltCenter, tangentX));
		            vec3 d = normalize(dir);
		            vec2 localUV = vec2(dot(d, tangentX), dot(d, tangentY));
		            vec2 origin = vec2(fract(seed * 0.413 + cycle * 0.531) * 0.3 - 0.15, 0.25);
		            vec2 target = origin + vec2(fract(seed * 0.619 + cycle * 0.217) * 0.16 - 0.08, -0.5);
		            float proximity = smoothstep(0.5, 0.85, dot(d, boltCenter));
		            float bolt = wLightningBolt(localUV, origin, target, seed + cycle, 0.003);
		            totalLightning += bolt * strikeIntensity * proximity;
		            totalScreenFlash += strikeIntensity * 0.25 * proximity;
		        }
		    }
		    totalLightning = irisW_fogOnly ? 0.0 : clamp(totalLightning, 0.0, 1.0);
		    totalScreenFlash = clamp(totalScreenFlash, 0.0, 1.0);
		    vec3 boltColor = mix(vec3(1.0, 0.05, 0.02), vec3(1.0, 0.85, 0.80), totalLightning);
		    vec3 flashColor = vec3(0.9, 0.08, 0.04) * totalScreenFlash;
		    result = clamp(result + flashColor + boltColor * totalLightning, 0.0, 1.0);

		    return vec4(result, 1.0);
		}
		""" + String.join("\n", VOID_HELPERS) + """

		// Case 9: Void
		vec4 skyboxVoid(float time, vec3 dir) {
		    float facePixels = 1400.0;
		    float cycle = time / 12000.0;
		    // Static noise so stars never pop in or out, roughly 15% of the dust survives
		    float density = 0.4 * smoothstep(0.42, 0.6, wFbm3(dir * 3.0) / 3.0);
		    vec3 position = (dir + time * 0.002) * 2.5;
		    float noise1 = wFbm3(position) / 3.0;
		    float noise2 = wFbm3(position + noise1 + vec3(5.2, 1.3, 7.7)) / 3.0;
		    vec3 color = mix(vec3(13.0, 9.0, 28.0) / 255.0, vec3(19.0, 11.0, 38.0) / 255.0, smoothstep(0.35, 0.65, noise2));
		    color = mix(color, vec3(12.0, 10.0, 34.0) / 255.0, smoothstep(0.4, 0.6, noise1) * 0.6);
		    if (irisW_fogOnly) return vec4(color, 1.0);
		    vec3 face = irisW_voidFace(dir, facePixels);
		    color = irisW_voidStars(color, face.yz, face.x, cycle, facePixels, density);
		    return vec4(irisW_voidCubes(color, dir, face.yz, face.x, cycle, facePixels), 1.0);
		}

		// === Per-variant ambient parameters for scene tinting ===

		void getSkyboxAmbient(int id, out vec3 ambientColor, out float darkening, out float baseTint) {
		    switch (id) {
		        case 1: // Memory Mist — cool, misty wash
		            ambientColor = vec3(0.75, 0.78, 0.85); darkening = 0.65; baseTint = 0.30; break;
		        case 2: // Memory Fog — dark purple-gray fog
		            ambientColor = vec3(0.5, 0.45, 0.55); darkening = 0.4; baseTint = 0.40; break;
		        case 3: // Stormy — dark overcast
		            ambientColor = vec3(0.3, 0.3, 0.33); darkening = 0.35; baseTint = 0.40; break;
		        case 4: // War Surface — dark red mood
		            ambientColor = vec3(0.6, 0.15, 0.1); darkening = 0.4; baseTint = 0.35; break;
		        case 5: // War Heights — dark red mood
		            ambientColor = vec3(0.5, 0.15, 0.1); darkening = 0.4; baseTint = 0.35; break;
		        case 6: // Light — warm, minimal darkening
		            ambientColor = vec3(1.0, 0.95, 0.85); darkening = 1.0; baseTint = 0.10; break;
		        case 7: // Red Lightning — very dark stormy red
		            ambientColor = vec3(0.4, 0.12, 0.08); darkening = 0.3; baseTint = 0.45; break;
		        case 8: // Solid Black — dark neutral, like Stormy
		            ambientColor = vec3(0.3, 0.3, 0.33); darkening = 0.35; baseTint = 0.40; break;
		        case 9: // Void — dark violet
		            ambientColor = vec3(0.4, 0.33, 0.6); darkening = 0.35; baseTint = 0.40; break;
		        default:
		            ambientColor = vec3(1.0); darkening = 1.0; baseTint = 0.0; break;
		    }
		}

		vec4 computeSkybox(int id, float skyTime, vec3 worldDir) {
		    switch (id) {
		        case 0: return skyboxRainbow(skyTime, worldDir); // Debug/experimental
		        case 1: return skyboxMemoryMist(skyTime, worldDir);
		        case 2: return skyboxMemoryFog(skyTime, worldDir);
		        case 3: return skyboxStormy(skyTime, worldDir);
		        case 4: return skyboxWarSurface(skyTime, worldDir);
		        case 5: return skyboxWarHeights(skyTime, worldDir);
		        case 6: return skyboxLight(skyTime, worldDir);
		        case 7: return skyboxRedLightning(skyTime, worldDir);
		        case 8: return vec4(0.0, 0.0, 0.0, 1.0); // Solid Black
		        case 9: return skyboxVoid(skyTime, worldDir);
		        default: return vec4(0.0); // Unknown ID — no effect
		    }
		}

		// === Main ===
		// Modes, selected by the Mode uniform:
		//   Mode 0 (sky paint, pre-translucent): paint procedural skybox at sky-depth
		//     pixels. Non-sky pixels passthrough. Glass, water and translucent VFX then
		//     blend over the painted skybox like in Wynncraft RP.
		//   Mode 4 (late sky paint, after the pack's final pass, only when Mode 0 could
		//     not run this frame): the same on the finished image, and neighbor edges.
		//   Mode 2 (sky restore, after the pack's final pass): exact skybox back on sky
		//     nothing drew over.
		//   Mode 1 (scene effects, post-everything): apply atmospheric tint,
		//     directional fog, and darkening to non-sky pixels. Sky pixels passthrough
		//     since they've already been painted pre-translucent.

		// A sky pixel nothing drew over between the sky paint and the pack's composite passes.
		float irisW_untouchedSky(vec2 p) {
		    bool sky = texture(DepthTex, p).r > 0.999999
		        && (!HasDH || texture(DhDepthTex, p).r > 0.999999)
		        && (!HasVoxy || texture(VoxyDepthTex, p).r > 0.999999);
		    ivec2 t = ivec2(p * vec2(textureSize(PaintTex, 0)));
		    return float(sky && texelFetch(PaintTex, t, 0) == texelFetch(AfterTex, t, 0));
		}

		void main() {
		    int skyboxId = SkyboxId;
		    if (SolidFill == 0 && (skyboxId <= 0 || Opacity <= 0.001)) {
		        fragColor = texture(ColorTex, uv);
		        return;
		    }

		    float depth = texture(DepthTex, uv).r;
		    vec4 existing = texture(ColorTex, uv);

		    // Sky classifier — vanilla MC clear depth. DH and Voxy LOD terrain live in
		    // separate depth buffers (Voxy copies its own into the game's too, unless the
		    // pack opts out, and clamps what lies past the far plane to just under 1), so
		    // a pixel is only "sky" if every active LOD provider agrees.
		    bool isSky = (depth > 0.999999);
		    if (HasDH && isSky) {
		        isSky = (texture(DhDepthTex, uv).r > 0.999999);
		    }
		    if (HasVoxy && isSky) {
		        isSky = (texture(VoxyDepthTex, uv).r > 0.999999);
		    }

		    if (SolidFill == 1) {
		        fragColor = isSky ? vec4(mix(existing.rgb, SolidColor, SolidOpacity), 1.0) : existing;
		        return;
		    }

		    // Reconstruct view-space position and world direction once — needed by both modes.
		    vec4 viewPos = InvProjMat * vec4(uv * 2.0 - 1.0, depth * 2.0 - 1.0, 1.0);
		    float linearDist = (abs(viewPos.w) > 1e-6) ? -viewPos.z / viewPos.w : 0.0;
		    linearDist = max(linearDist, 0.0);
		    vec3 viewDir = (abs(viewPos.w) > 1e-6) ? viewPos.xyz / viewPos.w : vec3(0.0, 0.0, -1.0);
		    vec3 worldDir = normalize((InvViewMat * vec4(viewDir, 0.0)).xyz);
		    float skyTime = GameTime * 12000.0;

		    if (Mode == 2) {
		        // ======== SKY RESTORE (after the pack's final pass) ========
		        // Packs light, fog and tonemap the painted sky in their composite passes (Complementary's light
		        // shafts haze it most at the horizon). Sky nothing drew over gets the exact skybox back, like
		        // vanilla; glass, water, VFX, clouds and rain over the sky keep the pack's look.
		        fragColor = existing;
		        bool centre = irisW_untouchedSky(uv) > 0.5;
		        float neighbours = 0.0;
		        vec3 neighbourSum = vec3(0.0);
		        if (!centre) {
		            vec2 ts = 1.0 / vec2(textureSize(DepthTex, 0));
		            for (int y = -1; y <= 1; y++) {
		                for (int x = -1; x <= 1; x++) {
		                    vec2 p = uv + vec2(x, y) * ts;
		                    float u = irisW_untouchedSky(p);
		                    neighbours += u;
		                    neighbourSum += u * texture(ColorTex, p).rgb;
		                }
		            }
		            if (neighbours < 0.5) return;
		        }
		        vec4 skyColor = computeSkybox(skyboxId, skyTime, worldDir);
		        float strength = skyColor.a * Opacity;
		        if (centre) {
		            fragColor = vec4(mix(existing.rgb, skyColor.rgb, strength), existing.a);
		            return;
		        }
		        // Edges the pack anti-aliased against the sky carry part of its haze too (a bright rim otherwise):
		        // take off the haze the untouched neighbours show, scaled by their share of the 3x3.
		        vec3 haze = max(neighbourSum / neighbours - skyColor.rgb, 0.0);
		        fragColor = vec4(max(existing.rgb - haze * (neighbours / 9.0) * strength, 0.0), existing.a);
		        return;
		    }

		    if (Mode == 0 || Mode == 4) {
		        // ======== SKY PAINT ========
		        // Paint procedural skybox at sky-depth pixels. Runs before translucents
		        // so Wynncraft VFX (rifts, fog, etc.) blend over the painted skybox.
		        if (isSky) {
		            vec4 skyColor = computeSkybox(skyboxId, skyTime, worldDir);
		            if (Mode == 0) skyColor.rgb = pow(skyColor.rgb, vec3(PaintExponent));
		            fragColor = vec4(mix(existing.rgb, skyColor.rgb, skyColor.a * Opacity), 1.0);
		            return;
		        }
		        // The paint proper runs before the pack's anti-aliasing: no pack sky is left at block edges, and
		        // blending sky into them here only thins far geometry.
		        if (Mode == 0) {
		            fragColor = existing;
		            return;
		        }

		        // Late paint only: edge dilation — hide shader-pack-sky bleed at block edges. A non-sky
		        // pixel with any sky neighbor gets partial skybox blend.
		        vec2 texelSize = 1.0 / vec2(textureSize(DepthTex, 0));
		        float dL = texture(DepthTex, uv + vec2(-texelSize.x, 0)).r;
		        float dR = texture(DepthTex, uv + vec2( texelSize.x, 0)).r;
		        float dU = texture(DepthTex, uv + vec2(0,  texelSize.y)).r;
		        float dD = texture(DepthTex, uv + vec2(0, -texelSize.y)).r;
		        if (HasDH) {
		            float dhL = texture(DhDepthTex, uv + vec2(-texelSize.x, 0)).r;
		            float dhR = texture(DhDepthTex, uv + vec2( texelSize.x, 0)).r;
		            float dhU = texture(DhDepthTex, uv + vec2(0,  texelSize.y)).r;
		            float dhD = texture(DhDepthTex, uv + vec2(0, -texelSize.y)).r;
		            dL = min(dL, dhL); dR = min(dR, dhR);
		            dU = min(dU, dhU); dD = min(dD, dhD);
		        }
		        if (HasVoxy) {
		            float vxL = texture(VoxyDepthTex, uv + vec2(-texelSize.x, 0)).r;
		            float vxR = texture(VoxyDepthTex, uv + vec2( texelSize.x, 0)).r;
		            float vxU = texture(VoxyDepthTex, uv + vec2(0,  texelSize.y)).r;
		            float vxD = texture(VoxyDepthTex, uv + vec2(0, -texelSize.y)).r;
		            dL = min(dL, vxL); dR = min(dR, vxR);
		            dU = min(dU, vxU); dD = min(dD, vxD);
		        }
		        float skyNeighbors = float(dL > 0.999999) + float(dR > 0.999999)
		                           + float(dU > 0.999999) + float(dD > 0.999999);
		        if (skyNeighbors > 0.5) {
		            vec4 skyColor = computeSkybox(skyboxId, skyTime, worldDir);
		            float edgeBlend = skyNeighbors / 4.0;
		            fragColor = vec4(mix(existing.rgb, skyColor.rgb, edgeBlend * Opacity), 1.0);
		        } else {
		            fragColor = existing;
		        }
		        return;
		    }

		    // ======== SCENE EFFECTS ========
		    // Skip any pixel whose MAIN depth is at clear — that covers real sky (already
		    // painted pre-translucent), translucent VFX over sky (must preserve blend), AND
		    // DH/Voxy LOD terrain (which only shows in the LOD depth buffers, not main).
		    // The stricter "isSky" check used by sky paint would classify LOD terrain as
		    // non-sky here and apply fog blend, which erases translucent VFX that happened
		    // to be drawn in front of LOD terrain — the symptom that shows up as the rift
		    // being "eaten" at distance when DH is enabled. Accepted limitation: LOD
		    // terrain therefore receives no scene tint (same tradeoff as DH).
		    if (depth > 0.999999) {
		        fragColor = existing;
		        return;
		    }
		    // Voxy also writes its LOD terrain into the game's depth unless the pack opts out (MakeUp does not), so
		    // the guard above misses it there, and the fog below hid most of it. A pixel is LOD terrain when Voxy's
		    // own depth has terrain at it (0 marks the game's terrain, 1 sky) and it lies past where the game's
		    // chunks end; nearer than that, something drawn later (hand, entity, glass) is in front of the LOD.
		    if (HasVoxy && length(viewDir) > VoxyLodNear) {
		        float lod = texture(VoxyDepthTex, uv).r;
		        if (lod > 0.0 && lod < 0.999999) {
		            fragColor = existing;
		            return;
		        }
		    }

		    vec3 ambientColor;
		    float darkening, baseTint;
		    getSkyboxAmbient(skyboxId, ambientColor, darkening, baseTint);

		    // Distance fade: baseTint at player, full tint at LodFarPlane distance
		    float distanceFade = smoothstep(64.0, LodFarPlane, linearDist);
		    float tintStrength = mix(baseTint, 1.0, distanceFade) * Opacity * SceneDarkening;

		    // Luminance-aware darkening: dark pixels get less additional darkening so
		    // nighttime scenes aren't crushed to black.
		    float luma = dot(existing.rgb, vec3(0.2126, 0.7152, 0.0722));
		    float darkenScale = smoothstep(0.05, 0.25, luma);
		    vec3 colorShifted = mix(existing.rgb, existing.rgb * ambientColor, tintStrength);
		    vec3 darkened = colorShifted * mix(1.0, darkening, tintStrength * darkenScale);

		    // Directional fog — distant terrain blends toward the skybox color for that
		    // direction, making fog feel like it comes from the actual sky.
		    irisW_fogOnly = true;
		    vec4 skyColor = computeSkybox(skyboxId, skyTime, worldDir);
		    float fogFade = smoothstep(32.0, LodFarPlane * 0.5, linearDist);
		    float fogBlend = fogFade * tintStrength;
		    vec3 tinted = mix(darkened, skyColor.rgb, fogBlend);

		    fragColor = vec4(tinted, 1.0);
		}
		""";

	private int width;
	private int height;
	private Program program;
	private GlFramebuffer framebuffer;
	private int swapTexture;
	// The sky paint writes the pack's scene color (colortex0), which has its own format (often HDR), so it gets
	// its own target. It stays around as "the scene as the paint left it" for the sky restore.
	private GlFramebuffer paintFramebuffer;
	private int paintTexture;
	// The scene color once translucents drew, compared with the paint to find sky nothing drew over.
	private GlFramebuffer sceneFramebuffer;
	private int afterTexture;
	private InternalTextureFormat sceneFormat;
	private boolean painted;
	private boolean captured;

	// Mutable state set before each render
	private int depthTexId;
	private int dhDepthTexId; // DH depth texture (0 if DH not present)
	private boolean hasDH;
	private int voxyDepthTexId; // Voxy LOD depth texture (0 if Voxy not present/active)
	private boolean hasVoxy;
	private int colorTexId; // main color texture (read source — NOT swapTexture)
	private float gameTime;
	private float opacity;
	private int skyboxId;
	private int mode; // 0 = sky paint, 1 = scene effects, 2 = sky restore, 3 = solid sky, 4 = late sky paint
	private float paintExponent = 1.0f;
	private final Vector3f solidColor = new Vector3f();

	public WynncraftSkyboxRenderer(int width, int height) {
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
			destroySceneTextures();
		}

		this.width = width;
		this.height = height;

		ProgramBuilder builder = ProgramBuilder.begin("wynncraftSkybox",
			VERTEX_SOURCE, null, FRAGMENT_SOURCE, ImmutableSet.of());

		// Projection matrix (same as ColorSpaceFragmentConverter)
		builder.uniformMatrix(UniformUpdateFrequency.ONCE, "projection",
			() -> new Matrix4f(2, 0, 0, 0, 0, 2, 0, 0, 0, 0, 0, 0, -1, -1, 0, 1));

		// Inverse matrices with null guards
		builder.uniformMatrix(UniformUpdateFrequency.PER_FRAME, "InvProjMat", () -> {
			Matrix4fc p = CapturedRenderingState.INSTANCE.getGbufferProjection();
			return p != null ? new Matrix4f(p).invert() : new Matrix4f();
		});
		builder.uniformMatrix(UniformUpdateFrequency.PER_FRAME, "InvViewMat", () -> {
			Matrix4fc v = CapturedRenderingState.INSTANCE.getGbufferModelView();
			return v != null ? new Matrix4f(v).invert() : new Matrix4f();
		});

		// Dynamic uniforms
		builder.uniform1f(UniformUpdateFrequency.PER_FRAME, "GameTime", () -> gameTime);
		builder.uniform1f(UniformUpdateFrequency.PER_FRAME, "Opacity", () -> opacity);
		builder.uniform1f(UniformUpdateFrequency.PER_FRAME, "SceneDarkening",
			() -> net.irisshaders.iris.gui.option.IrisVideoSettings.wynncraftSceneDarkening / 100.0f);
		// LOD far plane: scales tinting/fog distance for DH/Bobby/Voxy compatibility.
		// When no LOD mod: 512 (vanilla default). When DH or Voxy: how far that mod draws.
		// When Bobby extends render distance: accounts for the larger vanilla distance.
		builder.uniform1f(UniformUpdateFrequency.PER_FRAME, "LodFarPlane", () -> {
			float dhFar = net.irisshaders.iris.compat.dh.DHCompat.getFarPlane();
			float voxyFar = this.hasVoxy ? VoxyLodDepth.farPlane() : 0.0f;
			float vanillaFar = Minecraft.getInstance().options.getEffectiveRenderDistance() * 16.0f;
			return Math.max(Math.max(Math.max(dhFar, voxyFar), vanillaFar * 1.5f), 512.0f);
		});
		// Where the game's own chunks end, less a chunk of slack: Voxy LOD terrain starts there.
		builder.uniform1f(UniformUpdateFrequency.PER_FRAME, "VoxyLodNear",
			() -> this.hasVoxy ? net.irisshaders.iris.uniforms.CameraUniforms.getLoadedChunksEnd() - 16.0f : 0.0f);
		builder.uniform1i(UniformUpdateFrequency.PER_FRAME, "SkyboxId", () -> this.skyboxId);
		// DH depth integration — when DH is present, check its depth to avoid overlaying skybox on LOD terrain
		builder.uniform1i(UniformUpdateFrequency.PER_FRAME, "HasDH", () -> this.hasDH ? 1 : 0);
		// Voxy depth integration — same as DH: with most packs Voxy LOD terrain is not in the game's depth
		builder.uniform1i(UniformUpdateFrequency.PER_FRAME, "HasVoxy", () -> this.hasVoxy ? 1 : 0);
		// The program runs several times a frame with a different mode, so these can't be PER_FRAME (those only
		// upload on the program's first use each frame). Dynamic uniforms upload on every use.
		builder.uniform1i("Mode", () -> this.mode, listener -> {});
		builder.uniform1f("PaintExponent", () -> this.paintExponent, listener -> {});
		builder.uniform1i("SolidFill", () -> this.mode == 3 ? 1 : 0, listener -> {});
		builder.uniform3f("SolidColor", () -> this.solidColor, listener -> {});
		builder.uniform1f("SolidOpacity", () -> this.opacity, listener -> {});

		// Samplers
		builder.addDynamicSampler(() -> depthTexId, GlSampler.NEAREST, "DepthTex");
		builder.addDynamicSampler(() -> dhDepthTexId > 0 ? dhDepthTexId : depthTexId, GlSampler.NEAREST, "DhDepthTex");
		builder.addDynamicSampler(() -> voxyDepthTexId > 0 ? voxyDepthTexId : depthTexId, GlSampler.NEAREST, "VoxyDepthTex");

		// ColorTex reads the main color texture (set per-frame via colorTexId field).
		// swapTexture is the WRITE target (via framebuffer). No read/write feedback.
		builder.addDynamicSampler(() -> colorTexId, GlSampler.NEAREST, "ColorTex");
		// Only the sky restore reads these; other modes bind their own color so the paint target is never
		// sampled while it is being written.
		builder.addDynamicSampler(() -> mode == 2 ? paintTexture : colorTexId, GlSampler.NEAREST, "PaintTex");
		builder.addDynamicSampler(() -> mode == 2 ? afterTexture : colorTexId, GlSampler.NEAREST, "AfterTex");

		// Swap texture — write-only target for the fullscreen pass
		swapTexture = GlStateManager._genTexture();
		IrisRenderSystem.texImage2D(swapTexture, GL30C.GL_TEXTURE_2D, 0, GL30C.GL_RGBA8,
			width, height, 0, GL30C.GL_RGBA, GL30C.GL_UNSIGNED_BYTE, null);

		this.framebuffer = new GlFramebuffer();
		framebuffer.addColorAttachment(0, swapTexture);
		this.program = builder.build();
	}

	/**
	 * Paints the procedural skybox at sky-depth pixels of the pack's scene color (colortex0, on the side the
	 * translucent phase draws to). Runs at the end of {@code beginTranslucents()} so glass, water and Wynncraft
	 * VFX (rifts, dust, fog) blend over the painted skybox. Minecraft's main color is no use here: the pack's
	 * final pass rewrites all of it.
	 *
	 * @param paintExponent what to raise the sky colour to so that this pack shows it as it is (see PaintExponent
	 *                      in the shader)
	 */
	public void renderSkyPaint(int depthTexId, int sceneTexId, InternalTextureFormat format, int sceneWidth, int sceneHeight,
							   float gameTime, float opacity, int skyboxId, int dhDepthTexId, int voxyDepthTexId, float paintExponent) {
		// ponytail: a scaled or integer colortex0 is not painted (no pack tested has one); renderSkyRestore then
		// paints the sky late, which leaves the pack's sky behind translucents. Give the paint its own viewport
		// if a pack ever needs it.
		if (opacity <= 0.001f || skyboxId <= 0 || sceneWidth != width || sceneHeight != height || format.getPixelFormat().isInteger()) {
			return;
		}
		if (paintTexture == 0 || sceneFormat != format) {
			destroySceneTextures();
			sceneFormat = format;
			paintTexture = createSceneTexture(format);
			afterTexture = createSceneTexture(format);
			paintFramebuffer = new GlFramebuffer();
			paintFramebuffer.addColorAttachment(0, paintTexture);
			sceneFramebuffer = new GlFramebuffer();
		}
		this.paintExponent = paintExponent;
		draw(paintFramebuffer, depthTexId, sceneTexId, gameTime, opacity, skyboxId, dhDepthTexId, voxyDepthTexId, 0, "Wynncraft Sky Paint");
		painted = true;
	}

	/** Copies the scene color after translucents, before the pack's composite passes, when the sky was painted. */
	public void captureAfterTranslucents(int sceneTexId) {
		captured = painted;
		painted = false;
		if (!captured) return;

		sceneFramebuffer.addColorAttachment(0, sceneTexId);
		sceneFramebuffer.bindAsReadBuffer();
		IrisRenderSystem.copyTexSubImage2D(afterTexture, GL11C.GL_TEXTURE_2D, 0, 0, 0, 0, 0, width, height);
	}

	/**
	 * After the pack's final pass, puts the exact skybox back on sky nothing drew over (see Mode 2). Without a
	 * paint this frame (the skybox only just appeared, or colortex0 could not be painted) the sky is painted
	 * here instead, on every sky-depth pixel; translucents then keep the pack's sky behind them.
	 */
	public void renderSkyRestore(int depthTexId, GlTexture colorTex, float gameTime, float opacity, int skyboxId, int dhDepthTexId, int voxyDepthTexId) {
		int mode = captured ? 2 : 4;
		captured = false;
		renderPass(depthTexId, colorTex, gameTime, opacity, skyboxId, dhDepthTexId, voxyDepthTexId, mode,
			mode == 2 ? "Wynncraft Sky Restore" : "Wynncraft Late Sky Paint");
	}

	/**
	 * Applies atmospheric tint, directional fog, and darkening to terrain and
	 * opaque entities. Runs at end of frame ({@code finalizeLevelRendering})
	 * after translucents and composites. Sky-depth pixels pass through untouched
	 * because they were painted by {@link #renderSkyPaint}.
	 */
	public void renderSceneEffects(int depthTexId, GlTexture colorTex, float gameTime, float opacity, int skyboxId, int dhDepthTexId, int voxyDepthTexId) {
		renderPass(depthTexId, colorTex, gameTime, opacity, skyboxId, dhDepthTexId, voxyDepthTexId, 1, "Wynncraft Scene Effects");
	}

	/**
	 * Fills every sky pixel (no vanilla, DH or Voxy depth) with one flat colour, for Flashback's
	 * "Render Sky" off green screen. Runs after the pack's final pass so the colour is exact.
	 */
	public void renderSolidSky(int depthTexId, GlTexture colorTex, int dhDepthTexId, int voxyDepthTexId, float[] rgb, float opacity) {
		solidColor.set(rgb[0], rgb[1], rgb[2]);
		renderPass(depthTexId, colorTex, 0.0f, opacity, 0, dhDepthTexId, voxyDepthTexId, 3, "Flashback Solid Sky");
	}

	/** A pass over Minecraft's main color, after the pack's final pass. */
	private void renderPass(int depthTexId, GlTexture colorTex, float gameTime, float opacity, int skyboxId, int dhDepthTexId, int voxyDepthTexId, int mode, String passName) {
		if (opacity <= 0.001f || (mode != 3 && skyboxId <= 0)) return;
		draw(framebuffer, depthTexId, colorTex.iris$getGlId(), gameTime, opacity, skyboxId, dhDepthTexId, voxyDepthTexId, mode, passName);
	}

	/** Draws the pass from {@code colorTexId} into {@code target}, then copies the result back over {@code colorTexId}. */
	private void draw(GlFramebuffer target, int depthTexId, int colorTexId, float gameTime, float opacity, int skyboxId, int dhDepthTexId, int voxyDepthTexId, int mode, String passName) {
		this.depthTexId = depthTexId;
		this.dhDepthTexId = dhDepthTexId;
		this.hasDH = (dhDepthTexId > 0);
		this.voxyDepthTexId = voxyDepthTexId;
		this.hasVoxy = (voxyDepthTexId > 0);
		this.colorTexId = colorTexId;
		this.gameTime = gameTime;
		this.opacity = opacity;
		this.skyboxId = skyboxId;
		this.mode = mode;

		GpuBuffer indices = RenderSystem.getSequentialBuffer(VertexFormat.Mode.QUADS).getBuffer(6);
		VertexFormat.IndexType type = RenderSystem.getSequentialBuffer(VertexFormat.Mode.QUADS).type();

		try (RenderPass pass = RenderSystem.getDevice().createCommandEncoder().createRenderPass(
			() -> passName,
			Minecraft.getInstance().getMainRenderTarget().getColorTextureView(),
			OptionalInt.empty())) {

			pass.setPipeline(COMPOSITE_PIPELINE);
			pass.iris$setCustomPass(EMPTY_PASS);

			program.use();
			target.bind();

			pass.setIndexBuffer(indices, type);
			pass.setVertexBuffer(0, FullScreenQuadRenderer.INSTANCE.getQuad());

			pass.drawIndexed(0, 0, 6, 1);
		}
		Program.unbind();

		target.bindAsReadBuffer();
		IrisRenderSystem.copyTexSubImage2D(colorTexId, GL11C.GL_TEXTURE_2D,
			0, 0, 0, 0, 0, width, height);
	}

	private int createSceneTexture(InternalTextureFormat format) {
		int texture = GlStateManager._genTexture();
		IrisRenderSystem.texImage2D(texture, GL11C.GL_TEXTURE_2D, 0, format.getGlFormat(), width, height, 0,
			format.getPixelFormat().getGlFormat(), GL11C.GL_UNSIGNED_BYTE, null);
		IrisRenderSystem.texParameteri(texture, GL11C.GL_TEXTURE_2D, GL11C.GL_TEXTURE_MIN_FILTER, GL11C.GL_NEAREST);
		IrisRenderSystem.texParameteri(texture, GL11C.GL_TEXTURE_2D, GL11C.GL_TEXTURE_MAG_FILTER, GL11C.GL_NEAREST);
		return texture;
	}

	private void destroySceneTextures() {
		if (paintTexture == 0) return;
		paintFramebuffer.destroy();
		paintFramebuffer = null;
		sceneFramebuffer.destroy();
		sceneFramebuffer = null;
		GlStateManager._deleteTexture(paintTexture);
		GlStateManager._deleteTexture(afterTexture);
		paintTexture = 0;
		afterTexture = 0;
		painted = false;
		captured = false;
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
		destroySceneTextures();
	}
}
