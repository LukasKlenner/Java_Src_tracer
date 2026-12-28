package srctracer;

import srctracer.tools.KeY;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The prove command, second half of the evaluation of one program version. Verifies the paths {@link CollectCommand}
 * wrote to the output directory (-o): one KeY proof per path, then one multi-trace proof over the same trace files
 * (or only one of the two, --proof-mode). One proof runs at a time, and an open proof does not stop the others. It
 * runs in its own JVM, so endless loops left over from collect cannot slow the proofs down.
 * <p>
 * The proofs per path all run one after another in one KeY process ({@link KeY#KeY(List, String, Path)}), so only the
 * first one pays the start and warm-up of the JVM, as the multi-trace proof does. The time of the process that is not
 * spent in a proof (JVM start) counts to the startup of the first proof, so the wall times add up to the time of the
 * process. A proof that exceeds --key-timeout has the wall time of the limit.
 * <p>
 * In both modes, KeY applies --key-timeout to loading and auto mode of a proof, not to the start of its JVM (see
 * {@link KeY}).
 * <p>
 * Paths whose run ends because the JVM ran out of a resource ({@link #RESOURCE_ERRORS}, e.g. a stack overflow of an
 * endless recursion) are not retraced: KeY's model of Java has no such limits, so these traces cannot be retraced (and
 * they are often very long). They get a per_trace line with the status not_retraced, and the multi-trace proof covers
 * only the other paths.
 * <p>
 * proofs.csv gets one line per proof. If the command is started again, the proofs listed there are skipped, except
 * those with key_error (e.g. KeY was killed by an interrupt); their last line counts.
 * <ul>
 * <li>{@code mode}: per_trace or multi_trace; {@code path}: the path, or "all" for multi_trace
 * <li>{@code status}: closed, open (a finding), no result (step_limit, key_timeout, key_error) or not_retraced (no
 *     proof, see above; the time columns are 0 or empty)
 * <li>{@code wall_ms} = {@code startup_ms} (loading and saving, and the JVM start for multi_trace and the first per_trace
 *     proof) + {@code automode_ms}, which includes
 *     {@code z3_ms}. After a timeout, automode_ms and startup_ms are empty, and so is z3_ms if the KeY process had
 *     to be killed
 * <li>{@code z3_answer}: z3's answer on the goal KeY stopped at: sat, unknown, timeout or error
 * <li>{@code paths}, {@code trace_length}, {@code prefix_tree_nodes}: number of traces of the proof, the sum of their
 *     lengths and the size of their prefix tree
 * </ul>
 */
final class ProveCommand {

    private static final String PER_TRACE = "per_trace";
    private static final String MULTI_TRACE = "multi_trace";
    private static final String ALL_PATHS = "all";
    private static final String NOT_RETRACED = "not_retraced";

    /** Outcomes (exception classes in inputs.csv) of runs that ended because the JVM ran out of a resource. */
    static final Set<String> RESOURCE_ERRORS = Set.of("java.lang.StackOverflowError", "java.lang.OutOfMemoryError");

    private static final Pattern STEP_LIMIT = Pattern.compile("(\"MaximumNumberOfAutomaticApplications\" : )(\\d+)");

    private final FuzzCommand.Options options;
    private final Path output;
    private final TracedProgram program;
    /** The paths to retrace, in the order of paths.csv. */
    private final List<String> paths = new ArrayList<>();
    /** The paths with a run that ended with one of {@link #RESOURCE_ERRORS}. */
    private final List<String> notRetraced = new ArrayList<>();
    private final Set<String> finishedProofs = new HashSet<>();

    private ProveCommand(Main.TraceArgs args) throws IOException {
        this.options = args.fuzz();
        this.output = args.output();
        this.program = new TracedProgram(args);
        Path pathsCsv = output.resolve(CollectCommand.PATHS_CSV);
        if (!Files.exists(pathsCsv)) throw new IllegalArgumentException("No complete output of collect in " + output);
        Set<String> resourceErrorPaths = new HashSet<>();
        for (String[] row : CsvFile.readRows(output.resolve("inputs.csv"))) {
            // outcome, outcome_asserts, path
            if (RESOURCE_ERRORS.contains(row[4]) || RESOURCE_ERRORS.contains(row[6])) resourceErrorPaths.add(row[8]);
        }
        for (String[] row : CsvFile.readRows(pathsCsv)) {
            (resourceErrorPaths.contains(row[0]) ? notRetraced : paths).add(row[0]);
        }
    }

    static void run(Main.TraceArgs args) throws Exception {
        new ProveCommand(args).run();
    }

    private void run() throws Exception {
        Path proofsCsv = output.resolve("proofs.csv");
        for (String[] row : CsvFile.readRows(proofsCsv)) {
            if (!row[2].equals(KeY.ProofStatus.KEY_ERROR.name().toLowerCase())) {
                finishedProofs.add(row[0] + " " + row[1]);
            }
        }
        try (CsvFile csv = CsvFile.append(proofsCsv, "mode", "path", "status", "open_goals", "nodes", "wall_ms",
                "startup_ms", "automode_ms", "z3_ms", "z3_answer", "paths", "trace_length", "prefix_tree_nodes")) {
            if (options.multiTrace() == null || !options.multiTrace()) {
                writeNotRetraced(csv);
                provePerTrace(csv);
            }
            if ((options.multiTrace() == null || options.multiTrace()) && !paths.isEmpty()) {
                prove(MULTI_TRACE, ALL_PATHS, paths, csv);
            }
        }
    }

    /**
     * Runs the multi-trace proof over the traces of {@code provenPaths}. Its time limit (--key-timeout) and its limit
     * of rule applications grow with the number of paths, so both modes have the same budget per path.
     */
    private void prove(String mode, String name, List<String> provenPaths, CsvFile csv) throws Exception {
        if (finishedProofs.contains(mode + " " + name)) return;
        Path dir = output.resolve("proofs").resolve(mode + "-" + name);
        Main.deleteRecursive(dir); // left by an interrupted proof
        Path tracesDir = Files.createDirectories(dir.resolve(CollectCommand.TRACES_DIR));

        List<List<String>> traces = new ArrayList<>();
        for (String path : provenPaths) {
            String fileName = Main.traceFileName(path, false);
            Path trace = output.resolve(CollectCommand.TRACES_DIR).resolve(fileName);
            Files.copy(trace, tracesDir.resolve(fileName));
            traces.add(TraceElements.split(Files.readString(trace)));
        }

        KeY key = new KeY(dir.resolve("proof.key"), options.keyMemory());
        Integer timeout = options.keyTimeout() == null ? null : options.keyTimeout() * provenPaths.size();
        KeY.ProofResult result;
        long start = System.currentTimeMillis();
        try {
            program.createProofObligation(dir, tracesDir);
            multiplyStepLimit(dir.resolve("proof.key"), provenPaths.size());
            start = System.currentTimeMillis();
            key.run(timeout);
            result = key.readProofResult();
        } catch (Exception e) {
            System.out.println("  Could not run KeY: " + e);
            result = TraceVerifier.KEY_ERROR;
        }
        long wallMillis = System.currentTimeMillis() - start;

        Long automode = result.automodeMillis();
        int traceLength = 0;
        for (List<String> trace : traces) {
            traceLength += trace.size();
        }
        csv.write(mode, name, result.status().name().toLowerCase(), result.openGoals(), result.nodes(), wallMillis,
                automode == null ? null : wallMillis - automode, automode, result.z3Millis(), z3Answer(result.smt()),
                provenPaths.size(), traceLength, TraceElements.prefixTreeNodes(traces));
        TraceVerifier.print(mode + " " + name, result);
    }

    /** A per_trace line without a proof for each path that is not retraced. */
    private void writeNotRetraced(CsvFile csv) throws IOException {
        for (String path : notRetraced) {
            if (finishedProofs.contains(PER_TRACE + " " + path)) continue;
            Path trace = output.resolve(CollectCommand.TRACES_DIR).resolve(Main.traceFileName(path, false));
            int traceLength = TraceElements.split(Files.readString(trace)).size();
            csv.write(PER_TRACE, path, NOT_RETRACED, null, null, 0, 0, 0, 0, "", 1, traceLength, traceLength);
            System.out.println("  " + PER_TRACE + " " + path + ": not retraced (run ends with a resource error)");
        }
    }

    /** The per-trace proofs of all paths without a result, in one KeY process. */
    private void provePerTrace(CsvFile csv) throws Exception {
        List<String> batchPaths = new ArrayList<>();
        List<Path> proofFiles = new ArrayList<>();
        List<Integer> traceLengths = new ArrayList<>();
        for (String path : paths) {
            if (finishedProofs.contains(PER_TRACE + " " + path)) continue;
            Path dir = output.resolve("proofs").resolve(PER_TRACE + "-" + path);
            Main.deleteRecursive(dir); // left by an interrupted proof
            Path tracesDir = Files.createDirectories(dir.resolve(CollectCommand.TRACES_DIR));
            String fileName = Main.traceFileName(path, false);
            Path trace = output.resolve(CollectCommand.TRACES_DIR).resolve(fileName);
            Files.copy(trace, tracesDir.resolve(fileName));
            program.createProofObligation(dir, tracesDir);
            batchPaths.add(path);
            proofFiles.add(dir.resolve("proof.key"));
            traceLengths.add(TraceElements.split(Files.readString(trace)).size());
        }
        if (batchPaths.isEmpty()) return;

        KeY key = new KeY(proofFiles, options.keyMemory(), output.resolve("proofs").resolve(PER_TRACE + ".log"));
        long start = System.currentTimeMillis();
        try {
            key.run(options.keyTimeout());
        } catch (Exception e) {
            System.out.println("  Could not run KeY: " + e);
        }
        long processMillis = System.currentTimeMillis() - start;

        List<KeY.ProofResult> results = new ArrayList<>();
        List<Long> wallMillis = new ArrayList<>();
        long inProofs = 0;
        for (Path file : proofFiles) {
            KeY.ProofResult result = key.readProofResult(file);
            Long load = result.loadMillis();
            Long wall = null;
            if (result.status() == KeY.ProofStatus.KEY_TIMEOUT) {
                wall = options.keyTimeout() == null ? null : options.keyTimeout() * 1000L;
            } else if (load != null && result.automodeMillis() != null) {
                wall = load + result.automodeMillis();
            }
            results.add(result);
            wallMillis.add(wall);
            if (wall != null) inProofs += wall;
        }
        if (wallMillis.get(0) != null) wallMillis.set(0, wallMillis.get(0) + Math.max(0, processMillis - inProofs));

        for (int i = 0; i < batchPaths.size(); i++) {
            KeY.ProofResult result = results.get(i);
            Long wall = wallMillis.get(i);
            Long automode = result.automodeMillis();
            csv.write(PER_TRACE, batchPaths.get(i), result.status().name().toLowerCase(), result.openGoals(),
                    result.nodes(), wall, wall == null || automode == null ? null : wall - automode, automode,
                    result.z3Millis(), z3Answer(result.smt()), 1, traceLengths.get(i),
                    traceLengths.get(i));
            TraceVerifier.print(PER_TRACE + " " + batchPaths.get(i), result);
        }
    }

    private static void multiplyStepLimit(Path proofFile, int factor) throws IOException {
        Matcher limit = STEP_LIMIT.matcher(Files.readString(proofFile));
        if (!limit.find()) throw new IOException("No step limit in " + proofFile);
        long newLimit = Long.parseLong(limit.group(2)) * factor;
        Files.writeString(proofFile, limit.replaceFirst(limit.group(1) + newLimit));
    }

    /** KeY stops at the first goal z3 does not close, so there is at most one such answer. */
    private static String z3Answer(KeY.SmtOutcomes smt) {
        if (smt == null) return "";
        if (smt.sat() > 0) return "sat";
        if (smt.unknown() > 0) return "unknown";
        if (smt.timeout() > 0) return "timeout";
        return smt.error() > 0 ? "error" : "";
    }
}
