package srctracer;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.HexFormat;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.Callable;
import java.util.concurrent.FutureTask;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

/**
 * Runs the uninstrumented harness on single inputs, as Jazzer does: in a fresh class loader, with assertions enabled.
 *
 * <p>The inputs run one after another in a child JVM ({@link HarnessWorker}), which is started once and reused. If an
 * input does not finish within the timeout, the child is killed, which also stops the input (a thread in this JVM could
 * not be stopped and would keep a core busy), and the next input starts a new child. Close the runner to end the child.
 */
final class HarnessRunner implements AutoCloseable {
    private static final String END_OF_OUTPUT = "\u0000end"; // queued when the child's stdout ends
    private static final int START_TIMEOUT_SECONDS = 60;

    private final Path classDir;
    private final Path runtimeJar;
    private final String className;
    private final int timeoutSeconds;

    private Process worker;
    private Writer requests;
    private BlockingQueue<String> answers; // a new queue for every child, so a killed child cannot answer late

    /** @param classDir the compiled harness {@code className} and the classes it uses */
    HarnessRunner(Path classDir, Path runtimeJar, String className, int timeoutSeconds) {
        this.classDir = classDir;
        this.runtimeJar = runtimeJar;
        this.className = className;
        this.timeoutSeconds = timeoutSeconds;
    }

    ReplayOutcome run(byte[] input) throws Exception {
        if (worker == null) start();
        requests.write(HarnessWorker.INPUT_PREFIX + HexFormat.of().formatHex(input) + "\n");
        requests.flush();
        String answer = answers.poll(timeoutSeconds, TimeUnit.SECONDS);
        if (answer == null) {
            stop();
            return ReplayOutcome.TIMEOUT;
        }
        if (answer.equals(HarnessWorker.OK)) return ReplayOutcome.OK;
        if (answer.startsWith(HarnessWorker.EXCEPTION_PREFIX)) {
            return new ReplayOutcome("exception", answer.substring(HarnessWorker.EXCEPTION_PREFIX.length()));
        }
        Integer exitCode = stop();
        throw new IOException("Harness worker ended unexpectedly (exit code " + exitCode + ")");
    }

    private void start() throws Exception {
        String java = Path.of(System.getProperty("java.home"), "bin", "java").toString();
        ProcessBuilder builder = new ProcessBuilder(List.of(java, "-cp", System.getProperty("java.class.path"),
                HarnessWorker.class.getName(), classDir.toString(), runtimeJar.toString(), className));
        builder.redirectError(ProcessBuilder.Redirect.DISCARD); // output of the program under test
        worker = builder.start();
        requests = new OutputStreamWriter(worker.getOutputStream(), StandardCharsets.UTF_8);
        BlockingQueue<String> queue = new LinkedBlockingQueue<>();
        answers = queue;
        BufferedReader output = new BufferedReader(new InputStreamReader(worker.getInputStream(),
                StandardCharsets.UTF_8));
        Thread reader = new Thread(() -> {
            try {
                for (String line = output.readLine(); line != null; line = output.readLine()) queue.add(line);
            } catch (IOException ignored) {
                // the child was killed
            }
            queue.add(END_OF_OUTPUT);
        }, "harness-worker-output");
        reader.setDaemon(true);
        reader.start();
        String ready = queue.poll(START_TIMEOUT_SECONDS, TimeUnit.SECONDS);
        if (!HarnessWorker.READY.equals(ready)) {
            Integer exitCode = stop();
            throw new IOException("Harness worker did not start (exit code " + exitCode + ")");
        }
    }

    /** Kills the child; returns its exit code, null if unknown. */
    private Integer stop() throws InterruptedException {
        if (worker == null) return null;
        worker.destroyForcibly();
        boolean ended = worker.waitFor(10, TimeUnit.SECONDS);
        Integer exitCode = ended ? worker.exitValue() : null;
        worker = null;
        return exitCode;
    }

    @Override
    public void close() throws InterruptedException {
        if (worker == null) return;
        try {
            requests.close(); // the child ends at the end of its input
            if (!worker.waitFor(5, TimeUnit.SECONDS)) worker.destroyForcibly();
        } catch (IOException e) {
            worker.destroyForcibly();
        }
        worker = null;
    }

    /**
     * Runs the task on a daemon thread. After the timeout, the thread is abandoned: Java cannot stop it, so it keeps
     * running until the JVM exits. Only for tasks that end on their own, e.g. tracing an input whose untraced run
     * finished (the trace length limit stops it early).
     */
    static <T> T callWithTimeout(int timeoutSeconds, Callable<T> action) throws Exception {
        FutureTask<T> task = new FutureTask<>(action);
        Thread thread = new Thread(task, "with-timeout");
        thread.setDaemon(true);
        thread.start();
        return task.get(timeoutSeconds, TimeUnit.SECONDS);
    }
}
