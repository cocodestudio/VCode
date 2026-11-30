package com.cocode.vcode.ide.core.language.treesitter;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import com.cocode.vcode.ide.core.language.ParseResult;
import com.cocode.vcode.ide.core.language.TextSource;
import com.cocode.vcode.ide.core.lsp.model.DocumentSymbol;
import com.cocode.vcode.ide.core.lsp.model.FoldingRange;
import com.cocode.vcode.ide.core.provider.CssDocumentSymbolProvider;
import com.cocode.vcode.ide.core.provider.CssFoldingRangeProvider;
import com.cocode.vcode.ide.core.service.TextSnapshot;

import org.junit.Test;

import java.util.List;

/**
 * Validates CSS syntax parsing, document symbols, and block folding
 * covering media queries, nested rules, and custom variables.
 */
public class CssTreeSitterParsingTest {

    @Test
    public void testMediaQueriesAndCustomProperties() {
        String css = ":root {\n"
                + "  --primary-color: #007acc;\n"
                + "  --font-base: 'Inter', sans-serif;\n"
                + "}\n"
                + "\n"
                + ".editor-container {\n"
                + "  background: var(--primary-color);\n"
                + "  padding: 16px;\n"
                + "}\n"
                + "\n"
                + "@media screen and (min-width: 768px) {\n"
                + "  .editor-container {\n"
                + "    padding: 32px;\n"
                + "  }\n"
                + "}\n";

        TreeSitterSyntaxParser parser = new TreeSitterSyntaxParser("css");
        ParseResult result = parser.parse(TextSource.from(css), null);
        assertNotNull(result);

        TextSnapshot snapshot = new TextSnapshot("file:///workspace/styles.css", 1, "css", css);
        CssDocumentSymbolProvider symbolProvider = new CssDocumentSymbolProvider();
        List<DocumentSymbol> symbols = symbolProvider.provideDocumentSymbols(snapshot, null);
        assertNotNull(symbols);
        assertFalse(symbols.isEmpty());

        CssFoldingRangeProvider foldingProvider = new CssFoldingRangeProvider();
        List<FoldingRange> ranges = foldingProvider.provideFoldingRanges(snapshot, null);
        assertNotNull(ranges);
        assertFalse(ranges.isEmpty());
    }

    @Test
    public void testNestedRulesAndKeyframes() {
        String css = "@keyframes slideIn {\n"
                + "  from {\n"
                + "    transform: translateX(-100%);\n"
                + "  }\n"
                + "  to {\n"
                + "    transform: translateX(0);\n"
                + "  }\n"
                + "}\n"
                + "\n"
                + ".banner {\n"
                + "  animation: slideIn 0.3s ease-out;\n"
                + "  .title {\n"
                + "    font-size: 24px;\n"
                + "  }\n"
                + "}\n";

        TreeSitterSyntaxParser parser = new TreeSitterSyntaxParser("css");
        ParseResult result = parser.parse(TextSource.from(css), null);
        assertNotNull(result);

        TextSnapshot snapshot = new TextSnapshot("file:///workspace/animation.css", 1, "css", css);
        CssFoldingRangeProvider foldingProvider = new CssFoldingRangeProvider();
        List<FoldingRange> ranges = foldingProvider.provideFoldingRanges(snapshot, null);
        assertNotNull(ranges);
        assertFalse(ranges.isEmpty());
    }
}
