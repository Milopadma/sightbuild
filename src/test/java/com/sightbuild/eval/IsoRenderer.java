package com.sightbuild.eval;

import com.sightbuild.core.BuildPlan.RelPos;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.Polygon;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * headless isometric voxel renderer: terrain, translucent water, existing structures and the compiled
 * build, viewed from the south-east. when a cutaway height is given a second panel hides everything above
 * it so the interior floor plan is visible.
 */
final class IsoRenderer {
	private static final int S = 17;
	private static final int PANEL_W = 780, PANEL_H = 720, HEADER = 80;
	private static final int R = 10;
	private static final int Y_FLOOR = -7;

	private IsoRenderer() {}

	private record Cell(double x0, double x1, double y0, double y1, double z0, double z1, Color c, float alpha, int order) {}

	static BufferedImage render(Terrain t, Map<RelPos, String> build, Integer cutY, String title, String subtitle) {
		int panels = cutY == null ? 1 : 2;
		BufferedImage img = new BufferedImage(PANEL_W * panels, PANEL_H + HEADER, BufferedImage.TYPE_INT_ARGB);
		Graphics2D g = img.createGraphics();
		g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
		g.setColor(new Color(0xF4F1EA));
		g.fillRect(0, 0, img.getWidth(), img.getHeight());
		g.setColor(new Color(0x222222));
		g.setFont(new Font(Font.SANS_SERIF, Font.BOLD, 16));
		g.drawString(title, 14, 24);
		g.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, 12));
		int split = subtitle.indexOf("   ");
		g.drawString(split > 0 ? subtitle.substring(0, split) : subtitle, 14, 44);
		if (split > 0) g.drawString(subtitle.substring(split).trim(), 14, 62);
		drawPanel(g, t, build, Integer.MAX_VALUE, 0, "full build");
		if (cutY != null) drawPanel(g, t, build, cutY, PANEL_W, "cutaway at y <= " + cutY);
		g.dispose();
		return img;
	}

	private static void drawPanel(Graphics2D g, Terrain t, Map<RelPos, String> build, int cutY, int offX, String label) {
		List<Cell> cells = new ArrayList<>();
		for (int x = -R; x <= R; x++) {
			for (int z = -R; z <= R; z++) {
				int top = t.groundTop(x, z);
				boolean water = t.isWater(x, z);
				Color ground = water ? new Color(0xC9B98A) : BlockInfo.color(t.blockAt(x, z) == null || t.blockAt(x, z).equals("water") ? "sand" : t.blockAt(x, z));
				if (!t.existing.isEmpty() && !water) ground = BlockInfo.color("grass_block");
				for (int y = Y_FLOOR; y <= top; y++) {
					if (build.containsKey(new RelPos(x, y, z))) continue;
					Color c = y == top ? ground : (ground.equals(BlockInfo.color("grass_block")) ? BlockInfo.color("dirt") : ground.darker());
					cells.add(new Cell(x, x + 1, y, y + 1, z, z + 1, c, 1f, 0));
				}
				if (water) {
					for (int y = top + 1; y <= t.naturalSurface(x, z); y++) {
						if (build.containsKey(new RelPos(x, y, z))) continue;
						cells.add(new Cell(x, x + 1, y, y + 1, z, z + 1, BlockInfo.color("water"), 0.42f, 2));
					}
				}
			}
		}
		for (Map.Entry<RelPos, String> e : t.existing.entrySet()) {
			RelPos p = e.getKey();
			if (p.y() > cutY || build.containsKey(p)) continue;
			cells.add(new Cell(p.x(), p.x() + 1, p.y(), p.y() + 1, p.z(), p.z() + 1, mute(BlockInfo.color(e.getValue())), 1f, 1));
		}
		for (Map.Entry<RelPos, String> e : build.entrySet()) {
			RelPos p = e.getKey();
			if (p.y() > cutY) continue;
			addBlock(cells, p, e.getValue());
		}
		// painter's order: far to near along x+y+z, then by y
		cells.sort((a, b) -> {
			double da = a.x0 + a.y0 + a.z0, db = b.x0 + b.y0 + b.z0;
			int c = Double.compare(Math.floor(da), Math.floor(db));
			if (c != 0) return c;
			c = Double.compare(a.y0, b.y0);
			return c != 0 ? c : Integer.compare(a.order, b.order);
		});
		int cx = offX + PANEL_W / 2, cy = HEADER + PANEL_H / 2 + 40;
		g.setClip(offX, HEADER, PANEL_W, PANEL_H);
		for (Cell c : cells) drawBox(g, c, cx, cy);
		g.setClip(null);
		g.setColor(new Color(0x555555));
		g.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, 11));
		g.drawString(label + "   (viewed from the south-east: N = up-right, W = up-left)", offX + 14, HEADER + PANEL_H - 10);
	}

	private static Color mute(Color c) {
		return new Color((c.getRed() + 200) / 2, (c.getGreen() + 190) / 2, (c.getBlue() + 200) / 2);
	}

	private static void addBlock(List<Cell> cells, RelPos p, String state) {
		Color c = BlockInfo.color(state);
		int x = p.x(), y = p.y(), z = p.z();
		float a = BlockInfo.isGlass(BlockInfo.name(state)) ? 0.6f : 1f;
		switch (BlockInfo.shape(state)) {
			case FULL -> cells.add(new Cell(x, x + 1, y, y + 1, z, z + 1, c, a, 3));
			case SLAB_BOTTOM -> cells.add(new Cell(x, x + 1, y, y + 0.5, z, z + 1, c, a, 3));
			case SLAB_TOP -> cells.add(new Cell(x, x + 1, y + 0.5, y + 1, z, z + 1, c, a, 3));
			case FLAT -> cells.add(new Cell(x, x + 1, y, y + 0.15, z, z + 1, c, a, 3));
			case THIN -> cells.add(new Cell(x + 0.36, x + 0.64, y, y + 1, z + 0.36, z + 0.64, c, a, 3));
			case POST -> cells.add(new Cell(x + 0.38, x + 0.62, y, y + 0.6, z + 0.38, z + 0.62, c, a, 3));
			case STAIRS -> {
				boolean upper = BlockInfo.prop(state, "half").equals("top");
				double by0 = upper ? y + 0.5 : y, by1 = upper ? y + 1 : y + 0.5;
				double hy0 = upper ? y : y + 0.5, hy1 = upper ? y + 0.5 : y + 1;
				cells.add(new Cell(x, x + 1, by0, by1, z, z + 1, c, a, 3));
				String f = BlockInfo.prop(state, "facing");
				Color c2 = c.darker();
				switch (f) {
					case "east" -> cells.add(new Cell(x + 0.5, x + 1, hy0, hy1, z, z + 1, c2, a, 4));
					case "west" -> cells.add(new Cell(x, x + 0.5, hy0, hy1, z, z + 1, c2, a, 4));
					case "south" -> cells.add(new Cell(x, x + 1, hy0, hy1, z + 0.5, z + 1, c2, a, 4));
					default -> cells.add(new Cell(x, x + 1, hy0, hy1, z, z + 0.5, c2, a, 4));
				}
			}
		}
	}

	private static int[] proj(double x, double y, double z, int cx, int cy) {
		return new int[]{(int) Math.round(cx + (x - z) * S), (int) Math.round(cy + (x + z) * S / 2.0 - y * S)};
	}

	private static void drawBox(Graphics2D g, Cell c, int cx, int cy) {
		// top face
		Polygon top = poly(cx, cy, new double[][]{{c.x0, c.y1, c.z0}, {c.x1, c.y1, c.z0}, {c.x1, c.y1, c.z1}, {c.x0, c.y1, c.z1}});
		// east (+x) face
		Polygon east = poly(cx, cy, new double[][]{{c.x1, c.y1, c.z0}, {c.x1, c.y1, c.z1}, {c.x1, c.y0, c.z1}, {c.x1, c.y0, c.z0}});
		// south (+z) face
		Polygon south = poly(cx, cy, new double[][]{{c.x0, c.y1, c.z1}, {c.x1, c.y1, c.z1}, {c.x1, c.y0, c.z1}, {c.x0, c.y0, c.z1}});
		fill(g, south, shade(c.c, 0.68), c.alpha);
		fill(g, east, shade(c.c, 0.84), c.alpha);
		fill(g, top, c.c, c.alpha);
		if (c.alpha >= 0.99f) {
			g.setStroke(new BasicStroke(0.6f));
			g.setColor(new Color(0, 0, 0, 40));
			g.drawPolygon(top);
			g.drawPolygon(east);
			g.drawPolygon(south);
		}
	}

	private static Polygon poly(int cx, int cy, double[][] pts) {
		Polygon p = new Polygon();
		for (double[] v : pts) {
			int[] s = proj(v[0], v[1], v[2], cx, cy);
			p.addPoint(s[0], s[1]);
		}
		return p;
	}

	private static void fill(Graphics2D g, Polygon p, Color c, float alpha) {
		g.setColor(new Color(c.getRed(), c.getGreen(), c.getBlue(), Math.round(alpha * 255)));
		g.fillPolygon(p);
	}

	private static Color shade(Color c, double f) {
		return new Color((int) (c.getRed() * f), (int) (c.getGreen() * f), (int) (c.getBlue() * f));
	}
}
