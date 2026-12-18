package com.sightbuild.core;

import com.google.gson.Gson;
import com.google.gson.JsonSyntaxException;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.UnaryOperator;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class BuildPlan {
	// Usage is supplied by the provider, so blueprint JSON cannot set it.
	transient GenerationUsage usage;

	public GenerationUsage usage() {
		return usage;
	}
	private static final Gson GSON = new Gson();
	/** a mix entry with an optional trailing weight, e.g. "minecraft:stone_bricks[foo=bar]:5". */
	private static final Pattern WEIGHTED = Pattern.compile("^(.*?):(\\d{1,4})$");

	public String name = "Generated Build";
	public String summary = "";
	public Map<String, String> palette = new LinkedHashMap<>();
	public List<BuildOp> ops = new ArrayList<>();

	public record RelPos(int x, int y, int z) {}

	public static class BuildOp {
		public String type; // box, walls, hollow_box, pillars, gable_roof, lean_to_roof, line, set, cylinder
		public String block; // palette key, direct minecraft:... block state, or mix(id:weight,...)
		public int x1, y1, z1;
		public int x2, y2, z2;
		public int x, y, z;
		public int radius;
		public int height;
		public boolean hollow;
		// For gable_roof:
		public String axis;       // "x" (ridge runs along X) or "z" (ridge runs along Z)
		public String stairBlock; // e.g. "minecraft:spruce_stairs"
		public String ridgeBlock; // e.g. "minecraft:spruce_slab"
		public String gableBlock; // e.g. "minecraft:oak_planks"
		// for gable_roof and lean_to_roof (v0.1.4):
		public String trimStairBlock; // contrasting stairs on the two outer gable/side edges
		public Boolean eaveTrim;      // upside-down stairs under the overhanging edges; null means true
		public String facing;         // lean_to_roof only: the low eave side ("north"|"south"|"east"|"west")
	}

	public record CompiledPlan(
			String name,
			String summary,
			Map<RelPos, String> blocks,
			Map<String, Integer> requiredBaseBlocks
	) {
		public MaterialAudit audit(Map<String, Integer> inventory) {
			Map<String, Integer> have = new LinkedHashMap<>();
			Map<String, Integer> missing = new LinkedHashMap<>();
			for (Map.Entry<String, Integer> entry : requiredBaseBlocks.entrySet()) {
				String baseId = entry.getKey();
				int needed = entry.getValue();
				int owned = inventory.getOrDefault(baseId, 0);
				have.put(baseId, Math.min(owned, needed));
				if (owned < needed) {
					missing.put(baseId, needed - owned);
				}
			}
			return new MaterialAudit(blocks.size(), have, missing);
		}
	}

	public record MaterialAudit(
			int totalBlocks,
			Map<String, Integer> have,
			Map<String, Integer> missing
	) {
		public boolean isFullyAffordable() {
			return missing.isEmpty();
		}
	}

	public static BuildPlan fromJson(String raw) {
		String cleaned = extractJsonObject(raw);
		if (cleaned == null || cleaned.isBlank()) {
			throw new IllegalArgumentException("Empty JSON build plan (raw length=" + (raw == null ? 0 : raw.length()) + ")");
		}
		try {
			BuildPlan plan = GSON.fromJson(cleaned, BuildPlan.class);
			if (plan == null) {
				String preview = raw.length() > 120 ? raw.substring(0, 120) + "..." : raw;
				throw new IllegalArgumentException("Empty JSON build plan (raw: " + preview.replace('\n', ' ') + ")");
			}
			if (plan.palette == null) plan.palette = new LinkedHashMap<>();
			if (plan.ops == null) plan.ops = new ArrayList<>();
			if (plan.name == null || plan.name.isBlank()) plan.name = "Generated Build";
			if (plan.summary == null) plan.summary = "";
			return plan;
		} catch (JsonSyntaxException e) {
			throw new IllegalArgumentException("Invalid JSON from model: " + e.getMessage(), e);
		}
	}

	static String extractJsonObject(String raw) {
		if (raw == null) return "{}";
		String trimmed = raw.trim();
		int firstBrace = trimmed.indexOf('{');
		int lastBrace = trimmed.lastIndexOf('}');
		if (firstBrace >= 0 && lastBrace > firstBrace) {
			return trimmed.substring(firstBrace, lastBrace + 1);
		}
		return trimmed;
	}

	public CompiledPlan compile(int maxBlocks, int maxRadius) {
		Map<RelPos, String> result = new LinkedHashMap<>();
		for (BuildOp op : ops) {
			if (op == null || op.type == null) continue;
			String opType = op.type.toLowerCase();
			if ("gable_roof".equals(opType)) {
				drawGableRoof(result, op, maxBlocks, maxRadius);
				continue;
			}
			if ("lean_to_roof".equals(opType)) {
				drawLeanToRoof(result, op, maxBlocks, maxRadius);
				continue;
			}
			String stateStr = resolveBlock(op.block);
			if (stateStr == null || stateStr.isBlank()) continue;

			switch (opType) {
				case "set" -> putBlock(result, op.x, op.y, op.z, stateStr, maxBlocks, maxRadius);
				case "box" -> fillBox(result, op.x1, op.y1, op.z1, op.x2, op.y2, op.z2, false, stateStr, maxBlocks, maxRadius);
				case "walls" -> fillWalls(result, op.x1, op.y1, op.z1, op.x2, op.y2, op.z2, stateStr, maxBlocks, maxRadius);
				case "hollow_box" -> fillBox(result, op.x1, op.y1, op.z1, op.x2, op.y2, op.z2, true, stateStr, maxBlocks, maxRadius);
				case "pillars" -> fillPillars(result, op.x1, op.y1, op.z1, op.x2, op.y2, op.z2, stateStr, maxBlocks, maxRadius);
				case "line" -> drawLine(result, op.x1, op.y1, op.z1, op.x2, op.y2, op.z2, stateStr, maxBlocks, maxRadius);
				case "cylinder" -> drawCylinder(result, op.x, op.y, op.z, op.radius, op.height, op.hollow, stateStr, maxBlocks, maxRadius);
				default -> {}
			}
		}

		Map<String, Integer> required = new LinkedHashMap<>();
		for (String stateStr : result.values()) {
			String baseId = baseBlockId(stateStr);
			required.merge(baseId, 1, Integer::sum);
		}
		return new CompiledPlan(name, summary, result, required);
	}

	/**
	 * resolves a palette key or direct id into a block spec: either a concrete state or a normalised
	 * mix(...) spec whose entries are resolved per position by {@link #pick}. returns null when nothing usable is left.
	 */
	private String resolveBlock(String key) {
		if (key == null || key.isBlank()) return null;
		String mapped = palette.get(key.trim());
		String raw = (mapped != null ? mapped : key).trim();
		if (isMix(raw)) return normaliseMix(raw);
		return withNamespace(raw);
	}

	private static String withNamespace(String state) {
		int bracket = state.indexOf('[');
		String id = bracket >= 0 ? state.substring(0, bracket) : state;
		return id.contains(":") ? state : "minecraft:" + state;
	}

	// ---------------------------------------------------------------- mix(...) textured palettes

	/** one weighted mix entry. */
	record MixEntry(String state, int weight) {}

	static boolean isMix(String spec) {
		if (spec == null) return false;
		String t = spec.trim();
		return t.regionMatches(true, 0, "mix(", 0, 4) && t.endsWith(")");
	}

	/** parses mix(a:5,b:3,c) into entries; malformed or zero-weight entries are skipped, never thrown. */
	static List<MixEntry> parseMix(String spec) {
		List<MixEntry> out = new ArrayList<>();
		if (!isMix(spec)) return out;
		String body = spec.trim();
		body = body.substring(4, body.length() - 1);
		for (String part : splitTopLevel(body)) {
			String p = part.trim();
			if (p.isEmpty()) continue;
			int weight = 1;
			Matcher m = WEIGHTED.matcher(p);
			if (m.matches()) {
				p = m.group(1).trim();
				weight = Integer.parseInt(m.group(2));
			}
			if (p.isEmpty() || weight <= 0 || isMix(p)) continue;
			out.add(new MixEntry(p, weight));
		}
		return out;
	}

	/** splits on commas that are not inside [...] block-state brackets. */
	private static List<String> splitTopLevel(String body) {
		List<String> parts = new ArrayList<>();
		int depth = 0, start = 0;
		for (int i = 0; i < body.length(); i++) {
			char c = body.charAt(i);
			if (c == '[') depth++;
			else if (c == ']') depth = Math.max(0, depth - 1);
			else if (c == ',' && depth == 0) {
				parts.add(body.substring(start, i));
				start = i + 1;
			}
		}
		parts.add(body.substring(start));
		return parts;
	}

	/** resolves palette keys and namespaces inside a mix; a mix with no usable entry resolves to null. */
	private String normaliseMix(String spec) {
		List<MixEntry> entries = parseMix(spec);
		List<MixEntry> resolved = new ArrayList<>();
		for (MixEntry e : entries) {
			String mapped = palette.get(e.state());
			String state = mapped != null && !isMix(mapped) ? mapped.trim() : e.state();
			resolved.add(new MixEntry(withNamespace(state), e.weight()));
		}
		return resolved.isEmpty() ? null : formatMix(resolved);
	}

	private static String formatMix(List<MixEntry> entries) {
		StringBuilder sb = new StringBuilder("mix(");
		for (int i = 0; i < entries.size(); i++) {
			if (i > 0) sb.append(',');
			sb.append(entries.get(i).state()).append(':').append(entries.get(i).weight());
		}
		return sb.append(')').toString();
	}

	/** applies a per-id transform to a plain state or to every entry of a mix, keeping the weights. */
	static String mapIds(String spec, UnaryOperator<String> fn) {
		if (spec == null) return null;
		if (!isMix(spec)) return fn.apply(spec);
		List<MixEntry> out = new ArrayList<>();
		for (MixEntry e : parseMix(spec)) out.add(new MixEntry(fn.apply(e.state()), e.weight()));
		return out.isEmpty() ? null : formatMix(out);
	}

	/**
	 * the concrete state for one cell: plain specs pass through, mix specs pick an entry by a deterministic
	 * hash of (x, y, z) so the same plan always compiles to the same blocks.
	 */
	static String pick(String spec, int x, int y, int z) {
		if (!isMix(spec)) return spec;
		List<MixEntry> entries = parseMix(spec);
		if (entries.isEmpty()) return null;
		int total = 0;
		for (MixEntry e : entries) total += e.weight();
		long h = x * 0x9E3779B97F4A7C15L ^ y * 0xC2B2AE3D27D4EB4FL ^ z * 0x165667B19E3779F9L;
		h = (h ^ (h >>> 30)) * 0xBF58476D1CE4E5B9L;
		h = (h ^ (h >>> 27)) * 0x94D049BB133111EBL;
		h ^= h >>> 31;
		int roll = (int) Math.floorMod(h, (long) total);
		for (MixEntry e : entries) {
			roll -= e.weight();
			if (roll < 0) return e.state();
		}
		return entries.get(entries.size() - 1).state();
	}

	/** merges block-state properties into a state, overriding existing keys: withProps("a[x=1]", "x=2,y=3") -> "a[x=2,y=3]". */
	static String withProps(String state, String props) {
		int bracket = state.indexOf('[');
		String id = bracket >= 0 ? state.substring(0, bracket) : state;
		Map<String, String> merged = new LinkedHashMap<>();
		if (bracket >= 0) {
			String inner = state.substring(bracket + 1).replace("]", "");
			for (String kv : inner.split(",")) {
				String[] parts = kv.split("=", 2);
				if (parts.length == 2 && !parts[0].isBlank()) merged.put(parts[0].trim(), parts[1].trim());
			}
		}
		for (String kv : props.split(",")) {
			String[] parts = kv.split("=", 2);
			if (parts.length == 2 && !parts[0].isBlank()) merged.put(parts[0].trim(), parts[1].trim());
		}
		if (merged.isEmpty()) return id;
		StringBuilder sb = new StringBuilder(id).append('[');
		int i = 0;
		for (Map.Entry<String, String> e : merged.entrySet()) {
			if (i++ > 0) sb.append(',');
			sb.append(e.getKey()).append('=').append(e.getValue());
		}
		return sb.append(']').toString();
	}

	public static String baseBlockId(String stateStr) {
		int bracket = stateStr.indexOf('[');
		String id = bracket >= 0 ? stateStr.substring(0, bracket) : stateStr;
		id = id.trim();
		return id.contains(":") ? id : "minecraft:" + id;
	}

	private static void putBlock(
			Map<RelPos, String> out, int x, int y, int z,
			String spec, int maxBlocks, int maxRadius
	) {
		if (Math.abs(x) > maxRadius || Math.abs(z) > maxRadius || y < -maxRadius || y > maxRadius * 2) {
			return;
		}
		String state = pick(spec, x, y, z);
		if (state == null || state.isBlank()) return;
		String base = baseBlockId(state);
		// placed leaves must not decay once the blueprint is built
		if (base.endsWith("_leaves") && !state.contains("persistent=")) state = withProps(state, "persistent=true");
		RelPos pos = new RelPos(x, y, z);
		if (base.equals("minecraft:air") || base.equals("minecraft:cave_air")) {
			out.remove(pos);
			return;
		}
		if (!out.containsKey(pos) && out.size() >= maxBlocks) {
			return;
		}
		out.put(pos, state);
	}

	private static void fillBox(
			Map<RelPos, String> out,
			int x1, int y1, int z1, int x2, int y2, int z2,
			boolean hollow, String state, int maxBlocks, int maxRadius
	) {
		int minX = Math.min(x1, x2), maxX = Math.max(x1, x2);
		int minY = Math.min(y1, y2), maxY = Math.max(y1, y2);
		int minZ = Math.min(z1, z2), maxZ = Math.max(z1, z2);
		for (int y = minY; y <= maxY; y++) {
			for (int x = minX; x <= maxX; x++) {
				for (int z = minZ; z <= maxZ; z++) {
					if (hollow && x > minX && x < maxX && y > minY && y < maxY && z > minZ && z < maxZ) {
						continue;
					}
					putBlock(out, x, y, z, state, maxBlocks, maxRadius);
				}
			}
		}
	}

	private static void fillWalls(
			Map<RelPos, String> out,
			int x1, int y1, int z1, int x2, int y2, int z2,
			String state, int maxBlocks, int maxRadius
	) {
		int minX = Math.min(x1, x2), maxX = Math.max(x1, x2);
		int minY = Math.min(y1, y2), maxY = Math.max(y1, y2);
		int minZ = Math.min(z1, z2), maxZ = Math.max(z1, z2);
		for (int y = minY; y <= maxY; y++) {
			for (int x = minX; x <= maxX; x++) {
				for (int z = minZ; z <= maxZ; z++) {
					if (x == minX || x == maxX || z == minZ || z == maxZ) {
						putBlock(out, x, y, z, state, maxBlocks, maxRadius);
					}
				}
			}
		}
	}

	private static void fillPillars(
			Map<RelPos, String> out,
			int x1, int y1, int z1, int x2, int y2, int z2,
			String state, int maxBlocks, int maxRadius
	) {
		int minY = Math.min(y1, y2), maxY = Math.max(y1, y2);
		int[][] corners = {{x1, z1}, {x2, z1}, {x1, z2}, {x2, z2}};
		for (int[] c : corners) {
			for (int y = minY; y <= maxY; y++) {
				putBlock(out, c[0], y, c[1], state, maxBlocks, maxRadius);
			}
		}
	}

	/**
	 * overhanging pitched stair roof with ridge cap and closed gable triangles. the two outer gable edges use
	 * {@code trimStairBlock} when given, and (unless {@code eaveTrim} is false) get upside-down stairs tucked under
	 * each overhanging step so the roof reads with real depth from below. every material may be a mix(...).
	 */
	private void drawGableRoof(Map<RelPos, String> out, BuildOp op, int maxBlocks, int maxRadius) {
		int minX = Math.min(op.x1, op.x2), maxX = Math.max(op.x1, op.x2);
		int minZ = Math.min(op.z1, op.z2), maxZ = Math.max(op.z1, op.z2);
		int baseY = op.y != 0 ? op.y : op.y1;
		boolean ridgeAlongX = "x".equalsIgnoreCase(op.axis);
		RoofMaterials m = roofMaterials(op);
		if (m == null) return;

		int span = ridgeAlongX ? maxZ - minZ : maxX - minX;
		int lenMin = ridgeAlongX ? minX : minZ, lenMax = ridgeAlongX ? maxX : maxZ;
		int sideMin = ridgeAlongX ? minZ : minX, sideMax = ridgeAlongX ? maxZ : maxX;
		// stair facing climbs toward the ridge; the low side of the minimum edge faces +axis
		String upFromMin = ridgeAlongX ? "south" : "east", upFromMax = ridgeAlongX ? "north" : "west";
		int steps = span / 2;
		for (int s = 0; s <= steps; s++) {
			int y = baseY + s;
			int low = sideMin + s, high = sideMax - s;
			for (int l = lenMin; l <= lenMax; l++) {
				boolean edge = l == lenMin || l == lenMax;
				String stairs = edge && m.trim != null ? m.trim : m.stairs;
				if (low == high) {
					String ridge = edge && m.trimRidge != null ? m.trimRidge : m.ridge;
					putRoof(out, ridgeAlongX, l, y, low, ridge, null, maxBlocks, maxRadius);
					continue;
				}
				putRoof(out, ridgeAlongX, l, y, low, stairs, "facing=" + upFromMin, maxBlocks, maxRadius);
				putRoof(out, ridgeAlongX, l, y, high, stairs, "facing=" + upFromMax, maxBlocks, maxRadius);
				// upside-down eave trim under the overhanging gable-edge steps (never over existing blocks)
				if (edge && m.eaveTrim && s >= 1) {
					String under = m.trim != null ? m.trim : m.stairs;
					putRoofIfEmpty(out, ridgeAlongX, l, y - 1, low, under, "facing=" + upFromMax + ",half=top", maxBlocks, maxRadius);
					putRoofIfEmpty(out, ridgeAlongX, l, y - 1, high, under, "facing=" + upFromMin + ",half=top", maxBlocks, maxRadius);
				}
				// fill gable end triangles 1 block inset from the overhang, starting at the eave layer so no
				// slit is left between the wall top and the roof; never overwrite blocks already placed
				if (m.gable != null && (l == lenMin + 1 || l == lenMax - 1)) {
					for (int c = low + 1; c < high; c++) {
						putRoofIfEmpty(out, ridgeAlongX, l, y, c, m.gable, null, maxBlocks, maxRadius);
					}
				}
			}
		}
	}

	/**
	 * single-slope stair roof for porches, mudrooms, awnings and side wings. {@code facing} names the low eave
	 * side: the roof starts at {@code y} on that edge and climbs one block per row away from it. the two side
	 * edges use {@code trimStairBlock}, get eave trim underneath, and the side triangles 1 block in from each edge
	 * are closed with {@code gableBlock} (default: the stair material; "minecraft:air" leaves them open).
	 */
	private void drawLeanToRoof(Map<RelPos, String> out, BuildOp op, int maxBlocks, int maxRadius) {
		int minX = Math.min(op.x1, op.x2), maxX = Math.max(op.x1, op.x2);
		int minZ = Math.min(op.z1, op.z2), maxZ = Math.max(op.z1, op.z2);
		int baseY = op.y != 0 ? op.y : op.y1;
		String low = op.facing == null ? "south" : op.facing.trim().toLowerCase();
		boolean rowsAlongX = low.equals("north") || low.equals("south"); // rows run along x when the slope is n/s
		RoofMaterials m = roofMaterials(op);
		if (m == null) return;
		String up = switch (low) {
			case "north" -> "south";
			case "east" -> "west";
			case "west" -> "east";
			default -> "north";
		};
		int depth = rowsAlongX ? maxZ - minZ + 1 : maxX - minX + 1;
		int wMin = rowsAlongX ? minX : minZ, wMax = rowsAlongX ? maxX : maxZ;
		for (int r = 0; r < depth; r++) {
			int y = baseY + r;
			int row = switch (low) {
				case "north" -> minZ + r;
				case "east" -> maxX - r;
				case "west" -> minX + r;
				default -> maxZ - r;
			};
			for (int wv = wMin; wv <= wMax; wv++) {
				boolean edge = wv == wMin || wv == wMax;
				String stairs = edge && m.trim != null ? m.trim : m.stairs;
				putRoof(out, rowsAlongX, wv, y, row, stairs, "facing=" + up, maxBlocks, maxRadius);
				if (edge && m.eaveTrim && r >= 1) {
					putRoofIfEmpty(out, rowsAlongX, wv, y - 1, row, m.trim != null ? m.trim : m.stairs, "facing=" + low + ",half=top", maxBlocks, maxRadius);
				}
				if (m.gable != null && r >= 1 && (wv == wMin + 1 || wv == wMax - 1)) {
					for (int fy = baseY; fy < y; fy++) {
						putRoofIfEmpty(out, rowsAlongX, wv, fy, row, m.gable, null, maxBlocks, maxRadius);
					}
				}
			}
		}
	}

	/** resolved roof materials (each may be a mix spec). */
	private record RoofMaterials(String stairs, String trim, String ridge, String trimRidge, String gable, boolean eaveTrim) {}

	private RoofMaterials roofMaterials(BuildOp op) {
		String stairs = resolveBlock(op.stairBlock != null ? op.stairBlock : op.block);
		if (stairs == null) return null;
		String trim = op.trimStairBlock != null ? resolveBlock(op.trimStairBlock) : null;
		String ridge = op.ridgeBlock != null ? resolveBlock(op.ridgeBlock) : mapIds(stairs, BuildPlan::slabFor);
		String trimRidge = trim != null && op.ridgeBlock == null ? mapIds(trim, BuildPlan::slabFor) : null;
		// gable ends are closed by default with the roof material's full block
		String gable = op.gableBlock != null ? resolveBlock(op.gableBlock) : mapIds(stairs, id -> defaultGableBlock(baseBlockId(id)));
		boolean eave = op.eaveTrim == null || op.eaveTrim;
		return new RoofMaterials(stairs, trim, ridge, trimRidge, gable, eave);
	}

	private static String slabFor(String state) {
		return baseBlockId(state).replace("_stairs", "_slab");
	}

	/** places a roof cell addressed as (along, y, across); props are merged into whatever entry the mix picks. */
	private static void putRoof(Map<RelPos, String> out, boolean alongX, int along, int y, int across, String spec, String props, int maxBlocks, int maxRadius) {
		int x = alongX ? along : across, z = alongX ? across : along;
		String state = pick(spec, x, y, z);
		if (state == null) return;
		putBlock(out, x, y, z, props == null ? state : withProps(state, props), maxBlocks, maxRadius);
	}

	private static void putRoofIfEmpty(Map<RelPos, String> out, boolean alongX, int along, int y, int across, String spec, String props, int maxBlocks, int maxRadius) {
		int x = alongX ? along : across, z = alongX ? across : along;
		if (out.containsKey(new RelPos(x, y, z))) return;
		putRoof(out, alongX, along, y, across, spec, props, maxBlocks, maxRadius);
	}

	/** full block matching a stair material, e.g. spruce_stairs -> spruce_planks, stone_brick_stairs -> stone_bricks. */
	static String defaultGableBlock(String stairBaseId) {
		String id = stairBaseId.endsWith("_stairs") ? stairBaseId.substring(0, stairBaseId.length() - "_stairs".length()) : stairBaseId;
		String name = id.contains(":") ? id.substring(id.indexOf(':') + 1) : id;
		String[] woods = {"oak", "spruce", "birch", "jungle", "acacia", "dark_oak", "mangrove", "cherry", "pale_oak", "bamboo", "crimson", "warped"};
		for (String w : woods) {
			if (name.equals(w)) return "minecraft:" + w + "_planks";
		}
		if (name.endsWith("brick") || name.endsWith("tile")) return "minecraft:" + name + "s";
		return "minecraft:" + name;
	}

	private static void drawLine(
			Map<RelPos, String> out,
			int x1, int y1, int z1, int x2, int y2, int z2,
			String state, int maxBlocks, int maxRadius
	) {
		int steps = Math.max(Math.abs(x2 - x1), Math.max(Math.abs(y2 - y1), Math.abs(z2 - z1)));
		if (steps == 0) {
			putBlock(out, x1, y1, z1, state, maxBlocks, maxRadius);
			return;
		}
		for (int i = 0; i <= steps; i++) {
			double t = (double) i / steps;
			int x = (int) Math.round(x1 + (x2 - x1) * t);
			int y = (int) Math.round(y1 + (y2 - y1) * t);
			int z = (int) Math.round(z1 + (z2 - z1) * t);
			putBlock(out, x, y, z, state, maxBlocks, maxRadius);
		}
	}

	private static void drawCylinder(
			Map<RelPos, String> out,
			int cx, int cy, int cz, int radius, int height, boolean hollow,
			String state, int maxBlocks, int maxRadius
	) {
		int r = Math.max(1, Math.min(radius, maxRadius));
		int h = Math.max(1, Math.min(height, maxRadius * 2));
		double rSq = (r + 0.35) * (r + 0.35);
		double innerSq = hollow ? Math.max(0, (r - 0.65) * (r - 0.65)) : -1;
		for (int dy = 0; dy < h; dy++) {
			for (int dx = -r; dx <= r; dx++) {
				for (int dz = -r; dz <= r; dz++) {
					double dSq = dx * dx + dz * dz;
					if (dSq <= rSq && dSq >= innerSq) {
						putBlock(out, cx + dx, cy + dy, cz + dz, state, maxBlocks, maxRadius);
					}
				}
			}
		}
	}

	public static BuildPlan createDemoHut(BuildContext ctx) {
		List<String> owned = new ArrayList<>(ctx.inventoryBlocks().keySet());
		String primary = owned.size() > 0 ? owned.get(0) : "minecraft:cobblestone";
		String secondary = owned.size() > 1 ? owned.get(1) : "minecraft:oak_planks";
		String accent = owned.size() > 2 ? owned.get(2) : "minecraft:oak_log";

		BuildPlan plan = new BuildPlan();
		plan.name = "Terrain-Adapted Shelter (Demo)";
		plan.summary = "5x5 survival shelter using " + shortName(primary) + " and " + shortName(secondary)
				+ " with foundation pillars adapted to the ground slope.";
		plan.palette.put("F", primary);
		plan.palette.put("W", secondary);
		plan.palette.put("P", accent);
		plan.palette.put("A", "minecraft:air");

		// Foundation stilts under the 4 corners down to the scanned terrain
		int[][] corners = {{-2, -2}, {2, -2}, {-2, 2}, {2, 2}};
		for (int[] c : corners) {
			int groundDy = ctx.surfaceOffsetAt(c[0], c[1]);
			if (groundDy < 0) {
				BuildOp stilt = new BuildOp();
				stilt.type = "line";
				stilt.block = "F";
				stilt.x1 = c[0]; stilt.y1 = groundDy; stilt.z1 = c[1];
				stilt.x2 = c[0]; stilt.y2 = 0; stilt.z2 = c[1];
				plan.ops.add(stilt);
			}
		}

		// Floor
		BuildOp floor = new BuildOp();
		floor.type = "box"; floor.block = "F";
		floor.x1 = -2; floor.y1 = 0; floor.z1 = -2;
		floor.x2 = 2; floor.y2 = 0; floor.z2 = 2;
		plan.ops.add(floor);

		// Hollow walls
		BuildOp walls = new BuildOp();
		walls.type = "hollow_box"; walls.block = "W";
		walls.x1 = -2; walls.y1 = 1; walls.z1 = -2;
		walls.x2 = 2; walls.y2 = 3; walls.z2 = 2;
		plan.ops.add(walls);

		// Corner pillars
		for (int[] c : corners) {
			BuildOp pillar = new BuildOp();
			pillar.type = "line"; pillar.block = "P";
			pillar.x1 = c[0]; pillar.y1 = 1; pillar.z1 = c[1];
			pillar.x2 = c[0]; pillar.y2 = 3; pillar.z2 = c[1];
			plan.ops.add(pillar);
		}

		// Roof
		BuildOp roof = new BuildOp();
		roof.type = "box"; roof.block = "F";
		roof.x1 = -2; roof.y1 = 4; roof.z1 = -2;
		roof.x2 = 2; roof.y2 = 4; roof.z2 = 2;
		plan.ops.add(roof);

		// Doorway facing south (+Z)
		BuildOp door = new BuildOp();
		door.type = "box"; door.block = "A";
		door.x1 = 0; door.y1 = 1; door.z1 = 2;
		door.x2 = 0; door.y2 = 2; door.z2 = 2;
		plan.ops.add(door);

		return plan;
	}

	private static String shortName(String id) {
		int idx = id.indexOf(':');
		return idx >= 0 ? id.substring(idx + 1) : id;
	}
}
