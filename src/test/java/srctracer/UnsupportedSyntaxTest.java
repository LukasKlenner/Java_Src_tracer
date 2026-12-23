package srctracer;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import srctracer.database.InMemoryFunctionDatabase;
import srctracer.instrumenter.Instrumenter;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Syntax that KeY would retrace differently has to be rejected by the instrumenter. */
class UnsupportedSyntaxTest {

    @Test
    void rejectsSwitchEntryWithSeveralLabels(@TempDir Path tempDir) throws IOException {
        Path input = Files.writeString(tempDir.resolve("Input.java"), """
                class Input {
                    static int f(int x) {
                        switch (x) {
                            case 1, 2: return 1;
                            default: return 0;
                        }
                    }
                }
                """);
        Instrumenter instrumenter =
                new Instrumenter(new InMemoryFunctionDatabase(), List.of(tempDir), List.of(), "f");

        RuntimeException e = assertThrows(RuntimeException.class, () -> instrumenter.transformToString(input));
        assertTrue(e.getMessage().contains("one label per switch entry"), e.getMessage());
    }
}
