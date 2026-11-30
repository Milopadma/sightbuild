# Sightbuild

A **100% client-side Minecraft 26.3 Fabric mod** that looks at where you're aiming, scans the terrain and riverbed depth around it, reads your survival inventory, and projects a custom build blueprint hologram right onto that spot using Claude or Gemini.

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
   - Captures a downscaled first-person screenshot (toggleable) so Claude can see the actual surroundings.
   - Scans your survival inventory for exact `{block_id: count}` plus easily craftable variants (planks, stairs, slabs, fences, doors, ladders, crafting tables, chests, furnaces).
3. **Live streaming & hologram:**
   - Streams a compact architectural JSON plan from Anthropic's Messages API (`stream: true`) with live progress in the top-left HUD.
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
- **API Key:** Bring your own Anthropic API key (`/sightbuild apikey <key>` or `ANTHROPIC_API_KEY`), or a Gemini API key from a paid-tier Google AI Studio project for Gemini models (`/sightbuild geminikey <key>` or `GEMINI_API_KEY`).

---

## Installation

1. Download `sightbuild-0.1.4.jar` from [Releases](../../releases) (or build from source below).
2. Drop the `.jar` into your Fabric 26.3 `mods/` folder.
3. Launch Minecraft and run `/sightbuild apikey <your-anthropic-key>` (saved locally to `config/sightbuild.json`).
   - Want to test the hologram offline without an API key first? Run `/sightbuild demo`.

---

## Commands

| Command | What it does |
|---|---|
| `/sightbuild <prompt>` | Scans sight, terrain, and inventory, then generates a blueprint with the current model |
| `/sightbuild build` | **Creative mode only:** instantly places the active blueprint into the world |
| `/sightbuild status` | Prints build progress and remaining materials vs. your inventory |
| `/sightbuild inspect` | Dry-run that prints the captured anchor, biome, and inventory blocks |
| `/sightbuild demo` | Offline slope-adapted shelter using your current inventory (no API key needed) |
| `/sightbuild clear` | Clears the active ghost-block hologram |
| `/sightbuild apikey <key>` | Saves your Anthropic API key to `config/sightbuild.json` |
| `/sightbuild geminikey <key>` | Saves your Gemini API key to `config/sightbuild.json` |
| `/sightbuild model <name>` | Switches model by alias (`opus`, `fable`, `sonnet`, `gemini`) or full id (default `claude-opus-5-5`) |
| `/sightbuild effort <level>` | Sets reasoning effort for every model: `low`, `medium`, `high` (default), `xhigh` or `max` (Gemini uses `xhigh` for `max`) |
| `/sightbuild vision <on\|off>` | Toggles sending a first-person screenshot alongside terrain/inventory data |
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

---

## Headless Voxel Simulator & Quality Eval Harness

The core planner (`BuildContext`, `BuildPlan`, `ClaudeBuildClient`, `GeminiBuildClient`) is 100% pure Java with zero Minecraft runtime dependency, so you can benchmark and hillclimb build quality offline without launching Minecraft:

```bash
# Fast offline unit tests (36 tests, including scorer, primitive and provider tests)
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
