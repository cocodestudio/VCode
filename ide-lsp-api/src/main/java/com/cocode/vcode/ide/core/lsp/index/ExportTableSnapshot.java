package com.cocode.vcode.ide.core.lsp.index;

import com.cocode.vcode.ide.core.platform.annotations.NonNull;

/**
 * Pure-Java Structure-of-Arrays (SoA) snapshot of named exports recorded for a file.
 * Concrete language packs subclass this snapshot (e.g. {@code JsExportTable}) so the
 * workspace index stores and queries exports without depending on JS parser AST classes.
 */
public class ExportTableSnapshot {

    public static final ExportTableSnapshot EMPTY = new ExportTableSnapshot(0);

    @NonNull public String[] exportName;
    @NonNull public String[] exportSourceUri;
    public int count;

    public ExportTableSnapshot(int initialCapacity) {
        int cap = Math.max(0, initialCapacity);
        this.exportName = new String[cap];
        this.exportSourceUri = new String[cap];
        this.count = 0;
    }

    protected ExportTableSnapshot(@NonNull String[] exportName,
                                  @NonNull String[] exportSourceUri,
                                  int count) {
        this.exportName = exportName;
        this.exportSourceUri = exportSourceUri;
        this.count = count;
    }
}
