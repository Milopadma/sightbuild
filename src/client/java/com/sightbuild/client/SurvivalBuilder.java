package com.sightbuild.client;

import com.sightbuild.client.mixin.ClientLevelAccessor;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Places nearby blueprint blocks using regular survival inventory and interaction packets. */
final class SurvivalBuilder {
	private ActiveBlueprint blueprint;
	private ClientLevel level;
	private BlockPos pending;
	private int pendingSequence;
	private int acknowledgementTicks;
	private int cooldown;
	private boolean waitingForReach;
	private List<Map.Entry<BlockPos, BlockState>> ordered;

	boolean active() { return blueprint != null; }

	String start(Minecraft client, ActiveBlueprint plan) {
		if (active()) return "Already building. Use /sightbuild stop to pause.";
		if (!isSurvival(client)) return "Auto-build requires Survival mode.";
		if (plan == null) return "Generate a blueprint first.";
		String error = validate(client, plan);
		if (error != null) return error;
		blueprint = plan;
		level = client.level;
		ordered = plan.blocks.entrySet().stream()
				.sorted(Comparator.comparingInt((Map.Entry<BlockPos, BlockState> entry) -> entry.getKey().getY())
						.thenComparingInt(entry -> entry.getKey().getX()).thenComparingInt(entry -> entry.getKey().getZ()))
				.toList();
		cooldown = 0;
		waitingForReach = false;
		return "Survival building started. Move closer when needed. Use /sightbuild stop to pause.";
	}

	private static boolean isSurvival(Minecraft client) {
		return client.player != null && client.level != null && client.gameMode != null
				&& client.gameMode.getPlayerMode() == GameType.SURVIVAL && client.player.mayBuild();
	}

	static String validate(Minecraft client, ActiveBlueprint plan) {
		Map<String, Integer> remaining = new LinkedHashMap<>();
		for (var entry : plan.blocks.entrySet()) {
			var pos = entry.getKey();
			if (!client.level.isInWorldBounds(pos) || !client.level.hasChunkAt(pos)
					|| !client.level.getWorldBorder().isWithinBounds(pos)) {
				return "Part of the build is outside the loaded build area.";
			}
			BlockState expected = entry.getValue();
			BlockState actual = client.level.getBlockState(pos);
			if (actual.equals(expected)) continue;
			if (!actual.isAir()) return "Build site obstructed at " + pos.toShortString() + ". Clear it manually.";
			if (!SurvivalMaterials.supported(expected)) return "Auto-build cannot place " + expected.getBlock().getName().getString() + ".";
			String id = BuiltInRegistries.BLOCK.getKey(expected.getBlock()).toString();
			remaining.merge(id, 1, Integer::sum);
		}
		var missing = SurvivalMaterials.missing(remaining, SurvivalMaterials.inventory(client.player.getInventory()));
		return missing.isEmpty() ? null : "Not enough inventory blocks: " + missing;
	}

	void tick(Minecraft client) {
		if (!active()) return;
		if (client.level != level || !isSurvival(client) || !client.player.isAlive()) {
			stop();
			return;
		}
		if (pending != null) {
			if (++acknowledgementTicks > 100) pause(client, "Server did not confirm the placement.");
			return;
		}
		if (client.gui.screen() != null || client.player.containerMenu != client.player.inventoryMenu
				|| !client.player.containerMenu.getCarried().isEmpty() || client.player.isUsingItem()) return;
		if (cooldown-- > 0) return;
		String error = validate(client, blueprint);
		if (error != null) {
			pause(client, error);
			return;
		}
		LocalPlayer player = client.player;
		boolean remaining = false;
		for (var entry : ordered) {
			BlockPos pos = entry.getKey();
			BlockState expected = entry.getValue();
			if (level.getBlockState(pos).equals(expected)) continue;
			remaining = true;
			if (!player.isWithinBlockInteractionRange(pos, 0) || player.getBoundingBox().intersects(new AABB(pos))) continue;
			int slot = findSlot(player.getInventory(), expected.getBlock());
			if (slot == -1) continue;
			BlockHitResult hit = visiblePlacement(player, pos, expected, player.getInventory().getItem(slot));
			if (hit == null) continue;
			if (!select(client, slot, expected.getBlock())) {
				cooldown = 5;
				return;
			}
			var result = client.gameMode.useItemOn(player, InteractionHand.MAIN_HAND, hit);
			if (!result.consumesAction()) {
				pause(client, "Block placement was refused.");
				return;
			}
			pending = pos;
			pendingSequence = ((ClientLevelAccessor) level).sightbuild$getPredictionHandler().currentSequence();
			acknowledgementTicks = 0;
			waitingForReach = false;
			return;
		}
		if (!remaining) {
			stop();
			message(client, "Survival build complete.");
		} else {
			// A new command isn't needed: check again as the player moves to another side.
			if (!waitingForReach) message(client, "Move to a spot with a clear view of the remaining blocks.");
			waitingForReach = true;
			cooldown = 10;
		}
	}

	void acknowledged(Minecraft client, ClientLevel world, int sequence) {
		if (!active() || level != world || pending == null || sequence < pendingSequence) return;
		BlockPos pos = pending;
		pending = null;
		if (!world.getBlockState(pos).equals(blueprint.blocks.get(pos))) {
			pause(client, "Server declined the placement at " + pos.toShortString() + ".");
			return;
		}
		cooldown = 5;
	}

	private BlockHitResult visiblePlacement(LocalPlayer player, BlockPos pos, BlockState expected,
			net.minecraft.world.item.ItemStack stack) {
		Vec3 eye = player.getEyePosition();
		double reach = player.blockInteractionRange();
		if (!level.getEntities((Entity) null, new AABB(pos), entity -> entity.isAlive() && !entity.isSpectator()).isEmpty()) return null;
		for (Direction face : Direction.values()) {
			BlockPos support = pos.relative(face.getOpposite());
			if (!level.hasChunkAt(support)) continue;
			BlockState state = level.getBlockState(support);
			if (!SurvivalMaterials.safeSupport(state) || !state.isFaceSturdy(level, support, face)) continue;
			Vec3 point = Vec3.atCenterOf(support).relative(face, 0.499);
			if (eye.distanceToSqr(point) > reach * reach) continue;
			var hit = level.clip(new ClipContext(eye, point, ClipContext.Block.OUTLINE, ClipContext.Fluid.NONE, player));
			if (hit.getType() != HitResult.Type.BLOCK || !hit.getBlockPos().equals(support) || hit.getDirection() != face) continue;
			var placementContext = new BlockPlaceContext(player, InteractionHand.MAIN_HAND, stack, hit);
			if (!placementContext.getClickedPos().equals(pos)
					|| !expected.equals(expected.getBlock().getStateForPlacement(placementContext))) continue;
			return hit;
		}
		return null;
	}

	private static int findSlot(Inventory inventory, Block block) {
		int selected = inventory.getSelectedSlot();
		if (SurvivalMaterials.matches(inventory.getItem(selected), block)) return selected;
		for (int slot = 0; slot < Inventory.INVENTORY_SIZE; slot++) {
			if (SurvivalMaterials.matches(inventory.getItem(slot), block)) return slot;
		}
		return -1;
	}

	private static boolean select(Minecraft client, int slot, Block block) {
		var player = client.player;
		Inventory inventory = player.getInventory();
		if (Inventory.isHotbarSlot(slot)) {
			inventory.setSelectedSlot(slot);
			return SurvivalMaterials.matches(inventory.getSelectedItem(), block);
		}
		int hotbar = inventory.getSelectedSlot();
		int menuSlot = player.inventoryMenu.findSlot(inventory, slot).orElse(-1);
		if (menuSlot == -1) return false;
		client.gameMode.handleContainerInput(player.inventoryMenu.containerId, menuSlot, hotbar, ContainerInput.SWAP, player);
		return false; // Give the ordinary inventory swap time to synchronize before placing.
	}

	void stop() {
		blueprint = null;
		level = null;
		pending = null;
		ordered = null;
	}

	private void pause(Minecraft client, String reason) {
		stop();
		message(client, "Survival build paused. " + reason + " Use /sightbuild build to retry.");
	}

	private static void message(Minecraft client, String text) {
		if (client.player != null) client.player.sendSystemMessage(Component.literal("[Sightbuild] " + text));
	}
}
