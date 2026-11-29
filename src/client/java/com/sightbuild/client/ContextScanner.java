package com.sightbuild.client;

import com.mojang.blaze3d.platform.NativeImage;
import com.sightbuild.core.BuildContext;
import com.sightbuild.core.Craftables;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;

public final class ContextScanner {
	private static final Set<String> NATURAL_SURFACE_BLOCKS = Set.of(
			"air", "cave_air", "void_air", "grass_block", "dirt", "coarse_dirt", "podzol",
			"sand", "red_sand", "gravel", "stone", "deepslate", "andesite", "diorite", "granite",
			"water", "lava", "snow", "snow_block", "ice", "packed_ice", "clay", "mud",
			"short_grass", "tall_grass", "fern", "dandelion", "poppy", "oak_leaves", "birch_leaves",
			"spruce_leaves", "jungle_leaves", "acacia_leaves", "dark_oak_leaves", "mangrove_leaves",
			"cherry_leaves", "pale_oak_leaves", "bedrock", "netherrack", "soul_sand", "end_stone"
	);

	private ContextScanner() {}

	public static CompletableFuture<BuildContext> capture(Minecraft client, int scanRadius, boolean includeScreenshot) {
		ClientLevel level = client.level;
		LocalPlayer player = client.player;
		if (level == null || player == null) {
			return CompletableFuture.failedFuture(new IllegalStateException("Player must be in a world."));
		}

		BlockPos anchor = resolveAnchor(player, level);
		int playerRelX = player.blockPosition().getX() - anchor.getX();
		int playerRelY = player.blockPosition().getY() - anchor.getY();
		int playerRelZ = player.blockPosition().getZ() - anchor.getZ();
		String facing = player.getDirection().getName().toUpperCase();
		String biome = level.getBiome(anchor).unwrapKey()
				.map(k -> k.identifier().toString())
				.orElse("minecraft:unknown");
		String dimension = level.dimension().identifier().toString();

		int size = scanRadius * 2 + 1;
		int[][] heightmap = new int[size][size];
		String[][] surfaceBlocks = new String[size][size];
		int[][] waterDepth = new int[size][size];
		List<String> notable = new ArrayList<>();

		for (int dx = -scanRadius; dx <= scanRadius; dx++) {
			for (int dz = -scanRadius; dz <= scanRadius; dz++) {
				int wx = anchor.getX() + dx;
				int wz = anchor.getZ() + dz;
				int surfaceY = level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, wx, wz) - 1;
				heightmap[dx + scanRadius][dz + scanRadius] = surfaceY - anchor.getY();

				BlockPos surfacePos = new BlockPos(wx, surfaceY, wz);
				BlockState surfaceState = level.getBlockState(surfacePos);
				String shortId = BuiltInRegistries.BLOCK.getKey(surfaceState.getBlock()).getPath();
				surfaceBlocks[dx + scanRadius][dz + scanRadius] = shortId;
				waterDepth[dx + scanRadius][dz + scanRadius] = measureWaterDepth(level, wx, surfaceY, wz);

				if (!NATURAL_SURFACE_BLOCKS.contains(shortId) && notable.size() < 25) {
					notable.add(shortId + " at (" + dx + "," + (surfaceY - anchor.getY()) + "," + dz + ")");
				}
			}
		}

		Map<String, Integer> inventoryBlocks = scanInventoryBlocks(player.getInventory());
		Map<String, Integer> craftable = Craftables.deriveSuggestions(inventoryBlocks);

		if (!includeScreenshot) {
			return CompletableFuture.completedFuture(new BuildContext(
					anchor.getX(), anchor.getY(), anchor.getZ(),
					playerRelX, playerRelY, playerRelZ,
					facing, biome, dimension, scanRadius,
					heightmap, surfaceBlocks, waterDepth, notable,
					inventoryBlocks, craftable, null
			));
		}

		CompletableFuture<BuildContext> future = new CompletableFuture<>();
		try {
			Screenshot.takeScreenshot(client.gameRenderer.mainRenderTarget(), 2, nativeImage -> {
				String base64 = encodePngAndClose(nativeImage);
				future.complete(new BuildContext(
						anchor.getX(), anchor.getY(), anchor.getZ(),
						playerRelX, playerRelY, playerRelZ,
						facing, biome, dimension, scanRadius,
						heightmap, surfaceBlocks, waterDepth, notable,
						inventoryBlocks, craftable, base64
				));
			});
		} catch (Exception e) {
			SightbuildClient.LOGGER.warn("Screenshot capture failed; continuing with terrain + inventory only", e);
			future.complete(new BuildContext(
					anchor.getX(), anchor.getY(), anchor.getZ(),
					playerRelX, playerRelY, playerRelZ,
					facing, biome, dimension, scanRadius,
					heightmap, surfaceBlocks, waterDepth, notable,
					inventoryBlocks, craftable, null
			));
		}
		return future;
	}

	private static final Set<String> WATER_COLUMN_BLOCKS = Set.of(
			"water", "kelp", "kelp_plant", "seagrass", "tall_seagrass", "bubble_column"
	);

	/** counts water (and underwater plant) blocks from the surface down, so piers can be sized to the riverbed. */
	private static int measureWaterDepth(ClientLevel level, int wx, int surfaceY, int wz) {
		int depth = 0;
		while (depth < 24) {
			BlockState state = level.getBlockState(new BlockPos(wx, surfaceY - depth, wz));
			String id = BuiltInRegistries.BLOCK.getKey(state.getBlock()).getPath();
			if (!WATER_COLUMN_BLOCKS.contains(id)) break;
			depth++;
		}
		return depth;
	}

	public static BlockPos resolveAnchor(LocalPlayer player, ClientLevel level) {
		HitResult hit = player.pick(48.0, 0.0f, false);
		if (hit instanceof BlockHitResult blockHit && hit.getType() == HitResult.Type.BLOCK) {
			return blockHit.getBlockPos().above();
		}
		Vec3 look = player.getLookAngle().scale(5.0);
		int tx = (int) Math.floor(player.getX() + look.x);
		int tz = (int) Math.floor(player.getZ() + look.z);
		int ty = level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, tx, tz);
		return new BlockPos(tx, ty, tz);
	}

	public static Map<String, Integer> scanInventoryBlocks(Inventory inventory) {
		Map<String, Integer> counts = new LinkedHashMap<>();
		int size = inventory.getContainerSize();
		for (int i = 0; i < size; i++) {
			ItemStack stack = inventory.getItem(i);
			if (stack.isEmpty()) continue;
			if (stack.getItem() instanceof BlockItem blockItem) {
				Block block = blockItem.getBlock();
				Identifier key = BuiltInRegistries.BLOCK.getKey(block);
				counts.merge(key.toString(), stack.getCount(), Integer::sum);
			}
		}
		return counts.entrySet().stream()
				.sorted((a, b) -> Integer.compare(b.getValue(), a.getValue()))
				.collect(LinkedHashMap::new, (m, e) -> m.put(e.getKey(), e.getValue()), Map::putAll);
	}

	private static String encodePngAndClose(NativeImage image) {
		Path temp = null;
		try (image) {
			temp = Files.createTempFile("sightbuild-view-", ".png");
			image.writeToFile(temp);
			byte[] bytes = Files.readAllBytes(temp);
			return Base64.getEncoder().encodeToString(bytes);
		} catch (Exception e) {
			SightbuildClient.LOGGER.warn("Failed to encode screenshot PNG", e);
			return null;
		} finally {
			if (temp != null) {
				try {
					Files.deleteIfExists(temp);
				} catch (Exception ignored) {
				}
			}
		}
	}
}
