package srctracer;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.net.URLClassLoader;
import java.nio.file.Path;
import java.util.concurrent.Callable;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/** Runs the uninstrumented harness on single inputs, as Jazzer does: in a fresh class loader, with assertions enabled. */
final class HarnessRunner {
    private final Path classDir;
    private final Path runtimeJar;
    private final String className;
    private final int timeoutSeconds;

    /** @param classDir the compiled harness {@code className} and the classes it uses */
    HarnessRunner(Path classDir, Path runtimeJar, String className, int timeoutSeconds) {
        this.classDir = classDir;
        this.runtimeJar = runtimeJar;
        this.className = className;
        this.timeoutSeconds = timeoutSeconds;
    }

    ReplayOutcome run(byte[] input) throws Exception {
        URLClassLoader cl = Main.createClassLoader(classDir, runtimeJar);
        cl.setDefaultAssertionStatus(true);
        try {
            ReplayOutcome outcome = callWithTimeout(timeoutSeconds, () -> {
                Method target = cl.loadClass(className).getMethod(FuzzCommand.FUZZ_TARGET_METHOD, byte[].class);
                target.setAccessible(true);
                try {
                    target.invoke(null, (Object) input);
                    return ReplayOutcome.OK;
                } catch (InvocationTargetException e) {
                    return ReplayOutcome.exception(e.getCause());
                }
            });
            cl.close();
            return outcome;
        } catch (TimeoutException e) {
            return ReplayOutcome.TIMEOUT;
        }
    }

    /**
     * Runs the task on a daemon thread. After the timeout, the thread is abandoned: Java cannot stop it, so it keeps
     * running until the JVM exits.
     */
    static <T> T callWithTimeout(int timeoutSeconds, Callable<T> action) throws Exception {
        FutureTask<T> task = new FutureTask<>(action);
        Thread thread = new Thread(task, "with-timeout");
        thread.setDaemon(true);
        thread.start();
        return task.get(timeoutSeconds, TimeUnit.SECONDS);
    }
}
