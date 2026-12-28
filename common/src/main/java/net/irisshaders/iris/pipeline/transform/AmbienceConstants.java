package net.irisshaders.iris.pipeline.transform;

import net.irisshaders.iris.Iris;
import net.irisshaders.iris.shaderpack.ShaderPack;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Reuse the GLSL rewrites for Photon profiles which differ only in lighting and color coefficients.
 * These are temporary identifiers inside the transformer. Every caller receives its own literal
 * constants before the source is printed for debugging, cached by the driver or compiled.
 */
public final class AmbienceConstants {
	private static final String PREFIX = "wynnProfileLiteral_";
	private static final Pattern SLOT = Pattern.compile(PREFIX + "(\\d+)_");
	private static final Pattern FLOAT = Pattern.compile("(?<![\\w.])\\d+\\.\\d+(?:[Ee][+-]?\\d+)?[fF]?\\b");
	// Restrict slots to arithmetic in known Photon settings. Integer indices, divisions, the
	// shader's control flow and any new expression shapes still participate in the cache key.
	private static final Pattern SETTING = Pattern.compile(
		"(?:const\\s+(?:float|vec[23])\\s+(?:water_absorption_coeff|base_absorption_coeff|water_scattering_coeff"
			+ "|rayleigh_\\w+|air_fog_volume_bottom|air_fog_falloff_start|wave_speed_still|wave_speed|base_scale|base_tint"
			+ "|tint_noon|blocklight_color|clouds_altocumulus_radius|clouds_altocumulus_thickness|vignette_intensity)"
			+ "|float\\s+(?:mie|aurora_snow|saturation|brightness|contrast|bloom_intensity)|vec3\\s+(?:scattering_coeff|dst_xyz)"
			+ "|mie|atmosphere|lighting\\s*\\+|normal_influence\\s*\\*)\\s*=([\\w.,+*()\\s-]{1,240}+)(?=[;/])");
	private static final Pattern FOG_SCALE = Pattern.compile("ray_length\\s*\\)\\s*\\*\\s*\\(([0-9.eEfF+*\\s-]{1,40}+)\\);");

	private static final AmbienceConstants NONE = new AmbienceConstants();
	private final ArrayList<String> values = new ArrayList<>();

	private AmbienceConstants() {
	}

	/** Only call with a private copy of the inputs. The enum order fixes the numbering across stages. */
	public static AmbienceConstants extract(EnumMap<PatchShaderType, String> sources) {
		if (Iris.getAmbienceRenderTargetPoolForPipelineBuild() == null
			|| !Iris.getCurrentPack().map(ShaderPack::isPhotonBased).orElse(false)
			|| Iris.getIrisConfig().areDebugOptionsEnabled()) return NONE;
		for (String source : sources.values()) {
			if (source != null && source.contains(PREFIX)) return NONE;
		}
		var constants = new AmbienceConstants();
		sources.replaceAll((stage, source) -> constants.encode(source));
		return constants;
	}

	private String encode(String source) {
		if (source == null) return null;
		var settings = SETTING.matcher(source);
		var fog = FOG_SCALE.matcher(source);
		var numbers = FLOAT.matcher(source);
		StringBuilder encoded = null;
		int start = 0;
		int eq = source.indexOf('=');
		int ray = source.indexOf("ray_length");
		while (eq >= 0 || ray >= 0) {
			if (ray >= 0 && (eq < 0 || ray < eq)) {
				fog.region(ray, source.length());
				ray = source.indexOf("ray_length", ray + 10);
				if (!fog.lookingAt() || fog.start(1) < start) continue;
				numbers.region(fog.start(1), fog.end(1));
			} else {
				int offset = eq;
				eq = source.indexOf('=', eq + 1);
				int first = offset;
				while (first > 0 && offset - first < 64 && source.charAt(first - 1) != '\n') first--;
				if (offset - first == 64) continue;
				while (first < offset && (source.charAt(first) == ' ' || source.charAt(first) == '\t')) first++;
				if (!settings.region(first, source.length()).lookingAt() || settings.start(1) != offset + 1) continue;
				// CompatibilityTransformer recognizes specific fract expressions by their literal values.
				if (settings.group(1).contains("fract")) continue;
				numbers.region(settings.start(1), settings.end(1));
			}
			while (numbers.find()) {
				if (encoded == null) encoded = new StringBuilder(source.length());
				encoded.append(source, start, numbers.start()).append(PREFIX).append(values.size()).append('_');
				// Match glsl-transformer's printing of a single-precision literal.
				values.add(Double.toString(Double.parseDouble(numbers.group())) + "f");
				start = numbers.end();
			}
		}
		return encoded == null ? source : encoded.append(source, start, source.length()).toString();
	}

	public Map<PatchShaderType, String> restore(Map<PatchShaderType, String> sources) {
		if (values.isEmpty()) return sources;
		var restored = new EnumMap<PatchShaderType, String>(PatchShaderType.class);
		sources.forEach((stage, source) -> restored.put(stage, source == null || !source.contains(PREFIX) ? source
			: SLOT.matcher(source).replaceAll(m -> values.get(Integer.parseInt(m.group(1))))));
		return restored;
	}

	public PatchedShader restore(PatchedShader shader) {
		return values.isEmpty() ? shader : new PatchedShader(restore(shader.sources()), shader.layout(), shader.samplers(), shader.writtenAttachments());
	}
}
