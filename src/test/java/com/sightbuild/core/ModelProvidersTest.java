package com.sightbuild.core;

import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

class ModelProvidersTest {

	@Test
	void aliasesResolveToModelIdsAndProviders() {
		assertEquals("claude-opus-5-5", BuildModels.resolve("opus"));
		assertEquals("claude-fable-5-2", BuildModels.resolve(" Fable "));
		assertEquals("gemini-4-neon", BuildModels.resolve("gemini"));
		assertEquals("claude-haiku-4-5", BuildModels.resolve("claude-haiku-4-5"));

		assertEquals(BuildModels.Provider.GEMINI, BuildModels.providerOf("gemini-4-neon"));
		assertEquals(BuildModels.Provider.ANTHROPIC, BuildModels.providerOf("claude-fable-5-2"));
		assertInstanceOf(GeminiBuildClient.class, BuildModels.clientFor("gemini-4-neon"));
		assertInstanceOf(ClaudeBuildClient.class, BuildModels.clientFor("claude-opus-5-5"));

		assertEquals("Fable 5.2", BuildModels.displayName("claude-fable-5-2"));
		assertEquals("claude-haiku-4-5", BuildModels.displayName("claude-haiku-4-5"));
	}

	@Test
	void claudePayloadSendsEffortOnlyToModelsThatAcceptIt() {
		SightbuildConfig config = new SightbuildConfig();
		config.model = "claude-opus-5-5";
		config.effort = "high";
		JsonObject payload = new ClaudeBuildClient().buildRequestPayload(config, context(), "a hut", true);
		assertEquals("high", payload.getAsJsonObject("output_config").get("effort").getAsString());
		assertFalse(payload.has("thinking"), "opus 5.5 and fable 5.2 reject explicit thinking configs other than adaptive");

		config.model = "claude-haiku-4-5";
		assertFalse(new ClaudeBuildClient().buildRequestPayload(config, context(), "a hut", true).has("output_config"));

		config.model = "claude-opus-5-5";
		config.effort = "";
		assertFalse(new ClaudeBuildClient().buildRequestPayload(config, context(), "a hut", true).has("output_config"));
	}

	@Test
	void claudeRefusalBecomesAReadableError() {
		ClaudeBuildClient.StreamResult refused = new ClaudeBuildClient.StreamResult("", 0, 0, null, "refusal", null, 3);
		String message = ClaudeBuildClient.describeFailure(refused, "Fable 5.2", 64000);
		assertNotNull(message);
		assertTrue(message.startsWith("Fable 5.2 declined"));
	}

	@Test
	void geminiPayloadUsesJsonModeAndMapsEffort() {
		SightbuildConfig config = new SightbuildConfig();
		config.model = "gemini-4-neon";
		config.effort = "max";
		JsonObject gen = new GeminiBuildClient().buildRequestPayload(config, context(), "a hut").getAsJsonObject("generationConfig");

		assertEquals("application/json", gen.get("responseMimeType").getAsString());
		assertEquals("xhigh", gen.getAsJsonObject("thinkingConfig").get("thinkingLevel").getAsString());
		assertEquals(SightbuildConfig.DEFAULT_MAX_TOKENS, gen.get("maxOutputTokens").getAsInt());

		config.maxTokens = 100000;
		JsonObject capped = new GeminiBuildClient().buildRequestPayload(config, context(), "a hut").getAsJsonObject("generationConfig");
		assertEquals(GeminiBuildClient.MAX_OUTPUT_TOKENS, capped.get("maxOutputTokens").getAsInt(), "capped at gemini's synchronous limit");
	}

	@Test
	void parsesARealGemini4NeonStream() throws IOException {
		List<String> stages = new ArrayList<>();
		GeminiBuildClient.StreamResult res;
		try (InputStream in = getClass().getResourceAsStream("/fixtures/gemini-4-neon-stream.txt")) {
			assertNotNull(in, "fixture missing");
			Stream<String> lines = new String(in.readAllBytes(), StandardCharsets.UTF_8).lines();
			res = GeminiBuildClient.parseStream(lines, "Gemini 4 Neon", (stage, detail, chars, ops, name) -> stages.add(stage));
		}

		assertNull(res.errorMessage());
		assertEquals("STOP", res.finishReason());
		assertEquals("{\"name\":\"Pebble Nook\",\"ops\":[]}", res.text(), "thought parts must stay out of the plan text");
		assertTrue(res.thinkingChars() > 0);
		assertEquals("Pebble Nook", res.detectedName());
		assertTrue(stages.contains("Connected to Gemini 4 Neon"));
		assertTrue(stages.contains("Gemini 4 Neon is thinking"));
		assertNull(GeminiBuildClient.describeFailure(res, "Gemini 4 Neon", 65536));
	}

	@Test
	void geminiPlainResponseAndErrorsAreRead() {
		String plain = """
				{
				  "candidates": [{"content": {"parts": [{"text": "{\\"name\\":\\"Moss Den\\",\\"ops\\":[]}"}]}, "finishReason": "STOP"}]
				}
				""";
		GeminiBuildClient.StreamResult ok = GeminiBuildClient.parseStream(plain.lines(), "Gemini 4 Neon", (s, d, c, o, n) -> {});
		assertEquals("Moss Den", ok.detectedName());

		GeminiBuildClient.StreamResult cut = new GeminiBuildClient.StreamResult("{\"name\":\"Half", 10, 0, null, "MAX_TOKENS", null, 4);
		assertTrue(GeminiBuildClient.describeFailure(cut, "Gemini 4 Neon", 65536).contains("output limit"));

		GeminiBuildClient.StreamResult blocked = new GeminiBuildClient.StreamResult("", 0, 0, null, "SAFETY", null, 1);
		assertTrue(GeminiBuildClient.describeFailure(blocked, "Gemini 4 Neon", 65536).contains("declined"));

		assertEquals("API key not valid.",
				GeminiBuildClient.apiErrorMessage("{\"error\":{\"code\":400,\"message\":\"API key not valid.\"}}").orElse(""));
		assertTrue(GeminiBuildClient.parseObject("not json").isEmpty());
	}

	@Test
	void legacyMaxTokensDefaultIsRaised(@TempDir Path dir) throws IOException {
		Path file = dir.resolve("sightbuild.json");
		Files.writeString(file, "{\"model\":\"claude-opus-5-5\",\"maxTokens\":16384}");
		SightbuildConfig config = SightbuildConfig.load(file);
		assertEquals(SightbuildConfig.DEFAULT_MAX_TOKENS, config.maxTokens);
		assertEquals("high", config.effortLevel());
		assertTrue(Files.readString(file).contains("\"maxTokens\": " + SightbuildConfig.DEFAULT_MAX_TOKENS));
	}

	private static BuildContext context() {
		int size = 3;
		int[][] heights = new int[size][size];
		int[][] depth = new int[size][size];
		String[][] surface = new String[size][size];
		for (String[] row : surface) java.util.Arrays.fill(row, "minecraft:grass_block");
		return new BuildContext(0, 64, 0, 0, 0, 2, "NORTH", "minecraft:meadow", "minecraft:overworld", 1,
				heights, surface, depth, List.of(), Map.of("minecraft:cobblestone", 64), Map.of(), null);
	}
}
