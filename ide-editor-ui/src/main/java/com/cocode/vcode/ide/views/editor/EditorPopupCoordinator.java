package com.cocode.vcode.ide.views.editor;

import android.view.View;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.cocode.vcode.ide.core.lsp.model.CompletionItem;
import com.cocode.vcode.ide.core.lsp.model.Hover;
import com.cocode.vcode.ide.core.lsp.model.SignatureHelp;
import com.cocode.vcode.ide.views.AutoCompletePopup;
import com.cocode.vcode.ide.views.DocumentationPopup;
import com.cocode.vcode.ide.views.HoverDocPopup;
import com.cocode.vcode.ide.views.LspNavigationToolbar;
import com.cocode.vcode.ide.views.SignatureHintPopup;

import java.util.List;

/**
 * Coordinates the editor's anchored floating overlays ({@link AutoCompletePopup},
 * {@link SignatureHintPopup}, {@link HoverDocPopup}, {@link DocumentationPopup}, and
 * {@link LspNavigationToolbar}) including mutual exclusion, pending signature promotion,
 * scroll-triggered hover dismissal shielding, and post-layout anchoring.
 */
public final class EditorPopupCoordinator {

    /**
     * Minimal editor callbacks required for anchoring and filtering overlays.
     */
    public interface Host {
        @NonNull View getAnchorView();
        int getSelectionStartOffset();
        int getCursorFlatOffset();
        boolean isInsideImportStatement(int flatOffset);
        @NonNull String getWordBeforeCursor();
        void postOnAnimation(@NonNull Runnable action);
    }

    @Nullable
    private final AutoCompletePopup autoCompletePopup;
    @Nullable
    private final DocumentationPopup documentationPopup;
    @Nullable
    private final SignatureHintPopup signatureHintPopup;
    @Nullable
    private final HoverDocPopup hoverDocPopup;
    private final VisualLayoutEngine layout;
    private final Host host;

    @Nullable
    private LspNavigationToolbar lspNavigationToolbar;
    @Nullable
    private SignatureHelp pendingSignatureHelp;
    private boolean adjustingScrollForConfiguration = false;

    public EditorPopupCoordinator(@Nullable AutoCompletePopup autoCompletePopup,
                                  @Nullable DocumentationPopup documentationPopup,
                                  @Nullable SignatureHintPopup signatureHintPopup,
                                  @Nullable HoverDocPopup hoverDocPopup,
                                  @NonNull VisualLayoutEngine layout,
                                  @NonNull Host host) {
        this.autoCompletePopup = autoCompletePopup;
        this.documentationPopup = documentationPopup;
        this.signatureHintPopup = signatureHintPopup;
        this.hoverDocPopup = hoverDocPopup;
        this.layout = layout;
        this.host = host;
    }

    public void setLspNavigationToolbar(@Nullable LspNavigationToolbar toolbar) {
        this.lspNavigationToolbar = toolbar;
    }

    @Nullable
    public LspNavigationToolbar getLspNavigationToolbar() {
        return lspNavigationToolbar;
    }

    public void hideNavigationToolbar() {
        if (lspNavigationToolbar != null && lspNavigationToolbar.isVisible()) {
            lspNavigationToolbar.hide();
        }
    }

    public void setAdjustingScrollForConfiguration(boolean adjusting) {
        this.adjustingScrollForConfiguration = adjusting;
    }

    public boolean isAdjustingScrollForConfiguration() {
        return adjustingScrollForConfiguration;
    }

    @Nullable
    public SignatureHelp getPendingSignatureHelp() {
        return pendingSignatureHelp;
    }

    @Nullable
    public AutoCompletePopup getAutoCompletePopup() {
        return autoCompletePopup;
    }

    @Nullable
    public DocumentationPopup getDocumentationPopup() {
        return documentationPopup;
    }

    @Nullable
    public SignatureHintPopup getSignatureHintPopup() {
        return signatureHintPopup;
    }

    @Nullable
    public HoverDocPopup getHoverDocPopup() {
        return hoverDocPopup;
    }

    public void showAutoComplete(@Nullable List<CompletionItem> items, int offset) {
        if (autoCompletePopup == null || items == null || items.isEmpty()) {
            dismissAutoCompletePopup();
            return;
        }
        if (signatureHintPopup != null && signatureHintPopup.isShowing()) {
            signatureHintPopup.dismiss();
        }
        hideNavigationToolbar();
        autoCompletePopup.show(items, host.getAnchorView(), offset);
    }

    public void showLspCompletions(@Nullable List<CompletionItem> items) {
        showAutoComplete(items, host.getSelectionStartOffset());
    }

    public void appendLspCompletions(@Nullable List<CompletionItem> items) {
        if (autoCompletePopup != null && autoCompletePopup.isShowing()) {
            autoCompletePopup.appendItems(items);
        }
    }

    public void dismissAutoCompletePopup() {
        if (autoCompletePopup != null) {
            autoCompletePopup.dismiss();
        }
        if (pendingSignatureHelp != null) {
            SignatureHelp help = pendingSignatureHelp;
            pendingSignatureHelp = null;
            showSignatureHint(help);
        }
    }

    public void moveAutoCompleteSelection(int delta) {
        if (autoCompletePopup != null) {
            autoCompletePopup.moveSelection(delta);
        }
    }

    @Nullable
    public CompletionItem getSelectedCompletionItem() {
        return autoCompletePopup != null ? autoCompletePopup.getSelectedItem() : null;
    }

    public boolean isAutoCompleteVisible() {
        return autoCompletePopup != null && autoCompletePopup.isShowing();
    }

    public boolean refilterAutoCompletePopup() {
        if (autoCompletePopup != null && autoCompletePopup.isShowing()) {
            return autoCompletePopup.filterAndRank(host.getWordBeforeCursor(), host.getCursorFlatOffset());
        }
        return false;
    }

    public boolean shouldScheduleBackgroundCompletionRefresh() {
        if (autoCompletePopup == null || !autoCompletePopup.isShowing()) {
            return true;
        }
        if (autoCompletePopup.getBaseItemCount() >= 35) {
            return true;
        }
        String initialPrefix = autoCompletePopup.getInitialPrefix();
        String currentPrefix = host.getWordBeforeCursor();
        return initialPrefix != null && currentPrefix.length() < initialPrefix.length();
    }

    public void showSignatureHint(@Nullable SignatureHelp help) {
        int flatCursor = host.getCursorFlatOffset();
        if (help == null || (flatCursor >= 0 && host.isInsideImportStatement(flatCursor))) {
            dismissSignatureHint();
            return;
        }
        if (isAutoCompleteVisible()) {
            pendingSignatureHelp = help;
            if (signatureHintPopup != null) {
                signatureHintPopup.dismiss();
            }
            return;
        }
        hideNavigationToolbar();
        if (signatureHintPopup != null) {
            signatureHintPopup.show(help, host.getAnchorView(), flatCursor);
        }
    }

    public void dismissSignatureHint() {
        pendingSignatureHelp = null;
        if (signatureHintPopup != null) {
            signatureHintPopup.dismiss();
        }
    }

    public boolean isSignatureHintVisible() {
        return isSignatureHintShowing() || pendingSignatureHelp != null;
    }

    public boolean isSignatureHintShowing() {
        return signatureHintPopup != null && signatureHintPopup.isShowing();
    }

    public void showHoverDoc(@Nullable Hover info) {
        if (info == null || hoverDocPopup == null) {
            dismissHoverDoc();
            return;
        }
        hoverDocPopup.show(info, host.getAnchorView(), host.getCursorFlatOffset());
    }

    public void dismissHoverDoc() {
        if (hoverDocPopup != null) {
            hoverDocPopup.dismiss();
        }
    }

    public boolean isHoverDocShowing() {
        return hoverDocPopup != null && hoverDocPopup.isShowing();
    }

    public boolean isDocumentationPopupShowing() {
        return documentationPopup != null && documentationPopup.isShowing();
    }

    public boolean isAnyFloatingPopupShowing() {
        return isSignatureHintShowing() || isHoverDocShowing() || isDocumentationPopupShowing();
    }

    public void dismissAllFloatingPopups() {
        dismissSignatureHint();
        dismissHoverDoc();
        if (documentationPopup != null && documentationPopup.isShowing()) {
            documentationPopup.dismiss();
        }
    }

    public void dismissHoverOnTap() {
        if (documentationPopup != null && documentationPopup.isHoverMode()) {
            documentationPopup.dismiss();
        }
    }

    public void dismissHoverOnScroll() {
        if (!adjustingScrollForConfiguration && documentationPopup != null && documentationPopup.isHoverMode()) {
            documentationPopup.dismiss();
        }
    }

    public void dismissOnFocusLost() {
        if (autoCompletePopup != null) {
            autoCompletePopup.dismiss();
        }
        if (documentationPopup != null) {
            documentationPopup.dismiss();
        }
    }

    public void scheduleRepositionVisiblePopups() {
        host.postOnAnimation(this::repositionVisiblePopups);
    }

    public void repositionVisiblePopups() {
        int flatCursor = Math.max(0, host.getCursorFlatOffset());
        layout.getCursorScreenCoords(flatCursor);
        if (isAutoCompleteVisible()) {
            autoCompletePopup.updatePosition();
        }
        if (signatureHintPopup != null && signatureHintPopup.isShowing()) {
            signatureHintPopup.updatePosition();
        }
        if (hoverDocPopup != null && hoverDocPopup.isShowing()) {
            hoverDocPopup.updatePosition();
        }
    }
}
