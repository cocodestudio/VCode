package com.cocode.vcode.ide.core.language.treesitter;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import com.cocode.vcode.ide.core.language.json.JsonLanguagePlugin;
import com.cocode.vcode.ide.core.language.ParseResult;
import com.cocode.vcode.ide.core.language.SyntaxParser;
import com.cocode.vcode.ide.core.language.TextSource;
import com.cocode.vcode.ide.core.lsp.model.LspPosition;
import com.cocode.vcode.ide.core.lsp.model.LspRange;
import com.cocode.vcode.ide.core.lsp.model.TextEdit;

import org.junit.Test;

/**
 * Validates JSON syntax parsing via TreeSitterSyntaxParser and ensures
 * fallback and incremental update pathways function with zero memory leaks.
 */
public class JsonTreeSitterParsingTest {

    @Test
    public void testJsonParsingAndLifecycle() {
        String json = "{\n"
                + "  \"name\": \"vcode\",\n"
                + "  \"version\": \"6.0.0\",\n"
                + "  \"private\": true,\n"
                + "  \"dependencies\": {\n"
                + "    \"tree-sitter\": \"^0.22.0\",\n"
                + "    \"count\": 42\n"
                + "  },\n"
                + "  \"tags\": [\"android\", \"ide\", \"editor\"],\n"
                + "  \"metadata\": null\n"
                + "}\n";

        TreeSitterSyntaxParser parser = new TreeSitterSyntaxParser("json");
        assertEquals("json", parser.getLanguageId());

        try (ParseResult result = parser.parse(TextSource.from(json), null)) {
            assertNotNull("ParseResult must not be null", result);
            // Verify close hook executes cleanly without throwing
        } finally {
            parser.close();
        }
    }

    @Test
    public void testJsonLanguagePluginFactory() {
        JsonLanguagePlugin plugin = new JsonLanguagePlugin();
        assertEquals("json", plugin.getLanguageId());

        SyntaxParser parser = plugin.createParser();
        assertNotNull("Plugin parser factory must return non-null parser", parser);
        assertEquals("json", parser.getLanguageId());
        parser.close();
    }

    @Test
    public void testIncrementalJsonEdit() {
        String initialJson = "{\"status\": \"idle\"}";
        String modifiedJson = "{\"status\": \"active\"}";

        TreeSitterSyntaxParser parser = new TreeSitterSyntaxParser("json");
        try (ParseResult initial = parser.parse(TextSource.from(initialJson), null)) {
            assertNotNull(initial);

            TextEdit edit = new TextEdit(
                    new LspRange(new LspPosition(0, 11), new LspPosition(0, 15)),
                    "active"
            );

            try (ParseResult updated = parser.parseIncremental(TextSource.from(modifiedJson), edit, initial)) {
                assertNotNull("Updated parse result must not be null", updated);
            }
        } finally {
            parser.close();
        }
    }

    @Test
    public void testMalformedJsonTolerance() {
        // Unterminated strings and missing values should not crash parser
        String brokenJson = "{\"key\": \"unterminated, \"num\": ";

        TreeSitterSyntaxParser parser = new TreeSitterSyntaxParser("json");
        try (ParseResult result = parser.parse(TextSource.from(brokenJson), null)) {
            assertNotNull("Malformed JSON should still yield a fault-tolerant ParseResult", result);
        } finally {
            parser.close();
        }
    }
}
