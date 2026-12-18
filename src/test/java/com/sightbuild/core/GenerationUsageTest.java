package com.sightbuild.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;

class GenerationUsageTest {
	@Test
	void codexInputAlreadyIncludesCachedTokens() {
		var usage = ChatGptBuildClient.readUsage("""
				{"type":"turn.started"}
				{"type":"turn.completed","usage":{"input_tokens":10800,"cached_input_tokens":7500,"output_tokens":420}}
				""", "gpt-6.2-sol");
		assertEquals(new GenerationUsage("gpt-6.2-sol", 10800, 420), usage);
		assertEquals("11,220 tokens (10,800 in / 420 out)", usage.describe());
	}

	@Test
	void claudeInputAddsCacheReadsAndWritesAndReportsTheResolvedModel() {
		var response = JsonParser.parseString("""
				{
				  "usage":{"input_tokens":2,"cache_read_input_tokens":649,"cache_creation_input_tokens":2389,"output_tokens":500},
				  "modelUsage":{"claude-haiku-5-5":{"canonicalModel":"claude-haiku-5-5","outputTokens":500}}
				}
				""").getAsJsonObject();
		assertEquals(new GenerationUsage("claude-haiku-5-5", 3040, 500),
				ClaudeCodeBuildClient.readUsage(response, "haiku"));
	}

	@Test
	void missingUsageDoesNotInventCounts() {
		assertNull(ChatGptBuildClient.readUsage("{\"type\":\"turn.completed\"}", "gpt-6.2-sol"));
		assertNull(ClaudeCodeBuildClient.readUsage(JsonParser.parseString("{}").getAsJsonObject(), "haiku"));
	}
}
