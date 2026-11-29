package com.sightbuild.core;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class BuildPlanTest {

	@Test
	void compilesPrimitivesAndAuditsInventory() {
		String json = """
				```json
				{
				  "name": "Cliff Watchpost",
				  "summary": "Compact stone post adapted to the slope.",
				  "palette": {
				    "C": "minecraft:cobblestone",
				    "P": "minecraft:oak_planks",
				    "A": "minecraft:air"
				  },
				  "ops": [
				    {"type": "box", "block": "C", "x1": 0, "y1": 0, "z1": 0, "x2": 2, "y2": 0, "z2": 2},
				    {"type": "hollow_box", "block": "P", "x1": 0, "y1": 1, "z1": 0, "x2": 2, "y2": 2, "z2": 2},
				    {"type": "set", "block": "A", "x": 1, "y": 1, "z": 2}
				  ]
				}
				```
				""";

		BuildPlan plan = BuildPlan.fromJson(json);
		BuildPlan.CompiledPlan compiled = plan.compile(256, 12);

		assertEquals("Cliff Watchpost", compiled.name());
		// 9 floor blocks + (18 - 0 hollow? 3x2x3 has no interior since y has only 2 layers!) = 27 - 1 carved = 26
		assertEquals(26, compiled.blocks().size());
		assertEquals(9, compiled.requiredBaseBlocks().get("minecraft:cobblestone"));
		assertEquals(17, compiled.requiredBaseBlocks().get("minecraft:oak_planks"));

		BuildPlan.MaterialAudit audit = compiled.audit(Map.of(
				"minecraft:cobblestone", 20,
				"minecraft:oak_planks", 10
		));
		assertFalse(audit.isFullyAffordable());
		assertEquals(9, audit.have().get("minecraft:cobblestone"));
		assertEquals(10, audit.have().get("minecraft:oak_planks"));
		assertEquals(7, audit.missing().get("minecraft:oak_planks"));
		assertFalse(audit.missing().containsKey("minecraft:cobblestone"));
	}

	@Test
	void demoHutAdaptsToSlopeAndInventory() {
		int[][] heightmap = new int[5][5];
		String[][] surface = new String[5][5];
		for (int x = 0; x < 5; x++) {
			for (int z = 0; z < 5; z++) {
				heightmap[x][z] = (x == 0) ? -2 : 0;
				surface[x][z] = "grass_block";
			}
		}
		BuildContext ctx = new BuildContext(
				10, 64, 20, 0, 0, 4, "NORTH", "minecraft:plains", "minecraft:overworld",
				2, heightmap, surface, new int[5][5], List.of(),
				Map.of("minecraft:spruce_planks", 64, "minecraft:cobblestone", 64),
				Map.of(), null
		);

		BuildPlan demo = BuildPlan.createDemoHut(ctx);
		BuildPlan.CompiledPlan compiled = demo.compile(256, 12);
		assertTrue(compiled.blocks().containsKey(new BuildPlan.RelPos(-2, -2, -2)));
		String prompt = ctx.toPromptText("watchtower", 256);
		assertTrue(prompt.contains("minecraft:spruce_planks: 64"));
		assertTrue(prompt.contains("2D TOP-DOWN TERRAIN & WATER MAP"));
	}

	@Test
	void wallsLeavesInteriorOpenAndGableRoofOrientsStairs() {
		String json = """
				{
				  "name": "Cabin",
				  "palette": {"P": "minecraft:oak_planks", "L": "minecraft:oak_log"},
				  "ops": [
				    {"type": "box", "block": "P", "x1": -2, "y1": 0, "z1": -2, "x2": 2, "y2": 0, "z2": 2},
				    {"type": "walls", "block": "P", "x1": -2, "y1": 1, "z1": -2, "x2": 2, "y2": 3, "z2": 2},
				    {"type": "pillars", "block": "L", "x1": -2, "y1": 1, "z1": -2, "x2": 2, "y2": 3, "z2": 2},
				    {"type": "gable_roof", "x1": -3, "z1": -3, "x2": 3, "z2": 3, "y": 4, "axis": "x", "stairBlock": "minecraft:spruce_stairs", "ridgeBlock": "minecraft:spruce_slab", "gableBlock": "P"}
				  ]
				}
				""";
		BuildPlan.CompiledPlan compiled = BuildPlan.fromJson(json).compile(512, 12);
		// Interior at (0, 1, 0) must be completely open (no double floor!)
		assertFalse(compiled.blocks().containsKey(new BuildPlan.RelPos(0, 1, 0)));
		// Floor at (0, 0, 0) exists
		assertEquals("minecraft:oak_planks", compiled.blocks().get(new BuildPlan.RelPos(0, 0, 0)));
		// Corner pillar overrides wall
		assertEquals("minecraft:oak_log", compiled.blocks().get(new BuildPlan.RelPos(-2, 2, -2)));
		// Gable roof stairs face south on minZ side and north on maxZ side, ridge slab at center
		assertEquals("minecraft:spruce_stairs[facing=south]", compiled.blocks().get(new BuildPlan.RelPos(0, 4, -3)));
		assertEquals("minecraft:spruce_stairs[facing=north]", compiled.blocks().get(new BuildPlan.RelPos(0, 4, 3)));
		assertEquals("minecraft:spruce_slab", compiled.blocks().get(new BuildPlan.RelPos(0, 7, 0)));
	}

	@Test
	void parsesClaudeSseStreamAndTracksLiveProgress() {
		List<String> sse = List.of(
				"event: message_start",
				"data: {\"type\":\"message_start\",\"message\":{\"id\":\"msg_1\"}}",
				"event: content_block_start",
				"data: {\"type\":\"content_block_start\",\"index\":0,\"content_block\":{\"type\":\"thinking\",\"thinking\":\"\"}}",
				"event: content_block_delta",
				"data: {\"type\":\"content_block_delta\",\"index\":0,\"delta\":{\"type\":\"thinking_delta\",\"thinking\":\"Checking slope...\"}}",
				"event: content_block_start",
				"data: {\"type\":\"content_block_start\",\"index\":1,\"content_block\":{\"type\":\"text\",\"text\":\"\"}}",
				"event: content_block_delta",
				"data: {\"type\":\"content_block_delta\",\"index\":1,\"delta\":{\"type\":\"text_delta\",\"text\":\"{\\\"name\\\":\\\"Beach Hut\\\",\\\"palette\\\":{\\\"P\\\":\\\"minecraft:oak_planks\\\"},\\\"ops\\\":[{\\\"type\\\":\\\"set\\\",\\\"block\\\":\\\"P\\\",\\\"x\\\":0,\\\"y\\\":0,\\\"z\\\":0}]}\"}}",
				"event: message_delta",
				"data: {\"type\":\"message_delta\",\"delta\":{\"stop_reason\":\"end_turn\"}}"
		);

		List<String> stages = new java.util.ArrayList<>();
		ClaudeBuildClient.StreamResult res = ClaudeBuildClient.parseSseStream(sse.stream(),
				(stage, detail, chars, ops, name) -> stages.add(stage));

		assertEquals("Beach Hut", res.detectedName());
		assertEquals(1, res.opsDetected());
		assertEquals("end_turn", res.stopReason());
		assertTrue(res.thinkingChars() > 0);
		assertTrue(stages.contains("Claude is thinking"));
		assertTrue(stages.contains("Designing blueprint"));

		BuildPlan plan = BuildPlan.fromJson(res.text());
		assertEquals("Beach Hut", plan.name);
		assertEquals(1, plan.compile(256, 12).blocks().size());
	}

	private static BuildPlan.CompiledPlan compile(String json) {
		return BuildPlan.fromJson(json).compile(4096, 12);
	}

	@Test
	void mixResolvesDeterministicallyAndAuditsResolvedBlocks() {
		String json = """
				{"palette": {"S": "mix(minecraft:stone_bricks:5,minecraft:cobblestone:3,andesite:2)"},
				 "ops": [{"type": "box", "block": "S", "x1": -5, "y1": 0, "z1": -5, "x2": 5, "y2": 2, "z2": 5}]}
				""";
		BuildPlan.CompiledPlan a = compile(json), b = compile(json);
		assertEquals(a.blocks(), b.blocks());
		assertEquals(363, a.blocks().size());
		Map<String, Integer> req = a.requiredBaseBlocks();
		assertEquals(3, req.size(), req.toString());
		int bricks = req.get("minecraft:stone_bricks"), cobble = req.get("minecraft:cobblestone"), andesite = req.get("minecraft:andesite");
		assertEquals(363, bricks + cobble + andesite);
		// weights 5:3:2 should land roughly in proportion
		assertTrue(bricks > cobble && cobble > andesite, req.toString());
		assertTrue(a.blocks().values().stream().noneMatch(v -> v.contains("mix(")));
	}

	@Test
	void mixNeverLeaksIntoCompiledStatesAcrossEveryOpType() {
		String m = "mix(minecraft:oak_planks:2,minecraft:spruce_planks:1)";
		String st = "mix(minecraft:deepslate_tile_stairs:3,minecraft:cobbled_deepslate_stairs:2)";
		String json = """
				{"palette": {"M": "%s", "R": "%s", "A": "mix(minecraft:air:1,minecraft:moss_block:1)"},
				 "ops": [
				  {"type": "set", "block": "M", "x": 0, "y": 0, "z": 0},
				  {"type": "box", "block": "M", "x1": 1, "y1": 0, "z1": 1, "x2": 2, "y2": 1, "z2": 2},
				  {"type": "walls", "block": "M", "x1": -3, "y1": 0, "z1": -3, "x2": 3, "y2": 2, "z2": 3},
				  {"type": "hollow_box", "block": "M", "x1": 5, "y1": 0, "z1": 5, "x2": 7, "y2": 2, "z2": 7},
				  {"type": "pillars", "block": "M", "x1": -6, "y1": 0, "z1": -6, "x2": -5, "y2": 2, "z2": -5},
				  {"type": "line", "block": "M", "x1": -8, "y1": 0, "z1": 0, "x2": -8, "y2": 4, "z2": 0},
				  {"type": "cylinder", "block": "M", "x": 8, "y": 0, "z": -8, "radius": 1, "height": 3},
				  {"type": "box", "block": "A", "x1": -9, "y1": -1, "z1": -9, "x2": -7, "y2": -1, "z2": -7},
				  {"type": "gable_roof", "x1": -4, "z1": -4, "x2": 4, "z2": 4, "y": 3, "axis": "x", "stairBlock": "R"},
				  {"type": "lean_to_roof", "x1": 4, "z1": -2, "x2": 7, "z2": 2, "y": 3, "facing": "east", "stairBlock": "R", "trimStairBlock": "minecraft:spruce_stairs"}
				 ]}
				""".formatted(m, st);
		BuildPlan.CompiledPlan c = compile(json);
		assertTrue(c.blocks().values().stream().noneMatch(v -> v.contains("mix(") || v.contains("(") || v.contains(")")), c.blocks().values().toString());
		assertTrue(c.requiredBaseBlocks().keySet().stream().noneMatch(k -> k.contains("mix")), c.requiredBaseBlocks().toString());
		// derived ridge slabs and gable fill come from the mixed stair materials
		assertTrue(c.requiredBaseBlocks().containsKey("minecraft:deepslate_tile_slab") || c.requiredBaseBlocks().containsKey("minecraft:cobbled_deepslate_slab"));
		assertTrue(c.requiredBaseBlocks().containsKey("minecraft:deepslate_tiles") || c.requiredBaseBlocks().containsKey("minecraft:cobbled_deepslate"));
		// the air entry in a mix carves cells instead of placing air blocks
		assertFalse(c.requiredBaseBlocks().containsKey("minecraft:air"));
		long moss = c.blocks().values().stream().filter(v -> v.equals("minecraft:moss_block")).count();
		assertTrue(moss > 0 && moss < 9, "moss " + moss);
	}

	@Test
	void mixEntrySuffixesMergeWithRoofFacing() {
		String json = """
				{"ops": [{"type": "gable_roof", "x1": -2, "z1": -2, "x2": 2, "z2": 2, "y": 3, "axis": "x",
				  "stairBlock": "mix(minecraft:oak_stairs[waterlogged=false,facing=north]:1)"}]}
				""";
		String st = compile(json).blocks().get(new BuildPlan.RelPos(0, 3, -2));
		assertEquals("minecraft:oak_stairs[waterlogged=false,facing=south]", st);
		assertEquals("minecraft:a[x=2,y=3]", BuildPlan.withProps("minecraft:a[x=1]", "x=2,y=3"));
	}

	@Test
	void malformedMixIsSkippedNotThrown() {
		String json = """
				{"ops": [{"type": "box", "block": "mix()", "x1": 0, "y1": 0, "z1": 0, "x2": 1, "y2": 1, "z2": 1},
				         {"type": "box", "block": "mix(minecraft:stone:0)", "x1": 0, "y1": 0, "z1": 0, "x2": 1, "y2": 1, "z2": 1},
				         {"type": "set", "block": "minecraft:stone", "x": 5, "y": 0, "z": 5}]}
				""";
		assertEquals(1, compile(json).blocks().size());
	}

	@Test
	void gableRoofTrimsEdgesAndTucksEaveTrimByDefault() {
		String json = """
				{"ops": [{"type": "gable_roof", "x1": -3, "z1": -3, "x2": 3, "z2": 3, "y": 4, "axis": "x",
				  "stairBlock": "minecraft:deepslate_tile_stairs", "trimStairBlock": "minecraft:spruce_stairs"}]}
				""";
		Map<BuildPlan.RelPos, String> b = compile(json).blocks();
		// body vs trimmed gable edges
		assertEquals("minecraft:deepslate_tile_stairs[facing=south]", b.get(new BuildPlan.RelPos(0, 4, -3)));
		assertEquals("minecraft:spruce_stairs[facing=south]", b.get(new BuildPlan.RelPos(-3, 4, -3)));
		assertEquals("minecraft:spruce_stairs[facing=north]", b.get(new BuildPlan.RelPos(3, 5, 2)));
		assertEquals("minecraft:spruce_slab", b.get(new BuildPlan.RelPos(3, 7, 0)));
		assertEquals("minecraft:deepslate_tile_slab", b.get(new BuildPlan.RelPos(0, 7, 0)));
		// eave trim (absent from the op, so on by default): upside-down stairs under the overhanging edge steps
		assertEquals("minecraft:spruce_stairs[facing=north,half=top]", b.get(new BuildPlan.RelPos(-3, 4, -2)));
		assertEquals("minecraft:spruce_stairs[facing=south,half=top]", b.get(new BuildPlan.RelPos(3, 5, 1)));
		assertFalse(b.containsKey(new BuildPlan.RelPos(-3, 3, -3)), "no trim below the lowest eave");
		// closed gable defaults to the body material
		assertEquals("minecraft:deepslate_tiles", b.get(new BuildPlan.RelPos(-2, 4, 0)));

		String off = json.replace("\"axis\": \"x\",", "\"axis\": \"x\", \"eaveTrim\": false,");
		Map<BuildPlan.RelPos, String> b2 = compile(off).blocks();
		assertFalse(b2.containsKey(new BuildPlan.RelPos(-3, 4, -2)));
		assertTrue(b2.values().stream().noneMatch(v -> v.contains("half=top")));
	}

	@Test
	void leanToRoofSlopesDownTowardItsFacingSide() {
		// facing = the low eave side: a south-facing lean-to starts at y on z2 and climbs one per row toward z1
		String json = """
				{"ops": [{"type": "lean_to_roof", "x1": -2, "z1": -2, "x2": 2, "z2": 0, "y": 3, "facing": "south",
				  "stairBlock": "minecraft:oak_stairs", "trimStairBlock": "minecraft:dark_oak_stairs"}]}
				""";
		Map<BuildPlan.RelPos, String> b = compile(json).blocks();
		assertEquals("minecraft:oak_stairs[facing=north]", b.get(new BuildPlan.RelPos(0, 3, 0)));
		assertEquals("minecraft:oak_stairs[facing=north]", b.get(new BuildPlan.RelPos(0, 4, -1)));
		assertEquals("minecraft:oak_stairs[facing=north]", b.get(new BuildPlan.RelPos(0, 5, -2)));
		assertEquals("minecraft:dark_oak_stairs[facing=north]", b.get(new BuildPlan.RelPos(-2, 5, -2)));
		// eave trim under the side edges faces downhill
		assertEquals("minecraft:dark_oak_stairs[facing=south,half=top]", b.get(new BuildPlan.RelPos(2, 4, -2)));
		// side triangles closed 1 block in from each edge with the stair's full block
		assertEquals("minecraft:oak_planks", b.get(new BuildPlan.RelPos(-1, 3, -1)));
		assertEquals("minecraft:oak_planks", b.get(new BuildPlan.RelPos(1, 4, -2)));
		assertFalse(b.containsKey(new BuildPlan.RelPos(0, 3, -1)), "the middle stays open under the roof");

		String west = """
				{"ops": [{"type": "lean_to_roof", "x1": 0, "z1": 0, "x2": 1, "z2": 2, "y": 1, "facing": "west", "stairBlock": "minecraft:oak_stairs", "gableBlock": "minecraft:air"}]}
				""";
		Map<BuildPlan.RelPos, String> w = compile(west).blocks();
		assertEquals("minecraft:oak_stairs[facing=east]", w.get(new BuildPlan.RelPos(0, 1, 1)));
		assertEquals("minecraft:oak_stairs[facing=east]", w.get(new BuildPlan.RelPos(1, 2, 1)));
		assertTrue(w.values().stream().allMatch(v -> v.startsWith("minecraft:oak_stairs")), "air gable leaves the sides open");
	}

	@Test
	void placedLeavesArePersistent() {
		String json = """
				{"ops": [{"type": "set", "block": "minecraft:azalea_leaves", "x": 0, "y": 0, "z": 0},
				         {"type": "set", "block": "minecraft:oak_leaves[persistent=false]", "x": 1, "y": 0, "z": 0}]}
				""";
		Map<BuildPlan.RelPos, String> b = compile(json).blocks();
		assertEquals("minecraft:azalea_leaves[persistent=true]", b.get(new BuildPlan.RelPos(0, 0, 0)));
		assertEquals("minecraft:oak_leaves[persistent=false]", b.get(new BuildPlan.RelPos(1, 0, 0)));
	}
}
