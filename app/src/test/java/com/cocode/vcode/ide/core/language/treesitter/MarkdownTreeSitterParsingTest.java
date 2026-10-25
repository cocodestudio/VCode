package com.cocode.vcode.ide.core.language.treesitter;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import com.cocode.vcode.ide.core.language.ParseResult;
import com.cocode.vcode.ide.core.language.TextSource;
import com.cocode.vcode.ide.core.lsp.model.DocumentSymbol;
import com.cocode.vcode.ide.core.lsp.model.FoldingRange;
import com.cocode.vcode.ide.core.provider.MarkdownDocumentSymbolProvider;
import com.cocode.vcode.ide.core.provider.MarkdownFoldingRangeProvider;
import com.cocode.vcode.ide.core.service.TextSnapshot;

import org.junit.Test;

import java.util.List;

/**
 * Validates Markdown document parsing, ATX heading outline extraction,
 * and fenced code block folding range calculation.
 */
public class MarkdownTreeSitterParsingTest {

    @Test
    public void testAtxHeadingsAndOutline() {
        String md = "# Project Title\n"
                + "\n"
                + "A high-performance code editor for Android.\n"
                + "\n"
                + "## Architecture Overview\n"
                + "\n"
                + "MVVM with manual dependency injection.\n"
                + "\n"
                + "### Core Subsystems\n"
                + "\n"
                + "1. Document Store\n"
                + "2. Virtual File System\n"
                + "3. Tree-sitter Parser Pipeline\n"
                + "\n"
                + "## Getting Started\n"
                + "\n"
                + "Run gradle compile check.\n";

        TreeSitterSyntaxParser parser = new TreeSitterSyntaxParser("markdown");
        ParseResult result = parser.parse(TextSource.from(md), null);
        assertNotNull(result);

        TextSnapshot snapshot = new TextSnapshot("file:///workspace/README.md", 1, "markdown", md);
        MarkdownDocumentSymbolProvider symbolProvider = new MarkdownDocumentSymbolProvider();
        List<DocumentSymbol> symbols = symbolProvider.provideDocumentSymbols(snapshot, null);
        assertNotNull(symbols);
        assertFalse(symbols.isEmpty());

        assertEquals("Project Title", symbols.get(0).name);
        assertEquals("Architecture Overview", symbols.get(1).name);
        assertEquals("Core Subsystems", symbols.get(2).name);
        assertEquals("Getting Started", symbols.get(3).name);
    }

    @Test
    public void testFencedCodeBlockFolding() {
        String mdWithCode = "# Examples\n"
                + "\n"
                + "Here is a code block:\n"
                + "\n"
                + "```java\n"
                + "public class Example {\n"
                + "    public static void main(String[] args) {\n"
                + "        System.out.println(\"Hello world\");\n"
                + "    }\n"
                + "}\n"
                + "```\n"
                + "\n"
                + "Another section follows.\n";

        TreeSitterSyntaxParser parser = new TreeSitterSyntaxParser("markdown");
        ParseResult result = parser.parse(TextSource.from(mdWithCode), null);
        assertNotNull(result);

        TextSnapshot snapshot = new TextSnapshot("file:///workspace/GUIDE.md", 1, "markdown", mdWithCode);
        MarkdownFoldingRangeProvider foldingProvider = new MarkdownFoldingRangeProvider();
        List<FoldingRange> ranges = foldingProvider.provideFoldingRanges(snapshot, null);
        assertNotNull(ranges);
        assertFalse(ranges.isEmpty());

        FoldingRange codeBlockRange = ranges.get(0);
        assertEquals(4, codeBlockRange.startLine);
        assertEquals(10, codeBlockRange.endLine);
    }
}
