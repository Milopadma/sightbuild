package com.sightbuild.eval;

import java.awt.Color;
import java.util.HashSet;
import java.util.Set;

/**
 * offline block knowledge for scoring and rendering: id validity (from the 26.3 blockstate list),
 * collision/passability, shape and colour, plus semantic families such as lights, trim and furniture.
 */
final class BlockInfo {
	private static final Set<String> VALID_IDS = loadIds();

	private BlockInfo() {}

	enum Shape { FULL, SLAB_BOTTOM, SLAB_TOP, STAIRS, THIN, POST, FLAT }

	private static Set<String> loadIds() {
		Set<String> ids = new HashSet<>();
		Result<String> raw = EvalIo.readResource("eval/block_ids.txt");
		if (raw instanceof Result.Err<String> e) {
			System.err.println("[eval] block id list unavailable, every id will be treated as valid: " + e.error().message());
			return ids;
		}
		for (String line : ((Result.Ok<String>) raw).value().split("\n")) {
			String t = line.trim();
			if (!t.isEmpty()) ids.add(t);
		}
		return ids;
	}

	/** strips namespace and block-state properties, e.g. "minecraft:oak_stairs[facing=north]" -> "oak_stairs". */
	static String name(String state) {
		String s = state.trim();
		int bracket = s.indexOf('[');
		if (bracket >= 0) s = s.substring(0, bracket);
		int colon = s.indexOf(':');
		return colon >= 0 ? s.substring(colon + 1) : s;
	}

	static String namespace(String state) {
		int colon = state.indexOf(':');
		return colon >= 0 ? state.substring(0, colon).trim() : "minecraft";
	}

	static String prop(String state, String key) {
		int bracket = state.indexOf('[');
		if (bracket < 0) return "";
		String props = state.substring(bracket + 1).replace("]", "");
		for (String kv : props.split(",")) {
			String[] parts = kv.split("=", 2);
			if (parts.length == 2 && parts[0].trim().equals(key)) return parts[1].trim();
		}
		return "";
	}

	/** true when the game would resolve this state to a real block (unknown ids are silently dropped in-game). */
	static boolean isValid(String state) {
		if (VALID_IDS.isEmpty()) return true;
		return namespace(state).equals("minecraft") && VALID_IDS.contains(name(state));
	}

	static boolean isAir(String n) {
		return n.equals("air") || n.equals("cave_air") || n.equals("void_air");
	}

	static boolean isDoor(String n) {
		return n.endsWith("_door") || n.endsWith("_fence_gate");
	}

	/** blocks a player can walk through (no meaningful collision). doors count as passable for walking. */
	static boolean passable(String n) {
		return isAir(n) || isDoor(n) || n.endsWith("torch") || n.endsWith("_carpet") || n.endsWith("_pressure_plate")
				|| n.endsWith("rail") || n.endsWith("_button") || n.equals("lever") || n.equals("ladder") || n.equals("vine")
				|| n.equals("scaffolding") || n.endsWith("_sign") || n.endsWith("_banner") || n.equals("light")
				|| n.equals("short_grass") || n.equals("tall_grass") || n.equals("fern") || isFlower(n)
				|| n.equals("water") || n.equals("snow") || n.equals("tripwire") || n.equals("redstone_wire")
				|| n.equals("sweet_berry_bush") || n.equals("pink_petals") || n.equals("glow_lichen") || n.equals("hanging_roots")
				|| n.equals("large_fern") || n.equals("lilac") || n.equals("rose_bush") || n.equals("peony") || n.equals("sunflower");
	}

	/** blocks that seal a room boundary: walls, panes and doors, but not railings, fences or hanging decor. */
	static boolean enclosing(String n) {
		if (n.endsWith("_door")) return true;
		return !passable(n) && !isRailing(n);
	}

	static boolean isRailing(String n) {
		return n.endsWith("_fence") || n.endsWith("_fence_gate") || (n.endsWith("_wall") && !n.contains("wall_"))
				|| n.equals("iron_bars") || n.endsWith("chain") || n.endsWith("lantern") || n.endsWith("candle")
				|| n.equals("flower_pot") || n.equals("end_rod") || n.equals("lightning_rod");
	}

	static boolean isFlower(String n) {
		return n.equals("dandelion") || n.equals("poppy") || n.endsWith("_tulip") || n.equals("cornflower")
				|| n.equals("allium") || n.equals("azure_bluet") || n.equals("oxeye_daisy") || n.equals("lily_of_the_valley")
				|| n.endsWith("_sapling") || n.equals("blue_orchid") || n.equals("sweet_berry_bush") || n.equals("pink_petals")
				|| n.equals("lilac") || n.equals("rose_bush") || n.equals("peony") || n.equals("sunflower") || n.equals("large_fern")
				|| n.equals("torchflower") || n.equals("wildflowers");
	}

	/** living greenery used as decoration: leaves, bushes, vines, moss carpets, flowers and potted plants. */
	static boolean isFoliage(String n) {
		return n.endsWith("_leaves") || n.equals("azalea") || n.equals("flowering_azalea") || n.equals("vine")
				|| n.equals("moss_carpet") || n.startsWith("potted_") || n.equals("flower_pot") || n.equals("short_grass")
				|| n.equals("tall_grass") || n.equals("fern") || n.equals("glow_lichen") || n.equals("hanging_roots")
				|| n.equals("spore_blossom") || n.equals("big_dripleaf") || isFlower(n);
	}

	/** natural ground materials used to blend paths and entryways into the terrain. */
	static boolean isGroundBlend(String n) {
		return n.equals("coarse_dirt") || n.equals("gravel") || n.equals("dirt_path") || n.equals("moss_block")
				|| n.equals("moss_carpet") || n.equals("mossy_cobblestone") || n.equals("cobblestone") || n.equals("podzol")
				|| n.equals("rooted_dirt") || n.equals("packed_mud") || n.equals("mud") || n.equals("cobblestone_slab")
				|| n.equals("mossy_cobblestone_slab") || n.equals("dirt") || n.equals("suspicious_gravel") || n.equals("tuff");
	}

	/** small props that make an exterior feel lived in. */
	static boolean isClutter(String n) {
		return n.equals("barrel") || n.equals("hay_block") || n.equals("composter") || n.equals("cauldron")
				|| n.equals("flower_pot") || n.startsWith("potted_") || n.endsWith("lantern") || n.equals("beehive")
				|| n.equals("bee_nest") || n.equals("chest") || n.equals("grindstone") || n.equals("crafting_table")
				|| n.equals("stonecutter") || n.equals("smoker") || n.equals("lectern") || n.endsWith("_fence")
				|| n.equals("scaffolding") || n.endsWith("_wood") || n.equals("pumpkin") || n.equals("carved_pumpkin")
				|| n.equals("melon") || n.equals("dried_kelp_block");
	}

	static boolean isThin(String n) {
		return n.endsWith("_fence") || n.endsWith("_fence_gate") || (n.endsWith("_wall") && !n.contains("wall_"))
				|| n.endsWith("glass_pane") || n.equals("iron_bars") || n.endsWith("chain") || n.endsWith("lantern")
				|| n.equals("end_rod") || n.equals("lightning_rod") || n.equals("flower_pot") || n.endsWith("candle")
				|| n.equals("ladder") || isDoor(n);
	}

	/** something a player can stand on top of. */
	static boolean standable(String n) {
		return !passable(n) && !isThin(n);
	}

	static boolean isLight(String n) {
		return n.endsWith("torch") || n.endsWith("lantern") || n.equals("glowstone") || n.equals("sea_lantern")
				|| n.endsWith("campfire") || n.equals("shroomlight") || n.equals("redstone_lamp") || n.endsWith("candle")
				|| n.endsWith("froglight") || n.equals("end_rod") || n.equals("lava") || n.equals("magma_block");
	}

	static boolean isGlass(String n) {
		return n.equals("glass") || n.endsWith("_glass") || n.endsWith("glass_pane");
	}

	static boolean isStairOrSlab(String n) {
		return n.endsWith("_stairs") || n.endsWith("_slab");
	}

	static boolean isLogLike(String n) {
		return n.endsWith("_log") || n.endsWith("_wood") || n.endsWith("_stem") || n.endsWith("_hyphae");
	}

	/** framing and trim families that break up flat walls. */
	static String trimKind(String n) {
		if (isLogLike(n)) return "log";
		if (n.endsWith("_fence") || n.endsWith("_fence_gate")) return "fence";
		if (n.endsWith("_wall") && !n.contains("wall_")) return "wall";
		if (n.endsWith("_trapdoor")) return "trapdoor";
		if (n.endsWith("_button")) return "button";
		if (n.endsWith("chain") || n.equals("iron_bars")) return "metal";
		if (n.endsWith("_banner") || n.equals("flower_pot") || isFlower(n)) return "decor";
		return "";
	}

	static boolean isFurniture(String n) {
		return n.equals("crafting_table") || n.equals("furnace") || n.equals("blast_furnace") || n.equals("smoker")
				|| n.equals("chest") || n.equals("barrel") || n.endsWith("_bed") || n.endsWith("anvil")
				|| n.equals("smithing_table") || n.equals("cartography_table") || n.equals("fletching_table")
				|| n.equals("loom") || n.equals("lectern") || n.equals("brewing_stand") || n.equals("cauldron")
				|| n.equals("grindstone") || n.equals("stonecutter") || n.equals("composter") || n.equals("jukebox")
				|| n.equals("enchanting_table") || n.equals("bookshelf") || n.equals("chiseled_bookshelf");
	}

	static boolean isForge(String n) {
		return n.equals("furnace") || n.equals("blast_furnace") || n.equals("smithing_table") || n.endsWith("anvil")
				|| n.equals("grindstone") || n.equals("lava") || n.endsWith("campfire") || n.equals("magma_block")
				|| n.equals("cauldron") || n.equals("lava_cauldron") || n.equals("smoker");
	}

	static boolean isStoneFamily(String n) {
		if (n.contains("redstone") || n.contains("glowstone") || n.contains("lodestone")) return false;
		return n.contains("stone") || n.contains("cobble") || n.contains("brick") || n.contains("deepslate")
				|| n.contains("andesite") || n.contains("diorite") || n.contains("granite") || n.contains("tuff")
				|| n.contains("blackstone") || n.contains("basalt") || n.contains("calcite");
	}

	static boolean isOakFamily(String n) {
		return n.startsWith("oak_") || n.startsWith("stripped_oak_");
	}

	/** structural material: what walls, floors, roofs and decks are made of. */
	static boolean isStructural(String n) {
		return !passable(n) && !isLight(n) && !isFurniture(n) && !n.endsWith("glass_pane") && !n.equals("glass") && !isFoliage(n);
	}

	static Shape shape(String state) {
		String n = name(state);
		if (n.endsWith("_slab")) {
			return prop(state, "type").equals("top") ? Shape.SLAB_TOP : (prop(state, "type").equals("double") ? Shape.FULL : Shape.SLAB_BOTTOM);
		}
		if (n.endsWith("_stairs")) return Shape.STAIRS;
		if (n.endsWith("_carpet") || n.endsWith("_pressure_plate") || n.endsWith("rail") || n.endsWith("_trapdoor")) return Shape.FLAT;
		if (n.endsWith("torch") || n.endsWith("lantern") || n.endsWith("candle") || n.endsWith("_button") || n.equals("lever")
				|| n.equals("end_rod") || n.equals("flower_pot") || isFlower(n) || n.equals("short_grass")) return Shape.POST;
		if (isThin(n)) return Shape.THIN;
		return Shape.FULL;
	}

	private static final java.util.Map<String, Integer> EXACT = exactColors();

	private static java.util.Map<String, Integer> exactColors() {
		java.util.Map<String, Integer> m = new java.util.HashMap<>();
		// distinct tones so texture blends stay visible in renders
		m.put("stone_bricks", 0x858585); m.put("cracked_stone_bricks", 0x6F6B66); m.put("mossy_stone_bricks", 0x6C7C55);
		m.put("chiseled_stone_bricks", 0x7C7C7C); m.put("cobblestone", 0x5F5F5F); m.put("mossy_cobblestone", 0x5A6E44);
		m.put("andesite", 0xA2A2A8); m.put("polished_andesite", 0xB0B0B4); m.put("stone", 0x929292); m.put("smooth_stone", 0xA8A8A8);
		m.put("tuff", 0x6C6D63); m.put("calcite", 0xEEECE6); m.put("diorite", 0xC4C1BA); m.put("polished_diorite", 0xD2CFC9);
		m.put("quartz_block", 0xEAE5DC); m.put("white_wool", 0xF2F2F0); m.put("white_concrete", 0xDCDEDF);
		m.put("deepslate_tiles", 0x343439); m.put("cobbled_deepslate", 0x55555C); m.put("deepslate_bricks", 0x46464C);
		m.put("polished_deepslate", 0x4A4A50); m.put("moss_block", 0x5C7D2E); m.put("moss_carpet", 0x5C7D2E);
		m.put("azalea_leaves", 0x5F8F35); m.put("flowering_azalea_leaves", 0x8A8D5A); m.put("azalea", 0x5F8F35);
		m.put("flowering_azalea", 0x9A7FA0); m.put("oak_leaves", 0x3F7A2A); m.put("spruce_leaves", 0x2E5A34);
		m.put("birch_leaves", 0x6A9A45); m.put("cherry_leaves", 0xE8A9C6); m.put("sweet_berry_bush", 0x7E3A3A);
		m.put("vine", 0x3E6E26); m.put("coarse_dirt", 0x74533A); m.put("dirt_path", 0xA48C52); m.put("gravel", 0x8D8380);
		m.put("podzol", 0x5B4126); m.put("rooted_dirt", 0x8B6448); m.put("packed_mud", 0x8E6B50); m.put("mud_bricks", 0x89674F);
		m.put("hay_block", 0xCBA737); m.put("composter", 0x6E4A26); m.put("poppy", 0xC0322A); m.put("dandelion", 0xE8D33A);
		m.put("cornflower", 0x4A6BD0); m.put("allium", 0xA75FD0); m.put("azure_bluet", 0xE6EEF0); m.put("oxeye_daisy", 0xEDEDD8);
		m.put("lily_of_the_valley", 0xF0F0F0); m.put("red_tulip", 0xD0402A); m.put("orange_tulip", 0xE07A2A);
		m.put("pink_tulip", 0xE8A0B8); m.put("white_tulip", 0xF0F0F0); m.put("blue_orchid", 0x3AA0E0); m.put("lilac", 0xC79AD8);
		m.put("rose_bush", 0xB8323A); m.put("peony", 0xE6A9D4); m.put("pink_petals", 0xF0A8C8); m.put("bricks", 0x9B5544);
		m.put("granite", 0x9A6B58); m.put("polished_granite", 0xA87462); m.put("terracotta", 0xA0634A);
		m.put("flower_pot", 0x7A4030); m.put("bookshelf", 0x8E6232); m.put("campfire", 0xFF8A2A);
		return m;
	}

	static Color color(String state) {
		String n = name(state);
		Integer exact = EXACT.get(n);
		if (exact == null && n.endsWith("_stairs") || exact == null && n.endsWith("_slab") || exact == null && n.endsWith("_wall")) {
			// stairs, slabs and walls share their full block's tone
			String base = n.replaceAll("_(stairs|slab|wall)$", "");
			exact = EXACT.get(base);
			if (exact == null) exact = EXACT.get(base + "s");
		}
		if (exact != null) return new Color(exact);
		if (n.endsWith("_wool") || n.endsWith("_carpet")) return woolColor(n);
		if (n.endsWith("lantern") || n.endsWith("torch") || n.equals("glowstone") || n.endsWith("campfire") || n.endsWith("froglight")) return new Color(0xFFC94A);
		if (n.equals("lava") || n.equals("magma_block")) return new Color(0xE8601C);
		if (n.equals("water")) return new Color(0x3F76E4);
		if (isGlass(n)) return new Color(0xBFE6F2);
		if (n.contains("dark_oak")) return new Color(0x4A3219);
		if (n.contains("pale_oak")) return new Color(0xE3D8D0);
		if (n.contains("spruce")) return isLogLike(n) && !n.startsWith("stripped") ? new Color(0x3B2A1A) : new Color(0x765433);
		if (n.contains("birch")) return isLogLike(n) && !n.startsWith("stripped") ? new Color(0xDCD7C8) : new Color(0xC8B77A);
		if (n.contains("jungle")) return new Color(0xA77650);
		if (n.contains("acacia")) return new Color(0xAD5D32);
		if (n.contains("mangrove")) return new Color(0x773634);
		if (n.contains("cherry")) return new Color(0xE2B2AB);
		if (n.contains("bamboo")) return new Color(0xC9B65A);
		if (n.contains("oak")) return isLogLike(n) && !n.startsWith("stripped") ? new Color(0x6B5133) : new Color(0xB8945F);
		if (isLogLike(n)) return new Color(0x6B5133);
		if (n.contains("mossy")) return new Color(0x6E7F5A);
		if (n.contains("deepslate")) return new Color(0x4A4A50);
		if (n.contains("blackstone")) return new Color(0x2E2A30);
		if (n.contains("cobble")) return new Color(0x7A7A7A);
		if (n.contains("stone_brick") || n.equals("chiseled_stone_bricks")) return new Color(0x8A8A8A);
		if (n.contains("sandstone")) return new Color(0xD9CB91);
		if (n.equals("sand") || n.contains("sand")) return new Color(0xDCCF9C);
		if (n.contains("brick")) return new Color(0x9B5544);
		if (n.contains("andesite")) return new Color(0x8A8A8E);
		if (n.contains("granite")) return new Color(0x9A6B58);
		if (n.contains("diorite") || n.contains("calcite") || n.contains("quartz")) return new Color(0xD8D6D2);
		if (n.contains("stone") || n.equals("gravel")) return new Color(0x8F8F8F);
		if (n.equals("grass_block")) return new Color(0x6FA845);
		if (n.contains("dirt") || n.equals("podzol") || n.equals("mud")) return new Color(0x866043);
		if (n.contains("leaves")) return new Color(0x3F7A2A);
		if (n.contains("wool") || n.endsWith("_bed")) return new Color(0xC23B3B);
		if (n.equals("crafting_table") || n.equals("barrel") || n.equals("chest") || n.equals("bookshelf")) return new Color(0x8E6232);
		if (n.contains("furnace") || n.equals("smoker")) return new Color(0x5C5C5C);
		if (n.contains("anvil") || n.contains("iron") || n.contains("chain")) return new Color(0x45454A);
		if (n.contains("copper")) return new Color(0xC06A47);
		if (n.contains("terracotta")) return new Color(0xA0634A);
		if (n.contains("hay")) return new Color(0xC9A63A);
		int h = n.hashCode();
		return new Color(80 + (h & 0x7F), 80 + ((h >> 8) & 0x7F), 80 + ((h >> 16) & 0x7F));
	}

	private static Color woolColor(String n) {
		String c = n.replace("_wool", "").replace("_carpet", "");
		return switch (c) {
			case "white" -> new Color(0xF2F2F0);
			case "light_gray" -> new Color(0x9D9D97);
			case "gray" -> new Color(0x474F52);
			case "black" -> new Color(0x1D1D21);
			case "brown" -> new Color(0x835432);
			case "red" -> new Color(0xB02E26);
			case "orange" -> new Color(0xF9801D);
			case "yellow" -> new Color(0xFED83D);
			case "lime" -> new Color(0x80C71F);
			case "green" -> new Color(0x5E7C16);
			case "cyan" -> new Color(0x169C9C);
			case "light_blue" -> new Color(0x3AB3DA);
			case "blue" -> new Color(0x3C44AA);
			case "purple" -> new Color(0x8932B8);
			case "magenta" -> new Color(0xC74EBD);
			case "pink" -> new Color(0xF38BAA);
			default -> new Color(0xC23B3B);
		};
	}
}
