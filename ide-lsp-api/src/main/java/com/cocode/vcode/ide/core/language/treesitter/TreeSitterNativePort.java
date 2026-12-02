package com.cocode.vcode.ide.core.language.treesitter;

import com.cocode.vcode.ide.core.language.TextSource;
import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;

import java.util.Collections;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Pure-Java contract decoupling Tree-sitter consumers in LSP/index/language modules
 * from the Android JNI library module owning {@code libvcode-treesitter.so}.
 */
public interface TreeSitterNativePort {

    int LANG_NONE = 0;
    int LANG_JAVASCRIPT = 1;
    int LANG_TYPESCRIPT = 2;
    int LANG_HTML = 3;
    int LANG_CSS = 4;
    int LANG_MARKDOWN = 5;
    int LANG_JSON = 6;
    int LANG_MARKDOWN_INLINE = 7;

    int FOLD_KIND_BLOCK = 0;
    int FOLD_KIND_COMMENT = 1;
    int FOLD_KIND_IMPORTS = 2;
    int FOLD_KIND_REGION = 3;

    static int resolveGrammarId(@Nullable String languageId) {
        if (languageId == null) {
            return LANG_NONE;
        }
        Integer id = GrammarIds.TABLE.get(languageId.trim().toLowerCase(Locale.ROOT));
        return id != null ? id : LANG_NONE;
    }

    boolean isAvailable();

    long newParser(int langId);

    long parse(long parserPtr, @Nullable TextSource source, @Nullable byte[] utf8Bytes,
               long oldTreePtr, long cancellationFlagPtr);

    default long parse(long parserPtr, @Nullable TextSource source,
                       long oldTreePtr, long cancellationFlagPtr) {
        return parse(parserPtr, source, null, oldTreePtr, cancellationFlagPtr);
    }

    void editTree(long treeHandle, int startByte, int oldEndByte, int newEndByte,
                  int startRow, int startColByte, int oldEndRow, int oldEndColByte,
                  int newEndRow, int newEndColByte, @Nullable byte[] newBytes);

    long copyTree(long treePtr);

    long parseWithIncludedRange(long parserPtr, @Nullable byte[] utf8Bytes,
                                  int startByte, int endByte,
                                  int startRow, int startColByte,
                                  int endRow, int endColByte);

    void flattenToSyntaxTree(long treePtr, @NonNull Object targetTree);

    @Nullable int[] getFoldingRanges(long treePtr);

    @Nullable
    default int[] getFoldingRangesTagged(long treePtr) {
        return null;
    }

    void extractSymbols(long treePtr, @NonNull SymbolCollector collector);

    @Nullable int[] getSemanticTokens(long treePtr);

    @Nullable EmbeddedTreeDescriptor[] extractInjections(long treePtr);

    @Nullable int[] getNodeAtOffset(long treePtr, int byteOffset);

    @Nullable String[] getNodeTypesAtOffset(long treePtr, int byteOffset);

    @Nullable String getNodeText(long treePtr, int startByte, int endByte);

    @Nullable String getJsReceiver(long treePtr, int byteOffset);

    @Nullable String getPrecedingComment(long treePtr, int byteOffset);

    @Nullable String getDeclarationSignature(long treePtr, int byteOffset);

    @Nullable String[] getJsonContext(long treePtr, int byteOffset);

    @Nullable String[] getHtmlContext(long treePtr, int byteOffset);

    @Nullable String[] getCssContext(long treePtr, int byteOffset);

    @Nullable int[] getViewportHighlightTokens(long treePtr, int startByte, int endByte);

    @Nullable int[] getSyntaxErrors(long treePtr);

    void deleteTree(long treePtr);

    void deleteParser(long parserPtr);

    long createCancellationFlag();

    void setCancellationFlag(long flagPtr, boolean cancelled);

    void deleteCancellationFlag(long flagPtr);

    int getActiveTreeCount();

    final class GrammarIds {
        static final Map<String, Integer> TABLE;

        static {
            Map<String, Integer> ids = new HashMap<>();
            ids.put("javascript", LANG_JAVASCRIPT);
            ids.put("js", LANG_JAVASCRIPT);
            ids.put("jsx", LANG_JAVASCRIPT);
            ids.put("mjs", LANG_JAVASCRIPT);
            ids.put("cjs", LANG_JAVASCRIPT);
            ids.put("typescript", LANG_TYPESCRIPT);
            ids.put("ts", LANG_TYPESCRIPT);
            ids.put("tsx", LANG_TYPESCRIPT);
            ids.put("html", LANG_HTML);
            ids.put("htm", LANG_HTML);
            ids.put("css", LANG_CSS);
            ids.put("scss", LANG_CSS);
            ids.put("less", LANG_CSS);
            ids.put("markdown", LANG_MARKDOWN);
            ids.put("md", LANG_MARKDOWN);
            ids.put("json", LANG_JSON);
            ids.put("jsonc", LANG_JSON);
            ids.put("markdown-inline", LANG_MARKDOWN_INLINE);
            ids.put("markdown_inline", LANG_MARKDOWN_INLINE);
            TABLE = Collections.unmodifiableMap(ids);
        }

        private GrammarIds() {
        }
    }

    TreeSitterNativePort NO_OP = new TreeSitterNativePort() {
        @Override public boolean isAvailable() { return false; }
        @Override public long newParser(int langId) { return 0L; }
        @Override public long parse(long parserPtr, TextSource source, byte[] utf8Bytes, long oldTreePtr, long cancellationFlagPtr) { return 0L; }
        @Override public void editTree(long treeHandle, int startByte, int oldEndByte, int newEndByte, int startRow, int startColByte, int oldEndRow, int oldEndColByte, int newEndRow, int newEndColByte, byte[] newBytes) {}
        @Override public long copyTree(long treePtr) { return 0L; }
        @Override public long parseWithIncludedRange(long parserPtr, byte[] utf8Bytes, int startByte, int endByte, int startRow, int startColByte, int endRow, int endColByte) { return 0L; }
        @Override public void flattenToSyntaxTree(long treePtr, @NonNull Object targetTree) {}
        @Override public int[] getFoldingRanges(long treePtr) { return null; }
        @Override public void extractSymbols(long treePtr, @NonNull SymbolCollector collector) {}
        @Override public int[] getSemanticTokens(long treePtr) { return null; }
        @Override public EmbeddedTreeDescriptor[] extractInjections(long treePtr) { return null; }
        @Override public int[] getNodeAtOffset(long treePtr, int byteOffset) { return null; }
        @Override public String[] getNodeTypesAtOffset(long treePtr, int byteOffset) { return null; }
        @Override public String getNodeText(long treePtr, int startByte, int endByte) { return null; }
        @Override public String getJsReceiver(long treePtr, int byteOffset) { return null; }
        @Override public String getPrecedingComment(long treePtr, int byteOffset) { return null; }
        @Override public String getDeclarationSignature(long treePtr, int byteOffset) { return null; }
        @Override public String[] getJsonContext(long treePtr, int byteOffset) { return null; }
        @Override public String[] getHtmlContext(long treePtr, int byteOffset) { return null; }
        @Override public String[] getCssContext(long treePtr, int byteOffset) { return null; }
        @Override public int[] getViewportHighlightTokens(long treePtr, int startByte, int endByte) { return null; }
        @Override public int[] getSyntaxErrors(long treePtr) { return null; }
        @Override public void deleteTree(long treePtr) {}
        @Override public void deleteParser(long parserPtr) {}
        @Override public long createCancellationFlag() { return 0L; }
        @Override public void setCancellationFlag(long flagPtr, boolean cancelled) {}
        @Override public void deleteCancellationFlag(long flagPtr) {}
        @Override public int getActiveTreeCount() { return 0; }
    };

    final class Global {
        private static volatile TreeSitterNativePort instance = NO_OP;

        private Global() {
        }

        public static void set(@Nullable TreeSitterNativePort port) {
            instance = port != null ? port : NO_OP;
        }

        @NonNull
        public static TreeSitterNativePort get() {
            return instance;
        }
    }

    static int getUtf8ByteOffset(@Nullable String text, int utf16Offset) {
        if (text == null || utf16Offset <= 0) {
            return 0;
        }
        int limit = Math.min(utf16Offset, text.length());
        int bytes = 0;
        for (int i = 0; i < limit; i++) {
            char c = text.charAt(i);
            if (c <= 0x7F) {
                bytes++;
            } else if (c <= 0x7FF) {
                bytes += 2;
            } else if (Character.isHighSurrogate(c)) {
                bytes += 4;
                if (i + 1 < limit && Character.isLowSurrogate(text.charAt(i + 1))) {
                    i++;
                }
            } else {
                bytes += 3;
            }
        }
        return bytes;
    }

    static int countUtf8Bytes(@Nullable String text) {
        return text == null ? 0 : getUtf8ByteOffset(text, text.length());
    }
}
