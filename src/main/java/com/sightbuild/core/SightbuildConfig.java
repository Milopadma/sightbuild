package com.sightbuild.core;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;

public class SightbuildConfig {
	private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

	/** the model the system prompt and eval harness were tuned on. */
	public static final String DEFAULT_MODEL = "claude-opus-5-5";

	/** model ids anthropic has retired; configs still pointing at one are moved to {@link #DEFAULT_MODEL}. */
	static final Set<String> RETIRED_MODELS = Set.of(
			"claude-sonnet-4-20250514",
			"claude-opus-4-20250514",
			"claude-opus-4-1-20250805",
			"claude-3-7-sonnet-20250219",
			"claude-3-5-sonnet-20241022",
			"claude-3-5-sonnet-20240620",
			"claude-3-5-haiku-20241022",
			"claude-3-opus-20240229",
			"claude-3-sonnet-20240229",
			"claude-3-haiku-20240307");

	public String apiKey = "";
	public String model = DEFAULT_MODEL;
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
					boolean migrated = loaded.migrateModel();
					if (loaded.scanRadius < 3 || loaded.scanRadius > 12) {
						loaded.scanRadius = 7;
					}
					if (loaded.maxBlocks < 16 || loaded.maxBlocks > 4096) {
						loaded.maxBlocks = 1024;
					}
					if (loaded.maxTokens < 1024 || loaded.maxTokens > 65536) {
						loaded.maxTokens = 16384;
					}
					// persist the migration so the in-game status and the file agree
					if (migrated) loaded.save(path);
					return loaded;
				}
			} catch (Exception ignored) {
			}
		}
		SightbuildConfig defaults = new SightbuildConfig();
		defaults.save(path);
		return defaults;
	}

	/**
	 * replaces a missing or retired model id with {@link #DEFAULT_MODEL}.
	 *
	 * @return true when the model was changed and the config should be saved
	 */
	public boolean migrateModel() {
		boolean missing = model == null || model.isBlank();
		if (!missing && !RETIRED_MODELS.contains(model.trim())) return false;
		model = DEFAULT_MODEL;
		return true;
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
