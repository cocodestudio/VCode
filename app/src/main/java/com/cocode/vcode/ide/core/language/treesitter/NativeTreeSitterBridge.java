package com.cocode.vcode.ide.core.language.treesitter;

import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;

import com.cocode.vcode.ide.core.language.TextSource;
import com.cocode.vcode.ide.core.language.js.JsSyntaxTree;

/**
 * JNI bridge linking pure-Java syntax services to the native Tree-sitter C99 runtime.
 * Manages native parser handles, incremental edits, and in-memory AST flattening.
 */
public final class NativeTreeSitterBridge {

    public static final int LANG_JAVASCRIPT = 1;
    public static final int LANG_TYPESCRIPT = 2;
    public static final int LANG_HTML = 3;
    public static final int LANG_CSS = 4;
    public static final int LANG_MARKDOWN = 5;
    public static final int LANG_JSON = 6;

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
