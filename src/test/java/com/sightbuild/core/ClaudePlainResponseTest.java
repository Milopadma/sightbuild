package com.sightbuild.core;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class ClaudePlainResponseTest {
	@Test
	void reportsRefusalsInNonStreamedResponses() {
		var result = ClaudeBuildClient.parsePlainResponse("""
				{"stop_reason":"refusal","content":[]}
				""");
		assertEquals("refusal", result.stopReason());
		assertTrue(ClaudeBuildClient.describeFailure(result, "Claude", 1000).contains("declined"));
	}

	@Test
	void reportsTruncationAndCountsThinkingInNonStreamedResponses() {
		var result = ClaudeBuildClient.parsePlainResponse("""
				{"stop_reason":"max_tokens","content":[
				  {"type":"thinking","thinking":"abc"},
				  {"type":"text","text":"{"}
				]}
				""");
		assertEquals("max_tokens", result.stopReason());
		assertEquals(3, result.thinkingChars());
		assertTrue(ClaudeBuildClient.describeFailure(result, "Claude", 1000).contains("hit max_tokens"));
	}

	@Test
	void reportsNonStreamedApiErrors() {
		var result = ClaudeBuildClient.parsePlainResponse("""
				{"type":"error","error":{"message":"overloaded"}}
				""");
		assertTrue(ClaudeBuildClient.describeFailure(result, "Claude", 1000).contains("overloaded"));
	}
}
