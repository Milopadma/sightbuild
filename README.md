# Sightbuild

A **100% client-side Minecraft 26.3 Fabric mod** that looks at where you're aiming, scans the terrain and riverbed depth around it, reads your survival inventory, and projects a custom build blueprint hologram right onto that spot using Claude, Gemini, or ChatGPT.

No server-side mod, no OP permissions, and no cheating blocks in during survival.

Check me out on X [@mylom01](https://x.com/mylom01).

| Cottage Blueprint (Headless Render) | Stone & Timber Bridge (Headless Render) |
|---|---|
| ![Cottage Render](docs/assets/example1.png) | ![Bridge Render](docs/assets/example2.png) |

---

## How It Works

1. **Aim at a spot** (a cliffside, river channel, meadow, or beach) and run `/sightbuild <prompt>` (for example, `/sightbuild tower` or `/sightbuild bridge`).
2. **Client-side context capture:**
   - Raycasts up to 48 blocks from your crosshair to pick the build anchor.
   - Scans a 15x15 2D terrain & water map, relative heightmap, riverbed depth, biome, and nearby player-built blocks.
   - Direct API providers can receive a downscaled first-person screenshot (toggleable).
   - Scans your inventory for exact `{block_id: count}`. Survival auto-build plans use supported blocks already owned.
3. **Live streaming & hologram:**
   - Requests a compact architectural JSON plan through the selected provider and shows progress in the top-left HUD.
   - Compiles architectural primitives (`box`, `walls`, `pillars`, `gable_roof` with two-tone trim and upside-down eave stairs, `lean_to_roof`, `cylinder`, `line`, `set`, and deterministic `mix(...)` block texturing) into world-anchored block states.
   - Renders a color-coded ghost-block hologram in survival:
     - **Cyan:** block is in your inventory
     - **Amber:** need to gather or craft
     - **Red:** wrong block currently at that position
     - **Hidden:** already placed correctly

---

## Requirements

- **Minecraft:** `26.3`
- **Mod Loader:** Fabric Loader `>=0.20.1` + Fabric API (`26.3`)
- **Java:** `25+`
- **AI access:** Use your own signed-in [Codex CLI](https://developers.openai.com/codex) or [Claude Code CLI](https://code.claude.com/docs/en/overview), or an Anthropic or Gemini API key.

---

## Installation

1. Download the Minecraft 26.3 mod JAR from [Releases](../../releases) or build this version from source below.
2. Drop the `.jar` into your Fabric 26.3 `mods/` folder.
3. Launch Minecraft and select your subscription provider using the instructions below, or configure a direct API key.
   - Run `/sightbuild demo` to test the hologram offline first.

---

## Subscription sign-in

Each player installs this client mod on their own computer and signs into their own subscription.
Install the corresponding official CLI, then sign in using `codex login` or `claude auth login`.
The mod uses the existing local CLI session for that player. It does not require the server to
store anyone's subscription credentials.

Use `/sightbuild provider chatgpt` for the ChatGPT account signed into Codex, or
`/sightbuild provider claude` for the Claude account signed into Claude Code. Run
`/sightbuild provider` to see which is active. Aim at a spot and run `/sightbuild <prompt>`.

Use `/sightbuild model gpt-6.2-sol` with ChatGPT or `/sightbuild model haiku` with
Claude Code. Each provider remembers its own model. Run `/sightbuild model` to see
the current choice. The blueprint HUD and `/sightbuild status` show the generating
model and provider-reported input and output tokens for the completed request.

These modes use locally installed CLIs to send the prompt, terrain scan, and inventory
counts to the selected provider. They use text context without screenshots and need no
Sightbuild API key. If Codex isn't on the game process's PATH, set `codexExecutable` to its
absolute path in `config/sightbuild.json` while the game is closed.

## Survival auto-build

When playing in Survival, AI requests are constrained to the exact quantities of supported
building blocks in main inventory and hotbar, with no assumed crafting or gathering. Plans
that exceed those supplies or require unsupported blocks are rejected. Only common full
building blocks and their default states are supported for automatic placement.

1. Aim at an empty building site and run `/sightbuild <prompt>`.
2. Review the hologram, then run `/sightbuild build`.
3. Keep the remaining blocks within normal placement reach and stand where their support faces
   are visible. The client selects or swaps inventory stacks using regular Minecraft interactions.
   The server controls placement and consumes the items.
4. `/sightbuild stop` pauses construction. Run `/sightbuild build` to resume. Obstructed or
   unaffordable plans and server-denied placements stop automatically.

The client never breaks existing blocks during automatic construction. Use the mode only on a
server where automated placement is allowed.

## Commands

| Command | What it does |
|---|---|
| `/sightbuild <prompt>` | Scans sight, terrain, and inventory, then generates a blueprint with the current model |
| `/sightbuild build` | Automatically places reachable blocks from inventory in Survival; instantly builds in Creative |
| `/sightbuild stop` | Pauses Survival auto-build |
| `/sightbuild status` | Shows progress, remaining materials, and subscription model token usage |
| `/sightbuild inspect` | Dry-run that prints the captured anchor, biome, and inventory blocks |
| `/sightbuild demo` | Offline slope-adapted shelter using your current inventory (no API key needed) |
| `/sightbuild clear` | Stops auto-build and clears the active hologram |
| `/sightbuild apikey <key>` | Saves your Anthropic API key to `config/sightbuild.json` |
| `/sightbuild geminikey <key>` | Saves your Gemini API key to `config/sightbuild.json` |
| `/sightbuild provider <chatgpt\|claude>` | Selects the signed-in local CLI provider |
| `/sightbuild model <name>` | Chooses a model for the selected provider by alias or full ID |
| `/sightbuild effort <level>` | Sets reasoning effort for every model: `low`, `medium`, `high` (default), `xhigh` or `max` (Gemini uses `xhigh` for `max`) |
| `/sightbuild vision <on\|off>` | Toggles screenshots for direct API providers |
| `/sightbuild maxblocks <n>` | Sets maximum block budget (16 to 4096, default 1024) |

---

## Models

The same prompt ("cozy medieval cottage with a small stone turret, cottagecore style with lots of detail"), terrain and inventory, run once on each model at `high` effort through the headless eval harness:

![Opus 5.5, Fable 5.2 and Gemini 4 Neon building the same cottage](docs/assets/model-comparison.png)

| Model | Build | Eval score | Time |
|---|---|---|---|
| Opus 5.5 (`opus`) | Thistledown Turret Cottage | 87.9 / 100 | ~3 min |
| Fable 5.2 (`fable`) | Meadowmoss Turret Cottage | 89.6 / 100 | ~7 min |
| Gemini 4 Neon (`gemini`) | Meadowspire Turret Cottage | 93.8 / 100 | ~3.5 min |

That's one build per model, so treat the scores as an example rather than a ranking. Times are wall-clock for the whole run.

### Cost per build

You pay your provider directly for every build. Each request sends about 7,000 input tokens, mostly the system prompt, plus roughly 1,100 more when the screenshot is on. Output is the plan itself plus the model's thinking, which is billed as output and can be 1 to 3 times the plan's length at `high` effort. These are estimates from the cottage runs above, not measured bills:

| Model | Price (input / output per 1M tokens) | Plan only | Likely with thinking |
|---|---|---|---|
| Opus 5.5 | $4 / $20 | ~$0.14 | ~$0.15–0.45 |
| Fable 5.2 | $8 / $40 | ~$0.30 | ~$0.30–1.00 |
| Gemini 4 Neon | $3 / $15 | ~$0.14 | ~$0.15–0.45 |

Lowering `/sightbuild effort` cuts thinking, which makes builds cheaper and faster. Smaller builds cost less too.

---

## Building from Source

```bash
# Run offline unit tests and build the mod JAR
./gradlew test build
# or with system Gradle + Java 25+:
gradle test build --no-daemon
```

The built JAR is written to `build/libs/sightbuild-<version>.jar`.

Run `gradle runClientGameTest` to check that a blueprint from one world cannot be used in another.

---

## Headless Voxel Simulator & Quality Eval Harness

The core planner (`BuildContext`, `BuildPlan`, `ClaudeBuildClient`, `GeminiBuildClient`) is 100% pure Java with zero Minecraft runtime dependency, so you can benchmark and hillclimb build quality offline without launching Minecraft:

```bash
# Fast offline unit tests, including scorer, primitive and provider tests
gradle test --no-daemon

# Run live multi-scenario eval against your configured model
gradle runEval -PevalArgs="--run-id my-run --samples 3" --no-daemon

# Compare models on the same scenarios (--model takes an alias or full id)
gradle runEval -PevalArgs="--run-id fable-high --model fable --effort high --samples 1" --no-daemon

# Re-score a saved eval run offline
gradle runEval -PevalArgs="--rescore my-run --out my-run-rescored" --no-daemon
```

The eval harness scores builds across 8 synthetic scenarios (N-S and E-W rivers, sloping beach, steep cliff, tight survival inventory, neighboring house, medieval cottage + turret, stone-timber bridge) on structural validity, grounding, bridge shore-to-shore crossing, interior walkability, survival budget compliance, and architectural craft (asymmetrical compound massing, block texturing, and micro-details), and renders isometric PNG previews to `eval-output/`.

---

## License

MIT. See [LICENSE](LICENSE).
