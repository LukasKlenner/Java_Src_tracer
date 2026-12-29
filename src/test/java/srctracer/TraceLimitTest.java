package srctracer;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.lang.reflect.Method;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TraceLimitTest {

    /** A program that would write trace elements for a very long time; it calls the runtime like instrumented code. */
    private static final String PROGRAM = """
            class Endless {
                public static void run(byte[] input) {
                    for (long i = 0; i < Long.MAX_VALUE; i++) {
                        srctracer.Trace._IF();
                    }
                }
            }
            """;

    @Test
    @Timeout(20)
    void stopsTheProgramAtTheTraceLengthLimit() throws Exception {
        Path runtimeJar = Main.resolveRuntimeJar(false);
        ProgramSources.SourceFile file = new ProgramSources.SourceFile(Path.of("Endless.java"), Path.of("Endless.java"));
        Path classDir = Main.compileToTempDir(Map.of(file, PROGRAM), runtimeJar);
        try (URLClassLoader cl = Main.createClassLoader(classDir, runtimeJar)) {
            Method run = cl.loadClass("Endless").getMethod("run", byte[].class);
            byte[] trace = Main.recordTrace(cl, false, false, 1000, () -> Main.invoke(run, new byte[0]));
            String text = new String(trace, StandardCharsets.UTF_8);
            assertEquals(1000, text.length());
            assertTrue(text.endsWith("I".repeat(900)), text);
        }
    }
}
