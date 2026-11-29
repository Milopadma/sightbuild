package com.sightbuild.eval;

import com.sightbuild.core.BuildPlan;
import com.sightbuild.core.Craftables;
import com.sightbuild.eval.Scenarios.Kind;
import com.sightbuild.eval.Scenarios.Scenario;
import com.sightbuild.eval.VoxelScorer.ScoreReport;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * offline fixtures for the v0.1.4 aesthetic category: a plain box must score low, a compound textured cottage
 * high, and a tight-inventory shelter must be able to earn craft points without breaking its budget.
 * fixtures use only v0.1.3 primitives (box, walls, line, set, gable_roof) since the scorer only sees voxels.
 */
class AestheticScorerTest {

	/** tiny op builder so fixtures read like plans. */
	static final class Plan {
		final BuildPlan p = new BuildPlan();

		Plan op(String type, String block, int x1, int y1, int z1, int x2, int y2, int z2) {
			BuildPlan.BuildOp o = new BuildPlan.BuildOp();
			o.type = type; o.block = block;
			o.x1 = x1; o.y1 = y1; o.z1 = z1; o.x2 = x2; o.y2 = y2; o.z2 = z2;
			p.ops.add(o);
			return this;
		}

		Plan set(String block, int x, int y, int z) {
			BuildPlan.BuildOp o = new BuildPlan.BuildOp();
			o.type = "set"; o.block = block; o.x = x; o.y = y; o.z = z;
			p.ops.add(o);
			return this;
		}

		Plan gable(int x1, int z1, int x2, int z2, int y, String axis, String stairs, String gable) {
			BuildPlan.BuildOp o = new BuildPlan.BuildOp();
			o.type = "gable_roof"; o.x1 = x1; o.z1 = z1; o.x2 = x2; o.z2 = z2; o.y = y; o.axis = axis;
			o.stairBlock = stairs; o.gableBlock = gable;
			p.ops.add(o);
			return this;
		}

		/** perimeter ring at one layer, picking a block per cell from a deterministic pattern. */
		Plan blendRing(int x1, int z1, int x2, int z2, int y, String... blocks) {
			for (int x = x1; x <= x2; x++) {
				for (int z = z1; z <= z2; z++) {
					if (x != x1 && x != x2 && z != z1 && z != z2) continue;
					set(blocks[Math.floorMod(x * 7 + z * 13 + y * 5, blocks.length)], x, y, z);
				}
			}
			return this;
		}
	}

	private static double cat(ScoreReport r, String name) {
		return r.categories().stream().filter(c -> c.name().equals(name)).findFirst().map(VoxelScorer.Category::score).orElse(-1.0);
	}

	/** compound cottage: blended stone base, plaster upper walls, proud log posts, trimmed roof, porch annex, chimney. */
	static BuildPlan cottage() {
		Plan c = new Plan();
		String stone = "minecraft:stone_bricks", cob = "minecraft:cobblestone", and = "minecraft:andesite", moss = "minecraft:mossy_cobblestone";
		c.op("box", "minecraft:oak_planks", -3, 0, -2, 1, 0, 2);
		c.op("walls", "minecraft:cobblestone", -4, 0, -3, 2, 0, 3);
		for (int y = 1; y <= 2; y++) c.blendRing(-4, -3, 2, 3, y, stone, cob, stone, and, moss, stone, cob);
		for (int y = 3; y <= 4; y++) c.blendRing(-4, -3, 2, 3, y, "minecraft:calcite", "minecraft:diorite", "minecraft:calcite");
		c.op("pillars", "minecraft:spruce_log", -4, 0, -3, 2, 4, 3);
		for (int x : new int[]{-2, 0}) {
			c.op("line", "minecraft:spruce_log", x, 1, -4, x, 4, -4);
			c.op("line", "minecraft:spruce_log", x, 1, 4, x, 4, 4);
		}
		c.gable(-5, -4, 3, 4, 5, "x", "minecraft:spruce_stairs", "minecraft:spruce_planks");
		// contrasting dark oak trim on the gable edges and the eaves, upside-down eave trim under the overhang
		for (int s = 0; s <= 3; s++) {
			for (int x : new int[]{-5, 3}) {
				c.set("minecraft:dark_oak_stairs[facing=south]", x, 5 + s, -4 + s);
				c.set("minecraft:dark_oak_stairs[facing=north]", x, 5 + s, 4 - s);
				if (s >= 1) {
					c.set("minecraft:spruce_stairs[facing=north,half=top]", x, 4 + s, -4 + s);
					c.set("minecraft:spruce_stairs[facing=south,half=top]", x, 4 + s, 4 - s);
				}
			}
		}
		c.op("line", "minecraft:dark_oak_stairs[facing=south]", -5, 5, -4, 3, 5, -4);
		c.op("line", "minecraft:dark_oak_stairs[facing=north]", -5, 5, 4, 3, 5, 4);
		// door, windows with shutters and a flower box
		c.op("box", "minecraft:air", -1, 1, 3, -1, 2, 3);
		c.set("minecraft:oak_door[facing=south,half=lower]", -1, 1, 3).set("minecraft:oak_door[facing=south,half=upper]", -1, 2, 3);
		c.set("minecraft:glass_pane", -4, 2, -1).set("minecraft:glass_pane", -4, 2, 1);
		for (int z : new int[]{-2, 0, 2}) c.set("minecraft:spruce_trapdoor[facing=west,open=true]", -5, 2, z);
		c.set("minecraft:moss_block", -5, 1, -1).set("minecraft:poppy", -5, 2, -1);
		c.set("minecraft:moss_block", -5, 1, 1).set("minecraft:cornflower", -5, 2, 1);
		c.set("minecraft:azalea_leaves", -5, 3, -3).set("minecraft:azalea_leaves", -5, 4, -3).set("minecraft:oak_leaves", -5, 3, 3);
		// porch annex to the east with a lean-to roof
		c.op("box", "minecraft:oak_planks", 3, 0, -2, 6, 0, 2);
		c.op("line", "minecraft:oak_log", 6, 1, -2, 6, 2, -2).op("line", "minecraft:oak_log", 6, 1, 2, 6, 2, 2);
		c.op("line", "minecraft:oak_fence", 6, 1, -1, 6, 1, 1);
		c.op("line", "minecraft:spruce_stairs[facing=west]", 6, 3, -3, 6, 3, 3);
		c.op("line", "minecraft:spruce_stairs[facing=west]", 5, 4, -3, 5, 4, 3);
		c.op("line", "minecraft:spruce_stairs[facing=west]", 4, 5, -3, 4, 5, 3);
		c.set("minecraft:barrel", 5, 1, 1).set("minecraft:lantern", 5, 2, 1).set("minecraft:hay_block", 5, 1, -1).set("minecraft:composter", 4, 1, -1);
		// chimney on the north eave capped with a campfire
		c.op("line", "minecraft:cobblestone", 1, 1, -4, 1, 7, -4);
		c.set("minecraft:campfire", 1, 8, -4);
		// interior and path
		c.set("minecraft:crafting_table", 1, 1, -2).set("minecraft:barrel", -3, 1, -2).set("minecraft:lantern", -3, 2, -2);
		c.op("line", "minecraft:coarse_dirt", -1, -1, 4, -1, -1, 7).set("minecraft:gravel", 0, -1, 5).set("minecraft:gravel", -2, -1, 6);
		return c.p;
	}

	@Test
	void plainBoxScoresLowAndCompoundCottageScoresHigh() {
		Scenario sc = Scenarios.flat("flat_cottage", "cozy cottage", Kind.COTTAGE, Map.of());
		Plan box = new Plan();
		box.op("box", "minecraft:oak_planks", -3, 0, -3, 3, 0, 3).op("walls", "minecraft:oak_planks", -3, 1, -3, 3, 3, 3)
				.op("pillars", "minecraft:oak_log", -3, 1, -3, 3, 3, 3).gable(-4, -4, 4, 4, 4, "x", "minecraft:spruce_stairs", null)
				.op("box", "minecraft:air", 0, 1, 3, 0, 2, 3).set("minecraft:glass_pane", -3, 2, 0).set("minecraft:glass_pane", 3, 2, 0)
				.set("minecraft:lantern", 0, 1, 0);
		ScoreReport plain = VoxelScorer.score(sc, box.p, 1024, 10);
		ScoreReport rich = VoxelScorer.score(sc, cottage(), 1024, 10);
		assertTrue(cat(plain, "aesthetic") < 8, "plain " + cat(plain, "aesthetic") + " " + plain.stats());
		assertTrue(cat(rich, "aesthetic") >= 21, "rich " + cat(rich, "aesthetic") + " " + rich.stats() + " " + rich.diagnostics());
		assertTrue(cat(rich, "grounding") >= 14.5 && cat(rich, "function") >= 27, rich.stats() + " " + rich.diagnostics());
	}

	@Test
	void tightShelterCanEarnCraftWithinBudget() {
		Scenario sc = Scenarios.tightShelter();
		Plan c = new Plan();
		// 5x5 room on the grass: cobble plinth blended with smelted stone, plank walls between oak posts
		c.blendRing(-2, -2, 2, 2, 0, "minecraft:cobblestone", "minecraft:stone", "minecraft:cobblestone");
		c.op("walls", "minecraft:oak_planks", -2, 1, -2, 2, 2, 2);
		c.op("pillars", "minecraft:oak_log", -2, 1, -2, 2, 1, 2);
		// oak roof framed by cobblestone gable-edge trim, with one upside-down eave block under each edge step
		c.gable(-2, -3, 2, 3, 3, "z", "minecraft:oak_stairs", null);
		for (int z : new int[]{-3, 3}) {
			c.set("minecraft:cobblestone_stairs[facing=east]", -2, 3, z).set("minecraft:cobblestone_stairs[facing=west]", 2, 3, z);
			c.set("minecraft:cobblestone_stairs[facing=east]", -1, 4, z).set("minecraft:cobblestone_stairs[facing=west]", 1, 4, z);
		}
		c.set("minecraft:cobblestone_stairs[facing=west,half=top]", -1, 3, -3).set("minecraft:cobblestone_stairs[facing=east,half=top]", 1, 3, 3);
		c.op("box", "minecraft:air", 0, 0, 2, 0, 1, 2);
		c.set("minecraft:oak_door[facing=south,half=lower]", 0, 0, 2).set("minecraft:oak_door[facing=south,half=upper]", 0, 1, 2);
		c.set("minecraft:glass_pane", -2, 1, 0).set("minecraft:glass_pane", 2, 1, 0);
		c.set("minecraft:oak_trapdoor[facing=west,open=true]", -3, 1, -1).set("minecraft:oak_trapdoor[facing=east,open=true]", 3, 1, 1);
		// cobble lean-to woodshed post on the east side, roofed with a slab
		c.op("line", "minecraft:cobblestone", 4, 0, 0, 4, 1, 0).set("minecraft:cobblestone_slab", 4, 2, 0);
		c.set("minecraft:crafting_table", -1, 0, -1).set("minecraft:furnace", 1, 0, -1).set("minecraft:torch", 1, 0, 1).set("minecraft:torch", -1, 0, 1);
		ScoreReport r = VoxelScorer.score(sc, c.p, 1024, 10);
		assertTrue(cat(r, "budget") >= 9.5, "budget " + cat(r, "budget") + " " + r.diagnostics());
		assertTrue(cat(r, "aesthetic") >= 10, "aesthetic " + cat(r, "aesthetic") + " " + r.stats() + " " + r.diagnostics());
	}

	@Test
	void everyAdvertisedCraftableHasASurvivalCost() {
		Map<String, Integer> inv = Scenarios.tightShelter().context().inventoryBlocks();
		for (String id : Craftables.deriveSuggestions(inv).keySet()) {
			assertNotNull(VoxelScorer.unitCost(BlockInfo.name(id), inv), id + " is suggested to the model but the scorer can't price it");
		}
	}
}
