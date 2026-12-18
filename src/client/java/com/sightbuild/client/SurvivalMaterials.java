package com.sightbuild.client;

import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/** Building blocks with predictable, single-item placement and no container or falling behavior. */
final class SurvivalMaterials {
	private static final Set<String> STONE = Set.of(
			"stone", "smooth_stone", "cobblestone", "mossy_cobblestone", "stone_bricks",
			"mossy_stone_bricks", "cracked_stone_bricks", "chiseled_stone_bricks", "bricks",
			"mud_bricks", "sandstone", "smooth_sandstone", "cut_sandstone", "red_sandstone",
			"smooth_red_sandstone", "cut_red_sandstone", "deepslate_bricks", "deepslate_tiles",
			"cobbled_deepslate", "polished_deepslate", "tuff", "polished_tuff", "tuff_bricks",
			"andesite", "polished_andesite", "diorite", "polished_diorite", "granite", "polished_granite",
			"obsidian", "quartz_block", "smooth_quartz", "calcite", "prismarine", "prismarine_bricks",
			"dark_prismarine", "blackstone", "polished_blackstone", "polished_blackstone_bricks",
			"nether_bricks", "red_nether_bricks", "end_stone", "end_stone_bricks", "purpur_block",
			"glass", "tinted_glass", "terracotta", "dirt", "coarse_dirt", "moss_block",
			"glowstone", "sea_lantern", "shroomlight");

	static boolean supported(Block block) {
		var id = BuiltInRegistries.BLOCK.getKey(block);
		if (!"minecraft".equals(id.getNamespace())) return false;
		String path = id.getPath();
		return STONE.contains(path) || path.matches(
				"[a-z_]+_(planks|log|wood|stem|hyphae|wool|concrete|terracotta|stained_glass)");
	}

	static boolean supported(BlockState state) {
		return supported(state.getBlock()) && state.equals(state.getBlock().defaultBlockState());
	}

	static boolean matches(ItemStack stack, Block block) {
		return !stack.isEmpty() && stack.getItem() instanceof BlockItem item
				&& item.getBlock() == block && supported(block) && stack.getComponentsPatch().isEmpty();
	}

	static Map<String, Integer> inventory(Inventory inventory) {
		Map<String, Integer> count = new LinkedHashMap<>();
		for (int slot = 0; slot < Inventory.INVENTORY_SIZE; slot++) {
			ItemStack stack = inventory.getItem(slot);
			if (stack.getItem() instanceof BlockItem item && matches(stack, item.getBlock())) {
				count.merge(BuiltInRegistries.BLOCK.getKey(item.getBlock()).toString(), stack.getCount(), Integer::sum);
			}
		}
		return count;
	}

	static Map<String, Integer> missing(Map<String, Integer> needed, Map<String, Integer> inventory) {
		Map<String, Integer> missing = new LinkedHashMap<>();
		needed.forEach((id, amount) -> {
			int deficit = amount - inventory.getOrDefault(id, 0);
			if (deficit > 0) missing.put(id, deficit);
		});
		return missing;
	}

	static boolean safeSupport(BlockState state) {
		return supported(state.getBlock()) || state.is(net.minecraft.world.level.block.Blocks.GRASS_BLOCK)
				|| state.is(net.minecraft.world.level.block.Blocks.BEDROCK)
				|| state.is(net.minecraft.world.level.block.Blocks.DEEPSLATE);
	}
}
