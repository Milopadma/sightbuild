package com.sightbuild.client;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderContext;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderEvents;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.Identifier;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

public final class BlueprintRenderer {
	private static final Identifier HUD_ID = Identifier.fromNamespaceAndPath(SightbuildClient.MOD_ID, "hud");

	private BlueprintRenderer() {}

	public static void register() {
		LevelRenderEvents.COLLECT_SUBMITS.register(BlueprintRenderer::onCollectSubmits);
		HudElementRegistry.addLast(HUD_ID, BlueprintRenderer::renderHud);
	}

	private record GhostBlock(BlockPos pos, boolean wrong, boolean hasBlock) {}

	private static void onCollectSubmits(LevelRenderContext context) {
		ActiveBlueprint blueprint = SightbuildClient.getActiveBlueprint();
		if (blueprint == null) return;

		Minecraft client = Minecraft.getInstance();
		ClientLevel level = client.level;
		LocalPlayer player = client.player;
		if (level == null || player == null) return;

		Set<Block> ownedBlocks = new HashSet<>();
		Inventory inv = player.getInventory();
		for (int i = 0, size = inv.getContainerSize(); i < size; i++) {
			ItemStack stack = inv.getItem(i);
			if (!stack.isEmpty() && stack.getCount() > 0 && stack.getItem() instanceof BlockItem blockItem) {
				ownedBlocks.add(blockItem.getBlock());
			}
		}

		List<GhostBlock> ghosts = new ArrayList<>();
		for (Map.Entry<BlockPos, BlockState> entry : blueprint.blocks.entrySet()) {
			BlockPos pos = entry.getKey();
			BlockState expected = entry.getValue();
			BlockState actual = level.getBlockState(pos);
			if (actual.getBlock() == expected.getBlock()) {
				continue; // Already placed!
			}
			boolean wrong = !actual.isAir() && !actual.canBeReplaced();
			boolean hasBlock = ownedBlocks.contains(expected.getBlock());
			ghosts.add(new GhostBlock(pos, wrong, hasBlock));
		}
		if (ghosts.isEmpty()) return;

		Vec3 cam = context.levelState().cameraRenderState.pos;
		PoseStack poseStack = context.poseStack();

		poseStack.pushPose();
		poseStack.translate(-cam.x, -cam.y, -cam.z);

		// Translucent tinted ghost boxes
		context.submitNodeCollector().submitCustomGeometry(poseStack, RenderTypes.debugFilledBox(), (pose, consumer) -> {
			for (GhostBlock ghost : ghosts) {
				BlockPos pos = ghost.pos();
				float r, g, b, a;
				if (ghost.wrong()) {
					r = 1.0f; g = 0.25f; b = 0.25f; a = 0.32f;
				} else if (ghost.hasBlock()) {
					r = 0.18f; g = 0.85f; b = 1.0f; a = 0.24f;
				} else {
					r = 1.0f; g = 0.72f; b = 0.15f; a = 0.24f;
				}
				emitFilledBox(pose, consumer, pos.getX() + 0.02f, pos.getY() + 0.02f, pos.getZ() + 0.02f,
						pos.getX() + 0.98f, pos.getY() + 0.98f, pos.getZ() + 0.98f, r, g, b, a);
			}
		});

		// Crisp wireframe outlines
		context.submitNodeCollector().submitCustomGeometry(poseStack, RenderTypes.lines(), (pose, consumer) -> {
			for (GhostBlock ghost : ghosts) {
				BlockPos pos = ghost.pos();
				float r, g, b;
				if (ghost.wrong()) {
					r = 1.0f; g = 0.25f; b = 0.25f;
				} else if (ghost.hasBlock()) {
					r = 0.2f; g = 0.9f; b = 1.0f;
				} else {
					r = 1.0f; g = 0.75f; b = 0.15f;
				}
				emitWireBox(pose, consumer, pos.getX(), pos.getY(), pos.getZ(),
						pos.getX() + 1.0f, pos.getY() + 1.0f, pos.getZ() + 1.0f, r, g, b, 0.85f);
			}
		});

		poseStack.popPose();
	}

	private static void renderHud(GuiGraphicsExtractor gui, DeltaTracker delta) {
		Minecraft client = Minecraft.getInstance();
		if (client.level == null || client.player == null) return;

		Font font = client.font;
		SightbuildClient.GenerationStatus gen = SightbuildClient.getGenerationStatus();
		if (gen.active()) {
			renderGeneratingHud(gui, font, gen);
			return;
		}

		ActiveBlueprint blueprint = SightbuildClient.getActiveBlueprint();
		if (blueprint == null) return;

		ActiveBlueprint.Progress progress = blueprint.computeSummary(client.level);
		int pct = progress.total() == 0 ? 100 : (progress.placed() * 100) / progress.total();

		String targetHint = findLookedAtHint(client, blueprint);
		String stats = progress.placed() + " / " + progress.total() + " blocks (" + pct + "%)";
		if (progress.wrong() > 0) {
			stats += "  [" + progress.wrong() + " wrong]";
		}
		int contentWidth = Math.max(font.width(blueprint.name), font.width(stats));
		contentWidth = Math.max(contentWidth, font.width(blueprint.designedBy));
		contentWidth = Math.max(contentWidth, font.width(blueprint.usageText));
		if (targetHint != null) contentWidth = Math.max(contentWidth, font.width(targetHint));
		int x = 10, y = 10;
		int w = Math.min(gui.guiWidth() - 20, Math.max(240, contentWidth + 16));
		int textWidth = w - 16;
		int extra = (blueprint.designedBy.isBlank() ? 0 : 12) + (blueprint.usageText.isBlank() ? 0 : 12);
		int h = 38 + extra + (targetHint == null ? 0 : 12);

		gui.fill(x, y, x + w, y + h, 0xB010141C);
		gui.text(font, font.plainSubstrByWidth(blueprint.name, textWidth), x + 8, y + 6, 0xFFFFFFFF);
		int lineY = y + 18;
		if (!blueprint.designedBy.isBlank()) {
			gui.text(font, font.plainSubstrByWidth(blueprint.designedBy, textWidth), x + 8, lineY, 0xFF9FB3C8);
			lineY += 12;
		}
		if (!blueprint.usageText.isBlank()) {
			gui.text(font, font.plainSubstrByWidth(blueprint.usageText, textWidth), x + 8, lineY, 0xFFE6EDF3);
			lineY += 12;
		}
		gui.text(font, font.plainSubstrByWidth(stats, textWidth), x + 8, lineY, 0xFF66E0FF);

		// Progress bar
		int barX = x + 8, barY = y + 29 + extra, barW = textWidth, barH = 3;
		gui.fill(barX, barY, barX + barW, barY + barH, 0x60FFFFFF);
		int fillW = (barW * pct) / 100;
		gui.fill(barX, barY, barX + fillW, barY + barH, 0xFF33D6FF);

		if (targetHint != null) {
			gui.text(font, font.plainSubstrByWidth(targetHint, textWidth), x + 8, y + 36 + extra, 0xFFFFD166);
		}
	}

	private static void renderGeneratingHud(GuiGraphicsExtractor gui, Font font, SightbuildClient.GenerationStatus gen) {
		long elapsedMs = Math.max(0L, System.currentTimeMillis() - gen.startedAtMs());
		String elapsed = String.format("%.1fs", elapsedMs / 1000.0);
		String[] dots = {"", ".", "..", "..."};
		String anim = dots[(int) ((elapsedMs / 350L) % dots.length)];

		String header = "Sightbuild: " + gen.stage() + anim;
		String detail = gen.detail() != null && !gen.detail().isBlank() ? gen.detail() : "Working...";
		String footer = elapsed
				+ (gen.charsReceived() > 0 ? "  ·  " + gen.charsReceived() + " chars" : "")
				+ (gen.opsDetected() > 0 ? "  ·  " + gen.opsDetected() + " ops" : "");

		int contentW = Math.max(font.width(header), Math.max(font.width(detail), font.width(footer)));
		int x = 10, y = 10;
		int w = Math.max(220, Math.min(340, contentW + 18));
		int h = 48;

		gui.fill(x, y, x + w, y + h, 0xC810141C);
		gui.text(font, header, x + 8, y + 6, 0xFF66E0FF);
		gui.text(font, detail, x + 8, y + 18, 0xFFE6EDF3);
		gui.text(font, footer, x + 8, y + 30, 0xFF9FB3C8);

		// Animated indeterminate / progress bar at bottom
		int barX = x + 8, barY = y + 41, barW = w - 16, barH = 2;
		gui.fill(barX, barY, barX + barW, barY + barH, 0x40FFFFFF);
		if (gen.opsDetected() > 0) {
			int fillW = Math.min(barW, Math.max(16, (barW * Math.min(gen.opsDetected(), 30)) / 30));
			gui.fill(barX, barY, barX + fillW, barY + barH, 0xFF33D6FF);
		} else {
			int segW = Math.max(28, barW / 4);
			double phase = ((elapsedMs % 1400L) / 1400.0);
			int offset = (int) ((barW - segW) * (0.5 - 0.5 * Math.cos(phase * Math.PI * 2.0)));
			gui.fill(barX + offset, barY, barX + offset + segW, barY + barH, 0xFF33D6FF);
		}
	}

	private static String findLookedAtHint(Minecraft client, ActiveBlueprint blueprint) {
		HitResult hit = client.hitResult;
		if (hit instanceof BlockHitResult blockHit && hit.getType() == HitResult.Type.BLOCK) {
			BlockPos adjacent = blockHit.getBlockPos().relative(blockHit.getDirection());
			BlockState expected = blueprint.blocks.get(adjacent);
			if (expected == null) {
				expected = blueprint.blocks.get(blockHit.getBlockPos());
			}
			if (expected != null) {
				return "Place: " + expected.getBlock().getName().getString();
			}
		}
		return null;
	}

	private static void emitFilledBox(
			PoseStack.Pose pose, VertexConsumer vc,
			float x1, float y1, float z1, float x2, float y2, float z2,
			float r, float g, float b, float a
	) {
		// Down (-Y)
		quad(pose, vc, x1, y1, z1, x2, y1, z1, x2, y1, z2, x1, y1, z2, r, g, b, a);
		// Up (+Y)
		quad(pose, vc, x1, y2, z2, x2, y2, z2, x2, y2, z1, x1, y2, z1, r, g, b, a);
		// North (-Z)
		quad(pose, vc, x2, y1, z1, x1, y1, z1, x1, y2, z1, x2, y2, z1, r, g, b, a);
		// South (+Z)
		quad(pose, vc, x1, y1, z2, x2, y1, z2, x2, y2, z2, x1, y2, z2, r, g, b, a);
		// West (-X)
		quad(pose, vc, x1, y1, z1, x1, y1, z2, x1, y2, z2, x1, y2, z1, r, g, b, a);
		// East (+X)
		quad(pose, vc, x2, y1, z2, x2, y1, z1, x2, y2, z1, x2, y2, z2, r, g, b, a);
	}

	private static void quad(
			PoseStack.Pose pose, VertexConsumer vc,
			float x1, float y1, float z1, float x2, float y2, float z2,
			float x3, float y3, float z3, float x4, float y4, float z4,
			float r, float g, float b, float a
	) {
		vc.addVertex(pose, x1, y1, z1).setColor(r, g, b, a);
		vc.addVertex(pose, x2, y2, z2).setColor(r, g, b, a);
		vc.addVertex(pose, x3, y3, z3).setColor(r, g, b, a);
		vc.addVertex(pose, x4, y4, z4).setColor(r, g, b, a);
	}

	private static void emitWireBox(
			PoseStack.Pose pose, VertexConsumer vc,
			float x1, float y1, float z1, float x2, float y2, float z2,
			float r, float g, float b, float a
	) {
		// Bottom ring
		line(pose, vc, x1, y1, z1, x2, y1, z1, r, g, b, a);
		line(pose, vc, x2, y1, z1, x2, y1, z2, r, g, b, a);
		line(pose, vc, x2, y1, z2, x1, y1, z2, r, g, b, a);
		line(pose, vc, x1, y1, z2, x1, y1, z1, r, g, b, a);
		// Top ring
		line(pose, vc, x1, y2, z1, x2, y2, z1, r, g, b, a);
		line(pose, vc, x2, y2, z1, x2, y2, z2, r, g, b, a);
		line(pose, vc, x2, y2, z2, x1, y2, z2, r, g, b, a);
		line(pose, vc, x1, y2, z2, x1, y2, z1, r, g, b, a);
		// Vertical pillars
		line(pose, vc, x1, y1, z1, x1, y2, z1, r, g, b, a);
		line(pose, vc, x2, y1, z1, x2, y2, z1, r, g, b, a);
		line(pose, vc, x2, y1, z2, x2, y2, z2, r, g, b, a);
		line(pose, vc, x1, y1, z2, x1, y2, z2, r, g, b, a);
	}

	private static void line(
			PoseStack.Pose pose, VertexConsumer vc,
			float x1, float y1, float z1, float x2, float y2, float z2,
			float r, float g, float b, float a
	) {
		float nx = x2 - x1;
		float ny = y2 - y1;
		float nz = z2 - z1;
		float len = (float) Math.sqrt(nx * nx + ny * ny + nz * nz);
		if (len > 0) {
			nx /= len; ny /= len; nz /= len;
		}
		vc.addVertex(pose, x1, y1, z1).setColor(r, g, b, a).setNormal(pose, nx, ny, nz).setLineWidth(2.0f);
		vc.addVertex(pose, x2, y2, z2).setColor(r, g, b, a).setNormal(pose, nx, ny, nz).setLineWidth(2.0f);
	}
}
