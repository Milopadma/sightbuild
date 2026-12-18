package com.sightbuild.core;

import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class CraftablesTest {
	@Test
	void strippedLogsCannotIncreaseOtherSpeciesDoorOrTrapdoorCounts() {
		Map<String, Integer> inventory = new LinkedHashMap<>();
		inventory.put("minecraft:birch_planks", 17);
		inventory.put("minecraft:stripped_oak_log", 16);

		Map<String, Integer> suggestions = Craftables.deriveSuggestions(inventory);
		assertEquals(6, suggestions.get("minecraft:birch_door"));
		assertEquals(4, suggestions.get("minecraft:birch_trapdoor"));
		assertEquals(30, suggestions.get("minecraft:oak_door"));
		assertEquals(20, suggestions.get("minecraft:oak_trapdoor"));
		assertEquals(64, suggestions.get("minecraft:oak_planks"));
		assertEquals(20, suggestions.get("minecraft:crafting_table"));
		assertTrue(suggestions.keySet().stream().noneMatch(id -> id.contains("stripped_")));
	}

	@Test
	void logsAndExistingPlanksOfTheSameSpeciesCanCompleteRecipesTogether() {
		Map<String, Integer> suggestions = Craftables.deriveSuggestions(Map.of(
				"minecraft:stripped_oak_log", 1,
				"minecraft:oak_planks", 2,
				"minecraft:spruce_planks", 1));
		assertEquals(3, suggestions.get("minecraft:oak_door"));
		assertEquals(2, suggestions.get("minecraft:oak_trapdoor"));
		assertEquals(4, suggestions.get("minecraft:oak_stairs"));
		assertFalse(suggestions.containsKey("minecraft:spruce_door"));
	}
}
