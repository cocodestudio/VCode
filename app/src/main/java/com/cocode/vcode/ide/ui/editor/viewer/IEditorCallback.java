package com.cocode.vcode.ide.ui.editor.viewer;

import com.cocode.vcode.ide.core.lsp.EditorBridgeCallback;
import com.cocode.vcode.ide.core.lsp.model.LspLocation;
import com.cocode.vcode.ide.views.BreadcrumbView;

import java.io.File;
import java.util.List;

/**
 * Callback interface to allow viewers to communicate with the hosting EditorActivity
 * for global UI updates like navigation, references, and breadcrumbs.
 */
public interface IEditorCallback extends EditorBridgeCallback {

    void navigateToLocation(LspLocation location);

    void showReferences(List<LspLocation> references);

    void reportBreadcrumbSymbols(File file, List<BreadcrumbView.BreadcrumbSymbol> symbols);
}
