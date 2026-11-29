package com.sightbuild.eval;

import com.sightbuild.core.BuildPlan;
import com.sightbuild.core.ClaudeBuildClient;
import com.sightbuild.eval.Scenarios.Kind;
import com.sightbuild.eval.Scenarios.Scenario;
import com.sightbuild.eval.VoxelScorer.ScoreReport;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** compiles the few-shot examples straight out of SYSTEM_PROMPT so a broken example can never ship. */
class PromptExamplesTest {

	/** the json object that follows the given marker in the system prompt, matched by brace depth. */
	static String example(String marker) {
		String p = ClaudeBuildClient.systemPrompt();
		int start = p.indexOf('{', p.indexOf(marker));
		int depth = 0;
		for (int i = start; i < p.length(); i++) {
			char c = p.charAt(i);
			if (c == '{') depth++;
			if (c == '}' && --depth == 0) return p.substring(start, i + 1);
		}
		return "";
	}

	private static BuildPlan plan(String json) {
		Result<BuildPlan> r = EvalRunner.parsePlan(json);
		assertInstanceOf(Result.Ok.class, r);
		return ((Result.Ok<BuildPlan>) r).value();
	}

	private static double cat(ScoreReport r, String name) {
		return r.categories().stream().filter(c -> c.name().equals(name)).findFirst().map(VoxelScorer.Category::score).orElse(-1.0);
	}

	@Test
	void example1CottageIsGroundedCompoundAndDetailed() {
		Scenario sc = Scenarios.flat("example_cottage", "cozy cottage", Kind.COTTAGE, Map.of());
		ScoreReport r = VoxelScorer.score(sc, plan(example("EXAMPLE 1")), 1024, 10);
		EvalIo.writePng(IsoRenderer.render(sc.terrain(), r.blocks(), r.cutawayY(), "prompt example 1", r.stats().toString()), Path.of("build/eval-test/example1.png"));
		assertTrue((int) r.stats().get("blocks") < 700, r.stats().toString());
		assertEquals(0, r.stats().get("clippedOutOfRange"));
		assertEquals(0, r.stats().get("floatingBlocks"), r.diagnostics().toString());
		assertEquals(0, r.stats().get("unsupportedAttachables"), r.diagnostics().toString());
		assertTrue(cat(r, "function") >= 29, r.diagnostics().toString());
		assertTrue(cat(r, "aesthetic") >= 22, cat(r, "aesthetic") + " " + r.stats() + " " + r.diagnostics());
	}

	@Test
	void example2BridgeCrossesWithArchesAndTexture() {
		Scenario sc = Scenarios.bridgeNs();
		ScoreReport r = VoxelScorer.score(sc, plan(example("EXAMPLE 2")), 1024, 10);
		EvalIo.writePng(IsoRenderer.render(sc.terrain(), r.blocks(), r.cutawayY(), "prompt example 2", r.stats().toString()), Path.of("build/eval-test/example2.png"));
		assertEquals(true, r.stats().get("bridgeCrossed"), r.diagnostics().toString());
		assertEquals(0, r.stats().get("floatingBlocks"), r.diagnostics().toString());
		assertEquals(0, r.stats().get("unsupportedAttachables"), r.diagnostics().toString());
		assertTrue((double) r.stats().get("legacyTotal") >= 95, r.stats() + " " + r.diagnostics());
		assertTrue(cat(r, "aesthetic") >= 20, cat(r, "aesthetic") + " " + r.stats() + " " + r.diagnostics());
	}
}
