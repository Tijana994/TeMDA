package perf;

import java.io.IOException;
import java.io.PrintWriter;
import java.lang.management.ManagementFactory;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import org.eclipse.emf.common.util.Diagnostic;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EAttribute;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.ecore.EStructuralFeature;
import org.eclipse.emf.ecore.resource.Resource;
import org.eclipse.emf.ecore.resource.ResourceSet;
import org.eclipse.emf.ecore.resource.impl.ResourceSetImpl;
import org.eclipse.emf.ecore.util.Diagnostician;
import org.eclipse.emf.ecore.util.EcoreUtil.Copier;
import org.eclipse.emf.ecore.xmi.impl.XMIResourceFactoryImpl;

import privacyModel.PrivacyModelPackage;
import privacyModel.PrivacyPolicy;
import utility.LogOutput;
import utility.PrivacyModelRepository;
import utility.ProjectConfiguration.Configuration;
import utility.validation.Validation;

/**
 * Measures how long TeMDA validation takes and how this time grows with the size of the privacy model.
 *
 * Two times are measured for every model:
 *  - validation: Diagnostician validation of the model that is already in memory (all OCL rules)
 *  - cycle: what TeMDA does after every annotated operation, using the real PrivacyModelRepository:
 *    the model is loaded from the XMI file, saved, loaded again and validated
 *
 * Larger models are made by copying the contents of a base model (e.g. the witness model) several times.
 * Copied objects get a suffix in their names, so the copies are independent of each other.
 * The number of violations is reported for every size, so it can be checked that copying did not break the model.
 *
 * Usage:
 *   java perf.ScalingBenchmark <base.xmi> <outDir> [maxCopies=256] [reps=10] [budgetSeconds=120] [reference.xmi ...]
 *
 * The reference models (e.g. the bank and hospital models) are measured as they are, without copying.
 * Doubling of the number of copies stops when the median validation time of a size exceeds the budget.
 * Each size is measured with 3 warm-up runs and the given number of repetitions. When a single validation
 * takes more than 2 s, 1 warm-up run and at most 3 repetitions are used, and over 20 s a single run.
 */
public final class ScalingBenchmark {

	private static final int WARMUP = 3;

	private ScalingBenchmark() {
	}

	public static void main(String[] args) throws Exception {
		if (args.length < 2) {
			System.err.println("Usage: java perf.ScalingBenchmark <base.xmi> <outDir> [maxCopies] [reps] [budgetSeconds] [reference.xmi ...]");
			System.exit(2);
		}
		Path base = Paths.get(args[0]).toAbsolutePath();
		Path outDir = Paths.get(args[1]).toAbsolutePath();
		int maxCopies = args.length > 2 ? Integer.parseInt(args[2]) : 256;
		int reps = args.length > 3 ? Integer.parseInt(args[3]) : 10;
		double budgetMs = (args.length > 4 ? Double.parseDouble(args[4]) : 120) * 1000;
		List<Path> references = new ArrayList<>();
		for (int i = 5; i < args.length; i++) {
			references.add(Paths.get(args[i]).toAbsolutePath());
		}
		Files.createDirectories(outDir);

		// TeMDA messages ("Model is valid." etc.) go to a file, so that console output does not affect the times
		Configuration.setLogOutput(LogOutput.FILE);
		Configuration.setLogFilePath(outDir.resolve("temda-messages.log").toString());
		new Validation(); // registers the OCL delegates, as TeMDA does
		// the first validations in a JVM also parse the OCL rules and compile the code, so they are not measured
		PrivacyPolicy warmupModel = load(base);
		for (int i = 0; i < 5; i++) {
			Diagnostician.INSTANCE.validate(warmupModel);
		}

		writeEnvironment(outDir.resolve("environment.txt"), base, maxCopies, reps, budgetMs);

		Path csv = outDir.resolve("scaling.csv");
		try (PrintWriter out = new PrintWriter(Files.newBufferedWriter(csv, StandardCharsets.UTF_8))) {
			out.println("model,copies,objects,xmi_kb,violations,validation_median_ms,validation_min_ms,validation_max_ms,cycle_median_ms,cycle_min_ms,cycle_max_ms,heap_mb,reps");

			for (Path reference : references) {
				Path copy = outDir.resolve("reference-" + reference.getFileName());
				Files.copy(reference, copy, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
				measure(reference.getFileName().toString(), 1, load(copy), copy, reps, out);
			}

			for (int copies = 1; copies <= maxCopies; copies *= 2) {
				PrivacyPolicy model = load(base);
				replicate(model, copies);
				Path file = outDir.resolve("scaled-" + copies + ".xmi");
				save(model, file);
				Row row = measure(base.getFileName().toString(), copies, model, file, reps, out);
				Files.deleteIfExists(file);
				if (row.validationMedian > budgetMs) {
					System.out.printf(Locale.ROOT, "Stopping: median validation time %.0f ms exceeds the budget of %.0f ms%n",
							row.validationMedian, budgetMs);
					break;
				}
			}
		}
		System.out.println("Results written to " + csv);
	}

	private static final class Row {
		double validationMedian;
	}

	private static Row measure(String label, int copies, PrivacyPolicy model, Path file, int reps, PrintWriter out) {
		int objects = countObjects(model);
		long bytes = file.toFile().length();
		long probeStart = System.nanoTime();
		int violations = countViolations(Diagnostician.INSTANCE.validate(model));
		double probeMs = (System.nanoTime() - probeStart) / 1e6;

		// fewer repetitions for large models, where a single validation already takes many seconds
		int warmup = WARMUP;
		if (probeMs > 20_000) {
			warmup = 0;
			reps = 1;
		} else if (probeMs > 2_000) {
			warmup = 1;
			reps = Math.min(reps, 3);
		}

		// validation of the model in memory
		for (int i = 0; i < warmup; i++) {
			Diagnostician.INSTANCE.validate(model);
		}
		List<Double> validation = new ArrayList<>();
		for (int i = 0; i < reps; i++) {
			long start = System.nanoTime();
			Diagnostician.INSTANCE.validate(model);
			validation.add((System.nanoTime() - start) / 1e6);
		}
		double heapMb = usedHeapMb();

		// the cycle TeMDA runs after every annotated operation
		Configuration.setXmlPath(file.toUri().toString());
		for (int i = 0; i < warmup; i++) {
			cycle();
		}
		List<Double> cycle = new ArrayList<>();
		for (int i = 0; i < reps; i++) {
			long start = System.nanoTime();
			cycle();
			cycle.add((System.nanoTime() - start) / 1e6);
		}

		Row row = new Row();
		row.validationMedian = median(validation);
		out.printf(Locale.ROOT, "%s,%d,%d,%.1f,%d,%.1f,%.1f,%.1f,%.1f,%.1f,%.1f,%.0f,%d%n",
				label, copies, objects, bytes / 1024.0, violations,
				median(validation), Collections.min(validation), Collections.max(validation),
				median(cycle), Collections.min(cycle), Collections.max(cycle), heapMb, reps);
		out.flush();
		System.out.printf(Locale.ROOT, "%-28s copies=%4d objects=%7d violations=%3d validation=%9.1f ms cycle=%9.1f ms%n",
				label, copies, objects, violations, median(validation), median(cycle));
		return row;
	}

	/** Load, save, load again and validate, exactly as PrivacyModelRepository does after an annotated operation. */
	private static void cycle() {
		PrivacyModelRepository repo = new PrivacyModelRepository();
		PrivacyPolicy model = repo.getModel();
		repo.saveModel(model);
	}

	/** Adds copies-1 copies of everything the root contains in its many-valued containment references. */
	@SuppressWarnings("unchecked")
	static void replicate(EObject root, int copies) {
		Map<EReference, List<EObject>> originals = new LinkedHashMap<>();
		for (EReference reference : root.eClass().getEAllContainments()) {
			if (reference.isMany()) {
				originals.put(reference, new ArrayList<>((List<EObject>) root.eGet(reference)));
			}
		}
		for (int i = 1; i < copies; i++) {
			Copier copier = new Copier();
			Map<EReference, Collection<EObject>> copied = new LinkedHashMap<>();
			for (Map.Entry<EReference, List<EObject>> entry : originals.entrySet()) {
				copied.put(entry.getKey(), copier.copyAll(entry.getValue()));
			}
			copier.copyReferences();
			copyDerivedAttributes(copier);
			for (EObject copy : copier.values()) {
				rename(copy, "_c" + i);
			}
			for (Map.Entry<EReference, Collection<EObject>> entry : copied.entrySet()) {
				((List<EObject>) root.eGet(entry.getKey())).addAll(entry.getValue());
			}
		}
	}

	/**
	 * EcoreUtil.Copier skips derived attributes. Some of them are stored in the XMI file (e.g. Principal.age),
	 * so they are copied here, otherwise the copies would differ from the originals.
	 */
	private static void copyDerivedAttributes(Copier copier) {
		for (Map.Entry<EObject, EObject> entry : copier.entrySet()) {
			EObject original = entry.getKey();
			EObject copy = entry.getValue();
			for (EAttribute attribute : original.eClass().getEAllAttributes()) {
				if (attribute.isDerived() && attribute.isChangeable() && !attribute.isTransient() && !attribute.isVolatile()
						&& original.eIsSet(attribute)) {
					copy.eSet(attribute, original.eGet(attribute));
				}
			}
		}
	}

	private static void rename(EObject object, String suffix) {
		for (EAttribute attribute : object.eClass().getEAllAttributes()) {
			boolean nameOrId = "name".equals(attribute.getName()) || attribute.isID();
			if (nameOrId && !attribute.isMany() && attribute.getEAttributeType().getInstanceClass() == String.class) {
				Object value = object.eGet(attribute);
				if (value != null) {
					object.eSet(attribute, value + suffix);
				}
			}
		}
	}

	static PrivacyPolicy load(Path file) {
		PrivacyModelPackage.eINSTANCE.eClass();
		ResourceSet resourceSet = new ResourceSetImpl();
		resourceSet.getResourceFactoryRegistry().getExtensionToFactoryMap().put("xmi", new XMIResourceFactoryImpl());
		resourceSet.getPackageRegistry().put(PrivacyModelPackage.eNS_URI, PrivacyModelPackage.eINSTANCE);
		Resource resource = resourceSet.getResource(URI.createFileURI(file.toString()), true);
		return (PrivacyPolicy) resource.getContents().get(0);
	}

	static void save(EObject model, Path file) throws IOException {
		ResourceSet resourceSet = new ResourceSetImpl();
		resourceSet.getResourceFactoryRegistry().getExtensionToFactoryMap().put("xmi", new XMIResourceFactoryImpl());
		Resource resource = resourceSet.createResource(URI.createFileURI(file.toString()));
		resource.getContents().add(model);
		resource.save(Collections.emptyMap());
	}

	private static int countObjects(EObject root) {
		int count = 1;
		for (Iterator<EObject> it = root.eAllContents(); it.hasNext(); it.next()) {
			count++;
		}
		return count;
	}

	private static int countViolations(Diagnostic diagnostic) {
		int count = 0;
		for (Diagnostic child : diagnostic.getChildren()) {
			if (child.getSeverity() >= Diagnostic.WARNING) {
				count++;
			}
			count += countViolations(child);
		}
		return count;
	}

	private static double median(List<Double> values) {
		List<Double> sorted = new ArrayList<>(values);
		Collections.sort(sorted);
		int n = sorted.size();
		return n % 2 == 1 ? sorted.get(n / 2) : (sorted.get(n / 2 - 1) + sorted.get(n / 2)) / 2;
	}

	private static double usedHeapMb() {
		System.gc();
		return ManagementFactory.getMemoryMXBean().getHeapMemoryUsage().getUsed() / (1024.0 * 1024.0);
	}

	private static void writeEnvironment(Path file, Path base, int maxCopies, int reps, double budgetMs) throws IOException {
		List<String> lines = new ArrayList<>();
		lines.add("date: " + java.time.LocalDateTime.now());
		lines.add("java: " + System.getProperty("java.vendor") + " " + System.getProperty("java.version"));
		lines.add("vm: " + System.getProperty("java.vm.name") + " " + System.getProperty("java.vm.version"));
		lines.add("os: " + System.getProperty("os.name") + " " + System.getProperty("os.version") + " " + System.getProperty("os.arch"));
		lines.add("processors: " + Runtime.getRuntime().availableProcessors());
		lines.add("max heap MB: " + Runtime.getRuntime().maxMemory() / (1024 * 1024));
		lines.add("jvm args: " + ManagementFactory.getRuntimeMXBean().getInputArguments());
		lines.add("base model: " + base);
		lines.add("max copies: " + maxCopies + ", repetitions: " + reps + ", warm-up: " + WARMUP
				+ " (3 repetitions and 1 warm-up when one validation takes over 2 s, 1 repetition and no warm-up over 20 s)"
				+ ", budget ms: " + budgetMs);
		Files.write(file, lines, StandardCharsets.UTF_8);
	}
}
