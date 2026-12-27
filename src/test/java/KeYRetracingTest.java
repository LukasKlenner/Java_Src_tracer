import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import srctracer.Main;
import srctracer.tools.KeY;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.fail;

/**
 * Retraces the trace of every test case with KeY. All test cases are annotated and proved before the tests, in a
 * single KeY process (so KeY and the JVM start only once); every test then checks the result of its own case.
 */
public class KeYRetracingTest {

    private static final Path RESOURCES_DIR = Path.of("src/test/resources/trace-tests/successful");

    /** Limit of a single proof (loading and automode), so a proof that does not terminate fails only its case. */
    private static final int PROOF_TIMEOUT_SECONDS = 300;

    private static final String LOG_START = "KeyProver: proving ";

    /** A prepared case: the directory of its proof obligation, and the exception of annotate (or null). */
    private record Case(Path outputDir, Exception annotateError) {
        Path proofFile() {
            return outputDir.resolve("proof.key");
        }
    }

    private static final Map<String, Case> provable = new HashMap<>();

    private static final Map<String, Case> unprovable = new HashMap<>();

    private static final Map<Path, KeY.ProofResult> results = new HashMap<>();

    static Stream<Arguments> testCases() throws IOException {
        try (var paths = Files.walk(RESOURCES_DIR)) {
            return paths
                    .filter(Files::isDirectory)
                    .filter(dir -> !dir.equals(RESOURCES_DIR))
                    .filter(dir ->
                            Files.isRegularFile(dir.resolve("Input.java"))
                                    && Files.isRegularFile(
                                    dir.resolve("expected.trace.txt")))
                    .sorted()
                    .map(dir -> Arguments.of(
                            RESOURCES_DIR.relativize(dir).toString().replace("\\", "/"),
                            dir))
                    .toList()
                    .stream();
        }
    }

    /** The test cases whose input has a contract. */
    static Stream<Arguments> contractTestCases() throws IOException {
        return testCases().filter(args -> {
            try {
                return Files.readString(((Path) args.get()[1]).resolve("Input.java")).contains("@ ensures");
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        });
    }

    /** Annotates all test cases and proves them in one KeY process. */
    @BeforeAll
    static void proveAll(@TempDir Path tempDir) throws Exception {
        int index = 0;
        for (Arguments args : testCases().toList()) {
            String testName = (String) args.get()[0];
            Path testDir = (Path) args.get()[1];
            Path outputDir = Files.createDirectories(tempDir.resolve("provable").resolve(String.valueOf(index++)));
            provable.put(testName, annotate(testName, testDir, testDir.resolve("Input.java"), outputDir));
        }
        index = 0;
        for (Arguments args : contractTestCases().toList()) {
            String testName = (String) args.get()[0];
            Path testDir = (Path) args.get()[1];
            Path caseDir = Files.createDirectories(tempDir.resolve("unprovable").resolve(String.valueOf(index++)));
            Path inputFile = caseDir.resolve("Input.java");
            Files.writeString(inputFile, Files.readString(testDir.resolve("Input.java"))
                    .replaceAll("@ ensures .*;", "@ ensures false;"));
            unprovable.put(testName, annotate(testName, testDir, inputFile, Files.createDirectory(caseDir.resolve("out"))));
        }

        List<Path> proofFiles = Stream.concat(provable.values().stream(), unprovable.values().stream())
                .map(Case::proofFile).filter(Files::isRegularFile).sorted().toList();
        Path log = tempDir.resolve("key.log");
        KeY key = new KeY(proofFiles, null, log);
        key.run(PROOF_TIMEOUT_SECONDS);
        for (Path proofFile : proofFiles) {
            results.put(proofFile, key.readProofResult(proofFile));
        }
        splitLog(log);
    }

    @ParameterizedTest(name = "[{index}] {0}")
    @MethodSource("testCases")
    void testRetracing(String testName, Path testDir) throws Exception {
        Case retraced = provable.get(testName);
        KeY.ProofResult result = result(retraced);
        if (result.status() != KeY.ProofStatus.CLOSED) {
            preserveArtifacts(testName, retraced.outputDir());
            fail("The proof is not closed: " + result + annotateMessage(retraced));
        }
    }

    /**
     * A contradiction between trace and program closes a proof as well. So the proof must stay open if the
     * postcondition of the test case is replaced by false.
     */
    @ParameterizedTest(name = "[{index}] {0}")
    @MethodSource("contractTestCases")
    void testUnprovableContract(String testName, Path testDir) throws Exception {
        Case retraced = unprovable.get(testName);
        KeY.ProofResult result = result(retraced);
        if (result.status() != KeY.ProofStatus.OPEN) {
            preserveArtifacts(testName + "-unprovable", retraced.outputDir());
            fail("The proof of a false postcondition is not open: " + result + annotateMessage(retraced));
        }
    }

    /** Traces the input and generates the proof obligation in {@code outputDir}. */
    private static Case annotate(String testName, Path testDir, Path inputFile, Path outputDir) throws Exception {
        try {
            List<String> cli = new ArrayList<>(List.of("annotate", "--strictRetracing"));
            cli.addAll(TraceRecordingTest.startMethodOptions(testDir));
            cli.addAll(List.of("-o", outputDir.toAbsolutePath().toString(), inputFile.toAbsolutePath().toString()));
            Main.main(cli.toArray(String[]::new));
            return new Case(outputDir, null);
        } catch (Exception e) {
            // the proof is attempted anyway if a proof obligation was written
            System.out.println("Exception during trace recording for test case: " + testName);
            return new Case(outputDir, e);
        }
    }

    /** The result of the proof of the case; KEY_ERROR if annotate wrote no proof obligation. */
    private static KeY.ProofResult result(Case retraced) {
        return results.getOrDefault(retraced.proofFile(), KeY.ProofResult.of(KeY.ProofStatus.KEY_ERROR));
    }

    private static String annotateMessage(Case retraced) {
        return retraced.annotateError() == null ? "" : " (annotate failed: " + retraced.annotateError() + ")";
    }

    /** Writes the part of the log of the KeY process that belongs to each proof as key.log next to its file. */
    private static void splitLog(Path log) throws IOException {
        if (!Files.exists(log)) return;
        Path current = null;
        StringBuilder part = new StringBuilder();
        for (String line : Files.readAllLines(log)) {
            if (line.startsWith(LOG_START)) {
                writeLogPart(current, part);
                current = Path.of(line.substring(LOG_START.length()).trim());
                part.setLength(0);
            }
            part.append(line).append(System.lineSeparator());
        }
        writeLogPart(current, part);
    }

    private static void writeLogPart(Path proofFile, StringBuilder part) throws IOException {
        if (proofFile != null) Files.writeString(proofFile.resolveSibling("key.log"), part);
    }

    private static void preserveArtifacts(String testName, Path outputDir) throws IOException {
        Path preserved = Path.of(
                "build",
                "failed-test-artifacts",
                testName
        );

        copyDirectory(outputDir, preserved);

        System.err.println(
                "Preserved failed test artifacts in: " +
                        preserved.toAbsolutePath()
        );
    }

    private static void copyDirectory(Path source, Path target) throws IOException {
        if (Files.exists(target)) {
            deleteRecursively(target);
        }

        Files.createDirectories(target);

        try (var paths = Files.walk(source)) {
            for (Path path : paths.toList()) {
                Path relative = source.relativize(path);
                Path destination = target.resolve(relative);

                if (Files.isDirectory(path)) {
                    Files.createDirectories(destination);
                } else {
                    Files.copy(
                            path,
                            destination,
                            StandardCopyOption.REPLACE_EXISTING,
                            StandardCopyOption.COPY_ATTRIBUTES
                    );
                }
            }
        }
    }

    private static void deleteRecursively(Path directory) throws IOException {
        if (!Files.exists(directory)) {
            return;
        }

        try (var paths = Files.walk(directory)) {
            paths.sorted(Comparator.reverseOrder())
                    .forEach(path -> {
                        try {
                            Files.deleteIfExists(path);
                        } catch (IOException e) {
                            throw new UncheckedIOException(e);
                        }
                    });
        } catch (UncheckedIOException e) {
            throw e.getCause();
        }
    }

}
