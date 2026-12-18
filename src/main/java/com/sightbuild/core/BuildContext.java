package com.sightbuild.core;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public record BuildContext(
		int anchorX,
		int anchorY,
		int anchorZ,
		int playerRelX,
		int playerRelY,
		int playerRelZ,
		String facing,
		String biome,
		String dimension,
		int scanRadius,
		int[][] relativeHeightmap,
		String[][] surfaceBlocks,
		int[][] waterDepth,
		List<String> nearbyNotableBlocks,
		Map<String, Integer> inventoryBlocks,
		Map<String, Integer> craftableSuggestions,
		String screenshotBase64Png
) {
	public int gridSize() {
		return scanRadius * 2 + 1;
	}

	public BuildContext withOwnedBuildingBlocks(Map<String, Integer> ownedBlocks) {
		return new BuildContext(anchorX, anchorY, anchorZ, playerRelX, playerRelY, playerRelZ,
				facing, biome, dimension, scanRadius, relativeHeightmap, surfaceBlocks, waterDepth,
				nearbyNotableBlocks, Map.copyOf(ownedBlocks), Map.of(), screenshotBase64Png);
	}

	public int surfaceOffsetAt(int relX, int relZ) {
		int gx = relX + scanRadius;
		int gz = relZ + scanRadius;
		if (gx < 0 || gz < 0 || gx >= relativeHeightmap.length || gz >= relativeHeightmap[0].length) {
			return 0;
		}
		return relativeHeightmap[gx][gz];
	}

	public String toPromptText(String userPrompt, int maxBlocks) {
		StringBuilder sb = new StringBuilder();
		sb.append("USER BUILD REQUEST: ").append(userPrompt).append("\n\n");
		sb.append("ANCHOR & ORIENTATION:\n");
		sb.append("- Anchor world position (origin 0,0,0 for your build): (")
				.append(anchorX).append(", ").append(anchorY).append(", ").append(anchorZ).append(")\n");
		sb.append("- Player is standing at relative position: (")
				.append(playerRelX).append(", ").append(playerRelY).append(", ").append(playerRelZ)
				.append(") facing ").append(facing)
				.append(" (+X=East, -X=West, +Z=South, -Z=North, +Y=Up)\n");
		sb.append("- Biome: ").append(biome).append(" | Dimension: ").append(dimension).append("\n");
		sb.append("- Max total blocks allowed: ").append(maxBlocks).append("\n\n");

		int size = gridSize();
		sb.append("2D TOP-DOWN TERRAIN & WATER MAP (NORTH=-Z at top, SOUTH=+Z at bottom, WEST=-X left, EAST=+X right):\n");
		sb.append("Legend: '@' = anchor (0,0), '~' = water, '.' = flat land (dy -1..+1), '^' = high ground (dy >= +2), 'v' = pit (dy <= -2)\n");
		int waterTiles = 0;
		int minWaterX = Integer.MAX_VALUE, maxWaterX = Integer.MIN_VALUE;
		int minWaterZ = Integer.MAX_VALUE, maxWaterZ = Integer.MIN_VALUE;
		for (int gz = 0; gz < size; gz++) {
			int relZ = gz - scanRadius;
			sb.append(String.format("z=%+3d | ", relZ));
			for (int gx = 0; gx < size; gx++) {
				int relX = gx - scanRadius;
				String b = surfaceBlocks[gx][gz];
				int dy = relativeHeightmap[gx][gz];
				boolean isWater = "water".equals(b);
				if (isWater) {
					waterTiles++;
					minWaterX = Math.min(minWaterX, relX);
					maxWaterX = Math.max(maxWaterX, relX);
					minWaterZ = Math.min(minWaterZ, relZ);
					maxWaterZ = Math.max(maxWaterZ, relZ);
				}
				char c;
				if (relX == 0 && relZ == 0) {
					c = '@';
				} else if (isWater) {
					c = '~';
				} else if (dy >= 2) {
					c = '^';
				} else if (dy <= -2) {
					c = 'v';
				} else {
					c = '.';
				}
				sb.append(c).append(' ');
			}
			sb.append('\n');
		}

		if (waterTiles > 0) {
			int spanX = maxWaterX - minWaterX + 1;
			int spanZ = maxWaterZ - minWaterZ + 1;
			String orientation = spanX > spanZ + 2
					? "water channel runs mostly EAST-WEST (so a bridge should cross NORTH-SOUTH along Z!)"
					: (spanZ > spanX + 2
					? "water channel runs mostly NORTH-SOUTH (so a bridge should cross EAST-WEST along X!)"
					: "water forms a wide bay/shoreline; inspect the '~' vs '.' map above to find the shortest shore-to-shore crossing");
			sb.append("WATER ANALYSIS: ").append(waterTiles).append("/").append(size * size)
					.append(" tiles are water (x=").append(minWaterX).append("..").append(maxWaterX)
					.append(", z=").append(minWaterZ).append("..").append(maxWaterZ).append(") -> ")
					.append(orientation).append("\n");
			appendWaterDepth(sb, size);
		}

		sb.append("\nLOCAL TERRAIN HEIGHTMAP (surface Y relative to anchor Y=0; rows=Z from -")
				.append(scanRadius).append(" to +").append(scanRadius)
				.append(", cols=X from -").append(scanRadius).append(" to +").append(scanRadius).append("):\n");
		for (int gz = 0; gz < size; gz++) {
			for (int gx = 0; gx < size; gx++) {
				int dy = relativeHeightmap[gx][gz];
				sb.append(String.format("%+3d", dy));
				if (gx + 1 < size) sb.append(' ');
			}
			sb.append('\n');
		}

		sb.append("\nSURFACE BLOCK SUMMARY (dominant blocks in scanned area):\n");
		Map<String, Integer> surfaceCounts = new LinkedHashMap<>();
		for (int gx = 0; gx < size; gx++) {
			for (int gz = 0; gz < size; gz++) {
				String b = surfaceBlocks[gx][gz];
				if (b != null) {
					surfaceCounts.merge(b, 1, Integer::sum);
				}
			}
		}
		surfaceCounts.entrySet().stream()
				.sorted((a, b) -> Integer.compare(b.getValue(), a.getValue()))
				.limit(10)
				.forEach(e -> sb.append("- ").append(e.getKey()).append(": ").append(e.getValue()).append(" tiles\n"));

		if (!nearbyNotableBlocks.isEmpty()) {
			sb.append("\nNEARBY EXISTING STRUCTURES / NOTABLE BLOCKS (relative x,y,z):\n");
			nearbyNotableBlocks.stream().limit(25).forEach(s -> sb.append("- ").append(s).append('\n'));
		}

		sb.append("\nPLAYER SURVIVAL INVENTORY (exact placeable blocks & counts):\n");
		if (inventoryBlocks.isEmpty()) {
			sb.append("- (no building blocks in inventory; design a tasteful survival build using local biome blocks or blocks requested by the user)\n");
		} else {
			inventoryBlocks.forEach((id, count) ->
					sb.append("- ").append(id).append(": ").append(count).append('\n'));
		}

		if (!craftableSuggestions.isEmpty()) {
			sb.append("\nEASILY CRAFTABLE FROM INVENTORY (optional accents if needed; counts are upper bounds):\n");
			craftableSuggestions.forEach((id, count) ->
					sb.append("- ").append(id).append(": up to ").append(count).append('\n'));
		}

		return sb.toString();
	}

	/** summarises hidden water depth so piers and stilts can be sized to reach the riverbed. */
	private void appendWaterDepth(StringBuilder sb, int size) {
		if (waterDepth == null) return;
		int minDepth = Integer.MAX_VALUE, maxDepth = Integer.MIN_VALUE;
		int minBed = Integer.MAX_VALUE, maxBed = Integer.MIN_VALUE;
		for (int gx = 0; gx < size; gx++) {
			for (int gz = 0; gz < size; gz++) {
				int d = waterDepth[gx][gz];
				if (d <= 0) continue;
				int bed = relativeHeightmap[gx][gz] - d;
				minDepth = Math.min(minDepth, d);
				maxDepth = Math.max(maxDepth, d);
				minBed = Math.min(minBed, bed);
				maxBed = Math.max(maxBed, bed);
			}
		}
		if (minDepth == Integer.MAX_VALUE) return;
		sb.append("WATER DEPTH: ").append(minDepth).append(minDepth == maxDepth ? "" : "-" + maxDepth)
				.append(" blocks deep; the riverbed's top solid block is at y=").append(minBed)
				.append(minBed == maxBed ? "" : ".." + maxBed)
				.append(". Piers and stilts in water must reach down to y=").append(minBed + 1)
				.append(" (or lower, into the bed) so they stand on the riverbed instead of hanging in the water.\n");
	}
}
