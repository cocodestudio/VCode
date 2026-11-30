package com.cocode.vcode.ide.core.diagnostic;

/**
 * Execution lane categorization for diagnostic checks.
 * Distinguishes lightweight syntax error extraction from heavier semantic analysis.
 */
public enum DiagnosticLane {
    /**
     * Fast lane (100 ms debounce): extracts syntax errors directly from AST error nodes.
     * Emits immediate red squiggles during active typing.
     */
    FAST,

    /**
     * Slow lane (300 ms debounce): executes semantic analysis passes (undeclared variables,
     * dead code, duplicate keys, broken links) with cooperative cancellation token polling.
     */
    SLOW
}
