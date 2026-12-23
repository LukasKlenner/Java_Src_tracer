package srctracer.tools;

import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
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

public class KeY {

    private static final String KEY_DIR = "tools/key";

    private final Path keYProofFile;

    private final String keyMemory;

    public KeY(Path keYProofFile, String keyMemory) {
        this.keYProofFile = keYProofFile;
        this.keyMemory = keyMemory;
    }

    public KeY(Path keYProofFile) {
        this(keYProofFile, null);
    }

    /**
     * {@code STEP_LIMIT}: open goals remain, but KeY stopped because it reached the
     * {@code MaximumNumberOfAutomaticApplications} limit of the proof settings, so the open goals do not
     * necessarily indicate a bug.
     */
    public enum ProofStatus { CLOSED, OPEN, STEP_LIMIT, KEY_ERROR, KEY_TIMEOUT }

    /**
     * @param openGoals      number of open goals, or {@code null} if KeY produced no statistics
     * @param automodeMillis KeY automode time, or {@code null} if not reported
     * @param nodes          number of proof nodes, or {@code null} if not reported
     * @param smt            outcomes of the SMT runs that did not close their goal, or {@code null} if not reported
     */
    public record ProofResult(ProofStatus status, Integer openGoals, Long automodeMillis, Long nodes, SmtOutcomes smt) {

        /** A result without statistics. */
        public static ProofResult of(ProofStatus status) {
            return new ProofResult(status, null, null, null, null);
        }
    }

    /**
     * Number of goals z3 did not close, by its answer: a counterexample (sat), unknown, stopped by KeY's SMT timeout,
     * or no answer (z3 missing or crashed). KeY stops at the first such goal, so the other open goals were not tried.
     */
    public record SmtOutcomes(int sat, int unknown, int timeout, int error) {
    }

    private static final Pattern MAX_APPLICATIONS_SETTING = Pattern.compile("\"MaximumNumberOfAutomaticApplications\"\\s*:\\s*(\\d+)");

    /** Line of the statistics CSV, e.g. "SMT timeout;1"; missing in KeY versions that do not report the outcomes. */
    private static final Pattern SMT_OUTCOME = Pattern.compile("SMT (counterexample|unknown|timeout|error);(\\d+)");

    /** Line of key.log for every finished z3 run. */
    private static final Pattern SMT_RUN = Pattern.compile("Finished run on goal \\d+ in (\\d+)ms");

    private boolean timedOut = false;

    private Process process;

    private boolean destroyed = false;

    public void runKey() throws Exception {
        runKey(null);
    }

    /**
     * Runs KeY on the proof file. If {@code timeoutSeconds} is non-null and KeY does not finish in time,
     * the process is killed and {@link #readProofResult()} reports {@link ProofStatus#KEY_TIMEOUT}.
     */
    public void runKey(Integer timeoutSeconds) throws Exception {
        Path workingDir = keYProofFile.getParent();
        Path keyLog = workingDir.resolve("key.log");


        System.out.println("Running KeY for " + workingDir.getFileName() + " ... ");

        ProcessBuilder pb = new ProcessBuilder(buildKeYCommand());
        pb.directory(workingDir.toFile());
        pb.redirectOutput(keyLog.toFile());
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

            if (timeoutSeconds != null && !process.waitFor(timeoutSeconds, TimeUnit.SECONDS)) {
                timedOut = true;
                destroyProcessTree(process);
                process.waitFor();
                System.out.println("  KeY timed out after " + timeoutSeconds + "s (log: " + keyLog + ")");
                return;
            }
            int exitCode = process.waitFor();

            System.out.println("  KeY exited with code " + exitCode + " (log: " + keyLog + ")");
        } finally {
            try {
                Runtime.getRuntime().removeShutdownHook(shutdownHook);
            } catch (IllegalStateException e) {
                // the JVM is shutting down, the hook runs
            }
        }
    }

    /**
     * Kills the KeY process and its z3 (also if called from another thread before {@link #runKey(Integer)} started it),
     * so {@link #runKey(Integer)} returns. The proof result is meaningless afterwards.
     */
    public synchronized void destroy() {
        destroyed = true;
        if (process != null) destroyProcessTree(process);
    }

    public boolean isProofClosed() throws Exception {
        Path csvFile = findStatisticsCsv();

        if (csvFile == null) {
            throw new IllegalStateException("No KeY result CSV found in " + keYProofFile.getParent());
        }

        Integer openGoals = parseStatistics(csvFile).openGoals();
        if (openGoals == null) {
            throw new IllegalStateException("no 'open goals' entry in " + csvFile);
        }
        return openGoals == 0;
    }

    /**
     * Like {@link #isProofClosed()}, but never throws for a missing or malformed statistics file;
     * such cases are reported as {@link ProofStatus#KEY_ERROR}.
     */
    public ProofResult readProofResult() throws Exception {
        if (timedOut) {
            return ProofResult.of(ProofStatus.KEY_TIMEOUT);
        }
        Path csvFile = findStatisticsCsv();
        if (csvFile == null) {
            return ProofResult.of(ProofStatus.KEY_ERROR);
        }
        ProofResult result = parseStatistics(csvFile);
        Long maxApplications = readMaxAutomaticApplications();
        if (result.status() == ProofStatus.OPEN && result.nodes() != null
                && maxApplications != null && result.nodes() >= maxApplications) {
            return new ProofResult(ProofStatus.STEP_LIMIT, result.openGoals(), result.automodeMillis(), result.nodes(),
                    result.smt());
        }
        return result;
    }

    /**
     * Time spent in z3 according to key.log, summed over all goals z3 finished (closed or not). It is part of the
     * automode time. If KeY was killed by the timeout, the z3 run that was still going is missing.
     */
    public long readZ3Millis() throws Exception {
        Path keyLog = keYProofFile.resolveSibling("key.log");
        if (!Files.exists(keyLog)) return 0;
        long millis = 0;
        Matcher run = SMT_RUN.matcher(Files.readString(keyLog, StandardCharsets.ISO_8859_1));
        while (run.find()) {
            millis += Long.parseLong(run.group(1));
        }
        return millis;
    }

    private Long readMaxAutomaticApplications() throws Exception {
        Matcher m = MAX_APPLICATIONS_SETTING.matcher(Files.readString(keYProofFile));
        return m.find() ? Long.parseLong(m.group(1)) : null;
    }

    private Path findStatisticsCsv() throws Exception {
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(keYProofFile.getParent(), "*.csv")) {
            for (Path entry : stream) {
                if (entry.getFileName().toString().endsWith("functions.csv")) {
                    continue;
                }
                return entry;
            }
        }
        return null;
    }

    private static ProofResult parseStatistics(Path csvFile) throws Exception {
        Integer openGoals = null;
        Long automodeMillis = null;
        Long nodes = null;
        Map<String, Integer> smt = new HashMap<>();
        for (String line : Files.readAllLines(csvFile)) {
            Matcher smtOutcome = SMT_OUTCOME.matcher(line);
            if (line.startsWith("open goals;")) {
                openGoals = Integer.parseInt(line.substring("open goals;".length()).trim());
            } else if (line.startsWith("Nodes;")) {
                // KeY formats large numbers with thousands separators, e.g. "100,001"
                nodes = Long.parseLong(line.substring("Nodes;".length()).trim().replace(",", ""));
            } else if (smtOutcome.matches()) {
                smt.put(smtOutcome.group(1), Integer.parseInt(smtOutcome.group(2)));
            } else if (line.startsWith("Automode time;")) {
                String value = line.substring("Automode time;".length()).trim();
                if (value.endsWith("ms")) value = value.substring(0, value.length() - 2);
                try {
                    automodeMillis = Long.parseLong(value);
                } catch (NumberFormatException ignored) {
                }
            }
        }
        if (openGoals == null) {
            return new ProofResult(ProofStatus.KEY_ERROR, null, automodeMillis, nodes, null);
        }
        SmtOutcomes smtOutcomes = smt.isEmpty() ? null : new SmtOutcomes(smt.getOrDefault("counterexample", 0),
                smt.getOrDefault("unknown", 0), smt.getOrDefault("timeout", 0), smt.getOrDefault("error", 0));
        return new ProofResult(openGoals == 0 ? ProofStatus.CLOSED : ProofStatus.OPEN, openGoals, automodeMillis, nodes,
                smtOutcomes);
    }

    private List<String> buildKeYCommand() {
        List<String> command = new ArrayList<>();
        command.add("java");
        if (keyMemory != null) {
            command.add("-Xmx" + keyMemory);
        }
        command.add("-jar");
        command.add(resolveKeyJar().toAbsolutePath().toString());
        command.add("--auto");
        command.add("--smt-open-goals");
        command.add(keYProofFile.toAbsolutePath().toString());
        return command;
    }

    private static Path resolveKeyJar() {
        Path keyDir = findProjectRoot().resolve(KEY_DIR);
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(keyDir, "key*exe*.jar")) {
            for (Path entry : stream) {
                return entry;
            }
        } catch (Exception e) {
            throw new RuntimeException("Could not scan for KeY JAR in " + keyDir, e);
        }
        throw new RuntimeException("No KeY JAR found in " + keyDir + "\nPlace a key*.jar file there.");
    }

}
