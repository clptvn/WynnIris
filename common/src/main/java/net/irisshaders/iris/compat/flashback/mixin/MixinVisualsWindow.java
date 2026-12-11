package net.irisshaders.iris.compat.flashback.mixin;

import net.irisshaders.iris.compat.FlashbackSkyOverride;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Adds our "Cover Wynncraft Skies" checkbox under Flashback's Sky Colour picker (shown while Render Sky is off). */
@Pseudo
@Mixin(targets = "com.moulberry.flashback.editor.ui.windows.VisualsWindow", remap = false)
public class MixinVisualsWindow {
	@Inject(method = "render", at = @At(value = "INVOKE", target = "Limgui/moulberry90/ImGui;textUnformatted(Ljava/lang/String;)V",
		ordinal = 0, shift = At.Shift.AFTER), require = 0)
	private static void iris$coverWynncraftSkiesCheckbox(CallbackInfo ci) {
		FlashbackSkyOverride.drawCoverSkyboxesCheckbox();
	}
}
