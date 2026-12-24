package net.irisshaders.iris.uniforms;

import net.irisshaders.iris.gl.uniform.UniformHolder;
import net.irisshaders.iris.helpers.JomlConversions;
import net.minecraft.client.Minecraft;
import org.joml.Vector3d;
import org.joml.Vector3f;
import org.joml.Vector3i;

import static net.irisshaders.iris.gl.uniform.UniformUpdateFrequency.ONCE;
import static net.irisshaders.iris.gl.uniform.UniformUpdateFrequency.PER_FRAME;

/**
 * @see <a href="https://github.com/IrisShaders/ShaderDoc/blob/master/uniforms.md#camera">Uniforms: Camera</a>
 */
public class CameraUniforms {
	private static final Minecraft client = Minecraft.getInstance();
	private static int previousCameraResetGeneration;

	private CameraUniforms() {
	}

	public static void resetPreviousCameraPositions() {
		previousCameraResetGeneration++;
	}

	public static void addCameraUniforms(UniformHolder uniforms, FrameUpdateNotifier notifier) {
		CameraPositionTracker tracker = new CameraPositionTracker(notifier);

		uniforms
			.uniform1f(ONCE, "near", () -> 0.05)
			.uniform1f(PER_FRAME, "far", CameraUniforms::getRenderDistanceInBlocks)
			.uniform1f(PER_FRAME, "iris_wynncraftDhFar", CameraUniforms::getLoadedChunksEnd)
			.uniform3d(PER_FRAME, "cameraPosition", tracker::getCurrentCameraPosition)
			.uniform1f(PER_FRAME, "eyeAltitude", tracker::getCurrentCameraPositionY)
			.uniform3d(PER_FRAME, "previousCameraPosition", tracker::getPreviousCameraPosition)
			.uniform3i(PER_FRAME, "cameraPositionInt", () -> getCameraPositionInt(getUnshiftedCameraPosition()))
			.uniform3f(PER_FRAME, "cameraPositionFract", () -> getCameraPositionFract(getUnshiftedCameraPosition()))
			.uniform3i(PER_FRAME, "previousCameraPositionInt", () -> getCameraPositionInt(tracker.getPreviousCameraPositionUnshifted()))
			.uniform3f(PER_FRAME, "previousCameraPositionFract", () -> getCameraPositionFract(tracker.getPreviousCameraPositionUnshifted()));
	}

	private static int getRenderDistanceInBlocks() {
		// TODO: Should we ask the game renderer for this?
		return client.options.getEffectiveRenderDistance() * 16;
	}

	/**
	 * far for DH programs, and where Voxy LOD terrain starts: the distance to the nearest chunk the client doesn't
	 * have. Servers can send fewer
	 * chunks than the render distance they report, and packs fade DH in just inside far, which left a ring
	 * with neither vanilla nor DH terrain. Sodium only builds a chunk once all 8 neighbours are loaded, so a
	 * missing chunk hides the 3x3 around it.
	 */
	// ponytail: scans every chunk in render distance per frame, cache per camera chunk if it shows in profiles
	public static float getLoadedChunksEnd() {
		float far = getRenderDistanceInBlocks();
		var level = client.level;
		if (level == null) return far;
		var cam = client.gameRenderer.getMainCamera().position();
		int cx = net.minecraft.util.Mth.floor(cam.x) >> 4, cz = net.minecraft.util.Mth.floor(cam.z) >> 4;
		int r = (int) Math.ceil(far / 16) + 2;
		double best = far;
		for (int x = cx - r; x <= cx + r; x++) {
			for (int z = cz - r; z <= cz + r; z++) {
				if (level.getChunkSource().hasChunk(x, z)) continue;
				double dx = Math.max(0, Math.max((x - 1) * 16 - cam.x, cam.x - (x + 2) * 16));
				double dz = Math.max(0, Math.max((z - 1) * 16 - cam.z, cam.z - (z + 2) * 16));
				best = Math.min(best, Math.sqrt(dx * dx + dz * dz));
			}
		}
		if (best < far) {
			net.irisshaders.iris.gui.option.WynncraftDebugLog.info("dh-far",
				"[WynnIris] Vanilla chunks end at {} blocks, render distance says {}", (int) best, (int) far);
		}
		return (float) best;
	}

	public static Vector3d getUnshiftedCameraPosition() {
		return JomlConversions.fromVec3(client.gameRenderer.getMainCamera().position());
	}

	public static Vector3f getCameraPositionFract(Vector3d originalPos) {
		return new Vector3f(
			(float) (originalPos.x - Math.floor(originalPos.x)),
			(float) (originalPos.y - Math.floor(originalPos.y)),
			(float) (originalPos.z - Math.floor(originalPos.z))
		);
	}

	public static Vector3i getCameraPositionInt(Vector3d originalPos) {
		return new Vector3i(
			(int) Math.floor(originalPos.x),
			(int) Math.floor(originalPos.y),
			(int) Math.floor(originalPos.z)
		);
	}

	static class CameraPositionTracker {
		/**
		 * Value range of cameraPosition. We want this to be small enough that precision is maintained when we convert
		 * from a double to a float, but big enough that shifts happen infrequently, since each shift corresponds with
		 * a noticeable change in shader animations and similar. 1000024 is the number used by Optifine for walking (however this is too much, so we choose 30000),
		 * with an extra 1024 check for if the user has teleported between camera positions.
		 */
		private static final double WALK_RANGE = 30000;
		private static final double TP_RANGE = 1000;
		private final Vector3d shift = new Vector3d();
		private Vector3d previousCameraPosition = new Vector3d();
		private Vector3d currentCameraPosition = new Vector3d();
		private Vector3d previousCameraPositionUnshifted = new Vector3d();
		private Vector3d currentCameraPositionUnshifted = new Vector3d();
		private int observedResetGeneration = previousCameraResetGeneration;

		CameraPositionTracker(FrameUpdateNotifier notifier) {
			notifier.addListener(this::update);
		}

		private static double getShift(double value, double prevValue) {
			if (Math.abs(value) > WALK_RANGE || Math.abs(value - prevValue) > TP_RANGE) {
				// Only shift by increments of WALK_RANGE - this is required for some packs (like SEUS PTGI) to work properly
				return -(value - (value % WALK_RANGE));
			} else {
				return 0.0;
			}
		}

		private void update() {
			boolean resetPrevious = observedResetGeneration != previousCameraResetGeneration;
			if (resetPrevious) {
				observedResetGeneration = previousCameraResetGeneration;
			}

			previousCameraPosition = currentCameraPosition;
			previousCameraPositionUnshifted = currentCameraPositionUnshifted;
			currentCameraPosition = getUnshiftedCameraPosition().add(shift);
			currentCameraPositionUnshifted = getUnshiftedCameraPosition();
			if (resetPrevious) {
				previousCameraPosition = new Vector3d(currentCameraPosition);
				previousCameraPositionUnshifted = new Vector3d(currentCameraPositionUnshifted);
			}

			updateShift();
		}

		/**
		 * Updates our shift values to try to keep |x| < 30000 and |z| < 30000, to maintain precision with cameraPosition.
		 * Since our actual range is 60000x60000, this means that we won't excessively move back and forth when moving
		 * around a chunk border.
		 */
		private void updateShift() {
			double dX = getShift(currentCameraPosition.x, previousCameraPosition.x);
			double dZ = getShift(currentCameraPosition.z, previousCameraPosition.z);

			if (dX != 0.0 || dZ != 0.0) {
				applyShift(dX, dZ);
			}
		}

		/**
		 * Shifts all current and future positions by the given amount. This is done in such a way that the difference
		 * between cameraPosition and previousCameraPosition remains the same, since they are completely arbitrary
		 * to the shader for the most part.
		 */
		private void applyShift(double dX, double dZ) {
			shift.x += dX;
			currentCameraPosition.x += dX;
			previousCameraPosition.x += dX;

			shift.z += dZ;
			currentCameraPosition.z += dZ;
			previousCameraPosition.z += dZ;
		}

		public Vector3d getCurrentCameraPosition() {
			return currentCameraPosition;
		}

		public Vector3d getPreviousCameraPosition() {
			return previousCameraPosition;
		}

		public Vector3d getPreviousCameraPositionUnshifted() {
			return previousCameraPositionUnshifted;
		}

		public double getCurrentCameraPositionY() {
			return currentCameraPosition.y;
		}
	}
}
