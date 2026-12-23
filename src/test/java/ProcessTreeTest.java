import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import srctracer.tools.ToolsUtils;

import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Killing KeY must also kill the z3 it started; tested with a Java process that starts a sleeping child. */
public class ProcessTreeTest {

    private static final long SLEEP_MILLIS = 120_000;

    @Test
    @Timeout(60)
    void killsProcessAndDescendants() throws Exception {
        Process parent = start("parent");
        try {
            List<ProcessHandle> children;
            while ((children = parent.descendants().toList()).isEmpty()) {
                assertTrue(parent.isAlive(), "the parent ended without starting its child");
                Thread.sleep(50);
            }

            ToolsUtils.destroyProcessTree(parent);

            assertTrue(parent.waitFor(10, TimeUnit.SECONDS), "the parent is still running");
            for (ProcessHandle child : children) {
                child.onExit().get(10, TimeUnit.SECONDS);
                assertFalse(child.isAlive(), "the child is still running");
            }
        } finally {
            parent.descendants().forEach(ProcessHandle::destroyForcibly);
            parent.destroyForcibly();
        }
    }

    private static Process start(String role) throws Exception {
        return new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-cp", System.getProperty("java.class.path"), ProcessTreeTest.class.getName(), role)
                .redirectErrorStream(true)
                .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                .start();
    }

    public static void main(String[] args) throws Exception {
        if (args[0].equals("parent")) start("child");
        Thread.sleep(SLEEP_MILLIS);
    }
}
