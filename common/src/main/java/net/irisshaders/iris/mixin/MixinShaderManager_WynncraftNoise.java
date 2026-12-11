package net.irisshaders.iris.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.client.renderer.ShaderManager;
import net.minecraft.server.packs.resources.Resource;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;

/**
 * Wynncraft's resource pack (include/util.glsl) hashes value-noise lattice points with
 * fract(sin(dot(p, k)) * 43758.5453). At the inputs its skyboxes, glints and cutscene effects reach, NVIDIA's Vulkan
 * compiler rounds that differently for the same corner seen from neighbouring cells, so the noise stops blending and
 * breaks into blocks (faceted skybox domes, square cutscene fog), with or without a shader pack. Swap in an exact
 * integer hash. Only the pack's own util.glsl is touched: it is recognised by its smoothNoise, the hash's only caller,
 * which always passes lattice points.
 */
@Mixin(ShaderManager.class)
public class MixinShaderManager_WynncraftNoise {
	@Unique
	private static final String IRIS$WYNNCRAFT_NOISE_CALLER = "float smoothNoise(vec2 position)";
	@Unique
	private static final String IRIS$SIN_HASH = "return fract(sin(dot(p, vec2(12.9898, 78.233))) * 43758.5453);";
	@Unique
	private static final String IRIS$INTEGER_HASH = "uvec2 irisW_x = uvec2(ivec2(p)); uvec2 irisW_q = 1103515245u * ((irisW_x >> 1u) ^ irisW_x.yx);"
		+ " return float(1103515245u * (irisW_q.x ^ (irisW_q.y >> 3u))) * (1.0 / 4294967295.0);";

	@WrapOperation(method = "loadInclude", require = 1, at = @At(value = "INVOKE",
		target = "Lnet/minecraft/server/packs/resources/Resource;readAllAsString()Ljava/lang/String;"))
	private static String iris$fixWynncraftNoiseHash(Resource resource, Operation<String> original) {
		String source = original.call(resource);
		if (source.contains(IRIS$WYNNCRAFT_NOISE_CALLER) && source.contains(IRIS$SIN_HASH)) {
			net.irisshaders.iris.gui.option.WynncraftDebugLog.info("wynncraft-noise-hash",
				"[WynnIris] replaced the sin noise hash in Wynncraft's shader include {}", resource.sourcePackId());
			return source.replace(IRIS$SIN_HASH, IRIS$INTEGER_HASH);
		}
		return source;
	}
}
