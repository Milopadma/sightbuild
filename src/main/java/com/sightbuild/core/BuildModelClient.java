package com.sightbuild.core;

import java.util.concurrent.CompletableFuture;

/**
 * A model provider that turns a captured build context into a build plan.
 *
 * <p>The returned future completes with the plan, or fails with a message that is safe to show in chat.
 */
public interface BuildModelClient {
	/** live progress for the hud while a plan streams in. */
	interface ProgressListener {
		void onProgress(String stage, String detail, int charsReceived, int opsDetected, String detectedName);
	}

	CompletableFuture<BuildPlan> generate(SightbuildConfig config, BuildContext context, String userPrompt, ProgressListener listener);
}
