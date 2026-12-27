package srctracer.keyprover;

import de.uka.ilkd.key.control.KeYEnvironment;
import de.uka.ilkd.key.core.Log;
import de.uka.ilkd.key.gui.actions.ShowProofStatistics;
import de.uka.ilkd.key.proof.Proof;
import de.uka.ilkd.key.proof.init.Profile;
import de.uka.ilkd.key.proof.io.ProofSaver;
import de.uka.ilkd.key.scripts.SMTCommand;
import de.uka.ilkd.key.settings.GeneralSettings;
import de.uka.ilkd.key.settings.ProofIndependentSettings;
import de.uka.ilkd.key.settings.StrategySettings;
import de.uka.ilkd.key.strategy.StrategyProperties;
import de.uka.ilkd.key.ui.Verbosity;
import de.uka.ilkd.key.util.ProofStarter;

import java.beans.PropertyChangeListener;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.EnumMap;
import java.util.Locale;
import java.util.Map;

/**
 * The only way the tracer runs KeY (srctracer.tools.KeY starts it as a separate process). Proves one or more KeY
 * problem files one after another in one JVM, so with several files only the first pays the start and the warm-up of
 * the JVM. For every file, it does what {@code key --auto} does, and additionally tries z3 on every goal the strategy
 * is stuck on. It writes the results next to the file instead of into the working directory:
 * <ul>
 * <li>statistics.csv: KeY's proof statistics, the number of z3 runs that did not close their goal by outcome
 *     ("SMT timeout;1"), "Load time;ms", "Z3 time;ms" and "Timed out;true|false"
 * <li>proof.auto.proof: the proof, unless it timed out (it can be huge then)
 * </ul>
 * A file that cannot be loaded or proven (also an exception during auto mode, which the console of KeY reports by
 * exiting) gets no statistics.csv; the other files are still proven.
 * <p>
 * Usage: {@code KeyProver <z3 timeout ms> <proof timeout s or -1> <file>...}. The proof timeout limits loading and
 * auto mode of one file. Loading cannot be interrupted; auto mode stops at the first rule application after the limit.
 */
public final class KeyProver {

    private KeyProver() {
    }

    /**
     * With source consistency (KeY's default), loading a problem copies the sources and the classpath, including the
     * KeY JAR (57 MB), into a KeYTmpFileRepo directory in the temp directory, which KeY often fails to delete at exit.
     * The copy is only needed to save proof bundles. The setting is changed in memory only: the listener that would
     * save it to the user's KeY settings (also used by the KeY GUI) is removed first.
     */
    private static void disableSourceConsistency() {
        GeneralSettings settings = ProofIndependentSettings.DEFAULT_INSTANCE.getGeneralSettings();
        for (PropertyChangeListener listener : settings.getPropertyChangeListeners()) {
            settings.removePropertyChangeListener(listener);
        }
        settings.setEnsureSourceConsistency(false);
    }

    public static void main(String[] args) {
        // as the console of KeY: log level of stdout, and old log files of KeY are deleted at exit
        Log.configureLogging(Verbosity.INFO);
        disableSourceConsistency();
        int z3TimeoutMillis = Integer.parseInt(args[0]);
        long proofTimeoutMillis = Long.parseLong(args[1]) * 1000;
        int failures = 0;
        for (int i = 2; i < args.length; i++) {
            Path file = Path.of(args[i]).toAbsolutePath();
            System.out.println("KeyProver: proving " + file);
            try {
                prove(file, z3TimeoutMillis, proofTimeoutMillis);
            } catch (Throwable e) {
                failures++;
                System.out.println("KeyProver: failed " + file + ": " + e);
                e.printStackTrace(System.out);
            }
        }
        // KeY may leave non-daemon threads behind
        System.exit(failures == 0 ? 0 : 1);
    }

    private static void prove(Path file, int z3TimeoutMillis, long proofTimeoutMillis) throws Exception {
        long start = System.nanoTime();
        KeYEnvironment<?> env = KeYEnvironment.load(file);
        try {
            Proof proof = env.getLoadedProof();
            if (proof == null) throw new IllegalStateException("no proof obligation in " + file);
            long loadMillis = (System.nanoTime() - start) / 1_000_000;

            Map<SMTCommand.Outcome, Integer> failedSmtRuns = new EnumMap<>(SMTCommand.Outcome.class);
            long[] z3Millis = {0};
            StrategySettings settings = proof.getSettings().getStrategySettings();
            // z3 on every goal the strategy is stuck on, stop at the first goal z3 cannot close either
            StrategyProperties properties = settings.getActiveStrategyProperties();
            properties.setProperty(StrategyProperties.STOPMODE_OPTIONS_KEY, StrategyProperties.STOPMODE_NONCLOSE);
            settings.setActiveStrategyProperties(properties);
            // the strategy was created from the settings when loading; create it again, as Proof.initStrategy
            Profile profile = proof.getServices().getProfile();
            var factory = profile.supportsStrategyFactory(settings.getStrategy())
                    ? profile.getStrategyFactory(settings.getStrategy()) : profile.getDefaultStrategyFactory();
            proof.setActiveStrategy(factory.create(proof, properties));
            settings.setStuckGoalCloser(goal -> {
                long z3Start = System.nanoTime();
                try {
                    var result = SMTCommand.tryCloseGoal(goal, "Z3", z3TimeoutMillis);
                    if (result.app() == null) failedSmtRuns.merge(result.outcome(), 1, Integer::sum);
                    return result.app();
                } catch (Exception e) {
                    failedSmtRuns.merge(SMTCommand.Outcome.ERROR, 1, Integer::sum);
                    return null;
                } finally {
                    z3Millis[0] += (System.nanoTime() - z3Start) / 1_000_000;
                }
            });
            boolean timedOut = false;
            if (proofTimeoutMillis > 0) {
                long remaining = proofTimeoutMillis - loadMillis;
                if (remaining <= 0) {
                    timedOut = true;
                } else {
                    settings.setTimeout(remaining);
                }
            }
            if (!timedOut) {
                long autoStart = System.nanoTime();
                // what the auto mode thread of the console does, but in this thread, so an exception reaches this
                // method instead of ending the thread with open goals; it throws if the search failed
                ProofStarter starter = new ProofStarter(false);
                starter.init(proof);
                starter.start();
                if (proof.isErroneous()) throw new IllegalStateException("proof marked erroneous by KeY");
                long autoMillis = (System.nanoTime() - autoStart) / 1_000_000;
                // a goal z3 could not close stops the proof on its own, even after the limit
                timedOut = proofTimeoutMillis > 0 && !proof.closed() && failedSmtRuns.isEmpty()
                        && loadMillis + autoMillis >= proofTimeoutMillis;
            }

            if (!timedOut) ProofSaver.saveToFile(file.resolveSibling("proof.auto.proof"), proof);
            StringBuilder csv = new StringBuilder(ShowProofStatistics.getCSVStatisticsMessage(proof));
            for (SMTCommand.Outcome outcome : SMTCommand.Outcome.values()) {
                if (outcome != SMTCommand.Outcome.VALID) {
                    csv.append("SMT ").append(outcome.name().toLowerCase(Locale.ROOT)).append(';')
                            .append(failedSmtRuns.getOrDefault(outcome, 0)).append('\n');
                }
            }
            csv.append("Load time;").append(loadMillis).append('\n');
            csv.append("Z3 time;").append(z3Millis[0]).append('\n');
            csv.append("Timed out;").append(timedOut).append('\n');
            Files.writeString(file.resolveSibling("statistics.csv"), csv, StandardCharsets.UTF_8);
            System.out.println("KeyProver: " + (proof.closed() ? "closed" : proof.openGoals().size() + " open goal(s)")
                    + (timedOut ? " (timeout)" : "") + ", load " + loadMillis + " ms");
        } finally {
            env.dispose();
        }
    }
}
