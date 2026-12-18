package com.sightbuild.core;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;

/** Sends a text-only blueprint request through the player's own Claude Code installation. */
final class ClaudeCodeBuildClient implements BuildModelClient {
	private static final List<String> CREDENTIAL_ENV = List.of(
			"ANTHROPIC_API_KEY", "ANTHROPIC_AUTH_TOKEN", "CLAUDE_CODE_OAUTH_TOKEN",
			"ANTHROPIC_BASE_URL", "ANTHROPIC_CUSTOM_HEADERS", "CLAUDE_CODE_USE_BEDROCK",
			"CLAUDE_CODE_USE_VERTEX", "CLAUDE_CODE_USE_FOUNDRY", "CLAUDECODE");

	@Override
	public CompletableFuture<BuildPlan> generate(SightbuildConfig config, BuildContext context,
			String userPrompt, ProgressListener listener) {
		ProgressListener progress = listener != null ? listener : (stage, detail, chars, ops, name) -> {};
		String effort = config.effortLevel();
		String model = config.selectedModel();
		String prompt = context.toPromptText(userPrompt, config.maxBlocks);
		int radius = Math.max(10, config.scanRadius + 3);
		int blockLimit = config.maxBlocks;
		return CompletableFuture.supplyAsync(() -> {
			Path directory = null;
			try {
				directory = Files.createTempDirectory("sightbuild-claude-");
				Path input = directory.resolve("request.txt");
				Path output = directory.resolve("response.json");
				Path system = directory.resolve("instructions.txt");
				String executable = locateCli();
				progress.onProgress("Checking Claude Code sign-in", "", 0, 0, "");
				if (LocalModelProcess.run(executable, List.of("auth", "status"), directory, null, output,
						CREDENTIAL_ENV, false, 15) != 0) {
					throw new IllegalStateException("Sign in to Claude Code with your Claude account, then retry.");
				}
				JsonObject account = readResponse(output);
				if (!"true".equals(ClaudeBuildClient.getStr(account, "loggedIn"))
						|| !"claude.ai".equals(ClaudeBuildClient.getStr(account, "authMethod"))
						|| !"firstParty".equals(ClaudeBuildClient.getStr(account, "apiProvider"))) {
					throw new IllegalStateException("Claude Code needs a Claude subscription sign-in for this mode.");
				}
				Files.writeString(system, ClaudeBuildClient.systemPrompt());
				Files.writeString(input, prompt);
				var arguments = new ArrayList<>(List.of("--print", "--safe-mode", "--strict-mcp-config",
						"--tools", "", "--disallowedTools", "*", "--disable-slash-commands",
						"--no-session-persistence", "--model", model, "--max-turns", "1",
						"--output-format", "json", "--system-prompt-file", system.toString()));
				if (!effort.isBlank()) arguments.addAll(List.of("--effort", effort));
				progress.onProgress("Waiting for Claude Code", model, 0, 0, "");
				if (LocalModelProcess.run(executable, arguments, directory, input, output,
						CREDENTIAL_ENV, false, 240) != 0) {
					throw new IllegalStateException("Claude Code could not complete the request. Check your sign-in and usage in Claude Code.");
				}
				JsonObject response = readResponse(output);
				if (!"success".equals(ClaudeBuildClient.getStr(response, "subtype"))
						|| "true".equals(ClaudeBuildClient.getStr(response, "is_error"))) {
					throw new IllegalStateException("Claude Code returned an unsuccessful response.");
				}
				String text = ClaudeBuildClient.getStr(response, "result");
				BuildPlan plan = LocalModelProcess.compilePlan(text, blockLimit, radius, "Claude Code");
				plan.usage = readUsage(response, model);
				progress.onProgress("Blueprint received", "", text.length(), plan.ops.size(), plan.name);
				return plan;
			} catch (IOException ex) {
				throw new IllegalStateException("Could not run Claude Code. Check that the local CLI is installed.");
			} finally {
				LocalModelProcess.cleanUp(directory, "request.txt", "instructions.txt", "response.json");
			}
		});
	}

	static GenerationUsage readUsage(JsonObject response, String requested) {
		if (!response.has("usage") || !response.get("usage").isJsonObject()) return null;
		JsonObject usage = response.getAsJsonObject("usage");
		if (!usage.has("input_tokens") || !usage.has("output_tokens")) return null;
		String model = requested;
		long maxOutput = -1;
		if (response.has("modelUsage") && response.get("modelUsage").isJsonObject()) {
			for (var entry : response.getAsJsonObject("modelUsage").entrySet()) {
				if (!entry.getValue().isJsonObject()) continue;
				JsonObject details = entry.getValue().getAsJsonObject();
				long output = GenerationUsage.count(details, "outputTokens");
				if (output > maxOutput) {
					String canonical = ClaudeBuildClient.getStr(details, "canonicalModel");
					model = SightbuildConfig.isModelId(canonical) ? canonical : entry.getKey();
					maxOutput = output;
				}
			}
		}
		long input = GenerationUsage.count(usage, "input_tokens")
				+ GenerationUsage.count(usage, "cache_read_input_tokens")
				+ GenerationUsage.count(usage, "cache_creation_input_tokens");
		return new GenerationUsage(model, input, GenerationUsage.count(usage, "output_tokens"));
	}

	private static String locateCli() {
		boolean windows = System.getProperty("os.name").startsWith("Windows");
		String executable = windows ? "claude.exe" : "claude";
		Path nativeInstall = Path.of(System.getProperty("user.home"), ".local", "bin", executable);
		return Files.isRegularFile(nativeInstall) ? nativeInstall.toAbsolutePath().toString() : executable;
	}

	private static JsonObject readResponse(Path path) throws IOException {
		String text = LocalModelProcess.readText(path);
		try {
			return JsonParser.parseString(text).getAsJsonObject();
		} catch (RuntimeException ex) {
			throw new IllegalStateException("Could not read the response from Claude Code.");
		}
	}
}
