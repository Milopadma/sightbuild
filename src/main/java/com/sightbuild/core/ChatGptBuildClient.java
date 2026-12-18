package com.sightbuild.core;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import com.google.gson.JsonParser;

/** Uses the player's ChatGPT sign-in through the locally installed Codex CLI. */
final class ChatGptBuildClient implements BuildModelClient {
	private static final List<String> CREDENTIAL_ENV = List.of(
			"OPENAI_API_KEY", "CODEX_API_KEY", "OPENAI_BASE_URL");

	@Override
	public CompletableFuture<BuildPlan> generate(SightbuildConfig config, BuildContext context,
			String userPrompt, ProgressListener listener) {
		ProgressListener progress = listener != null ? listener : (stage, detail, chars, ops, name) -> {};
		String effort = config.effortLevel();
		String configuredExecutable = config.codexExecutable;
		String model = config.selectedModel();
		int blockLimit = config.maxBlocks;
		int radius = Math.max(10, config.scanRadius + 3);
		String prompt = ClaudeBuildClient.systemPrompt()
				+ "\nReturn only the blueprint JSON. Use the context below and do not call tools.\n\n"
				+ context.toPromptText(userPrompt, blockLimit);
		return CompletableFuture.supplyAsync(() -> {
			Path directory = null;
			try {
				directory = Files.createTempDirectory("sightbuild-chatgpt-");
				Path input = directory.resolve("request.txt");
				Path status = directory.resolve("status.txt");
				Path response = directory.resolve("blueprint.json");
				String executable = locateCli(configuredExecutable);
				progress.onProgress("Checking ChatGPT sign-in", "", 0, 0, "");
				if (LocalModelProcess.run(executable, List.of("login", "status"), directory, null, status,
						CREDENTIAL_ENV, true, 15) != 0
						|| !LocalModelProcess.readText(status).contains("Logged in using ChatGPT")) {
					throw new IllegalStateException("Sign in to Codex with your ChatGPT account, then retry.");
				}
				Files.writeString(input, prompt);
				var arguments = new ArrayList<>(List.of("exec", "--cd", directory.toString(),
						"--skip-git-repo-check", "--ephemeral", "--ignore-user-config", "--sandbox", "read-only",
						"--disable", "shell_tool", "--disable", "unified_exec", "--disable", "shell_snapshot",
						"--disable", "apps", "--disable", "multi_agent", "--disable", "hooks",
						"-c", "web_search=\"disabled\"", "-c", "approval_policy=\"never\"",
						"-c", "forced_login_method=\"chatgpt\"", "--color", "never",
						"--model", model, "--json", "--output-last-message", response.toString()));
				if (!effort.isBlank()) {
					String reasoning = "max".equals(effort) ? "xhigh" : effort;
					arguments.addAll(List.of("-c", "model_reasoning_effort=\"" + reasoning + "\""));
				}
				arguments.add("-");
				progress.onProgress("Waiting for ChatGPT", model, 0, 0, "");
				if (LocalModelProcess.run(executable, arguments, directory, input, status,
						CREDENTIAL_ENV, false, 240) != 0 || !Files.isRegularFile(response)) {
					throw new IllegalStateException("Codex could not complete the request. Check your ChatGPT sign-in and usage in Codex.");
				}
				String text = LocalModelProcess.readText(response);
				BuildPlan plan = LocalModelProcess.compilePlan(text, blockLimit, radius, "ChatGPT");
				plan.usage = readUsage(LocalModelProcess.readText(status), model);
				progress.onProgress("Blueprint received", "", text.length(), plan.ops.size(), plan.name);
				return plan;
			} catch (IOException ex) {
				throw new IllegalStateException("Could not run Codex. Check the local CLI installation or codexExecutable in sightbuild.json.");
			} finally {
				LocalModelProcess.cleanUp(directory, "request.txt", "status.txt", "blueprint.json");
			}
		});
	}

	static GenerationUsage readUsage(String events, String model) {
		for (String line : events.lines().toList().reversed()) {
			try {
				var event = JsonParser.parseString(line).getAsJsonObject();
				if (!"turn.completed".equals(ClaudeBuildClient.getStr(event, "type"))
						|| !event.has("usage") || !event.get("usage").isJsonObject()) continue;
				var usage = event.getAsJsonObject("usage");
				if (!usage.has("input_tokens") || !usage.has("output_tokens")) return null;
				return new GenerationUsage(model, GenerationUsage.count(usage, "input_tokens"),
						GenerationUsage.count(usage, "output_tokens"));
			} catch (RuntimeException ignored) {
				// Skip unrelated CLI diagnostics and preserve the usable blueprint.
			}
		}
		return null;
	}

	private static String locateCli(String configured) {
		if (configured == null || configured.isBlank()) {
			return System.getProperty("os.name").startsWith("Windows") ? "codex.exe" : "codex";
		}
		Path executable = Path.of(configured);
		if (!executable.isAbsolute() || !Files.isRegularFile(executable)) {
			throw new IllegalStateException("Set codexExecutable in sightbuild.json to the absolute path of the Codex CLI.");
		}
		return executable.toString();
	}
}
