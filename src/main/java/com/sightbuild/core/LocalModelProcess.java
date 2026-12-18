package com.sightbuild.core;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

final class LocalModelProcess {
	private LocalModelProcess() {}

	static int run(String executable, List<String> args, Path directory, Path input, Path output,
			List<String> ignoredEnvironment, boolean captureErrors, long timeoutSeconds) throws IOException {
		List<String> command = new ArrayList<>();
		command.add(executable);
		command.addAll(args);
		ProcessBuilder builder = new ProcessBuilder(command).directory(directory.toFile())
				.redirectOutput(output.toFile());
		if (captureErrors) builder.redirectErrorStream(true);
		else builder.redirectError(ProcessBuilder.Redirect.DISCARD);
		ignoredEnvironment.forEach(builder.environment()::remove);
		if (input != null) builder.redirectInput(input.toFile());
		Process process = builder.start();
		try {
			if (input == null) process.getOutputStream().close();
			if (!process.waitFor(timeoutSeconds, TimeUnit.SECONDS)) {
				throw new IllegalStateException("The local provider timed out. Try a smaller request.");
			}
			return process.exitValue();
		} catch (InterruptedException ex) {
			Thread.currentThread().interrupt();
			throw new IllegalStateException("The local provider request was interrupted.");
		} finally {
			if (process.isAlive()) process.destroyForcibly();
		}
	}

	static String readText(Path path) throws IOException {
		if (Files.size(path) > 1024 * 1024) {
			throw new IllegalStateException("The local provider returned too much output.");
		}
		return Files.readString(path);
	}

	static BuildPlan compilePlan(String text, int blockLimit, int radius, String label) {
		try {
			BuildPlan plan = BuildPlan.fromJson(text);
			if (!plan.compile(blockLimit, radius).blocks().isEmpty()) return plan;
		} catch (RuntimeException ignored) {
			// Do not display raw model responses or prompt content in errors.
		}
		throw new IllegalStateException(label + " did not return a usable blueprint. Try a simpler prompt.");
	}

	static void cleanUp(Path directory, String... names) {
		if (directory == null) return;
		for (String name : names) {
			try {
				Files.deleteIfExists(directory.resolve(name));
			} catch (IOException ignored) {
				// The game can keep running if a temporary file is locked.
			}
		}
		try {
			Files.deleteIfExists(directory);
		} catch (IOException ignored) {
			// Only the files the caller created are removed.
		}
	}
}
