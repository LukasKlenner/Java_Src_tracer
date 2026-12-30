import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import srctracer.Main;
import srctracer.trace.Trace;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Records the cases of {@link TraceRecordingTest} with the binary runtime and checks that the decoded binary trace
 * equals the expected text trace, i.e. that the binary runtime records the same elements as the text runtime.
 */
public class BinaryTraceRecordingTest {

    static Stream<Arguments> testCases() throws IOException {
        return TraceRecordingTest.testCases();
    }

    @ParameterizedTest(name = "[{index}] {0}")
    @MethodSource("testCases")
    void testBinaryTraceRecording(String testName, Path testDir, @TempDir Path tempDir) throws Exception {
        List<String> cli = new ArrayList<>(List.of("trace", "--binary"));
        cli.addAll(TraceRecordingTest.startMethodOptions(testDir));
        cli.addAll(List.of("-o", tempDir.toAbsolutePath().toString(),
                testDir.resolve("Input.java").toAbsolutePath().toString()));
        try {
            Main.main(cli.toArray(String[]::new));
        } catch (Exception e) {
            // as in TraceRecordingTest, only the trace is of interest
            e.printStackTrace();
        }

        Path outputTrace = tempDir.resolve("Input.trace");
        assertTrue(Files.exists(outputTrace), "Missing output trace file: " + outputTrace);
        String actual = Trace.parseBinaryTrace(Files.readAllBytes(outputTrace)).toText()
                .replaceAll("C[0-9a-f]+", "C*");
        String expected = Files.readString(testDir.resolve("expected.trace.txt"));
        assertEquals(expected, actual, "Trace mismatch for test case: " + testName);
    }

    /** Catch indices and array lengths that need more than 16 bits are recorded as by the text runtime. */
    @org.junit.jupiter.api.Test
    void testLargeNumbers(@TempDir Path tempDir) throws Exception {
        Path input = tempDir.resolve("Input.java");
        Files.writeString(input, """
                class Input {
                    public static void main(String[] args) {
                        int caught = 0;
                        for (int i = 0; i < 70000; i++) {
                            try {
                                if (i % 10000 == 0) throw new RuntimeException();
                            } catch (IllegalStateException e) {
                                caught--;
                            } catch (RuntimeException e) {
                                caught++;
                            }
                        }
                        int[] large = new int[100000 + caught];
                    }
                }
                """);
        Path textDir = tempDir.resolve("text");
        Path binaryDir = tempDir.resolve("binary");
        Main.main(new String[]{"trace", "-o", textDir.toString(), input.toString()});
        Main.main(new String[]{"trace", "--binary", "-o", binaryDir.toString(), input.toString()});
        String text = Files.readString(textDir.resolve("Input.trace.txt"));
        String decoded = Trace.parseBinaryTrace(Files.readAllBytes(binaryDir.resolve("Input.trace"))).toText();
        assertTrue(text.contains("J1d4c1"), "catch index above 16 bits expected in " + text.substring(text.length() - 200));
        assertEquals(text, decoded);
    }
}
