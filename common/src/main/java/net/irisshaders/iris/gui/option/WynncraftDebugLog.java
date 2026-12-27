package net.irisshaders.iris.gui.option;

import net.irisshaders.iris.Iris;
import net.irisshaders.iris.pipeline.GraphicsBackend;
import org.lwjgl.opengl.GL11C;

import java.util.concurrent.ConcurrentHashMap;

/**
 * Rate-limited debug logging for WynnIris. Each unique log key can fire at most
 * once per second, preventing per-frame spam in hot render paths.
 * Everything is off unless the player turns on Debug Logging (WynnIris tab), which resets every launch.
 */
public class WynncraftDebugLog {
	private static final ConcurrentHashMap<String, Long> lastLogTimes = new ConcurrentHashMap<>();
	private static final long MIN_INTERVAL_MS = 1000;
	private static final ConcurrentHashMap<String, Long> lastSeenTimes = new ConcurrentHashMap<>();
	private static final long GONE_AFTER_MS = 3000;

	public static boolean enabled() {
		return IrisVideoSettings.wynncraftDebugLogging;
	}

	/** Check if logging is enabled AND this key hasn't been logged recently. Use before expensive arg construction. */
	public static boolean shouldLog(String key) {
		if (!enabled()) return false;
		long now = System.currentTimeMillis();
		Long last = lastLogTimes.get(key);
		return last == null || (now - last) >= MIN_INTERVAL_MS;
	}

	/**
	 * For things drawn every frame: true when a key first shows up, and again once it has been away for three
	 * seconds. Call it every time the thing is drawn; what is always there then logs once and a new effect stands out.
	 */
	public static boolean appeared(String key) {
		if (!enabled()) return false;
		long now = System.currentTimeMillis();
		Long last = lastSeenTimes.put(key, now);
		return last == null || now - last >= GONE_AFTER_MS;
	}

	/** Log at INFO level, rate-limited to once per second per unique key. */
	public static void info(String key, String message, Object... args) {
		if (!enabled()) return;
		long now = System.currentTimeMillis();
		// Atomic check-and-update to prevent double-logging under contention
		boolean[] shouldLog = {false};
		lastLogTimes.compute(key, (k, old) -> {
			if (old == null || (now - old) >= MIN_INTERVAL_MS) {
				shouldLog[0] = true;
				return now;
			}
			return old;
		});
		if (!shouldLog[0]) return;
		Iris.logger.info(message, args);
	}

	/**
	 * Drains glGetError and logs what was pending. The error came from any GL call since the previous check, so
	 * "before X" points at whatever ran ahead of X. Render thread only, and only on the OpenGL backend.
	 */
	public static void glErrors(String where) {
		if (!enabled() || !GraphicsBackend.isOpenGL()) return;
		StringBuilder errors = null;
		for (int i = 0, error; i < 8 && (error = GL11C.glGetError()) != GL11C.GL_NO_ERROR; i++) {
			if (errors == null) errors = new StringBuilder();
			else errors.append(", ");
			errors.append("0x").append(Integer.toHexString(error));
		}
		if (errors != null) info("gl-error:" + where, "[WynnIris GL] error(s) {} pending at {}", errors, where);
	}
}
