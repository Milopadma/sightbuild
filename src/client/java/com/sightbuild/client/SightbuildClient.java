package com.sightbuild.client;

import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.sightbuild.core.BuildContext;
import com.sightbuild.core.BuildPlan;
import com.sightbuild.core.BuildModels;
import com.sightbuild.core.SightbuildConfig;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.command.v2.ClientCommands;
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.server.IntegratedServer;
import net.minecraft.commands.arguments.blocks.BlockStateParser;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.lang.ref.WeakReference;
import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.CompletionException;
import java.util.concurrent.atomic.AtomicBoolean;

public class SightbuildClient implements ClientModInitializer {
	public static final String MOD_ID = "sightbuild";
	public static final Logger LOGGER = LoggerFactory.getLogger(MOD_ID);

	private static Path configPath;
	private static SightbuildConfig config;
	private static volatile ActiveBlueprint activeBlueprint;
	private static final AtomicBoolean generating = new AtomicBoolean(false);
	private static volatile GenerationStatus generationStatus = GenerationStatus.idle();

	public record GenerationStatus(
			boolean active,
			long startedAtMs,
			String stage,
			String detail,
			int charsReceived,
			int opsDetected
	) {
		public static GenerationStatus idle() {
			return new GenerationStatus(false, 0L, "", "", 0, 0);
		}
	}

	public static ActiveBlueprint getActiveBlueprint() {
		return activeBlueprint;
	}

	public static boolean isGenerating() {
		return generating.get();
	}

	public static GenerationStatus getGenerationStatus() {
		return generationStatus;
	}

	@Override
	public void onInitializeClient() {
		configPath = FabricLoader.getInstance().getConfigDir().resolve("sightbuild.json");
		config = SightbuildConfig.load(configPath);
		BlueprintRenderer.register();
		registerCommands();
		LOGGER.info("Sightbuild initialized (model={}, effort={}, vision={}).", config.model, config.effortLevel(), config.includeScreenshot);
	}

	private void registerCommands() {
		ClientCommandRegistrationCallback.EVENT.register((dispatcher, registryAccess) -> {
			dispatcher.register(ClientCommands.literal("sightbuild")
					.then(ClientCommands.literal("clear").executes(ctx -> {
						activeBlueprint = null;
						sendInfo(ctx.getSource(), "Cleared active Sightbuild blueprint.");
						return 1;
					}))
					.then(ClientCommands.literal("status").executes(ctx -> {
						showStatus(ctx.getSource());
						return 1;
					}))
					.then(ClientCommands.literal("inspect").executes(ctx -> {
						inspectContext(ctx.getSource());
						return 1;
					}))
					.then(ClientCommands.literal("demo").executes(ctx -> {
						loadDemoBlueprint(ctx.getSource());
						return 1;
					}))
					.then(ClientCommands.literal("build").executes(ctx -> {
						instantBuildCreative(ctx.getSource());
						return 1;
					}))
					.then(ClientCommands.literal("apikey")
							.then(ClientCommands.argument("key", StringArgumentType.greedyString()).executes(ctx -> {
								config.apiKey = StringArgumentType.getString(ctx, "key").trim();
								config.save(configPath);
								sendInfo(ctx.getSource(), "Saved Anthropic API key to config/sightbuild.json.");
								return 1;
							})))
					.then(ClientCommands.literal("geminikey")
							.then(ClientCommands.argument("key", StringArgumentType.greedyString()).executes(ctx -> {
								config.geminiApiKey = StringArgumentType.getString(ctx, "key").trim();
								config.save(configPath);
								sendInfo(ctx.getSource(), "Saved Gemini API key to config/sightbuild.json. Switch to it with /sightbuild model gemini.");
								return 1;
							})))
					.then(ClientCommands.literal("model")
							.executes(ctx -> {
								sendInfo(ctx.getSource(), "Using " + BuildModels.displayName(config.model) + " (" + config.model
										+ "). Switch with /sightbuild model <" + String.join("|", BuildModels.ALIAS_ORDER) + "|model-id>.");
								return 1;
							})
							.then(ClientCommands.argument("model", StringArgumentType.greedyString())
									.suggests((ctx, builder) -> {
										BuildModels.ALIAS_ORDER.forEach(builder::suggest);
										return builder.buildFuture();
									})
									.executes(ctx -> {
										setModel(ctx.getSource(), StringArgumentType.getString(ctx, "model"));
										return 1;
									})))
					.then(ClientCommands.literal("effort")
							.executes(ctx -> {
								String current = config.effortLevel().isEmpty() ? "the model's default" : config.effortLevel();
								sendInfo(ctx.getSource(), "Effort is " + current + ". Set it with /sightbuild effort <"
										+ String.join("|", BuildModels.EFFORT_LEVELS) + ">.");
								return 1;
							})
							.then(ClientCommands.argument("level", StringArgumentType.word())
									.suggests((ctx, builder) -> {
										BuildModels.EFFORT_LEVELS.forEach(builder::suggest);
										return builder.buildFuture();
									})
									.executes(ctx -> {
										setEffort(ctx.getSource(), StringArgumentType.getString(ctx, "level"));
										return 1;
									})))
					.then(ClientCommands.literal("maxblocks")
							.then(ClientCommands.argument("count", IntegerArgumentType.integer(16, 4096)).executes(ctx -> {
								config.maxBlocks = IntegerArgumentType.getInteger(ctx, "count");
								config.save(configPath);
								sendInfo(ctx.getSource(), "Max blocks set to " + config.maxBlocks);
								return 1;
							})))
					.then(ClientCommands.literal("vision")
							.then(ClientCommands.literal("on").executes(ctx -> {
								config.includeScreenshot = true;
								config.save(configPath);
								sendInfo(ctx.getSource(), "Vision screenshot context enabled.");
								return 1;
							}))
							.then(ClientCommands.literal("off").executes(ctx -> {
								config.includeScreenshot = false;
								config.save(configPath);
								sendInfo(ctx.getSource(), "Vision screenshot context disabled (terrain + inventory only).");
								return 1;
							})))
					.then(ClientCommands.argument("prompt", StringArgumentType.greedyString()).executes(ctx -> {
						String prompt = StringArgumentType.getString(ctx, "prompt");
						generateFromSight(ctx.getSource(), prompt);
						return 1;
					}))
			);
		});
	}

	private static void generateFromSight(FabricClientCommandSource source, String prompt) {
		if (!generating.compareAndSet(false, true)) {
			sendError(source, "Already generating a blueprint. Please wait...");
			return;
		}
		String modelLabel = BuildModels.displayName(config.model);
		if (config.resolveKeyForModel().isEmpty()) {
			generating.set(false);
			sendError(source, "No API key set for " + modelLabel + ". Run " + keyCommand(config.model) + " (or try /sightbuild demo).");
			return;
		}

		Minecraft client = source.getClient();
		WeakReference<ClientLevel> originLevel = new WeakReference<>(client.level);
		long startedAt = System.currentTimeMillis();
		generationStatus = new GenerationStatus(true, startedAt,
				"Scanning surroundings",
				config.includeScreenshot ? "Terrain, inventory + view screenshot..." : "Terrain & inventory...",
				0, 0);
		sendInfo(source, "Scanning terrain, sight, and inventory for " + modelLabel + ": \"" + prompt + "\"...");

		ContextScanner.capture(client, config.scanRadius, config.includeScreenshot)
				.thenCompose(buildCtx -> {
					generationStatus = new GenerationStatus(true, startedAt,
							"Contacting " + modelLabel, config.model, 0, 0);
					return BuildModels.clientFor(config.model).generate(config, buildCtx, prompt, (stage, detail, chars, ops, name) -> {
						generationStatus = new GenerationStatus(true, startedAt, stage, detail, chars, ops);
					}).thenApply(plan -> new GenerationResult(buildCtx, plan));
				})
				.whenComplete((result, error) -> client.execute(() -> {
					generating.set(false);
					generationStatus = GenerationStatus.idle();
					if (error != null) {
						Throwable cause = error;
						while (cause.getCause() != null && cause instanceof CompletionException) {
							cause = cause.getCause();
						}
						LOGGER.error("Sightbuild generation failed", cause);
						if (client.level != null && client.player != null) {
							sendError(source, "Generation failed: " + cause.getMessage());
						}
						return;
					}
					if (client.level == null || client.player == null || client.level != originLevel.get()) {
						return;
					}
					applyPlan(source, result.context(), result.plan(), modelLabel);
				}));
	}

	private static void loadDemoBlueprint(FabricClientCommandSource source) {
		Minecraft client = source.getClient();
		WeakReference<ClientLevel> originLevel = new WeakReference<>(client.level);
		ContextScanner.capture(client, config.scanRadius, false).whenComplete((buildCtx, error) -> client.execute(() -> {
			if (client.level == null || client.player == null || client.level != originLevel.get()) {
				return;
			}
			if (error != null) {
				sendError(source, "Failed to scan context: " + error.getMessage());
				return;
			}
			BuildPlan demo = BuildPlan.createDemoHut(buildCtx);
			applyPlan(source, buildCtx, demo, "");
		}));
	}

	/**
	 * loads a compiled plan as the active hologram and prints its material audit.
	 *
	 * @param designedBy the model's display name, shown in chat and the hud so recordings label themselves; blank for the demo
	 */
	private static void applyPlan(FabricClientCommandSource source, BuildContext ctx, BuildPlan plan, String designedBy) {
		BuildPlan.CompiledPlan compiled = plan.compile(config.maxBlocks, Math.max(10, config.scanRadius + 3));
		BlockPos anchor = new BlockPos(ctx.anchorX(), ctx.anchorY(), ctx.anchorZ());
		ActiveBlueprint bp = ActiveBlueprint.fromCompiled(compiled, anchor, source.getLevel(), designedBy);
		activeBlueprint = bp;

		String byline = designedBy.isBlank() ? "Loaded blueprint: " : designedBy + " designed: ";
		sendInfo(source, byline + bp.name + " (" + bp.blocks.size() + " blocks)");
		if (!bp.summary.isBlank()) {
			source.sendFeedback(Component.literal("  " + bp.summary).withStyle(ChatFormatting.GRAY));
		}

		BuildPlan.MaterialAudit audit = compiled.audit(ctx.inventoryBlocks());
		if (audit.isFullyAffordable()) {
			source.sendFeedback(Component.literal("  All materials are already in your inventory!")
					.withStyle(ChatFormatting.GREEN));
		} else {
			source.sendFeedback(Component.literal("  Missing / to craft:").withStyle(ChatFormatting.GOLD));
			audit.missing().entrySet().stream().limit(8).forEach(e ->
					source.sendFeedback(Component.literal("   - " + e.getKey() + " x" + e.getValue())
							.withStyle(ChatFormatting.YELLOW)));
		}
		source.sendFeedback(Component.literal("  Cyan = in inventory | Amber = need to gather/craft | Red = wrong block")
				.withStyle(ChatFormatting.DARK_AQUA));
		if (source.getPlayer().isCreative()) {
			source.sendFeedback(Component.literal("  Creative mode: run /sightbuild build to place it instantly.")
					.withStyle(ChatFormatting.LIGHT_PURPLE));
		}
	}

	private static void instantBuildCreative(FabricClientCommandSource source) {
		ActiveBlueprint bp = activeBlueprint;
		if (bp == null) {
			sendError(source, "No active blueprint. Run /sightbuild <prompt> or /sightbuild demo first.");
			return;
		}
		if (!source.getPlayer().isCreative()) {
			sendError(source, "Instant build is only available in Creative mode.");
			return;
		}

		Minecraft client = source.getClient();
		IntegratedServer server = client.getSingleplayerServer();
		if (server != null) {
			WeakReference<ClientLevel> originLevel = new WeakReference<>(client.level);
			var dimension = source.getLevel().dimension();
			Map<BlockPos, BlockState> snapshot = Map.copyOf(bp.blocks);
			String name = bp.name;
			server.execute(() -> {
				ServerLevel serverLevel = server.getLevel(dimension);
				if (serverLevel == null) return;
				int placed = 0;
				for (Map.Entry<BlockPos, BlockState> entry : snapshot.entrySet()) {
					BlockPos pos = entry.getKey();
					BlockState expected = entry.getValue();
					if (!serverLevel.getBlockState(pos).equals(expected)) {
						serverLevel.setBlock(pos, expected, Block.UPDATE_ALL);
						placed++;
					}
				}
				int finalPlaced = placed;
				client.execute(() -> {
					if (client.level != null && client.player != null && client.level == originLevel.get()) {
						sendInfo(source, "Instantly built " + finalPlaced + " blocks for \"" + name + "\"!");
					}
				});
			});
			return;
		}

		// Multiplayer fallback: send /setblock commands (requires OP permissions on the server)
		int sent = 0;
		for (Map.Entry<BlockPos, BlockState> entry : bp.blocks.entrySet()) {
			BlockPos pos = entry.getKey();
			BlockState expected = entry.getValue();
			if (!source.getLevel().getBlockState(pos).equals(expected)) {
				String cmd = "setblock " + pos.getX() + " " + pos.getY() + " " + pos.getZ() + " "
						+ BlockStateParser.serialize(expected);
				source.getPlayer().connection.sendCommand(cmd);
				sent++;
			}
		}
		sendInfo(source, "Sent " + sent + " /setblock commands for \"" + bp.name + "\" (requires OP on multiplayer).");
	}

	private static void inspectContext(FabricClientCommandSource source) {
		Minecraft client = source.getClient();
		WeakReference<ClientLevel> originLevel = new WeakReference<>(client.level);
		ContextScanner.capture(client, config.scanRadius, false).whenComplete((ctx, error) -> client.execute(() -> {
			if (client.level == null || client.player == null || client.level != originLevel.get()) {
				return;
			}
			if (error != null) {
				sendError(source, "Inspect failed: " + error.getMessage());
				return;
			}
			sendInfo(source, "Anchor: (" + ctx.anchorX() + ", " + ctx.anchorY() + ", " + ctx.anchorZ()
					+ ") | Facing: " + ctx.facing() + " | Biome: " + ctx.biome());
			sendInfo(source, "Inventory building blocks (" + ctx.inventoryBlocks().size() + " types):");
			ctx.inventoryBlocks().entrySet().stream().limit(8).forEach(e ->
					source.sendFeedback(Component.literal("  - " + e.getKey() + ": " + e.getValue())
							.withStyle(ChatFormatting.GRAY)));
			if (!ctx.nearbyNotableBlocks().isEmpty()) {
				sendInfo(source, "Detected " + ctx.nearbyNotableBlocks().size() + " nearby notable/structure blocks.");
			}
		}));
	}

	private static void setModel(FabricClientCommandSource source, String input) {
		String model = BuildModels.resolve(input);
		if (model.isEmpty()) {
			sendError(source, "Give a model to switch to, for example /sightbuild model fable.");
			return;
		}
		config.model = model;
		config.save(configPath);
		String note = config.resolveKeyForModel().isEmpty() ? " Add a key with " + keyCommand(model) + " before building." : "";
		sendInfo(source, "Model set to " + BuildModels.displayName(model) + " (" + model + ")." + note);
	}

	/** the command that stores the api key the given model needs. */
	private static String keyCommand(String model) {
		if (BuildModels.providerOf(model) == BuildModels.Provider.GEMINI) return "/sightbuild geminikey <key>";
		return "/sightbuild apikey <sk-ant-...>";
	}

	private static void setEffort(FabricClientCommandSource source, String input) {
		String level = input.trim().toLowerCase();
		if (!BuildModels.EFFORT_LEVELS.contains(level)) {
			sendError(source, "\"" + input + "\" isn't an effort level. Use one of " + String.join(", ", BuildModels.EFFORT_LEVELS) + ".");
			return;
		}
		config.effort = level;
		config.save(configPath);
		String geminiNote = "max".equals(level) && BuildModels.providerOf(config.model) == BuildModels.Provider.GEMINI
				? " Gemini tops out at xhigh, so it uses that." : "";
		sendInfo(source, "Effort set to " + level + " for every model." + geminiNote);
	}

	private static void showStatus(FabricClientCommandSource source) {
		String effort = config.effortLevel().isEmpty() ? "model default" : config.effortLevel();
		sendInfo(source, "Model: " + BuildModels.displayName(config.model) + " (" + config.model + "), effort " + effort + ".");
		ActiveBlueprint bp = activeBlueprint;
		if (bp == null) {
			sendInfo(source, "No active blueprint. Run /sightbuild <prompt> or /sightbuild demo.");
			return;
		}
		ActiveBlueprint.Progress p = bp.computeProgress(source.getLevel());
		sendInfo(source, bp.name + ": " + p.placed() + "/" + p.total() + " placed, "
				+ p.remaining() + " remaining" + (p.wrong() > 0 ? " (" + p.wrong() + " wrong)" : ""));
		Map<String, Integer> inv = ContextScanner.scanInventoryBlocks(source.getPlayer().getInventory());
		p.remainingByBlock().entrySet().stream().limit(8).forEach(e -> {
			int have = inv.getOrDefault(e.getKey(), 0);
			ChatFormatting color = have >= e.getValue() ? ChatFormatting.GREEN : ChatFormatting.YELLOW;
			source.sendFeedback(Component.literal("  - " + e.getKey() + ": need " + e.getValue() + " (have " + have + ")")
					.withStyle(color));
		});
	}

	private static void sendInfo(FabricClientCommandSource source, String msg) {
		source.sendFeedback(Component.literal("[Sightbuild] ").withStyle(ChatFormatting.AQUA)
				.append(Component.literal(msg).withStyle(ChatFormatting.WHITE)));
	}

	private static void sendError(FabricClientCommandSource source, String msg) {
		source.sendError(Component.literal("[Sightbuild] " + msg));
	}

	private record GenerationResult(BuildContext context, BuildPlan plan) {}
}
