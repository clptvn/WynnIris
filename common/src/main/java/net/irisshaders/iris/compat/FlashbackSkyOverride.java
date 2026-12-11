package net.irisshaders.iris.compat;

import net.irisshaders.iris.Iris;
import net.irisshaders.iris.gui.option.IrisVideoSettings;
import net.minecraft.client.resources.language.I18n;

import java.lang.reflect.Field;
import java.lang.reflect.Method;

/**
 * Reads Flashback's "Render Sky" toggle and sky colour (Replay Visuals window). With Render Sky off, Flashback
 * swaps the vanilla sky for a flat colour (a green screen), which a shader pack's own sky would cover up. Flashback
 * is optional, so it is reached by reflection.
 */
public final class FlashbackSkyOverride {
	private static final Method GET_CURRENT;
	private static final Field REPLAY_VISUALS;
	private static final Field RENDER_SKY;
	private static final Field SKY_COLOUR;
	private static final Method IMGUI_CHECKBOX = imguiCheckbox();

	static {
		Method getCurrent = null;
		Field replayVisuals = null;
		Field renderSky = null;
		Field skyColour = null;
		try {
			getCurrent = Class.forName("com.moulberry.flashback.state.EditorStateManager").getMethod("getCurrent");
			replayVisuals = Class.forName("com.moulberry.flashback.state.EditorState").getField("replayVisuals");
			Class<?> visuals = Class.forName("com.moulberry.flashback.visuals.ReplayVisuals");
			renderSky = visuals.getField("renderSky");
			skyColour = visuals.getField("skyColour");
		} catch (ClassNotFoundException e) {
			getCurrent = null; // Flashback not installed
		} catch (ReflectiveOperationException e) {
			Iris.logger.warn("Flashback found but its sky override fields changed; the shader green screen is disabled", e);
			getCurrent = null;
		}
		GET_CURRENT = getCurrent;
		REPLAY_VISUALS = replayVisuals;
		RENDER_SKY = renderSky;
		SKY_COLOUR = skyColour;
	}

	private FlashbackSkyOverride() {
	}

	// Flashback's bundled ImGui, reached by reflection so Flashback stays optional.
	private static Method imguiCheckbox() {
		try {
			return Class.forName("imgui.moulberry90.ImGui").getMethod("checkbox", String.class, boolean.class);
		} catch (ReflectiveOperationException e) {
			return null;
		}
	}

	/** Green screen active and set to cover Wynncraft's skybox domes too. */
	public static boolean coversWynncraftSkies() {
		return IrisVideoSettings.wynncraftFlashbackCoversSkyboxes && getSkyColour() != null;
	}

	/** Drawn inside Flashback's Visuals window, under Sky Colour (MixinVisualsWindow). */
	public static void drawCoverSkyboxesCheckbox() {
		if (IMGUI_CHECKBOX == null) {
			return;
		}
		try {
			if ((boolean) IMGUI_CHECKBOX.invoke(null, I18n.get("options.iris.wynncraftFlashbackCoversSkyboxes"),
				IrisVideoSettings.wynncraftFlashbackCoversSkyboxes)) {
				IrisVideoSettings.wynncraftFlashbackCoversSkyboxes = !IrisVideoSettings.wynncraftFlashbackCoversSkyboxes;
				Iris.getIrisConfig().save();
			}
		} catch (Exception e) {
			Iris.logger.warn("Couldn't toggle Cover Wynncraft Skies", e);
		}
	}

	/** The RGB colour (0-1) to fill the sky with, or null when no Flashback replay has Render Sky turned off. */
	public static float[] getSkyColour() {
		if (GET_CURRENT == null) {
			return null;
		}
		try {
			Object editorState = GET_CURRENT.invoke(null);
			if (editorState == null) {
				return null;
			}
			Object visuals = REPLAY_VISUALS.get(editorState);
			return RENDER_SKY.getBoolean(visuals) ? null : (float[]) SKY_COLOUR.get(visuals);
		} catch (ReflectiveOperationException e) {
			return null;
		}
	}
}
