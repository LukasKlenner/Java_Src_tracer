package srctracer;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/** Parsing of traces and of Jazzer's log, which the numbers of the evaluation depend on. */
class CollectCommandTest {

    @Test
    void splitsTraceWithoutEndMarker() {
        assertEquals(List.of("T", "C1f", "I", "D3", "O", "R", "U"), TraceElements.split("TC1fID3ORUE"));
    }

    @Test
    void countsPrefixTreeNodes() {
        List<List<String>> traces = List.of(TraceElements.split("TIIRUE"), TraceElements.split("TORUE"),
                TraceElements.split("TIORUE"));
        // T, I (shared), I R U, O R U, and O R U below T
        assertEquals(11, TraceElements.prefixTreeNodes(traces));
        assertEquals(4, TraceElements.prefixTreeNodes(List.of(TraceElements.split("TIRUE"))));
    }

    @Test
    void readsFirstFindingAndExecutions() {
        String log = """
                #2	INITED cov: 5
                == Java Exception: java.lang.AssertionError
                #117	NEW    cov: 52
                == Java Exception: java.lang.ArithmeticException: / by zero
                #14841057	DONE   cov: 57
                """;
        assertEquals("assert", CollectCommand.firstFinding(log));
        assertEquals(14841057L, CollectCommand.executions(log));
        assertEquals("timeout", CollectCommand.firstFinding("==1== ERROR: libFuzzer: timeout after 5 seconds"));
        assertEquals("", CollectCommand.firstFinding("Done 5 runs"));
        assertNull(CollectCommand.executions(""));
    }
}
