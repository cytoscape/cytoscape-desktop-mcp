package edu.ucsd.idekerlab.cytoscapemcp.tools;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * Reads the fields of one line of a delimited text file, such as CSV or TSV.
 *
 * <p>A field can be enclosed in double quotes, which are not part of its value. Inside the quotes
 * the delimiter is an ordinary character, and {@code ""} is a literal quote. A quote anywhere else,
 * as in {@code 5" primer}, is an ordinary character. A quoted field must end on the same line.
 */
final class DelimitedLine {

    private static final char QUOTE = '"';

    /** A quoted field between any of the delimiters that can be detected. */
    private static final Pattern QUOTED_FIELD =
            Pattern.compile("(?<=^|[\t,|;])\"[^\"]*+(?:\"\"[^\"]*+)*+\"(?=$|[\t,|;])");

    private DelimitedLine() {}

    /** Splits {@code line} at each delimiter outside of quotes. Empty fields are kept. */
    static String[] split(String line, char delimiter) {
        List<String> fields = new ArrayList<>();
        int start = 0;
        while (true) {
            int end = quotedFieldEnd(line, start, delimiter);
            if (end != -1) {
                fields.add(line.substring(start + 1, end - 1).replace("\"\"", "\""));
            } else {
                end = line.indexOf(delimiter, start);
                if (end == -1) end = line.length();
                fields.add(line.substring(start, end));
            }
            if (end == line.length()) return fields.toArray(new String[0]);
            start = end + 1;
        }
    }

    /** Counts how often {@code delimiter} occurs in {@code line} outside of quoted fields. */
    static int countDelimiters(String line, char delimiter) {
        String unquoted = QUOTED_FIELD.matcher(line).replaceAll("");
        return (int) unquoted.chars().filter(c -> c == delimiter).count();
    }

    /** Returns the index after the closing quote, or -1 if no quoted field begins at start. */
    private static int quotedFieldEnd(String line, int start, char delimiter) {
        if (start >= line.length() || line.charAt(start) != QUOTE) return -1;
        int i = start + 1;
        while ((i = line.indexOf(QUOTE, i)) != -1) {
            int next = i + 1;
            if (next == line.length() || line.charAt(next) == delimiter) return next;
            if (line.charAt(next) != QUOTE) return -1;
            i = next + 1;
        }
        return -1;
    }
}
