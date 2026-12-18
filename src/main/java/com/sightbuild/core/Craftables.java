package com.sightbuild.core;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * shared survival crafting helpers used by the in-game scanner and the offline eval harness.
 */
public final class Craftables {
	private Craftables() {}

	/**
	 * derives blocks the player can easily craft from raw inventory blocks (logs, planks, cobblestone, stone),
	 * plus starter essentials (crafting table, chest, furnace, door, trapdoor, ladder).
	 * counts are upper bounds that each assume the whole stack is converted.
	 */
	public static Map<String, Integer> deriveSuggestions(Map<String, Integer> inventory) {
		Map<String, Integer> craftable = new LinkedHashMap<>();
		Map<String, Integer> planksByWood = new LinkedHashMap<>();
		int cobble = 0;
		for (Map.Entry<String, Integer> entry : inventory.entrySet()) {
			String id = entry.getKey();
			int count = entry.getValue();
			if (id.startsWith("minecraft:") && id.endsWith("_log")) {
				String wood = id.substring("minecraft:".length(), id.length() - "_log".length());
				if (wood.startsWith("stripped_")) {
					wood = wood.substring("stripped_".length());
				}
				int planks = count * 4;
				planksByWood.merge(wood, planks, Integer::sum);
				craftable.merge("minecraft:" + wood + "_planks", planks, Integer::sum);
			} else if (id.startsWith("minecraft:") && id.endsWith("_planks")) {
				String wood = id.substring("minecraft:".length(), id.length() - "_planks".length());
				planksByWood.merge(wood, count, Integer::sum);
			} else if (id.equals("minecraft:cobblestone")) {
				cobble += count;
				craftable.merge("minecraft:cobblestone_slab", count * 2, Integer::sum);
				craftable.merge("minecraft:cobblestone_stairs", count, Integer::sum);
				craftable.merge("minecraft:cobblestone_wall", count, Integer::sum);
			} else if (id.equals("minecraft:stone")) {
				craftable.merge("minecraft:stone_bricks", count, Integer::sum);
				craftable.merge("minecraft:stone_brick_stairs", count, Integer::sum);
				craftable.merge("minecraft:stone_brick_slab", count * 2, Integer::sum);
			}
		}
		// Species-specific recipes must use the matching planks, including planks produced from logs.
		int totalPlanks = 0;
		for (Map.Entry<String, Integer> entry : planksByWood.entrySet()) {
			String woodId = "minecraft:" + entry.getKey();
			int planks = entry.getValue();
			totalPlanks += planks;
			craftable.put(woodId + "_slab", (planks / 3) * 6);
			craftable.put(woodId + "_stairs", (planks / 6) * 4);
			craftable.put(woodId + "_fence", (planks / 5) * 3);
			craftable.put(woodId + "_door", (planks / 6) * 3);
			craftable.put(woodId + "_trapdoor", (planks / 6) * 2);
		}
		// These recipes can consume different wood species.
		if (totalPlanks > 0) {
			craftable.put("minecraft:crafting_table", totalPlanks / 4);
			craftable.put("minecraft:chest", totalPlanks / 8);
			craftable.put("minecraft:ladder", (totalPlanks * 2 / 7) * 3);
		}
		if (cobble > 0) {
			craftable.merge("minecraft:furnace", cobble / 8, Integer::sum);
		}
		craftable.entrySet().removeIf(e -> e.getValue() <= 0 || inventory.containsKey(e.getKey()));
		return craftable;
	}
}
