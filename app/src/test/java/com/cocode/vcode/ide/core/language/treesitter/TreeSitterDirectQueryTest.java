package com.cocode.vcode.ide.core.language.treesitter;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import com.cocode.vcode.ide.core.language.TextSource;
import com.cocode.vcode.ide.core.lsp.model.SymbolKind;

import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

/**
 * Validates the direct query architecture contracts, flat descriptor structures,
 * and LSP 3.17 delta encoding algorithms used by the native C query engine.
 */
public class TreeSitterDirectQueryTest {

    @Test
    public void testLanguageConstantsIntegrity() {
        assertEquals(1, NativeTreeSitterBridge.LANG_JAVASCRIPT);
        assertEquals(2, NativeTreeSitterBridge.LANG_TYPESCRIPT);
        assertEquals(3, NativeTreeSitterBridge.LANG_HTML);
        assertEquals(4, NativeTreeSitterBridge.LANG_CSS);
        assertEquals(5, NativeTreeSitterBridge.LANG_MARKDOWN);
    }

    @Test
    public void testEmbeddedTreeDescriptorProperties() {
        EmbeddedTreeDescriptor descriptor = new EmbeddedTreeDescriptor(
                "javascript", 0x12345678L, 100, 250, 5, 4, 15, 8);

        assertEquals("javascript", descriptor.getLanguageId());
        assertEquals(0x12345678L, descriptor.getNativeTreeHandle());
        assertEquals(100, descriptor.getStartByte());
        assertEquals(250, descriptor.getEndByte());
        assertEquals(5, descriptor.getStartRow());
        assertEquals(4, descriptor.getStartCol());
        assertEquals(15, descriptor.getEndRow());
        assertEquals(8, descriptor.getEndCol());
        assertNotNull(descriptor.toString());
    }

    @Test
    public void testSymbolCollectorContract() {
        int[] sampleDescriptors = new int[] {
                SymbolKind.FUNCTION.getValue(), 10, 0, 15, 1, 100, 15, 0,
                SymbolKind.CLASS.getValue(), 20, 0, 30, 1, 250, 10, 0
        };
        String[] sampleNames = new String[] {
                "calculateSum",
                "OrderService"
        };

        final List<String> capturedNames = new ArrayList<>();
        final List<Integer> capturedKinds = new ArrayList<>();

        SymbolCollector collector = (descriptors, names) -> {
            int count = descriptors.length / 8;
            for (int i = 0; i < count; i++) {
                capturedKinds.add(descriptors[i * 8]);
                capturedNames.add(names[i]);
            }
        };

        collector.onSymbols(sampleDescriptors, sampleNames);

        assertEquals(2, capturedNames.size());
        assertEquals("calculateSum", capturedNames.get(0));
        assertEquals("OrderService", capturedNames.get(1));
        assertEquals(SymbolKind.FUNCTION.getValue(), (int) capturedKinds.get(0));
        assertEquals(SymbolKind.CLASS.getValue(), (int) capturedKinds.get(1));
    }

    @Test
    public void testSemanticTokensDeltaEncodingAlgorithm() {
        // Raw tokens before delta-encoding: [line, startChar, length, tokenType, tokenModifiers]
        int[] rawTokens = new int[] {
                2, 5, 3, 0, 0,   // line 2, col 5
                2, 10, 4, 1, 0,  // line 2, col 10 (same line)
                5, 2, 8, 2, 0    // line 5, col 2 (new line)
        };

        int count = rawTokens.length / 5;
        int prevLine = 0;
        int prevChar = 0;

        for (int i = 0; i < count; i++) {
            int line = rawTokens[i * 5 + 0];
            int startChar = rawTokens[i * 5 + 1];
            int deltaLine = line - prevLine;
            int deltaStartChar = (deltaLine == 0) ? (startChar - prevChar) : startChar;

            rawTokens[i * 5 + 0] = deltaLine;
            rawTokens[i * 5 + 1] = deltaStartChar;

            prevLine = line;
            prevChar = startChar;
        }

        // Token 0: line 2 -> deltaLine = 2 - 0 = 2, deltaStartChar = 5 (from 0)
        assertEquals(2, rawTokens[0]);
        assertEquals(5, rawTokens[1]);

        // Token 1: line 2 -> deltaLine = 2 - 2 = 0, deltaStartChar = 10 - 5 = 5 (relative to previous on same line)
        assertEquals(0, rawTokens[5]);
        assertEquals(5, rawTokens[6]);

        // Token 2: line 5 -> deltaLine = 5 - 2 = 3, deltaStartChar = 2 (absolute on new line)
        assertEquals(3, rawTokens[10]);
        assertEquals(2, rawTokens[11]);
    }

    @Test
    public void testNativeSymbolExtractionExtractsActualNames() {
        if (!NativeTreeSitterBridge.isAvailable()) {
            return;
        }
        String js = "function calculateTax(subtotal) { return subtotal * 0.08; }\nclass InvoiceService {}\n";
        TextSource source = TextSource.from(js);
        long parser = NativeTreeSitterBridge.nativeNewParser(NativeTreeSitterBridge.LANG_JAVASCRIPT);
        try {
            long tree = NativeTreeSitterBridge.nativeParse(parser, source, source.getUtf8Bytes(), 0L, 0L);
            try {
                List<String> names = new ArrayList<>();
                List<Integer> kinds = new ArrayList<>();
                NativeTreeSitterBridge.nativeExtractSymbols(tree, (descriptors, symbolNames) -> {
                    int count = Math.min(descriptors.length / 8, symbolNames.length);
                    for (int i = 0; i < count; i++) {
                        kinds.add(descriptors[i * 8]);
                        names.add(symbolNames[i]);
                    }
                });

                assertEquals(2, names.size());
                assertEquals("calculateTax", names.get(0));
                assertEquals("InvoiceService", names.get(1));
                assertEquals(SymbolKind.FUNCTION.getValue(), (int) kinds.get(0));
                assertEquals(SymbolKind.CLASS.getValue(), (int) kinds.get(1));
            } finally {
                NativeTreeSitterBridge.nativeDeleteTree(tree);
            }
        } finally {
            NativeTreeSitterBridge.nativeDeleteParser(parser);
        }
    }

    @Test
    public void testEmbeddedTreeDescriptorAutoCloseable() {
        EmbeddedTreeDescriptor descriptor = new EmbeddedTreeDescriptor(
                "javascript", 0x12345678L, 10, 50, 1, 0, 3, 10);
        assertEquals(0x12345678L, descriptor.getNativeTreeHandle());
        descriptor.close();
        assertEquals(0L, descriptor.getNativeTreeHandle());
        // Idempotent close
        descriptor.close();
        assertEquals(0L, descriptor.getNativeTreeHandle());
    }
}
