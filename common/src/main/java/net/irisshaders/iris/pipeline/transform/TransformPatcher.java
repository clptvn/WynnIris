package net.irisshaders.iris.pipeline.transform;

import com.mojang.blaze3d.systems.RenderSystem;
import io.github.douira.glsl_transformer.ast.node.Profile;
import io.github.douira.glsl_transformer.ast.node.TranslationUnit;
import io.github.douira.glsl_transformer.ast.node.Version;
import io.github.douira.glsl_transformer.ast.node.VersionStatement;
import io.github.douira.glsl_transformer.ast.print.PrintType;
import io.github.douira.glsl_transformer.ast.query.Root;
import io.github.douira.glsl_transformer.ast.query.RootSupplier;
import io.github.douira.glsl_transformer.ast.transform.EnumASTTransformer;
import io.github.douira.glsl_transformer.ast.transform.SingleASTTransformer;
import io.github.douira.glsl_transformer.ast.transform.TransformationException;
import io.github.douira.glsl_transformer.parser.ParsingException;
import io.github.douira.glsl_transformer.token_filter.ChannelFilter;
import io.github.douira.glsl_transformer.token_filter.TokenChannel;
import io.github.douira.glsl_transformer.token_filter.TokenFilter;
import io.github.douira.glsl_transformer.util.LRUCache;
import it.unimi.dsi.fastutil.ints.Int2IntMap;
import it.unimi.dsi.fastutil.ints.Int2IntMaps;
import it.unimi.dsi.fastutil.objects.Object2ObjectMap;
import net.irisshaders.iris.Iris;
import net.irisshaders.iris.gl.IrisLimits;
import net.irisshaders.iris.gl.blending.AlphaTest;
import net.irisshaders.iris.gl.shader.ShaderCompileException;
import net.irisshaders.iris.gl.shader.ShaderType;
import net.irisshaders.iris.gl.state.ShaderAttributeInputs;
import net.irisshaders.iris.gl.texture.TextureType;
import net.irisshaders.iris.helpers.Tri;
import net.irisshaders.iris.pipeline.GraphicsBackend;
import net.irisshaders.iris.pipeline.transform.parameter.ComputeParameters;
import net.irisshaders.iris.pipeline.transform.parameter.DHParameters;
import net.irisshaders.iris.pipeline.transform.parameter.Parameters;
import net.irisshaders.iris.pipeline.transform.parameter.SodiumParameters;
import net.irisshaders.iris.pipeline.transform.parameter.TextureStageParameters;
import net.irisshaders.iris.pipeline.transform.parameter.VanillaParameters;
import net.irisshaders.iris.pipeline.transform.transformer.CommonTransformer;
import net.irisshaders.iris.pipeline.transform.transformer.CompatibilityTransformer;
import net.irisshaders.iris.pipeline.transform.transformer.CompositeCoreTransformer;
import net.irisshaders.iris.pipeline.transform.transformer.CompositeTransformer;
import net.irisshaders.iris.pipeline.transform.transformer.DHGenericTransformer;
import net.irisshaders.iris.pipeline.transform.transformer.DHTerrainTransformer;
import net.irisshaders.iris.pipeline.transform.transformer.DepthTransformer;
import net.irisshaders.iris.pipeline.transform.transformer.GlintTransformer;
import net.irisshaders.iris.pipeline.transform.transformer.LayoutTransformer;
import net.irisshaders.iris.pipeline.transform.transformer.SodiumCoreTransformer;
import net.irisshaders.iris.pipeline.transform.transformer.SodiumTransformer;
import net.irisshaders.iris.pipeline.transform.transformer.TextureTransformer;
import net.irisshaders.iris.pipeline.transform.transformer.VanillaCoreTransformer;
import net.irisshaders.iris.pipeline.transform.transformer.VanillaTransformer;
import net.irisshaders.iris.shaderpack.loading.ProgramId;
import net.irisshaders.iris.pipeline.transform.vulkan.VulkanResourceTransformer;
import net.irisshaders.iris.pipeline.transform.vulkan.VulkanShaderPatcher;
import net.irisshaders.iris.samplers.ProgramSamplers;
import net.irisshaders.iris.samplers.SamplerBindingPlan;
import net.irisshaders.iris.shaderpack.texture.TextureStage;
import net.irisshaders.iris.targets.ColorAttachmentPlan;
import net.irisshaders.iris.uniforms.buffer.DrawUniforms;
import org.antlr.v4.runtime.Token;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The transform patcher (triforce 2) uses glsl-transformer's ASTTransformer to
 * do shader transformation.
 * <p>
 * The TransformPatcher does caching on the source string and associated
 * parameters. For this to work, all objects contained in a parameter must have
 * an equals method and they must never be changed after having been used for
 * patching. Since the cache also contains the source string, it doesn't need to
 * be disabled when developing shaderpacks. However, when changes are made to
 * the patcher, the cache should be disabled with {@link #useCache}.
 * <p>
 * NOTE: This patcher expects (and ensures) that the string doesn't contain any
 * (!) preprocessor directives. The only allowed ones are #extension and #pragma
 * as they are considered "parsed" directives. If any other directive appears in
 * the string, it will throw.
 */
public class TransformPatcher {
	// TODO: Only do the NewLines patches if the source code isn't from
	// gbuffers_lines (what does this mean?)
	static final TokenFilter<Parameters> parseTokenFilter = new ChannelFilter<>(TokenChannel.PREPROCESSOR) {
		@Override
		public boolean isTokenAllowed(Token token) {
			if (!super.isTokenAllowed(token)) {
				throw new IllegalArgumentException(
					"Unparsed preprocessor directives such as '" + token.getText() + "' may not be present at this stage of shader processing!");
			}
			return true;
		}
	};
	private static final boolean useCache = true;
	private static final Map<CacheKey, Map<PatchShaderType, String>> cache = new LRUCache<>(400);
	private static final Map<ProgramCacheKey, PatchedShader> programCache = new LRUCache<>(256);
	private static final List<String> internalPrefixes = List.of("iris_", "irisMain", "moj_import");
	private static final Pattern versionPattern = Pattern.compile("#version\\s+(\\d+)", Pattern.DOTALL);
	private static final EnumASTTransformer<Parameters, PatchShaderType> transformer;
	static Logger LOGGER = LogManager.getLogger(TransformPatcher.class);

	static {
		transformer = new EnumASTTransformer<>(PatchShaderType.class) {
			{
				setRootSupplier(RootSupplier.PREFIX_UNORDERED_ED_EXACT);
				setParsingCacheStrategy(ParsingCacheStrategy.TWO_TIER);
			}

			@Override
			public TranslationUnit parseTranslationUnit(Root rootInstance, String input) {
				// parse #version directive using an efficient regex before parsing so that the
				// parser can be set to the correct version
				Matcher matcher = versionPattern.matcher(input);
				if (!matcher.find()) {
					throw new IllegalArgumentException(
						"No #version directive found in source code! See debugging.md for more information.");
				}
				transformer.getLexer().version = Version.fromNumber(Integer.parseInt(matcher.group(1)));

				return super.parseTranslationUnit(rootInstance, input);
			}
		};
		transformer.setTransformation((trees, parameters) -> {
			for (PatchShaderType type : PatchShaderType.values()) {
				TranslationUnit tree = trees.get(type);
				if (tree == null) {
					continue;
				}
				tree.outputOptions.enablePrintInfo();

				parameters.type = type;
				Root root = tree.getRoot();

				// check for illegal references to internal Iris shader interfaces
				internalPrefixes.stream().flatMap(root.getPrefixIdentifierIndex()::prefixQueryFlat).findAny().ifPresent(id -> {
					throw new IllegalArgumentException("unsupported internal shader reference: " + id.getName());
				});

				root.indexBuildSession(() -> {
					VersionStatement versionStatement = tree.getVersionStatement();
					if (versionStatement == null) {
						throw new IllegalStateException("missing shader version");
					}
					Profile profile = versionStatement.profile;
					Version version = versionStatement.version;
					if (Objects.requireNonNull(
						parameters.patch) == Patch.COMPUTE) {// we can assume the version is at least 400 because it's a compute shader
						versionStatement.profile = Profile.CORE;
						CommonTransformer.transform(transformer, tree, root, parameters, true);
					} else {// handling of Optifine's special core profile mode
						boolean isLine = (parameters.patch == Patch.VANILLA && ((VanillaParameters) parameters).isLines());

						if (profile == Profile.CORE || version.number >= 150 && profile == null || isLine) {
							// patch the version number to at least 330
							if (version.number < 330) {
								versionStatement.version = Version.GLSL33;
							}

							switch (parameters.patch) {
								case COMPOSITE:
									CompositeCoreTransformer.transform(transformer, tree, root, parameters);
									break;
								case SODIUM:
									SodiumParameters sodiumParameters = (SodiumParameters) parameters;
									SodiumCoreTransformer.transform(transformer, tree, root, sodiumParameters);
									break;
								case VANILLA:
									VanillaCoreTransformer.transform(transformer, tree, root, (VanillaParameters) parameters);
									break;
								default:
									throw new UnsupportedOperationException("Unknown patch type: " + parameters.patch);
							}

							if (parameters.type == PatchShaderType.FRAGMENT) {
								CompatibilityTransformer.transformFragmentCore(transformer, tree, root, parameters);
							}
						} else {
							// patch the version number to at least 330
							if (version.number < 330) {
								versionStatement.version = Version.GLSL33;
							}
							versionStatement.profile = Profile.CORE;

							switch (parameters.patch) {
								case COMPOSITE:
									CompositeTransformer.transform(transformer, tree, root, parameters);
									break;
								case SODIUM:
									SodiumParameters sodiumParameters = (SodiumParameters) parameters;
									SodiumTransformer.transform(transformer, tree, root, sodiumParameters);
									break;
								case VANILLA:
									VanillaTransformer.transform(transformer, tree, root, (VanillaParameters) parameters);
									break;
								case DH_TERRAIN:
									DHTerrainTransformer.transform(transformer, tree, root, parameters);
									break;
								case DH_GENERIC:
									DHGenericTransformer.transform(transformer, tree, root, parameters);
									break;
								default:
									throw new UnsupportedOperationException("Unknown patch type: " + parameters.patch);
							}
						}
					}
					CommonTransformer.transformTextureFunctions(transformer, root);
					GlintTransformer.transform(transformer, tree, root, parameters);
					TextureTransformer.transform(transformer, tree, root, parameters.getTextureStage(), parameters.getTextureMap());
					CommonTransformer.transformDepth(transformer, tree, root, parameters);
					CompatibilityTransformer.transformEach(transformer, tree, root, parameters);
				});
			}

			if (parameters.patch == Patch.DH_TERRAIN) {
				DHTerrainTransformer.transformGrouped(transformer, trees);
			}
			GlintTransformer.transformGrouped(transformer, trees, parameters);

			// the compatibility transformer does a grouped transformation
			CompatibilityTransformer.transformGrouped(transformer, trees, parameters);

			if (IrisLimits.VK_CONFORMANCE) {
				LayoutTransformer.transformGrouped(transformer, trees, true);
				VulkanResourceTransformer.transform(transformer, trees);
			}
			CommonTransformer.transformDepthPosition(transformer, trees, parameters);
		});
		transformer.setTokenFilter(parseTokenFilter);
	}

	private static Map<PatchShaderType, String> transformInternal(String name, Map<PatchShaderType, String> inputs, Parameters parameters) {
		try {
			// set shader name
			parameters.name = name;
			return transformer.transform(inputs, parameters);
		} catch (TransformationException | ParsingException | IllegalStateException | IllegalArgumentException e) {
			// print the offending programs and rethrow to stop the loading process
			ShaderPrinter.printProgram("errored_" + name).addSources(inputs).print();
			throw new ShaderCompileException(name, e);
		}
	}

	private static Map<PatchShaderType, String> transform(String name, String vertex, String geometry, String tessControl, String tessEval,
		String fragment, Parameters parameters) {
		// stop if all are null
		if (vertex == null && geometry == null && tessControl == null && tessEval == null && fragment == null) {
			return null;
		}

		var inputs = new EnumMap<PatchShaderType, String>(PatchShaderType.class);
		inputs.put(PatchShaderType.VERTEX, vertex);
		inputs.put(PatchShaderType.GEOMETRY, geometry);
		inputs.put(PatchShaderType.TESS_CONTROL, tessControl);
		inputs.put(PatchShaderType.TESS_EVAL, tessEval);
		inputs.put(PatchShaderType.FRAGMENT, fragment);
		var constants = AmbienceConstants.extract(inputs);

		CacheKey key;
		Map<PatchShaderType, String> result = null;
		if (useCache) {
			key = new CacheKey(parameters, name, inputs.get(PatchShaderType.VERTEX), inputs.get(PatchShaderType.GEOMETRY),
				inputs.get(PatchShaderType.TESS_CONTROL), inputs.get(PatchShaderType.TESS_EVAL), inputs.get(PatchShaderType.FRAGMENT));
			if (cache.containsKey(key)) {
				result = cache.get(key);
			}
		}

		// if there is no cache result, transform the shaders
		if (result == null) {
			transformer.setPrintType(Iris.getIrisConfig().areDebugOptionsEnabled() ? PrintType.INDENTED : PrintType.SIMPLE);
			result = transformInternal(name, inputs, parameters);
			if (useCache) {
				cache.put(key, result);
			}
		}
		return constants.restore(result);
	}

	private static Map<PatchShaderType, String> transformCompute(String name, String compute, Parameters parameters) {
		// stop if all are null
		if (compute == null) {
			return null;
		}

		// check if this has been cached
		CacheKey key;
		Map<PatchShaderType, String> result = null;
		if (useCache) {
			key = new CacheKey(parameters, name, compute);
			if (cache.containsKey(key)) {
				result = cache.get(key);
			}
		}

		// if there is no cache result, transform the shaders
		if (result == null) {
			transformer.setPrintType(Iris.getIrisConfig().areDebugOptionsEnabled() ? PrintType.INDENTED : PrintType.SIMPLE);
			EnumMap<PatchShaderType, String> inputs = new EnumMap<>(PatchShaderType.class);
			inputs.put(PatchShaderType.COMPUTE, compute);

			result = transformInternal(name, inputs, parameters);
			if (useCache) {
				cache.put(key, result);
			}
		}
		return result;
	}

	public static PatchedShader patchProgram(String name, Map<PatchShaderType, String> sources, ProgramSamplers resources,
		DrawUniforms uniforms, ColorAttachmentPlan.Program outputs) {
		boolean vulkan = GraphicsBackend.isVulkan();
		var inputs = new EnumMap<PatchShaderType, String>(PatchShaderType.class);
		sources.forEach((stage, source) -> {
			if (source != null) {
				inputs.put(stage, source);
			}
		});
		var constants = AmbienceConstants.extract(inputs);
		var pack = vulkan ? (net.irisshaders.iris.vulkan.VulkanPackResources) resources.getPackSamplers().getResources() : null;
		var samplers = pack == null ? null : pack.assign(resources);
		var buffers = pack == null ? Int2IntMaps.EMPTY_MAP : pack.assignStorageBuffers(resources);
		var storageImages = pack == null ? Map.<String, Integer>of() : pack.assignStorageImages(resources);
		var key = new ProgramCacheKey(Map.copyOf(inputs), samplers, buffers, storageImages,
			outputs == null ? null : outputs.outputLocations(), outputs == null ? 0 : outputs.attachmentCount(),
			uniforms.registeredUniforms(), uniforms.plan(), vulkan);
		var result = programCache.computeIfAbsent(key, unused -> VulkanShaderPatcher.patch(key.sources(), key.samplers(), outputs,
			key.registered()::contains, key.uniforms(), key.vulkan(), key.buffers(), key.storageImages()));
		result = constants.restore(result);
		if (Iris.getIrisConfig() != null && Iris.getIrisConfig().areDebugOptionsEnabled()) {
			ShaderPrinter.printProgram(name).addSources(result.sources()).print();
		}
		return result;
	}

	public static String patchDepth(String input, ShaderType type) {
		if (input == null) {
			return null;
		}

		Matcher matcher = versionPattern.matcher(input);
		if (!matcher.find()) {
			throw new IllegalArgumentException("No #version directive found in source code!");
		}

		PatchShaderType patchType = PatchShaderType.fromGlShaderType(type)[0];
		boolean zZeroToOne = RenderSystem.getDevice().getDeviceInfo().isZZeroToOne();
		SingleASTTransformer<Parameters> depthTransformer = new SingleASTTransformer<>();
		depthTransformer.setRootSupplier(RootSupplier.PREFIX_UNORDERED_ED_EXACT);
		depthTransformer.setTokenFilter(parseTokenFilter);
		depthTransformer.setPrintType(PrintType.SIMPLE);
		depthTransformer.getLexer().version = Version.fromNumber(Integer.parseInt(matcher.group(1)));
		depthTransformer.setTransformation((tree, root) -> root.indexBuildSession(() -> {
			DepthTransformer.transform(depthTransformer, tree, root, patchType, false, zZeroToOne);
			DepthTransformer.transformPosition(depthTransformer, Map.of(patchType, tree), zZeroToOne, false);
		}));
		return depthTransformer.transform(input);
	}

	// WynnIris: the program the next patchVanilla call is for. It travels on the side so that patchVanilla, and the
	// calls to it, keep Iris's own signature: other mods hook those calls by descriptor, and an extra argument here
	// made SeedGen Vulkanite's hook miss, which took the whole shader pipeline down with it.
	private static final ThreadLocal<ProgramId> wynncraftNextProgram = new ThreadLocal<>();

	public static void wynncraftNextProgram(ProgramId programId) {
		wynncraftNextProgram.set(programId);
	}

	public static Map<PatchShaderType, String> patchVanilla(String name, String vertex, String geometry, String tessControl,
		String tessEval, String fragment, AlphaTest alpha, boolean isLines, boolean isClouds, boolean hasChunkOffset,
		ShaderAttributeInputs inputs, Object2ObjectMap<Tri<String, TextureType, TextureStage>, String> textureMap,
		Set<String> textureOverrides) {
		ProgramId programId = wynncraftNextProgram.get();
		wynncraftNextProgram.remove();
		return transform(name, vertex, geometry, tessControl, tessEval, fragment,
			new VanillaParameters(Patch.VANILLA, textureMap, textureOverrides, programId, alpha, isLines, isClouds, hasChunkOffset, inputs, geometry != null, tessControl != null || tessEval != null));
	}

	public static Map<PatchShaderType, String> patchDHTerrain(String name, String vertex, String tessControl, String tessEval,
		String geometry, String fragment, Object2ObjectMap<Tri<String, TextureType, TextureStage>, String> textureMap,
		Set<String> textureOverrides) {
		return transform(name, vertex, geometry, tessControl, tessEval, fragment,
			new DHParameters(Patch.DH_TERRAIN, textureMap, textureOverrides));
	}

	public static Map<PatchShaderType, String> patchDHGeneric(String name, String vertex, String tessControl, String tessEval,
		String geometry, String fragment, Object2ObjectMap<Tri<String, TextureType, TextureStage>, String> textureMap,
		Set<String> textureOverrides) {
		return transform(name, vertex, geometry, tessControl, tessEval, fragment,
			new DHParameters(Patch.DH_GENERIC, textureMap, textureOverrides));

	}

	public static Map<PatchShaderType, String> patchSodium(String name, String vertex, String geometry, String tessControl, String tessEval,
		String fragment, AlphaTest alpha, Object2ObjectMap<Tri<String, TextureType, TextureStage>, String> textureMap,
		Set<String> textureOverrides, boolean shadow, boolean translucent) {
		return transform(name, vertex, geometry, tessControl, tessEval, fragment,
			new SodiumParameters(Patch.SODIUM, textureMap, textureOverrides, alpha, shadow, translucent));
	}

	public static Map<PatchShaderType, String> patchComposite(String name, String vertex, String geometry, String fragment,
		TextureStage stage, Object2ObjectMap<Tri<String, TextureType, TextureStage>, String> textureMap, Set<String> textureOverrides) {
		return transform(name, vertex, geometry, null, null, fragment,
			new TextureStageParameters(Patch.COMPOSITE, stage, textureMap, textureOverrides));
	}

	public static String patchCompute(String name, String compute, TextureStage stage,
		Object2ObjectMap<Tri<String, TextureType, TextureStage>, String> textureMap, Set<String> textureOverrides) {
		return transformCompute(name, compute, new ComputeParameters(Patch.COMPUTE, stage, textureMap, textureOverrides)).getOrDefault(
			PatchShaderType.COMPUTE, null);
	}

	private record ProgramCacheKey(Map<PatchShaderType, String> sources, SamplerBindingPlan samplers, Int2IntMap buffers,
		Map<String, Integer> storageImages, List<Integer> outputs, int attachmentCount, Set<String> registered, UniformPlan uniforms, boolean vulkan) {
	}

	private static final Pattern DISABLED_OPTION = Pattern.compile("//[/ \\t]*#define[ \\t]+[A-Za-z_]\\w*[ \\t]*");

	// JCPP leaves padding and commented option toggles behind. Keep line numbers and the original
	// compiler input, but let the existing transform cache ignore these empty-line differences.
	private static String cacheSource(String source) {
		if (source == null || source.indexOf('\\') >= 0) return source;
		StringBuilder key = null;
		Matcher disabled = DISABLED_OPTION.matcher(source);
		int copied = 0;
		for (int start = 0, end; (end = source.indexOf('\n', start)) >= 0; start = end + 1) {
			if (start == end) continue;
			int first = start;
			while (first < end && (source.charAt(first) == ' ' || source.charAt(first) == '\t')) first++;
			if (first != end && (source.charAt(first) != '/' || !disabled.region(first, end).matches())) continue;
			if (key == null) key = new StringBuilder(source.length());
			key.append(source, copied, start);
			copied = end;
		}
		return key == null ? source : key.append(source, copied, source.length()).toString();
	}

	private static class CacheKey {
		final boolean zZeroToOne = RenderSystem.getDevice().getDeviceInfo().isZZeroToOne();
		final boolean shadow;
		final Parameters parameters;
		final String vertex;
		final String geometry;
		final String tessControl;
		final String tessEval;
		final String fragment;
		final String compute;

		public CacheKey(Parameters parameters, String name, String vertex, String geometry, String tessControl, String tessEval,
			String fragment) {
			this.parameters = parameters;
			this.shadow = CommonTransformer.isShadowPass(parameters, name);
			this.vertex = cacheSource(vertex);
			this.geometry = cacheSource(geometry);
			this.tessControl = cacheSource(tessControl);
			this.tessEval = cacheSource(tessEval);
			this.fragment = cacheSource(fragment);
			this.compute = null;
		}

		public CacheKey(Parameters parameters, String name, String compute) {
			this.parameters = parameters;
			this.shadow = CommonTransformer.isShadowPass(parameters, name);
			this.vertex = null;
			this.geometry = null;
			this.tessControl = null;
			this.tessEval = null;
			this.fragment = null;
			this.compute = cacheSource(compute);
		}

		@Override
		public int hashCode() {
			final int prime = 31;
			int result = 1;
			result = prime * result + Boolean.hashCode(zZeroToOne);
			result = prime * result + Boolean.hashCode(shadow);
			result = prime * result + ((parameters == null) ? 0 : parameters.hashCode());
			result = prime * result + ((vertex == null) ? 0 : vertex.hashCode());
			result = prime * result + ((geometry == null) ? 0 : geometry.hashCode());
			result = prime * result + ((tessControl == null) ? 0 : tessControl.hashCode());
			result = prime * result + ((tessEval == null) ? 0 : tessEval.hashCode());
			result = prime * result + ((fragment == null) ? 0 : fragment.hashCode());
			result = prime * result + ((compute == null) ? 0 : compute.hashCode());
			return result;
		}

		@Override
		public boolean equals(Object obj) {
			if (this == obj) {
				return true;
			}

			if (obj == null) {
				return false;
			}

			if (this.getClass() != obj.getClass()) {
				return false;
			}

			CacheKey other = (CacheKey) obj;
			if (this.zZeroToOne != other.zZeroToOne || this.shadow != other.shadow) {
				return false;
			}

			if (parameters == null) {
				if (other.parameters != null) {
					return false;
				}
			} else if (!this.parameters.equals(other.parameters)) {
				return false;
			}

			if (vertex == null) {
				if (other.vertex != null) {
					return false;
				}
			} else if (!this.vertex.equals(other.vertex)) {
				return false;
			}

			if (geometry == null) {
				if (other.geometry != null) {
					return false;
				}
			} else if (!this.geometry.equals(other.geometry)) {
				return false;
			}

			if (tessControl == null) {
				if (other.tessControl != null) {
					return false;
				}
			} else if (!this.tessControl.equals(other.tessControl)) {
				return false;
			}

			if (tessEval == null) {
				if (other.tessEval != null) {
					return false;
				}
			} else if (!this.tessEval.equals(other.tessEval)) {
				return false;
			}

			if (fragment == null) {
				if (other.fragment != null) {
					return false;
				}
			} else if (!this.fragment.equals(other.fragment)) {
				return false;
			}

			if (compute == null) {
				return other.compute == null;
			} else {
				return this.compute.equals(other.compute);
			}
		}
	}
}
