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
		for (Map.Entry<String, Integer> entry : inventory.entrySet()) {
			String id = entry.getKey();
			int count = entry.getValue();
			if (id.startsWith("minecraft:") && id.endsWith("_log")) {
				String wood = id.substring("minecraft:".length(), id.length() - "_log".length());
				if (wood.startsWith("stripped_")) {
					wood = wood.substring("stripped_".length());
				}
				int planks = count * 4;
				craftable.merge("minecraft:" + wood + "_planks", planks, Integer::sum);
				craftable.merge("minecraft:" + wood + "_slab", planks * 2, Integer::sum);
				craftable.merge("minecraft:" + wood + "_stairs", (planks / 6) * 4, Integer::sum);
				craftable.merge("minecraft:" + wood + "_fence", (planks / 5) * 3, Integer::sum);
			} else if (id.startsWith("minecraft:") && id.endsWith("_planks")) {
				String wood = id.substring("minecraft:".length(), id.length() - "_planks".length());
				craftable.merge("minecraft:" + wood + "_slab", count * 2, Integer::sum);
				craftable.merge("minecraft:" + wood + "_stairs", (count / 6) * 4, Integer::sum);
				craftable.merge("minecraft:" + wood + "_fence", (count / 5) * 3, Integer::sum);
			} else if (id.equals("minecraft:cobblestone")) {
				craftable.merge("minecraft:cobblestone_slab", count * 2, Integer::sum);
				craftable.merge("minecraft:cobblestone_stairs", count, Integer::sum);
				craftable.merge("minecraft:cobblestone_wall", count, Integer::sum);
			} else if (id.equals("minecraft:stone")) {
				craftable.merge("minecraft:stone_bricks", count, Integer::sum);
				craftable.merge("minecraft:stone_brick_stairs", count, Integer::sum);
				craftable.merge("minecraft:stone_brick_slab", count * 2, Integer::sum);
			}
		}
		// starter essentials and fittings, counted as items (a door item fills two blocks)
		int planks = 0, cobble = 0;
		String plankWood = null;
		for (Map.Entry<String, Integer> entry : inventory.entrySet()) {
			String id = entry.getKey();
			if (id.startsWith("minecraft:") && id.endsWith("_planks")) {
				planks += entry.getValue();
				if (plankWood == null) plankWood = id.substring("minecraft:".length(), id.length() - "_planks".length());
			} else if (id.startsWith("minecraft:") && id.endsWith("_log")) {
				planks += entry.getValue() * 4;
				if (plankWood == null) {
					String wood = id.substring("minecraft:".length(), id.length() - "_log".length());
					plankWood = wood.startsWith("stripped_") ? wood.substring("stripped_".length()) : wood;
				}
			} else if (id.equals("minecraft:cobblestone")) {
				cobble += entry.getValue();
			}
		}
		if (planks > 0) {
			craftable.merge("minecraft:crafting_table", planks / 4, Integer::sum);
			craftable.merge("minecraft:chest", planks / 8, Integer::sum);
			craftable.merge("minecraft:ladder", (planks * 2 / 7) * 3, Integer::sum);
			if (plankWood != null) {
				craftable.merge("minecraft:" + plankWood + "_door", (planks / 6) * 3, Integer::sum);
				craftable.merge("minecraft:" + plankWood + "_trapdoor", (planks / 6) * 2, Integer::sum);
			}
		}
		if (cobble > 0) {
			craftable.merge("minecraft:furnace", cobble / 8, Integer::sum);
		}
		craftable.entrySet().removeIf(e -> e.getValue() <= 0 || inventory.containsKey(e.getKey()));
		return craftable;
	}
}
