package net.irisshaders.iris.pathways;

import net.irisshaders.iris.ambience.AmbienceRenderTargetPool.Allocation;
import net.irisshaders.iris.ambience.AmbienceRenderTargetPool.PostTexture;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.textures.GpuTexture;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import net.irisshaders.iris.gl.framebuffer.ViewportData;
import net.irisshaders.iris.gl.sampler.GlSampler;
import net.irisshaders.iris.gl.sampler.SamplerHolder.TextureBinding;
import net.irisshaders.iris.pipeline.programs.CompositeProgram;
import net.irisshaders.iris.pipeline.transform.PatchShaderType;
import net.irisshaders.iris.samplers.PackSamplers;
import net.irisshaders.iris.samplers.SamplerHeapLayout;
import net.irisshaders.iris.shaderpack.preprocessor.JcppProcessor;
import net.irisshaders.iris.targets.ColorAttachmentPlan;
import net.irisshaders.iris.uniforms.SystemTimeUniforms;
import net.irisshaders.iris.uniforms.buffer.DrawUniforms;
import net.irisshaders.iris.uniforms.buffer.FrameUniforms;
import net.irisshaders.iris.vertices.ImmediateState;

import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

/**
 * A full-screen WynnIris post pass that runs on both OpenGL and Vulkan. The fragment shader reads the target
 * (and any other inputs) through samplers and writes a swap texture, which is then copied over the target.
 *
 * <p>Fragment shaders get {@code in vec2 uv} and write {@code out vec4 fragColor}. Frame uniforms such as
 * {@code gbufferProjectionInverse} can be declared directly. Every other uniform must be registered through
 * the {@code uniforms} callback, or it compiles to a constant 0.</p>
 *
 * <p>Build it in the pipeline constructor: Vulkan freezes the pack sampler layout once the pipeline is built.</p>
 */
public final class WynncraftPostPass {
	private static final String VERTEX = """
		#version 330 core
		in vec3 Position;
		in vec2 UV0;
		out vec2 uv;
		void main() {
		    gl_Position = vec4(Position.xy * 2.0 - 1.0, 0.0, 1.0);
		    uv = UV0;
		}
		""";

	private final String name;
	private final CompositeProgram program;
	private final Map<String, GpuTextureView> inputs = new HashMap<>();
	private final Allocation allocation;
	private PostTexture swap;
	private GpuTextureView swapView;

	public WynncraftPostPass(PackSamplers samplers, FrameUniforms frameUniforms, Allocation allocation, String name, String fragment, List<String> inputNames,
							 Consumer<DrawUniforms> uniforms) {
		this.name = name;
		this.allocation = allocation;
		var outputs = new ColorAttachmentPlan.Builder().program(name, new int[]{0}, Set.of()).build(1).program(name);
		// Internal sources skip the pack preprocessor, so expand #define macros before the GLSL parser sees them.
		String expanded = JcppProcessor.glslPreprocessSource(fragment, List.of());
		this.program = new CompositeProgram(samplers, name, Map.of(PatchShaderType.VERTEX, VERTEX, PatchShaderType.FRAGMENT, expanded),
			outputs, Collections.singletonList(null));
		this.program.getUniforms().useFrameUniforms(frameUniforms);
		uniforms.accept(this.program.getUniforms());

		for (String input : inputNames) {
			String key = "wynniris/" + name + "/" + input;
			samplers.register(SamplerHeapLayout.Type.SAMPLER2D, key, true);
			this.program.getSamplers()
				.addDrawTextureSampler(new TextureBinding(key, () -> this.inputs.get(input), () -> GlSampler.NEAREST), false, input);
		}

		this.program.getSamplers().finish();
	}

	public void prepare(GpuTextureView target) {
		this.ensureSwap(target);
		this.program.prepare(List.of(this.swapView));
	}

	/** Runs the pass over {@code target}, with the named sampler inputs bound for this draw only. */
	public void render(GpuTextureView target, Map<String, GpuTextureView> textures) {
		this.ensureSwap(target);
		this.inputs.putAll(textures);
		boolean ignoring = ImmediateState.temporarilyIgnorePass;
		// Keep this pass from being redirected into the pack's world targets.
		ImmediateState.temporarilyIgnorePass = true;

		try {
			this.program.draw(List.of(this.swapView), new ViewportData(1, 0, 0), 0, SystemTimeUniforms.COUNTER.getAsInt());
			RenderSystem.getDevice().createCommandEncoder()
				.copyTextureToTexture(this.swap.texture(), target.texture(), 0, 0, 0, 0, 0, target.getWidth(0), target.getHeight(0));
		} finally {
			this.inputs.clear();
			ImmediateState.temporarilyIgnorePass = ignoring;
		}
	}

	/** This pass's last output, which stays valid until it renders again. */
	public GpuTextureView output() {
		return this.swapView;
	}

	private void ensureSwap(GpuTextureView target) {
		int width = target.getWidth(0);
		int height = target.getHeight(0);

		if (this.swap != null && this.swap.texture().getWidth(0) == width && this.swap.texture().getHeight(0) == height
			&& this.swap.texture().getFormat() == target.texture().getFormat()) {
			return;
		}

		this.closeSwap();
		var device = RenderSystem.getDevice();
		this.swap = PostTexture.acquire(allocation, this.name, width, height, target.texture().getFormat(),
			GpuTexture.USAGE_RENDER_ATTACHMENT | GpuTexture.USAGE_COPY_SRC | GpuTexture.USAGE_TEXTURE_BINDING);
		this.swapView = device.createTextureView(this.swap.texture());
	}

	private void closeSwap() {
		if (this.swap != null) {
			this.swapView.close();
			this.swap.close();
			this.swapView = null;
			this.swap = null;
		}
	}

	public void destroy() {
		this.program.destroy();
		this.closeSwap();
	}
}
