package edu.ucsd.idekerlab.cytoscapemcp.tools;

import org.junit.Test;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;

public class DelimitedLineTest {

    private static void assertSplit(String line, char delimiter, String... expected) {
        assertArrayEquals(expected, DelimitedLine.split(line, delimiter));
    }

    @Test
    public void plainFields_splitAtDelimiter() {
        assertSplit("a,b,c", ',', "a", "b", "c");
        assertSplit("a|b|c", '|', "a", "b", "c");
        assertSplit(",a,,", ',', "", "a", "", "");
        assertSplit("", ',', "");
    }

    @Test
    public void quotedFields_quotesRemovedAndDelimiterKept() {
        assertSplit("\"a, b\",c", ',', "a, b", "c");
        assertSplit("a,\"\",\"b\"", ',', "a", "", "b");
        assertSplit("\"say \"\"hi\"\"\",\"\"\"\"", ',', "say \"hi\"", "\"");
    }

    @Test
    public void quotesThatDoNotEncloseAField_kept() {
        assertSplit("5\" primer,3' end", ',', "5\" primer", "3' end");
        assertSplit("\"open,b", ',', "\"open", "b");
        assertSplit("\"a\" b,c", ',', "\"a\" b", "c");
    }

    @Test
    public void countDelimiters_ignoresQuotedFields() {
        assertEquals(1, DelimitedLine.countDelimiters("\"a, b\",c", ','));
        assertEquals(0, DelimitedLine.countDelimiters("a,\"b|c\",d", '|'));
        assertEquals(1, DelimitedLine.countDelimiters("5\" primer,3\" end", ','));
    }
}
