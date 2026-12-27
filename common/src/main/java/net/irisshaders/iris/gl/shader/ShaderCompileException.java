package net.irisshaders.iris.gl.shader;

import net.irisshaders.iris.Iris;

public class ShaderCompileException extends RuntimeException {
	private final String filename;
	private final String error;

	public ShaderCompileException(String filename, String error) {
		super(filename + ": " + error);

		this.filename = filename;
		this.error = error;
	}

	public ShaderCompileException(String filename, Exception error) {
		super(error);

		this.filename = filename;
		this.error = error.getMessage();
	}

	@Override
	public String getMessage() {
		return filename + ": " + super.getMessage();
	}

	public String getError() {
		return error;
	}

	public String getFilename() {
		return filename;
	}

	/**
	 * Logs a failed compile with the compiler's message and the source lines around the first line it names, so
	 * a log from a player or pack author shows what the compiler saw (the source is the patched one, not the pack's file).
	 */
	public static void logFailure(String name, String log, String source) {
		Iris.logger.error("=== SHADER COMPILATION FAILED: {} ===", name);
		Iris.logger.error("Error log: {}", log);
		if (source == null) return;
		String[] lines = source.split("\n");
		// The first positive number in the message is the line: "name:LINE: error" (shaderc), "ERROR: 0:LINE:" (GL).
		int errorLine = -1;
		for (String part : log.split("[:\\s]+")) {
			try {
				errorLine = Integer.parseInt(part);
				if (errorLine > 0) break;
			} catch (NumberFormatException ignored) {
			}
		}
		if (errorLine <= 0 || errorLine > lines.length) return;
		int start = Math.max(0, errorLine - 5);
		int end = Math.min(lines.length, errorLine + 5);
		StringBuilder context = new StringBuilder("Source context (lines ").append(start + 1).append("-").append(end).append("):\n");
		for (int i = start; i < end; i++) {
			context.append(i == errorLine - 1 ? ">>> " : "    ").append(i + 1).append(": ").append(lines[i]).append("\n");
		}
		Iris.logger.error(context.toString());
	}
}
