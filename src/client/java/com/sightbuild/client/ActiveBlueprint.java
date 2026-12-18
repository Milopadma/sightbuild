package com.sightbuild.client;

import com.sightbuild.core.BuildPlan;
import com.sightbuild.core.GenerationUsage;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.commands.arguments.blocks.BlockStateParser;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;

import java.util.LinkedHashMap;
import java.util.Map;

public class ActiveBlueprint {
	public final String name;
	public final String summary;
	/** the model that designed this plan, blank for the offline demo. */
	public final String designedBy;
	public final GenerationUsage usage;
	public final String usageText;
	public final BlockPos anchor;
	public final Map<BlockPos, BlockState> blocks;
	public final Map<String, Integer> requiredBaseBlocks;

	private ActiveBlueprint(
			String name,
			String summary,
			String designedBy,
			GenerationUsage usage,
			BlockPos anchor,
			Map<BlockPos, BlockState> blocks,
			Map<String, Integer> requiredBaseBlocks
	) {
		this.name = name;
		this.summary = summary;
		this.designedBy = designedBy;
		this.usage = usage;
		this.usageText = usage == null ? "" : usage.describe();
		this.anchor = anchor;
		this.blocks = blocks;
		this.requiredBaseBlocks = requiredBaseBlocks;
	}

	public static ActiveBlueprint fromCompiled(BuildPlan.CompiledPlan compiled, BlockPos anchor, ClientLevel level,
			String designedBy, GenerationUsage usage) {
		Map<BlockPos, BlockState> resolved = new LinkedHashMap<>();
		Map<String, Integer> required = new LinkedHashMap<>();
		var blockLookup = level.holderLookup(Registries.BLOCK);

		for (Map.Entry<BuildPlan.RelPos, String> entry : compiled.blocks().entrySet()) {
			BuildPlan.RelPos rel = entry.getKey();
			BlockState state = parseBlockState(entry.getValue(), blockLookup);
			if (state == null || state.isAir()) continue;
			BlockPos worldPos = anchor.offset(rel.x(), rel.y(), rel.z());
			resolved.put(worldPos, state);
			String baseId = BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString();
			required.merge(baseId, 1, Integer::sum);
		}
		return new ActiveBlueprint(compiled.name(), compiled.summary(), designedBy, usage, anchor, resolved, required);
	}

	private static BlockState parseBlockState(
			String raw,
			net.minecraft.core.HolderLookup<Block> blockLookup
	) {
		try {
			return BlockStateParser.parseForBlock(blockLookup, raw, false).blockState();
		} catch (Exception ignored) {
			String baseId = BuildPlan.baseBlockId(raw);
			Identifier id = Identifier.tryParse(baseId);
			if (id == null) return null;
			Block block = BuiltInRegistries.BLOCK.getValue(id);
			if (block == Blocks.AIR && !baseId.equals("minecraft:air")) {
				return null;
			}
			return block.defaultBlockState();
		}
	}

	public record Progress(
			int placed,
			int wrong,
			int remaining,
			int total,
			Map<String, Integer> remainingByBlock
	) {}

	public Progress computeProgress(ClientLevel level) {
		return computeProgress(level, true);
	}

	public Progress computeSummary(ClientLevel level) {
		return computeProgress(level, false);
	}

	private Progress computeProgress(ClientLevel level, boolean includeRemainingByBlock) {
		int placed = 0;
		int wrong = 0;
		int remaining = 0;
		Map<String, Integer> remainingByBlock = includeRemainingByBlock ? new LinkedHashMap<>() : Map.of();

		for (Map.Entry<BlockPos, BlockState> entry : blocks.entrySet()) {
			BlockState actual = level.getBlockState(entry.getKey());
			BlockState expected = entry.getValue();
			if (actual.getBlock() == expected.getBlock()) {
				placed++;
			} else {
				remaining++;
				if (!actual.isAir() && !actual.canBeReplaced()) {
					wrong++;
				}
				if (includeRemainingByBlock) {
					String baseId = BuiltInRegistries.BLOCK.getKey(expected.getBlock()).toString();
					remainingByBlock.merge(baseId, 1, Integer::sum);
				}
			}
		}
		return new Progress(placed, wrong, remaining, blocks.size(), remainingByBlock);
	}
}
