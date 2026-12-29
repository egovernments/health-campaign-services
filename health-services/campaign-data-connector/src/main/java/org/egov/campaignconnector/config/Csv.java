package org.egov.campaignconnector.config;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Small CSV reader: header row, quoted cells, doubled quotes. A cell can't hold a line break. */
final class Csv {

    private Csv() {}

    record Table(List<String> columns, List<Map<String, String>> rows) {}

    static Table read(Path file, String... requiredColumns) throws IOException {
        List<String> lines = Files.readAllLines(file);
        List<String> header = lines.isEmpty() ? List.of() : cells(lines.getFirst().replace("\uFEFF", ""));
        for (String column : requiredColumns) {
            if (!header.contains(column)) throw new ConfigException("column '" + column + "' is missing");
        }
        if (header.stream().filter(h -> !h.isEmpty()).distinct().count() < header.stream().filter(h -> !h.isEmpty()).count()) throw new ConfigException("a column is listed twice");
        List<Map<String, String>> rows = new ArrayList<>();
        for (String line : lines.subList(Math.min(1, lines.size()), lines.size())) {
            if (line.isBlank()) continue;
            List<String> cells = cells(line);
            // an unquoted comma would move every value after it into the wrong column
            if (cells.stream().skip(header.size()).anyMatch(c -> !c.isEmpty())) throw new ConfigException("more cells than columns, quote a cell that has a comma: " + line);
            Map<String, String> row = new LinkedHashMap<>();
            for (int i = 0; i < header.size(); i++) row.put(header.get(i), i < cells.size() ? cells.get(i) : "");
            rows.add(row);
        }
        return new Table(header.stream().filter(h -> !h.isEmpty()).toList(), rows);
    }

    private static List<String> cells(String line) {
        List<String> cells = new ArrayList<>();
        StringBuilder cell = new StringBuilder();
        boolean quoted = false;
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (quoted && c == '"' && i + 1 < line.length() && line.charAt(i + 1) == '"') {
                cell.append(c);
                i++;
            } else if (c == '"') {
                quoted = !quoted;
            } else if (c == ',' && !quoted) {
                cells.add(cell.toString().trim());
                cell.setLength(0);
            } else {
                cell.append(c);
            }
        }
        if (quoted) throw new ConfigException("a quote is not closed: " + line);
        cells.add(cell.toString().trim());
        return cells;
    }
}
