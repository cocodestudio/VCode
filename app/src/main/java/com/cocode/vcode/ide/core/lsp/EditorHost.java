package com.cocode.vcode.ide.core.lsp;

import android.content.Context;

import com.cocode.vcode.ide.core.editor.text.Content;
import com.cocode.vcode.ide.core.lsp.model.CompletionItem;
import com.cocode.vcode.ide.core.lsp.model.FoldingRange;
import com.cocode.vcode.ide.core.lsp.model.SignatureHelp;
import com.cocode.vcode.ide.core.model.FileType;
import com.cocode.vcode.ide.core.model.Problem;

import java.io.File;
import java.util.List;

/**
 * Core-layer contract between {@link LspEditorBridge} and the active code editor surface.
 * Decouples LSP synchronization, diagnostics, completions, folding ranges, and signature help
 * from any concrete Android View implementation.
 */
public interface EditorHost {

    interface TextLoadListener {
        void onTextLoadStateChanged(boolean isLoading);
    }

    Context getContext();

    Content getContent();

    CharSequence getText();

    void setText(CharSequence text);

    File getCurrentFile();

    void setCurrentFile(File file);

    FileType getFileType();

    int getCursorLine();

    int getCursorColumn();

    int getSelectionStart();

    int getTabSize();

    String getTriggerCharacters();

    void setLspBridge(LspEditorBridge bridge);

    void applyDiagnostics(List<Problem> problems);

    void setFoldingRanges(List<FoldingRange> ranges);

    void showLspCompletions(List<CompletionItem> items);

    void dismissAutoCompletePopup();

    boolean isAutoCompletePopupShowing();

    boolean refilterAutoCompletePopup();

    void showSignatureHint(SignatureHelp help);

    void dismissSignatureHint();

    boolean isSignatureHintVisible();

    boolean isApplyingHighlight();

    boolean isAutoClosing();

    boolean isDeletingText();

    boolean isInsertingCompletion();

    boolean isProgrammaticChange();

    boolean isReloadingExternalContent();

    boolean isSettingText();

    boolean isUndoRedoActive();

    boolean wasAutoCompleteVisibleBeforeDelete();

    void addCursorChangeListener(Runnable listener);

    void removeCursorChangeListener(Runnable listener);

    void addTextLoadListener(TextLoadListener listener);

    void removeTextLoadListener(TextLoadListener listener);
}
