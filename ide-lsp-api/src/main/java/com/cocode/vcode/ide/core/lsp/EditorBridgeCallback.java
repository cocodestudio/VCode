package com.cocode.vcode.ide.core.lsp;

import com.cocode.vcode.ide.core.model.Problem;

import java.io.File;
import java.util.List;

/**
 * Callback interface used by {@link LspEditorBridge} to report diagnostic
 * loading states and merged problem results back to the hosting UI layer.
 */
public interface EditorBridgeCallback {

    void reportDiagnosticLoading(File file);

    void reportProblems(File file, List<Problem> problems);
}
