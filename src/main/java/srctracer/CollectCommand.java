package srctracer;

import srctracer.tools.Jazzer;
import srctracer.tools.ToolsUtils;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The collect command, first half of the evaluation of one program version ({@link ProveCommand} is the second):
 * <ol>
 * <li>Jazzer fuzzes the Assert harness (--fuzz-harness plain: the harness without asserts) from the start inputs and
 *     continues after findings (--duration 0: no fuzzing, only the start inputs are used),
 * <li>every input (start inputs, corpus, Jazzer's findings; equal ones once) runs once on the harness without and once
 *     on the harness with asserts,
 * <li>every input is traced once; equal traces are one path.
 * </ol>
 * Output (see {@link CsvFile}):
 * <ul>
 * <li>jazzer.csv: one line about the Jazzer run (none with --duration 0). {@code finding}: assert, an exception class,
 *     timeout, oom or empty; {@code finding_ms}: time of the first finding since the start of Jazzer
 * <li>inputs.csv: one line per input, start inputs first, then in the order Jazzer found them. {@code outcome} and
 *     {@code outcome_asserts}: ok, timeout or the exception class; {@code path}: the path or why there is none:
 *     not_reached (the input does not reach the traced method), run_timeout, trace_timeout, trace_too_long, trace_error
 * <li>paths.csv: one line per path, numbered in the order of inputs.csv; written last, so it marks a complete run
 * <li>traces/&lt;path&gt;.trace.txt, functions.csv: input of ProveCommand
 * <li>corpus/, jazzer.log, crash-*, ...: files of Jazzer
 * </ul>
 */
final class CollectCommand {

    static final String PATHS_CSV = "paths.csv";
    static final String TRACES_DIR = "traces";

    private static final String START_INPUT_PREFIX = "start-";
    private static final Pattern FINDING_FILE = Pattern.compile("(crash|timeout|oom)-.*");
    private static final Pattern JAVA_EXCEPTION = Pattern.compile("== Java Exception: ([\\w.$]+)");
    private static final Pattern LIBFUZZER_ERROR = Pattern.compile("ERROR: libFuzzer: ([\\w-]+)");
    /** Status lines start with the number of executions, e.g. "#4194304	pulse  cov: 57". */
    private static final Pattern EXECUTIONS = Pattern.compile("^#(\\d+)\\s", Pattern.MULTILINE);

    /** Time Jazzer may take in addition to --duration, for its start and end. */
    private static final int JAZZER_SLACK_SECONDS = 60;
    /** Tracing is slower than the plain run, so it gets more time than --jazzer-timeout. */
    private static final int TRACE_TIMEOUT_SECONDS = 30;
    private static final int MAX_TRACE_CHARS = 1_000_000;

    /** @param foundMillis time since the start of Jazzer, null for start inputs */
    private record Input(String name, byte[] bytes, Long foundMillis) {
    }

    private static final class TracePath {
        final String id;
        final int length;
        int inputs = 0;

        TracePath(String id, int length) {
            this.id = id;
            this.length = length;
        }
    }

    private final Main.TraceArgs args;
    private final FuzzCommand.Options options;
    private final Path output;
    private final Path corpusDir;
    private final Path runtimeJar;
    private final String className;

    /** Paths by their trace, in the order they were found. */
    private final Map<String, TracePath> paths = new LinkedHashMap<>();

    private CollectCommand(Main.TraceArgs args) {
        this.args = args;
        this.options = args.fuzz();
        this.output = args.output();
        this.corpusDir = output.resolve("corpus");
        this.runtimeJar = Main.resolveRuntimeJar(false);
        this.className = args.sources().entryClassName();
    }

    static void run(Main.TraceArgs args) throws Exception {
        if (args.binary()) throw new IllegalArgumentException("--binary is not supported for collect");
        if (args.fuzz().corpus() == null) throw new IllegalArgumentException("collect needs --corpus <start inputs>");
        new CollectCommand(args).run();
    }

    private void run() throws Exception {
        Files.createDirectories(corpusDir);
        Files.createDirectories(output.resolve(TRACES_DIR));
        List<Path> classDirs = new ArrayList<>();
        try {
            Path plainDir = Main.compileToTempDir(Main.readAll(args.sources()), runtimeJar);
            classDirs.add(plainDir);
            Path assertDir = Main.compileToTempDir(Main.readAll(args.sources().withAssertVariant()), runtimeJar);
            classDirs.add(assertDir);
            TracedProgram program = new TracedProgram(args);
            Path tracedDir = program.compileInstrumented(runtimeJar);
            classDirs.add(tracedDir);

            List<Input> inputs = copyStartInputs();
            if (options.duration() > 0) inputs.addAll(fuzz(options.fuzzWithAsserts() ? assertDir : plainDir, inputs));
            runAndTrace(inputs, plainDir, assertDir, program, tracedDir);
            writePaths();
            System.out.println("Complete. " + inputs.size() + " inputs, " + paths.size() + " paths");
        } finally {
            classDirs.forEach(Main::deleteRecursive);
        }
    }

    // ---- inputs ----

    /** Copies the start inputs to Jazzer's corpus directory. */
    private List<Input> copyStartInputs() throws IOException {
        List<Input> inputs = new ArrayList<>();
        for (Path source : filesSortedByName(options.corpus())) {
            String name = START_INPUT_PREFIX + source.getFileName();
            byte[] bytes = Files.readAllBytes(source);
            Files.write(corpusDir.resolve(name), bytes);
            inputs.add(new Input(name, bytes, null));
        }
        return inputs;
    }

    /** Runs Jazzer, writes jazzer.csv and returns the inputs it found, without those equal to an earlier input. */
    private List<Input> fuzz(Path harnessDir, List<Input> startInputs) throws Exception {
        List<String> jazzerArgs = new ArrayList<>(List.of("--keep_going=" + Integer.MAX_VALUE,
                "-timeout=" + inputTimeoutSeconds()));
        if (options.seed() != null) jazzerArgs.add("-seed=" + options.seed());
        if (options.maxLen() != null) jazzerArgs.add("-max_len=" + options.maxLen());

        System.out.println("Starting Jazzer for " + options.duration() + "s ...");
        long start = System.currentTimeMillis();
        Process jazzer = Jazzer.start(className, harnessDir, corpusDir, options.duration(), output, jazzerArgs);
        try {
            if (!jazzer.waitFor(options.duration() + JAZZER_SLACK_SECONDS, TimeUnit.SECONDS)) {
                throw new IOException("Jazzer did not stop after " + options.duration() + "s");
            }
        } finally {
            if (jazzer.isAlive()) ToolsUtils.destroyProcessTree(jazzer);
        }
        long wallMillis = System.currentTimeMillis() - start;

        List<Input> findings = readFoundInputs(output, start);
        findings.removeIf(input -> !FINDING_FILE.matcher(input.name()).matches());
        String log = Files.readString(output.resolve("jazzer.log"), StandardCharsets.ISO_8859_1);
        String finding = firstFinding(log);
        if (jazzer.exitValue() != 0 && finding.isEmpty()) {
            throw new IOException("Jazzer failed with exit code " + jazzer.exitValue() + ", see jazzer.log");
        }
        Long findingMillis = findings.isEmpty() ? null : findings.get(0).foundMillis();

        List<Input> found = new ArrayList<>(findings);
        found.addAll(readFoundInputs(corpusDir, start));
        found.sort(Comparator.comparing(Input::foundMillis));
        List<Input> newInputs = withoutDuplicates(found, startInputs);

        try (CsvFile csv = CsvFile.create(output.resolve("jazzer.csv"), "finding", "finding_ms", "executions",
                "wall_ms", "exit_code", "start_inputs", "found_inputs")) {
            csv.write(finding, findingMillis, executions(log), wallMillis, jazzer.exitValue(), startInputs.size(),
                    newInputs.size());
        }
        return newInputs;
    }

    /** Files directly in {@code dir} that are not start inputs, in the order Jazzer wrote them. */
    private static List<Input> readFoundInputs(Path dir, long jazzerStart) throws IOException {
        List<Input> inputs = new ArrayList<>();
        for (Path file : filesSortedByName(dir)) {
            String name = file.getFileName().toString();
            if (name.startsWith(START_INPUT_PREFIX)) continue;
            long found = Files.getLastModifiedTime(file).toMillis() - jazzerStart;
            inputs.add(new Input(name, Files.readAllBytes(file), found));
        }
        inputs.sort(Comparator.comparing(Input::foundMillis));
        return inputs;
    }

    private static List<Input> withoutDuplicates(List<Input> found, List<Input> earlier) {
        Map<String, Input> byContent = new LinkedHashMap<>();
        for (Input input : earlier) {
            byContent.put(hex(input), input);
        }
        List<Input> result = new ArrayList<>();
        for (Input input : found) {
            if (byContent.putIfAbsent(hex(input), input) == null) result.add(input);
        }
        return result;
    }

    static String firstFinding(String jazzerLog) {
        Matcher exception = JAVA_EXCEPTION.matcher(jazzerLog);
        Matcher error = LIBFUZZER_ERROR.matcher(jazzerLog);
        boolean hasException = exception.find();
        boolean hasError = error.find();
        if (hasException && (!hasError || exception.start() < error.start())) {
            return exception.group(1).equals("java.lang.AssertionError") ? "assert" : exception.group(1);
        }
        return hasError ? error.group(1) : "";
    }

    static Long executions(String jazzerLog) {
        Long executions = null;
        Matcher status = EXECUTIONS.matcher(jazzerLog);
        while (status.find()) {
            executions = Long.parseLong(status.group(1));
        }
        return executions;
    }

    // ---- runs and traces ----

    private void runAndTrace(List<Input> inputs, Path plainDir, Path assertDir, TracedProgram program, Path tracedDir)
            throws Exception {
        try (HarnessRunner plain = new HarnessRunner(plainDir, runtimeJar, className, inputTimeoutSeconds());
             HarnessRunner withAsserts = new HarnessRunner(assertDir, runtimeJar, className, inputTimeoutSeconds());
             CsvFile csv = CsvFile.create(output.resolve("inputs.csv"), "input", "bytes_hex", "start_input", "found_ms",
                "outcome", "run_ms", "outcome_asserts", "run_asserts_ms", "path")) {
            for (Input input : inputs) {
                long start = System.currentTimeMillis();
                ReplayOutcome outcome = plain.run(input.bytes());
                long afterPlain = System.currentTimeMillis();
                ReplayOutcome outcomeAsserts = withAsserts.run(input.bytes());
                long afterAsserts = System.currentTimeMillis();
                String path = outcome.equals(ReplayOutcome.TIMEOUT)
                        ? "run_timeout"
                        : tracePath(input, program, tracedDir);
                csv.write(input.name(), hex(input), input.foundMillis() == null, input.foundMillis(),
                        outcomeName(outcome), afterPlain - start, outcomeName(outcomeAsserts),
                        afterAsserts - afterPlain, path);
            }
        }
    }

    private static String outcomeName(ReplayOutcome outcome) {
        return outcome.exception() != null ? outcome.exception() : outcome.status();
    }

    /** Traces the input and returns the id of its path (a new one for a new trace), or why it has none. */
    private String tracePath(Input input, TracedProgram program, Path tracedDir) throws IOException {
        String trace;
        try {
            byte[] bytes = HarnessRunner.callWithTimeout(TRACE_TIMEOUT_SECONDS,
                    () -> program.trace(tracedDir, runtimeJar, input.bytes(), MAX_TRACE_CHARS));
            if (bytes == null) return "not_reached";
            trace = new String(bytes, StandardCharsets.UTF_8);
        } catch (TimeoutException e) {
            return "trace_timeout";
        } catch (Exception e) {
            System.out.println("  Could not trace " + input.name() + ": " + e);
            return "trace_error";
        }
        if (trace.length() >= MAX_TRACE_CHARS) return "trace_too_long";

        TracePath path = paths.get(trace);
        if (path == null) {
            path = new TracePath("p%03d".formatted(paths.size() + 1), TraceElements.split(trace).size());
            paths.put(trace, path);
            Files.writeString(output.resolve(TRACES_DIR).resolve(Main.traceFileName(path.id, false)), trace);
        }
        path.inputs++;
        return path.id;
    }

    private void writePaths() throws IOException {
        Path unfinished = output.resolve(PATHS_CSV + ".tmp");
        try (CsvFile csv = CsvFile.create(unfinished, "path", "trace_length", "inputs")) {
            for (TracePath path : paths.values()) {
                csv.write(path.id, path.length, path.inputs);
            }
        }
        Files.move(unfinished, output.resolve(PATHS_CSV));
    }

    // ---- helpers ----

    private int inputTimeoutSeconds() {
        return options.jazzerTimeout() != null ? options.jazzerTimeout() : 5;
    }

    private static String hex(Input input) {
        return HexFormat.of().formatHex(input.bytes());
    }

    private static List<Path> filesSortedByName(Path dir) throws IOException {
        try (var stream = Files.list(dir)) {
            return stream.filter(Files::isRegularFile).sorted().toList();
        }
    }
}
