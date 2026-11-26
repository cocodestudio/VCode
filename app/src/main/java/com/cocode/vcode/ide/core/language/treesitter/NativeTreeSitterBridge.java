package com.cocode.vcode.ide.core.language.treesitter;

import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;

import com.cocode.vcode.ide.core.language.TextSource;
import com.cocode.vcode.ide.core.language.js.JsSyntaxTree;

import java.util.Collections;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/**
 * JNI bridge linking pure-Java syntax services to the native Tree-sitter C99 runtime.
 * Manages native parser handles, incremental edits, and in-memory AST flattening.
 */
public final class NativeTreeSitterBridge {

    public static final int LANG_NONE = 0;
    public static final int LANG_JAVASCRIPT = 1;
    public static final int LANG_TYPESCRIPT = 2;
    public static final int LANG_HTML = 3;
    public static final int LANG_CSS = 4;
    public static final int LANG_MARKDOWN = 5;
    public static final int LANG_JSON = 6;
    public static final int LANG_MARKDOWN_INLINE = 7;

    private static final Map<String, Integer> GRAMMAR_ID_TABLE;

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
        GRAMMAR_ID_TABLE = Collections.unmodifiableMap(ids);
    }

    /**
     * Resolves a canonical {@code LanguageDescriptor.id} or alias to its native grammar ID,
     * returning {@link #LANG_NONE} when no compiled C99 grammar is registered.
     */
    public static int resolveGrammarId(@Nullable String languageId) {
        if (languageId == null) {
            return LANG_NONE;
        }
        Integer id = GRAMMAR_ID_TABLE.get(languageId.trim().toLowerCase(Locale.ROOT));
        return id != null ? id : LANG_NONE;
    }

    private static volatile boolean sNativeLoaded = false;

    static {
        try {
            System.loadLibrary("vcode-treesitter");
            sNativeLoaded = true;
        } catch (Throwable ignored) {
            sNativeLoaded = false;
        }
    }

    /**
     * Checks if the native vcode-treesitter shared library is successfully loaded.
     */
    public static boolean isAvailable() {
        return sNativeLoaded;
    }

    private NativeTreeSitterBridge() {
    }

    public static native long nativeNewParser(int langId);

    public static long nativeParse(long parserPtr, TextSource source, long oldTreePtr) {
        return nativeParse(parserPtr, source, (oldTreePtr != 0L || source == null) ? null : source.getUtf8Bytes(), oldTreePtr, 0L);
    }

    public static long nativeParse(long parserPtr, TextSource source, long oldTreePtr, long cancellationFlagPtr) {
        return nativeParse(parserPtr, source, (oldTreePtr != 0L || source == null) ? null : source.getUtf8Bytes(), oldTreePtr, cancellationFlagPtr);
    }

    public static native long nativeParse(long parserPtr, TextSource source, @Nullable byte[] utf8Bytes, long oldTreePtr, long cancellationFlagPtr);

    public static void nativeEditTree(long treeHandle, int startByte, int oldEndByte, int newEndByte,
                                      int startRow, int startColByte, int oldEndRow, int oldEndColByte,
                                      int newEndRow, int newEndColByte) {
        nativeEditTree(treeHandle, startByte, oldEndByte, newEndByte,
                startRow, startColByte, oldEndRow, oldEndColByte,
                newEndRow, newEndColByte, null);
    }

    public static native void nativeEditTree(long treeHandle, int startByte, int oldEndByte, int newEndByte,
                                            int startRow, int startColByte, int oldEndRow, int oldEndColByte,
                                            int newEndRow, int newEndColByte, @Nullable byte[] newBytes);

    public static native long nativeCopyTree(long treePtr);

    public static native long nativeParseWithIncludedRange(long parserPtr,
                                                           @Nullable byte[] utf8Bytes,
                                                           int startByte,
                                                           int endByte,
                                                           int startRow,
                                                           int startColByte,
                                                           int endRow,
                                                           int endColByte);

    public static native void nativeFlattenToSyntaxTree(long treePtr, JsSyntaxTree targetTree);

    public static native int[] nativeGetFoldingRanges(long treePtr);

    public static native void nativeExtractSymbols(long treePtr, SymbolCollector collector);

    public static native int[] nativeGetSemanticTokens(long treePtr);

    public static native EmbeddedTreeDescriptor[] nativeExtractInjections(long treePtr);

    public static native int[] nativeGetNodeAtOffset(long treePtr, int byteOffset);

    public static native String[] nativeGetNodeTypesAtOffset(long treePtr, int byteOffset);

    public static native String nativeGetNodeText(long treePtr, int startByte, int endByte);

    public static native String nativeGetJsReceiver(long treePtr, int byteOffset);

    public static native String nativeGetPrecedingComment(long treePtr, int byteOffset);

    public static native String nativeGetDeclarationSignature(long treePtr, int byteOffset);

    public static native String[] nativeGetJsonContext(long treePtr, int byteOffset);

    public static native String[] nativeGetHtmlContext(long treePtr, int byteOffset);

    public static native String[] nativeGetCssContext(long treePtr, int byteOffset);

    public static native int[] nativeGetViewportHighlightTokens(long treePtr, int startByte, int endByte);

    public static native int[] nativeGetSyntaxErrors(long treePtr);

    public static native void nativeDeleteTree(long treePtr);

    public static native void nativeDeleteParser(long parserPtr);

    public static native long nativeCreateCancellationFlag();

    public static native void nativeSetCancellationFlag(long flagPtr, boolean cancelled);

    public static native void nativeDeleteCancellationFlag(long flagPtr);

    public static native int nativeGetActiveTreeCount();
}
