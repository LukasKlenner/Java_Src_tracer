package srctracer;

import srctracer.database.CsvFunctionDatabaseWriter;
import srctracer.database.FunctionDatabaseWriter;
import srctracer.instrumenter.Instrumenter;
import srctracer.trace.Trace;

import java.io.ByteArrayOutputStream;
import java.io.OutputStream;
import java.io.Writer;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.LongSupplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Tracing overhead benchmark (evaluation/run_overhead.py, RQ5). Not part of the CLI.
 *
 * <pre>
 * prepare &lt;benchmark dir&gt; &lt;workload.java&gt; &lt;out dir&gt;
 *     Writes &lt;out dir&gt;/&lt;variant&gt;/classes for the variants bare (not instrumented), noie (instrumented without
 *     implicit exceptions) and full, each the implementation of the benchmark plus the (never instrumented) workload,
 *     and static.json (inserted calls per variant).
 * measure &lt;classes dir&gt; &lt;runtime jar | none&gt; &lt;workload class&gt; &lt;seed&gt; &lt;size&gt; &lt;warm-up rounds&gt; &lt;rounds&gt;
 *     Runs the workload and prints the time of every measured round (one JSON line).
 * count &lt;classes dir&gt; &lt;text runtime jar&gt; &lt;binary runtime jar&gt; &lt;workload class&gt; &lt;seed&gt; &lt;size&gt;
 *     Records one round with each runtime and prints the number of trace elements and the trace sizes.
 * </pre>
 *
 * The implementation is instrumented without a start method, so every method records a call element and tracing is
 * started and ended around every round (the start method records only its first invocation).
 */
public final class OverheadBenchmark {

    /** Start method that no benchmark has. */
    private static final String NO_START_METHOD = "__no_start_method__";
    static final List<String> VARIANTS = List.of("bare", "noie", "full");

    public static void main(String[] args) throws Throwable {
        switch (args[0]) {
            case "prepare" -> prepare(Path.of(args[1]), Path.of(args[2]), Path.of(args[3]));
            case "measure" -> measure(Path.of(args[1]), args[2], args[3], Long.parseLong(args[4]),
                    Integer.parseInt(args[5]), Integer.parseInt(args[6]), Integer.parseInt(args[7]));
            case "count" -> count(Path.of(args[1]), Path.of(args[2]), Path.of(args[3]), args[4],
                    Long.parseLong(args[5]), Integer.parseInt(args[6]));
            default -> throw new IllegalArgumentException("Unknown command " + args[0]);
        }
    }

    // ---- prepare ----

    private static void prepare(Path benchmarkDir, Path workload, Path outDir) throws Exception {
        String name = benchmarkDir.getFileName().toString();
        Path impl = benchmarkDir.resolve(name + "Impl.java");
        Path runtimeJar = Main.resolveRuntimeJar(false); // the binary runtime has the same API
        Map<String, Map<String, Integer>> stats = new LinkedHashMap<>();
        for (String variant : VARIANTS) {
            Path variantDir = outDir.resolve(variant);
            Files.createDirectories(variantDir);
            String implSource;
            if (variant.equals("bare")) {
                implSource = Files.readString(impl);
            } else {
                try (FunctionDatabaseWriter db = new CsvFunctionDatabaseWriter(variantDir.resolve("functions.csv"))) {
                    Instrumenter instrumenter = new Instrumenter(db, List.of(benchmarkDir), List.of(runtimeJar),
                            NO_START_METHOD, variant.equals("full"));
                    implSource = instrumenter.transformToString(impl);
                }
            }
            Files.writeString(variantDir.resolve(impl.getFileName()), implSource);
            Map<ProgramSources.SourceFile, String> sources = new LinkedHashMap<>();
            sources.put(new ProgramSources.SourceFile(impl, impl.getFileName()), implSource);
            sources.put(new ProgramSources.SourceFile(workload, workload.getFileName()), Files.readString(workload));
            Path classes = variantDir.resolve("classes");
            Files.createDirectories(classes);
            Main.compile(sources, classes, runtimeJar);
            stats.put(variant, traceCalls(implSource));
        }
        Files.writeString(outDir.resolve("static.json"), toJson(stats));
    }

    /** Number of calls of every method of srctracer.Trace in the source. */
    private static Map<String, Integer> traceCalls(String source) {
        Map<String, Integer> counts = new TreeMap<>();
        Matcher m = Pattern.compile("\\bTrace\\.(\\w+)\\s*\\(").matcher(source);
        while (m.find()) counts.merge(m.group(1), 1, Integer::sum);
        return counts;
    }

    // ---- measure ----

    private static void measure(Path classes, String runtimeJar, String workloadClass, long seed, int size,
                                int warmup, int rounds) throws Throwable {
        List<URL> urls = new ArrayList<>(List.of(classes.toUri().toURL()));
        if (!runtimeJar.equals("none")) urls.add(Path.of(runtimeJar).toUri().toURL());
        try (URLClassLoader cl = new URLClassLoader(urls.toArray(URL[]::new), ClassLoader.getPlatformClassLoader())) {
            LongSupplier workload = newWorkload(cl, workloadClass, seed, size);
            Recorder recorder = runtimeJar.equals("none") ? null : new Recorder(cl);
            long[] times = new long[rounds];
            long checksum = 0;
            long traceSize = 0;
            for (int round = -warmup; round < rounds; round++) {
                if (recorder != null) recorder.start();
                long start = System.nanoTime();
                checksum += workload.getAsLong();
                long time = System.nanoTime() - start;
                if (recorder != null) traceSize = recorder.end();
                if (round >= 0) times[round] = time;
            }
            StringBuilder json = new StringBuilder("{\"checksum\": ").append(checksum)
                    .append(", \"trace_size\": ").append(traceSize).append(", \"times_ns\": [");
            for (int i = 0; i < rounds; i++) json.append(i > 0 ? ", " : "").append(times[i]);
            System.out.println(json.append("]}"));
        }
    }

    private static LongSupplier newWorkload(ClassLoader cl, String workloadClass, long seed, int size)
            throws Exception {
        return (LongSupplier) cl.loadClass(workloadClass).getConstructor(long.class, int.class)
                .newInstance(seed, size);
    }

    /**
     * Records the trace of a round into memory (a reused buffer, so it only grows during the warm-up), with the
     * runtime loaded by the class loader.
     */
    private static final class Recorder {
        private final boolean binary;
        private final MethodHandle start;
        private final MethodHandle end;
        private final TextBuffer text = new TextBuffer();
        private final ByteArrayOutputStream bytes = new ByteArrayOutputStream();

        Recorder(ClassLoader cl) throws Exception {
            Class<?> trace = cl.loadClass("srctracer.Trace");
            binary = hasMethod(trace, OutputStream.class); // the binary runtime records into an OutputStream
            MethodHandles.Lookup lookup = MethodHandles.publicLookup();
            start = lookup.findStatic(trace, "trace_start",
                    MethodType.methodType(void.class, binary ? OutputStream.class : Writer.class));
            end = lookup.findStatic(trace, "trace_end", MethodType.methodType(void.class));
        }

        private static boolean hasMethod(Class<?> trace, Class<?> parameter) {
            try {
                trace.getMethod("trace_start", parameter);
                return true;
            } catch (NoSuchMethodException e) {
                return false;
            }
        }

        void start() throws Throwable {
            if (binary) {
                bytes.reset();
                start.invoke((OutputStream) bytes);
            } else {
                text.sb.setLength(0);
                start.invoke((Writer) text);
            }
        }

        /** Ends the trace and returns its size in bytes (text: characters, all ASCII). */
        long end() throws Throwable {
            end.invoke();
            return binary ? bytes.size() : text.sb.length();
        }

        byte[] bytes() {
            return bytes.toByteArray();
        }

        String text() {
            return text.sb.toString();
        }
    }

    /** Writer into a StringBuilder (unlike StringWriter not synchronized). */
    private static final class TextBuffer extends Writer {
        final StringBuilder sb = new StringBuilder();

        @Override
        public void write(String s) {
            sb.append(s);
        }

        @Override
        public void write(String s, int off, int len) {
            sb.append(s, off, off + len);
        }

        @Override
        public void write(char[] cbuf, int off, int len) {
            sb.append(cbuf, off, len);
        }

        @Override
        public void write(int c) {
            sb.append((char) c);
        }

        @Override
        public void flush() {
        }

        @Override
        public void close() {
        }
    }

    // ---- count ----

    private static void count(Path classes, Path textJar, Path binaryJar, String workloadClass, long seed, int size)
            throws Throwable {
        String text = (String) recordOneRound(classes, textJar, workloadClass, seed, size, false);
        byte[] binary = (byte[]) recordOneRound(classes, binaryJar, workloadClass, seed, size, true);
        Trace trace = Trace.parseTraceFromString(text);
        if (!Trace.parseBinaryTrace(binary).toText().equals(text)) {
            throw new IllegalStateException("The binary trace differs from the text trace");
        }
        Map<String, Long> kinds = new TreeMap<>();
        for (var element : trace.getElements()) kinds.merge(element.getClass().getSimpleName(), 1L, Long::sum);
        StringBuilder json = new StringBuilder("{\"elements\": ").append(trace.getElements().length)
                .append(", \"text_bytes\": ").append(text.length())
                .append(", \"binary_bytes\": ").append(binary.length).append(", \"kinds\": {");
        int i = 0;
        for (var e : kinds.entrySet()) {
            json.append(i++ > 0 ? ", " : "").append('"').append(e.getKey()).append("\": ").append(e.getValue());
        }
        System.out.println(json.append("}}"));
    }

    private static Object recordOneRound(Path classes, Path runtimeJar, String workloadClass, long seed, int size,
                                         boolean binary) throws Throwable {
        URL[] urls = {classes.toUri().toURL(), runtimeJar.toUri().toURL()};
        try (URLClassLoader cl = new URLClassLoader(urls, ClassLoader.getPlatformClassLoader())) {
            LongSupplier workload = newWorkload(cl, workloadClass, seed, size);
            Recorder recorder = new Recorder(cl);
            recorder.start();
            workload.getAsLong();
            recorder.end();
            return binary ? recorder.bytes() : recorder.text();
        }
    }

    // ---- helpers ----

    private static String toJson(Map<String, Map<String, Integer>> stats) {
        StringBuilder sb = new StringBuilder("{\n");
        int i = 0;
        for (var variant : stats.entrySet()) {
            sb.append(i++ > 0 ? ",\n" : "").append("  \"").append(variant.getKey()).append("\": {");
            int j = 0;
            for (var call : variant.getValue().entrySet()) {
                sb.append(j++ > 0 ? ", " : "").append('"').append(call.getKey()).append("\": ").append(call.getValue());
            }
            sb.append('}');
        }
        return sb.append("\n}\n").toString();
    }
}
