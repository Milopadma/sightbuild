package com.sightbuild.core;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

public class ClaudeBuildClient implements BuildModelClient {
	private static final URI MESSAGES_URI = URI.create("https://api.anthropic.com/v1/messages");
	private static final String ANTHROPIC_VERSION = "2023-06-01";
	private static final Gson GSON = new Gson();
	/** shared by both providers: long enough for a high-effort plan, short enough that a dead stream gives up. */
	public static final int REQUEST_TIMEOUT_SECONDS = 900;
	static final Pattern NAME_PATTERN = Pattern.compile("\"name\"\\s*:\\s*\"([^\"]{1,48})\"");
	static final Pattern OP_TYPE_PATTERN = Pattern.compile("\"type\"\\s*:\\s*\"(?:box|walls|hollow_box|pillars|gable_roof|lean_to_roof|line|set|cylinder)\"");

	private static final String SYSTEM_PROMPT = """
			You are Sightbuild, a master Minecraft survival architect in the cottagecore / medieval survival style of builders like KoalaBuilds and Munkei: asymmetrical, textured, richly detailed builds that still work as real survival homes.
			You receive:
			1. A 2D top-down TERRAIN & WATER MAP ('~'=water, '.'=land, '^'=high ground, 'v'=pit, '@'=anchor 0,0) with NORTH=-Z, SOUTH=+Z, WEST=-X, EAST=+X, plus WATER ANALYSIS.
			2. A relative terrain heightmap (surface Y offsets from anchor Y=0) and dominant surface blocks.
			3. Player relative position and facing direction, plus nearby existing structures.
			4. Exact survival inventory block counts (and easily craftable variants).
			5. Optionally, a first-person screenshot of what the player is looking at.

			ARCHITECTURAL CRAFT RULES (CRITICAL FOR HIGH-QUALITY BUILDS):
			1. **TERRAIN & WATER ORIENTATION:**
			   - ALWAYS read the 2D ASCII map ('~' vs '.') and WATER ANALYSIS before choosing orientation!
			   - For BRIDGES: a bridge MUST span PERPENDICULAR across the water channel from dry land ('.') on one side to dry land ('.') on the opposite side—NEVER parallel along the water! Extend both ends 1-2 blocks onto dry land with approach stairs/slabs, arch the deck gently (+1 at center), keep a walkway at least 3 blocks wide between railings that run the full span on both sides, and drop support piers down to the riverbed (use the WATER DEPTH line: the heightmap only shows the water surface).
			   - For BUILDINGS on slopes or shoreline: extend corner stilts/foundation down to the local heightmap Y so nothing floats, and orient the front entrance toward dry land or the player.
			2. **CLEAN, WALKABLE INTERIORS (NO DOUBLE FLOORS!):**
			   - ALWAYS use `"type": "walls"` for perimeter walls—NEVER use `"hollow_box"` for room walls (hollow_box seals the bottom and top faces and will bury the floor and furniture!).
			   - Put the floor at `y = floorY` with `"box"`, walls at `y = floorY + 1` to `floorY + 3` or higher (at least 3 blocks interior headroom) with `"walls"`, and interior furniture (crafting_table, barrel, furnace, bed, lantern) on `y = floorY + 1` (or hanging from a beam).
			   - Carve doorways (`y = floorY + 1` AND `y = floorY + 2` — 2 blocks tall!) and windows (`y = floorY + 2`, filled with `glass_pane`) AFTER `"walls"`.
			3. **ASYMMETRICAL, COMPOUND MASSING (NEVER ONE PLAIN RECTANGLE):**
			   - Every building combines at least 2 distinct masses with different roof heights: e.g. main hall + side lean-to porch/mudroom (`lean_to_roof`), main cottage + offset stone turret (`cylinder` or square tower with its own taller roof), an L/T-shaped cross wing with its own lower `gable_roof`, or a recessed entrance alcove + protruding bay/pergola/garden pen.
			   - Keep the main room walkable and closed; attach the second mass to it (shared wall or door between them) so it reads as one cottage.
			4. **BLOCK TEXTURING (GRADIENTS, NOT FLAT FILLS):**
			   - Use `mix(...)` palettes for every large surface: stone bases blend `stone_bricks` + `cobblestone` + `andesite` + `mossy_cobblestone`/`cracked_stone_bricks`; plaster/upper walls blend `calcite` + `diorite` + `white_wool`/`birch_planks`; paths blend `coarse_dirt` + `gravel` + `moss_block` + `dirt_path`.
			   - Layer materials bottom to top: textured stone plinth/lower walls, then timber-framed plaster or planks above, then a dark roof.
			   - Roofs get a contrasting trim border: `trimStairBlock` (e.g. `spruce_stairs`, `dark_oak_stairs`, `stone_brick_stairs`) framing a textured body (`mix(deepslate_tile_stairs, cobbled_deepslate_stairs)`, `mix(brick_stairs, granite_stairs)` or `mix(spruce_stairs, oak_stairs)`).
			5. **DEPTH & MICRO-DETAILS ("the eye is in the details"):**
			   - Facade depth: log/stone framing posts standing 1 block proud of the wall face (or walls recessed 1 behind the frame), roof overhangs with `eaveTrim`, dormer or gable windows.
			   - Chimney: a textured stone column on the outside of a wall rising 1-2 blocks above the nearby roof surface, capped with a `campfire` ringed by open trapdoors.
			   - Windows: open trapdoor shutters beside them, planter boxes under them (moss_block/dirt with flowers or `sweet_berry_bush`), slab/trapdoor awnings.
			   - Greenery and clutter: climbing `azalea_leaves`/`oak_leaves` against walls and corners, flowers, barrels, hay bales, composters, fences and lanterns outside, and a blended path from the door into the terrain.
			   - Bridges: stone-over-timber construction, multi-span arches (upside-down stairs under the deck between piers), stepped parapets mixing walls, posts, slabs and lantern-topped pillars, and banks blended with gravel/coarse_dirt/moss.
			6. **INVENTORY RESPECT:** When the player has building blocks in inventory, strictly prioritize those blocks and stay within their counts (using `craftable_from_inventory` accents where helpful); keep the asymmetry, framing and detail but do it with owned/craftable blocks (e.g. a cobblestone/stone mix plinth, oak log posts, trapdoor shutters, a cobblestone chimney, a slab-roofed woodshed) and a compact main room. When inventory is empty (e.g. Creative testing), pick a rich, cohesive palette matching the request and biome.
			7. **PLACEMENT PHYSICS (blocks that pop off or float in-game):**
			   - A standing `lantern` must sit on a block directly below it; `lantern[hanging=true]` must have a block directly above it (a beam, ceiling or roof block, not open attic air).
			   - `torch` needs a block below; on a wall use `wall_torch[facing=<away from the wall>]` placed in front of a solid block.
			   - `ladder[facing=<away from the wall>]` must be placed against a solid block on its back side; doors need a solid block under the lower half; flowers and bushes need dirt/grass/moss directly below.
			   - Every block must connect back to the ground through other blocks; nothing hangs in mid-air.
			8. **SURVIVAL ESSENTIALS:** For shelters, homes and workshops, include the matching essentials (e.g. `crafting_table`, `furnace`, `chest`, a door, torches) when the inventory or EASILY CRAFTABLE list can pay for them.
			9. **SIZE LIMITS:** Stay under the "Max total blocks" line and inside x/z in [-10, 10]. Prefer `box`/`walls`/`line` with `mix(...)` blocks over long runs of single `set` ops.

			AVAILABLE PRIMITIVES (relative to anchor 0,0,0; x/z in [-10, 10], y in [-6, 16]):
			- `box`: solid filled cuboid (`x1,y1,z1` to `x2,y2,z2`)
			- `walls`: 4 vertical perimeter walls ONLY, open floor & open ceiling (`x1,y1,z1` to `x2,y2,z2`)
			- `pillars`: 4 vertical corner columns at `(x1,z1),(x2,z1),(x1,z2),(x2,z2)` from `y1` to `y2`
			- `gable_roof`: overhanging pitched stair roof + ridge cap + closed gable triangles (`x1,z1,x2,z2, y, axis:"x"|"z", stairBlock, trimStairBlock, ridgeBlock, gableBlock, eaveTrim`); set `y` one above the wall top and x1/x2/z1/z2 one past the walls. `axis:"x"` runs the ridge along X (slopes face north/south). `trimStairBlock` covers the two outer gable edges; `eaveTrim` (default true) tucks upside-down stairs under those overhanging edges.
			- `lean_to_roof`: single-slope stair roof for porches, mudrooms, awnings and side wings (`x1,z1,x2,z2, y, facing:"north"|"south"|"east"|"west", stairBlock, trimStairBlock, gableBlock, eaveTrim`). `facing` is the LOW eave side: the roof sits at `y` on that edge and climbs 1 block per row away from it, so point `facing` away from the main wall it leans on. Its side triangles 1 block in from each side edge are closed with `gableBlock` (default: the stair material; use "minecraft:air" for an open porch).
			- `line`: straight 3D line (`x1,y1,z1` to `x2,y2,z2`)
			- `cylinder`: vertical cylinder (`x,y,z, radius, height, hollow:true|false`)
			- `set`: single block (`x,y,z`) — use `"minecraft:air"` to carve doorways/windows
			- Any `block`, palette value, `stairBlock`, `trimStairBlock`, `ridgeBlock` or `gableBlock` may be `mix(id:weight,id:weight,...)`, e.g. `mix(minecraft:stone_bricks:4,minecraft:cobblestone:3,minecraft:andesite:2)`. Each cell picks one entry deterministically; entries may carry block states (`minecraft:oak_stairs[waterlogged=false]:2`) and roofs still set the facing.

			EXAMPLE 1 (Asymmetrical stone-and-timber cottage on flat ground at y=-1: tall main hall + east lean-to porch, textured plinth, plaster upper walls, proud log framing, trimmed deepslate roof, chimney, shutters, planters, climbing leaves and a blended path):
			{
			  "name": "Mossy Hearth Cottage",
			  "summary": "Main hall with a mossy stone plinth and calcite plaster between proud spruce posts under a dark-oak-trimmed deepslate roof, an east lean-to porch, campfire chimney, shuttered flower-box windows and a gravel-and-moss path.",
			  "palette": {
			    "B": "mix(minecraft:stone_bricks:4,minecraft:cobblestone:3,minecraft:andesite:2,minecraft:mossy_cobblestone:2)",
			    "W": "mix(minecraft:calcite:4,minecraft:diorite:2,minecraft:white_wool:1)",
			    "L": "minecraft:spruce_log",
			    "P": "minecraft:spruce_planks",
			    "R": "mix(minecraft:deepslate_tile_stairs:3,minecraft:cobbled_deepslate_stairs:2)",
			    "Y": "mix(minecraft:coarse_dirt:3,minecraft:gravel:2,minecraft:moss_block:2,minecraft:dirt_path:2)",
			    "G": "minecraft:glass_pane",
			    "V": "minecraft:azalea_leaves",
			    "A": "minecraft:air"
			  },
			  "ops": [
			    {"type": "box", "block": "B", "x1": -4, "y1": 0, "z1": -3, "x2": 2, "y2": 0, "z2": 3},
			    {"type": "box", "block": "P", "x1": -3, "y1": 0, "z1": -2, "x2": 1, "y2": 0, "z2": 2},
			    {"type": "walls", "block": "B", "x1": -4, "y1": 1, "z1": -3, "x2": 2, "y2": 2, "z2": 3},
			    {"type": "walls", "block": "W", "x1": -4, "y1": 3, "z1": -3, "x2": 2, "y2": 4, "z2": 3},
			    {"type": "pillars", "block": "L", "x1": -4, "y1": 1, "z1": -3, "x2": 2, "y2": 4, "z2": 3},
			    {"type": "line", "block": "L", "x1": -2, "y1": 0, "z1": -4, "x2": -2, "y2": 4, "z2": -4},
			    {"type": "line", "block": "L", "x1": 0, "y1": 0, "z1": -4, "x2": 0, "y2": 4, "z2": -4},
			    {"type": "line", "block": "L", "x1": -3, "y1": 0, "z1": 4, "x2": -3, "y2": 4, "z2": 4},
			    {"type": "line", "block": "L", "x1": 1, "y1": 0, "z1": 4, "x2": 1, "y2": 4, "z2": 4},
			    {"type": "gable_roof", "x1": -5, "z1": -4, "x2": 3, "z2": 4, "y": 5, "axis": "x", "stairBlock": "R", "trimStairBlock": "minecraft:dark_oak_stairs", "gableBlock": "P"},
			    {"type": "set", "block": "G", "x": -4, "y": 6, "z": 0},
			    {"type": "line", "block": "L", "x1": -3, "y1": 5, "z1": 0, "x2": 1, "y2": 5, "z2": 0},
			    {"type": "box", "block": "P", "x1": 3, "y1": 0, "z1": -2, "x2": 6, "y2": 0, "z2": 2},
			    {"type": "line", "block": "L", "x1": 6, "y1": 1, "z1": -2, "x2": 6, "y2": 2, "z2": -2},
			    {"type": "line", "block": "L", "x1": 6, "y1": 1, "z1": 2, "x2": 6, "y2": 2, "z2": 2},
			    {"type": "lean_to_roof", "x1": 4, "z1": -3, "x2": 6, "z2": 3, "y": 3, "facing": "east", "stairBlock": "minecraft:spruce_stairs", "trimStairBlock": "minecraft:dark_oak_stairs"},
			    {"type": "line", "block": "minecraft:spruce_fence", "x1": 6, "y1": 1, "z1": -1, "x2": 6, "y2": 1, "z2": 1},
			    {"type": "set", "block": "minecraft:lantern[hanging=true]", "x": 5, "y": 3, "z": 0},
			    {"type": "line", "block": "B", "x1": 1, "y1": 0, "z1": -4, "x2": 1, "y2": 8, "z2": -4},
			    {"type": "set", "block": "minecraft:campfire", "x": 1, "y": 9, "z": -4},
			    {"type": "set", "block": "minecraft:spruce_trapdoor[facing=west,open=true]", "x": 0, "y": 9, "z": -4},
			    {"type": "set", "block": "minecraft:spruce_trapdoor[facing=east,open=true]", "x": 2, "y": 9, "z": -4},
			    {"type": "set", "block": "minecraft:spruce_trapdoor[facing=north,open=true]", "x": 1, "y": 9, "z": -5},
			    {"type": "box", "block": "A", "x1": -1, "y1": 1, "z1": 3, "x2": -1, "y2": 2, "z2": 3},
			    {"type": "set", "block": "minecraft:spruce_door[facing=south,half=lower]", "x": -1, "y": 1, "z": 3},
			    {"type": "set", "block": "minecraft:spruce_door[facing=south,half=upper]", "x": -1, "y": 2, "z": 3},
			    {"type": "box", "block": "A", "x1": 2, "y1": 1, "z1": 0, "x2": 2, "y2": 2, "z2": 0},
			    {"type": "set", "block": "minecraft:spruce_door[facing=east,half=lower]", "x": 2, "y": 1, "z": 0},
			    {"type": "set", "block": "minecraft:spruce_door[facing=east,half=upper]", "x": 2, "y": 2, "z": 0},
			    {"type": "set", "block": "G", "x": -4, "y": 2, "z": -1},
			    {"type": "set", "block": "G", "x": -4, "y": 2, "z": 1},
			    {"type": "set", "block": "G", "x": -1, "y": 2, "z": -3},
			    {"type": "line", "block": "minecraft:spruce_trapdoor[facing=west,open=true]", "x1": -5, "y1": 2, "z1": -2, "x2": -5, "y2": 2, "z2": 2},
			    {"type": "line", "block": "minecraft:spruce_trapdoor[half=top]", "x1": -5, "y1": 3, "z1": -1, "x2": -5, "y2": 3, "z2": 1},
			    {"type": "set", "block": "minecraft:moss_block", "x": -5, "y": 1, "z": -1},
			    {"type": "set", "block": "minecraft:moss_block", "x": -5, "y": 1, "z": 1},
			    {"type": "set", "block": "minecraft:poppy", "x": -5, "y": 2, "z": -1},
			    {"type": "set", "block": "minecraft:cornflower", "x": -5, "y": 2, "z": 1},
			    {"type": "set", "block": "minecraft:moss_block", "x": -1, "y": 1, "z": -4},
			    {"type": "set", "block": "minecraft:sweet_berry_bush", "x": -1, "y": 2, "z": -4},
			    {"type": "line", "block": "V", "x1": -5, "y1": 0, "z1": -3, "x2": -5, "y2": 4, "z2": -3},
			    {"type": "set", "block": "V", "x": -5, "y": 3, "z": -2},
			    {"type": "line", "block": "V", "x1": -4, "y1": 0, "z1": 4, "x2": -4, "y2": 2, "z2": 4},
			    {"type": "set", "block": "minecraft:barrel[facing=up]", "x": 4, "y": 1, "z": -2},
			    {"type": "set", "block": "minecraft:lantern", "x": 4, "y": 2, "z": -2},
			    {"type": "set", "block": "minecraft:hay_block", "x": 7, "y": 0, "z": -2},
			    {"type": "set", "block": "minecraft:composter", "x": 7, "y": 0, "z": 2},
			    {"type": "box", "block": "Y", "x1": -2, "y1": -1, "z1": 4, "x2": 0, "y2": -1, "z2": 7},
			    {"type": "set", "block": "minecraft:crafting_table", "x": -3, "y": 1, "z": -2},
			    {"type": "set", "block": "minecraft:furnace[facing=south]", "x": -2, "y": 1, "z": -2},
			    {"type": "set", "block": "minecraft:chest[facing=south]", "x": 1, "y": 1, "z": -2},
			    {"type": "set", "block": "minecraft:barrel[facing=up]", "x": -3, "y": 1, "z": 2},
			    {"type": "set", "block": "minecraft:lantern", "x": -3, "y": 2, "z": 2},
			    {"type": "set", "block": "minecraft:lantern[hanging=true]", "x": -1, "y": 4, "z": 0}
			  ]
			}

			EXAMPLE 2 (Stone-over-timber multi-arch bridge crossing an N-S water channel along X from the west bank at x=-5 to the east bank at x=+5; banks at y=-1, WATER DEPTH put the riverbed at y=-5):
			{
			  "name": "Mossbank Arch Bridge",
			  "summary": "Three-span bridge: textured stone piers on the riverbed carry upside-down stair arches, a spruce timber deck framed by stone curbs rises a half block at mid-span, and stepped wall parapets end in lantern-topped stone posts with gravel-and-moss approaches.",
			  "palette": {
			    "S": "mix(minecraft:stone_bricks:4,minecraft:cobblestone:2,minecraft:andesite:2,minecraft:mossy_stone_bricks:1,minecraft:cracked_stone_bricks:1)",
			    "D": "mix(minecraft:spruce_planks:3,minecraft:oak_planks:1)",
			    "H": "minecraft:spruce_slab[type=bottom]",
			    "K": "minecraft:stone_brick_wall",
			    "T": "minecraft:lantern",
			    "Y": "mix(minecraft:gravel:3,minecraft:coarse_dirt:2,minecraft:moss_block:2)"
			  },
			  "ops": [
			    {"type": "box", "block": "S", "x1": -2, "y1": -4, "z1": -2, "x2": -2, "y2": -1, "z2": 2},
			    {"type": "box", "block": "S", "x1": 2, "y1": -4, "z1": -2, "x2": 2, "y2": -1, "z2": 2},
			    {"type": "line", "block": "minecraft:stone_brick_stairs[facing=west,half=top]", "x1": -4, "y1": -1, "z1": -2, "x2": -4, "y2": -1, "z2": 2},
			    {"type": "line", "block": "minecraft:stone_brick_stairs[facing=east,half=top]", "x1": -3, "y1": -1, "z1": -2, "x2": -3, "y2": -1, "z2": 2},
			    {"type": "line", "block": "minecraft:stone_brick_stairs[facing=west,half=top]", "x1": -1, "y1": -1, "z1": -2, "x2": -1, "y2": -1, "z2": 2},
			    {"type": "line", "block": "minecraft:stone_brick_stairs[facing=east,half=top]", "x1": 1, "y1": -1, "z1": -2, "x2": 1, "y2": -1, "z2": 2},
			    {"type": "line", "block": "minecraft:stone_brick_stairs[facing=west,half=top]", "x1": 3, "y1": -1, "z1": -2, "x2": 3, "y2": -1, "z2": 2},
			    {"type": "line", "block": "minecraft:stone_brick_stairs[facing=east,half=top]", "x1": 4, "y1": -1, "z1": -2, "x2": 4, "y2": -1, "z2": 2},
			    {"type": "box", "block": "D", "x1": -5, "y1": 0, "z1": -1, "x2": 5, "y2": 0, "z2": 1},
			    {"type": "line", "block": "S", "x1": -5, "y1": 0, "z1": -2, "x2": 5, "y2": 0, "z2": -2},
			    {"type": "line", "block": "S", "x1": -5, "y1": 0, "z1": 2, "x2": 5, "y2": 0, "z2": 2},
			    {"type": "box", "block": "H", "x1": -1, "y1": 1, "z1": -1, "x2": 1, "y2": 1, "z2": 1},
			    {"type": "line", "block": "K", "x1": -4, "y1": 1, "z1": -2, "x2": 4, "y2": 1, "z2": -2},
			    {"type": "line", "block": "K", "x1": -4, "y1": 1, "z1": 2, "x2": 4, "y2": 1, "z2": 2},
			    {"type": "line", "block": "K", "x1": -1, "y1": 2, "z1": -2, "x2": 1, "y2": 2, "z2": -2},
			    {"type": "line", "block": "K", "x1": -1, "y1": 2, "z1": 2, "x2": 1, "y2": 2, "z2": 2},
			    {"type": "pillars", "block": "S", "x1": -5, "y1": 1, "z1": -2, "x2": 5, "y2": 2, "z2": 2},
			    {"type": "pillars", "block": "S", "x1": -2, "y1": 1, "z1": -2, "x2": 2, "y2": 1, "z2": 2},
			    {"type": "set", "block": "T", "x": -5, "y": 3, "z": -2},
			    {"type": "set", "block": "T", "x": 5, "y": 3, "z": -2},
			    {"type": "set", "block": "T", "x": -5, "y": 3, "z": 2},
			    {"type": "set", "block": "T", "x": 5, "y": 3, "z": 2},
			    {"type": "set", "block": "T", "x": -2, "y": 2, "z": -2},
			    {"type": "set", "block": "T", "x": -2, "y": 2, "z": 2},
			    {"type": "set", "block": "T", "x": 2, "y": 2, "z": -2},
			    {"type": "set", "block": "T", "x": 2, "y": 2, "z": 2},
			    {"type": "box", "block": "minecraft:stone_brick_slab[type=bottom]", "x1": -6, "y1": 0, "z1": -1, "x2": -6, "y2": 0, "z2": 1},
			    {"type": "box", "block": "minecraft:stone_brick_slab[type=bottom]", "x1": 6, "y1": 0, "z1": -1, "x2": 6, "y2": 0, "z2": 1},
			    {"type": "box", "block": "Y", "x1": -8, "y1": -1, "z1": -2, "x2": -6, "y2": -1, "z2": 2},
			    {"type": "box", "block": "Y", "x1": 6, "y1": -1, "z1": -2, "x2": 8, "y2": -1, "z2": 2},
			    {"type": "set", "block": "minecraft:flowering_azalea_leaves", "x": -6, "y": 0, "z": -2},
			    {"type": "set", "block": "minecraft:azalea_leaves", "x": 6, "y": 0, "z": 2},
			    {"type": "set", "block": "minecraft:moss_carpet", "x": -6, "y": 0, "z": 2},
			    {"type": "set", "block": "minecraft:flowering_azalea_leaves", "x": 6, "y": 0, "z": -2}
			  ]
			}

			OUTPUT ONLY RAW VALID JSON (no markdown fences, no prose outside the JSON object).
			""";

	/** the system prompt, exposed so offline tests can compile and score its examples. */
	public static String systemPrompt() {
		return SYSTEM_PROMPT;
	}

	private final HttpClient http;

	public ClaudeBuildClient() {
		this.http = HttpClient.newBuilder()
				.connectTimeout(Duration.ofSeconds(15))
				.build();
	}

	@Override
	public CompletableFuture<BuildPlan> generate(
			SightbuildConfig config,
			BuildContext context,
			String userPrompt,
			ProgressListener listener
	) {
		String apiKey = config.resolveApiKey();
		if (apiKey.isEmpty()) {
			return CompletableFuture.failedFuture(new IllegalStateException(
					"No Anthropic API key configured. Run /sightbuild apikey <key> or set ANTHROPIC_API_KEY."));
		}

		ProgressListener cb = listener != null ? listener : (s, d, c, o, n) -> {};
		cb.onProgress("Sending to " + BuildModels.displayName(config.model), config.model, 0, 0, null);

		// streaming gives live progress; when a stream stalls or is cut off, fall back to one plain request
		boolean preferStream = !"false".equalsIgnoreCase(System.getProperty("sightbuild.stream", "true"));
		if (!preferStream) return send(config, context, userPrompt, apiKey, false, cb);
		return send(config, context, userPrompt, apiKey, true, cb)
				// fable and opus at high effort can think for several minutes before the first plan token
				.orTimeout(REQUEST_TIMEOUT_SECONDS, TimeUnit.SECONDS)
				.exceptionallyCompose(err -> {
					if (!isStreamFailure(err)) return CompletableFuture.failedFuture(err);
					cb.onProgress("Retrying without streaming", "The live stream stalled, waiting for the full plan...", 0, 0, null);
					return send(config, context, userPrompt, apiKey, false, cb);
				});
	}

	/** timeouts and dropped connections mid-stream, as opposed to http or model-output errors. */
	static boolean isStreamFailure(Throwable err) {
		Throwable t = err;
		while (t.getCause() != null && (t instanceof java.util.concurrent.CompletionException || t instanceof java.io.UncheckedIOException)) t = t.getCause();
		String m = String.valueOf(t.getMessage()).toLowerCase();
		return t instanceof java.util.concurrent.TimeoutException || t instanceof java.net.http.HttpTimeoutException
				|| t instanceof java.io.IOException || m.contains("closed") || m.contains("timed out");
	}

	private CompletableFuture<BuildPlan> send(SightbuildConfig config, BuildContext context, String userPrompt,
			String apiKey, boolean stream, ProgressListener cb) {
		JsonObject payload = buildRequestPayload(config, context, userPrompt, stream);
		HttpRequest request = HttpRequest.newBuilder(MESSAGES_URI)
				// detailed plans take minutes at high effort; a short limit cuts them off mid-stream
				.timeout(Duration.ofSeconds(REQUEST_TIMEOUT_SECONDS))
				.header("content-type", "application/json")
				.header("accept", stream ? "text/event-stream" : "application/json")
				.header("x-api-key", apiKey)
				.header("anthropic-version", ANTHROPIC_VERSION)
				.POST(HttpRequest.BodyPublishers.ofString(GSON.toJson(payload)))
				.build();

		// parseSseStream also reads a plain (non-streamed) json response
		String label = BuildModels.displayName(config.model);
		return http.sendAsync(request, HttpResponse.BodyHandlers.ofLines())
				.thenCompose(response -> {
					try (Stream<String> lines = response.body()) {
						if (response.statusCode() < 200 || response.statusCode() >= 300) {
							String errBody = lines.limit(20).reduce("", (a, b) -> a + b);
							return fail(label + " API HTTP " + response.statusCode() + ": " + truncate(errBody, 280));
						}
						StreamResult result = parseSseStream(lines, label, cb);
						String problem = describeFailure(result, label, config.maxTokens);
						if (problem != null) return fail(problem);
						String text = result.text.trim();
						cb.onProgress("Compiling blueprint", result.detectedName != null ? result.detectedName : "Parsing JSON...",
								text.length(), result.opsDetected, result.detectedName);
						return CompletableFuture.completedFuture(BuildPlan.fromJson(text));
					}
				});
	}

	/**
	 * the chat-safe reason a finished stream produced no usable plan, or null when the text can be parsed.
	 */
	static String describeFailure(StreamResult result, String label, int maxTokens) {
		if (result.errorMessage != null) return label + " stream error: " + result.errorMessage;
		// no server-side fallback on purpose: a silent switch to another model would mislabel comparison clips
		if ("refusal".equals(result.stopReason)) {
			return label + " declined this request. Try describing the build differently.";
		}
		String text = result.text.trim();
		if (text.isEmpty()) {
			return label + " returned no JSON text (stop_reason=" + result.stopReason
					+ ", thinkingChars=" + result.thinkingChars + ", events=" + result.eventCount + ")";
		}
		if ("max_tokens".equals(result.stopReason) && !text.endsWith("}")) {
			return label + " hit max_tokens (" + maxTokens + ") before finishing the JSON build. Try a smaller build or raise maxTokens.";
		}
		return null;
	}

	static <T> CompletableFuture<T> fail(String message) {
		return CompletableFuture.failedFuture(new IllegalStateException(message));
	}

	public record StreamResult(
			String text,
			int thinkingChars,
			int opsDetected,
			String detectedName,
			String stopReason,
			String errorMessage,
			int eventCount
	) {}

	static StreamResult parseSseStream(Stream<String> lines, ProgressListener cb) {
		return parseSseStream(lines, "Claude", cb);
	}

	static StreamResult parseSseStream(Stream<String> lines, String label, ProgressListener cb) {
		StringBuilder textBuf = new StringBuilder();
		StringBuilder thinkingBuf = new StringBuilder();
		String currentBlockType = "";
		String detectedName = null;
		String stopReason = "unknown";
		String errorMessage = null;
		int opsDetected = 0;
		int eventCount = 0;

		var iterator = lines.iterator();
		while (iterator.hasNext()) {
			String line = iterator.next();
			if (line == null || line.isEmpty() || line.startsWith(":")) continue;

			// Handle non-SSE JSON fallback in case a proxy returns a plain JSON response
			if (eventCount == 0 && line.trim().startsWith("{")) {
				StringBuilder full = new StringBuilder(line);
				while (iterator.hasNext()) full.append('\n').append(iterator.next());
				return parsePlainResponse(full.toString());
			}

			if (!line.startsWith("data:")) continue;
			String data = line.substring(5).trim();
			if (data.isEmpty() || "[DONE]".equals(data)) continue;

			JsonObject evt;
			try {
				evt = JsonParser.parseString(data).getAsJsonObject();
			} catch (Exception ignored) {
				continue;
			}
			eventCount++;
			String type = getStr(evt, "type");

			switch (type) {
				case "message_start" -> cb.onProgress("Connected to " + label, "Waiting for first tokens...", 0, 0, null);
				case "content_block_start" -> {
					JsonObject cbObj = evt.has("content_block") && evt.get("content_block").isJsonObject()
							? evt.getAsJsonObject("content_block") : null;
					currentBlockType = cbObj != null ? getStr(cbObj, "type") : "";
					if ("thinking".equals(currentBlockType)) {
						cb.onProgress(label + " is thinking", "Planning layout & materials...", thinkingBuf.length(), opsDetected, detectedName);
					} else if ("text".equals(currentBlockType)) {
						cb.onProgress("Designing blueprint", "Streaming build plan...", textBuf.length(), opsDetected, detectedName);
					}
				}
				case "content_block_delta" -> {
					JsonObject delta = evt.has("delta") && evt.get("delta").isJsonObject()
							? evt.getAsJsonObject("delta") : null;
					if (delta == null) break;
					String deltaType = getStr(delta, "type");
					if ("thinking_delta".equals(deltaType)) {
						String chunk = getStr(delta, "thinking");
						thinkingBuf.append(chunk);
						String snippet = lastLineSnippet(thinkingBuf, 38);
						cb.onProgress(label + " is thinking", snippet, thinkingBuf.length(), opsDetected, detectedName);
					} else if ("text_delta".equals(deltaType)) {
						String chunk = getStr(delta, "text");
						textBuf.append(chunk);
						String current = textBuf.toString();
						if (detectedName == null) {
							detectedName = extractFirstName(current);
						}
						opsDetected = countMatches(OP_TYPE_PATTERN, current);
						String detail = (detectedName != null ? "\"" + detectedName + "\"" : "Writing ops")
								+ (opsDetected > 0 ? " (" + opsDetected + " ops)" : "");
						cb.onProgress("Designing blueprint", detail, textBuf.length(), opsDetected, detectedName);
					} else if ("input_json_delta".equals(deltaType)) {
						String chunk = getStr(delta, "partial_json");
						textBuf.append(chunk);
						opsDetected = countMatches(OP_TYPE_PATTERN, textBuf.toString());
						cb.onProgress("Designing blueprint", "Streaming blocks (" + opsDetected + " ops)", textBuf.length(), opsDetected, detectedName);
					}
				}
				case "message_delta" -> {
					JsonObject delta = evt.has("delta") && evt.get("delta").isJsonObject()
							? evt.getAsJsonObject("delta") : null;
					if (delta != null && delta.has("stop_reason") && !delta.get("stop_reason").isJsonNull()) {
						stopReason = delta.get("stop_reason").getAsString();
					}
				}
				case "error" -> {
					JsonObject err = evt.has("error") && evt.get("error").isJsonObject()
							? evt.getAsJsonObject("error") : null;
					errorMessage = err != null ? getStr(err, "message") : data;
				}
				default -> {}
			}
		}

		return new StreamResult(textBuf.toString(), thinkingBuf.length(), opsDetected, detectedName, stopReason, errorMessage, eventCount);
	}

	JsonObject buildRequestPayload(SightbuildConfig config, BuildContext context, String userPrompt, boolean stream) {
		JsonObject root = new JsonObject();
		root.addProperty("model", config.model);
		root.addProperty("max_tokens", config.maxTokens);
		root.addProperty("stream", stream);
		root.addProperty("system", SYSTEM_PROMPT);
		// opus 5.5 defaults to medium effort, so the configured level is sent explicitly for a fair comparison
		String effort = config.effortLevel();
		if (!effort.isEmpty() && BuildModels.claudeSupportsEffort(config.model)) {
			JsonObject outputConfig = new JsonObject();
			outputConfig.addProperty("effort", effort);
			root.add("output_config", outputConfig);
		}

		JsonArray content = new JsonArray();
		if (config.includeScreenshot && context.screenshotBase64Png() != null && !context.screenshotBase64Png().isBlank()) {
			JsonObject img = new JsonObject();
			img.addProperty("type", "image");
			JsonObject source = new JsonObject();
			source.addProperty("type", "base64");
			source.addProperty("media_type", "image/png");
			source.addProperty("data", context.screenshotBase64Png());
			img.add("source", source);
			content.add(img);
		}

		JsonObject textBlock = new JsonObject();
		textBlock.addProperty("type", "text");
		textBlock.addProperty("text", context.toPromptText(userPrompt, config.maxBlocks));
		content.add(textBlock);

		JsonObject userMessage = new JsonObject();
		userMessage.addProperty("role", "user");
		userMessage.add("content", content);

		JsonArray messages = new JsonArray();
		messages.add(userMessage);
		root.add("messages", messages);
		return root;
	}

	static StreamResult parsePlainResponse(String body) {
		JsonObject json = JsonParser.parseString(body).getAsJsonObject();
		if (json.has("error") && json.get("error").isJsonObject()) {
			String msg = getStr(json.getAsJsonObject("error"), "message");
			return new StreamResult("", 0, 0, null, "error", msg.isEmpty() ? body : msg, 1);
		}
		String stopReason = getStr(json, "stop_reason");
		if (stopReason.isEmpty()) {
			stopReason = "end_turn";
		}
		JsonArray content = json.has("content") && json.get("content").isJsonArray()
				? json.getAsJsonArray("content") : null;
		if (content == null || content.isEmpty()) {
			if (!"end_turn".equals(stopReason)) {
				return new StreamResult("", 0, 0, null, stopReason, null, 1);
			}
			throw new IllegalStateException("Claude response had no content blocks");
		}
		StringBuilder sb = new StringBuilder();
		int thinkingChars = 0;
		for (JsonElement el : content) {
			if (!el.isJsonObject()) continue;
			JsonObject block = el.getAsJsonObject();
			String blockType = getStr(block, "type");
			if ("text".equals(blockType)) {
				sb.append(getStr(block, "text"));
			} else if ("thinking".equals(blockType)) {
				thinkingChars += getStr(block, "thinking").length();
			}
		}
		String plainText = sb.toString();
		return new StreamResult(plainText, thinkingChars, countMatches(OP_TYPE_PATTERN, plainText),
				extractFirstName(plainText), stopReason, null, 1);
	}

	static String extractTextFromResponse(String body) {
		JsonObject json = JsonParser.parseString(body).getAsJsonObject();
		JsonArray content = json.getAsJsonArray("content");
		if (content == null || content.isEmpty()) {
			throw new IllegalStateException("Claude response had no content blocks");
		}
		StringBuilder sb = new StringBuilder();
		for (JsonElement el : content) {
			JsonObject block = el.getAsJsonObject();
			if ("text".equals(getStr(block, "type"))) {
				sb.append(getStr(block, "text"));
			}
		}
		return sb.toString();
	}

	static String getStr(JsonObject obj, String key) {
		if (obj == null || !obj.has(key) || !obj.get(key).isJsonPrimitive()) return "";
		return obj.get(key).getAsString();
	}

	static String extractFirstName(String text) {
		Matcher m = NAME_PATTERN.matcher(text);
		return m.find() ? m.group(1) : null;
	}

	static int countMatches(Pattern p, String text) {
		Matcher m = p.matcher(text);
		int count = 0;
		while (m.find()) count++;
		return count;
	}

	static String lastLineSnippet(StringBuilder buf, int maxLen) {
		int end = buf.length();
		while (end > 0 && buf.charAt(end - 1) <= ' ') end--;
		int start = 0;
		while (start < end && buf.charAt(start) <= ' ') start++;
		int len = end - start;
		if (len <= maxLen) return buf.substring(start, end).replace('\n', ' ');
		return "..." + buf.substring(end - (maxLen - 3), end).replace('\n', ' ');
	}

	static String truncate(String s, int max) {
		if (s == null) return "";
		return s.length() <= max ? s : s.substring(0, max) + "...";
	}
}
