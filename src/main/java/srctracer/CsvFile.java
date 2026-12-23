package srctracer;

import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;

/** Comma-separated file with a header line, flushed after every line. The values must not need quoting. */
final class CsvFile implements AutoCloseable {
    private final BufferedWriter writer;
    private final int columns;

    private CsvFile(BufferedWriter writer, int columns) {
        this.writer = writer;
        this.columns = columns;
    }

    static CsvFile create(Path file, String... header) throws IOException {
        CsvFile csv = new CsvFile(Files.newBufferedWriter(file), header.length);
        csv.write((Object[]) header);
        return csv;
    }

    /** Continues the file, or creates it with the header if it does not exist. */
    static CsvFile append(Path file, String... header) throws IOException {
        if (!Files.exists(file)) return create(file, header);
        return new CsvFile(Files.newBufferedWriter(file, StandardCharsets.UTF_8, StandardOpenOption.APPEND),
                header.length);
    }

    /** Writes a line; null becomes an empty value. */
    void write(Object... values) throws IOException {
        if (values.length != columns) throw new IllegalArgumentException(values.length + " values, not " + columns);
        List<String> cells = new ArrayList<>();
        for (Object value : values) {
            cells.add(value == null ? "" : value.toString());
        }
        writer.write(String.join(",", cells));
        writer.newLine();
        writer.flush();
    }

    /** The lines after the header, split into their values; no lines if the file does not exist. */
    static List<String[]> readRows(Path file) throws IOException {
        if (!Files.exists(file)) return List.of();
        List<String[]> rows = new ArrayList<>();
        for (String line : Files.readAllLines(file).stream().skip(1).toList()) {
            rows.add(line.split(",", -1));
        }
        return rows;
    }

    @Override
    public void close() throws IOException {
        writer.close();
    }
}
