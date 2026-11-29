package com.sightbuild.core;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

public class SightbuildConfig {
	private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

	public String apiKey = "";
	public String model = "claude-sonnet-4-20250514";
	public boolean includeScreenshot = true;
	public int scanRadius = 7;
	public int maxBlocks = 1024;
	public int maxTokens = 16384;

	public String resolveApiKey() {
		if (apiKey != null && !apiKey.isBlank()) {
			return apiKey.trim();
		}
		String env = System.getenv("ANTHROPIC_API_KEY");
		return env != null ? env.trim() : "";
	}

	public static SightbuildConfig load(Path path) {
		if (Files.exists(path)) {
			try {
				String json = Files.readString(path);
				SightbuildConfig loaded = GSON.fromJson(json, SightbuildConfig.class);
				if (loaded != null) {
					if (loaded.model == null || loaded.model.isBlank()) {
						loaded.model = "claude-sonnet-4-20250514";
					}
					if (loaded.scanRadius < 3 || loaded.scanRadius > 12) {
						loaded.scanRadius = 7;
					}
					if (loaded.maxBlocks < 16 || loaded.maxBlocks > 4096) {
						loaded.maxBlocks = 1024;
					}
					if (loaded.maxTokens < 1024 || loaded.maxTokens > 65536) {
						loaded.maxTokens = 16384;
					}
					return loaded;
				}
			} catch (Exception ignored) {
			}
		}
		SightbuildConfig defaults = new SightbuildConfig();
		defaults.save(path);
		return defaults;
	}

	public void save(Path path) {
		try {
			if (path.getParent() != null) {
				Files.createDirectories(path.getParent());
			}
			Files.writeString(path, GSON.toJson(this));
		} catch (IOException ignored) {
		}
	}
}
