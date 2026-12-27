package net.irisshaders.iris.targets;

import com.google.common.collect.ImmutableSet;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.textures.GpuTexture;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import it.unimi.dsi.fastutil.ints.Int2ObjectMap;
import net.irisshaders.iris.Iris;
import net.irisshaders.iris.gl.IrisLimits;
import net.irisshaders.iris.gl.texture.DepthBufferFormat;
import net.irisshaders.iris.shaderpack.properties.PackDirectives;
import net.irisshaders.iris.shaderpack.properties.PackRenderTargetDirectives;
import net.irisshaders.iris.ambience.AmbienceRenderTargetPool;
import org.jetbrains.annotations.Nullable;
import org.joml.Vector2i;
import org.joml.Vector4f;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.stream.IntStream;

public class RenderTargets {
	private final RenderTarget[] targets;
	private RenderTargetMipmapState plannedMipmaps = RenderTargetMipmapState.BASE;
	private final RenderFramebuffer depthSourceFb;
	private final RenderFramebuffer noTranslucentsDestFb;
	private final RenderFramebuffer noHandDestFb;
	private final List<RenderFramebuffer> ownedFramebuffers;
	private final Int2ObjectMap<PackRenderTargetDirectives.RenderTargetSettings> targetSettingsMap;
	private final PackDirectives packDirectives;
	private GpuTexture noTranslucents;
	private GpuTexture noHand;
	private boolean handDepthUsed;
	private GpuTexture currentDepthTexture;
	private DepthBufferFormat currentDepthFormat;
	private int cachedWidth;
	private int cachedHeight;
	private boolean fullClearRequired;

	private int cachedDepthBufferVersion;
	private boolean destroyed;
	// Ambience profile pipelines share their targets through the pool; these refs release them on destroy.
	@Nullable
	private final AmbienceRenderTargetPool ambiencePool;
	@Nullable
	private final AmbienceRenderTargetPool.Allocation ambienceAllocation;
	private final AmbienceRenderTargetPool.ResourceRef[] targetRefs;
	@Nullable
	private AmbienceRenderTargetPool.ResourceRef depthCopiesRef;

	public RenderTargets(int width, int height, GpuTexture depthTexture, int depthBufferVersion, DepthBufferFormat depthFormat,
		Int2ObjectMap<PackRenderTargetDirectives.RenderTargetSettings> renderTargets, PackDirectives packDirectives) {
		this(width, height, depthTexture, depthBufferVersion, depthFormat, renderTargets, packDirectives, null, null);
	}

	public RenderTargets(int width, int height, GpuTexture depthTexture, int depthBufferVersion, DepthBufferFormat depthFormat,
		Int2ObjectMap<PackRenderTargetDirectives.RenderTargetSettings> renderTargets, PackDirectives packDirectives,
		@Nullable AmbienceRenderTargetPool ambiencePool, @Nullable AmbienceRenderTargetPool.Allocation ambienceAllocation) {
		if (ambiencePool != null && ambienceAllocation == null) {
			throw new IllegalArgumentException("Pooled render targets require an ambience allocation owner");
		}
		this.ambiencePool = ambiencePool;
		this.ambienceAllocation = ambienceAllocation;
		targets = new RenderTarget[renderTargets.size()];
		targetRefs = new AmbienceRenderTargetPool.ResourceRef[renderTargets.size()];

		targetSettingsMap = renderTargets;
		this.packDirectives = packDirectives;

		this.currentDepthTexture = depthTexture;
		this.currentDepthFormat = depthFormat;
		this.cachedWidth = width;
		this.cachedHeight = height;
		this.cachedDepthBufferVersion = depthBufferVersion;

		this.ownedFramebuffers = new ArrayList<>();

		fullClearRequired = true;

		this.depthSourceFb = createFramebufferWritingToMain(new int[]{0});

		this.allocateDepthCopies(depthFormat.toMojang(), width, height);

		this.noTranslucentsDestFb = createFramebufferWritingToMain(new int[]{0});
		this.noTranslucentsDestFb.addDepthAttachment(this.noTranslucents);

		this.noHandDestFb = createFramebufferWritingToMain(new int[]{0});
		this.noHandDestFb.addDepthAttachment(this.noHand);
	}

	public RenderTargetMipmapState plannedMipmaps() {
		return this.plannedMipmaps;
	}

	public void planMipmaps(Set<Integer> buffers, Set<Integer> flipped) {
		this.plannedMipmaps = this.plannedMipmaps.afterGeneration(buffers, flipped);
	}

	public void destroy() {
		destroyed = true;

		for (RenderFramebuffer owned : this.ownedFramebuffers) {
			owned.destroy();
		}

		for (RenderTarget target : targets) {
			if (target != null) {
				target.destroy();
			}
		}

		for (int i = 0; i < targetRefs.length; i++) {
			if (targetRefs[i] != null) {
				targetRefs[i].close();
				targetRefs[i] = null;
			}
		}

		this.releaseDepthCopies();
	}

	private void allocateDepthCopies(GpuFormat format, int width, int height) {
		if (this.ambiencePool == null) {
			this.noTranslucents = RenderSystem.getDevice()
				.createTexture("Depth / Opaque", GpuTexture.USAGE_COPY_DST | GpuTexture.USAGE_TEXTURE_BINDING, format, width, height, 1, 1);
			this.noHand = RenderSystem.getDevice()
				.createTexture("Depth / Before Hand", GpuTexture.USAGE_COPY_DST | GpuTexture.USAGE_TEXTURE_BINDING, format, width, height, 1, 1);
			return;
		}

		AmbienceRenderTargetPool.AcquiredDepthCopies acquired = this.ambiencePool.acquireMainDepthCopies(this.ambienceAllocation, width, height, format);
		this.noTranslucents = acquired.copies().first();
		this.noHand = acquired.copies().second();
		this.depthCopiesRef = acquired.ref();
	}

	private void releaseDepthCopies() {
		if (this.ambiencePool == null) {
			this.noTranslucents.close();
			this.noHand.close();
		} else if (this.depthCopiesRef != null) {
			this.depthCopiesRef.close();
			this.depthCopiesRef = null;
		}
	}

	public GpuTextureView getDepthTextureView(int index) {
		return switch (index) {
			case 0 -> this.depthSourceFb.getDepthView();
			case 1 -> this.noTranslucentsDestFb.getDepthView();
			case 2 -> this.noHandDestFb.getDepthView();
			default -> throw new IllegalArgumentException("invalid depth texture: " + index);
		};
	}

	public int maxDrawBuffers() {
		return IrisLimits.maxColorAttachments();
	}

	public int getRenderTargetCount() {
		return targets.length;
	}

	public RenderTarget get(int index) {
		if (destroyed) {
			throw new IllegalStateException("Tried to use destroyed RenderTargets");
		}

		if (targets[index] == null) {
			return null;
		}

		return targets[index];
	}

	public RenderTarget getOrCreate(int index) {
		if (destroyed) {
			throw new IllegalStateException("Tried to use destroyed RenderTargets");
		}

		if (this.targets[index] != null) {
			return this.targets[index];
		}

		create(index);

		return targets[index];
	}

	private void create(int index) {
		PackRenderTargetDirectives.RenderTargetSettings settings = targetSettingsMap.get(index);
		Vector2i dimensions = packDirectives.getTextureScaleOverride(index, cachedWidth, cachedHeight);
		if (ambiencePool == null) {
			targets[index] = RenderTarget.builder().setDimensions(dimensions.x, dimensions.y).setName("colortex" + index)
				.setInternalFormat(settings.getInternalFormat()).setPixelFormat(settings.getInternalFormat().getPixelFormat()).build();
			return;
		}

		AmbienceRenderTargetPool.AcquiredRenderTarget acquired = ambiencePool.acquireMainColorTarget(ambienceAllocation, index, dimensions.x,
			dimensions.y, settings.getInternalFormat(), settings.getInternalFormat().getPixelFormat());
		targets[index] = acquired.target();
		targetRefs[index] = acquired.ref();
	}

	/**
	 * Pooled color targets are shared between ambience profiles and resized by whichever profile used them last.
	 * On reactivation, resize every pooled target back to the size this profile expects.
	 */
	public void resyncPooledTargetSizes() {
		if (ambiencePool == null) {
			return;
		}

		boolean changed = false;
		for (int i = 0; i < targets.length; i++) {
			if (targets[i] == null) {
				continue;
			}
			Vector2i expected = packDirectives.getTextureScaleOverride(i, cachedWidth, cachedHeight);
			if (targets[i].getWidth() != expected.x || targets[i].getHeight() != expected.y) {
				targets[i].resize(expected.x, expected.y);
				changed = true;
			}
		}
		if (changed) {
			fullClearRequired = true;
		}
	}

	public void forceFullClear() {
		fullClearRequired = true;
	}

	/** Clears both textures of a target if the pack created it. Returns how many textures were cleared. */
	public int clearTargetPairIfPresent(int index, Vector4f clearColor) {
		if (destroyed) {
			throw new IllegalStateException("Tried to use destroyed RenderTargets");
		}

		if (index < 0 || index >= targets.length || targets[index] == null) {
			return 0;
		}

		RenderTarget target = targets[index];
		Iris.getRenderBackend().clearColors(List.of(target.getTextureView(false, false), target.getTextureView(true, false)), clearColor);
		return 2;
	}

	public int getCreatedTargetCount() {
		int count = 0;
		for (RenderTarget target : targets) {
			if (target != null) {
				count++;
			}
		}
		return count;
	}

	public String describeCreatedTargets() {
		StringBuilder builder = new StringBuilder();
		for (int i = 0; i < targets.length; i++) {
			RenderTarget target = targets[i];
			if (target == null) {
				continue;
			}
			if (!builder.isEmpty()) {
				builder.append(',');
			}
			builder.append(i).append('=').append(target.getWidth()).append('x').append(target.getHeight()).append('/')
				.append(target.getInternalFormat());
		}
		return builder.isEmpty() ? "none" : builder.toString();
	}

	public String describeTargetPresence(int... indices) {
		StringBuilder builder = new StringBuilder();
		for (int index : indices) {
			if (!builder.isEmpty()) {
				builder.append(',');
			}
			boolean inRange = index >= 0 && index < targets.length;
			RenderTarget target = inRange ? targets[index] : null;
			builder.append(index).append('=');
			if (target != null) {
				builder.append(target.getWidth()).append('x').append(target.getHeight()).append('/').append(target.getInternalFormat());
			} else if (targetSettingsMap.containsKey(index)) {
				builder.append("declared");
			} else if (!inRange) {
				builder.append("out-of-range");
			} else {
				builder.append("absent");
			}
		}
		return builder.toString();
	}

	public GpuTexture getDepthTexture() {
		return currentDepthTexture;
	}

	public GpuTexture getDepthTextureNoTranslucents() {
		if (destroyed) {
			throw new IllegalStateException("Tried to use destroyed RenderTargets");
		}

		return noTranslucents;
	}

	// Every pass registers against this target set. A single depthtex2 reader needs the snapshot every frame.
	public void requireHandDepth() {
		handDepthUsed = true;
	}

	public boolean usesHandDepth() {
		return handDepthUsed;
	}

	public GpuTexture getDepthTextureNoHand() {
		return noHand;
	}

	public boolean resizeIfNeeded(int newDepthBufferVersion, GpuTexture newDepthTextureId, int newWidth, int newHeight,
		DepthBufferFormat newDepthFormat, PackDirectives packDirectives) {
		boolean recreateDepth = false;
		if (cachedDepthBufferVersion != newDepthBufferVersion) {
			recreateDepth = true;
			currentDepthTexture = newDepthTextureId;
			cachedDepthBufferVersion = newDepthBufferVersion;
		}

		boolean sizeChanged = newWidth != cachedWidth || newHeight != cachedHeight;
		boolean depthFormatChanged = newDepthFormat != currentDepthFormat;

		if (depthFormatChanged) {
			currentDepthFormat = newDepthFormat;
		}

		if (depthFormatChanged || sizeChanged) {
			this.releaseDepthCopies();
			this.allocateDepthCopies(newDepthTextureId.getFormat(), newWidth, newHeight);

			this.noTranslucentsDestFb.addDepthAttachment(this.noTranslucents);
			this.noHandDestFb.addDepthAttachment(this.noHand);

			recreateDepth = true;
		}

		if (recreateDepth) {

			for (RenderFramebuffer framebuffer : this.ownedFramebuffers) {
				if (framebuffer.hasDepthAttachment() && framebuffer != this.noTranslucentsDestFb && framebuffer != this.noHandDestFb) {
					framebuffer.addDepthAttachment(newDepthTextureId);
				}
			}
		}

		if (sizeChanged) {
			cachedWidth = newWidth;
			cachedHeight = newHeight;

			for (int i = 0; i < targets.length; i++) {
				if (targets[i] != null) {
					targets[i].resize(packDirectives.getTextureScaleOverride(i, newWidth, newHeight));
				}
			}

			fullClearRequired = true;
		}

		return sizeChanged;
	}

	public void copyPreTranslucentDepth() {
		RenderSystem.getDevice().createCommandEncoder()
			.copyTextureToTexture(this.currentDepthTexture, this.noTranslucents, 0, 0, 0, 0, 0, this.cachedWidth, this.cachedHeight);
	}

	public void copyPreHandDepth() {
		RenderSystem.getDevice().createCommandEncoder()
			.copyTextureToTexture(this.currentDepthTexture, this.noHand, 0, 0, 0, 0, 0, this.cachedWidth, this.cachedHeight);
	}

	public boolean isFullClearRequired() {
		return fullClearRequired;
	}

	public void onFullClear() {
		fullClearRequired = false;
	}

	public RenderFramebuffer createFramebufferWritingToMain(int[] drawBuffers) {
		return createFullFramebuffer(false, drawBuffers);
	}

	public RenderFramebuffer createFramebufferWritingToAlt(int[] drawBuffers) {
		return createFullFramebuffer(true, drawBuffers);
	}

	public RenderFramebuffer createClearFramebuffer(boolean alt, int[] clearBuffers) {
		ImmutableSet<Integer> stageWritesToMain = ImmutableSet.of();

		if (!alt) {
			stageWritesToMain = invert(ImmutableSet.of(), clearBuffers);
		}

		return createColorFramebuffer(stageWritesToMain, clearBuffers);
	}

	private ImmutableSet<Integer> invert(ImmutableSet<Integer> base, int[] relevant) {
		ImmutableSet.Builder<Integer> inverted = ImmutableSet.builder();

		for (int i : relevant) {
			if (!base.contains(i)) {
				inverted.add(i);
			}
		}

		return inverted.build();
	}

	private RenderFramebuffer createEmptyFramebuffer() {
		RenderFramebuffer framebuffer = new RenderFramebuffer();
		ownedFramebuffers.add(framebuffer);

		framebuffer.addDepthAttachment(currentDepthTexture);

		framebuffer.addColorAttachment(0, this.getOrCreate(0), false);
		framebuffer.disableDrawBuffers();

		return framebuffer;
	}

	public RenderFramebuffer createDHFramebuffer(ImmutableSet<Integer> stageWritesToAlt, int[] drawBuffers) {
		if (drawBuffers.length == 0) {
			return createEmptyFramebuffer();
		}

		ImmutableSet<Integer> stageWritesToMain = invert(stageWritesToAlt, drawBuffers);

		return createColorFramebuffer(stageWritesToMain, drawBuffers);
	}


	public RenderFramebuffer createMergedFramebuffer(ColorAttachmentPlan plan, boolean withDepth) {
		if (plan.targets().size() > this.maxDrawBuffers()) {
			throw new IllegalArgumentException("too many merged color attachments");
		}

		RenderFramebuffer framebuffer = new RenderFramebuffer();

		try {
			for (int i = 0; i < plan.targets().size(); i++) {
				var target = plan.targets().get(i);
				framebuffer.addColorAttachment(i, this.getOrCreate(target.index()), target.alt());
			}

			framebuffer.setDrawBuffers(IntStream.range(0, plan.targets().size()).toArray());

			if (withDepth) {
				framebuffer.addDepthAttachment(this.currentDepthTexture);
			}

			framebuffer.validateAttachments();
			this.ownedFramebuffers.add(framebuffer);

			return framebuffer;
		} catch (RuntimeException | Error exception) {
			framebuffer.destroy();

			throw exception;
		}
	}

	public RenderFramebuffer createGbufferFramebuffer(ImmutableSet<Integer> stageWritesToAlt, int[] drawBuffers) {
		if (drawBuffers.length == 0) {
			return createEmptyFramebuffer();
		}

		ImmutableSet<Integer> stageWritesToMain = invert(stageWritesToAlt, drawBuffers);

		RenderFramebuffer framebuffer = this.createColorFramebuffer(stageWritesToMain, drawBuffers);

		framebuffer.addDepthAttachment(currentDepthTexture);

		return framebuffer;
	}

	private RenderFramebuffer createFullFramebuffer(boolean clearsAlt, int[] drawBuffers) {
		if (drawBuffers.length == 0) {
			return createEmptyFramebuffer();
		}

		ImmutableSet<Integer> stageWritesToMain = ImmutableSet.of();

		if (!clearsAlt) {
			stageWritesToMain = invert(ImmutableSet.of(), drawBuffers);
		}

		return createColorFramebufferWithDepth(stageWritesToMain, drawBuffers);
	}

	public RenderFramebuffer createColorFramebufferWithDepth(ImmutableSet<Integer> stageWritesToMain, int[] drawBuffers) {
		RenderFramebuffer framebuffer = this.createColorFramebuffer(stageWritesToMain, drawBuffers);

		framebuffer.addDepthAttachment(currentDepthTexture);

		return framebuffer;
	}

	public RenderFramebuffer createColorFramebuffer(ImmutableSet<Integer> stageWritesToMain, int[] drawBuffers) {
		if (drawBuffers.length == 0) {
			throw new IllegalArgumentException("Framebuffer must have at least one color buffer");
		}

		RenderFramebuffer framebuffer = new RenderFramebuffer();
		ownedFramebuffers.add(framebuffer);

		int[] actualDrawBuffers = new int[drawBuffers.length];

		for (int i = 0; i < drawBuffers.length; i++) {
			actualDrawBuffers[i] = i;

			if (drawBuffers[i] >= getRenderTargetCount()) {

				framebuffer.destroy();
				ownedFramebuffers.remove(framebuffer);
				throw new IllegalStateException(
					"Render target with index " + drawBuffers[i] + " is not supported, only " + getRenderTargetCount() + " render targets are supported.");
			}

			RenderTarget target = this.getOrCreate(drawBuffers[i]);
			framebuffer.addColorAttachment(i, target, !stageWritesToMain.contains(drawBuffers[i]));
		}

		framebuffer.setDrawBuffers(actualDrawBuffers);

		framebuffer.validateAttachments();

		return framebuffer;
	}

	public void destroyFramebuffer(RenderFramebuffer framebuffer) {
		framebuffer.destroy();
		ownedFramebuffers.remove(framebuffer);
	}

	public int getCurrentWidth() {
		return cachedWidth;
	}

	public int getCurrentHeight() {
		return cachedHeight;
	}

	public void createIfUnsure(int index) {
		if (targets[index] == null) {
			create(index);
		}
	}
}
