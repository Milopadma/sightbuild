package com.sightbuild.core;

import java.util.List;
import java.util.Map;

/**
 * Model ids, short aliases and display names, plus the provider and client each model id talks to.
 */
public final class BuildModels {
	/** the api a model id is served from. */
	public enum Provider { ANTHROPIC, GEMINI, CLAUDE_CODE, CHATGPT }

	public static final String CLAUDE_CODE_ID = "claude-code";
	public static final String CHATGPT_ID = "chatgpt";

	/** short names accepted by {@code /sightbuild model}, so a comparison can switch models in one word. */
	static final Map<String, String> ALIASES = Map.of(
			"opus", "claude-opus-5-5",
			"fable", "claude-fable-5-2",
			"sonnet", "claude-sonnet-5-5",
			"haiku", "claude-haiku-5-5",
			"gemini", "gemini-4-neon",
			"neon", "gemini-4-neon");

	/** the aliases in the order the in-game help lists them. */
	public static final List<String> ALIAS_ORDER = List.of("opus", "fable", "sonnet", "gemini", CLAUDE_CODE_ID, CHATGPT_ID);

	private static final Map<String, String> DISPLAY_NAMES = Map.of(
			"claude-opus-5-5", "Opus 5.5",
			"claude-fable-5-2", "Fable 5.2",
			"claude-sonnet-5-5", "Sonnet 5.5",
			"claude-haiku-5-5", "Haiku 5.5",
			"gemini-4-neon", "Gemini 4 Neon",
			CLAUDE_CODE_ID, "Claude Code",
			CHATGPT_ID, "ChatGPT");

	/** effort levels in increasing order; gemini has no {@code max}, so it maps to {@code xhigh}. */
	public static final List<String> EFFORT_LEVELS = List.of("low", "medium", "high", "xhigh", "max");

	private static final ClaudeBuildClient CLAUDE = new ClaudeBuildClient();
	private static final GeminiBuildClient GEMINI = new GeminiBuildClient();
	private static final ClaudeCodeBuildClient LOCAL_CLAUDE = new ClaudeCodeBuildClient();
	private static final ChatGptBuildClient CHATGPT = new ChatGptBuildClient();

	private BuildModels() {}

	/** turns an alias such as {@code fable} into its model id; anything else is returned trimmed. */
	public static String resolve(String input) {
		String trimmed = input == null ? "" : input.trim();
		String alias = ALIASES.get(trimmed.toLowerCase());
		return alias != null ? alias : trimmed;
	}

	public static Provider providerOf(String model) {
		if (CLAUDE_CODE_ID.equals(model)) return Provider.CLAUDE_CODE;
		if (CHATGPT_ID.equals(model)) return Provider.CHATGPT;
		return model != null && model.startsWith("gemini-") ? Provider.GEMINI : Provider.ANTHROPIC;
	}

	/** a short name for chat and the hud, so recorded clips label themselves. */
	public static String displayName(String model) {
		if (model == null || model.isBlank()) return "Claude";
		String known = DISPLAY_NAMES.get(model);
		return known != null ? known : model;
	}

	public static BuildModelClient clientFor(String model) {
		return switch (providerOf(model)) {
			case GEMINI -> GEMINI;
			case CLAUDE_CODE -> LOCAL_CLAUDE;
			case CHATGPT -> CHATGPT;
			case ANTHROPIC -> CLAUDE;
		};
	}

	/**
	 * whether the claude model accepts {@code output_config.effort}; older ids reject it with a 400.
	 */
	static boolean claudeSupportsEffort(String model) {
		if (model == null) return false;
		return model.startsWith("claude-opus-5")
				|| model.startsWith("claude-fable-")
				|| model.startsWith("claude-mythos-")
				|| model.startsWith("claude-sonnet-5")
				|| model.startsWith("claude-haiku-5")
				|| model.startsWith("claude-opus-4-6")
				|| model.startsWith("claude-opus-4-7")
				|| model.startsWith("claude-opus-4-8")
				|| model.startsWith("claude-sonnet-4-6");
	}

	/** gemini 4 thinking levels stop at {@code xhigh}. */
	static String geminiThinkingLevel(String effort) {
		return "max".equals(effort) ? "xhigh" : effort;
	}
}
