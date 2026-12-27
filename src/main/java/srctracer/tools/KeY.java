package srctracer.tools;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static srctracer.tools.ToolsUtils.destroyProcessTree;
import static srctracer.tools.ToolsUtils.findProjectRoot;

/**
 * Runs KeY on one or more problem files (proof.key) in a separate java process: KeyProver of the key-prover module, with
 * its runtime classpath from {@code ./gradlew :key-prover:installDist}. KeY is not on the classpath of the tracer,
 * because the KeY JAR bundles a JavaParser fork that clashes with the JavaParser of the tracer. KeyProver proves the
 * files one after another (as {@code key --auto}, plus z3 on every goal the strategy is stuck on) and writes
 * statistics.csv next to each file, which {@link #readProofResult(Path)} reads.
 * <p>
 * The time limit of a proof is applied inside KeY to loading and auto mode, so it does not include the start of the
 * JVM. The process is only killed (with its z3) if it exceeds the limits of all its proofs plus
 * {@link #STARTUP_SECONDS}, by {@link #destroy()}, or when this JVM terminates.
 */
public class KeY {

    private static final String KEY_PROVER_LIB = "key-prover/build/install/key-prover/lib";

    /** z3 limit per goal. */
    private static final int Z3_TIMEOUT_MILLIS = 15_000;

    /** Extra time of a process for starting the JVM, saving and the overshoot of the limits inside KeY. */
    private static final int STARTUP_SECONDS = 120;

    private static final String STATISTICS_FILE = "statistics.csv";

    private static final String AUTOMODE_TIME = "Automode time";

    private final List<Path> proofFiles;

    private final String keyMemory;

    private final Path log;

    private Process process;

    private boolean destroyed = false;

    private boolean killed = false;

    /** One proof; the output of KeY goes to key.log next to the file. */
    public KeY(Path proofFile, String keyMemory) {
        this(List.of(proofFile), keyMemory, proofFile.resolveSibling("key.log"));
    }

    public KeY(Path proofFile) {
        this(proofFile, null);
    }

    /**
     * Several proofs in one process, so only the first proof pays the start and warm-up of the JVM.
     *
     * @param keyMemory heap of the process (-Xmx), or {@code null} for the default of the JVM
     * @param log       file for the output of KeY
     */
    public KeY(List<Path> proofFiles, String keyMemory, Path log) {
        this.proofFiles = List.copyOf(proofFiles);
        this.keyMemory = keyMemory;
        this.log = log;
    }

    /**
     * {@code STEP_LIMIT}: open goals remain, but KeY stopped because it reached the
     * {@code MaximumNumberOfAutomaticApplications} limit of the proof settings, so the open goals do not
     * necessarily indicate a bug.
     */
    public enum ProofStatus { CLOSED, OPEN, STEP_LIMIT, KEY_ERROR, KEY_TIMEOUT }

    /**
     * Without statistics (KEY_ERROR; KEY_TIMEOUT has at most the two times), the other fields are {@code null}.
     *
     * @param openGoals      number of open goals
     * @param automodeMillis KeY automode time
     * @param nodes          number of proof nodes
     * @param smt            outcomes of the z3 runs that did not close their goal
     * @param loadMillis     time KeY needed to load the problem file
     * @param z3Millis       time spent in z3, summed over all goals (closed or not); part of the automode time
     */
    public record ProofResult(ProofStatus status, Integer openGoals, Long automodeMillis, Long nodes, SmtOutcomes smt,
                              Long loadMillis, Long z3Millis) {

        /** A result without statistics. */
        public static ProofResult of(ProofStatus status) {
            return new ProofResult(status, null, null, null, null, null, null);
        }
    }

    /**
     * Number of goals z3 did not close, by its answer: a counterexample (sat), unknown, stopped by KeY's SMT timeout,
     * or no answer (z3 missing or crashed). KeY stops at the first such goal, so the other open goals were not tried.
     */
    public record SmtOutcomes(int sat, int unknown, int timeout, int error) {
    }

    private static final Pattern MAX_APPLICATIONS_SETTING = Pattern.compile("\"MaximumNumberOfAutomaticApplications\"\\s*:\\s*(\\d+)");

    /** Line of statistics.csv, e.g. "SMT timeout;1". */
    private static final Pattern SMT_OUTCOME = Pattern.compile("SMT (counterexample|unknown|timeout|error);(\\d+)");

    /**
     * Proves the files. A proof that exceeds {@code timeoutSeconds} (if non-null) is reported as
     * {@link ProofStatus#KEY_TIMEOUT}. If the process is killed (see the class comment), a single proof is reported
     * as {@link ProofStatus#KEY_TIMEOUT} and the proofs of several files without results as
     * {@link ProofStatus#KEY_ERROR}.
     */
    public void run(Integer timeoutSeconds) throws Exception {
        for (Path file : proofFiles) {
            Files.deleteIfExists(file.resolveSibling(STATISTICS_FILE)); // of an earlier run
        }
        List<String> command = new ArrayList<>();
        command.add("java");
        if (keyMemory != null) command.add("-Xmx" + keyMemory);
        command.add("-cp");
        command.add(resolveKeyProverLib().toAbsolutePath() + File.separator + "*");
        command.add("srctracer.keyprover.KeyProver");
        command.add(String.valueOf(Z3_TIMEOUT_MILLIS));
        command.add(String.valueOf(timeoutSeconds == null ? -1 : timeoutSeconds));
        for (Path file : proofFiles) {
            command.add(file.toAbsolutePath().toString());
        }
        System.out.println(proofFiles.size() == 1
                ? "Running KeY for " + proofFiles.get(0).toAbsolutePath().getParent().getFileName() + " ... "
                : "Running KeY for " + proofFiles.size() + " proofs in one process ... ");

        ProcessBuilder pb = new ProcessBuilder(command);
        pb.directory(log.toAbsolutePath().getParent().toFile());
        pb.redirectOutput(log.toFile());
        pb.redirectErrorStream(true);
        // kills KeY if this JVM is terminated (e.g. Ctrl+C); throws if it already is, so no further KeY is started
        Thread shutdownHook = new Thread(this::destroy);
        Runtime.getRuntime().addShutdownHook(shutdownHook);
        try {
            Process process;
            synchronized (this) {
                if (destroyed) return;
                process = pb.start();
                this.process = process;
            }
            if (timeoutSeconds != null) {
                long limit = (long) timeoutSeconds * proofFiles.size() + STARTUP_SECONDS;
                if (!process.waitFor(limit, TimeUnit.SECONDS)) {
                    killed = true;
                    destroyProcessTree(process);
                    process.waitFor();
                    System.out.println("  KeY killed after " + limit + "s (log: " + log + ")");
                    return;
                }
            }
            System.out.println("  KeY exited with code " + process.waitFor() + " (log: " + log + ")");
        } finally {
            try {
                Runtime.getRuntime().removeShutdownHook(shutdownHook);
            } catch (IllegalStateException e) {
                // the JVM is shutting down, the hook runs
            }
        }
    }

    /**
     * Kills the KeY process and its z3 (also if called from another thread before {@link #run(Integer)} started it),
     * so {@link #run(Integer)} returns. The proof results are meaningless afterwards.
     */
    public synchronized void destroy() {
        destroyed = true;
        if (process != null) destroyProcessTree(process);
    }

    /** The result of the only proof of this instance. */
    public ProofResult readProofResult() throws Exception {
        if (proofFiles.size() != 1) throw new IllegalStateException("not a single proof");
        return readProofResult(proofFiles.get(0));
    }

    /** The result of the proof of {@code proofFile} (one of the files of this instance), from its statistics.csv. */
    public ProofResult readProofResult(Path proofFile) throws Exception {
        Path csvFile = proofFile.resolveSibling(STATISTICS_FILE);
        if (!Files.exists(csvFile)) {
            return ProofResult.of(killed && proofFiles.size() == 1 ? ProofStatus.KEY_TIMEOUT : ProofStatus.KEY_ERROR);
        }
        Map<String, String> values = new HashMap<>();
        Map<String, Integer> smt = new HashMap<>();
        for (String line : Files.readAllLines(csvFile)) {
            Matcher smtOutcome = SMT_OUTCOME.matcher(line);
            int separator = line.indexOf(';');
            if (smtOutcome.matches()) {
                smt.put(smtOutcome.group(1), Integer.parseInt(smtOutcome.group(2)));
            } else if (separator > 0) {
                String key = line.substring(0, separator);
                String value = line.substring(separator + 1).trim();
                // KeY writes the automode time twice, e.g. "15.7s" and "15784ms"
                if (key.equals(AUTOMODE_TIME) && !value.endsWith("ms")) continue;
                values.put(key, value);
            }
        }
        Long loadMillis = parseLong(values.get("Load time"));
        Long z3Millis = parseLong(values.get("Z3 time"));
        if ("true".equals(values.get("Timed out"))) {
            return new ProofResult(ProofStatus.KEY_TIMEOUT, null, null, null, null, loadMillis, z3Millis);
        }
        Long openGoals = parseCount(values.get("open goals"));
        if (openGoals == null) return ProofResult.of(ProofStatus.KEY_ERROR);
        Long nodes = parseCount(values.get("Nodes"));
        String automode = values.get(AUTOMODE_TIME);
        Long automodeMillis = automode == null ? null : parseLong(automode.replace("ms", ""));
        SmtOutcomes smtOutcomes = new SmtOutcomes(smt.getOrDefault("counterexample", 0),
                smt.getOrDefault("unknown", 0), smt.getOrDefault("timeout", 0), smt.getOrDefault("error", 0));

        ProofStatus status = openGoals == 0 ? ProofStatus.CLOSED : ProofStatus.OPEN;
        Long maxApplications = readMaxAutomaticApplications(proofFile);
        if (status == ProofStatus.OPEN && nodes != null && maxApplications != null && nodes >= maxApplications) {
            status = ProofStatus.STEP_LIMIT;
        }
        return new ProofResult(status, openGoals.intValue(), automodeMillis, nodes, smtOutcomes, loadMillis, z3Millis);
    }

    private static Long parseLong(String value) {
        if (value == null) return null;
        try {
            return Long.parseLong(value.trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /** KeY formats large numbers with thousands separators, e.g. "100,001". */
    private static Long parseCount(String value) {
        return value == null ? null : parseLong(value.replace(",", ""));
    }

    private static Long readMaxAutomaticApplications(Path proofFile) throws Exception {
        Matcher m = MAX_APPLICATIONS_SETTING.matcher(Files.readString(proofFile));
        return m.find() ? Long.parseLong(m.group(1)) : null;
    }

    private static Path resolveKeyProverLib() {
        Path lib = findProjectRoot().resolve(KEY_PROVER_LIB);
        if (!Files.isDirectory(lib)) {
            throw new RuntimeException("No " + lib + "; run ./gradlew :key-prover:installDist");
        }
        return lib;
    }

}
