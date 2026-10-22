package com.cocode.vcode.ide.core.language.treesitter;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.cocode.vcode.ide.core.language.TextSource;
import com.cocode.vcode.ide.core.language.js.JsSyntaxTree;

/**
 * JNI bridge linking pure-Java syntax services to the native Tree-sitter C99 runtime.
 * Manages native parser handles, incremental edits, and in-memory AST flattening.
 */
public final class NativeTreeSitterBridge {

    public static final int LANG_JAVASCRIPT = 1;
    public static final int LANG_TYPESCRIPT = 2;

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

    public static native long nativeParse(long parserPtr, TextSource source, long oldTreePtr);

    public static native void nativeEditTree(long treePtr, int startByte, int oldEndByte, int newEndByte,
                                            int startRow, int startCol, int oldEndRow, int oldEndCol,
                                            int newEndRow, int newEndCol);

    public static native void nativeFlattenToSyntaxTree(long treePtr, JsSyntaxTree targetTree);

    public static native void nativeDeleteTree(long treePtr);

    public static native void nativeDeleteParser(long parserPtr);
}
