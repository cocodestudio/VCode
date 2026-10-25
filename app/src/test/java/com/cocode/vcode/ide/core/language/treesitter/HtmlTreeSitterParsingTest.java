package com.cocode.vcode.ide.core.language.treesitter;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import com.cocode.vcode.ide.core.language.ParseResult;
import com.cocode.vcode.ide.core.language.TextSource;
import com.cocode.vcode.ide.core.lsp.model.DocumentSymbol;
import com.cocode.vcode.ide.core.lsp.model.FoldingRange;
import com.cocode.vcode.ide.core.provider.HtmlDocumentSymbolProvider;
import com.cocode.vcode.ide.core.provider.HtmlFoldingRangeProvider;
import com.cocode.vcode.ide.core.service.TextSnapshot;

import org.junit.Test;

import java.util.List;

/**
 * Validates HTML syntax parsing, outline symbols, and folding ranges
 * for unclosed tags, deep element nesting, and embedded script/style blocks.
 */
public class HtmlTreeSitterParsingTest {

    @Test
    public void testNestedElementsAndUnclosedTags() {
        String html = "<!DOCTYPE html>\n"
                + "<html>\n"
                + "  <head>\n"
                + "    <title>Test Page</title>\n"
                + "  </head>\n"
                + "  <body>\n"
                + "    <div class=\"container\">\n"
                + "      <p>Paragraph with unclosed <span>inner tag\n"
                + "      <p>Another paragraph\n"
                + "    </div>\n"
                + "  </body>\n"
                + "</html>\n";

        TreeSitterSyntaxParser parser = new TreeSitterSyntaxParser("html");
        ParseResult result = parser.parse(TextSource.from(html), null);
        assertNotNull(result);

        TextSnapshot snapshot = new TextSnapshot("file:///workspace/index.html", 1, "html", html);
        HtmlDocumentSymbolProvider symbolProvider = new HtmlDocumentSymbolProvider();
        List<DocumentSymbol> symbols = symbolProvider.provideDocumentSymbols(snapshot, null);
        assertNotNull(symbols);
        assertFalse(symbols.isEmpty());

        HtmlFoldingRangeProvider foldingProvider = new HtmlFoldingRangeProvider();
        List<FoldingRange> ranges = foldingProvider.provideFoldingRanges(snapshot, null);
        assertNotNull(ranges);
        assertFalse(ranges.isEmpty());
    }

    @Test
    public void testEmbeddedScriptAndStyleBlocks() {
        String htmlWithInjections = "<!DOCTYPE html>\n"
                + "<html>\n"
                + "  <head>\n"
                + "    <style>\n"
                + "      .container { display: flex; color: #333; }\n"
                + "      @media (max-width: 600px) { .container { flex-direction: column; } }\n"
                + "    </style>\n"
                + "  </head>\n"
                + "  <body>\n"
                + "    <script>\n"
                + "      function initApp() {\n"
                + "          console.log('App initialized');\n"
                + "      }\n"
                + "    </script>\n"
                + "  </body>\n"
                + "</html>\n";

        TreeSitterSyntaxParser parser = new TreeSitterSyntaxParser("html");
        ParseResult result = parser.parse(TextSource.from(htmlWithInjections), null);
        assertNotNull(result);

        TextSnapshot snapshot = new TextSnapshot("file:///workspace/embedded.html", 1, "html", htmlWithInjections);
        HtmlDocumentSymbolProvider symbolProvider = new HtmlDocumentSymbolProvider();
        List<DocumentSymbol> symbols = symbolProvider.provideDocumentSymbols(snapshot, null);
        assertNotNull(symbols);
        assertFalse(symbols.isEmpty());

        HtmlFoldingRangeProvider foldingProvider = new HtmlFoldingRangeProvider();
        List<FoldingRange> ranges = foldingProvider.provideFoldingRanges(snapshot, null);
        assertNotNull(ranges);
        assertFalse(ranges.isEmpty());
    }
}
