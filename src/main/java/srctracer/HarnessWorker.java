package srctracer;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.PrintStream;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.HexFormat;

/**
 * Child process of {@link HarnessRunner}: runs the uninstrumented harness on the inputs it reads from stdin, one after
 * another, and answers each with its outcome on stdout.
 *
 * <p>Arguments: class directory, runtime JAR, harness class. Protocol (one line each): the worker first writes
 * {@code ready}; then it reads {@code x<hex bytes>} and writes {@code ok} or {@code exception <class name>}. Output of
 * the program under test goes to stderr, so it cannot be mistaken for an answer. The worker stops at the end of stdin;
 * the runner kills it if an input does not finish in time.
 */
final class HarnessWorker {
    static final String READY = "ready";
    static final String INPUT_PREFIX = "x";
    static final String OK = "ok";
    static final String EXCEPTION_PREFIX = "exception ";

    private HarnessWorker() {
    }

    public static void main(String[] args) throws Exception {
        Path classDir = Path.of(args[0]);
        Path runtimeJar = Path.of(args[1]);
        String className = args[2];

        PrintStream answers = new PrintStream(System.out, true, StandardCharsets.UTF_8);
        System.setOut(System.err);
        BufferedReader requests = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8));
        answers.println(READY);
        for (String line = requests.readLine(); line != null; line = requests.readLine()) {
            byte[] input = HexFormat.of().parseHex(line.substring(INPUT_PREFIX.length()));
            String exception = run(classDir, runtimeJar, className, input);
            answers.println(exception == null ? OK : EXCEPTION_PREFIX + exception);
        }
    }

    /**
     * Runs the harness once, as Jazzer does: in a fresh class loader, with assertions enabled, and on a new thread (with
     * the default stack size, as before in the tool's own process). Returns the class name of the exception the
     * harness throws, null if it returns normally.
     */
    private static String run(Path classDir, Path runtimeJar, String className, byte[] input) throws Exception {
        try (URLClassLoader cl = new URLClassLoader(new URL[]{classDir.toUri().toURL(), runtimeJar.toUri().toURL()},
                ClassLoader.getPlatformClassLoader())) {
            cl.setDefaultAssertionStatus(true);
            Method target = cl.loadClass(className).getMethod(FuzzCommand.FUZZ_TARGET_METHOD, byte[].class);
            target.setAccessible(true);
            String[] exception = new String[1];
            Thread thread = new Thread(() -> {
                try {
                    target.invoke(null, (Object) input);
                } catch (InvocationTargetException e) {
                    exception[0] = e.getCause().getClass().getName();
                } catch (IllegalAccessException e) {
                    throw new IllegalStateException(e);
                }
            }, "harness");
            thread.start();
            thread.join();
            return exception[0];
        }
    }
}
