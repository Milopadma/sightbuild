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
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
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
import net.minecraft.world.level.GameType;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.lang.ref.WeakReference;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;

public class SightbuildClient implements ClientModInitializer {
	public static final String MOD_ID = "sightbuild";
	public static final Logger LOGGER = LoggerFactory.getLogger(MOD_ID);

	private static Path configPath;
	private static SightbuildConfig config;
	private static volatile BoundBlueprint activeBlueprint;
	private static final SurvivalBuilder survivalBuilder = new SurvivalBuilder();
	private static volatile GenerationRequest generation;

	private record BoundBlueprint(ClientLevel level, ActiveBlueprint plan) {}

	private static final class GenerationRequest {
		final WeakReference<ClientLevel> level;
		volatile GenerationStatus status;

		GenerationRequest(ClientLevel level, GenerationStatus status) {
			this.level = new WeakReference<>(level);
			this.status = status;
		}

		boolean belongsTo(Minecraft client) {
			return client.level != null && client.player != null && client.level == level.get();
		}
	}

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
		BoundBlueprint bound = activeBlueprint;
		return bound != null && bound.level() == Minecraft.getInstance().level ? bound.plan() : null;
	}

	public static boolean isGenerating() {
		GenerationRequest request = generation;
		return request != null && request.belongsTo(Minecraft.getInstance());
	}

	public static GenerationStatus getGenerationStatus() {
		GenerationRequest request = generation;
		return request != null && request.belongsTo(Minecraft.getInstance())
				? request.status : GenerationStatus.idle();
	}

	@Override
	public void onInitializeClient() {
		configPath = FabricLoader.getInstance().getConfigDir().resolve("sightbuild.json");
		config = SightbuildConfig.load(configPath);
		BlueprintRenderer.register();
		registerCommands();
		ClientTickEvents.END_CLIENT_TICK.register(client -> {
			BoundBlueprint bound = activeBlueprint;
			if (bound != null && client.level != bound.level()) {
				activeBlueprint = null;
				survivalBuilder.stop();
			}
			GenerationRequest request = generation;
			if (request != null && !request.belongsTo(client)) generation = null;
			survivalBuilder.tick(client);
		});
		LOGGER.info("Sightbuild initialized (model={}, effort={}, vision={}).", config.model, config.effortLevel(), config.includeScreenshot);
	}

	private void registerCommands() {
		ClientCommandRegistrationCallback.EVENT.register((dispatcher, registryAccess) -> {
			dispatcher.register(ClientCommands.literal("sightbuild")
					.then(ClientCommands.literal("clear").executes(ctx -> {
						survivalBuilder.stop();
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
						buildActive(ctx.getSource());
						return 1;
					}))
					.then(ClientCommands.literal("stop").executes(ctx -> {
						survivalBuilder.stop();
						sendInfo(ctx.getSource(), "Survival building stopped. Use /sightbuild build to resume.");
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
					.then(ClientCommands.literal("provider")
							.executes(ctx -> {
								sendInfo(ctx.getSource(), "Current provider: " + providerLabel(config.model)
										+ ". Switch with /sightbuild provider <chatgpt|claude>.");
								return 1;
							})
							.then(ClientCommands.literal("chatgpt").executes(ctx -> {
								setRoute(ctx.getSource(), BuildModels.CHATGPT_ID);
								return 1;
							}))
							.then(ClientCommands.literal("claude").executes(ctx -> {
								setRoute(ctx.getSource(), BuildModels.CLAUDE_CODE_ID);
								return 1;
							})))
					.then(ClientCommands.literal("model")
							.executes(ctx -> {
								sendInfo(ctx.getSource(), "Selected model: " + selectedModelLabel()
										+ ". Change with /sightbuild model <" + String.join("|", modelSuggestions()) + "|model-id>.");
								return 1;
							})
							.then(ClientCommands.argument("model", StringArgumentType.greedyString())
									.suggests((ctx, builder) -> {
										modelSuggestions().stream().filter(model -> model.startsWith(builder.getRemainingLowerCase()))
												.forEach(builder::suggest);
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
		if (isGenerating()) {
			sendError(source, "Already generating a blueprint. Please wait...");
			return;
		}
		String modelLabel = selectedModelLabel();
		String provider = config.needsApiKey() ? "" : BuildModels.displayName(config.model) + " / ";
		if (config.needsApiKey() && config.resolveKeyForModel().isEmpty()) {
			sendError(source, "No API key set for " + modelLabel + ". Run " + keyCommand(config.model) + " (or try /sightbuild demo).");
			return;
		}

		Minecraft client = source.getClient();
		boolean strictSurvival = client.gameMode != null && client.gameMode.getPlayerMode() == GameType.SURVIVAL;
		Map<String, Integer> owned = strictSurvival ? SurvivalMaterials.inventory(client.player.getInventory()) : Map.of();
		if (strictSurvival && owned.isEmpty()) {
			sendError(source, "Bring supported building blocks such as planks, cobblestone or bricks first.");
			return;
		}
		survivalBuilder.stop();
		String modelPrompt = strictSurvival ? prompt + """

				REQUIRED SURVIVAL AUTO-BUILD CONSTRAINTS:
				Use exclusively the exact block IDs and quantities listed in PLAYER SURVIVAL INVENTORY.
				Do not assume crafting, gathering, chests, or extra blocks. Make the requested structure
				smaller if necessary. All final placed blocks must be within those counts, including every
				detail and foundation. Use only default block states, with logs vertical (axis=y).
				Do not use stairs, slabs, fences, doors, vegetation, gravity blocks, containers, or any
				other block ID outside this inventory list. Omit air from the final plan.
				Build on top of empty terrain cells, not by replacing terrain or existing blocks.
				Make a small connected design with support from the ground and ordinary survival reach.
				These constraints take precedence over decorative requirements and earlier suggestions.
				""" : prompt;
		boolean captureScreenshot = config.needsApiKey() && config.includeScreenshot;
		long startedAt = System.currentTimeMillis();
		GenerationRequest request = new GenerationRequest(client.level, new GenerationStatus(true, startedAt,
				"Scanning surroundings",
				captureScreenshot ? "Terrain, inventory + view screenshot..." : "Terrain & inventory...",
				0, 0));
		generation = request;
		sendInfo(source, "Scanning terrain, sight, and inventory for " + modelLabel + ": \"" + prompt + "\"...");

		ContextScanner.capture(client, config.scanRadius, captureScreenshot)
				.thenCompose(captured -> {
					if (generation != request || !request.belongsTo(client)) {
						return CompletableFuture.<GenerationResult>failedFuture(new IllegalStateException("World changed."));
					}
					BuildContext buildCtx = strictSurvival ? captured.withOwnedBuildingBlocks(owned) : captured;
					request.status = new GenerationStatus(true, startedAt,
							"Contacting " + modelLabel, config.model, 0, 0);
					return BuildModels.clientFor(config.model).generate(config, buildCtx, modelPrompt, (stage, detail, chars, ops, name) -> {
						request.status = new GenerationStatus(true, startedAt, stage, detail, chars, ops);
					}).thenApply(plan -> new GenerationResult(buildCtx, plan));
				})
				.whenComplete((result, error) -> client.execute(() -> {
					if (generation != request) return;
					generation = null;
					if (!request.belongsTo(client)) return;
					if (error != null) {
						Throwable cause = error;
						while (cause.getCause() != null && cause instanceof CompletionException) {
							cause = cause.getCause();
						}
						LOGGER.error("Sightbuild generation failed", cause);
						sendError(source, "Generation failed: " + cause.getMessage());
						return;
					}
					var usage = result.plan().usage();
					String label = usage == null ? modelLabel : provider + usage.model();
					applyPlan(source, result.context(), result.plan(), label, strictSurvival);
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
			applyPlan(source, buildCtx, demo, "", false);
		}));
	}

	/**
	 * loads a compiled plan as the active hologram and prints its material audit.
	 *
	 * @param designedBy the model's display name, shown in chat and the hud so recordings label themselves; blank for the demo
	 */
	private static void applyPlan(FabricClientCommandSource source, BuildContext ctx, BuildPlan plan, String designedBy,
			boolean strictSurvival) {
		BuildPlan.CompiledPlan compiled = plan.compile(config.maxBlocks, Math.max(10, config.scanRadius + 3));
		BlockPos anchor = new BlockPos(ctx.anchorX(), ctx.anchorY(), ctx.anchorZ());
		ActiveBlueprint bp = ActiveBlueprint.fromCompiled(compiled, anchor, source.getLevel(), designedBy, plan.usage());
		if (strictSurvival) {
			var missing = SurvivalMaterials.missing(bp.requiredBaseBlocks, ctx.inventoryBlocks());
			if (bp.blocks.isEmpty() || bp.blocks.size() != compiled.blocks().size() || !missing.isEmpty()
					|| bp.blocks.values().stream().anyMatch(state -> !SurvivalMaterials.supported(state))) {
				sendError(source, "The AI returned a plan that cannot be built from your inventory. "
						+ (missing.isEmpty() ? "Try a simpler design." : "Missing: " + missing));
				return;
			}
			String error = SurvivalBuilder.validate(source.getClient(), bp);
			if (error != null) {
				sendError(source, "The generated build cannot be started here: " + error);
				return;
			}
		}
		survivalBuilder.stop();
		activeBlueprint = new BoundBlueprint(source.getLevel(), bp);

		String byline = designedBy.isBlank() ? "Loaded blueprint: " : designedBy + " designed: ";
		sendInfo(source, byline + bp.name + " (" + bp.blocks.size() + " blocks)");
		if (!bp.usageText.isBlank()) sendInfo(source, bp.usageText);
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
		} else if (strictSurvival) {
			sendInfo(source, "Survival: use /sightbuild build to place blocks from your inventory.");
		}
	}

	private static void buildActive(FabricClientCommandSource source) {
		Minecraft client = source.getClient();
		ActiveBlueprint bp = getActiveBlueprint();
		if (bp == null) {
			sendError(source, "No active blueprint. Generate one first.");
			return;
		}
		if (source.getPlayer().isCreative()) {
			instantBuildCreative(source);
		} else {
			sendInfo(source, survivalBuilder.start(client, bp));
		}
	}

	public static void placementAcknowledged(ClientLevel world, int sequence) {
		survivalBuilder.acknowledged(Minecraft.getInstance(), world, sequence);
	}

	private static void instantBuildCreative(FabricClientCommandSource source) {
		ActiveBlueprint bp = getActiveBlueprint();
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
		String model = input.strip().toLowerCase(Locale.ROOT);
		if (config.needsApiKey() || Set.of("chatgpt", "claude-code", "gemini", "neon").contains(model)) {
			setRoute(source, input);
			return;
		}
		if (isGenerating()) {
			sendError(source, "Wait for the current blueprint before switching models.");
			return;
		}
		if (!SightbuildConfig.isModelId(model)) {
			sendError(source, "Enter a model alias or model ID.");
			return;
		}
		if (BuildModels.providerOf(config.model) == BuildModels.Provider.CHATGPT) {
			config.chatGptModel = switch (model) {
				case "astra", "default" -> "gpt-6.3-astra";
				case "sol" -> "gpt-6.2-sol";
				default -> model;
			};
		} else {
			config.claudeCodeModel = "default".equals(model) ? "sonnet" : model;
		}
		config.save(configPath);
		sendInfo(source, "Selected model: " + selectedModelLabel() + ".");
	}

	private static List<String> modelSuggestions() {
		return switch (BuildModels.providerOf(config.model)) {
			case CHATGPT -> List.of("gpt-6.3-astra", "gpt-6.2-sol", "default");
			case CLAUDE_CODE -> List.of("sonnet", "opus", "haiku", "default");
			case ANTHROPIC, GEMINI -> BuildModels.ALIAS_ORDER;
		};
	}

	private static String selectedModelLabel() {
		String provider = BuildModels.displayName(config.model);
		return config.needsApiKey() ? provider : provider + " / " + config.selectedModel();
	}

	private static void setRoute(FabricClientCommandSource source, String input) {
		if (isGenerating()) {
			sendError(source, "Wait for the current blueprint before switching providers or models.");
			return;
		}
		String model = BuildModels.resolve(input);
		if (model.isEmpty()) {
			sendError(source, "Give a model to switch to, for example /sightbuild model fable.");
			return;
		}
		config.model = model;
		config.save(configPath);
		String note = config.needsApiKey() && config.resolveKeyForModel().isEmpty()
				? " Add a key with " + keyCommand(model) + " before building." : "";
		sendInfo(source, "Selected model: " + selectedModelLabel() + "." + note);
	}

	private static String providerLabel(String model) {
		return switch (BuildModels.providerOf(model)) {
			case CHATGPT -> "ChatGPT";
			case CLAUDE_CODE -> "Claude Code";
			case ANTHROPIC -> "Anthropic API";
			case GEMINI -> "Gemini API";
		};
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
		sendInfo(source, "Selected model: " + selectedModelLabel() + ", effort " + effort + ".");
		ActiveBlueprint bp = getActiveBlueprint();
		if (bp == null) {
			sendInfo(source, "No active blueprint. Run /sightbuild <prompt> or /sightbuild demo.");
			return;
		}
		ActiveBlueprint.Progress p = bp.computeProgress(source.getLevel());
		sendInfo(source, bp.name + ": " + p.placed() + "/" + p.total() + " placed, "
				+ p.remaining() + " remaining" + (p.wrong() > 0 ? " (" + p.wrong() + " wrong)" : ""));
		if (!bp.usageText.isBlank()) sendInfo(source, bp.designedBy + " used " + bp.usageText + ".");
		if (survivalBuilder.active()) sendInfo(source, "Survival auto-build is active. Move to reach the remaining blocks.");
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
