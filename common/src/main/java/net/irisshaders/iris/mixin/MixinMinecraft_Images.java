package net.irisshaders.iris.mixin;

import com.mojang.blaze3d.platform.NativeImage;
import net.irisshaders.iris.Iris;
import net.irisshaders.iris.gui.GuiUtil;
import net.irisshaders.iris.platform.IrisPlatformHelpers;
import net.minecraft.client.Minecraft;
import net.minecraft.client.main.GameConfig;
import net.minecraft.client.renderer.texture.TextureContents;
import net.minecraft.client.renderer.texture.TextureProvider2d;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.resources.ResourceManager;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.io.IOException;
import java.io.InputStream;

/**
 * This Mixin is responsible for registering the "widgets" texture used in Iris' GUI's.
 * Normally Fabric API would do this automatically, but we don't use it here, so it must be done manually.
 */
@Mixin(Minecraft.class)
public class MixinMinecraft_Images {
	@Inject(method = "<init>", at = @At("TAIL"))
	private void iris$setupImages(GameConfig arg, CallbackInfo ci) {
		if (!IrisPlatformHelpers.getInstance().isModLoaded("fabric-resource-loader-v0")) {
			iris$registerGuiTexture("widgets.png");
			iris$registerGuiTexture("config-icon.png");
			iris$registerGuiTexture("config-icon-mono.png");
		}
	}

	private static void iris$registerGuiTexture(String filename) {
		String path = "/assets/iris/textures/gui/" + filename;
		Minecraft.getInstance().getTextureManager().registerProvider(Identifier.fromNamespaceAndPath("iris", "textures/gui/" + filename), new TextureProvider2d() {
			@Override
			public TextureContents prepareState(ResourceManager resourceManager, Identifier identifier) throws IOException {
				try (InputStream stream = Iris.class.getResourceAsStream(path)) {
					if (stream == null) {
						throw new IOException("Missing bundled Iris GUI texture: " + path);
					}
					return new TextureContents(NativeImage.read(stream), null);
				}
			}
		});
	}
}
