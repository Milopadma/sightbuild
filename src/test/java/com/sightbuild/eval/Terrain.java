package com.sightbuild.eval;

import com.sightbuild.core.BuildPlan.RelPos;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * ground-truth voxel terrain for a synthetic scenario. it knows things the model never sees
 * (riverbed depth, full voxels of existing structures), so the scorer can judge real in-game outcomes.
 * columns outside the scanned grid clamp to the nearest edge column.
 */
final class Terrain {
	final int radius;
	/** surface y per column, indexed [x + radius][z + radius], exactly as ContextScanner reports it. */
	final int[][] surface;
	final String[][] surfaceBlock;
	/** water blocks below and including the surface; 0 for dry land. hidden from the model. */
	final int[][] waterDepth;
	private final int[][] natural;
	/** voxels of pre-existing player structures (e.g. the neighbour's house). */
	final Map<RelPos, String> existing = new LinkedHashMap<>();

	Terrain(int radius) {
		this.radius = radius;
		int size = radius * 2 + 1;
		this.surface = new int[size][size];
		this.surfaceBlock = new String[size][size];
		this.waterDepth = new int[size][size];
		this.natural = new int[size][size];
	}

	private int gi(int v) {
		return Math.max(0, Math.min(radius * 2, v + radius));
	}

	int surfaceAt(int x, int z) {
		return surface[gi(x)][gi(z)];
	}

	String blockAt(int x, int z) {
		return surfaceBlock[gi(x)][gi(z)];
	}

	boolean isWater(int x, int z) {
		return waterDepth[gi(x)][gi(z)] > 0;
	}

	/** top natural solid block y (riverbed for water columns); existing structures are separate voxels. */
	int groundTop(int x, int z) {
		int n = natural[gi(x)][gi(z)];
		return isWater(x, z) ? n - waterDepth[gi(x)][gi(z)] : n;
	}

	/** natural water/land surface y, ignoring structures. */
	int naturalSurface(int x, int z) {
		return natural[gi(x)][gi(z)];
	}

	boolean solid(int x, int y, int z) {
		return y <= groundTop(x, z) || existing.containsKey(new RelPos(x, y, z));
	}

	boolean waterCell(int x, int y, int z) {
		return isWater(x, z) && y > groundTop(x, z) && y <= naturalSurface(x, z);
	}

	void set(int x, int z, int dy, String block, int depth) {
		natural[x + radius][z + radius] = dy;
		surface[x + radius][z + radius] = dy;
		surfaceBlock[x + radius][z + radius] = block;
		waterDepth[x + radius][z + radius] = depth;
	}

	/** adds a structure voxel and raises the reported heightmap like MOTION_BLOCKING_NO_LEAVES would. */
	void addExisting(int x, int y, int z, String block) {
		existing.put(new RelPos(x, y, z), block);
		if (Math.abs(x) <= radius && Math.abs(z) <= radius && y > surface[x + radius][z + radius]) {
			surface[x + radius][z + radius] = y;
			surfaceBlock[x + radius][z + radius] = BlockInfo.name(block);
		}
	}
}
