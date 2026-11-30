package com.sightbuild.eval;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.sightbuild.core.BuildPlan;
import com.sightbuild.core.BuildModelClient;
import com.sightbuild.core.BuildModels;
import com.sightbuild.core.ClaudeBuildClient;
import com.sightbuild.core.SightbuildConfig;
import com.sightbuild.eval.Scenarios.Scenario;
import com.sightbuild.eval.VoxelScorer.Category;
import com.sightbuild.eval.VoxelScorer.ScoreReport;

import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.locks.LockSupport;

/**
 * live eval entry point (`gradle runEval -PevalArgs="..."`).
 * <ul>
 *   <li>live mode: calls the model configured in sightbuild.json for every scenario x sample, saves raw plans,
 *   scores and renders them under eval-output/&lt;run-id&gt;/.</li>
 *   <li>rescore mode (--rescore &lt;run-id&gt; --out &lt;new-id&gt;): re-scores saved voxels offline with the current scorer;
 *   --recompile re-runs saved plans through the current BuildPlan, --freeze writes voxels into the source run.</li>
 * </ul>
 * api keys are read only inside {@link ClaudeBuildClient} and {@link com.sightbuild.core.GeminiBuildClient} and are never printed or written anywhere.
 */
public final class EvalRunner {
	private static final Path DEFAULT_CONFIG = Path.of(System.getProperty("user.home"),
			"Library/Application Support/ModrinthApp/profiles/Fabulously Optimized (3)/config/sightbuild.json");
	private static final Gson PRETTY = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();

	private EvalRunner() {}

	record Options(String runId, int samples, int concurrency, List<String> only, String rescore, String out, boolean recompile, boolean freeze, Path config, String model, String effort) {}

	/** serialisable compiled voxels so a run can be re-scored without recompiling through a changed BuildPlan. */
	static final class VoxelFile {
		int ops;
		int clipped;
		int maxBlocks;
		int maxRadius;
		java.util.Map<String, String> blocks = new java.util.LinkedHashMap<>();
	}

	record Sample(String scenario, int index, ScoreReport report, String error, Result.Kind errorKind, long millis, String planName) {}

	public static void main(String[] argv) {
		Options o = parse(argv);
		// plain requests: the live stream is only for in-game progress, and stalled streams wasted whole runs
		if (System.getProperty("sightbuild.stream") == null) System.setProperty("sightbuild.stream", "false");
		String version = System.getProperty("sightbuild.version", "dev");
		Path src = Path.of("eval-output", o.rescore() != null ? o.rescore() : o.runId());
		Path out = o.rescore() == null ? src : (o.freeze() ? src : Path.of("eval-output", o.out() != null ? o.out() : o.rescore() + "-rescore"));
		if (o.rescore() != null && !o.freeze() && out.equals(src)) {
			System.err.println("[eval] rescore output must differ from the source run, pass --out <run-id>");
			System.exit(2);
			return;
		}
		List<Scenario> scenarios = Scenarios.all().stream().filter(s -> o.only().isEmpty() || o.only().contains(s.id())).toList();

		SightbuildConfig config;
		if (o.rescore() == null) {
			Result<SightbuildConfig> cfg = loadConfig(o.config(), o.model(), o.effort());
			if (cfg instanceof Result.Err<SightbuildConfig> e) {
				System.err.println("[eval] " + e.error().message());
				System.exit(2);
				return;
			}
			config = ((Result.Ok<SightbuildConfig>) cfg).value();
			snapshotSources(out);
			JsonObject meta = new JsonObject();
			meta.addProperty("model", config.model);
			meta.addProperty("effort", config.effortLevel());
			meta.addProperty("version", version);
			EvalIo.writeString(out.resolve("meta.json"), PRETTY.toJson(meta));
		} else {
			config = new SightbuildConfig();
		}
		// re-scored reports keep the model and version of the run that produced the plans
		String model = config.model;
		if (o.rescore() != null) {
			String[] meta = sourceMeta(src);
			model = meta[0];
			version = meta[1] + (o.recompile() ? " (plans recompiled with current BuildPlan)" : "");
		}
		int maxRadius = Math.max(10, config.scanRadius + 3);
		System.out.println("[eval] run=" + out.getFileName() + " version=" + version + " model=" + model
				+ " samples=" + o.samples() + " scenarios=" + scenarios.size() + (o.rescore() != null ? " (rescore)" : ""));

		ExecutorService pool = Executors.newFixedThreadPool(Math.max(1, o.concurrency()));
		BuildModelClient client = BuildModels.clientFor(config.model);
		List<CompletableFuture<Sample>> futures = new ArrayList<>();
		for (Scenario sc : scenarios) {
			for (int i = 0; i < o.samples(); i++) {
				int idx = i;
				futures.add(CompletableFuture.supplyAsync(() -> o.rescore() != null
						? rescoreOne(src, out, sc, idx, config, maxRadius, o)
						: runOne(client, config, out, sc, idx, maxRadius), pool));
			}
		}
		List<Sample> samples = futures.stream().map(CompletableFuture::join).toList();
		pool.shutdown();

		JsonObject report = writeReport(out, version, model, o, scenarios, samples);
		System.out.println();
		System.out.println(report.get("table").getAsString());
		System.out.println("[eval] wrote " + out.toAbsolutePath());
	}

	// ---------------------------------------------------------------- live + rescore

	private static Sample runOne(BuildModelClient client, SightbuildConfig config, Path out, Scenario sc, int idx, int maxRadius) {
		long start = System.currentTimeMillis();
		Result<BuildPlan> res = Result.err(Result.Kind.INFRA, "not attempted");
		for (int attempt = 1; attempt <= 4; attempt++) {
			// a stalled stream must become a retryable infra error instead of hanging the whole run
			res = client.generate(config, sc.context(), sc.prompt(), null)
					// longer than the clients' own request timeout, so a slow high-effort plan is not cut off and paid for twice
					.orTimeout(ClaudeBuildClient.REQUEST_TIMEOUT_SECONDS + 60, java.util.concurrent.TimeUnit.SECONDS)
					.handle((plan, err) -> err == null ? Result.ok(plan) : classify(err))
					.join();
			if (!(res instanceof Result.Err<BuildPlan> e) || e.error().kind() != Result.Kind.INFRA) break;
			System.out.println("[eval] " + sc.id() + "#" + idx + " infra error (attempt " + attempt + "): " + e.error().message());
			LockSupport.parkNanos(attempt * 8_000_000_000L);
		}
		long ms = System.currentTimeMillis() - start;
		if (res instanceof Result.Err<BuildPlan> e) {
			System.out.println("[eval] " + sc.id() + "#" + idx + " FAILED " + e.error().kind() + ": " + e.error().message());
			return finish(out, sc, idx, VoxelScorer.failed(sc.id(), e.error().message()), e.error().message(), e.error().kind(), ms, null, null);
		}
		BuildPlan plan = ((Result.Ok<BuildPlan>) res).value();
		EvalIo.writeString(out.resolve("plans").resolve(sc.id() + "__s" + idx + ".json"), PRETTY.toJson(plan));
		VoxelScorer.Compiled compiled = VoxelScorer.compile(plan, config.maxBlocks, maxRadius);
		saveVoxels(out, sc, idx, compiled);
		ScoreReport rep = VoxelScorer.scoreCompiled(sc, compiled);
		System.out.println("[eval] " + sc.id() + "#" + idx + " -> " + rep.total() + " (" + (ms / 1000) + "s, \"" + plan.name + "\")");
		return finish(out, sc, idx, rep, null, null, ms, plan.name, plan);
	}

	private static Sample rescoreOne(Path src, Path out, Scenario sc, int idx, SightbuildConfig config, int maxRadius, Options o) {
		Path planFile = src.resolve("plans").resolve(sc.id() + "__s" + idx + ".json");
		Path voxelFile = src.resolve("voxels").resolve(sc.id() + "__s" + idx + ".json");
		Result<String> raw = EvalIo.readString(planFile);
		if (raw instanceof Result.Err<String> e) {
			return finish(out, sc, idx, VoxelScorer.failed(sc.id(), "no saved plan: " + e.error().message()),
					e.error().message(), Result.Kind.MODEL_OUTPUT, 0, null, null);
		}
		Result<BuildPlan> parsed = parsePlan(((Result.Ok<String>) raw).value());
		if (parsed instanceof Result.Err<BuildPlan> e) {
			return finish(out, sc, idx, VoxelScorer.failed(sc.id(), e.error().message()), e.error().message(), e.error().kind(), 0, null, null);
		}
		BuildPlan plan = ((Result.Ok<BuildPlan>) parsed).value();
		// frozen voxels keep a historical run comparable after BuildPlan primitives change
		Result<VoxelScorer.Compiled> frozen = o.recompile() || o.freeze() ? Result.err(Result.Kind.IO, "recompile requested") : loadVoxels(voxelFile);
		VoxelScorer.Compiled compiled;
		if (frozen instanceof Result.Ok<VoxelScorer.Compiled> ok) {
			compiled = ok.value();
		} else {
			compiled = VoxelScorer.compile(plan, config.maxBlocks, maxRadius);
			if (o.freeze()) saveVoxels(src, sc, idx, compiled);
		}
		return finish(out, sc, idx, VoxelScorer.scoreCompiled(sc, compiled), null, null, 0, plan.name, plan);
	}

	private static void saveVoxels(Path out, Scenario sc, int idx, VoxelScorer.Compiled c) {
		VoxelFile f = new VoxelFile();
		f.ops = c.ops();
		f.clipped = c.clipped();
		f.maxBlocks = c.maxBlocks();
		f.maxRadius = c.maxRadius();
		c.blocks().forEach((p, st) -> f.blocks.put(p.x() + "," + p.y() + "," + p.z(), st));
		Result<Path> r = EvalIo.writeString(out.resolve("voxels").resolve(sc.id() + "__s" + idx + ".json"), new Gson().toJson(f));
		if (r instanceof Result.Err<Path> e) System.err.println("[eval] " + e.error().message());
	}

	private static Result<VoxelScorer.Compiled> loadVoxels(Path file) {
		Result<String> raw = EvalIo.readString(file);
		if (raw instanceof Result.Err<String> e) return Result.err(Result.Kind.IO, e.error().message());
		Result<VoxelFile> parsed = CompletableFuture.completedFuture(((Result.Ok<String>) raw).value())
				.thenApply(s -> new Gson().fromJson(s, VoxelFile.class))
				.handle((v, err) -> err == null && v != null ? Result.ok(v) : Result.<VoxelFile>err(Result.Kind.IO, "corrupt voxel file " + file))
				.join();
		if (parsed instanceof Result.Err<VoxelFile> e) return Result.err(Result.Kind.IO, e.error().message());
		VoxelFile f = ((Result.Ok<VoxelFile>) parsed).value();
		java.util.Map<com.sightbuild.core.BuildPlan.RelPos, String> blocks = new java.util.LinkedHashMap<>();
		f.blocks.forEach((k, v) -> {
			String[] p = k.split(",");
			blocks.put(new com.sightbuild.core.BuildPlan.RelPos(Integer.parseInt(p[0]), Integer.parseInt(p[1]), Integer.parseInt(p[2])), v);
		});
		return Result.ok(new VoxelScorer.Compiled(blocks, f.clipped, f.ops, f.maxBlocks, f.maxRadius));
	}

	private static Sample finish(Path out, Scenario sc, int idx, ScoreReport rep, String err, Result.Kind kind, long ms, String name, BuildPlan plan) {
		String title = sc.id() + "  #" + idx + "  score " + rep.total() + "/100" + (name != null ? "  \"" + name + "\"" : "");
		String sub = "prompt: \"" + sc.prompt() + "\"   " + catLine(rep);
		Result<java.nio.file.Path> png = EvalIo.writePng(IsoRenderer.render(sc.terrain(), rep.blocks(), rep.cutawayY(), title, sub),
				out.resolve("renders").resolve(sc.id() + "__s" + idx + ".png"));
		if (png instanceof Result.Err<java.nio.file.Path> e) System.err.println("[eval] " + e.error().message());
		return new Sample(sc.id(), idx, rep, err, kind, ms, name);
	}

	static Result<BuildPlan> parsePlan(String raw) {
		// BuildPlan.fromJson signals bad json by throwing; the future converts that into a value here
		return CompletableFuture.completedFuture(raw)
				.thenApply(BuildPlan::fromJson)
				.handle((plan, err) -> err == null ? Result.ok(plan) : Result.<BuildPlan>err(Result.Kind.MODEL_OUTPUT, rootMessage(err)))
				.join();
	}

	private static Result<BuildPlan> classify(Throwable err) {
		String msg = rootMessage(err);
		String m = msg.toLowerCase();
		boolean infra = m.contains("http 429") || m.contains("http 5") || m.contains("http 408") || m.contains("timed out")
				|| m.contains("timeout") || m.contains("connection") || m.contains("overloaded") || m.contains("goaway")
				|| m.contains("reset") || m.contains("eof") || m.contains("closed");
		return Result.err(infra ? Result.Kind.INFRA : Result.Kind.MODEL_OUTPUT, msg);
	}

	private static String rootMessage(Throwable err) {
		Throwable t = err;
		while (t instanceof CompletionException && t.getCause() != null) t = t.getCause();
		return t.getClass().getSimpleName() + ": " + t.getMessage();
	}

	/** model and version recorded by the source run (meta.json, falling back to its report.json). */
	private static String[] sourceMeta(Path src) {
		for (String file : List.of("meta.json", "report.json")) {
			Result<String> raw = EvalIo.readString(src.resolve(file));
			if (raw instanceof Result.Err<String>) continue;
			String[] meta = CompletableFuture.completedFuture(((Result.Ok<String>) raw).value())
					.thenApply(t -> com.google.gson.JsonParser.parseString(t).getAsJsonObject())
					.handle((j, err) -> err != null || !j.has("model") || !j.has("version")
							? null : new String[]{j.get("model").getAsString(), j.get("version").getAsString()})
					.join();
			if (meta != null) return meta;
		}
		return new String[]{"unknown", "unknown"};
	}

	// ---------------------------------------------------------------- config + snapshot

	/**
	 * reads sightbuild.json without rewriting it, then applies the --model / --effort overrides.
	 */
	private static Result<SightbuildConfig> loadConfig(Path path, String modelOverride, String effortOverride) {
		// parse read-only: SightbuildConfig.load would overwrite the user's file with defaults on any parse problem
		Result<String> raw = EvalIo.readString(path);
		if (raw instanceof Result.Err<String> e) {
			return Result.err(Result.Kind.CONFIG, "config not readable at " + path + ". pass --config <path> to point at sightbuild.json");
		}
		Result<SightbuildConfig> parsed = CompletableFuture.completedFuture(((Result.Ok<String>) raw).value())
				.thenApply(s -> new Gson().fromJson(s, SightbuildConfig.class))
				.handle((c, err) -> err == null && c != null ? Result.ok(c)
						: Result.<SightbuildConfig>err(Result.Kind.CONFIG, "sightbuild.json is not valid json, fix it in the launcher profile"))
				.join();
		if (parsed instanceof Result.Err<SightbuildConfig> e) return e;
		SightbuildConfig c = ((Result.Ok<SightbuildConfig>) parsed).value();
		c.normalize();
		// overrides let one config drive a side-by-side run of several models
		if (!modelOverride.isEmpty()) c.model = BuildModels.resolve(modelOverride);
		if (!effortOverride.isEmpty()) c.effort = effortOverride;
		if (c.resolveKeyForModel().isEmpty()) {
			return Result.err(Result.Kind.CONFIG, BuildModels.providerOf(c.model) == BuildModels.Provider.GEMINI
					? "no gemini key in sightbuild.json or GEMINI_API_KEY, set one with /sightbuild geminikey in-game"
					: "no api key in sightbuild.json or ANTHROPIC_API_KEY, set one with /sightbuild apikey in-game");
		}
		return Result.ok(c);
	}

	/** copies the core sources used for this run so any iteration can be reverted exactly. */
	private static void snapshotSources(Path out) {
		Path core = Path.of("src/main/java/com/sightbuild/core");
		Result<List<Path>> files = EvalIo.list(core, ".java");
		if (files instanceof Result.Err<List<Path>> e) {
			System.err.println("[eval] source snapshot skipped: " + e.error().message());
			return;
		}
		for (Path f : ((Result.Ok<List<Path>>) files).value()) {
			Result<Path> r = EvalIo.copy(f, out.resolve("src-snapshot").resolve(f.getFileName()));
			if (r instanceof Result.Err<Path> e) System.err.println("[eval] " + e.error().message());
		}
	}

	// ---------------------------------------------------------------- reporting

	private static JsonObject writeReport(Path out, String version, String model, Options o, List<Scenario> scenarios, List<Sample> samples) {
		JsonObject root = new JsonObject();
		root.addProperty("runId", out.getFileName().toString());
		root.addProperty("version", version);
		root.addProperty("model", model);
		root.addProperty("samples", o.samples());
		root.addProperty("generatedAt", LocalDateTime.now().toString());
		JsonArray arr = new JsonArray();
		StringBuilder table = new StringBuilder();
		table.append("| scenario | mean | min | max | valid | budget | ground | function | intent | craft | aesthetic | legacy |\n");
		table.append("|---|---|---|---|---|---|---|---|---|---|---|---|\n");
		double overall = 0;
		int infraFailures = 0;
		for (Scenario sc : scenarios) {
			List<Sample> mine = samples.stream().filter(s -> s.scenario().equals(sc.id())).toList();
			List<Sample> scored = mine.stream().filter(s -> s.errorKind() != Result.Kind.INFRA).toList();
			infraFailures += mine.size() - scored.size();
			double mean = scored.stream().mapToDouble(s -> s.report().total()).average().orElse(0);
			double min = scored.stream().mapToDouble(s -> s.report().total()).min().orElse(0);
			double max = scored.stream().mapToDouble(s -> s.report().total()).max().orElse(0);
			overall += mean;
			JsonObject so = new JsonObject();
			so.addProperty("id", sc.id());
			so.addProperty("prompt", sc.prompt());
			so.addProperty("mean", VoxelScorer.round1(mean));
			so.addProperty("min", min);
			so.addProperty("max", max);
			double[] catMeans = new double[7];
			JsonArray sa = new JsonArray();
			for (Sample s : mine) {
				JsonObject j = new JsonObject();
				j.addProperty("sample", s.index());
				j.addProperty("total", s.report().total());
				j.addProperty("planName", s.planName());
				j.addProperty("seconds", s.millis() / 1000.0);
				if (s.error() != null) {
					j.addProperty("error", s.error());
					j.addProperty("errorKind", s.errorKind().name());
				}
				JsonObject cats = new JsonObject();
				List<Category> cl = s.report().categories();
				for (int i = 0; i < cl.size(); i++) {
					cats.addProperty(cl.get(i).name(), cl.get(i).score());
					if (s.errorKind() != Result.Kind.INFRA) catMeans[i] += cl.get(i).score() / Math.max(1, scored.size());
				}
				j.add("categories", cats);
				j.add("diagnostics", PRETTY.toJsonTree(s.report().diagnostics()));
				j.add("stats", PRETTY.toJsonTree(s.report().stats()));
				sa.add(j);
			}
			so.add("samples", sa);
			arr.add(so);
			table.append("| ").append(sc.id()).append(" | ").append(VoxelScorer.round1(mean)).append(" | ").append(min).append(" | ").append(max);
			for (double c : catMeans) table.append(" | ").append(VoxelScorer.round1(c));
			double legacyMean = scored.stream().mapToDouble(s -> s.report().stats().get("legacyTotal") instanceof Double d ? d : 0).average().orElse(0);
			table.append(" | ").append(VoxelScorer.round1(legacyMean));
			table.append(" |\n");

			// representative render: the sample closest to the scenario mean
			Sample rep = scored.stream().min(Comparator.comparingDouble(s -> Math.abs(s.report().total() - mean))).orElse(mine.isEmpty() ? null : mine.get(0));
			if (rep != null) {
				EvalIo.copy(out.resolve("renders").resolve(sc.id() + "__s" + rep.index() + ".png"), out.resolve(sc.id() + ".png"));
			}
		}
		double overallMean = scenarios.isEmpty() ? 0 : overall / scenarios.size();
		table.append("| **overall** | **").append(VoxelScorer.round1(overallMean)).append("** | | | | | | | | | | |\n");
		if (infraFailures > 0) table.append("\n").append(infraFailures).append(" samples excluded after repeated infra errors.\n");
		root.addProperty("overallMean", VoxelScorer.round1(overallMean));
		root.addProperty("infraFailures", infraFailures);
		root.add("scenarios", arr);
		root.addProperty("table", table.toString());
		EvalIo.writeString(out.resolve("report.json"), PRETTY.toJson(root));

		StringBuilder md = new StringBuilder("# Sightbuild eval " + out.getFileName() + "\n\n");
		md.append("version ").append(version).append(", model ").append(model).append(", ").append(o.samples()).append(" samples per scenario\n\n");
		md.append(table).append("\n## Diagnostics\n");
		for (Sample s : samples) {
			md.append("\n### ").append(s.scenario()).append(" #").append(s.index()).append(" (").append(s.report().total()).append(")\n");
			for (String d : s.report().diagnostics()) md.append("- ").append(d).append('\n');
		}
		EvalIo.writeString(out.resolve("summary.md"), md.toString());
		return root;
	}

	private static String catLine(ScoreReport r) {
		StringBuilder sb = new StringBuilder();
		for (Category c : r.categories()) sb.append(c.name()).append(' ').append(c.score()).append('/').append((int) c.max()).append("  ");
		return sb.toString().trim();
	}

	// ---------------------------------------------------------------- args

	private static Options parse(String[] argv) {
		List<String> args = new ArrayList<>(Arrays.asList(argv));
		String extra = System.getProperty("sightbuild.evalArgs", "").trim();
		if (!extra.isEmpty()) args.addAll(Arrays.asList(extra.split("\\s+")));
		String runId = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss"));
		int samples = 3, concurrency = 3;
		List<String> only = new ArrayList<>();
		String rescore = null, outId = null, model = "", effort = "";
		boolean recompile = false, freeze = false;
		Path config = DEFAULT_CONFIG;
		for (int i = 0; i < args.size(); i++) {
			String a = args.get(i);
			String next = i + 1 < args.size() ? args.get(i + 1) : "";
			switch (a) {
				case "--run-id" -> { runId = next; i++; }
				case "--samples" -> { samples = parseInt(next, 3); i++; }
				case "--concurrency" -> { concurrency = parseInt(next, 3); i++; }
				case "--only" -> { only.addAll(Arrays.asList(next.split(","))); i++; }
				case "--rescore" -> { rescore = next; i++; }
				case "--out" -> { outId = next; i++; }
				case "--recompile" -> recompile = true;
				case "--freeze" -> freeze = true;
				case "--config" -> { config = Path.of(next); i++; }
				case "--model" -> { model = next; i++; }
				case "--effort" -> { effort = next; i++; }
				default -> System.err.println("[eval] ignoring unknown argument " + a);
			}
		}
		return new Options(runId, samples, concurrency, only, rescore, outId, recompile, freeze, config, model, effort);
	}

	private static int parseInt(String s, int fallback) {
		if (s == null || !s.matches("\\d+")) return fallback;
		return Integer.parseInt(s);
	}
}
