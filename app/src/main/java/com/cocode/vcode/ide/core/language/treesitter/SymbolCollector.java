package com.cocode.vcode.ide.core.language.treesitter;

import com.cocode.vcode.ide.core.platform.annotations.NonNull;

/**
 * High-performance callback interface receiving flattened symbol descriptors
 * from native Tree-sitter query passes in a single JNI boundary traversal.
 */
public interface SymbolCollector {

    /**
     * Receives bulk symbol records and string table names extracted directly in C.
     *
     * @param descriptors flattened integer array of records:
     *                    [kind, startLine, startCol, endLine, endCol, nameStartOffset, nameLength, depth]
     * @param names       corresponding symbol names matching each descriptor index
     */
    void onSymbols(@NonNull int[] descriptors, @NonNull String[] names);
}
