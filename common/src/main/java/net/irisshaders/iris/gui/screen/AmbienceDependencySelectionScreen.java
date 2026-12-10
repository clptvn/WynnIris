package net.irisshaders.iris.gui.screen;

import net.minecraft.client.gui.GuiPipeline;
import com.mojang.blaze3d.platform.InputConstants;
import net.irisshaders.iris.ambience.AmbienceDependency;
import net.irisshaders.iris.ambience.AmbienceDependencyCandidate;
import net.irisshaders.iris.ambience.AmbienceDependencyResolver;
import net.irisshaders.iris.gui.GuiUtil;
import net.irisshaders.iris.gui.element.IrisObjectSelectionList;
import net.irisshaders.iris.gui.element.screen.IrisButton;
import net.irisshaders.iris.uniforms.FrameUpdateNotifier;
import net.irisshaders.iris.uniforms.transforms.SmoothedFloat;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.ComponentPath;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.AbstractSelectionList;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.navigation.FocusNavigationEvent;
import net.minecraft.client.gui.navigation.ScreenRectangle;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.worldselection.CreateWorldScreen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.util.ARGB;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.function.Consumer;

public class AmbienceDependencySelectionScreen extends Screen {
	private static final Identifier MENU_LIST_BACKGROUND = Identifier.withDefaultNamespace("textures/gui/menu_background.png");
	private static final Component SUBTITLE = Component.translatable("options.iris.wynncraftAmbienceDependencySelectSubtitle").withStyle(ChatFormatting.GRAY, ChatFormatting.ITALIC);

	private final Screen parent;
	private final String localName;
	private final List<AmbienceDependencyCandidate> candidates;
	private final Consumer<AmbienceDependency> callback;
	private final FrameUpdateNotifier notifier = new FrameUpdateNotifier();
	private CandidateList candidateList;
	private Button useSelectedButton;
	private int selectedIndex;
	private float backgroundInit = 0.0f;

	public final SmoothedFloat listTransition = new SmoothedFloat(1, 1, () -> backgroundInit, notifier);
	public final SmoothedFloat buttonTransition = new SmoothedFloat(1, 1, () -> backgroundInit, notifier);

	public AmbienceDependencySelectionScreen(Screen parent, String localName, List<AmbienceDependencyCandidate> candidates, Consumer<AmbienceDependency> callback) {
		super(Component.translatable("options.iris.wynncraftAmbienceDependencySelectTitle"));
		this.parent = parent;
		this.localName = localName;
		this.candidates = candidates == null ? List.of() : candidates;
		this.callback = callback;
	}

	@Override
	protected void init() {
		super.init();
		this.clearWidgets();
		this.candidateList = new CandidateList(this.minecraft, this.width, this.height, 32, this.height - 58, 0, this.width);
		this.addRenderableWidget(candidateList);

		int bottomCenter = this.width / 2 - 50;
		this.addRenderableWidget(IrisButton.iris$builder(CommonComponents.GUI_CANCEL, button -> this.minecraft.gui.setScreen(parent), buttonTransition)
			.bounds(bottomCenter - 156, this.height - 27, 100, 20)
			.build());
		this.addRenderableWidget(IrisButton.iris$builder(Component.translatable("options.iris.wynncraftAmbienceDependencyUseLocal"), button -> finish(AmbienceDependencyResolver.localDependency(localName)), buttonTransition)
			.bounds(bottomCenter - 52, this.height - 27, 100, 20)
			.build());
		this.useSelectedButton = this.addRenderableWidget(IrisButton.iris$builder(Component.translatable("options.iris.wynncraftAmbienceDependencyUseSelected"), button -> finishSelected(), buttonTransition)
			.bounds(bottomCenter + 52, this.height - 27, 100, 20)
			.build());
		updateButtons();
	}

	@Override
	public void extractRenderState(GuiGraphicsExtractor guiGraphics) {
		int mouseX = guiGraphics.mouseX();
		int mouseY = guiGraphics.mouseY();
		float delta = guiGraphics.deltaTracker().getGameTimeDeltaPartialTick(false);
		notifier.onNewFrame();
		backgroundInit = 1.0f;
		super.extractRenderState(guiGraphics);
		drawCenteredTruncated(guiGraphics, this.title, 8, 0xFFFFFFFF);
		drawCenteredTruncated(guiGraphics, SUBTITLE, 21, 0xFFFFFFFF);
	}

	@Override
	public boolean keyPressed(KeyEvent event) {
		if (event.isEscape()) {
			this.minecraft.gui.setScreen(parent);
			return true;
		}
		return super.keyPressed(event);
	}

	private void select(int index) {
		selectedIndex = Math.max(0, Math.min(index, candidates.size() - 1));
		if (candidateList != null && !candidates.isEmpty()) {
			candidateList.select(selectedIndex);
		}
		updateButtons();
	}

	private void finishSelected() {
		if (candidates.isEmpty()) {
			return;
		}
		finish(new AmbienceDependencyResolver().dependencyFromCandidate(candidates.get(selectedIndex)));
	}

	private void finish(AmbienceDependency dependency) {
		callback.accept(dependency);
	}

	private void updateButtons() {
		if (useSelectedButton != null) {
			useSelectedButton.active = !candidates.isEmpty();
		}
	}

	private void drawCenteredTruncated(GuiGraphicsExtractor guiGraphics, Component component, int y, int color) {
		Component rendered = component;
		if (this.font.width(component) > this.width - 20) {
			rendered = Component.literal(this.font.plainSubstrByWidth(component.getString(), this.width - 32) + "...").setStyle(component.getStyle());
		}
		guiGraphics.centeredText(this.font, rendered, (int) (this.width * 0.5), y, color);
	}

	private class CandidateList extends IrisObjectSelectionList<CandidateEntry> {
		CandidateList(Minecraft client, int width, int height, int top, int bottom, int left, int right) {
			// Height, not bottom coordinate: an oversized widget rectangle was
			// extending under the Skip/Cancel/Select buttons and eating their clicks.
			super(client, width, bottom - top - 4, top + 4, bottom, left, right, 20);
			for (int i = 0; i < candidates.size(); i++) {
				addEntry(new CandidateEntry(i));
			}
		}

		@Override
		protected void extractListBackground(GuiGraphicsExtractor guiGraphics) {
			float transition = listTransition.getAsFloat();
			if (transition < 0.02f) {
				return;
			}
			guiGraphics.blit(GuiPipeline.TEXTURED,
				MENU_LIST_BACKGROUND,
				this.getX(), this.getY(), (float) this.getRight(), (float) (this.getBottom() + (int) this.scrollAmount()), this.getWidth(), this.getHeight(), 32, 32);
		}

		@Override
		protected void extractListSeparators(GuiGraphicsExtractor guiGraphics) {
			float transition = listTransition.getAsFloat();
			if (transition < 0.02f) {
				return;
			}
			int col = ARGB.colorFromFloat(transition, 1.0f, 1.0f, 1.0f);
			guiGraphics.blit(GuiPipeline.TEXTURED, CreateWorldScreen.HEADER_SEPARATOR, this.getX(), this.getY() - 2, 0.0F, 0.0F, this.getWidth(), 2, 32, 2, col);
			guiGraphics.blit(GuiPipeline.TEXTURED, CreateWorldScreen.FOOTER_SEPARATOR, this.getX(), this.getBottom(), 0.0F, 0.0F, this.getWidth(), 2, 32, 2, col);
		}

		@Override
		public int getRowWidth() {
			return Math.min(308, width - 50);
		}

		@Override
		protected void extractSelection(GuiGraphicsExtractor guiGraphics, CandidateEntry entry, int color) {
			// CandidateEntry draws the selected-row button frame itself.
		}
	}

	private class CandidateEntry extends AbstractSelectionList.Entry<CandidateEntry> {
		private final int index;
		private ScreenRectangle bounds = ScreenRectangle.empty();

		CandidateEntry(int index) {
			this.index = index;
		}

		@Override
		public ScreenRectangle getRectangle() {
			return bounds;
		}

		@Override
		public void extractContent(GuiGraphicsExtractor guiGraphics, boolean isHovered) {
			int mouseX = guiGraphics.mouseX();
			int mouseY = guiGraphics.mouseY();
			float tickDelta = guiGraphics.deltaTracker().getGameTimeDeltaPartialTick(false);
			int x = getContentX();
			int y = getContentY();
			int width = getContentWidth();
			int height = getContentHeight();
			this.bounds = new ScreenRectangle(x, y, width, height);
			boolean selected = index == selectedIndex;
			if (isHovered || selected) {
				GuiUtil.bindIrisWidgetsTexture();
				GuiUtil.drawButton(guiGraphics, x - 2, y - 2, width + 4, height + 4, isHovered, false);
			}

			Font font = Minecraft.getInstance().font;
			AmbienceDependencyCandidate candidate = candidates.get(index);
			Component title = Component.literal(candidate.displayName()).withStyle(selected ? ChatFormatting.YELLOW : ChatFormatting.WHITE);
			if (font.width(title) > width - 8) {
				title = Component.literal(font.plainSubstrByWidth(title.getString(), width - 20) + "...").setStyle(title.getStyle());
			}
			guiGraphics.centeredText(font, title, (x + width / 2) - 2, y + (height - 11) / 2, 0xFFFFFFFF);
		}

		@Override
		public boolean mouseClicked(MouseButtonEvent event, boolean repeat) {
			if (event.button() != InputConstants.MOUSE_BUTTON_LEFT) {
				return false;
			}
			select(index);
			GuiUtil.playButtonClickSound();
			return true;
		}

		@Nullable
		@Override
		public ComponentPath nextFocusPath(FocusNavigationEvent event) {
			return !isFocused() ? ComponentPath.leaf(this) : null;
		}

		public boolean isFocused() {
			return candidateList.getFocused() == this;
		}
	}
}
