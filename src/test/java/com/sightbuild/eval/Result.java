package com.sightbuild.eval;

import java.util.function.Function;

/**
 * rust-style result used across the eval harness so failures travel as values instead of exceptions.
 */
public sealed interface Result<T> {
	record Ok<T>(T value) implements Result<T> {}

	record Err<T>(EvalError error) implements Result<T> {}

	/** classifies why something failed, so infra errors are never mistaken for model quality. */
	enum Kind { IO, CONFIG, INFRA, MODEL_OUTPUT }

	record EvalError(Kind kind, String message) {}

	static <T> Result<T> ok(T value) {
		return new Ok<>(value);
	}

	static <T> Result<T> err(Kind kind, String message) {
		return new Err<>(new EvalError(kind, message));
	}

	default <R> Result<R> map(Function<T, R> fn) {
		if (this instanceof Err<T> e) {
			return new Err<>(e.error());
		}
		return new Ok<>(fn.apply(((Ok<T>) this).value()));
	}
}
