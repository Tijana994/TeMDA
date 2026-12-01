package perf;

import java.io.IOException;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.stream.Stream;

/**
 * Measures how much time the TeMDA aspects add to a run of an application.
 *
 * The same application (e.g. the Green Bank example) is started in a new JVM many times, alternately
 * without the AspectJ weaver (the aspects are not active) and with it (TeMDA derives the privacy model
 * and validates it after every annotated operation). The wall-clock time of every run is measured.
 * Explicit TeMDA calls in the application (configuration, Data Factory) run in both modes, so the
 * difference between the two medians is the time added by the aspects: load-time weaving, model
 * derivation, saving the model and validating it.
 *
 * Every run starts in an empty working folder, so every run builds its model from scratch and the
 * project's own model file is not changed.
 *
 * Usage:
 *   java perf.OverheadBenchmark <outDir> <runs> <aspectjweaver.jar> <classpath> <mainClass> [warmupRuns=2]
 */
public final class OverheadBenchmark {

	private OverheadBenchmark() {
	}

	private static final class Run {
		final int index;
		final String mode;
		final double ms;
		final int validations;
		final int exitCode;

		Run(int index, String mode, double ms, int validations, int exitCode) {
			this.index = index;
			this.mode = mode;
			this.ms = ms;
			this.validations = validations;
			this.exitCode = exitCode;
		}
	}

	public static void main(String[] args) throws Exception {
		if (args.length < 5) {
			System.err.println("Usage: java perf.OverheadBenchmark <outDir> <runs> <aspectjweaver.jar> <classpath> <mainClass> [warmupRuns]");
			System.exit(2);
		}
		Path outDir = Paths.get(args[0]).toAbsolutePath();
		int runs = Integer.parseInt(args[1]);
		String weaver = args[2];
		String classpath = args[3];
		String mainClass = args[4];
		int warmup = args.length > 5 ? Integer.parseInt(args[5]) : 2;
		Files.createDirectories(outDir);
		String java = Paths.get(System.getProperty("java.home"), "bin", "java").toString();

		List<Run> results = new ArrayList<>();
		for (int i = 0; i < warmup + runs; i++) {
			// the order of the two modes alternates, so that a slow drift of the machine affects both equally
			String[] modes = i % 2 == 0 ? new String[] { "without-aspects", "with-aspects" } : new String[] { "with-aspects", "without-aspects" };
			for (String mode : modes) {
				Run run = runOnce(i, mode, java, weaver, classpath, mainClass, outDir);
				System.out.printf(Locale.ROOT, "%-8s run %2d %-16s %9.0f ms, %3d validations%n",
						i < warmup ? "warm-up" : "measured", i < warmup ? i + 1 : i - warmup + 1, mode, run.ms, run.validations);
				if (run.exitCode != 0) {
					System.err.println("The application ended with exit code " + run.exitCode + ", see " + outDir.resolve("output-" + mode + ".txt"));
				}
				if (i >= warmup) {
					results.add(run);
				}
			}
		}
		write(outDir, results);
	}

	private static Run runOnce(int index, String mode, String java, String weaver, String classpath, String mainClass, Path outDir)
			throws IOException, InterruptedException {
		Path work = outDir.resolve("work-" + mode);
		deleteRecursively(work);
		Files.createDirectories(work.resolve("model"));
		Path output = work.resolve("output.txt");

		List<String> command = new ArrayList<>();
		command.add(java);
		if (mode.equals("with-aspects")) {
			command.add("-javaagent:" + weaver);
		}
		command.add("--add-opens");
		command.add("java.base/java.lang=ALL-UNNAMED");
		command.add("-cp");
		command.add(classpath);
		command.add(mainClass);

		ProcessBuilder builder = new ProcessBuilder(command).directory(work.toFile()).redirectErrorStream(true)
				.redirectOutput(output.toFile());
		long start = System.nanoTime();
		Process process = builder.start();
		int exitCode = process.waitFor();
		double ms = (System.nanoTime() - start) / 1e6;

		int validations = 0;
		for (String line : Files.readAllLines(output, StandardCharsets.UTF_8)) {
			if (line.startsWith("Model is valid.") || line.startsWith("Validation failed with errors:")) {
				validations++;
			}
		}
		Files.copy(output, outDir.resolve("output-" + mode + ".txt"), StandardCopyOption.REPLACE_EXISTING);
		return new Run(index, mode, ms, validations, exitCode);
	}

	private static void write(Path outDir, List<Run> results) throws IOException {
		try (PrintWriter csv = new PrintWriter(Files.newBufferedWriter(outDir.resolve("overhead.csv"), StandardCharsets.UTF_8))) {
			csv.println("run,mode,ms,validations,exit_code");
			for (Run run : results) {
				csv.printf(Locale.ROOT, "%d,%s,%.1f,%d,%d%n", run.index, run.mode, run.ms, run.validations, run.exitCode);
			}
		}
		List<String> summary = new ArrayList<>();
		summary.add("java: " + System.getProperty("java.vendor") + " " + System.getProperty("java.version"));
		summary.add("os: " + System.getProperty("os.name") + " " + System.getProperty("os.version") + " " + System.getProperty("os.arch"));
		summary.add("processors: " + Runtime.getRuntime().availableProcessors());
		summary.add("");
		summary.add("mode              runs   median_ms     q1_ms     q3_ms    min_ms    max_ms  validations");
		double[] medians = new double[2];
		int[] validations = new int[2];
		String[] modes = { "without-aspects", "with-aspects" };
		for (int m = 0; m < 2; m++) {
			String mode = modes[m];
			List<Double> times = new ArrayList<>();
			int count = -1;
			for (Run run : results) {
				if (run.mode.equals(mode)) {
					times.add(run.ms);
					count = run.validations;
				}
			}
			Collections.sort(times);
			medians[m] = quantile(times, 0.5);
			validations[m] = count;
			summary.add(String.format(Locale.ROOT, "%-16s %5d %11.0f %9.0f %9.0f %9.0f %9.0f %11d", mode, times.size(),
					medians[m], quantile(times, 0.25), quantile(times, 0.75), times.get(0), times.get(times.size() - 1), count));
		}
		double overhead = medians[1] - medians[0];
		int added = validations[1] - validations[0];
		summary.add("");
		summary.add(String.format(Locale.ROOT, "difference of the medians: %.0f ms (%.1f times the run without aspects)", overhead,
				medians[1] / medians[0]));
		if (added > 0) {
			summary.add(String.format(Locale.ROOT, "validations added by the aspects: %d, on average %.0f ms per annotated operation", added,
					overhead / added));
		}
		Files.write(outDir.resolve("summary.txt"), summary, StandardCharsets.UTF_8);
		summary.forEach(System.out::println);
	}

	private static double quantile(List<Double> sorted, double q) {
		double position = q * (sorted.size() - 1);
		int lower = (int) Math.floor(position);
		int upper = (int) Math.ceil(position);
		return sorted.get(lower) + (sorted.get(upper) - sorted.get(lower)) * (position - lower);
	}

	private static void deleteRecursively(Path path) throws IOException {
		if (!Files.exists(path)) {
			return;
		}
		try (Stream<Path> walk = Files.walk(path)) {
			for (Path p : (Iterable<Path>) walk.sorted(Comparator.reverseOrder())::iterator) {
				Files.delete(p);
			}
		}
	}
}
