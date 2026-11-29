package com.sightbuild.eval;

import com.sightbuild.core.BuildPlan;
import com.sightbuild.eval.Scenarios.Scenario;
import com.sightbuild.eval.VoxelScorer.ScoreReport;
import org.junit.jupiter.api.Test;

import java.awt.image.BufferedImage;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * offline sanity checks proving the scorer rewards good builds and punishes each failure mode in the
 * category it belongs to. no network, so it stays inside the fast `gradle test` run.
 */
class EvalHarnessTest {
	private static final String EXAMPLE_BRIDGE = """
			{"name":"Arched Timber Footbridge","palette":{"C":"minecraft:cobblestone","P":"minecraft:oak_planks","S":"minecraft:oak_slab[type=bottom]","L":"minecraft:oak_log","F":"minecraft:oak_fence","T":"minecraft:lantern"},
			 "ops":[
			  {"type":"pillars","block":"C","x1":-3,"y1":-3,"z1":-1,"x2":3,"y2":0,"z2":1},
			  {"type":"box","block":"S","x1":-5,"y1":0,"z1":-1,"x2":-4,"y2":0,"z2":1},
			  {"type":"box","block":"S","x1":4,"y1":0,"z1":-1,"x2":5,"y2":0,"z2":1},
			  {"type":"box","block":"P","x1":-3,"y1":0,"z1":-1,"x2":3,"y2":0,"z2":1},
			  {"type":"box","block":"S","x1":-2,"y1":1,"z1":-1,"x2":2,"y2":1,"z2":1},
			  {"type":"line","block":"F","x1":-3,"y1":1,"z1":-1,"x2":3,"y2":1,"z2":-1},
			  {"type":"line","block":"F","x1":-3,"y1":1,"z1":1,"x2":3,"y2":1,"z2":1},
			  {"type":"pillars","block":"L","x1":-4,"y1":0,"z1":-1,"x2":4,"y2":1,"z2":1},
			  {"type":"set","block":"T","x":-4,"y":2,"z":-1},{"type":"set","block":"T","x":4,"y":2,"z":1}]}
			""";

	/** literal copy of SYSTEM_PROMPT example 1 as shipped in v0.1.2. */
	private static final String PROMPT_EXAMPLE_1_V012 = """
{
"name": "Timber Beachside Cabin",
"summary": "Elevated oak-and-spruce cottage on log stilts with a wraparound porch, overhanging spruce gable roof, and clean furnished interior.",
"palette": {
"L": "minecraft:oak_log",
"P": "minecraft:oak_planks",
"S": "minecraft:spruce_planks",
"F": "minecraft:oak_fence",
"G": "minecraft:glass_pane",
"T": "minecraft:lantern",
"D": "minecraft:oak_door[facing=south,half=lower]",
"U": "minecraft:oak_door[facing=south,half=upper]",
"A": "minecraft:air"
},
"ops": [
{"type": "pillars", "block": "L", "x1": -4, "y1": -3, "z1": -3, "x2": 4, "y2": 0, "z2": 4},
{"type": "box", "block": "S", "x1": -4, "y1": 0, "z1": -3, "x2": 4, "y2": 0, "z2": 4},
{"type": "box", "block": "P", "x1": -3, "y1": 0, "z1": -2, "x2": 3, "y2": 0, "z2": 2},
{"type": "walls", "block": "P", "x1": -3, "y1": 1, "z1": -2, "x2": 3, "y2": 3, "z2": 2},
{"type": "pillars", "block": "L", "x1": -3, "y1": 1, "z1": -2, "x2": 3, "y2": 3, "z2": 2},
{"type": "gable_roof", "x1": -4, "z1": -3, "x2": 4, "z2": 3, "y": 4, "axis": "x", "stairBlock": "minecraft:spruce_stairs", "ridgeBlock": "minecraft:spruce_slab", "gableBlock": "P"},
{"type": "line", "block": "F", "x1": -4, "y1": 1, "z1": 4, "x2": -1, "y2": 1, "z2": 4},
{"type": "line", "block": "F", "x1": 1, "y1": 1, "z1": 4, "x2": 4, "y2": 1, "z2": 4},
{"type": "set", "block": "T", "x": -1, "y": 2, "z": 4},
{"type": "set", "block": "T", "x": 1, "y": 2, "z": 4},
{"type": "set", "block": "D", "x": 0, "y": 1, "z": 2},
{"type": "set", "block": "U", "x": 0, "y": 2, "z": 2},
{"type": "line", "block": "G", "x1": -2, "y1": 2, "z1": -2, "x2": 2, "y2": 2, "z2": -2},
{"type": "set", "block": "minecraft:crafting_table", "x": -2, "y": 1, "z": -1},
{"type": "set", "block": "minecraft:barrel[facing=up]", "x": -1, "y": 1, "z": -1},
{"type": "set", "block": "minecraft:lantern[hanging=true]", "x": 0, "y": 3, "z": 0}
]
}
			""";

	/** literal copy of SYSTEM_PROMPT example 2 as shipped in v0.1.3. */
	private static final String PROMPT_EXAMPLE_2_V013 = """
{
"name": "Arched Timber Footbridge",
"summary": "Arched oak footbridge spanning East-West from shore to shore: a 5-wide deck with a 3-wide walkway between full-length fence railings, stone-brick piers standing on the riverbed, slab approaches and lantern-topped log posts.",
"palette": {
"B": "minecraft:stone_bricks",
"P": "minecraft:oak_planks",
"S": "minecraft:oak_slab[type=bottom]",
"L": "minecraft:oak_log",
"F": "minecraft:oak_fence",
"T": "minecraft:lantern"
},
"ops": [
{"type": "pillars", "block": "B", "x1": -2, "y1": -4, "z1": -2, "x2": 2, "y2": -1, "z2": 2},
{"type": "box", "block": "S", "x1": -5, "y1": 0, "z1": -1, "x2": -5, "y2": 0, "z2": 1},
{"type": "box", "block": "S", "x1": 5, "y1": 0, "z1": -1, "x2": 5, "y2": 0, "z2": 1},
{"type": "box", "block": "P", "x1": -4, "y1": 0, "z1": -2, "x2": 4, "y2": 0, "z2": 2},
{"type": "box", "block": "S", "x1": -1, "y1": 1, "z1": -1, "x2": 1, "y2": 1, "z2": 1},
{"type": "line", "block": "F", "x1": -4, "y1": 1, "z1": -2, "x2": 4, "y2": 1, "z2": -2},
{"type": "line", "block": "F", "x1": -4, "y1": 1, "z1": 2, "x2": 4, "y2": 1, "z2": 2},
{"type": "line", "block": "F", "x1": -1, "y1": 2, "z1": -2, "x2": 1, "y2": 2, "z2": -2},
{"type": "line", "block": "F", "x1": -1, "y1": 2, "z1": 2, "x2": 1, "y2": 2, "z2": 2},
{"type": "pillars", "block": "L", "x1": -4, "y1": 1, "z1": -2, "x2": 4, "y2": 2, "z2": 2},
{"type": "set", "block": "T", "x": -4, "y": 3, "z": -2},
{"type": "set", "block": "T", "x": 4, "y": 3, "z": -2},
{"type": "set", "block": "T", "x": -4, "y": 3, "z": 2},
{"type": "set", "block": "T", "x": 4, "y": 3, "z": 2}
]
}
			""";

	private static final String GOOD_ROOM = """
			{"name":"Cabin","palette":{"P":"minecraft:oak_planks","L":"minecraft:oak_log","C":"minecraft:cobblestone"},
			 "ops":[
			  {"type":"box","block":"C","x1":-3,"y1":-1,"z1":-3,"x2":3,"y2":-1,"z2":3},
			  {"type":"walls","block":"P","x1":-3,"y1":0,"z1":-3,"x2":3,"y2":2,"z2":3},
			  {"type":"pillars","block":"L","x1":-3,"y1":0,"z1":-3,"x2":3,"y2":2,"z2":3},
			  {"type":"gable_roof","x1":-4,"z1":-4,"x2":4,"z2":4,"y":3,"axis":"x","stairBlock":"minecraft:spruce_stairs","gableBlock":"P"},
			  {"type":"box","block":"minecraft:air","x1":0,"y1":0,"z1":3,"x2":0,"y2":1,"z2":3},
			  {"type":"set","block":"minecraft:glass_pane","x":-3,"y":1,"z":0},{"type":"set","block":"minecraft:glass_pane","x":3,"y":1,"z":0},
			  {"type":"set","block":"minecraft:crafting_table","x":-2,"y":0,"z":-2},
			  {"type":"set","block":"minecraft:lantern[hanging=true]","x":0,"y":2,"z":0}]}
			""";

	private static BuildPlan plan(String json) {
		Result<BuildPlan> r = EvalRunner.parsePlan(json);
		assertInstanceOf(Result.Ok.class, r);
		return ((Result.Ok<BuildPlan>) r).value();
	}

	private static double cat(ScoreReport r, String name) {
		return r.categories().stream().filter(c -> c.name().equals(name)).findFirst().map(VoxelScorer.Category::score).orElse(-1.0);
	}

	@Test
	void promptExampleBridgeCrossesTheChannel() {
		Scenario sc = Scenarios.bridgeNs();
		ScoreReport r = VoxelScorer.score(sc, plan(EXAMPLE_BRIDGE), 1024, 10);
		assertEquals(true, r.stats().get("bridgeCrossed"));
		assertTrue(cat(r, "function") >= 20, "function " + cat(r, "function"));
		assertTrue(cat(r, "grounding") >= 14);
	}

	@Test
	void v013PromptBridgeExampleIsAFullScoreCrossing() {
		ScoreReport r = VoxelScorer.score(Scenarios.bridgeNs(), plan(PROMPT_EXAMPLE_2_V013), 1024, 10);
		assertEquals(true, r.stats().get("bridgeCrossed"));
		assertTrue((double) r.stats().get("bridgeDeckWidth") >= 3, r.stats().toString());
		assertEquals(r.stats().get("pierColumns"), r.stats().get("piersOnBed"));
		assertTrue((double) r.stats().get("legacyTotal") >= 95, r.stats().get("legacyTotal") + " " + r.diagnostics());
	}

	@Test
	void parallelBridgeFailsTheCrossing() {
		String json = """
				{"name":"Pier","ops":[{"type":"box","block":"minecraft:oak_planks","x1":-1,"y1":-1,"z1":-7,"x2":1,"y2":-1,"z2":7}]}
				""";
		ScoreReport r = VoxelScorer.score(Scenarios.bridgeNs(), plan(json), 1024, 10);
		assertEquals(false, r.stats().get("bridgeCrossed"));
		assertTrue(cat(r, "function") < 12);
	}

	@Test
	void wallsRoomIsWalkableAndHollowBoxRoomIsNot() {
		Scenario sc = Scenarios.tightShelter();
		ScoreReport good = VoxelScorer.score(sc, plan(GOOD_ROOM), 1024, 10);
		assertEquals(true, good.stats().get("doorway"));
		assertTrue((double) good.stats().get("roomWalkRatio") >= 0.9, good.diagnostics().toString());
		assertTrue(cat(good, "function") >= 25, good.diagnostics().toString());

		String hollow = GOOD_ROOM.replace("\"type\":\"walls\",\"block\":\"P\",\"x1\":-3,\"y1\":0", "\"type\":\"hollow_box\",\"block\":\"P\",\"x1\":-3,\"y1\":0");
		ScoreReport bad = VoxelScorer.score(sc, plan(hollow), 1024, 10);
		assertTrue(cat(bad, "function") < cat(good, "function") - 8, cat(bad, "function") + " vs " + cat(good, "function") + " " + bad.stats() + " " + good.stats());
		assertEquals(cat(good, "grounding"), cat(bad, "grounding"));
	}

	@Test
	void v012PromptExampleGableIsClosedByTheRoofPrimitive() {
		ScoreReport r = VoxelScorer.score(Scenarios.beachHut(), plan(PROMPT_EXAMPLE_1_V012), 1024, 10);
		// v0.1.2 left the gable end open at the eave layer (leak at y=4); the primitive now fills it
		assertEquals(null, r.stats().get("roomLeakY"), r.diagnostics().toString());
		assertEquals(true, r.stats().get("doorway"));
		// the hanging lantern at (0,3,0) has no ceiling block above it
		assertTrue((int) r.stats().get("unsupportedAttachables") + (int) r.stats().get("floatingBlocks") >= 1, r.diagnostics().toString());
	}

	@Test
	void oneWideOpenWindowIsNotALeak() {
		String json = GOOD_ROOM.replace("minecraft:glass_pane", "minecraft:air");
		ScoreReport r = VoxelScorer.score(Scenarios.tightShelter(), plan(json), 1024, 10);
		assertEquals(true, r.stats().get("doorway"));
		assertTrue(r.diagnostics().stream().noneMatch(d -> d.contains("open to the outside at y=1")), r.diagnostics().toString());
	}

	@Test
	void floatingBuildLosesGroundingOnly() {
		String json = """
				{"name":"Sky deck","ops":[{"type":"box","block":"minecraft:oak_planks","x1":-2,"y1":6,"z1":-2,"x2":2,"y2":6,"z2":2}]}
				""";
		ScoreReport r = VoxelScorer.score(Scenarios.tightShelter(), plan(json), 1024, 10);
		assertTrue(cat(r, "grounding") < 1, "grounding " + cat(r, "grounding"));
	}

	@Test
	void budgetPunishesUnaffordableMaterials() {
		String json = """
				{"name":"Brick","ops":[{"type":"box","block":"minecraft:stone_bricks","x1":-3,"y1":-1,"z1":-3,"x2":3,"y2":2,"z2":3}]}
				""";
		ScoreReport r = VoxelScorer.score(Scenarios.tightShelter(), plan(json), 1024, 10);
		assertTrue(cat(r, "budget") < 1);
		String affordable = """
				{"name":"Hut","ops":[{"type":"box","block":"minecraft:cobblestone","x1":-2,"y1":-1,"z1":-2,"x2":2,"y2":-1,"z2":2},
				 {"type":"walls","block":"minecraft:oak_planks","x1":-2,"y1":0,"z1":-2,"x2":2,"y2":1,"z2":2},
				 {"type":"set","block":"minecraft:furnace","x":0,"y":0,"z":0},{"type":"set","block":"minecraft:torch","x":1,"y":0,"z":1}]}
				""";
		ScoreReport ok = VoxelScorer.score(Scenarios.tightShelter(), plan(affordable), 1024, 10);
		assertEquals(10.0, cat(ok, "budget"), ok.diagnostics().toString());
	}

	@Test
	void invalidJsonIsAValueNotAnException() {
		assertInstanceOf(Result.Err.class, EvalRunner.parsePlan("{ not json"));
	}

	@Test
	void rendersIsometricPng() {
		Scenario sc = Scenarios.neighborForge();
		ScoreReport r = VoxelScorer.score(sc, plan(GOOD_ROOM), 1024, 10);
		BufferedImage img = IsoRenderer.render(sc.terrain(), r.blocks(), r.cutawayY(), "test", "sub");
		assertTrue(img.getWidth() > 600);
		Result<Path> out = EvalIo.writePng(img, Path.of("build/eval-test/forge.png"));
		assertInstanceOf(Result.Ok.class, out);
		assertFalse(r.diagnostics().isEmpty());
	}
}
