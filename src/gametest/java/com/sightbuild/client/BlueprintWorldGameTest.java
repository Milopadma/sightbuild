package com.sightbuild.client;

import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.minecraft.client.gui.screens.worldselection.WorldCreationUiState;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;

@SuppressWarnings("UnstableApiUsage")
public final class BlueprintWorldGameTest implements FabricClientGameTest {
	@Override
	public void runTest(ClientGameTestContext context) {
		ActiveBlueprint firstPlan;
		try (var first = context.worldBuilder().adjustSettings(settings ->
				settings.setGameMode(WorldCreationUiState.SelectedGameMode.CREATIVE)).create()) {
			first.getConnection().waitForChunksRender();
			context.runOnClient(client -> {
				client.player.setXRot(30);
				client.player.connection.sendCommand("sightbuild demo");
			});
			context.waitFor(client -> SightbuildClient.getActiveBlueprint() != null, 200);
			firstPlan = context.computeOnClient(client -> SightbuildClient.getActiveBlueprint());
			if (firstPlan.blocks.isEmpty()) throw new AssertionError("The first world did not produce a blueprint");
		}

		try (var second = context.worldBuilder().adjustSettings(settings ->
				settings.setGameMode(WorldCreationUiState.SelectedGameMode.CREATIVE)).create()) {
			second.getConnection().waitForChunksRender();
			boolean retained = context.computeOnClient(client -> SightbuildClient.getActiveBlueprint() != null);
			var target = firstPlan.blocks.entrySet().iterator().next();
			second.getServer().runOnServer(server -> second.getConnection().getServerLevel().setBlock(
					target.getKey(), Blocks.GOLD_BLOCK.defaultBlockState(), Block.UPDATE_ALL));
			context.waitFor(client -> client.level.getBlockState(target.getKey()).is(Blocks.GOLD_BLOCK), 200);
			context.runOnClient(client -> client.player.connection.sendCommand("sightbuild build"));
			context.waitTicks(25);
			boolean preserved = second.getServer().computeOnServer(server ->
					second.getConnection().getServerLevel().getBlockState(target.getKey()).is(Blocks.GOLD_BLOCK));
			System.out.println("World regression: retained=" + retained + ", goldBlockPreserved=" + preserved);
			if (retained || !preserved) throw new AssertionError("A blueprint from another world was still usable");
		}
	}
}
