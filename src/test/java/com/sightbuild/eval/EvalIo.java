package com.sightbuild.eval;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

/**
 * the single boundary where jdk checked io exceptions are converted into {@link Result} values.
 * the jdk file and image apis cannot be called without catching IOException, so this is the only
 * place in the harness that does so; everything else consumes results.
 */
final class EvalIo {
	private EvalIo() {}

	static Result<String> readString(Path path) {
		if (!Files.isRegularFile(path)) {
			return Result.err(Result.Kind.IO, "file not found: " + path);
		}
		try {
			return Result.ok(Files.readString(path));
		} catch (IOException e) {
			return Result.err(Result.Kind.IO, "could not read " + path + ": " + e.getMessage());
		}
	}

	static Result<String> readResource(String name) {
		var in = EvalIo.class.getClassLoader().getResourceAsStream(name);
		if (in == null) {
			return Result.err(Result.Kind.IO, "classpath resource not found: " + name);
		}
		try (in) {
			return Result.ok(new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8));
		} catch (IOException e) {
			return Result.err(Result.Kind.IO, "could not read resource " + name + ": " + e.getMessage());
		}
	}

	static Result<Path> writeString(Path path, String content) {
		Result<Path> dirs = ensureParent(path);
		if (dirs instanceof Result.Err<Path> e) {
			return e;
		}
		try {
			return Result.ok(Files.writeString(path, content));
		} catch (IOException e) {
			return Result.err(Result.Kind.IO, "could not write " + path + ": " + e.getMessage());
		}
	}

	static Result<Path> writePng(BufferedImage image, Path path) {
		Result<Path> dirs = ensureParent(path);
		if (dirs instanceof Result.Err<Path> e) {
			return e;
		}
		try {
			ImageIO.write(image, "png", path.toFile());
			return Result.ok(path);
		} catch (IOException e) {
			return Result.err(Result.Kind.IO, "could not write png " + path + ": " + e.getMessage());
		}
	}

	static Result<Path> copy(Path from, Path to) {
		Result<Path> dirs = ensureParent(to);
		if (dirs instanceof Result.Err<Path> e) {
			return e;
		}
		try {
			return Result.ok(Files.copy(from, to, StandardCopyOption.REPLACE_EXISTING));
		} catch (IOException e) {
			return Result.err(Result.Kind.IO, "could not copy " + from + ": " + e.getMessage());
		}
	}

	static Result<java.util.List<Path>> list(Path dir, String suffix) {
		if (!Files.isDirectory(dir)) {
			return Result.err(Result.Kind.IO, "directory not found: " + dir);
		}
		try (var stream = Files.list(dir)) {
			return Result.ok(stream.filter(p -> p.getFileName().toString().endsWith(suffix)).sorted().toList());
		} catch (IOException e) {
			return Result.err(Result.Kind.IO, "could not list " + dir + ": " + e.getMessage());
		}
	}

	private static Result<Path> ensureParent(Path path) {
		Path parent = path.toAbsolutePath().getParent();
		if (parent == null) {
			return Result.ok(path);
		}
		try {
			Files.createDirectories(parent);
			return Result.ok(parent);
		} catch (IOException e) {
			return Result.err(Result.Kind.IO, "could not create " + parent + ": " + e.getMessage());
		}
	}
}
