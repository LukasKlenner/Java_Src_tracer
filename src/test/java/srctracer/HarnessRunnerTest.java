package srctracer;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.nio.file.Path;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class HarnessRunnerTest {

    private static final String HARNESS = """
            class Harness {
                static int calls = 0;

                public static void %s(byte[] input) {
                    calls++; // a fresh class loader per input: always 1
                    if (calls != 1) throw new IllegalStateException("classes reused");
                    if (input.length == 0) return;
                    System.out.println("output of the program must not disturb the protocol");
                    switch (input[0]) {
                        case 1 -> throw new IllegalArgumentException();
                        case 2 -> { assert false; }
                        case 3 -> { while (true) { } }
                        default -> { }
                    }
                }
            }
            """.formatted(FuzzCommand.FUZZ_TARGET_METHOD);

    @Test
    @Timeout(60)
    void runsInputsAndStopsInputsThatDoNotEnd() throws Exception {
        Path runtimeJar = Main.resolveRuntimeJar(false);
        ProgramSources.SourceFile file = new ProgramSources.SourceFile(Path.of("Harness.java"), Path.of("Harness.java"));
        Path classDir = Main.compileToTempDir(Map.of(file, HARNESS), runtimeJar);
        try (HarnessRunner runner = new HarnessRunner(classDir, runtimeJar, "Harness", 2)) {
            assertEquals(ReplayOutcome.OK, runner.run(new byte[0]));
            assertEquals(ReplayOutcome.OK, runner.run(new byte[]{0}));
            assertEquals(new ReplayOutcome("exception", "java.lang.IllegalArgumentException"),
                    runner.run(new byte[]{1}));
            assertEquals(new ReplayOutcome("exception", "java.lang.AssertionError"), runner.run(new byte[]{2}));

            long start = System.currentTimeMillis();
            assertEquals(ReplayOutcome.TIMEOUT, runner.run(new byte[]{3}));
            long took = System.currentTimeMillis() - start;
            assertTrue(took >= 2000 && took < 15000, "timeout after " + took + " ms");

            // the next input runs in a new child process
            assertEquals(ReplayOutcome.OK, runner.run(new byte[]{0}));
            assertEquals(ReplayOutcome.TIMEOUT, runner.run(new byte[]{3}));
            assertEquals(new ReplayOutcome("exception", "java.lang.IllegalArgumentException"),
                    runner.run(new byte[]{1}));
        }
    }
}
