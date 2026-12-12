package com.cocode.vcode.ide.core.language.treesitter;

import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;

import com.cocode.vcode.ide.core.language.TextSource;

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

    private static final Object LOAD_LOCK = new Object();
    private static volatile boolean sLoadAttempted = false;
    private static volatile boolean sNativeLoaded = false;

    static {
        registerGlobalPort();
    }

    /**
     * Loads {@code libvcode-treesitter.so} once on first Tree-sitter parse or query.
     * Safe to call concurrently from background compute/index threads.
     */
    public static boolean ensureNativeLoaded() {
        if (sLoadAttempted) {
            return sNativeLoaded;
        }
        synchronized (LOAD_LOCK) {
            if (!sLoadAttempted) {
                try {
                    System.loadLibrary("vcode-treesitter");
                    sNativeLoaded = true;
                } catch (Throwable ignored) {
                    sNativeLoaded = false;
                } finally {
                    sLoadAttempted = true;
                }
            }
            return sNativeLoaded;
        }
    }

    public static void registerGlobalPort() {
        TreeSitterNativePort.Global.set(PORT_ADAPTER);
    }

    private static final TreeSitterNativePort PORT_ADAPTER = new TreeSitterNativePort() {
        @Override public boolean isAvailable() { return NativeTreeSitterBridge.isAvailable(); }
        @Override public long newParser(int langId) {
            return ensureNativeLoaded() ? nativeNewParser(langId) : 0L;
        }
        @Override public long parse(long parserPtr, TextSource source, byte[] utf8Bytes, long oldTreePtr, long cancellationFlagPtr) {
            return ensureNativeLoaded() ? nativeParse(parserPtr, source, utf8Bytes, oldTreePtr, cancellationFlagPtr) : 0L;
        }
        @Override public void editTree(long treeHandle, int startByte, int oldEndByte, int newEndByte, int startRow, int startColByte, int oldEndRow, int oldEndColByte, int newEndRow, int newEndColByte, byte[] newBytes) {
            nativeEditTree(treeHandle, startByte, oldEndByte, newEndByte, startRow, startColByte, oldEndRow, oldEndColByte, newEndRow, newEndColByte, newBytes);
        }
        @Override public long copyTree(long treePtr) { return nativeCopyTree(treePtr); }
        @Override public long parseWithIncludedRange(long parserPtr, byte[] utf8Bytes, int startByte, int endByte, int startRow, int startColByte, int endRow, int endColByte) {
            return ensureNativeLoaded()
                    ? nativeParseWithIncludedRange(parserPtr, utf8Bytes, startByte, endByte, startRow, startColByte, endRow, endColByte)
                    : 0L;
        }
        @Override public void flattenToSyntaxTree(long treePtr, @NonNull Object targetTree) { nativeFlattenToSyntaxTree(treePtr, targetTree); }
        @Override public int[] getFoldingRanges(long treePtr) { return nativeGetFoldingRanges(treePtr); }
        @Override public int[] getFoldingRangesTagged(long treePtr) { return nativeGetFoldingRangesTagged(treePtr); }
        @Override public void extractSymbols(long treePtr, @NonNull SymbolCollector collector) { nativeExtractSymbols(treePtr, collector); }
        @Override public int[] getSemanticTokens(long treePtr) { return nativeGetSemanticTokens(treePtr); }
        @Override public EmbeddedTreeDescriptor[] extractInjections(long treePtr) { return nativeExtractInjections(treePtr); }
        @Override public int[] getNodeAtOffset(long treePtr, int byteOffset) { return nativeGetNodeAtOffset(treePtr, byteOffset); }
        @Override public String[] getNodeTypesAtOffset(long treePtr, int byteOffset) { return nativeGetNodeTypesAtOffset(treePtr, byteOffset); }
        @Override public String getNodeText(long treePtr, int startByte, int endByte) { return nativeGetNodeText(treePtr, startByte, endByte); }
        @Override public String getJsReceiver(long treePtr, int byteOffset) { return nativeGetJsReceiver(treePtr, byteOffset); }
        @Override public String getPrecedingComment(long treePtr, int byteOffset) { return nativeGetPrecedingComment(treePtr, byteOffset); }
        @Override public String getDeclarationSignature(long treePtr, int byteOffset) { return nativeGetDeclarationSignature(treePtr, byteOffset); }
        @Override public String[] getJsonContext(long treePtr, int byteOffset) { return nativeGetJsonContext(treePtr, byteOffset); }
        @Override public String[] getHtmlContext(long treePtr, int byteOffset) { return nativeGetHtmlContext(treePtr, byteOffset); }
        @Override public String[] getCssContext(long treePtr, int byteOffset) { return nativeGetCssContext(treePtr, byteOffset); }
        @Override public int[] getViewportHighlightTokens(long treePtr, int startByte, int endByte) { return nativeGetViewportHighlightTokens(treePtr, startByte, endByte); }
        @Override public int[] getSyntaxErrors(long treePtr) { return nativeGetSyntaxErrors(treePtr); }
        @Override public void deleteTree(long treePtr) { nativeDeleteTree(treePtr); }
        @Override public void deleteParser(long parserPtr) { nativeDeleteParser(parserPtr); }
        @Override public long createCancellationFlag() {
            return ensureNativeLoaded() ? nativeCreateCancellationFlag() : 0L;
        }
        @Override public void setCancellationFlag(long flagPtr, boolean cancelled) { nativeSetCancellationFlag(flagPtr, cancelled); }
        @Override public void deleteCancellationFlag(long flagPtr) { nativeDeleteCancellationFlag(flagPtr); }
        @Override public int getActiveTreeCount() { return nativeGetActiveTreeCount(); }
    };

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

    public static native void nativeFlattenToSyntaxTree(long treePtr, @NonNull Object targetTree);

    public static native int[] nativeGetFoldingRanges(long treePtr);

    public static native int[] nativeGetFoldingRangesTagged(long treePtr);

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
