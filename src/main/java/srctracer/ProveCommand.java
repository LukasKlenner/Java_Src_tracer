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
 * proofs.csv gets one line per proof. If the command is started again, the proofs listed there are skipped, except
 * those with key_error (e.g. KeY was killed by an interrupt); their last line counts.
 * <ul>
 * <li>{@code mode}: per_trace or multi_trace; {@code path}: the path, or "all" for multi_trace
 * <li>{@code status}: closed, open (a finding) or no result: step_limit, key_timeout, key_error
 * <li>{@code wall_ms} = {@code startup_ms} (JVM start, loading, saving) + {@code automode_ms}, which includes
 *     {@code z3_ms}. After a timeout, automode_ms and startup_ms are empty and z3_ms lacks an unfinished z3 run
 * <li>{@code z3_answer}: z3's answer on the goal KeY stopped at: sat, unknown, timeout or error
 * <li>{@code paths}, {@code trace_length}, {@code prefix_tree_nodes}: number of traces of the proof, the sum of their
 *     lengths and the size of their prefix tree
 * </ul>
 */
final class ProveCommand {

    private static final String PER_TRACE = "per_trace";
    private static final String MULTI_TRACE = "multi_trace";
    private static final String ALL_PATHS = "all";

    private static final Pattern STEP_LIMIT = Pattern.compile("(\"MaximumNumberOfAutomaticApplications\" : )(\\d+)");

    private final FuzzCommand.Options options;
    private final Path output;
    private final TracedProgram program;
    private final List<String> paths = new ArrayList<>();
    private final Set<String> finishedProofs = new HashSet<>();

    private ProveCommand(Main.TraceArgs args) throws IOException {
        this.options = args.fuzz();
        this.output = args.output();
        this.program = new TracedProgram(args);
        Path pathsCsv = output.resolve(CollectCommand.PATHS_CSV);
        if (!Files.exists(pathsCsv)) throw new IllegalArgumentException("No complete output of collect in " + output);
        for (String[] row : CsvFile.readRows(pathsCsv)) {
            paths.add(row[0]);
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
                for (String path : paths) {
                    prove(PER_TRACE, path, List.of(path), csv);
                }
            }
            if ((options.multiTrace() == null || options.multiTrace()) && !paths.isEmpty()) {
                prove(MULTI_TRACE, ALL_PATHS, paths, csv);
            }
        }
    }

    /**
     * Runs one proof over the traces of {@code provenPaths}. Its time limit (--key-timeout) and its limit of rule
     * applications grow with the number of paths, so both modes have the same budget per path.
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
            key.runKey(timeout);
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
                automode == null ? null : wallMillis - automode, automode, key.readZ3Millis(), z3Answer(result.smt()),
                provenPaths.size(), traceLength, TraceElements.prefixTreeNodes(traces));
        TraceVerifier.print(mode + " " + name, result);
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
