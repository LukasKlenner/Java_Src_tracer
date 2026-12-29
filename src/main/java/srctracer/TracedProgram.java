package srctracer;

import java.io.IOException;
import java.lang.reflect.Method;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;

import static java.nio.file.StandardCopyOption.REPLACE_EXISTING;

/**
 * The part of a fuzzed program that is traced and verified. The traced method is the one method outside the harness
 * with a JML contract (or --start-method); if the harness does not declare it, the harness is neither traced nor given
 * to KeY.
 */
final class TracedProgram {
    private final Main.TraceArgs args;
    private final ProgramSources traced;
    private final String method;
    private final Path functionDb;

    TracedProgram(Main.TraceArgs args) {
        this.args = args;
        ProgramSources sources = args.sources();
        this.method = args.startMethodName() != null ? args.startMethodName() : sources.contractMethodName();
        this.traced = sources.declaringFile(method).equals(sources.entryFile()) ? sources : sources.withoutEntryFile();
        this.functionDb = args.output().resolve(Main.DEFAULT_FUNCTION_DB_NAME);
    }

    /**
     * Instruments the traced files (which writes the function database to the output directory) and compiles them
     * with the harness into a new temporary directory.
     */
    Path compileInstrumented(Path runtimeJar) throws Exception {
        System.out.println("Tracing " + method + " (files: "
                + traced.files().stream().map(f -> f.relativePath().toString()).toList() + ")");
        // the harness (if not traced) is compiled as it is
        Map<ProgramSources.SourceFile, String> compiled =
                new LinkedHashMap<>(Main.instrumentAll(args, traced, method, runtimeJar));
        Main.readAll(args.sources()).forEach(compiled::putIfAbsent);
        return Main.compileToTempDir(compiled, runtimeJar);
    }

    /**
     * Runs the harness compiled by {@link #compileInstrumented} on the input. Returns the trace of the first call of
     * the traced method, or null if the input does not reach it (an empty trace would be a prefix of all others).
     * A text trace is cut off after {@code maxChars}, and the program is stopped there.
     */
    byte[] trace(Path instrumentedClassDir, Path runtimeJar, byte[] input, int maxChars) throws Exception {
        try (URLClassLoader cl = Main.createClassLoader(instrumentedClassDir, runtimeJar)) {
            Method target = cl.loadClass(args.sources().entryClassName())
                    .getMethod(FuzzCommand.FUZZ_TARGET_METHOD, byte[].class);
            byte[] trace = Main.recordTrace(cl, args.binary(), true, maxChars, () -> Main.invoke(target, input));
            return Main.traceRecorded(cl) ? trace : null;
        }
    }

    /** Creates the KeY proof obligation (proof.key) in {@code dir} for a trace file or trace directory inside it. */
    void createProofObligation(Path dir, Path traces) throws IOException {
        Path db = Files.copy(functionDb, dir.resolve(functionDb.getFileName()), REPLACE_EXISTING);
        KeyAnnotater.annotate(traced, dir, traces, db, method, false);
    }
}
