package com.sightbuild.eval;

import com.sightbuild.core.BuildPlan.RelPos;
import com.sightbuild.eval.Scenarios.Kind;
import com.sightbuild.eval.Scenarios.Scenario;
import com.sightbuild.eval.VoxelScorer.Bridge;
import com.sightbuild.eval.VoxelScorer.Room;
import com.sightbuild.eval.VoxelScorer.World;

import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static com.sightbuild.eval.VoxelScorer.DIRS4;
import static com.sightbuild.eval.VoxelScorer.clamp;
import static com.sightbuild.eval.VoxelScorer.key;
import static com.sightbuild.eval.VoxelScorer.kx;
import static com.sightbuild.eval.VoxelScorer.kz;
import static com.sightbuild.eval.VoxelScorer.pct;
import static com.sightbuild.eval.VoxelScorer.round2;

/**
 * deterministic architectural craft checks added in v0.1.4 (KoalaBuilds-style cottagecore / medieval survival):
 * compound massing, blended block texturing and facade depth with placed micro-details. every check looks at
 * where a block sits relative to the build, not just whether it appears, so the prompt can't game it with a
 * pile of decor blocks.
 */
final class AestheticScorer {
	private AestheticScorer() {}

	static final double W_MASS = 8, W_TEXTURE = 8, W_DETAIL = 9;
	static final double W = W_MASS + W_TEXTURE + W_DETAIL;

	static double score(Scenario sc, World w, Room room, Bridge br, List<String> diag, Map<String, Object> stats) {
		Facade f = facade(w);
		stats.put("facadeCells", f.cells.size());
		boolean tight = !sc.context().inventoryBlocks().isEmpty();
		double mass = sc.kind() == Kind.BRIDGE ? bridgeForm(w, br, diag, stats) : massing(w, room, tight, diag, stats);
		double tex = texture(sc, w, room, f, diag, stats);
		double det = detail(sc, w, room, f, diag, stats);
		stats.put("aestheticMassing", VoxelScorer.round1(mass));
		stats.put("aestheticTexture", VoxelScorer.round1(tex));
		stats.put("aestheticDetail", VoxelScorer.round1(det));
		return mass + tex + det;
	}

	// ---------------------------------------------------------------- facade model

	/** exterior-exposed full wall cells: full structural build blocks with open outside air beside them. */
	static final class Facade {
		/** cell -> outward directions (index into DIRS4) that face outside air. */
		final Map<RelPos, List<Integer>> cells = new HashMap<>();
	}

	static boolean wallMaterial(String state) {
		String n = BlockInfo.name(state);
		return BlockInfo.isStructural(n) && BlockInfo.shape(state) == BlockInfo.Shape.FULL && !BlockInfo.isThin(n)
				&& !n.endsWith("_trapdoor");
	}

	static Facade facade(World w) {
		Facade f = new Facade();
		Map<Integer, Set<Long>> interior = new HashMap<>();
		for (Map.Entry<RelPos, String> e : w.b.entrySet()) {
			RelPos p = e.getKey();
			if (!wallMaterial(e.getValue())) continue;
			Set<Long> inside = interior.computeIfAbsent(p.y(), y -> VoxelScorer.enclosedAt(w, y));
			List<Integer> out = new java.util.ArrayList<>();
			for (int i = 0; i < 4; i++) {
				int qx = p.x() + DIRS4[i][0], qz = p.z() + DIRS4[i][1];
				if (w.blocking(qx, p.y(), qz)) continue;
				if (inside.contains(key(qx, 0, qz))) continue;
				out.add(i);
			}
			if (!out.isEmpty()) f.cells.put(p, out);
		}
		return f;
	}

	// ---------------------------------------------------------------- massing (buildings)

	/** with a tight survival inventory every extra mass costs scarce blocks, so one compound cue earns full credit. */
	static double massing(World w, Room room, boolean tight, List<String> diag, Map<String, Object> stats) {
		int floor = room != null && room.found ? room.lowestFloor : w.minY;
		// silhouette at body height: roofed walls, posts and interiors (roof overhangs and open decks excluded)
		Set<Long> sil = new HashSet<>();
		if (room != null && room.found) sil.addAll(room.allFootprints);
		Set<Long> covered = new HashSet<>();
		for (RelPos p : w.b.keySet()) if (p.y() >= floor + 3 && BlockInfo.isStructural(w.names.get(p))) covered.add(key(p.x(), 0, p.z()));
		for (Map.Entry<RelPos, String> e : w.b.entrySet()) {
			RelPos p = e.getKey();
			String n = w.names.get(p);
			if (p.y() < floor + 1 || p.y() > floor + 2) continue;
			long k = key(p.x(), 0, p.z());
			if (BlockInfo.enclosing(n) && !BlockInfo.isFoliage(n) && covered.contains(k)) sil.add(k);
		}
		double fill = fillRatio(sil);
		stats.put("silhouetteFill", round2(fill));

		// distinct ridge heights: local maxima of roof-top columns, grouped by height
		Map<Long, Integer> top = new HashMap<>();
		Map<Long, String> topName = new HashMap<>();
		for (Map.Entry<RelPos, String> e : w.b.entrySet()) {
			RelPos p = e.getKey();
			long k = key(p.x(), 0, p.z());
			if (!top.containsKey(k) || top.get(k) < p.y()) {
				top.put(k, p.y());
				topName.put(k, w.names.get(p));
			}
		}
		Map<Integer, Integer> ridgeCells = new HashMap<>();
		for (Map.Entry<Long, Integer> e : top.entrySet()) {
			String n = topName.get(e.getKey());
			if (!BlockInfo.isStairOrSlab(n) && !BlockInfo.isStructural(n)) continue;
			if (e.getValue() < floor + 3) continue;
			int x = kx(e.getKey()), z = kz(e.getKey());
			boolean max = true;
			for (int[] d : DIRS4) {
				Integer nt = top.get(key(x + d[0], 0, z + d[1]));
				if (nt != null && nt > e.getValue()) max = false;
			}
			if (max) ridgeCells.merge(e.getValue(), 1, Integer::sum);
		}
		int ridges = 0;
		for (int c : ridgeCells.values()) if (c >= 2) ridges++;
		stats.put("ridgeLevels", ridges);

		// annex: tall framed columns (walls, posts, roofs) beyond the main room and its overhang
		int annex = 0;
		int[] main = mainRoomBox(room);
		if (main != null) {
			Set<Long> seen = new HashSet<>();
			for (Map.Entry<RelPos, String> e : w.b.entrySet()) {
				RelPos p = e.getKey();
				String n = w.names.get(p);
				if (p.y() < floor + 2 || !BlockInfo.isStructural(n)) continue;
				boolean outside = p.x() < main[0] - 2 || p.x() > main[1] + 2 || p.z() < main[2] - 2 || p.z() > main[3] + 2;
				if (outside && seen.add(key(p.x(), 0, p.z()))) annex++;
			}
		}
		stats.put("annexColumns", annex);

		int signals = (fill <= 0.85 ? 1 : 0) + (ridges >= 2 ? 1 : 0) + (annex >= 6 ? 1 : 0);
		stats.put("massingSignals", signals);
		if (signals == 0) diag.add("aesthetic: single rectangular mass (silhouette fill " + pct(fill) + ", " + ridges + " ridge level, " + annex + " annex columns); add a wing, porch, lean-to or turret");
		else if (signals == 1) diag.add("aesthetic: massing has only one compound cue (fill " + pct(fill) + ", ridges " + ridges + ", annex " + annex + ")");
		return signals >= (tight ? 1 : 2) ? W_MASS : (signals == 1 ? 5 : 0);
	}

	/**
	 * bbox {minX, maxX, minZ, maxZ} of the largest connected piece of the primary room footprint. room detection
	 * unions every enclosed region on a layer, so an enclosed porch or wing would otherwise swallow the annex.
	 */
	static int[] mainRoomBox(Room room) {
		if (room == null || !room.found || room.footprint.isEmpty()) return null;
		Set<Long> seen = new HashSet<>();
		Set<Long> best = Set.of();
		for (long start : room.footprint) {
			if (seen.contains(start)) continue;
			Set<Long> comp = new HashSet<>();
			ArrayDeque<Long> q = new ArrayDeque<>();
			q.add(start);
			seen.add(start);
			while (!q.isEmpty()) {
				long k = q.poll();
				comp.add(k);
				for (int[] d : DIRS4) {
					long n = key(kx(k) + d[0], 0, kz(k) + d[1]);
					if (room.footprint.contains(n) && seen.add(n)) q.add(n);
				}
			}
			if (comp.size() > best.size()) best = comp;
		}
		int[] b = {Integer.MAX_VALUE, Integer.MIN_VALUE, Integer.MAX_VALUE, Integer.MIN_VALUE};
		for (long k : best) {
			b[0] = Math.min(b[0], kx(k)); b[1] = Math.max(b[1], kx(k));
			b[2] = Math.min(b[2], kz(k)); b[3] = Math.max(b[3], kz(k));
		}
		return b;
	}

	static double fillRatio(Set<Long> cols) {
		if (cols.isEmpty()) return 1;
		int minX = Integer.MAX_VALUE, maxX = Integer.MIN_VALUE, minZ = Integer.MAX_VALUE, maxZ = Integer.MIN_VALUE;
		for (long k : cols) {
			minX = Math.min(minX, kx(k)); maxX = Math.max(maxX, kx(k));
			minZ = Math.min(minZ, kz(k)); maxZ = Math.max(maxZ, kz(k));
		}
		return (double) cols.size() / ((maxX - minX + 1) * (maxZ - minZ + 1));
	}

	// ---------------------------------------------------------------- bridge form

	static double bridgeForm(World w, Bridge br, List<String> diag, Map<String, Object> stats) {
		Map<Long, Integer> deck = br == null ? Map.of() : br.deck;
		// arch ribs: upside-down stairs or top slabs under something, above open water
		int ribs = 0;
		for (Map.Entry<RelPos, String> e : w.b.entrySet()) {
			RelPos p = e.getKey();
			if (!w.t.isWater(p.x(), p.z())) continue;
			if (!invertedUnder(w, p, e.getValue())) continue;
			ribs++;
		}
		stats.put("archRibs", ribs);
		double s = 3 * Math.min(1, ribs / 6.0);
		if (ribs < 6) diag.add("aesthetic: " + ribs + " upside-down stair/slab arch ribs under the deck (target 6)");

		// parapets: blocks standing on the deck edge, varied in height and material
		Set<Integer> heights = new HashSet<>();
		Set<String> kinds = new HashSet<>();
		for (Map.Entry<Long, Integer> d : deck.entrySet()) {
			int x = kx(d.getKey()), z = kz(d.getKey());
			for (int[] dir : DIRS4) {
				long nk = key(x + dir[0], 0, z + dir[1]);
				if (deck.containsKey(nk)) continue;
				int h = 0;
				String topKind = null;
				for (int y = d.getValue(); y <= d.getValue() + 3; y++) {
					String n = w.at(x + dir[0], y, z + dir[1]);
					if (n == null || BlockInfo.isAir(n)) continue;
					h = y - d.getValue() + 1;
					topKind = parapetKind(n);
				}
				if (h > 0) {
					heights.add(h);
					kinds.add(topKind);
				}
			}
		}
		stats.put("parapetHeights", heights.size());
		stats.put("parapetKinds", kinds.size());
		s += (heights.size() >= 2 ? 1.25 : 0) + (kinds.size() >= 2 ? 1.25 : 0);
		if (heights.size() < 2 || kinds.size() < 2) diag.add("aesthetic: parapet is uniform (" + heights.size() + " heights, " + kinds.size() + " materials); step it with walls, posts, slabs and lanterns");

		// piers: separate grounded supports in the water
		Set<Long> pierCols = new HashSet<>();
		for (RelPos p : w.b.keySet()) {
			if (w.t.isWater(p.x(), p.z()) && p.y() <= w.t.groundTop(p.x(), p.z()) + 1) pierCols.add(key(p.x(), 0, p.z()));
		}
		int groups = components(pierCols);
		stats.put("pierGroups", groups);
		s += groups >= 2 ? 2.5 : (groups == 1 ? 1.25 : 0);
		if (groups < 2) diag.add("aesthetic: " + groups + " grounded pier groups (a multi-arch span wants 2+)");
		return Math.min(W_MASS, s);
	}

	private static String parapetKind(String n) {
		if (BlockInfo.isLight(n)) return "light";
		if (BlockInfo.isStairOrSlab(n)) return "stairslab";
		String tk = BlockInfo.trimKind(n);
		return tk.isEmpty() ? "full" : tk;
	}

	static int components(Set<Long> cols) {
		Set<Long> seen = new HashSet<>();
		int groups = 0;
		for (long start : cols) {
			if (!seen.add(start)) continue;
			groups++;
			ArrayDeque<Long> q = new ArrayDeque<>();
			q.add(start);
			while (!q.isEmpty()) {
				long k = q.poll();
				for (int[] d : DIRS4) {
					long n = key(kx(k) + d[0], 0, kz(k) + d[1]);
					if (cols.contains(n) && seen.add(n)) q.add(n);
				}
			}
		}
		return groups;
	}

	/** an upside-down stair or top slab tucked directly under another build block (eave trim, arch rib, awning). */
	static boolean invertedUnder(World w, RelPos p, String state) {
		String n = BlockInfo.name(state);
		boolean inverted = (n.endsWith("_stairs") && BlockInfo.prop(state, "half").equals("top"))
				|| (n.endsWith("_slab") && BlockInfo.prop(state, "type").equals("top"));
		if (!inverted) return false;
		String above = w.at(p.x(), p.y() + 1, p.z());
		return above != null && !BlockInfo.passable(above);
	}

	// ---------------------------------------------------------------- texture

	static double texture(Scenario sc, World w, Room room, Facade f, List<String> diag, Map<String, Object> stats) {
		boolean tight = !sc.context().inventoryBlocks().isEmpty();
		// material variety: distinct full wall materials used meaningfully
		Map<String, Integer> fullCounts = new HashMap<>();
		for (Map.Entry<RelPos, String> e : w.b.entrySet()) {
			if (wallMaterial(e.getValue())) fullCounts.merge(w.names.get(e.getKey()), 1, Integer::sum);
		}
		int materials = 0;
		for (int c : fullCounts.values()) if (c >= 3) materials++;
		int target = tight ? 3 : 5;
		stats.put("wallMaterials", materials);
		double variety = 2.5 * Math.min(1, (double) materials / target);
		if (materials < target) diag.add("aesthetic: " + materials + " full-block wall materials (target " + target + ")");

		// blending: facade cells beside a different material of the same family (stone with stone, wood/plaster with wood/plaster)
		int blended = 0, eligible = 0;
		for (Map.Entry<RelPos, List<Integer>> e : f.cells.entrySet()) {
			RelPos p = e.getKey();
			String n = w.names.get(p);
			if (BlockInfo.isLogLike(n)) continue;
			eligible++;
			boolean diff = false;
			// side-by-side neighbours along the face only: stacked courses (stone plinth under planks) are layering, not blending
			for (int[] d : DIRS4) {
				RelPos q = new RelPos(p.x() + d[0], p.y(), p.z() + d[1]);
				String qs = w.b.get(q);
				if (qs == null || !wallMaterial(qs)) continue;
				String qn = BlockInfo.name(qs);
				if (qn.equals(n) || BlockInfo.isLogLike(qn)) continue;
				if (BlockInfo.isStoneFamily(qn) == BlockInfo.isStoneFamily(n)) diff = true;
			}
			if (diff) blended++;
		}
		double blend = eligible == 0 ? 0 : (double) blended / eligible;
		stats.put("facadeBlend", round2(blend));
		double blendScore = 3.5 * Math.min(1, blend / 0.25);
		if (blend < 0.25) diag.add("aesthetic: only " + pct(blend) + " of exposed wall faces blend materials (target 25%, e.g. mix(stone_bricks, cobblestone, andesite, mossy_cobblestone))");

		// roof trim: the edge of the roof uses a different stair material than the body
		double trim = 0;
		if (sc.kind() == Kind.BRIDGE) {
			Map<String, Integer> ss = new HashMap<>();
			for (String n : w.names.values()) if (BlockInfo.isStairOrSlab(n)) ss.merge(n.replaceAll("_(stairs|slab)$", ""), 1, Integer::sum);
			int kinds = 0;
			for (int c : ss.values()) if (c >= 3) kinds++;
			trim = kinds >= 2 ? 2 : (kinds == 1 ? 1 : 0);
			stats.put("stairSlabMaterials", kinds);
		} else {
			int roofFrom = room != null && room.found ? room.topRingY : w.minY + 3;
			Map<Long, String> roofTop = new HashMap<>();
			Map<Long, Integer> roofY = new HashMap<>();
			for (Map.Entry<RelPos, String> e : w.b.entrySet()) {
				RelPos p = e.getKey();
				String n = w.names.get(p);
				if (!BlockInfo.isStairOrSlab(n) || p.y() < roofFrom) continue;
				if (BlockInfo.prop(e.getValue(), "half").equals("top")) continue;
				long k = key(p.x(), 0, p.z());
				if (!roofY.containsKey(k) || roofY.get(k) < p.y()) {
					roofY.put(k, p.y());
					// compare materials, not shapes: spruce_stairs and spruce_slab are the same roof material
					roofTop.put(k, n.replaceAll("_(stairs|slab)$", ""));
				}
			}
			Map<String, Integer> edge = new HashMap<>(), body = new HashMap<>();
			for (Map.Entry<Long, String> e : roofTop.entrySet()) {
				int x = kx(e.getKey()), z = kz(e.getKey());
				boolean isEdge = false;
				for (int[] d : DIRS4) if (!roofTop.containsKey(key(x + d[0], 0, z + d[1]))) isEdge = true;
				(isEdge ? edge : body).merge(e.getValue(), 1, Integer::sum);
			}
			Set<String> roofMats = new HashSet<>();
			for (Map.Entry<String, Integer> e : edge.entrySet()) if (e.getValue() >= 3) roofMats.add(e.getKey());
			for (Map.Entry<String, Integer> e : body.entrySet()) if (e.getValue() >= 3) roofMats.add(e.getKey());
			String bodyMain = body.entrySet().stream().max(Map.Entry.comparingByValue()).map(Map.Entry::getKey).orElse("");
			// a trim material lives on the roof border (gable edges and/or eaves) and stays out of the body
			boolean contrast = false;
			for (Map.Entry<String, Integer> e : edge.entrySet()) {
				int inBody = body.getOrDefault(e.getKey(), 0);
				if (e.getValue() >= 3 && !e.getKey().equals(bodyMain) && !bodyMain.isEmpty() && inBody <= 0.25 * (e.getValue() + inBody)) contrast = true;
			}
			stats.put("roofMaterials", roofMats.size());
			stats.put("roofTrimContrast", contrast);
			trim = contrast ? 2 : (roofMats.size() >= 2 ? 1 : 0);
			if (!contrast) diag.add("aesthetic: roof edge and body use the same stairs (" + bodyMain + "); frame it with a contrasting trimStairBlock");
		}
		return variety + blendScore + trim;
	}

	// ---------------------------------------------------------------- facade depth & micro-details

	static double detail(Scenario sc, World w, Room room, Facade f, List<String> diag, Map<String, Object> stats) {
		boolean bridge = sc.kind() == Kind.BRIDGE;
		Map<String, Integer> inv = sc.context().inventoryBlocks();
		boolean foliageAffordable = inv.isEmpty() || inv.keySet().stream().anyMatch(k -> BlockInfo.isFoliage(BlockInfo.name(k)));

		// relief: exposed wall cells beside a block that steps out past them (framing posts, recessed panels, bays);
		// buildings only count above the floor so stilts and deck edges don't read as facade depth
		int reliefFrom = room != null && room.found ? room.lowestFloor + 1 : Integer.MIN_VALUE;
		int relief = 0;
		for (Map.Entry<RelPos, List<Integer>> e : f.cells.entrySet()) {
			RelPos p = e.getKey();
			if (p.y() < reliefFrom) continue;
			boolean hit = false;
			for (int di : e.getValue()) {
				int[] d = DIRS4[di];
				int[][] perps = {{d[1], -d[0]}, {-d[1], d[0]}};
				for (int[] pp : perps) {
					String lat = w.at(p.x() + pp[0], p.y(), p.z() + pp[1]);
					String proud = w.at(p.x() + pp[0] + d[0], p.y(), p.z() + pp[1] + d[1]);
					if (lat != null && proud != null && !BlockInfo.passable(lat) && !BlockInfo.passable(proud) && !BlockInfo.isFoliage(proud)) hit = true;
				}
			}
			if (hit) relief++;
		}
		stats.put("reliefCells", relief);

		int inverted = 0;
		for (Map.Entry<RelPos, String> e : w.b.entrySet()) if (invertedUnder(w, e.getKey(), e.getValue())) inverted++;
		stats.put("invertedUnderTrim", inverted);

		// shutters and planters: trapdoors hugging a window
		int shutters = 0;
		for (Map.Entry<RelPos, String> e : w.b.entrySet()) {
			RelPos p = e.getKey();
			if (!w.names.get(p).endsWith("_trapdoor")) continue;
			boolean nearWindow = false;
			for (int dx = -1; dx <= 1; dx++) for (int dy = -1; dy <= 1; dy++) for (int dz = -1; dz <= 1; dz++) {
				String n = w.at(p.x() + dx, p.y() + dy, p.z() + dz);
				if (n != null && BlockInfo.isGlass(n)) nearWindow = true;
			}
			if (nearWindow) shutters++;
		}
		stats.put("windowTrapdoors", shutters);

		// foliage attached to the build (climbing leaves, planters, flowers in boxes)
		int foliage = 0;
		for (Map.Entry<RelPos, String> e : w.b.entrySet()) {
			RelPos p = e.getKey();
			if (!BlockInfo.isFoliage(w.names.get(p))) continue;
			int[][] six = {{1, 0, 0}, {-1, 0, 0}, {0, 1, 0}, {0, -1, 0}, {0, 0, 1}, {0, 0, -1}};
			for (int[] d : six) {
				String n = w.at(p.x() + d[0], p.y() + d[1], p.z() + d[2]);
				if (n != null && !BlockInfo.isFoliage(n)) { foliage++; break; }
			}
		}
		stats.put("attachedFoliage", foliage);

		// chimney: a capped stack whose top clears every roof stair around it
		boolean chimney = false, campfireCap = false;
		Map<Long, Integer> top = new HashMap<>();
		for (RelPos p : w.b.keySet()) top.merge(key(p.x(), 0, p.z()), p.y(), Math::max);
		for (Map.Entry<Long, Integer> e : top.entrySet()) {
			int x = kx(e.getKey()), z = kz(e.getKey()), y = e.getValue();
			String cap = w.at(x, y, z);
			boolean capOk = cap.endsWith("campfire") || (BlockInfo.isStoneFamily(cap) && !BlockInfo.isStairOrSlab(cap)) || cap.endsWith("_wall");
			if (!capOk) continue;
			String b1 = w.at(x, y - 1, z), b2 = w.at(x, y - 2, z);
			if (b1 == null || b2 == null || BlockInfo.passable(b1) || BlockInfo.passable(b2) || BlockInfo.isStairOrSlab(b1)) continue;
			boolean nearRoof = false, clears = true;
			for (int dx = -2; dx <= 2; dx++) for (int dz = -2; dz <= 2; dz++) {
				if (dx == 0 && dz == 0) continue;
				for (int yy = y - 4; yy <= y + 4; yy++) {
					String n = w.at(x + dx, yy, z + dz);
					if (n == null || !n.endsWith("_stairs")) continue;
					if (Math.abs(dx) <= 1 && Math.abs(dz) <= 1) nearRoof = true;
					if (yy >= y) clears = false;
				}
			}
			if (nearRoof && clears) {
				chimney = true;
				if (cap.endsWith("campfire")) campfireCap = true;
			}
		}
		stats.put("chimney", chimney ? (campfireCap ? "campfire" : "stack") : "none");

		// exterior clutter and ground blending outside the main room
		int clutter = 0, ground = 0;
		int[] main = mainRoomBox(room);
		for (Map.Entry<RelPos, String> e : w.b.entrySet()) {
			RelPos p = e.getKey();
			String n = w.names.get(p);
			boolean inRoom = main != null && p.x() >= main[0] - 1 && p.x() <= main[1] + 1 && p.z() >= main[2] - 1 && p.z() <= main[3] + 1;
			if (inRoom || w.t.isWater(p.x(), p.z())) continue;
			if (BlockInfo.isClutter(n) && w.support(p.x(), p.y() - 1, p.z())) clutter++;
			if (BlockInfo.isGroundBlend(n) && p.y() <= w.t.groundTop(p.x(), p.z()) + 1) ground++;
		}
		stats.put("exteriorClutter", clutter);
		stats.put("groundBlend", ground);

		int lights = 0;
		for (String n : w.names.values()) if (BlockInfo.isLight(n)) lights++;

		double s = 0, max = 0;
		s += 2.5 * Math.min(1, relief / 16.0); max += 2.5;
		if (relief < 16) diag.add("aesthetic: flat facades, " + relief + " wall cells next to proud framing or recesses (target 16)");
		s += 1.5 * Math.min(1, inverted / 4.0); max += 1.5;
		if (inverted < 4) diag.add("aesthetic: " + inverted + " upside-down eave/arch trim blocks tucked under the structure (target 4)");
		if (foliageAffordable) {
			s += 1.5 * Math.min(1, foliage / 4.0); max += 1.5;
			if (foliage < 4) diag.add("aesthetic: " + foliage + " foliage blocks attached to the build (leaves, planters, flowers; target 4)");
		}
		s += 1.0 * Math.min(1, ground / 5.0); max += 1.0;
		if (ground < 5) diag.add("aesthetic: " + ground + " path/ground blending blocks (coarse_dirt, gravel, moss, cobble; target 5)");
		if (bridge) {
			s += 1.5 * Math.min(1, lights / 4.0); max += 1.5;
			if (lights < 4) diag.add("aesthetic: " + lights + " lanterns along the bridge (target 4)");
		} else {
			s += 1.5 * Math.min(1, shutters / 4.0); max += 1.5;
			if (shutters < 4) diag.add("aesthetic: " + shutters + " trapdoor shutters/planters beside windows (target 4)");
			s += chimney ? (campfireCap || !inv.isEmpty() ? 1.0 : 0.6) : 0; max += 1.0;
			if (!chimney) diag.add("aesthetic: no chimney stack clearing the roof (stone column capped with a campfire)");
			s += 0.5 * Math.min(1, clutter / 3.0); max += 0.5;
			if (clutter < 3) diag.add("aesthetic: " + clutter + " exterior props (barrels, hay, composter, lanterns; target 3)");
		}
		return W_DETAIL * clamp(s / max);
	}
}
