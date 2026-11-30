package com.sightbuild.core;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Iterator;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

/**
 * Generates build plans with Google's Gemini API (generateContent / streamGenerateContent).
 *
 * <p>It sends the same system prompt and context text as {@link ClaudeBuildClient}, so a comparison between
 * providers only varies the model.
 */
public class GeminiBuildClient implements BuildModelClient {
	private static final String API_BASE = "https://generativelanguage.googleapis.com/v1beta/models/";
	private static final Gson GSON = new Gson();
	/** gemini 4 caps a synchronous response (thinking plus visible text) at this many tokens. */
	static final int MAX_OUTPUT_TOKENS = 65536;

	private final HttpClient http = HttpClient.newBuilder()
			.connectTimeout(Duration.ofSeconds(15))
			.build();

	/** what one streamed (or plain) response produced. errorMessage is set instead of throwing. */
	public record StreamResult(
			String text,
			int thinkingChars,
			int opsDetected,
			String detectedName,
			String finishReason,
			String errorMessage,
			int eventCount
	) {}

	@Override
	public CompletableFuture<BuildPlan> generate(SightbuildConfig config, BuildContext context, String userPrompt,
			ProgressListener listener) {
		String apiKey = config.resolveGeminiApiKey();
		if (apiKey.isEmpty()) {
			return ClaudeBuildClient.fail("No Gemini API key configured. Run /sightbuild geminikey <key> or set GEMINI_API_KEY.");
		}
		ProgressListener cb = listener != null ? listener : (s, d, c, o, n) -> {};
		String label = BuildModels.displayName(config.model);
		cb.onProgress("Sending to " + label, config.model, 0, 0, null);

		boolean preferStream = !"false".equalsIgnoreCase(System.getProperty("sightbuild.stream", "true"));
		if (!preferStream) return send(config, context, userPrompt, apiKey, false, label, cb);
		return send(config, context, userPrompt, apiKey, true, label, cb)
				.orTimeout(ClaudeBuildClient.REQUEST_TIMEOUT_SECONDS, TimeUnit.SECONDS)
				.exceptionallyCompose(err -> {
					if (!ClaudeBuildClient.isStreamFailure(err)) return CompletableFuture.failedFuture(err);
					cb.onProgress("Retrying without streaming", "The live stream stalled, waiting for the full plan...", 0, 0, null);
					return send(config, context, userPrompt, apiKey, false, label, cb);
				});
	}

	private CompletableFuture<BuildPlan> send(SightbuildConfig config, BuildContext context, String userPrompt,
			String apiKey, boolean stream, String label, ProgressListener cb) {
		String model = URLEncoder.encode(config.model, StandardCharsets.UTF_8);
		URI uri = URI.create(API_BASE + model + (stream ? ":streamGenerateContent?alt=sse" : ":generateContent"));
		HttpRequest request = HttpRequest.newBuilder(uri)
				.timeout(Duration.ofSeconds(ClaudeBuildClient.REQUEST_TIMEOUT_SECONDS))
				.header("content-type", "application/json")
				.header("x-goog-api-key", apiKey)
				.POST(HttpRequest.BodyPublishers.ofString(GSON.toJson(buildRequestPayload(config, context, userPrompt))))
				.build();

		return http.sendAsync(request, HttpResponse.BodyHandlers.ofLines())
				.thenCompose(response -> {
					try (Stream<String> lines = response.body()) {
						if (response.statusCode() < 200 || response.statusCode() >= 300) {
							String errBody = lines.limit(40).reduce("", (a, b) -> a + b.trim());
							return ClaudeBuildClient.fail(label + " API HTTP " + response.statusCode() + ": "
									+ ClaudeBuildClient.truncate(apiErrorMessage(errBody).orElse(errBody), 280));
						}
						StreamResult result = parseStream(lines, label, cb);
						String problem = describeFailure(result, label, outputTokens(config));
						if (problem != null) return ClaudeBuildClient.fail(problem);
						String text = result.text().trim();
						cb.onProgress("Compiling blueprint", result.detectedName() != null ? result.detectedName() : "Parsing JSON...",
								text.length(), result.opsDetected(), result.detectedName());
						return CompletableFuture.completedFuture(BuildPlan.fromJson(text));
					}
				});
	}

	/** the chat-safe reason a finished response produced no usable plan, or null when the text can be parsed. */
	static String describeFailure(StreamResult result, String label, int maxTokens) {
		if (result.errorMessage() != null) return label + " error: " + result.errorMessage();
		String text = result.text().trim();
		if ("MAX_TOKENS".equals(result.finishReason()) && !text.endsWith("}")) {
			return label + " hit its output limit (" + maxTokens + " tokens) before finishing the JSON build. Try a smaller build or lower the effort.";
		}
		if (text.isEmpty()) {
			if (isBlockedReason(result.finishReason())) {
				return label + " declined this request (" + result.finishReason() + "). Try describing the build differently.";
			}
			return label + " returned no JSON text (finishReason=" + result.finishReason()
					+ ", thinkingChars=" + result.thinkingChars() + ", events=" + result.eventCount() + ")";
		}
		return null;
	}

	private static boolean isBlockedReason(String reason) {
		return switch (reason) {
			case "SAFETY", "RECITATION", "BLOCKLIST", "PROHIBITED_CONTENT", "SPII", "IMAGE_SAFETY", "LANGUAGE" -> true;
			default -> false;
		};
	}

	/**
	 * reads an sse stream ({@code data: {...}} lines) or a plain generateContent json body.
	 */
	static StreamResult parseStream(Stream<String> lines, String label, ProgressListener cb) {
		StringBuilder text = new StringBuilder();
		StringBuilder thinking = new StringBuilder();
		String finishReason = "unknown";
		String errorMessage = null;
		String detectedName = null;
		int opsDetected = 0;
		int events = 0;
		int unreadable = 0;
		boolean connected = false;

		Iterator<String> it = lines.iterator();
		while (it.hasNext()) {
			String line = it.next();
			if (line == null || line.isBlank() || line.startsWith(":")) continue;

			String data;
			if (events == 0 && line.trim().startsWith("{")) {
				// non-streaming generateContent returns one pretty-printed json object
				StringBuilder full = new StringBuilder(line);
				while (it.hasNext()) full.append('\n').append(it.next());
				data = full.toString();
			} else if (line.startsWith("data:")) {
				data = line.substring(5).trim();
			} else {
				continue;
			}

			Optional<JsonObject> parsed = parseObject(data);
			if (parsed.isEmpty()) {
				unreadable++;
				continue;
			}
			JsonObject evt = parsed.get();
			events++;
			if (!connected) {
				connected = true;
				cb.onProgress("Connected to " + label, "Waiting for first tokens...", 0, 0, null);
			}

			if (evt.has("error") && evt.get("error").isJsonObject()) {
				errorMessage = str(evt.getAsJsonObject("error"), "message");
				continue;
			}
			JsonObject feedback = obj(evt, "promptFeedback");
			if (feedback != null && !str(feedback, "blockReason").isEmpty()) {
				finishReason = str(feedback, "blockReason");
			}

			JsonObject candidate = firstCandidate(evt);
			if (candidate == null) continue;
			if (!str(candidate, "finishReason").isEmpty()) finishReason = str(candidate, "finishReason");
			JsonObject content = obj(candidate, "content");
			JsonArray parts = content != null && content.has("parts") && content.get("parts").isJsonArray()
					? content.getAsJsonArray("parts") : new JsonArray();

			for (JsonElement el : parts) {
				if (!el.isJsonObject()) continue;
				JsonObject part = el.getAsJsonObject();
				String chunk = str(part, "text");
				if (chunk.isEmpty()) continue;
				boolean thought = part.has("thought") && part.get("thought").isJsonPrimitive() && part.get("thought").getAsBoolean();
				if (thought) {
					thinking.append(chunk);
					cb.onProgress(label + " is thinking", ClaudeBuildClient.lastLineSnippet(thinking, 38),
							thinking.length(), opsDetected, detectedName);
				} else {
					text.append(chunk);
					String current = text.toString();
					if (detectedName == null) detectedName = ClaudeBuildClient.extractFirstName(current);
					opsDetected = ClaudeBuildClient.countMatches(ClaudeBuildClient.OP_TYPE_PATTERN, current);
					String detail = (detectedName != null ? "\"" + detectedName + "\"" : "Writing ops")
							+ (opsDetected > 0 ? " (" + opsDetected + " ops)" : "");
					cb.onProgress("Designing blueprint", detail, text.length(), opsDetected, detectedName);
				}
			}
		}

		if (errorMessage == null && events == 0 && unreadable > 0) {
			errorMessage = "the response could not be read (" + unreadable + " unreadable chunks)";
		}
		return new StreamResult(text.toString(), thinking.length(), opsDetected, detectedName, finishReason, errorMessage, events);
	}

	JsonObject buildRequestPayload(SightbuildConfig config, BuildContext context, String userPrompt) {
		JsonObject root = new JsonObject();

		JsonObject system = new JsonObject();
		system.add("parts", textParts(ClaudeBuildClient.systemPrompt()));
		root.add("systemInstruction", system);

		JsonArray parts = new JsonArray();
		if (config.includeScreenshot && context.screenshotBase64Png() != null && !context.screenshotBase64Png().isBlank()) {
			JsonObject inline = new JsonObject();
			inline.addProperty("mimeType", "image/png");
			inline.addProperty("data", context.screenshotBase64Png());
			JsonObject imagePart = new JsonObject();
			imagePart.add("inlineData", inline);
			parts.add(imagePart);
		}
		JsonObject textPart = new JsonObject();
		textPart.addProperty("text", context.toPromptText(userPrompt, config.maxBlocks));
		parts.add(textPart);

		JsonObject user = new JsonObject();
		user.addProperty("role", "user");
		user.add("parts", parts);
		JsonArray contents = new JsonArray();
		contents.add(user);
		root.add("contents", contents);

		JsonObject generation = new JsonObject();
		generation.addProperty("maxOutputTokens", outputTokens(config));
		// json mode keeps prose and code fences out of the plan
		generation.addProperty("responseMimeType", "application/json");
		JsonObject thinkingConfig = new JsonObject();
		// thought summaries drive the "is thinking" hud line; they are never part of the plan text
		thinkingConfig.addProperty("includeThoughts", true);
		String effort = config.effortLevel();
		if (!effort.isEmpty()) thinkingConfig.addProperty("thinkingLevel", BuildModels.geminiThinkingLevel(effort));
		generation.add("thinkingConfig", thinkingConfig);
		root.add("generationConfig", generation);
		return root;
	}

	static int outputTokens(SightbuildConfig config) {
		return Math.min(config.maxTokens, MAX_OUTPUT_TOKENS);
	}

	/** pulls {@code error.message} out of an http error body when it is json. */
	static Optional<String> apiErrorMessage(String body) {
		return parseObject(body)
				.map(o -> obj(o, "error"))
				.map(e -> str(e, "message"))
				.filter(m -> !m.isEmpty());
	}

	/** parses a json object without exceptions escaping: malformed input is an empty optional. */
	static Optional<JsonObject> parseObject(String data) {
		return CompletableFuture.completedFuture(data)
				.thenApply(JsonParser::parseString)
				.handle((el, err) -> err == null && el != null && el.isJsonObject()
						? Optional.of(el.getAsJsonObject()) : Optional.<JsonObject>empty())
				.join();
	}

	private static JsonArray textParts(String text) {
		JsonObject part = new JsonObject();
		part.addProperty("text", text);
		JsonArray arr = new JsonArray();
		arr.add(part);
		return arr;
	}

	private static JsonObject firstCandidate(JsonObject evt) {
		if (!evt.has("candidates") || !evt.get("candidates").isJsonArray()) return null;
		JsonArray arr = evt.getAsJsonArray("candidates");
		if (arr.isEmpty() || !arr.get(0).isJsonObject()) return null;
		return arr.get(0).getAsJsonObject();
	}

	private static JsonObject obj(JsonObject o, String key) {
		return o.has(key) && o.get(key).isJsonObject() ? o.getAsJsonObject(key) : null;
	}

	private static String str(JsonObject o, String key) {
		if (o == null || !o.has(key) || !o.get(key).isJsonPrimitive()) return "";
		return o.get(key).getAsString();
	}
}
