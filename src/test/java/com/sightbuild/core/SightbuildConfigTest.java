package com.sightbuild.core;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class SightbuildConfigTest {

	@Test
	void freshConfigUsesTheDefaultModel(@TempDir Path dir) {
		SightbuildConfig config = SightbuildConfig.load(dir.resolve("sightbuild.json"));
		assertEquals(SightbuildConfig.DEFAULT_MODEL, config.model);
	}

	@Test
	void retiredModelIsMigratedAndSaved(@TempDir Path dir) throws IOException {
		Path file = dir.resolve("sightbuild.json");
		Files.writeString(file, "{\"apiKey\":\"k\",\"model\":\"claude-sonnet-4-20250514\"}");

		SightbuildConfig config = SightbuildConfig.load(file);

		assertEquals(SightbuildConfig.DEFAULT_MODEL, config.model);
		assertEquals("k", config.apiKey);
		assertTrue(Files.readString(file).contains(SightbuildConfig.DEFAULT_MODEL), "migration should be written back to disk");
	}

	@Test
	void currentModelIsLeftAlone(@TempDir Path dir) throws IOException {
		Path file = dir.resolve("sightbuild.json");
		Files.writeString(file, "{\"model\":\"claude-sonnet-5-5\"}");

		assertEquals("claude-sonnet-5-5", SightbuildConfig.load(file).model);
	}
}
