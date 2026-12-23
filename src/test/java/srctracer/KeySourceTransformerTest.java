package srctracer;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The source for KeY has to contain the JML comments of the original source. */
class KeySourceTransformerTest {

    @Test
    void keepsJmlModifiers(@TempDir Path tempDir) throws IOException {
        String source = """
                public /*@ pure @*/ class Input {
                    private /*@ spec_public @*/ /*@ nullable @*/ int[] field;
                    private /*@ nullable @*/ Object[][] first, second;

                    /*@ normal_behavior
                      @ ensures true;
                      @*/
                    public static /*@ nullable @*/ int[] array(/*@ nullable @*/ int[] a, final /*@ nullable @*/ int[] b) {
                        return a;
                    }

                    public /*@ pure @*/ static /*@ spec_public @*/ /*@ nullable @*/ Object[][] several() {
                        return null;
                    }

                    public /*@ pure @*/ int primitive() {
                        return 1;
                    }
                }
                """;
        Path input = Files.writeString(tempDir.resolve("Input.java"), source);
        String printed = new KeySourceTransformer("array").transformToString(input);

        assertEquals(List.of(), KeySourceTransformer.findLostJml(source, printed));
        String singleLine = printed.replaceAll("\\s+", " ");
        assertTrue(singleLine.contains("public /*@ pure @*/ class Input {"), printed);
        // KeY rejects a modifier between type and name
        assertTrue(singleLine.contains("private /*@ spec_public @*/ /*@ nullable @*/ int[] field;"), printed);
        assertTrue(singleLine.contains("private /*@ nullable @*/ Object[][] first, second;"), printed);
        assertTrue(singleLine.contains("public static /*@ nullable @*/ int[] array("), printed);
        assertTrue(singleLine.contains("public /*@ pure @*/ static /*@ spec_public @*/ /*@ nullable @*/ Object[][] several("), printed);
    }

    @Test
    void findsLostJml() {
        String source = "class Input { /*@ pure @*/ int f() { return 1; } /*@ pure @*/ int g() { return 1; } /* no JML */ }";
        String printed = "class Input { int f() { return 1; } /*@ pure @*/ int g() { return 1; } }";
        assertEquals(List.of("@ pure @"), KeySourceTransformer.findLostJml(source, printed));
    }
}
