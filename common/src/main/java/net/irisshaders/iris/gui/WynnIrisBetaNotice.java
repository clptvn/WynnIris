package net.irisshaders.iris.gui;

import net.irisshaders.iris.Iris;
import net.minecraft.ChatFormatting;
import net.irisshaders.iris.platform.IrisPlatformHelpers;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.ImageWidget;
import net.minecraft.client.gui.screens.ConfirmLinkScreen;
import net.minecraft.client.gui.screens.ConfirmScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Beta warning shown once per version on the title screen. Delete this class, its call in MixinTitleScreen and
 * textures/gui/wynniris-logo-128.png for a non-beta release.
 */
public final class WynnIrisBetaNotice {
	private static final String VERSION = "1.3.0";
	private static final URI DISCORD = URI.create("https://discord.gg/e73PtSkTyT");
	// iris-logo.png scaled down: the GUI samples nearest, so drawing the 512px original this small looks jagged.
	private static final Identifier LOGO = Identifier.fromNamespaceAndPath("iris", "textures/gui/wynniris-logo-128.png");
	private static final int LOGO_SIZE = 64;

	private WynnIrisBetaNotice() {
	}

	public static void showOnce(Screen titleScreen) {
		Path seen = IrisPlatformHelpers.getInstance().getConfigDir().resolve("wynniris-beta-notice.txt");
		try {
			if (Files.exists(seen) && Files.readString(seen).trim().equals(VERSION)) return;
			Files.writeString(seen, VERSION);
		} catch (IOException e) {
			Iris.logger.warn("[WynnIris] Couldn't read or write {}", seen, e);
		}

		Minecraft mc = Minecraft.getInstance();
		Screen notice = new ConfirmScreen(discord -> {
			if (discord) ConfirmLinkScreen.confirmLinkNow(titleScreen, DISCORD);
			else mc.gui.setScreen(titleScreen);
		},
			Component.literal("WynnIris " + VERSION + " Beta").withStyle(ChatFormatting.BOLD, ChatFormatting.UNDERLINE),
			Component.literal("This is a beta version of WynnIris, so expect some bugs. So far it has only been tested on a computer with an NVIDIA graphics card.\n\nIf you run into any problems, please report them in the WynnIris Discord!"),
			Component.literal("Join the Discord"),
			Component.literal("OK")) {
			@Override
			protected void init() {
				layout.defaultCellSetting().alignHorizontallyCenter();
				layout.addChild(ImageWidget.texture(LOGO_SIZE, LOGO_SIZE, LOGO, LOGO_SIZE, LOGO_SIZE));
				super.init();
			}
		};
		// Queued: opening a screen from inside TitleScreen.init would nest setScreen calls.
		mc.schedule(() -> mc.gui.setScreen(notice));
	}
}
