package net.irisshaders.iris.shadows;

import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.blaze3d.vertex.VertexFormat;
import net.caffeinemc.mods.sodium.api.vertex.buffer.VertexBufferWriter;
import net.minecraft.client.renderer.OutlineBufferSource;
import net.minecraft.client.renderer.rendertype.RenderType;
import org.lwjgl.system.MemoryStack;

// The shadow dispatcher submits a second copy of glowing geometry. No shadow pass ever draws that batch.
final class ShadowOutlineBufferSource extends OutlineBufferSource {
	@Override
	public VertexConsumer getBuffer(RenderType type) {
		return Discard.INSTANCE;
	}

	private enum Discard implements VertexConsumer, VertexBufferWriter {
		INSTANCE;

		@Override public void push(MemoryStack stack, long ptr, int count, VertexFormat format) {}
		@Override public VertexConsumer addVertex(float x, float y, float z) { return this; }
		@Override public VertexConsumer setColor(int r, int g, int b, int a) { return this; }
		@Override public VertexConsumer setColor(int color) { return this; }
		@Override public VertexConsumer setUv(float u, float v) { return this; }
		@Override public VertexConsumer setUv1(int u, int v) { return this; }
		@Override public VertexConsumer setUv2(int u, int v) { return this; }
		@Override public VertexConsumer setNormal(float x, float y, float z) { return this; }
		@Override public VertexConsumer setLineWidth(float width) { return this; }
	}
}
