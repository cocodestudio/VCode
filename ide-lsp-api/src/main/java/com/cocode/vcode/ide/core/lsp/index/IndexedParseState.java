package com.cocode.vcode.ide.core.lsp.index;

import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;

import java.io.File;

/**
 * Pure-Java handle representing a cached language parse snapshot stored inside the workspace index.
 * Decouples {@link WorkspaceIndex} lifecycle eviction and staleness checks from concrete language AST types.
 */
public interface IndexedParseState {

    @Nullable
    File getSourceFile();

    long getFileLastModified();

    @Nullable
    String getSourceText();

    boolean hasSyntaxTree();

    @NonNull
    ExportTableSnapshot buildExportTable(@NonNull String sourceUri);
}
