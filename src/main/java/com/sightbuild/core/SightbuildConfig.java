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

	/** thinking counts against the output cap on both providers, so plans need far more than the visible json. */
	public static final int DEFAULT_MAX_TOKENS = 64000;
	/** the default before v0.2.0; configs still holding it are moved to {@link #DEFAULT_MAX_TOKENS}. */
	static final int LEGACY_MAX_TOKENS = 16384;
	public static final String DEFAULT_EFFORT = "high";

	public String apiKey = "";
	public String geminiApiKey = "";
	public String codexExecutable = "";
	public String chatGptModel = "gpt-6.3-astra";
	public String claudeCodeModel = "sonnet";
	public String model = DEFAULT_MODEL;
	/** one of low, medium, high, xhigh, max; blank leaves it to the model's own default. */
	public String effort = DEFAULT_EFFORT;
	public boolean includeScreenshot = true;
	public int scanRadius = 7;
	public int maxBlocks = 1024;
	public int maxTokens = DEFAULT_MAX_TOKENS;

	public String resolveApiKey() {
		return firstNonBlank(apiKey, System.getenv("ANTHROPIC_API_KEY"));
	}

	public String resolveGeminiApiKey() {
		return firstNonBlank(geminiApiKey, System.getenv("GEMINI_API_KEY"));
	}

	/** the key for whichever provider serves the configured model. */
	public String resolveKeyForModel() {
		return BuildModels.providerOf(model) == BuildModels.Provider.GEMINI ? resolveGeminiApiKey() : resolveApiKey();
	}

	public boolean needsApiKey() {
		return switch (BuildModels.providerOf(model)) {
			case CLAUDE_CODE, CHATGPT -> false;
			case ANTHROPIC, GEMINI -> true;
		};
	}

	public String selectedModel() {
		return switch (BuildModels.providerOf(model)) {
			case CHATGPT -> modelOrDefault(chatGptModel, "gpt-6.3-astra");
			case CLAUDE_CODE -> modelOrDefault(claudeCodeModel, "sonnet");
			case ANTHROPIC, GEMINI -> model;
		};
	}

	private static String modelOrDefault(String value, String fallback) {
		return isModelId(value) ? value : fallback;
	}

	public static boolean isModelId(String value) {
		return value != null && value.matches("[a-zA-Z0-9][a-zA-Z0-9._-]{0,99}");
	}

	/** the configured effort when it is a known level, otherwise blank (send nothing). */
	public String effortLevel() {
		String e = effort == null ? "" : effort.trim().toLowerCase();
		return BuildModels.EFFORT_LEVELS.contains(e) ? e : "";
	}

	private static String firstNonBlank(String configured, String env) {
		if (configured != null && !configured.isBlank()) return configured.trim();
		return env != null ? env.trim() : "";
	}

	public static SightbuildConfig load(Path path) {
		if (Files.exists(path)) {
			try {
				String json = Files.readString(path);
				SightbuildConfig loaded = GSON.fromJson(json, SightbuildConfig.class);
				if (loaded != null) {
					// persist the migration so the in-game status and the file agree
					if (loaded.normalize()) loaded.save(path);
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
	 * clamps out-of-range values and migrates settings older releases wrote, in memory.
	 *
	 * @return true when a migration changed a value that should be written back to disk
	 */
	public boolean normalize() {
		boolean migrated = migrateModel();
		if (scanRadius < 3 || scanRadius > 12) scanRadius = 7;
		if (maxBlocks < 16 || maxBlocks > 4096) maxBlocks = 1024;
		if (maxTokens == LEGACY_MAX_TOKENS || maxTokens < 1024 || maxTokens > 128000) {
			migrated |= maxTokens != DEFAULT_MAX_TOKENS;
			maxTokens = DEFAULT_MAX_TOKENS;
		}
		// gson keeps field defaults for missing keys, so these only catch an explicit null in the file
		if (effort == null) effort = DEFAULT_EFFORT;
		if (geminiApiKey == null) geminiApiKey = "";
		return migrated;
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
