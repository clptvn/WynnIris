package net.irisshaders.iris.helpers;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.RenderSystem;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.TextureProvider;
import net.minecraft.client.renderer.texture.TextureResources;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.resources.ResourceManager;

import java.nio.file.Path;
import java.util.function.Supplier;

/**
 * A texture filled from a {@link NativeImage} that can be re-uploaded after the image is edited. Stands in for
 * Minecraft's DynamicTexture, which 26.4 removed. Owns the image until {@link #release()}.
 */
public final class WynnDynamicTexture {
	private final Identifier id;
	private final Supplier<String> label;
	private final NativeImage image;
	private TextureResources current;

	private WynnDynamicTexture(Identifier id, Supplier<String> label, NativeImage image) {
		this.id = id;
		this.label = label;
		this.image = image;
	}

	/** Registers {@code image} as the texture {@code id}. The GPU texture is created on first use. */
	public static WynnDynamicTexture register(Identifier id, Supplier<String> label, NativeImage image) {
		WynnDynamicTexture texture = new WynnDynamicTexture(id, label, image);
		Minecraft.getInstance().getTextureManager().registerProvider(id, texture.new Provider());
		return texture;
	}

	public NativeImage getPixels() {
		return this.image;
	}

	/** Copies the image to the GPU again after it was edited. */
	public void upload() {
		if (this.current != null) {
			this.image.writeToGpuTexture(RenderSystem.getDevice().createCommandEncoder(), this.current.texture());
		}
	}

	/** Unregisters the texture and frees the image. */
	public void release() {
		Minecraft.getInstance().getTextureManager().release(this.id);
		this.image.close();
	}

	private record Prepared() implements TextureProvider.IntermediaryResources {
		@Override
		public void close() {
		}
	}

	private final class Provider implements TextureProvider<Prepared, TextureResources> {
		@Override
		public Prepared prepareState(ResourceManager resourceManager, Identifier identifier) {
			return new Prepared();
		}

		@Override
		public Prepared missingState() {
			return new Prepared();
		}

		@Override
		public TextureResources createTexture(Prepared resources, Identifier identifier) {
			// A reload can create the texture again, so always build a fresh one from the image.
			current = TextureResources.from2dImage(label, image);
			return current;
		}

		@Override
		public void dumpContents(Identifier identifier, Path path, TextureResources handle) {
			handle.dumpContents(identifier, path);
		}

		@Override
		public void releaseTexture(TextureResources handle) {
			if (handle == current) {
				current = null;
			}
			handle.close();
		}
	}
}
