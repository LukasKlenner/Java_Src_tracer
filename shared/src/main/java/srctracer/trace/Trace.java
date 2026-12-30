package srctracer.trace;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static srctracer.trace.TextTraceConstants.TEXT_CALL;
import static srctracer.trace.TextTraceConstants.TEXT_CATCH;
import static srctracer.trace.TextTraceConstants.TEXT_DIM;
import static srctracer.trace.TextTraceConstants.TEXT_DIM_END;
import static srctracer.trace.TextTraceConstants.TEXT_ELSE;
import static srctracer.trace.TextTraceConstants.TEXT_END;
import static srctracer.trace.TextTraceConstants.TEXT_IF;
import static srctracer.trace.TextTraceConstants.TEXT_RETURN;
import static srctracer.trace.TextTraceConstants.TEXT_TRY;
import static srctracer.trace.TextTraceConstants.TEXT_TRY_END;

public class Trace {

    private final TraceElement[] elements;

    public Trace(TraceElement[] elements) {
        this.elements = elements;
    }

    public TraceElement[] getElements() {
        return elements;
    }

    public static Trace parseTrace(Path traceFile) throws IOException {
        String text = Files.readString(traceFile);
        return parseTraceFromString(text);
    }

    public static Trace parseTraceFromString(String text) {
        StringReader reader = new StringReader(text);
        List<TraceElement> elements = new ArrayList<>();

        while (reader.hasNext()) {
            char c = reader.read();
            switch (c) {
                case TEXT_CALL -> {
                    int id = readHexNumber(reader);
                    elements.add(new TraceElement.Call(id));
                }
                case TEXT_CATCH -> {
                    int id = readHexNumber(reader);
                    elements.add(new TraceElement.Catch(id));
                }
                case TEXT_DIM -> {
                    int dim = readHexNumber(reader);
                    elements.add(new TraceElement.Dim(dim));
                }
                case TEXT_IF -> elements.add(new TraceElement.If());
                case TEXT_ELSE -> elements.add(new TraceElement.Else());
                case TEXT_RETURN -> elements.add(new TraceElement.Return());
                case TEXT_TRY -> elements.add(new TraceElement.Try());
                case TEXT_TRY_END -> elements.add(new TraceElement.TryEnd());
                case TEXT_END -> elements.add(new TraceElement.END());
                default -> throw new IllegalArgumentException("Unexpected character in trace file: " + c);
            }
        }

        return new Trace(elements.toArray(new TraceElement[0]));
    }

    /**
     * Parses a trace written by the binary runtime ({@code runtime-binary}). The if/else decisions packed into one
     * byte become single {@link TraceElement.If}/{@link TraceElement.Else} elements, as in the text format.
     */
    public static Trace parseBinaryTrace(byte[] bytes) {
        List<TraceElement> elements = new ArrayList<>();
        int pos = 0;
        while (pos < bytes.length) {
            int b = bytes[pos++] & 0xFF;
            if ((b & ByteTraceConstants.IE_TEST) != 0) {
                // leading ones, then a zero as marker, then the decisions (first one in the highest bit)
                int marker = 7;
                while (marker >= 0 && (b & (1 << marker)) != 0) marker--;
                if (marker < 0) throw new IllegalArgumentException("IE byte without decisions at " + (pos - 1));
                for (int bit = marker - 1; bit >= 0; bit--) {
                    elements.add((b & (1 << bit)) != 0 ? new TraceElement.If() : new TraceElement.Else());
                }
            } else if (b < 0x40) {
                // FUNC_4/12/20/28: the high nibble gives the number of following bytes, big-endian
                int extra = b >> 4;
                int id = b & 0x0F;
                for (int i = 0; i < extra; i++) id = (id << 8) | (bytes[pos++] & 0xFF);
                elements.add(new TraceElement.Call(id));
            } else if (b == ByteTraceConstants.FUNC_32) {
                int id = 0;
                for (int i = 0; i < 4; i++) id = (id << 8) | (bytes[pos++] & 0xFF);
                elements.add(new TraceElement.Call(id));
            } else if (b == ByteTraceConstants.FUNC_ANON) {
                elements.add(new TraceElement.Call(0));
            } else if (b == ByteTraceConstants.RETURN) {
                elements.add(new TraceElement.Return());
            } else if (b == ByteTraceConstants.TRY) {
                elements.add(new TraceElement.Try());
            } else if (b == ByteTraceConstants.UNTRY) {
                elements.add(new TraceElement.TryEnd());
            } else if (b == ByteTraceConstants.END) {
                elements.add(new TraceElement.END());
            } else if ((b & ByteTraceConstants.ELEM2_TYPE) == ByteTraceConstants.CATCH_T
                    || (b & ByteTraceConstants.ELEM2_TYPE) == ByteTraceConstants.DATA) {
                int len = switch (b & ByteTraceConstants.LEN_MASK) {
                    case ByteTraceConstants.LEN_0 -> 0;
                    case ByteTraceConstants.LEN_8 -> 1;
                    case ByteTraceConstants.LEN_16 -> 2;
                    case ByteTraceConstants.LEN_32 -> 4;
                    case ByteTraceConstants.LEN_64 -> 8;
                    default -> throw new IllegalArgumentException("Unsupported number length at " + (pos - 1));
                };
                long num = 0;
                for (int i = 0; i < len; i++) num |= (long) (bytes[pos++] & 0xFF) << (8 * i);
                elements.add((b & ByteTraceConstants.ELEM2_TYPE) == ByteTraceConstants.CATCH_T
                        ? new TraceElement.Catch(Math.toIntExact(num))
                        : new TraceElement.Dim(Math.toIntExact(num)));
            } else {
                throw new IllegalArgumentException(String.format("Unexpected byte 0x%02x at %d", b, pos - 1));
            }
        }
        return new Trace(elements.toArray(new TraceElement[0]));
    }

    /** The trace in the text format (as written by the text runtime). */
    public String toText() {
        StringBuilder sb = new StringBuilder();
        for (TraceElement element : elements) {
            switch (element) {
                case TraceElement.Call c -> sb.append(TEXT_CALL).append(Integer.toHexString(c.functionID()));
                case TraceElement.Catch c -> sb.append(TEXT_CATCH).append(Integer.toHexString(c.catchIndex()));
                case TraceElement.Dim d -> sb.append(TEXT_DIM).append(Integer.toHexString(d.dimension()));
                case TraceElement.If i -> sb.append(TEXT_IF);
                case TraceElement.Else e -> sb.append(TEXT_ELSE);
                case TraceElement.Return r -> sb.append(TEXT_RETURN);
                case TraceElement.Try t -> sb.append(TEXT_TRY);
                case TraceElement.TryEnd t -> sb.append(TEXT_TRY_END);
                case TraceElement.END e -> sb.append(TEXT_END);
            }
        }
        return sb.toString();
    }

    private static int readHexNumber(StringReader reader) {
        StringBuilder sb = new StringBuilder();
        while (reader.hasNext() && isHexDigit(reader.peek())) {
            sb.append(reader.read());
        }
        return Integer.parseInt(sb.toString(), 16);
    }

    private static boolean isHexDigit(char c) {
        return (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f');
    }

    private static class StringReader {

        private final String string;
        private int index = 0;

        private StringReader(String string) {
            this.string = string;
        }

        public char peek() {
            return string.charAt(index);
        }

        public char read() {
            return string.charAt(index++);
        }

        public boolean hasNext() {
            return index < string.length();
        }

    }
}
