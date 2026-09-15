package net.irisshaders.iris.layer;

import net.irisshaders.iris.vertices.ImmediateState;

/**
 * Marks draws of the isolated Wynncraft VFX render type ("iris:wynncraft_vfx"). setup/clear run
 * around PreparedRenderType.drawFromBuffer (see MixinPreparedRenderType), so shader overrides can
 * tell VFX batches apart from ordinary translucent item quads.
 */
public final class WynncraftVfxRenderStateShard implements RenderingWrapper {
	public static final WynncraftVfxRenderStateShard INSTANCE = new WynncraftVfxRenderStateShard();

	private WynncraftVfxRenderStateShard() {
	}

	@Override
	public void setup() {
		ImmediateState.drawingWynncraftVfx = true;
	}

	@Override
	public void clear() {
		ImmediateState.drawingWynncraftVfx = false;
	}
}
