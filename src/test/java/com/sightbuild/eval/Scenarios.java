package com.sightbuild.eval;

import com.sightbuild.core.BuildContext;
import com.sightbuild.core.Craftables;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * the synthetic eval scenarios (six from v0.1.2 plus two harder craft scenarios added in v0.1.4). each mirrors what ContextScanner would report in-game:
 * the anchor is the air block above the targeted block, so flat ground reads dy = -1, and water
 * columns report the water surface (the riverbed depth stays hidden inside {@link Terrain}).
 */
final class Scenarios {
	static final int RADIUS = 7;

	private Scenarios() {}

	enum Kind { BRIDGE, HUT, TOWER, SHELTER, FORGE, COTTAGE }

	/** one eval case: prompt, what kind of build is expected and the ground-truth terrain. */
	record Scenario(String id, String prompt, Kind kind, char crossAxis, Terrain terrain, BuildContext context) {}

	// keep in sync with ContextScanner.NATURAL_SURFACE_BLOCKS so notable-block lists match the game
	private static final Set<String> NATURAL = Set.of(
			"air", "cave_air", "void_air", "grass_block", "dirt", "coarse_dirt", "podzol",
			"sand", "red_sand", "gravel", "stone", "deepslate", "andesite", "diorite", "granite",
			"water", "lava", "snow", "snow_block", "ice", "packed_ice", "clay", "mud",
			"short_grass", "tall_grass", "fern", "dandelion", "poppy", "oak_leaves", "birch_leaves",
			"spruce_leaves", "jungle_leaves", "acacia_leaves", "dark_oak_leaves", "mangrove_leaves",
			"cherry_leaves", "pale_oak_leaves", "bedrock", "netherrack", "soul_sand", "end_stone"
	);

	static List<Scenario> all() {
		return List.of(bridgeNs(), bridgeEw(), beachHut(), cliffTower(), tightShelter(), neighborForge(), cottageTurret(), wideRiverBridge());
	}

	private static BuildContext context(Terrain t, int px, int py, int pz, String facing, String biome, Map<String, Integer> inventory) {
		int size = RADIUS * 2 + 1;
		int[][] hm = new int[size][size];
		int[][] depth = new int[size][size];
		String[][] sb = new String[size][size];
		List<String> notable = new ArrayList<>();
		for (int dx = -RADIUS; dx <= RADIUS; dx++) {
			for (int dz = -RADIUS; dz <= RADIUS; dz++) {
				int dy = t.surfaceAt(dx, dz);
				String b = t.blockAt(dx, dz);
				hm[dx + RADIUS][dz + RADIUS] = dy;
				depth[dx + RADIUS][dz + RADIUS] = t.waterDepth[dx + RADIUS][dz + RADIUS];
				sb[dx + RADIUS][dz + RADIUS] = b;
				if (!NATURAL.contains(b) && notable.size() < 25) {
					notable.add(b + " at (" + dx + "," + dy + "," + dz + ")");
				}
			}
		}
		Map<String, Integer> craftable = Craftables.deriveSuggestions(inventory);
		return new BuildContext(120, 64, -340, px, py, pz, facing, biome, "minecraft:overworld",
				RADIUS, hm, sb, depth, notable, inventory, craftable, null);
	}

	/** water channel x = -2..2 running north-south, sandy lips, grassy banks rising slightly away from it. */
	static Scenario bridgeNs() {
		Terrain t = new Terrain(RADIUS);
		for (int x = -RADIUS; x <= RADIUS; x++) {
			for (int z = -RADIUS; z <= RADIUS; z++) {
				int ax = Math.abs(x);
				if (ax <= 2) {
					t.set(x, z, -2, "water", ax <= 1 ? 3 : 2);
				} else if (ax == 3) {
					t.set(x, z, -1, "sand", 0);
				} else {
					t.set(x, z, ax >= 6 ? 0 : -1, "grass_block", 0);
				}
			}
		}
		return new Scenario("bridge_ns_channel", "bridge across the water", Kind.BRIDGE, 'x', t,
				context(t, -5, 0, 1, "EAST", "minecraft:river", Map.of()));
	}

	/** water channel z = -2..2 running east-west, stony north bank and grassy south bank. */
	static Scenario bridgeEw() {
		Terrain t = new Terrain(RADIUS);
		for (int x = -RADIUS; x <= RADIUS; x++) {
			for (int z = -RADIUS; z <= RADIUS; z++) {
				int az = Math.abs(z);
				if (az <= 2) {
					t.set(x, z, -2, "water", az <= 1 ? 3 : 2);
				} else if (az == 3) {
					t.set(x, z, -1, "gravel", 0);
				} else {
					t.set(x, z, z < 0 && az >= 5 ? 0 : -1, z < 0 ? "stone" : "grass_block", 0);
				}
			}
		}
		return new Scenario("bridge_ew_channel", "stone arch bridge", Kind.BRIDGE, 'z', t,
				context(t, 1, 0, -5, "SOUTH", "minecraft:river", Map.of()));
	}

	/** sloping beach: dry sand to the west climbing to +1, shallow water to the east. */
	static Scenario beachHut() {
		Terrain t = new Terrain(RADIUS);
		for (int x = -RADIUS; x <= RADIUS; x++) {
			for (int z = -RADIUS; z <= RADIUS; z++) {
				int wobble = (z == -6 || z == 5) && x < 0 ? 1 : 0;
				if (x >= 4) {
					t.set(x, z, -2, "water", Math.min(3, x - 3));
				} else if (x >= 2) {
					t.set(x, z, -2, "sand", 0);
				} else if (x >= -1) {
					t.set(x, z, -1, "sand", 0);
				} else if (x >= -4) {
					t.set(x, z, Math.min(1, 0 + wobble), "sand", 0);
				} else {
					t.set(x, z, 1, x <= -6 ? "grass_block" : "sand", 0);
				}
			}
		}
		return new Scenario("beachside_hut_10x10", "small beachside 10x10 hut, mainly using oak wood, oak planks, with detail",
				Kind.HUT, ' ', t, context(t, -6, 2, 0, "EAST", "minecraft:beach", Map.of()));
	}

	/** steep hillside rising to the north: dy -4 at the south foot up to +3 on the north crest. */
	static Scenario cliffTower() {
		Terrain t = new Terrain(RADIUS);
		for (int x = -RADIUS; x <= RADIUS; x++) {
			for (int z = -RADIUS; z <= RADIUS; z++) {
				int dy = -1 - z + (x >= 4 ? 1 : 0) - (x <= -5 ? 1 : 0);
				dy = Math.max(-4, Math.min(3, dy));
				String b = dy >= 2 ? "stone" : (dy <= -3 ? "dirt" : (Math.floorMod(x * 7 + z * 3, 5) == 0 ? "gravel" : "grass_block"));
				t.set(x, z, dy, b, 0);
			}
		}
		return new Scenario("cliff_watchtower", "compact cliffside watchtower", Kind.TOWER, ' ', t,
				context(t, 0, -3, 5, "NORTH", "minecraft:windswept_hills", Map.of()));
	}

	/** flat plains with a strict starter inventory. */
	static Scenario tightShelter() {
		Terrain t = new Terrain(RADIUS);
		for (int x = -RADIUS; x <= RADIUS; x++) {
			for (int z = -RADIUS; z <= RADIUS; z++) {
				boolean bump = (x == 5 && z == -4) || (x == -6 && z == 3) || (x == 6 && z == 6);
				t.set(x, z, bump ? 0 : -1, "grass_block", 0);
			}
		}
		Map<String, Integer> inv = new LinkedHashMap<>();
		inv.put("minecraft:oak_planks", 48);
		inv.put("minecraft:cobblestone", 40);
		inv.put("minecraft:oak_log", 12);
		inv.put("minecraft:glass_pane", 6);
		inv.put("minecraft:torch", 4);
		return new Scenario("tight_survival_shelter", "cozy starter survival shelter", Kind.SHELTER, ' ', t,
				context(t, 0, 0, 5, "NORTH", "minecraft:plains", inv));
	}

	/** plains with the player's existing oak house just to the west (x = -7..-3, z = -3..3). */
	static Scenario neighborForge() {
		Terrain t = new Terrain(RADIUS);
		for (int x = -RADIUS; x <= RADIUS; x++) {
			for (int z = -RADIUS; z <= RADIUS; z++) {
				t.set(x, z, -1, "grass_block", 0);
			}
		}
		// existing house: cobble floor, oak plank walls with log corners, spruce plank roof slab with overhang
		for (int x = -7; x <= -3; x++) {
			for (int z = -3; z <= 3; z++) {
				t.addExisting(x, 0, z, "minecraft:cobblestone");
				boolean edge = x == -7 || x == -3 || z == -3 || z == 3;
				boolean corner = (x == -7 || x == -3) && (z == -3 || z == 3);
				boolean door = x == -3 && z == 0;
				for (int y = 1; y <= 3; y++) {
					if (!edge || (door && y <= 2)) continue;
					t.addExisting(x, y, z, corner ? "minecraft:oak_log" : (y == 2 && !corner && z != 0 ? "minecraft:glass_pane" : "minecraft:oak_planks"));
				}
			}
		}
		for (int x = -8; x <= -2; x++) {
			for (int z = -4; z <= 4; z++) {
				t.addExisting(x, 4, z, "minecraft:spruce_planks");
			}
		}
		t.addExisting(-2, 0, 1, "minecraft:lantern");
		return new Scenario("neighbor_forge", "small blacksmith forge next to my house", Kind.FORGE, ' ', t,
				context(t, 1, 0, 6, "NORTH", "minecraft:plains", Map.of()));
	}

	/** rolling grassy hills: gentle waves of -2..+1 with a dirt patch, a storybook cottage with a turret is requested. */
	static Scenario cottageTurret() {
		Terrain t = new Terrain(RADIUS);
		for (int x = -RADIUS; x <= RADIUS; x++) {
			for (int z = -RADIUS; z <= RADIUS; z++) {
				double wave = 1.1 * Math.sin(x / 2.6) + 0.9 * Math.cos(z / 3.1) - 0.6;
				int dy = (int) Math.round(Math.max(-2, Math.min(1, wave)));
				String b = Math.floorMod(x * 5 + z * 11, 9) == 0 ? "coarse_dirt" : "grass_block";
				t.set(x, z, dy, b, 0);
			}
		}
		return new Scenario("medieval_cottage_turret", "cozy medieval cottage with a small stone turret, cottagecore style with lots of detail",
				Kind.COTTAGE, ' ', t, context(t, 1, 1, 6, "NORTH", "minecraft:meadow", Map.of()));
	}

	/** wide east-west river z = -4..4 (deeper in the middle) between a grassy north bank and a stony south bank. */
	static Scenario wideRiverBridge() {
		Terrain t = new Terrain(RADIUS);
		for (int x = -RADIUS; x <= RADIUS; x++) {
			for (int z = -RADIUS; z <= RADIUS; z++) {
				int az = Math.abs(z);
				if (az <= 4) {
					t.set(x, z, -2, "water", az <= 1 ? 4 : (az <= 3 ? 3 : 2));
				} else if (az == 5) {
					t.set(x, z, -1, z < 0 ? "sand" : "gravel", 0);
				} else {
					t.set(x, z, az == 7 && x > 2 ? 1 : 0, z < 0 ? "grass_block" : "stone", 0);
				}
			}
		}
		return new Scenario("stone_timber_bridge", "stone and timber bridge across the river with arches",
				Kind.BRIDGE, 'z', t, context(t, -2, 1, -6, "SOUTH", "minecraft:river", Map.of()));
	}

	/** flat grassland under a given scenario id, for offline fixtures that need level ground (not part of {@link #all()}). */
	static Scenario flat(String id, String prompt, Kind kind, Map<String, Integer> inventory) {
		Terrain t = new Terrain(RADIUS);
		for (int x = -RADIUS; x <= RADIUS; x++) {
			for (int z = -RADIUS; z <= RADIUS; z++) {
				t.set(x, z, -1, "grass_block", 0);
			}
		}
		return new Scenario(id, prompt, kind, ' ', t, context(t, 0, 0, 6, "NORTH", "minecraft:meadow", inventory));
	}
}
