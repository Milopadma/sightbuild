package com.sightbuild.eval;

import com.sightbuild.core.BuildPlan;
import com.sightbuild.core.BuildPlan.RelPos;
import com.sightbuild.eval.Scenarios.Kind;
import com.sightbuild.eval.Scenarios.Scenario;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * deterministic 0-100 voxel scorer. it compiles a plan exactly like the client does, drops ids the game
 * would drop, then grades validity, survival budget, grounding, function (bridge crossing or room
 * walkability), prompt intent and architectural craft against the scenario's ground-truth terrain.
 */
final class VoxelScorer {
	private VoxelScorer() {}

	record Category(String name, double score, double max) {}

	record ScoreReport(
			String scenario,
			double total,
			List<Category> categories,
			List<String> diagnostics,
			Map<String, Object> stats,
			Map<RelPos, String> blocks,
			Integer cutawayY
	) {}

	static final double W_VALID = 10, W_BUDGET = 10, W_GROUND = 15, W_FUNCTION = 30, W_INTENT = 15, W_CRAFT = 20;
	/** v0.1.4 architectural craft category; totals are normalised back to 0-100 over all seven categories. */
	static final double W_AESTHETIC = AestheticScorer.W;
	static final double W_ALL = W_VALID + W_BUDGET + W_GROUND + W_FUNCTION + W_INTENT + W_CRAFT + W_AESTHETIC;

	static ScoreReport failed(String scenario, String reason) {
		List<Category> cats = List.of(
				new Category("validity", 0, W_VALID), new Category("budget", 0, W_BUDGET),
				new Category("grounding", 0, W_GROUND), new Category("function", 0, W_FUNCTION),
				new Category("intent", 0, W_INTENT), new Category("craft", 0, W_CRAFT), new Category("aesthetic", 0, W_AESTHETIC));
		return new ScoreReport(scenario, 0, cats, List.of(reason), Map.of(), Map.of(), null);
	}

	/** compiled voxels exactly as the client would place them, plus what compile silently lost. */
	record Compiled(Map<RelPos, String> blocks, int clipped, int ops, int maxBlocks, int maxRadius) {}

	static Compiled compile(BuildPlan plan, int maxBlocks, int maxRadius) {
		BuildPlan.CompiledPlan compiled = plan.compile(maxBlocks, maxRadius);
		int unclippedCount = plan.compile(200_000, 64).blocks().size();
		return new Compiled(compiled.blocks(), Math.max(0, unclippedCount - compiled.blocks().size()), plan.ops.size(), maxBlocks, maxRadius);
	}

	static ScoreReport score(Scenario sc, BuildPlan plan, int maxBlocks, int maxRadius) {
		return scoreCompiled(sc, compile(plan, maxBlocks, maxRadius));
	}

	static ScoreReport scoreCompiled(Scenario sc, Compiled compiled) {
		int maxBlocks = compiled.maxBlocks(), maxRadius = compiled.maxRadius();
		List<String> diag = new ArrayList<>();
		Map<String, Object> stats = new LinkedHashMap<>();

		Map<RelPos, String> blocks = new LinkedHashMap<>();
		int invalid = 0;
		Set<String> invalidNames = new HashSet<>();
		for (Map.Entry<RelPos, String> e : compiled.blocks().entrySet()) {
			if (BlockInfo.isValid(e.getValue())) {
				blocks.put(e.getKey(), e.getValue());
			} else {
				invalid++;
				invalidNames.add(e.getValue());
			}
		}
		boolean truncated = compiled.blocks().size() >= maxBlocks;
		int clipped = compiled.clipped();
		stats.put("blocks", blocks.size());
		stats.put("invalid", invalid);
		stats.put("truncatedAtMaxBlocks", truncated);
		stats.put("clippedOutOfRange", clipped);
		stats.put("ops", compiled.ops());
		if (blocks.isEmpty()) {
			return failed(sc.id(), "plan compiled to zero valid blocks");
		}

		World w = new World(sc.terrain(), blocks);
		List<Category> cats = new ArrayList<>();

		// validity: invalid ids are silently dropped in-game, truncation and clipping lose parts of the design
		double validity = W_VALID * clamp(1 - 2.0 * invalid / Math.max(1, compiled.blocks().size()));
		if (invalid > 0) diag.add("validity: " + invalid + " blocks use unknown ids " + invalidNames.stream().limit(4).toList());
		if (truncated) {
			validity -= 3;
			diag.add("validity: hit maxBlocks=" + maxBlocks + ", the rest of the design was silently cut");
		}
		if (clipped > 0) {
			validity -= Math.min(3, 0.5 + clipped / 10.0);
			diag.add("validity: " + clipped + " blocks fell outside the +-" + maxRadius + " placement radius");
		}
		cats.add(new Category("validity", Math.max(0, validity), W_VALID));

		cats.add(new Category("budget", budget(sc, blocks, diag, stats), W_BUDGET));
		cats.add(new Category("grounding", grounding(w, diag, stats), W_GROUND));

		Room room = null;
		Bridge bridge = null;
		if (sc.kind() == Kind.BRIDGE) {
			bridge = bridge(sc, w, diag, stats);
			cats.add(new Category("function", bridge.score, W_FUNCTION));
		} else {
			room = room(sc, w, diag, stats);
			cats.add(new Category("function", room.score, W_FUNCTION));
		}
		cats.add(new Category("intent", intent(sc, w, room, bridge, diag, stats), W_INTENT));
		cats.add(new Category("craft", craft(sc, w, room, diag, stats), W_CRAFT));
		double legacy = 0;
		for (Category c : cats) legacy += c.score();
		// the v0.1.3 100-point subtotal stays visible so older thresholds keep meaning what they meant
		stats.put("legacyTotal", round1(legacy));
		cats.add(new Category("aesthetic", AestheticScorer.score(sc, w, room, bridge, diag, stats), W_AESTHETIC));

		double total = 0;
		for (Category c : cats) total += c.score();
		total = total * 100 / W_ALL;
		Integer cut = room != null && room.found ? room.lowestFloor + 2 : null;
		return new ScoreReport(sc.id(), round1(total), roundCats(cats), diag, stats, blocks, cut);
	}

	// ---------------------------------------------------------------- world model

	/** merged view of terrain + compiled build for collision queries. */
	static final class World {
		final Terrain t;
		final Map<RelPos, String> b;
		final Map<RelPos, String> names = new HashMap<>();
		int minX = Integer.MAX_VALUE, maxX = Integer.MIN_VALUE, minY = Integer.MAX_VALUE, maxY = Integer.MIN_VALUE, minZ = Integer.MAX_VALUE, maxZ = Integer.MIN_VALUE;

		World(Terrain t, Map<RelPos, String> b) {
			this.t = t;
			this.b = b;
			for (Map.Entry<RelPos, String> e : b.entrySet()) {
				RelPos p = e.getKey();
				names.put(p, BlockInfo.name(e.getValue()));
				minX = Math.min(minX, p.x()); maxX = Math.max(maxX, p.x());
				minY = Math.min(minY, p.y()); maxY = Math.max(maxY, p.y());
				minZ = Math.min(minZ, p.z()); maxZ = Math.max(maxZ, p.z());
			}
		}

		String at(int x, int y, int z) {
			return names.get(new RelPos(x, y, z));
		}

		boolean blocking(int x, int y, int z) {
			String n = at(x, y, z);
			if (n != null) return !BlockInfo.passable(n);
			return t.solid(x, y, z);
		}

		boolean enclosing(int x, int y, int z) {
			String n = at(x, y, z);
			if (n != null) return BlockInfo.enclosing(n);
			return t.solid(x, y, z);
		}

		boolean support(int x, int y, int z) {
			String n = at(x, y, z);
			if (n != null) return BlockInfo.standable(n);
			return t.solid(x, y, z);
		}

		boolean water(int x, int y, int z) {
			return at(x, y, z) == null && t.waterCell(x, y, z);
		}

		/** feet position: solid support below, two non-blocking dry cells for the body. */
		boolean stand(int x, int y, int z) {
			return support(x, y - 1, z) && !blocking(x, y, z) && !blocking(x, y + 1, z) && !water(x, y, z);
		}
	}

	// ---------------------------------------------------------------- budget

	/** converts each block to raw survival inventory cost and compares with what the player owns. */
	static double budget(Scenario sc, Map<RelPos, String> blocks, List<String> diag, Map<String, Object> stats) {
		Map<String, Integer> inv = sc.context().inventoryBlocks();
		if (inv.isEmpty()) {
			stats.put("budget", "no inventory (creative palette allowed)");
			return W_BUDGET;
		}
		Map<String, Integer> counts = new LinkedHashMap<>();
		for (String s : blocks.values()) counts.merge(BlockInfo.name(s), 1, Integer::sum);

		// demand per raw resource, in inventory item units
		Map<String, Double> demand = new LinkedHashMap<>();
		Map<String, Integer> infeasible = new LinkedHashMap<>();
		double totalUnits = 0;
		for (Map.Entry<String, Integer> e : counts.entrySet()) {
			String n = e.getKey();
			int c = e.getValue();
			Map<String, Double> cost = unitCost(n, inv);
			if (cost == null) {
				infeasible.put(n, c);
				totalUnits += c;
				continue;
			}
			for (Map.Entry<String, Double> ce : cost.entrySet()) {
				demand.merge(ce.getKey(), ce.getValue() * c, Double::sum);
				totalUnits += ce.getValue() * c;
			}
		}

		// supply: direct inventory; leftover logs convert to 4 planks each
		double overshoot = 0;
		Map<String, Double> deficits = new LinkedHashMap<>();
		Set<String> woods = new HashSet<>();
		for (String k : demand.keySet()) if (k.endsWith("_log") || k.endsWith("_planks")) woods.add(k.replace("_log", "").replace("_planks", ""));
		for (String k : inv.keySet()) {
			String n = BlockInfo.name(k);
			if (n.endsWith("_log") || n.endsWith("_planks")) woods.add(n.replace("_log", "").replace("_planks", ""));
		}
		for (String wood : woods) {
			double logsHave = inv.getOrDefault("minecraft:" + wood + "_log", 0);
			double planksHave = inv.getOrDefault("minecraft:" + wood + "_planks", 0);
			double logsNeed = demand.getOrDefault(wood + "_log", 0.0);
			double planksNeed = demand.getOrDefault(wood + "_planks", 0.0);
			double logLeft = logsHave - logsNeed;
			if (logLeft < 0) {
				deficits.put(wood + "_log", -logLeft);
				overshoot += -logLeft;
				logLeft = 0;
			}
			double plankSupply = planksHave + 4 * logLeft;
			if (planksNeed > plankSupply) {
				deficits.put(wood + "_planks", planksNeed - plankSupply);
				overshoot += planksNeed - plankSupply;
			}
		}
		for (Map.Entry<String, Double> e : demand.entrySet()) {
			String k = e.getKey();
			if (k.endsWith("_log") || k.endsWith("_planks")) continue;
			double have = inv.getOrDefault("minecraft:" + k, 0);
			if (e.getValue() > have) {
				deficits.put(k, e.getValue() - have);
				overshoot += e.getValue() - have;
			}
		}
		for (Map.Entry<String, Integer> e : infeasible.entrySet()) overshoot += e.getValue();

		double ratio = totalUnits <= 0 ? 0 : overshoot / totalUnits;
		stats.put("budgetOvershootRatio", round2(ratio));
		if (!infeasible.isEmpty()) diag.add("budget: blocks not obtainable from inventory " + infeasible);
		if (!deficits.isEmpty()) {
			Map<String, Long> rounded = new LinkedHashMap<>();
			deficits.forEach((k, v) -> rounded.put(k, Math.round(v)));
			diag.add("budget: short on " + rounded);
		}
		return W_BUDGET * clamp(1 - 2.5 * ratio);
	}

	/** raw cost of one block in inventory units, or null when it cannot be made from this inventory. */
	static Map<String, Double> unitCost(String n, Map<String, Integer> inv) {
		if (inv.containsKey("minecraft:" + n)) return Map.of(n, 1.0);
		String[] woods = {"oak", "spruce", "birch", "jungle", "acacia", "dark_oak", "mangrove", "cherry", "pale_oak", "bamboo"};
		for (String wood : woods) {
			boolean hasWood = inv.containsKey("minecraft:" + wood + "_planks") || inv.containsKey("minecraft:" + wood + "_log");
			if (!hasWood) continue;
			String p = wood + "_planks";
			if (n.equals(wood + "_planks")) return Map.of(p, 1.0);
			if (n.equals(wood + "_slab")) return Map.of(p, 0.5);
			if (n.equals(wood + "_stairs")) return Map.of(p, 1.5);
			if (n.equals(wood + "_fence")) return Map.of(p, 5.0 / 3);
			if (n.equals(wood + "_fence_gate")) return Map.of(p, 4.0);
			if (n.equals(wood + "_door")) return Map.of(p, 1.0);
			if (n.equals(wood + "_trapdoor")) return Map.of(p, 3.0);
			if (n.equals(wood + "_pressure_plate")) return Map.of(p, 2.0);
			if (n.equals(wood + "_button")) return Map.of(p, 1.0);
			if (n.equals(wood + "_log") || n.equals("stripped_" + wood + "_log")) return Map.of(wood + "_log", 1.0);
			if (n.equals(wood + "_wood") || n.equals("stripped_" + wood + "_wood")) return Map.of(wood + "_log", 4.0 / 3);
			// generic wooden crafts can use any plank type the player owns
			if (n.equals("crafting_table")) return Map.of(p, 4.0);
			if (n.equals("chest")) return Map.of(p, 8.0);
			if (n.equals("barrel")) return Map.of(p, 7.0);
			if (n.equals("ladder")) return Map.of(p, 7.0 / 6);
		}
		if (inv.containsKey("minecraft:cobblestone")) {
			if (n.equals("cobblestone_slab")) return Map.of("cobblestone", 0.5);
			if (n.equals("cobblestone_stairs")) return Map.of("cobblestone", 1.5);
			if (n.equals("cobblestone_wall")) return Map.of("cobblestone", 1.0);
			if (n.equals("furnace")) return Map.of("cobblestone", 8.0);
			if (n.equals("stone")) return Map.of("cobblestone", 1.0);
		}
		if (n.equals("wall_torch") && inv.containsKey("minecraft:torch")) return Map.of("torch", 1.0);
		return null;
	}

	// ---------------------------------------------------------------- grounding

	/** flood-fills from blocks resting on terrain (riverbed for water) or touching existing structures. */
	static double grounding(World w, List<String> diag, Map<String, Object> stats) {
		Set<RelPos> reached = new HashSet<>();
		ArrayDeque<RelPos> q = new ArrayDeque<>();
		for (RelPos p : w.b.keySet()) {
			boolean onGround = p.y() <= w.t.groundTop(p.x(), p.z()) + 1;
			boolean onStructure = false;
			for (int[] d : DIRS6) {
				if (w.t.existing.containsKey(new RelPos(p.x() + d[0], p.y() + d[1], p.z() + d[2]))) onStructure = true;
			}
			if (onGround || onStructure) {
				reached.add(p);
				q.add(p);
			}
		}
		while (!q.isEmpty()) {
			RelPos p = q.poll();
			// faces + edges: stair roofs climb diagonally and are still one connected structure
			for (int[] d : DIRS18) {
				RelPos n = new RelPos(p.x() + d[0], p.y() + d[1], p.z() + d[2]);
				if (w.b.containsKey(n) && reached.add(n)) q.add(n);
			}
		}
		int disconnected = w.b.size() - reached.size();
		// attachables that the game pops off when their supporting block is missing
		List<String> unsupported = new ArrayList<>();
		for (Map.Entry<RelPos, String> e : w.b.entrySet()) {
			RelPos p = e.getKey();
			if (!reached.contains(p)) continue;
			int[] need = attachment(e.getValue());
			if (need == null) continue;
			if (!w.blocking(p.x() + need[0], p.y() + need[1], p.z() + need[2])) unsupported.add(BlockInfo.name(e.getValue()) + "@" + p.x() + "," + p.y() + "," + p.z());
		}
		int floating = disconnected + unsupported.size();
		double frac = (double) floating / w.b.size();
		stats.put("floatingBlocks", disconnected);
		stats.put("unsupportedAttachables", unsupported.size());
		if (disconnected > 0) {
			RelPos sample = null;
			for (RelPos p : w.b.keySet()) if (!reached.contains(p)) { sample = p; break; }
			diag.add("grounding: " + disconnected + " blocks float with no path to the ground (e.g. " + sample + ")");
		}
		if (!unsupported.isEmpty()) {
			diag.add("grounding: " + unsupported.size() + " lanterns/torches/doors/ladders have nothing to attach to and would pop off " + unsupported.stream().limit(4).toList());
		}
		return W_GROUND * clamp(1 - 3 * frac);
	}

	/** offset of the block an attachable needs, or null when the block stands on its own. */
	static int[] attachment(String state) {
		String n = BlockInfo.name(state);
		if (n.endsWith("lantern") && !n.equals("sea_lantern") && !n.equals("jack_o_lantern")) {
			return BlockInfo.prop(state, "hanging").equals("true") ? new int[]{0, 1, 0} : new int[]{0, -1, 0};
		}
		if (n.equals("wall_torch") || n.endsWith("_wall_torch") || n.equals("ladder")) {
			return switch (BlockInfo.prop(state, "facing")) {
				case "south" -> new int[]{0, 0, -1};
				case "east" -> new int[]{-1, 0, 0};
				case "west" -> new int[]{1, 0, 0};
				default -> new int[]{0, 0, 1};
			};
		}
		if (n.endsWith("torch") || n.endsWith("_carpet") || n.endsWith("_pressure_plate") || n.endsWith("rail") || BlockInfo.isFlower(n)) {
			return new int[]{0, -1, 0};
		}
		if (n.endsWith("_door") && !BlockInfo.prop(state, "half").equals("upper")) return new int[]{0, -1, 0};
		return null;
	}

	// ---------------------------------------------------------------- bridge

	static final class Bridge {
		double score;
		boolean crossed;
		double avgWidth;
		int archRise;
		double railingFrac;
		boolean approachBoth;
		/** water column -> highest walkable feet y on the deck. */
		Map<Long, Integer> deck = new HashMap<>();
	}

	static Bridge bridge(Scenario sc, World w, List<String> diag, Map<String, Object> stats) {
		Bridge br = new Bridge();
		boolean alongX = sc.crossAxis() == 'x';
		// water band along the crossing axis, measured on the centre line
		int wMin = Integer.MAX_VALUE, wMax = Integer.MIN_VALUE;
		for (int c = -10; c <= 10; c++) {
			boolean water = alongX ? w.t.isWater(c, 0) : w.t.isWater(0, c);
			if (water) { wMin = Math.min(wMin, c); wMax = Math.max(wMax, c); }
		}
		int waterWidth = wMax - wMin + 1;

		// bfs over standing positions from the near shore to the far shore without swimming
		int lo = -11, hi = 11, yLo = -9, yHi = 20;
		Set<Long> visited = new HashSet<>();
		ArrayDeque<int[]> q = new ArrayDeque<>();
		for (int a = lo; a < wMin; a++) {
			for (int p = lo; p <= hi; p++) {
				int x = alongX ? a : p, z = alongX ? p : a;
				for (int y = yLo; y <= yHi; y++) {
					if (w.stand(x, y, z) && visited.add(key(x, y, z))) q.add(new int[]{x, y, z});
				}
			}
		}
		boolean crossed = false;
		Map<Long, Integer> deckTop = new HashMap<>(); // water column -> highest visited feet y
		Map<Long, Integer> colTop = new HashMap<>(); // any column -> highest visited feet y
		while (!q.isEmpty()) {
			int[] s = q.poll();
			int along = alongX ? s[0] : s[2];
			if (along > wMax && !w.t.isWater(s[0], s[2])) crossed = true;
			if (w.t.isWater(s[0], s[2])) deckTop.merge(key(s[0], 0, s[2]), s[1], Math::max);
			colTop.merge(key(s[0], 0, s[2]), s[1], Math::max);
			for (int[] d : DIRS4) {
				int nx = s[0] + d[0], nz = s[2] + d[1];
				if (nx < lo || nx > hi || nz < lo || nz > hi) continue;
				for (int dy = 1; dy >= -3; dy--) {
					int ny = s[1] + dy;
					if (dy == 1 && w.blocking(s[0], s[1] + 2, s[2])) continue;
					if (w.stand(nx, ny, nz) && visited.add(key(nx, ny, nz))) {
						q.add(new int[]{nx, ny, nz});
						break;
					}
				}
			}
		}
		br.crossed = crossed;
		br.deck = deckTop;
		br.avgWidth = (double) deckTop.size() / waterWidth;
		stats.put("bridgeCrossed", crossed);
		stats.put("bridgeDeckWidth", round2(br.avgWidth));

		// piers: build columns that dip into the water, and whether they reach the riverbed
		int piers = 0, grounded = 0;
		Map<Long, Integer> colMin = new HashMap<>();
		for (RelPos p : w.b.keySet()) {
			if (w.t.isWater(p.x(), p.z()) && p.y() < w.t.naturalSurface(p.x(), p.z())) {
				colMin.merge(key(p.x(), 0, p.z()), p.y(), Math::min);
			}
		}
		for (Map.Entry<Long, Integer> e : colMin.entrySet()) {
			int x = kx(e.getKey()), z = kz(e.getKey());
			piers++;
			if (e.getValue() <= w.t.groundTop(x, z) + 1) grounded++;
		}
		stats.put("pierColumns", piers);
		stats.put("piersOnBed", grounded);

		// deck profile along the centre of the crossing
		int midLine = (wMin + wMax) / 2;
		int midTop = Integer.MIN_VALUE, edgeTop = Integer.MAX_VALUE;
		int lines = 0, railed = 0;
		for (int c = wMin; c <= wMax; c++) {
			int pMin = Integer.MAX_VALUE, pMax = Integer.MIN_VALUE, top = Integer.MIN_VALUE;
			for (int p = lo; p <= hi; p++) {
				int x = alongX ? c : p, z = alongX ? p : c;
				Integer t = deckTop.get(key(x, 0, z));
				if (t == null) continue;
				pMin = Math.min(pMin, p); pMax = Math.max(pMax, p);
				top = Math.max(top, t);
			}
			if (top == Integer.MIN_VALUE) continue;
			lines++;
			if (c == midLine) midTop = top;
			// abutment height: where the deck band meets dry land on each side
			if (c == wMin || c == wMax) {
				int landC = c == wMin ? wMin - 1 : wMax + 1;
				int landTop = Integer.MIN_VALUE;
				for (int p = pMin; p <= pMax; p++) {
					Integer lt = colTop.get(alongX ? key(landC, 0, p) : key(p, 0, landC));
					if (lt != null) landTop = Math.max(landTop, lt);
				}
				edgeTop = Math.min(edgeTop, landTop == Integer.MIN_VALUE ? top : landTop);
			}
			boolean left = railAt(w, alongX, c, pMin - 1, top), right = railAt(w, alongX, c, pMax + 1, top);
			if (left && right) railed++;
		}
		br.archRise = midTop == Integer.MIN_VALUE || edgeTop == Integer.MAX_VALUE ? 0 : midTop - edgeTop;
		br.railingFrac = lines == 0 ? 0 : (double) railed / lines;
		int midClear = midTop == Integer.MIN_VALUE ? -9 : (midTop - 1) - w.t.naturalSurface(alongX ? midLine : 0, alongX ? 0 : midLine);
		stats.put("bridgeArchRise", br.archRise);
		stats.put("bridgeMidClearance", midClear);

		boolean nearShore = false, farShore = false;
		for (RelPos p : w.b.keySet()) {
			int a = alongX ? p.x() : p.z();
			if (w.t.isWater(p.x(), p.z())) continue;
			if (a < wMin) nearShore = true;
			if (a > wMax) farShore = true;
		}
		br.approachBoth = nearShore && farShore;

		double s = 0;
		if (crossed) {
			s += 15;
		} else {
			s += 10 * Math.min(1, (double) lines / waterWidth) * 0.8;
			diag.add("bridge: no dry walkable path from shore to shore (deck covers " + lines + "/" + waterWidth + " water lines, check orientation, gaps, step heights and 2-block headroom)");
		}
		s += br.avgWidth >= 3 ? 5 : (br.avgWidth >= 2 ? 3.5 : (br.avgWidth >= 1 ? 1.5 : 0));
		if (piers == 0) {
			s += 3;
			diag.add("bridge: no piers under the deck");
		} else {
			s += 5.0 * grounded / piers;
			if (grounded < piers) diag.add("bridge: " + (piers - grounded) + "/" + piers + " pier columns stop in the water above the riverbed");
		}
		s += midClear >= 1 ? 5 : (midClear == 0 ? 2.5 : 0);
		if (midClear < 1 && midTop != Integer.MIN_VALUE) diag.add("bridge: deck sits at water level at mid-span (clearance " + midClear + ")");
		br.score = Math.min(W_FUNCTION, s);
		return br;
	}

	private static boolean railAt(World w, boolean alongX, int c, int p, int feetY) {
		int x = alongX ? c : p, z = alongX ? p : c;
		String n = w.at(x, feetY, z);
		return n != null && !BlockInfo.passable(n);
	}

	// ---------------------------------------------------------------- rooms

	static final class Room {
		double score;
		boolean found;
		/** footprint of the largest story (used for size and porch checks). */
		Set<Long> footprint = new HashSet<>();
		/** union of every story footprint (used for internal stairs/ladders). */
		Set<Long> allFootprints = new HashSet<>();
		int ringY;
		int topRingY;
		int dominantFloor;
		int lowestFloor;
		int fMinX, fMaxX, fMinZ, fMaxZ;
		double walkRatio;
		int medianHeadroom;
		boolean door;
		boolean doorApproach;
		int furniture;
		int buried;
		int stories;
		Integer leakY;
	}

	/** one enclosed, roofed story: a ring layer, its floor and per-column headroom. */
	static final class Story {
		Set<Long> footprint;
		int ringY;
		int floor;
		int nonFurniture;
		int walkable;
		int medianHeadroom;
		boolean door;
		boolean approach;
		/** first layer where the interior is open to the outside through more than a 1-wide gap, or null. */
		Integer leakY;
		Map<Long, Integer> floorY = new HashMap<>();
	}

	static Room room(Scenario sc, World w, List<String> diag, Map<String, Object> stats) {
		Room r = new Room();
		int minArea = sc.kind() == Kind.TOWER ? 4 : (sc.kind() == Kind.HUT || sc.kind() == Kind.COTTAGE ? 20 : 9);

		// every enclosed + roofed layer becomes a candidate; layers sharing a floor merge into one story
		Map<Integer, Story> byFloor = new HashMap<>();
		for (int y = w.minY; y <= w.maxY; y++) {
			Set<Long> enclosed = enclosedAt(w, y);
			if (enclosed.size() < 4) continue;
			int covered = 0;
			for (long k : enclosed) {
				int x = kx(k), z = kz(k);
				for (int yy = y + 1; yy <= w.maxY; yy++) {
					if (w.enclosing(x, yy, z) && w.at(x, yy, z) != null) { covered++; break; }
				}
			}
			if (covered < 0.6 * enclosed.size()) continue;
			Story st = story(w, enclosed, y);
			Story prev = byFloor.get(st.floor);
			if (prev == null || st.footprint.size() > prev.footprint.size()) byFloor.put(st.floor, st);
		}
		if (byFloor.isEmpty()) {
			diag.add("room: no enclosed, roofed interior found (walls must form a closed ring with a roof above)");
			stats.put("roomArea", 0);
			r.score = 0;
			return r;
		}
		List<Story> stories = new ArrayList<>(byFloor.values());
		stories.sort((a, b) -> Integer.compare(a.floor, b.floor));
		Story primary = stories.stream().max((a, b) -> Integer.compare(a.footprint.size(), b.footprint.size())).orElse(stories.get(0));
		r.found = true;
		r.stories = stories.size();
		r.footprint = primary.footprint;
		r.ringY = primary.ringY;
		r.dominantFloor = primary.floor;
		r.lowestFloor = stories.get(0).floor;
		r.topRingY = stories.get(stories.size() - 1).ringY;
		r.medianHeadroom = primary.medianHeadroom;
		r.fMinX = Integer.MAX_VALUE; r.fMaxX = Integer.MIN_VALUE; r.fMinZ = Integer.MAX_VALUE; r.fMaxZ = Integer.MIN_VALUE;
		for (long k : primary.footprint) {
			r.fMinX = Math.min(r.fMinX, kx(k)); r.fMaxX = Math.max(r.fMaxX, kx(k));
			r.fMinZ = Math.min(r.fMinZ, kz(k)); r.fMaxZ = Math.max(r.fMaxZ, kz(k));
		}
		// upper stories only count when a player can get there (own door, ladder/stairs, or a hole in the floor)
		List<Story> reachableStories = new ArrayList<>();
		for (int i = 0; i < stories.size(); i++) {
			Story st = stories.get(i);
			if (i == 0 || st.door || climbable(w, st, stories.get(0).floor)) reachableStories.add(st);
		}
		if (reachableStories.size() < stories.size()) stats.put("unreachableStories", stories.size() - reachableStories.size());
		int walk = 0, nonF = 0;
		for (Story st : reachableStories) {
			walk += st.walkable;
			nonF += st.nonFurniture;
			r.allFootprints.addAll(st.footprint);
			r.door |= st.door;
			r.doorApproach |= st.door && st.approach;
			if (st.door && st.leakY != null && r.leakY == null) r.leakY = st.leakY;
		}
		r.walkRatio = nonF == 0 ? 0 : (double) walk / nonF;

		// furniture: must not be embedded in its story's floor layer and must be reachable from at least one side
		for (Map.Entry<RelPos, String> e : w.b.entrySet()) {
			RelPos p = e.getKey();
			if (!BlockInfo.isFurniture(w.names.get(p))) continue;
			r.furniture++;
			long col = key(p.x(), 0, p.z());
			boolean embedded = false;
			// sitting in the floor layer itself means it replaced a floor block (e.g. a hollow_box double floor)
			for (Story st : stories) {
				if (st.footprint.contains(col) && p.y() == st.floor) embedded = true;
			}
			boolean reachable = !w.blocking(p.x(), p.y() + 1, p.z());
			for (int[] d : DIRS4) {
				if (!w.blocking(p.x() + d[0], p.y(), p.z() + d[1]) || !w.blocking(p.x() + d[0], p.y() + 1, p.z() + d[1])) reachable = true;
			}
			if (embedded || !reachable) r.buried++;
		}

		stats.put("roomStories", stories.size());
		stats.put("roomArea", primary.footprint.size());
		stats.put("roomRingY", primary.ringY);
		stats.put("roomFloorY", primary.floor);
		stats.put("roomWalkRatio", round2(r.walkRatio));
		stats.put("roomMedianHeadroom", r.medianHeadroom);
		stats.put("doorway", r.door);
		stats.put("doorApproach", r.doorApproach);
		stats.put("furniture", r.furniture);
		stats.put("furnitureBuried", r.buried);

		int area = primary.footprint.size();
		stats.put("roomLeakY", r.leakY);
		double s = 4 * Math.min(1, (double) area / minArea);
		s += 9 * r.walkRatio;
		s += r.medianHeadroom >= 3 ? 3 : (r.medianHeadroom >= 2 ? 1.5 : 0);
		s += (r.door ? 4 : 0) + (r.doorApproach ? 3 : 0);
		s += r.furniture == 0 ? 1.5 : 4.0 * (r.furniture - r.buried) / r.furniture;
		s += r.leakY == null ? 3 : 0;
		if (r.leakY != null) diag.add("room: interior is open to the outside at y=" + r.leakY + " (gap between wall top and roof, e.g. unfilled gable end)");
		if (r.walkRatio < 0.75) diag.add("room: only " + pct(r.walkRatio) + " of interior floor has 2+ blocks of headroom (median " + r.medianHeadroom + ")");
		if (r.medianHeadroom <= 1) diag.add("room: interior headroom is 1 block, likely a double floor (hollow_box) or a roof that is too low");
		if (!r.door) diag.add("room: no 2-block-tall doorway connects any story to the outside");
		else if (!r.doorApproach) diag.add("room: doorway has no standable step or porch outside it");
		if (r.buried > 0) diag.add("room: " + r.buried + "/" + r.furniture + " furniture blocks are buried in the floor or walled in");
		if (area < minArea) diag.add("room: interior only " + area + " columns (expected >= " + minArea + ")");
		r.score = Math.min(W_FUNCTION, s);
		return r;
	}

	private static boolean climbable(World w, Story st, int lowestFloor) {
		for (long k : st.footprint) {
			int x = kx(k), z = kz(k);
			if (st.floorY.getOrDefault(k, st.floor) < st.floor - 1) return true;
			for (int y = lowestFloor; y <= st.floor + 1; y++) {
				String n = w.at(x, y, z);
				if (n != null && (n.equals("ladder") || n.equals("scaffolding") || n.equals("vine") || n.endsWith("_stairs"))) return true;
			}
		}
		return false;
	}

	private static Story story(World w, Set<Long> rawEnclosed, int ringY) {
		Story st = new Story();
		st.ringY = ringY;
		Map<Long, Integer> head = new HashMap<>();
		Map<Integer, Integer> floorHist = new HashMap<>();
		Map<Integer, Integer> roomyHist = new HashMap<>();
		for (long k : rawEnclosed) {
			int x = kx(k), z = kz(k);
			int y = ringY;
			while (y > w.minY - 10 && !w.blocking(x, y, z) && !w.water(x, y, z)) y--;
			int h = 0;
			while (h < 8 && !w.blocking(x, y + 1 + h, z)) h++;
			st.floorY.put(k, y);
			head.put(k, h);
			String fn = w.at(x, y, z);
			if (fn == null || !BlockInfo.isFurniture(fn)) {
				floorHist.merge(y, 1, Integer::sum);
				if (h >= 2) roomyHist.merge(y, 1, Integer::sum);
			}
		}
		// vote the main floor with standing-height columns so 1-high eave pockets over wall tops can't win
		if (!roomyHist.isEmpty()) floorHist = roomyHist;
		st.floor = floorHist.entrySet().stream().max((a, b) -> a.getValue() != b.getValue().intValue()
				? Integer.compare(a.getValue(), b.getValue()) : Integer.compare(b.getKey(), a.getKey())).map(Map.Entry::getKey).orElse(ringY - 1);

		// columns standing 2+ above the main floor are wall tops or eave pockets, not part of this room
		Set<Long> enclosed = new HashSet<>();
		for (long k : rawEnclosed) {
			if (st.floorY.get(k) <= st.floor + 1) enclosed.add(k);
		}
		st.footprint = enclosed;
		List<Integer> heads = new ArrayList<>();
		for (long k : enclosed) {
			int x = kx(k), z = kz(k);
			int y = st.floorY.get(k);
			String fn = w.at(x, y, z);
			// furniture and railings are obstacles by design, not failed floor space
			if (fn != null && (BlockInfo.isFurniture(fn) || BlockInfo.isRailing(fn))) continue;
			st.nonFurniture++;
			heads.add(head.get(k));
			if (head.get(k) >= 2 && w.support(x, y, z) && !w.water(x, y + 1, z)) st.walkable++;
		}
		heads.sort(Integer::compare);
		st.medianHeadroom = heads.isEmpty() ? 0 : heads.get(heads.size() / 2);

		// doorway: 2-tall opening through the wall ring into an outside cell with a place to stand
		for (long k : enclosed) {
			if (st.approach) break;
			int x = kx(k), z = kz(k);
			int fy = st.floorY.get(k);
			if (head.get(k) < 2) continue;
			for (int[] d : DIRS4) {
				int wx = x + d[0], wz = z + d[1];
				if (enclosed.contains(key(wx, 0, wz))) continue;
				if (w.blocking(wx, fy + 1, wz) || w.blocking(wx, fy + 2, wz)) continue;
				int ox = wx + d[0], oz = wz + d[1];
				if (enclosed.contains(key(ox, 0, oz))) continue;
				boolean open = (!w.blocking(ox, fy + 1, oz) && !w.blocking(ox, fy + 2, oz))
						|| (!w.blocking(ox, fy + 2, oz) && !w.blocking(ox, fy + 3, oz));
				if (!open) continue;
				st.door = true;
				// the outside cell needs a standing spot within one step of the interior floor
				for (int fy2 = fy; fy2 <= fy + 2; fy2++) {
					if (w.stand(ox, fy2, oz)) st.approach = true;
				}
				if (st.approach) break;
			}
		}
		// weather-tightness: every layer between floor and ceiling must stay enclosed (1-wide doors/windows allowed)
		Map<Long, Integer> ceiling = new HashMap<>();
		List<Integer> ceilings = new ArrayList<>();
		for (long k : enclosed) {
			int c = st.floorY.get(k) + 1 + head.get(k);
			ceiling.put(k, c);
			ceilings.add(c);
		}
		ceilings.sort(Integer::compare);
		int medianCeiling = ceilings.isEmpty() ? ringY : ceilings.get(ceilings.size() / 2);
		// ladder shafts and stairwells rise far above the room ceiling; they lead to another story, not outside
		ceiling.replaceAll((k, c) -> c > medianCeiling + 2 ? Integer.MIN_VALUE : c);
		int top = ringY;
		for (int c : ceiling.values()) top = Math.max(top, c);
		// only walled stories (enclosed at body height) can leak; open-sided lookouts and pavilions are open by design
		boolean walled = false;
		for (int y = st.floor + 1; y <= st.floor + 2; y++) {
			Set<Long> body = enclosedAt(w, y);
			int inside = 0;
			for (long k : enclosed) if (body.contains(k)) inside++;
			if (!enclosed.isEmpty() && inside >= 0.8 * enclosed.size()) walled = true;
		}
		// only layers above the wall ring: openings lower down are doors, windows or deliberate open fronts
		for (int y = ringY + 1; walled && y < top && st.leakY == null; y++) {
			Set<Long> layer = enclosedAt(w, y);
			for (long k : enclosed) {
				int x = kx(k), z = kz(k);
				if (ceiling.get(k) > y && st.floorY.get(k) < y && !layer.contains(k) && !w.enclosing(x, y, z)) {
					st.leakY = y;
					break;
				}
			}
		}
		return st;
	}

	/** 2d flood from outside the build bbox at layer y; returns interior cells not reached. */
	private static boolean wallAt(World w, int x, int y, int z) {
		String n = w.at(x, y, z);
		return n != null && BlockInfo.enclosing(n);
	}

	static Set<Long> enclosedAt(World w, int y) {
		int x0 = w.minX - 1, x1 = w.maxX + 1, z0 = w.minZ - 1, z1 = w.maxZ + 1;
		Set<Long> seen = new HashSet<>();
		ArrayDeque<int[]> q = new ArrayDeque<>();
		for (int x = x0; x <= x1; x++) {
			for (int z = z0; z <= z1; z++) {
				if ((x == x0 || x == x1 || z == z0 || z == z1) && !w.enclosing(x, y, z) && seen.add(key(x, 0, z))) q.add(new int[]{x, z});
			}
		}
		while (!q.isEmpty()) {
			int[] c = q.poll();
			for (int[] d : DIRS4) {
				int nx = c[0] + d[0], nz = c[1] + d[1];
				if (nx < x0 || nx > x1 || nz < z0 || nz > z1) continue;
				if (w.enclosing(nx, y, nz)) continue;
				// 1-wide gaps between wall blocks (doorways, open windows) count as sealed for room detection
				// (framed by build blocks on both sides, open on both faces, so terrain-walled alleys stay open)
				boolean gapX = wallAt(w, nx - 1, y, nz) && wallAt(w, nx + 1, y, nz) && !w.enclosing(nx, y, nz - 1) && !w.enclosing(nx, y, nz + 1);
				boolean gapZ = wallAt(w, nx, y, nz - 1) && wallAt(w, nx, y, nz + 1) && !w.enclosing(nx - 1, y, nz) && !w.enclosing(nx + 1, y, nz);
				if (gapX || gapZ) continue;
				if (seen.add(key(nx, 0, nz))) q.add(new int[]{nx, nz});
			}
		}
		Set<Long> enclosed = new HashSet<>();
		for (int x = x0; x <= x1; x++) {
			for (int z = z0; z <= z1; z++) {
				long k = key(x, 0, z);
				if (!seen.contains(k) && !w.enclosing(x, y, z) && !w.t.solid(x, y, z)) enclosed.add(k);
			}
		}
		return enclosed;
	}

	// ---------------------------------------------------------------- intent

	static double intent(Scenario sc, World w, Room room, Bridge br, List<String> diag, Map<String, Object> stats) {
		Map<String, Integer> counts = new LinkedHashMap<>();
		int structural = 0;
		for (String n : w.names.values()) {
			counts.merge(n, 1, Integer::sum);
			if (BlockInfo.isStructural(n)) structural++;
		}
		double s = 0;
		switch (sc.id()) {
			case "bridge_ns_channel" -> {
				s += 8 * br.railingFrac;
				s += br.approachBoth ? 7 : 0;
				if (br.railingFrac < 0.8) diag.add("intent: railings on both deck edges cover only " + pct(br.railingFrac) + " of the span");
				if (!br.approachBoth) diag.add("intent: bridge does not land on both banks");
			}
			case "bridge_ew_channel" -> {
				int stone = 0;
				for (String n : w.names.values()) if (BlockInfo.isStructural(n) && BlockInfo.isStoneFamily(n)) stone++;
				double share = structural == 0 ? 0 : (double) stone / structural;
				stats.put("stoneShare", round2(share));
				s += 8 * Math.min(1, share / 0.6);
				int archUnder = 0;
				for (Map.Entry<RelPos, String> e : w.b.entrySet()) {
					String st = e.getValue();
					if (BlockInfo.name(st).endsWith("_stairs") && BlockInfo.prop(st, "half").equals("top") && w.t.isWater(e.getKey().x(), e.getKey().z())) archUnder++;
				}
				s += br.archRise >= 1 ? 7 : (archUnder >= 4 ? 4 : 0);
				if (share < 0.6) diag.add("intent: only " + pct(share) + " of structure is stone for a stone bridge");
				if (br.archRise < 1) diag.add("intent: deck is flat, no arch rise at mid-span");
			}
			case "beachside_hut_10x10" -> {
				if (room != null && room.found) {
					int wx = room.fMaxX - room.fMinX + 3, wz = room.fMaxZ - room.fMinZ + 3;
					stats.put("hutOuterSize", wx + "x" + wz);
					s += 2.5 * axisFit(wx) + 2.5 * axisFit(wz);
					if (axisFit(wx) < 1 || axisFit(wz) < 1) diag.add("intent: hut outer size " + wx + "x" + wz + " vs requested 10x10");
					int porch = 0;
					for (RelPos p : w.b.keySet()) if (p.x() > room.fMaxX + 1) porch++;
					s += 5 * Math.min(1, porch / 6.0);
					if (porch < 6) diag.add("intent: little or no porch/deck toward the water (east)");
				}
				int oak = 0;
				for (String n : w.names.values()) if (BlockInfo.isStructural(n) && BlockInfo.isOakFamily(n)) oak++;
				double share = structural == 0 ? 0 : (double) oak / structural;
				stats.put("oakShare", round2(share));
				s += 5 * Math.min(1, share / 0.5);
				if (share < 0.5) diag.add("intent: oak is only " + pct(share) + " of the structure");
			}
			case "cliff_watchtower" -> {
				int cx = room != null && room.found ? (room.fMinX + room.fMaxX) / 2 : (w.minX + w.maxX) / 2;
				int cz = room != null && room.found ? (room.fMinZ + room.fMaxZ) / 2 : (w.minZ + w.maxZ) / 2;
				int ground = w.t.groundTop(cx, cz);
				int h = w.maxY - ground;
				stats.put("towerHeight", h);
				s += 5 * Math.min(1, h / 8.0);
				if (h < 8) diag.add("intent: tower only rises " + h + " blocks above the ground at its centre");
				int ladders = counts.getOrDefault("ladder", 0) + counts.getOrDefault("scaffolding", 0) + counts.getOrDefault("vine", 0);
				Set<Integer> stairLevels = new HashSet<>();
				if (room != null && room.found) {
					for (RelPos p : w.b.keySet()) {
						String n = w.names.get(p);
						if (n.endsWith("_stairs") && room.allFootprints.contains(key(p.x(), 0, p.z())) && p.y() < w.maxY - 2) stairLevels.add(p.y());
					}
				}
				boolean access = ladders >= 3 || stairLevels.size() >= 3;
				s += access ? 5 : 0;
				if (!access) diag.add("intent: no ladder or internal stair to climb the tower");
				s += lookout(w, ground, diag);
			}
			case "tight_survival_shelter" -> {
				int ess = 0;
				for (String n : List.of("crafting_table", "furnace", "chest", "barrel")) if (counts.containsKey(n)) ess++;
				s += 5 * Math.min(1, ess / 2.0);
				boolean door = counts.keySet().stream().anyMatch(n -> n.endsWith("_door"));
				s += door ? 5 : (room != null && room.door ? 2 : 0);
				boolean torch = counts.containsKey("torch") || counts.containsKey("wall_torch");
				boolean anyLight = counts.keySet().stream().anyMatch(BlockInfo::isLight);
				s += torch ? 5 : (anyLight ? 2 : 0);
				if (ess < 2) diag.add("intent: missing starter essentials (crafting table / furnace / chest)");
				if (!door) diag.add("intent: no door block");
				if (!torch) diag.add("intent: no torches from the inventory used for lighting");
			}
			case "neighbor_forge" -> {
				Set<String> forge = new HashSet<>();
				for (String n : w.names.values()) if (BlockInfo.isForge(n)) forge.add(n);
				s += forge.size() >= 2 ? 5 : (forge.size() == 1 ? 3 : 0);
				int overlap = 0;
				int minDist = Integer.MAX_VALUE;
				for (RelPos p : w.b.keySet()) {
					if (w.t.existing.containsKey(p)) overlap++;
					for (RelPos e : w.t.existing.keySet()) {
						minDist = Math.min(minDist, Math.max(Math.abs(p.x() - e.x()), Math.abs(p.z() - e.z())));
					}
				}
				stats.put("houseOverlap", overlap);
				stats.put("houseDistance", minDist);
				s += overlap == 0 ? 5 : Math.max(0, 5 - overlap);
				s += minDist <= 6 ? 5 : (minDist <= 10 ? 2.5 : 0);
				if (forge.size() < 2) diag.add("intent: forge needs smithing blocks (furnace / blast furnace / anvil / smithing table / lava)");
				if (overlap > 0) diag.add("intent: " + overlap + " blocks overwrite the existing house");
				if (minDist > 6) diag.add("intent: forge is " + minDist + " blocks from the house, not next to it");
			}
			case "medieval_cottage_turret" -> {
				// turret: a tower mass whose top clears the main roof by 2+ on several columns beside the main room
				int mainTop = Integer.MIN_VALUE;
				Map<Long, Integer> top = new HashMap<>();
				for (RelPos p : w.b.keySet()) top.merge(key(p.x(), 0, p.z()), p.y(), Math::max);
				if (room != null && room.found) {
					for (long k : room.footprint) mainTop = Math.max(mainTop, top.getOrDefault(k, Integer.MIN_VALUE));
				}
				int turretCols = 0;
				for (Map.Entry<Long, Integer> e : top.entrySet()) {
					boolean inMain = room != null && room.found && room.footprint.contains(e.getKey());
					if (!inMain && mainTop != Integer.MIN_VALUE && e.getValue() >= mainTop + 2) turretCols++;
				}
				stats.put("turretColumns", turretCols);
				s += turretCols >= 4 ? 5 : (turretCols >= 1 ? 2.5 : 0);
				if (turretCols < 4) diag.add("intent: no turret rising 2+ above the main roof beside the cottage");
				// stone base with lighter timber/plaster upper walls
				int lowStone = 0, low = 0, highStone = 0, high = 0;
				int floor = room != null && room.found ? room.lowestFloor : w.minY;
				for (Map.Entry<RelPos, String> e : w.b.entrySet()) {
					String n = w.names.get(e.getKey());
					if (!AestheticScorer.wallMaterial(e.getValue())) continue;
					int y = e.getKey().y();
					if (y >= floor && y <= floor + 1) { low++; if (BlockInfo.isStoneFamily(n)) lowStone++; }
					if (y >= floor + 3 && y <= floor + 6) { high++; if (BlockInfo.isStoneFamily(n)) highStone++; }
				}
				double lowShare = low == 0 ? 0 : (double) lowStone / low, highShare = high == 0 ? 1 : (double) highStone / high;
				stats.put("baseStoneShare", round2(lowShare));
				stats.put("upperStoneShare", round2(highShare));
				s += (lowShare >= 0.5 ? 2.5 : 0) + (highShare <= 0.7 ? 2.5 : 0);
				if (lowShare < 0.5) diag.add("intent: base of the cottage is not stone (" + pct(lowShare) + ")");
				if (highShare > 0.7) diag.add("intent: upper walls are all stone, no timber/plaster contrast");
				// garden: flowers, bushes and leaves around the cottage
				int garden = 0;
				for (String n : w.names.values()) if (BlockInfo.isFoliage(n)) garden++;
				s += 5 * Math.min(1, garden / 8.0);
				if (garden < 8) diag.add("intent: only " + garden + " garden/foliage blocks for a cottagecore build");
			}
			case "stone_timber_bridge" -> {
				int stone = 0, wood = 0;
				for (String n : w.names.values()) {
					if (!BlockInfo.isStructural(n)) continue;
					if (BlockInfo.isStoneFamily(n)) stone++;
					else if (n.contains("oak") || n.contains("spruce") || n.contains("birch") || n.contains("planks") || BlockInfo.isLogLike(n)) wood++;
				}
				double share = structural == 0 ? 0 : (double) stone / structural;
				stats.put("stoneShare", round2(share));
				s += (share >= 0.3 ? 2.5 : 0) + (wood >= 8 ? 2.5 : 0);
				if (share < 0.3 || wood < 8) diag.add("intent: needs both stone (" + pct(share) + ") and timber (" + wood + " blocks)");
				int archUnder = 0;
				for (Map.Entry<RelPos, String> e : w.b.entrySet()) {
					String st = e.getValue();
					if (BlockInfo.name(st).endsWith("_stairs") && BlockInfo.prop(st, "half").equals("top") && w.t.isWater(e.getKey().x(), e.getKey().z())) archUnder++;
				}
				s += br.archRise >= 1 && archUnder >= 4 ? 5 : (br.archRise >= 1 || archUnder >= 4 ? 3 : 0);
				if (br.archRise < 1 && archUnder < 4) diag.add("intent: no arch (deck rise or arch stairs under the span)");
				s += 5 * br.railingFrac;
				if (br.railingFrac < 0.8) diag.add("intent: railings cover only " + pct(br.railingFrac) + " of the span");
			}
			default -> {}
		}
		return Math.min(W_INTENT, s);
	}

	private static double lookout(World w, int ground, List<String> diag) {
		for (int y = w.maxY; y >= ground + 5; y--) {
			Set<Long> deck = new HashSet<>();
			for (int x = w.minX; x <= w.maxX; x++) {
				for (int z = w.minZ; z <= w.maxZ; z++) {
					String n = w.at(x, y, z);
					// roof slopes (stairs) are not a lookout floor
					if (n != null && !n.endsWith("_stairs") && w.stand(x, y + 1, z)) deck.add(key(x, 0, z));
				}
			}
			int dxMin = Integer.MAX_VALUE, dxMax = Integer.MIN_VALUE, dzMin = Integer.MAX_VALUE, dzMax = Integer.MIN_VALUE;
			for (long k : deck) {
				dxMin = Math.min(dxMin, kx(k)); dxMax = Math.max(dxMax, kx(k));
				dzMin = Math.min(dzMin, kz(k)); dzMax = Math.max(dzMax, kz(k));
			}
			// a ridge cap is a line, a platform needs some area in both directions
			if (deck.size() < 6 || dxMax - dxMin < 1 || dzMax - dzMin < 1) continue;
			int rail = 0;
			for (long k : deck) {
				int x = kx(k), z = kz(k);
				for (int[] d : DIRS4) {
					if (deck.contains(key(x + d[0], 0, z + d[1]))) continue;
					String n = w.at(x + d[0], y + 1, z + d[1]);
					if (n != null && !BlockInfo.passable(n)) rail++;
				}
			}
			return 2.5 + (rail >= 4 ? 2.5 : 0);
		}
		diag.add("intent: no lookout platform (6+ standable blocks) near the top");
		return 0;
	}

	private static double axisFit(int v) {
		if (v >= 8 && v <= 12) return 1;
		int off = v < 8 ? 8 - v : v - 12;
		return clamp(1 - off / 4.0);
	}

	// ---------------------------------------------------------------- craft

	static double craft(Scenario sc, World w, Room room, List<String> diag, Map<String, Object> stats) {
		Map<String, Integer> structural = new LinkedHashMap<>();
		int stairSlab = 0, glass = 0, light = 0, thin = 0;
		Set<String> trims = new HashSet<>();
		for (Map.Entry<RelPos, String> e : w.b.entrySet()) {
			String n = w.names.get(e.getKey());
			if (BlockInfo.isStructural(n)) structural.merge(n, 1, Integer::sum);
			boolean roofZone = room == null || !room.found || e.getKey().y() >= room.topRingY;
			if (BlockInfo.isStairOrSlab(n) && roofZone) stairSlab++;
			if (BlockInfo.isGlass(n)) glass++;
			if (BlockInfo.isLight(n)) light++;
			if (BlockInfo.isThin(n) && !BlockInfo.isLight(n)) thin++;
			String tk = BlockInfo.trimKind(n);
			if (!tk.isEmpty()) trims.add(tk);
		}
		int distinct = structural.size();
		int total = structural.values().stream().mapToInt(Integer::intValue).sum();
		int dominant = structural.values().stream().mapToInt(Integer::intValue).max().orElse(0);
		stats.put("palette", distinct);
		stats.put("stairsSlabs", stairSlab);
		stats.put("glass", glass);
		stats.put("lights", light);
		stats.put("trimKinds", trims.size());

		double s = distinct >= 4 ? 5 : (distinct == 3 ? 4 : (distinct == 2 ? 2 : 0));
		if (distinct < 3) diag.add("craft: only " + distinct + " structural materials, looks monochrome");
		boolean bridge = sc.kind() == Kind.BRIDGE;
		int stairTarget = bridge ? 6 : 12;
		s += 5 * Math.min(1, (double) stairSlab / stairTarget);
		if (stairSlab < stairTarget) diag.add("craft: " + stairSlab + " stairs/slabs " + (bridge ? "" : "in the roof ") + "(target " + stairTarget + ")");
		if (bridge) {
			s += light >= 2 ? 2.5 : (light == 1 ? 1.25 : 0);
			s += thin >= 8 ? 2.5 : 2.5 * thin / 8.0;
		} else {
			s += glass >= 2 ? 2.5 : (glass == 1 ? 1.25 : 0);
			s += light >= 2 ? 2.5 : (light == 1 ? 1.25 : 0);
			if (glass < 2) diag.add("craft: fewer than 2 windows");
		}
		if (light < 2) diag.add("craft: fewer than 2 light sources");
		s += trims.size() >= 3 ? 5 : (trims.size() == 2 ? 3.5 : (trims.size() == 1 ? 2 : 0));
		if (trims.size() < 2) diag.add("craft: little framing/trim (logs, fences, trapdoors, walls)");
		if (total > 0 && dominant > 0.85 * total) {
			s -= 2;
			diag.add("craft: one material is over 85% of the structure");
		}
		return clamp(s / W_CRAFT) * W_CRAFT;
	}

	// ---------------------------------------------------------------- helpers

	static final int[][] DIRS4 = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};
	static final int[][] DIRS6 = {{1, 0, 0}, {-1, 0, 0}, {0, 1, 0}, {0, -1, 0}, {0, 0, 1}, {0, 0, -1}};
	static final int[][] DIRS18 = dirs18();

	private static int[][] dirs18() {
		List<int[]> out = new ArrayList<>();
		for (int dx = -1; dx <= 1; dx++) for (int dy = -1; dy <= 1; dy++) for (int dz = -1; dz <= 1; dz++) {
			int m = Math.abs(dx) + Math.abs(dy) + Math.abs(dz);
			if (m == 1 || m == 2) out.add(new int[]{dx, dy, dz});
		}
		return out.toArray(new int[0][]);
	}

	static long key(int x, int y, int z) {
		return ((long) (x + 512) << 40) | ((long) (y + 512) << 20) | (z + 512);
	}

	static int kx(long k) {
		return (int) ((k >> 40) & 0xFFFFF) - 512;
	}

	static int kz(long k) {
		return (int) (k & 0xFFFFF) - 512;
	}

	static double clamp(double v) {
		return Math.max(0, Math.min(1, v));
	}

	static double round1(double v) {
		return Math.round(v * 10) / 10.0;
	}

	static double round2(double v) {
		return Math.round(v * 100) / 100.0;
	}

	static String pct(double v) {
		return Math.round(v * 100) + "%";
	}

	private static List<Category> roundCats(List<Category> cats) {
		List<Category> out = new ArrayList<>();
		for (Category c : cats) out.add(new Category(c.name(), round1(c.score()), c.max()));
		return out;
	}
}
