# Performance measurement

This folder contains the measurement of TeMDA's performance reported in the thesis (Section 7.3.1).

## What is measured

1. **Validation time and model size** (`ScalingBenchmark`). The bank, hospital and witness models from
   PrivacyDSLv3 are validated as they are. Then models made of 2, 4, 8, … copies of the witness model are
   validated, until one validation takes longer than the budget (120 s by default). For every model two
   times are measured:
   - *validation*: validation of the model in memory with all OCL rules (EMF `Diagnostician`),
   - *cycle*: what TeMDA does after every annotated operation, using the real `PrivacyModelRepository`:
     the model is loaded from the XMI file, saved, loaded again and validated.

   Copied objects get a suffix in their names, so that the copies are independent. The number of violations
   is reported for every size. It must be 0, which shows that copying did not change the meaning of the model.

2. **Time added by the aspects** (`OverheadBenchmark`). The Green Bank example is started in a new JVM
   many times, alternately without and with the AspectJ weaver. Without the weaver the aspects are not
   active, while the explicit TeMDA calls in the example (configuration, Data Factory) run in both modes.
   The difference of the two medians is the time added by the aspects: load-time weaving, model
   derivation, saving the model and validating it. Every run starts in an empty working folder, so the
   example's own model file is not changed.

## How to run

From the root of the TeMDA repository, in Git Bash on Windows or in a shell on Linux or macOS (JDK 21):

```
perf/run-perf.sh <path-to-PrivacyDSLv3> <path-to-BankExample/BankProject> [runs=30]
```

for example

```
perf/run-perf.sh ../PrivacyDSLv3 ../BankExample/BankProject 30
```

The script compiles PrivacyModel, TeMDA and the Green Bank example from the sources, so the results
belong to the current code. TeMDA is compiled with `-g`, because the AspectJ weaver needs the debug
information of the `@Aspect` classes. Close other programs while the measurement runs. It takes from
half an hour to a few hours, depending on the machine.

Further models, e.g. the BISIS model, can be added with `EXTRA_MODELS`:

```
EXTRA_MODELS="path/to/bisis.xmi" perf/run-perf.sh ../PrivacyDSLv3 ../BankExample/BankProject
```

## Results

The results are written to `perf/results/<date-time>/`:

- `scaling/environment.txt`: date, Java version, operating system, number of processors, heap size
- `scaling/scaling.csv`: one row per model: number of objects, size of the XMI file, number of
  violations, median, minimum and maximum of the validation and cycle times, used heap
- `overhead/overhead.csv`: one row per run of the Green Bank example
- `overhead/summary.txt`: medians and quartiles of both modes, their difference, and the average time per
  annotated operation
- `overhead/output-*.txt`: the console output of the last run in each mode

The benchmark code was written with the help of an AI assistant (Claude, Anthropic) and reviewed by the author.
The measurements reported in the thesis were run by the author on her own computer.
